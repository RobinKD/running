package com.running.tracker

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.content.IntentCompat
import com.running.tracker.data.ActivityStore
import com.running.tracker.data.Importer
import com.running.tracker.friends.DeepLinks
import com.running.tracker.ui.RunningApp
import com.running.tracker.ui.RunningTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) handleIncomingFiles(intent)
        val store = ActivityStore(applicationContext)
        setContent {
            RunningTheme {
                RunningApp(store)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingFiles(intent)
    }

    /** Files opened with, or shared to, Running are queued for import. */
    private fun handleIncomingFiles(intent: Intent?) {
        // Health Connect asks the app to explain how it uses health data.
        if (intent?.action == "androidx.health.ACTION_SHOW_PERMISSIONS_RATIONALE" ||
            intent?.action == "android.intent.action.VIEW_PERMISSION_USAGE"
        ) {
            com.running.tracker.health.HealthRationale.show.value = true
            return
        }
        // Friend links (running://friend, running://request) are handled by the Friends screen.
        if (intent?.action == Intent.ACTION_VIEW && intent.data?.scheme == "running") {
            intent.data?.let { DeepLinks.pending.value = it }
            return
        }
        val uris: List<Uri> = when (intent?.action) {
            Intent.ACTION_VIEW -> listOfNotNull(intent.data)
            Intent.ACTION_SEND ->
                listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE ->
                IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            else -> emptyList()
        }
        if (uris.isNotEmpty()) Importer.pending.value = uris
    }
}
