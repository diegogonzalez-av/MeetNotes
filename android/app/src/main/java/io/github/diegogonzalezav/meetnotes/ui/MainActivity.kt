package io.github.diegogonzalezav.meetnotes.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.core.content.IntentCompat
import io.github.diegogonzalezav.meetnotes.work.Importer
import io.github.diegogonzalezav.meetnotes.work.Jobs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.concurrent.thread

class MainActivity : ComponentActivity() {

    companion object {
        const val EXTRA_MEETING = "meeting"
    }

    /** Meeting to open (from a notification or a shared file). */
    private val openRequest = MutableStateFlow<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        // White status-bar and navigation-bar icons: both sit on navy bands.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        handle(intent)
        setContent { MeetNotesTheme { AppRoot(openRequest) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    override fun onResume() {
        super.onResume()
        Jobs.kickUploads(this)
        Jobs.pollNow(this)
    }

    private fun handle(intent: Intent?) {
        intent ?: return
        intent.getStringExtra(EXTRA_MEETING)?.let { openRequest.value = it }
        if (intent.action == Intent.ACTION_SEND) {
            val uri = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java) ?: return
            intent.action = null   // don't import twice on rotation
            thread {
                val id = Importer.import(applicationContext, uri)
                runOnUiThread {
                    if (id != null) {
                        Toast.makeText(this, "Added to MeetNotes", Toast.LENGTH_SHORT).show()
                        openRequest.value = id
                    } else {
                        Toast.makeText(this, "Couldn't read that file", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }
}

@Composable
private fun AppRoot(openRequest: MutableStateFlow<String?>) {
    var screen by rememberSaveable { mutableStateOf("home") }
    val request by openRequest.collectAsState()
    LaunchedEffect(request) {
        request?.let {
            screen = "meeting:$it"
            openRequest.value = null
        }
    }
    BackHandler(enabled = screen != "home") { screen = "home" }

    when {
        screen == "settings" -> SettingsScreen(onBack = { screen = "home" })
        screen.startsWith("meeting:") ->
            DetailScreen(meetingId = screen.removePrefix("meeting:"), onBack = { screen = "home" })
        else -> HomeScreen(
            onOpen = { screen = "meeting:$it" },
            onSettings = { screen = "settings" },
        )
    }
}
