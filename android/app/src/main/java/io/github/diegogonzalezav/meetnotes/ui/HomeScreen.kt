package io.github.diegogonzalezav.meetnotes.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import io.github.diegogonzalezav.meetnotes.data.Meeting
import io.github.diegogonzalezav.meetnotes.data.MeetingStore
import io.github.diegogonzalezav.meetnotes.data.Prefs
import io.github.diegogonzalezav.meetnotes.data.Status
import io.github.diegogonzalezav.meetnotes.recorder.RecState
import io.github.diegogonzalezav.meetnotes.recorder.RecorderService
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(onOpen: (String) -> Unit, onSettings: () -> Unit) {
    val context = LocalContext.current
    val rec by RecorderService.state.collectAsState()
    val meetings by MeetingStore.meetings.collectAsState()
    val recError by RecorderService.error.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    LaunchedEffect(recError) {
        recError?.let {
            snackbar.showSnackbar(it)
            RecorderService.error.value = null
        }
    }

    val permissions = buildList {
        add(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
    }.toTypedArray()
    val askPermissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        if (result[Manifest.permission.RECORD_AUDIO] == true) RecorderService.start(context)
        else scope.launch { snackbar.showSnackbar("MeetNotes needs the microphone to record.") }
    }
    val startRecording = {
        val hasMic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (hasMic) RecorderService.start(context) else askPermissions.launch(permissions)
    }

    Scaffold(
        bottomBar = { NavyBottomBand() },
        topBar = {
            TopAppBar(
                title = { Text("MeetNotes") },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Navy, titleContentColor = Color.White, actionIconContentColor = Color.White),
                actions = { IconButton(onClick = onSettings) { Icon(Icons.Filled.Settings, "Settings") } },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        val active = rec as? RecState.Active
        val list = meetings.filter { it.status != Status.RECORDING }
        Column(Modifier.padding(padding).fillMaxSize()) {
            if (Prefs.serverUrl.isBlank()) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                ) {
                    Column(Modifier.padding(16.dp)) {
                        Text("Connect your server", style = MaterialTheme.typography.titleMedium)
                        Text("Add your MeetNotes server address in Settings. You can record now: " +
                            "recordings wait on the phone until it's set.",
                            style = MaterialTheme.typography.bodyMedium)
                        Spacer(Modifier.height(8.dp))
                        OutlinedButton(onClick = onSettings) { Text("Open Settings") }
                    }
                }
            }

            // The recorder sits in the middle of the screen. While recording it takes the whole screen.
            Box(
                Modifier.fillMaxWidth().weight(if (active != null) 1f else 0.58f),
                contentAlignment = Alignment.Center,
            ) {
                if (active == null) {
                    IdleRecorder(onStart = startRecording)
                } else {
                    ActiveRecorder(
                        rec = active,
                        meeting = meetings.find { it.id == active.meetingId },
                        onStopped = onOpen,
                    )
                }
            }

            if (active == null) {
                Text("Your meetings", style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 4.dp))
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().weight(0.42f),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (list.isEmpty()) {
                        item {
                            Text("Your meetings will appear here.",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 8.dp))
                        }
                    }
                    items(list, key = { it.id }) { m -> MeetingRow(m) { onOpen(m.id) } }
                }
            }
        }
    }
}

@Composable
private fun IdleRecorder(onStart: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Button(
            onClick = onStart,
            shape = CircleShape,
            modifier = Modifier.size(220.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Danger),
            elevation = ButtonDefaults.buttonElevation(defaultElevation = 6.dp),
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("●", fontSize = 44.sp, color = Color.White)
                Text("Record", fontSize = 26.sp, color = Color.White)
            }
        }
        Spacer(Modifier.height(14.dp))
        Text("Keeps recording with the screen off.", style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ActiveRecorder(rec: RecState.Active, meeting: Meeting?, onStopped: (String) -> Unit) {
    val context = LocalContext.current
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(rec) {
        while (true) {
            now = SystemClock.elapsedRealtime()
            delay(500)
        }
    }
    val level by RecorderService.level.collectAsState()
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(if (rec.paused) "Paused" else "● Recording", color = if (rec.paused) GoldInk else Danger,
            style = MaterialTheme.typography.titleMedium)
        Text(formatDuration(rec.elapsed(now)), fontFamily = FontFamily.Monospace, fontSize = 56.sp)
        LinearProgressIndicator(
            progress = { if (rec.paused) 0f else level },
            modifier = Modifier.fillMaxWidth().padding(vertical = 14.dp),
        )
        Button(
            onClick = {
                RecorderService.stop(context)
                onStopped(rec.meetingId)   // opens the meeting: 60 s to add context
            },
            shape = CircleShape,
            modifier = Modifier.size(180.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Danger),
            elevation = ButtonDefaults.buttonElevation(defaultElevation = 6.dp),
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("■", fontSize = 40.sp, color = Color.White)
                Text("Stop", fontSize = 24.sp, color = Color.White)
            }
        }
        Spacer(Modifier.height(12.dp))
        OutlinedButton(onClick = {
            if (rec.paused) RecorderService.resume(context) else RecorderService.pause(context)
        }) { Text(if (rec.paused) "Resume" else "Pause") }
        if (meeting != null) {
            Spacer(Modifier.height(18.dp))
            MeetingOptions(meeting)
        }
    }
}

/** Context and language for a meeting, editable until it's uploaded. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MeetingOptions(meeting: Meeting) {
    var text by remember(meeting.id) { mutableStateOf(meeting.context) }
    OutlinedTextField(
        value = text,
        onValueChange = { v ->
            text = v
            MeetingStore.update(meeting.id) { it.copy(context = v.take(500)) }
        },
        label = { Text("Context (optional)") },
        placeholder = { Text("Who's there, what it's about") },
        modifier = Modifier.fillMaxWidth(),
        maxLines = 3,
    )
    Spacer(Modifier.height(6.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Language", style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.width(4.dp))
        listOf("auto" to "Auto", "en" to "English", "es" to "Español").forEach { (code, label) ->
            FilterChip(
                selected = meeting.lang == code,
                onClick = { MeetingStore.update(meeting.id) { it.copy(lang = code) } },
                label = { Text(label) },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MeetingRow(m: Meeting, onClick: () -> Unit) {
    Card(onClick = onClick, colors = CardDefaults.cardColors(containerColor = Color.White),
        modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(m.displayTitle(), style = MaterialTheme.typography.titleMedium, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Spacer(Modifier.width(8.dp))
                StatusPill(m)
            }
            val details = listOfNotNull(
                formatDate(m.createdAt),
                m.durationMs.takeIf { it > 0 }?.let { formatDuration(it) },
                m.stage.takeIf { it.isNotBlank() && m.status != Status.READY },
            ).joinToString(" · ")
            Text(details, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}
