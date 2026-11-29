package io.github.diegogonzalezav.meetnotes.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings as AndroidSettings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.diegogonzalezav.meetnotes.data.Prefs
import io.github.diegogonzalezav.meetnotes.net.Api
import io.github.diegogonzalezav.meetnotes.work.Jobs
import io.github.diegogonzalezav.meetnotes.work.Retention
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var url by remember { mutableStateOf(Prefs.serverUrl) }
    var testResult by remember { mutableStateOf<String?>(null) }
    var wifiOnly by remember { mutableStateOf(Prefs.wifiOnly) }
    var bitrate by remember { mutableStateOf(Prefs.bitrate) }
    var lang by remember { mutableStateOf(Prefs.defaultLang) }
    var keepAudio by remember { mutableStateOf(Prefs.keepAudio) }
    val version = remember {
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: ""
    }

    Scaffold(
        bottomBar = { NavyBottomBand() },
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Navy, titleContentColor = Color.White,
                    navigationIconContentColor = Color.White),
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Section("Your server") {
                OutlinedTextField(
                    value = url, onValueChange = { url = it; testResult = null },
                    label = { Text("Server address") },
                    placeholder = { Text("https://meetnotes.tailXXXX.ts.net") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        Prefs.serverUrl = url
                        testResult = "Testing…"
                        scope.launch {
                            testResult = withContext(Dispatchers.IO) {
                                runCatching { Api.ping(); "✓ Connected to your server" }
                                    .getOrElse { "✗ ${it.message ?: "Couldn't connect"} (is Tailscale on?)" }
                            }
                            Jobs.kickUploads(context)
                        }
                    }) { Text("Save and test") }
                }
                testResult?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                Hint("Reached only through Tailscale: keep it connected on this phone.")
            }

            Section("Upload recordings over") {
                Choice("Wi-Fi only", wifiOnly) { wifiOnly = true; Prefs.wifiOnly = true; Jobs.kickUploads(context) }
                Choice("Wi-Fi and mobile data", !wifiOnly) { wifiOnly = false; Prefs.wifiOnly = false; Jobs.kickUploads(context) }
                Hint("Recordings always wait safely on the phone until they can be sent.")
            }

            Section("Recording quality") {
                listOf(
                    16_000 to "16 kbps · smallest (about 7 MB per hour)",
                    24_000 to "24 kbps · recommended (about 11 MB per hour)",
                    32_000 to "32 kbps · (about 14 MB per hour)",
                ).forEach { (value, label) ->
                    Choice(label, bitrate == value) { bitrate = value; Prefs.bitrate = value }
                }
                Hint("Mono, 16 kHz: exactly what the transcription uses. Applies to the next recording.")
            }

            Section("Default language") {
                listOf("auto" to "Detect automatically", "en" to "English", "es" to "Español").forEach { (value, label) ->
                    Choice(label, lang == value) { lang = value; Prefs.defaultLang = value }
                }
            }

            Section("Keep audio on this phone") {
                listOf(
                    "forever" to "Always",
                    "30d" to "30 days, then delete the audio (minutes and transcript stay)",
                    "after_upload" to "Delete once it's uploaded",
                ).forEach { (value, label) ->
                    Choice(label, keepAudio == value) {
                        keepAudio = value
                        Prefs.keepAudio = value
                        Retention.apply()
                    }
                }
            }

            Section("Battery (Xiaomi and others)") {
                Hint("Set battery saver to \"No restrictions\" for MeetNotes so long recordings and " +
                    "uploads aren't stopped by the system.")
                OutlinedButton(onClick = {
                    context.startActivity(
                        Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.fromParts("package", context.packageName, null))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }) { Text("Open app settings") }
            }

            Section("Privacy") {
                Hint("Recordings go only to your own server, over Tailscale's end-to-end encryption. " +
                    "Once the minutes are on this phone they're deleted from the server. " +
                    "No analytics, no ads, no cloud backup.")
                Hint("MeetNotes $version")
            }
        }
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = Color.White), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

@Composable
private fun Choice(label: String, selected: Boolean, onSelect: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectable(selected = selected, onClick = onSelect, role = Role.RadioButton)
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(start = 8.dp))
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
