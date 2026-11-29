package io.github.diegogonzalezav.meetnotes.recorder

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaRecorder
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import io.github.diegogonzalezav.meetnotes.MeetNotesApp
import io.github.diegogonzalezav.meetnotes.R
import io.github.diegogonzalezav.meetnotes.data.Meeting
import io.github.diegogonzalezav.meetnotes.data.MeetingStore
import io.github.diegogonzalezav.meetnotes.data.Prefs
import io.github.diegogonzalezav.meetnotes.data.Status
import io.github.diegogonzalezav.meetnotes.ui.MainActivity
import io.github.diegogonzalezav.meetnotes.work.Jobs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID

sealed interface RecState {
    data object Idle : RecState
    data class Active(
        val meetingId: String,
        val startedAt: Long,          // SystemClock.elapsedRealtime()
        val pausedTotal: Long = 0,
        val pausedAt: Long? = null,
    ) : RecState {
        val paused: Boolean get() = pausedAt != null
        fun elapsed(now: Long = SystemClock.elapsedRealtime()): Long =
            (pausedAt ?: now) - startedAt - pausedTotal
    }
}

/**
 * Records in a foreground service, so it keeps going with the screen off.
 * Mono, 16 kHz (what Whisper uses), Opus in OGG at the bit rate from Settings;
 * falls back to AAC/M4A on the rare phone whose Opus encoder refuses.
 */
class RecorderService : Service() {

    companion object {
        val state = MutableStateFlow<RecState>(RecState.Idle)
        val level = MutableStateFlow(0f)
        val error = MutableStateFlow<String?>(null)

        private const val ACTION_START = "start"
        private const val ACTION_STOP = "stop"
        private const val ACTION_PAUSE = "pause"
        private const val ACTION_RESUME = "resume"
        private const val NOTIFICATION_ID = 1
        const val SEND_DELAY_MS = 60_000L

        fun start(context: Context) = ContextCompat.startForegroundService(
            context, Intent(context, RecorderService::class.java).setAction(ACTION_START))

        fun stop(context: Context) = send(context, ACTION_STOP)
        fun pause(context: Context) = send(context, ACTION_PAUSE)
        fun resume(context: Context) = send(context, ACTION_RESUME)

        private fun send(context: Context, action: String) {
            context.startService(Intent(context, RecorderService::class.java).setAction(action))
        }
    }

    private var recorder: MediaRecorder? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var levelJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> startRecording()
            ACTION_PAUSE -> pause()
            ACTION_RESUME -> resume()
            ACTION_STOP -> stopRecording()
            else -> if (state.value !is RecState.Active) stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun startRecording() {
        (state.value as? RecState.Active)?.let { active ->
            // Double tap on Record: still answer startForegroundService() in time.
            startForeground(NOTIFICATION_ID, notification(active.paused, active.elapsed()),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            return
        }
        // Must be called within seconds of startForegroundService().
        startForeground(NOTIFICATION_ID, notification(paused = false, elapsed = 0),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)

        val id = UUID.randomUUID().toString()
        val dir = MeetingStore.dir(id).apply { mkdirs() }
        val fileName = try {
            begin(dir, opus = true)
        } catch (e: Exception) {
            try {
                begin(dir, opus = false)
            } catch (e2: Exception) {
                dir.deleteRecursively()
                error.value = "Couldn't start recording: ${e2.message ?: "microphone unavailable"}"
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return
            }
        }

        MeetingStore.save(Meeting(id = id, createdAt = System.currentTimeMillis(),
            status = Status.RECORDING, audioFile = fileName, lang = Prefs.defaultLang))
        state.value = RecState.Active(id, SystemClock.elapsedRealtime())

        wakeLock = getSystemService(PowerManager::class.java)!!
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MeetNotes:recording")
            .apply { acquire(6 * 60 * 60 * 1000L) }

        levelJob = scope.launch {
            while (isActive) {
                val amp = runCatching { recorder?.maxAmplitude ?: 0 }.getOrDefault(0)
                level.value = (amp / 20_000f).coerceIn(0f, 1f)
                delay(120)
            }
        }
    }

    /** Prepares and starts a recorder; returns the file name. Throws if the codec refuses. */
    private fun begin(dir: File, opus: Boolean): String {
        val name = if (opus) "audio.ogg" else "audio.m4a"
        val file = File(dir, name)
        val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(this) else @Suppress("DEPRECATION") MediaRecorder()
        try {
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            if (opus) {
                r.setOutputFormat(MediaRecorder.OutputFormat.OGG)
                r.setAudioEncoder(MediaRecorder.AudioEncoder.OPUS)
            } else {
                r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            }
            r.setAudioChannels(1)
            r.setAudioSamplingRate(16_000)
            r.setAudioEncodingBitRate(Prefs.bitrate)
            r.setOutputFile(file.absolutePath)
            r.prepare()
            r.start()
        } catch (e: Exception) {
            r.release()
            file.delete()
            throw e
        }
        recorder = r
        return name
    }

    private fun pause() {
        val s = state.value as? RecState.Active ?: return
        if (s.paused) return
        runCatching { recorder?.pause() }
        val next = s.copy(pausedAt = SystemClock.elapsedRealtime())
        state.value = next
        updateNotification(next)
    }

    private fun resume() {
        val s = state.value as? RecState.Active ?: return
        val pausedAt = s.pausedAt ?: return
        runCatching { recorder?.resume() }
        val next = s.copy(pausedTotal = s.pausedTotal + (SystemClock.elapsedRealtime() - pausedAt), pausedAt = null)
        state.value = next
        updateNotification(next)
    }

    private fun stopRecording() {
        finishRecording()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    /** Closes the file and hands it to the upload queue. Safe to call twice. */
    private fun finishRecording() {
        val s = state.value as? RecState.Active ?: return
        state.value = RecState.Idle
        val duration = s.elapsed()
        runCatching { recorder?.stop() }   // throws if nothing was captured
        runCatching { recorder?.release() }
        recorder = null
        levelJob?.cancel()
        level.value = 0f
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null

        val meeting = MeetingStore.get(s.meetingId)
        val audio = meeting?.let { MeetingStore.audio(it) }
        if (meeting == null || audio == null || audio.length() < 1024) {
            MeetingStore.delete(s.meetingId)
            error.value = "The recording was too short and wasn't kept."
            return
        }
        // 60 seconds to add context or change the language before it's sent.
        MeetingStore.update(meeting.id) {
            it.copy(status = Status.WAITING_UPLOAD, durationMs = duration, audioBytes = audio.length(),
                stage = "", holdUntil = System.currentTimeMillis() + SEND_DELAY_MS)
        }
        Jobs.enqueueUpload(this, meeting.id, delaySeconds = SEND_DELAY_MS / 1000)
    }

    override fun onDestroy() {
        finishRecording()   // e.g. the system stopped the service: keep what we have
        scope.cancel()
        super.onDestroy()
    }

    private fun updateNotification(s: RecState.Active) {
        getSystemService(android.app.NotificationManager::class.java)!!
            .notify(NOTIFICATION_ID, notification(s.paused, s.elapsed()))
    }

    private fun notification(paused: Boolean, elapsed: Long): Notification {
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = PendingIntent.getActivity(this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), flags)
        val stop = PendingIntent.getService(this, 1,
            Intent(this, RecorderService::class.java).setAction(ACTION_STOP), flags)
        val toggle = PendingIntent.getService(this, 2,
            Intent(this, RecorderService::class.java).setAction(if (paused) ACTION_RESUME else ACTION_PAUSE), flags)
        return NotificationCompat.Builder(this, MeetNotesApp.CHANNEL_RECORDING)
            .setSmallIcon(R.drawable.ic_stat_mic)
            .setContentTitle(if (paused) "Recording paused" else "Recording")
            .setContentText("MeetNotes")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .setShowWhen(!paused)
            .setUsesChronometer(!paused)
            .setWhen(System.currentTimeMillis() - elapsed)
            .addAction(0, if (paused) "Resume" else "Pause", toggle)
            .addAction(0, "Stop", stop)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }
}
