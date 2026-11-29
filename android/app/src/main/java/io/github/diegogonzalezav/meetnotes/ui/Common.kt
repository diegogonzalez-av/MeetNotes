package io.github.diegogonzalezav.meetnotes.ui

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import io.github.diegogonzalezav.meetnotes.data.Meeting
import io.github.diegogonzalezav.meetnotes.data.Status
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

val Navy = Color(0xFF071B2E)
val GoldInk = Color(0xFF85620A)
val Paper = Color(0xFFF6F4EF)
val Danger = Color(0xFFB3261E)
val Ok = Color(0xFF1F7A4D)

@Composable
fun MeetNotesTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = lightColorScheme(
            primary = Navy, onPrimary = Color.White,
            secondary = GoldInk, onSecondary = Color.White,
            background = Paper, surface = Paper,
            surfaceVariant = Color(0xFFE9E5DC), error = Danger,
        ),
        content = content,
    )
}

/**
 * Navy band exactly as tall as Android's own navigation bar (48 dp with the
 * three buttons, thinner with gesture navigation), so the white system
 * buttons stay visible without taking extra screen space.
 */
@Composable
fun NavyBottomBand() {
    Box(Modifier.fillMaxWidth().background(Navy).windowInsetsBottomHeight(WindowInsets.navigationBars))
}

// ---------- formatting ----------
fun formatDuration(ms: Long): String {
    val s = ms / 1000
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
}

fun formatDate(ms: Long): String =
    SimpleDateFormat("EEE d MMM, HH:mm", Locale.getDefault()).format(Date(ms))

fun formatSize(bytes: Long): String =
    if (bytes >= 1_000_000) "%.1f MB".format(bytes / 1_000_000.0) else "${bytes / 1000} KB"

fun statusLabel(m: Meeting): String = when (m.status) {
    Status.RECORDING -> "Recording"
    Status.WAITING_UPLOAD -> "Waiting to upload"
    Status.UPLOADING -> "Uploading"
    Status.PROCESSING -> "Processing"
    Status.READY -> "Ready"
    Status.FAILED -> "Failed"
}

fun statusColor(s: Status): Color = when (s) {
    Status.READY -> Ok
    Status.FAILED -> Danger
    Status.PROCESSING, Status.UPLOADING -> Color(0xFF1B4F8A)
    else -> GoldInk
}

@Composable
fun StatusPill(m: Meeting) {
    Surface(color = statusColor(m.status).copy(alpha = 0.12f), shape = MaterialTheme.shapes.small) {
        Text(statusLabel(m), color = statusColor(m.status), style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp))
    }
}

// ---------- minutes (the Markdown the server writes) ----------
private fun mdInline(text: String): AnnotatedString = buildAnnotatedString {
    text.split("**").forEachIndexed { i, part ->
        if (i % 2 == 1) withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(part) } else append(part)
    }
}

@Composable
fun MinutesView(markdown: String) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        markdown.lines().forEach { line ->
            when {
                line.startsWith("# ") ->
                    Text(mdInline(line.drop(2)), style = MaterialTheme.typography.titleLarge)
                line.startsWith("## ") ->
                    Text(mdInline(line.drop(3)), style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 10.dp))
                line.startsWith("- [ ] ") -> Row {
                    Text("☐  ")
                    Text(mdInline(line.drop(6)))
                }
                line.startsWith("- ") -> Row {
                    Text("•  ")
                    Text(mdInline(line.drop(2)))
                }
                line.isNotBlank() -> Text(mdInline(line))
            }
        }
    }
}

// ---------- sharing a file with another app (mail, Drive, notes…) ----------
fun shareFile(context: Context, source: File, shareName: String, mime: String) {
    val dir = File(context.cacheDir, "share").apply { mkdirs() }
    dir.listFiles()?.forEach { it.delete() }   // don't leave old copies around
    val copy = File(dir, shareName)
    source.copyTo(copy, overwrite = true)
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", copy)
    val send = Intent(Intent.ACTION_SEND)
        .setType(mime)
        .putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(Intent.createChooser(send, null))
}

fun fileBaseName(m: Meeting): String {
    val date = SimpleDateFormat("yyyy-MM-dd_HHmm", Locale.US).format(Date(m.createdAt))
    val slug = m.displayTitle().lowercase(Locale.ROOT)
        .replace(Regex("[^\\p{L}\\p{N}]+"), "-").trim('-').take(50).ifBlank { "meeting" }
    return "${date}_$slug"
}
