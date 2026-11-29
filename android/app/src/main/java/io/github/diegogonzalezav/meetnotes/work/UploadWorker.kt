package io.github.diegogonzalezav.meetnotes.work

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import io.github.diegogonzalezav.meetnotes.data.MeetingStore
import io.github.diegogonzalezav.meetnotes.data.Prefs
import io.github.diegogonzalezav.meetnotes.data.Status
import io.github.diegogonzalezav.meetnotes.net.Api
import io.github.diegogonzalezav.meetnotes.net.ApiException
import io.github.diegogonzalezav.meetnotes.net.Net
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Uploads one recording. The local file is never touched until the server has
 * confirmed it has the audio, so nothing is lost if the network fails.
 */
class UploadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    companion object {
        private val mutex = Mutex()   // one upload at a time
    }

    override suspend fun doWork(): Result = mutex.withLock {
        withContext(Dispatchers.IO) { upload() }
    }

    private fun upload(): Result {
        val ctx = applicationContext
        val id = inputData.getString("id") ?: return Result.success()
        val attempt = inputData.getInt("attempt", 0)
        val m = MeetingStore.get(id) ?: return Result.success()
        if (m.status != Status.WAITING_UPLOAD && m.status != Status.UPLOADING) return Result.success()

        val holdMs = m.holdUntil - System.currentTimeMillis()
        if (holdMs > 1000) {   // still in the "add context" window
            Jobs.enqueueUpload(ctx, id, delaySeconds = holdMs / 1000 + 1, attempt = attempt)
            return Result.success()
        }

        val audio = MeetingStore.audio(m)
        if (audio == null) {
            MeetingStore.update(id) { it.copy(status = Status.FAILED, error = "The audio file is missing on this phone.") }
            return Result.success()
        }
        if (Prefs.serverUrl.isBlank()) {
            MeetingStore.update(id) { it.copy(status = Status.WAITING_UPLOAD, stage = "Set your server address in Settings") }
            return Result.success()   // Settings > Save kicks the queue again
        }
        if (Prefs.wifiOnly && !Net.onWifi(ctx)) {
            MeetingStore.update(id) { it.copy(status = Status.WAITING_UPLOAD, stage = "Waiting for Wi-Fi") }
            Jobs.enqueueUpload(ctx, id, delayMinutes = 15, attempt = attempt)
            return Result.success()
        }

        MeetingStore.update(id) { it.copy(status = Status.UPLOADING, stage = "Uploading", error = "") }
        return try {
            val mime = if (audio.name.endsWith(".ogg")) "audio/ogg" else "audio/mp4"
            val jobId = Api.upload(audio, mime, m.context, m.lang, m.clientId)
            MeetingStore.update(id) {
                it.copy(status = Status.PROCESSING, serverJobId = jobId, serverDeleted = false,
                    stage = "Queued on your server")
            }
            if (Prefs.keepAudio == "after_upload") {
                audio.delete()
                MeetingStore.update(id) { it.copy(audioDeleted = true) }
            }
            Jobs.schedulePoll(ctx, 1)
            Result.success()
        } catch (e: ApiException) {
            if (e.code in 400..499 && e.code != 408 && e.code != 429) {
                // The server refused the file itself: retrying won't help.
                MeetingStore.update(id) { it.copy(status = Status.FAILED, stage = "", error = e.message ?: "Rejected by the server") }
                Result.success()
            } else retryLater(id, attempt, e)
        } catch (e: Exception) {
            retryLater(id, attempt, e)
        }
    }

    private fun retryLater(id: String, attempt: Int, e: Exception): Result {
        val minutes = minOf(30L, 1L shl minOf(attempt, 5))   // 1, 2, 4, 8, 16, 30, 30…
        MeetingStore.update(id) {
            it.copy(status = Status.WAITING_UPLOAD,
                stage = "Couldn't reach your server (is Tailscale on?). Retrying in $minutes min",
                error = e.message ?: "")
        }
        Jobs.enqueueUpload(applicationContext, id, delayMinutes = minutes, attempt = attempt + 1)
        return Result.success()
    }
}
