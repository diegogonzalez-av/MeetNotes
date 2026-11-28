package io.github.diegogonzalezav.meetnotes

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import io.github.diegogonzalezav.meetnotes.data.MeetingStore
import io.github.diegogonzalezav.meetnotes.data.Prefs
import io.github.diegogonzalezav.meetnotes.data.Status
import io.github.diegogonzalezav.meetnotes.recorder.RecState
import io.github.diegogonzalezav.meetnotes.recorder.RecorderService
import io.github.diegogonzalezav.meetnotes.work.Jobs
import io.github.diegogonzalezav.meetnotes.work.Retention

class MeetNotesApp : Application() {

    override fun onCreate() {
        super.onCreate()
        Prefs.init(this)
        MeetingStore.init(this)

        val nm = getSystemService(NotificationManager::class.java)!!
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_RECORDING, "Recording", NotificationManager.IMPORTANCE_LOW)
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_RESULTS, "Notes ready", NotificationManager.IMPORTANCE_DEFAULT)
        )

        recoverInterruptedRecordings()
        Retention.apply()
    }

    /**
     * If the app was killed while recording, the file on disk is still usable:
     * queue it for upload instead of losing it.
     */
    private fun recoverInterruptedRecordings() {
        if (RecorderService.state.value is RecState.Active) return
        MeetingStore.meetings.value
            .filter { it.status == Status.RECORDING }
            .forEach { m ->
                val audio = MeetingStore.audio(m)
                if (audio == null || audio.length() < 1024) {
                    MeetingStore.delete(m.id)
                } else {
                    MeetingStore.update(m.id) {
                        it.copy(status = Status.WAITING_UPLOAD, audioBytes = audio.length(),
                            stage = "Recovered after the app was closed")
                    }
                    Jobs.enqueueUpload(this, m.id)
                }
            }
    }

    companion object {
        const val CHANNEL_RECORDING = "recording"
        const val CHANNEL_RESULTS = "results"
    }
}
