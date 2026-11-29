package io.github.diegogonzalezav.meetnotes.work

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import io.github.diegogonzalezav.meetnotes.data.MeetingStore
import io.github.diegogonzalezav.meetnotes.data.Status
import java.util.concurrent.TimeUnit

/**
 * Background work, via Android's WorkManager: it survives the app being closed
 * and the phone restarting. Workers reschedule themselves with explicit delays
 * (instead of WorkManager's growing back-off) so a pending upload is retried
 * at least every 30 minutes.
 */
object Jobs {
    private val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    fun enqueueUpload(
        context: Context,
        meetingId: String,
        delayMinutes: Long = 0,
        delaySeconds: Long = 0,
        attempt: Int = 0,
        policy: ExistingWorkPolicy = ExistingWorkPolicy.APPEND_OR_REPLACE,
    ) {
        val request = OneTimeWorkRequestBuilder<UploadWorker>()
            .setInputData(workDataOf("id" to meetingId, "attempt" to attempt))
            .setInitialDelay(delayMinutes * 60 + delaySeconds, TimeUnit.SECONDS)
            .setConstraints(online)
            .addTag("upload")
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork("upload-$meetingId", policy, request)
    }

    /** Try every waiting upload now (app opened, settings changed). */
    fun kickUploads(context: Context) {
        val now = System.currentTimeMillis()
        MeetingStore.meetings.value
            .filter { it.status == Status.WAITING_UPLOAD && it.holdUntil <= now }
            .forEach { enqueueUpload(context, it.id, policy = ExistingWorkPolicy.REPLACE) }
    }

    fun cancelUpload(context: Context, meetingId: String) {
        WorkManager.getInstance(context).cancelUniqueWork("upload-$meetingId")
    }

    fun schedulePoll(context: Context, delayMinutes: Long) {
        val request = OneTimeWorkRequestBuilder<PollWorker>()
            .setInitialDelay(delayMinutes, TimeUnit.MINUTES)
            .setConstraints(online)
            .build()
        WorkManager.getInstance(context)
            .enqueueUniqueWork("poll", ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }

    fun pollNow(context: Context) {
        val request = OneTimeWorkRequestBuilder<PollWorker>().setConstraints(online).build()
        WorkManager.getInstance(context)
            .enqueueUniqueWork("poll-now", ExistingWorkPolicy.REPLACE, request)
    }
}
