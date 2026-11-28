package io.github.diegogonzalezav.meetnotes.work

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import io.github.diegogonzalezav.meetnotes.data.Meeting
import io.github.diegogonzalezav.meetnotes.data.MeetingStore
import io.github.diegogonzalezav.meetnotes.data.Status
import io.github.diegogonzalezav.meetnotes.data.str
import io.github.diegogonzalezav.meetnotes.net.Api
import io.github.diegogonzalezav.meetnotes.net.ApiException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Checks the server for finished meetings. When one is ready it downloads the
 * minutes and transcript to the phone, deletes everything about it from the
 * server, and shows a notification. No push service (Google or otherwise) is
 * involved: the phone asks your server directly.
 */
class PollWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    companion object {
        private val mutex = Mutex()
    }

    override suspend fun doWork(): Result = mutex.withLock {
        withContext(Dispatchers.IO) { poll() }
    }

    private fun poll(): Result {
        val ctx = applicationContext
        var waiting = false
        var cleanupPending = false

        for (m in MeetingStore.meetings.value) {
            val jobId = m.serverJobId ?: continue
            if (m.status == Status.PROCESSING) {
                try {
                    val j = Api.job(jobId)
                    when (j.str("status")) {
                        "done" -> finish(m, jobId, j)
                        "failed" -> {
                            MeetingStore.update(m.id) {
                                it.copy(status = Status.FAILED, stage = "",
                                    error = j.str("error").ifBlank { "Processing failed" })
                            }
                            Notify.failed(ctx, m)
                        }
                        else -> {
                            waiting = true
                            val stage = j.str("stage").ifBlank {
                                if (j.str("status") == "queued") "Waiting in your server's queue" else "Processing"
                            }
                            MeetingStore.update(m.id) { it.copy(stage = stage) }
                        }
                    }
                } catch (e: ApiException) {
                    if (e.code == 404) {
                        MeetingStore.update(m.id) {
                            it.copy(status = Status.FAILED, stage = "", serverJobId = null,
                                error = "Your server no longer has this recording.")
                        }
                    } else {
                        waiting = true
                    }
                } catch (e: Exception) {
                    waiting = true   // offline or Tailscale off: try again later
                }
            } else if (m.status == Status.READY && !m.serverDeleted) {
                // Results are on the phone but the server copy couldn't be deleted yet.
                if (!deleteFromServer(m.id, jobId)) cleanupPending = true
            }
        }

        Retention.apply()
        when {
            waiting -> Jobs.schedulePoll(ctx, 2)
            cleanupPending -> Jobs.schedulePoll(ctx, 30)
        }
        return Result.success()
    }

    private fun finish(m: Meeting, jobId: Int, j: JSONObject) {
        MeetingStore.summaryFile(m.id).writeText(j.str("summary_md"))
        MeetingStore.transcriptFile(m.id).writeText(j.str("transcript"))
        val title = j.str("title")
        MeetingStore.update(m.id) {
            it.copy(status = Status.READY, stage = "", error = "", title = title,
                language = j.str("language"), readyAt = System.currentTimeMillis())
        }
        deleteFromServer(m.id, jobId)
        Notify.ready(applicationContext, m.id, title.ifBlank { m.displayTitle() })
    }

    private fun deleteFromServer(meetingId: String, jobId: Int): Boolean = try {
        Api.delete(jobId)
        MeetingStore.update(meetingId) { it.copy(serverDeleted = true) }
        true
    } catch (e: Exception) {
        false   // the server's own 7-day clean-up is the safety net
    }
}
