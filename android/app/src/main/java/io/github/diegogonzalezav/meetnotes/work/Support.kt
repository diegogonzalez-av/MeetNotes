package io.github.diegogonzalezav.meetnotes.work

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import io.github.diegogonzalezav.meetnotes.MeetNotesApp
import io.github.diegogonzalezav.meetnotes.R
import io.github.diegogonzalezav.meetnotes.data.Meeting
import io.github.diegogonzalezav.meetnotes.data.MeetingStore
import io.github.diegogonzalezav.meetnotes.data.Prefs
import io.github.diegogonzalezav.meetnotes.data.Status
import io.github.diegogonzalezav.meetnotes.ui.MainActivity
import java.io.File
import java.util.UUID

/** Local notifications, created on the phone itself. */
object Notify {
    fun ready(context: Context, meetingId: String, title: String) =
        post(context, meetingId, "Your notes are ready", title)

    fun failed(context: Context, m: Meeting) =
        post(context, m.id, "A recording couldn't be processed", m.displayTitle())

    @SuppressLint("MissingPermission")
    private fun post(context: Context, meetingId: String, title: String, text: String) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED) return
        val intent = Intent(context, MainActivity::class.java)
            .putExtra(MainActivity.EXTRA_MEETING, meetingId)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val pi = PendingIntent.getActivity(context, meetingId.hashCode(), intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(context, MeetNotesApp.CHANNEL_RESULTS)
            .setSmallIcon(R.drawable.ic_stat_mic)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        NotificationManagerCompat.from(context).notify(meetingId.hashCode(), n)
    }
}

/** "Keep audio on this phone: 30 days" */
object Retention {
    private const val DAYS_30 = 30L * 24 * 60 * 60 * 1000

    fun apply() {
        if (Prefs.keepAudio != "30d") return
        val cutoff = System.currentTimeMillis() - DAYS_30
        MeetingStore.meetings.value
            .filter { it.status == Status.READY && it.createdAt < cutoff && !it.audioDeleted }
            .forEach { m ->
                MeetingStore.audio(m)?.delete()
                MeetingStore.update(m.id) { it.copy(audioDeleted = true) }
            }
    }
}

/** A recording shared from another app (Share > MeetNotes) becomes a meeting. */
object Importer {
    fun import(context: Context, uri: Uri): String? = runCatching {
        val name = displayName(context, uri) ?: "shared-audio"
        val ext = name.substringAfterLast('.', "").lowercase().takeIf { it.length in 2..5 } ?: "m4a"
        val id = UUID.randomUUID().toString()
        val file = File(MeetingStore.dir(id).apply { mkdirs() }, "audio.$ext")
        context.contentResolver.openInputStream(uri)!!.use { input ->
            file.outputStream().use { input.copyTo(it) }
        }
        val duration = runCatching {
            MediaMetadataRetriever().run {
                setDataSource(file.absolutePath)
                val ms = extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                release()
                ms
            }
        }.getOrDefault(0L)
        MeetingStore.save(Meeting(id = id, createdAt = System.currentTimeMillis(),
            status = Status.WAITING_UPLOAD, durationMs = duration, audioFile = file.name,
            audioBytes = file.length(), lang = Prefs.defaultLang, context = name.substringBeforeLast('.'),
            holdUntil = System.currentTimeMillis() + 60_000))
        Jobs.enqueueUpload(context, id, delaySeconds = 60)
        id
    }.getOrNull()

    private fun displayName(context: Context, uri: Uri): String? =
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
}
