package io.github.diegogonzalezav.meetnotes.ui

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.work.ExistingWorkPolicy
import io.github.diegogonzalezav.meetnotes.data.Meeting
import io.github.diegogonzalezav.meetnotes.data.MeetingStore
import io.github.diegogonzalezav.meetnotes.data.Status
import io.github.diegogonzalezav.meetnotes.net.Api
import io.github.diegogonzalezav.meetnotes.work.Jobs
import kotlinx.coroutines.delay
import kotlin.concurrent.thread

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DetailScreen(meetingId: String, onBack: () -> Unit) {
    val context = LocalContext.current
    val meetings by MeetingStore.meetings.collectAsState()
    val m = meetings.find { it.id == meetingId }
    if (m == null) {
        LaunchedEffect(Unit) { onBack() }
        return
    }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var confirmDelete by remember { mutableStateOf(false) }
    val summary = remember(m.id, m.status) {
        MeetingStore.summaryFile(m.id).takeIf { it.exists() }?.readText().orEmpty()
    }
    val transcript = remember(m.id, m.status) {
        MeetingStore.transcriptFile(m.id).takeIf { it.exists() }?.readText().orEmpty()
    }
    val audio = MeetingStore.audio(m)

    Scaffold(
        bottomBar = { NavyBottomBand() },
        topBar = {
            TopAppBar(
                title = { Text(m.displayTitle(), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Navy, titleContentColor = Color.White,
                    navigationIconContentColor = Color.White, actionIconContentColor = Color.White),
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                },
                actions = {
                    if (m.status != Status.UPLOADING) {
                        IconButton(onClick = { confirmDelete = true }) { Icon(Icons.Filled.Delete, "Delete") }
                    }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatusPill(m)
                Text(
                    listOfNotNull(
                        formatDate(m.createdAt),
                        m.durationMs.takeIf { it > 0 }?.let { formatDuration(it) },
                        when (m.language) { "en" -> "English"; "es" -> "Español"; else -> null },
                    ).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            when (m.status) {
                Status.RECORDING -> Text("Finishing the recording…")
                Status.WAITING_UPLOAD -> {
                    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
                    LaunchedEffect(m.holdUntil) {
                        while (now < m.holdUntil) {
                            delay(500)
                            now = System.currentTimeMillis()
                        }
                    }
                    val secondsLeft = ((m.holdUntil - now + 999) / 1000).coerceAtLeast(0)
                    Text(
                        if (secondsLeft > 0) "Sending in $secondsLeft s. Add context or choose the language first, if you like."
                        else m.stage.ifBlank { "Waiting to upload." }
                    )
                    MeetingOptions(m)
                    Button(onClick = {
                        MeetingStore.update(m.id) { it.copy(holdUntil = 0) }
                        Jobs.enqueueUpload(context, m.id, policy = ExistingWorkPolicy.REPLACE)
                    }) { Text("Send now") }
                }
                Status.UPLOADING -> {
                    Text("Uploading to your server…")
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                Status.PROCESSING -> {
                    Text(m.stage.ifBlank { "Processing on your server…" })
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text("You can close the app; you'll get a notification when it's ready.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedButton(onClick = { Jobs.pollNow(context) }) { Text("Check now") }
                }
                Status.FAILED -> {
                    Text(m.error.ifBlank { "Something went wrong." }, color = Danger)
                    if (audio != null || m.serverJobId != null) {
                        Button(onClick = { tryAgain(context, m) }) { Text("Try again") }
                    }
                }
                Status.READY -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            shareFile(context, MeetingStore.summaryFile(m.id), "${fileBaseName(m)}_minutes.md", "text/plain")
                        }) { Text("Share minutes") }
                        OutlinedButton(onClick = {
                            shareFile(context, MeetingStore.transcriptFile(m.id), "${fileBaseName(m)}_transcript.txt", "text/plain")
                        }) { Text("Share transcript") }
                    }
                    TabRow(selectedTabIndex = tab, containerColor = Color.Transparent) {
                        Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("Minutes") })
                        Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("Transcript") })
                    }
                    Card(colors = CardDefaults.cardColors(containerColor = Color.White), modifier = Modifier.fillMaxWidth()) {
                        SelectionContainer(Modifier.padding(16.dp)) {
                            if (tab == 0) MinutesView(summary)
                            else Text(transcript, fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 19.sp)
                        }
                    }
                    Text(
                        if (m.serverDeleted) "Stored only on this phone: already deleted from your server."
                        else "Saved on this phone. It will be deleted from your server shortly.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Spacer(Modifier.height(4.dp))
            when {
                audio != null -> OutlinedButton(onClick = {
                    val ext = audio.extension
                    shareFile(context, audio, "${fileBaseName(m)}.$ext", if (ext == "ogg") "audio/ogg" else "audio/mp4")
                }) { Text("Share audio (${formatSize(audio.length())})") }
                m.audioDeleted -> Text("The audio has been removed from this phone (see Settings).",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete this meeting?") },
            text = { Text("The audio, minutes and transcript are deleted from this phone and from your server.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    deleteMeeting(context, m)
                    onBack()
                }, colors = ButtonDefaults.textButtonColors(contentColor = Danger)) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
}

private fun tryAgain(context: Context, m: Meeting) {
    val oldJob = m.serverJobId
    if (MeetingStore.audio(m) != null) {
        // Send the phone's copy again as a new server job.
        MeetingStore.update(m.id) {
            it.copy(status = Status.WAITING_UPLOAD, uploadRound = it.uploadRound + 1,
                serverJobId = null, error = "", stage = "")
        }
        Jobs.enqueueUpload(context, m.id, policy = ExistingWorkPolicy.REPLACE)
        if (oldJob != null) thread { runCatching { Api.delete(oldJob) } }
    } else if (oldJob != null) {
        // The audio only exists on the server (Settings: delete after upload).
        thread {
            try {
                Api.retry(oldJob)
                MeetingStore.update(m.id) { it.copy(status = Status.PROCESSING, error = "", stage = "Queued again") }
                Jobs.schedulePoll(context, 1)
            } catch (e: Exception) {
                MeetingStore.update(m.id) { it.copy(error = "Couldn't retry: ${e.message}") }
            }
        }
    }
}

private fun deleteMeeting(context: Context, m: Meeting) {
    val jobId = m.serverJobId
    Jobs.cancelUpload(context, m.id)
    MeetingStore.delete(m.id)
    if (jobId != null && !m.serverDeleted) thread { runCatching { Api.delete(jobId) } }
}
