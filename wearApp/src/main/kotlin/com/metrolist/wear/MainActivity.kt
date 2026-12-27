package com.metrolist.wear

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.metrolist.wear.download.DownloadWorker
import com.metrolist.wear.playback.PlaybackClient
import com.metrolist.wear.sync.PhonePlayback
import com.metrolist.wear.sync.SyncManager
import com.metrolist.wear.ui.Navigator
import com.metrolist.wear.ui.WatchUi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject

class MainActivity : ComponentActivity() {
    private val sync by inject<SyncManager>()
    private val playback by inject<PlaybackClient>()
    private val phonePlayback by inject<PhonePlayback>()
    private val requestedScreen = MutableStateFlow<String?>(null)
    private val requestNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            open(intent)
            // The watch face shortcut to the player is a notification.
            if (Build.VERSION.SDK_INT >= 33) requestNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        lifecycleScope.launch { repeatOnLifecycle(Lifecycle.State.STARTED) { phonePlayback.observe() } }
        setContent { WatchUi(requestedScreen) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        open(intent)
    }

    private fun open(intent: Intent) {
        intent.screen()?.let { requestedScreen.value = it }
    }

    private fun Intent.screen(): String? =
        when (action) {
            ACTION_PLAYER, Intent.ACTION_VIEW -> Navigator.PLAYER
            ACTION_REMOTE_MEDIA -> Navigator.REMOTE
            else -> null
        }

    override fun onStart() {
        super.onStart()
        playback.connect()
        sync.request()
        DownloadWorker.enqueue(this)
    }

    override fun onStop() {
        playback.disconnect()
        super.onStop()
    }

    companion object {
        const val ACTION_PLAYER = "com.metrolist.wear.PLAYER"

        /** Defined by Wear OS 7 for an app whose phone version plays. */
        private const val ACTION_REMOTE_MEDIA = "com.google.wear.services.media.action.REMOTE_MEDIA_ACTIVITY"
    }
}
