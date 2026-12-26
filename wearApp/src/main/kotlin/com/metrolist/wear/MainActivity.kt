package com.metrolist.wear

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import com.metrolist.wear.download.DownloadWorker
import com.metrolist.wear.playback.PlaybackClient
import com.metrolist.wear.sync.SyncManager
import com.metrolist.wear.ui.WatchUi
import kotlinx.coroutines.flow.MutableStateFlow
import org.koin.android.ext.android.inject

class MainActivity : ComponentActivity() {
    private val sync by inject<SyncManager>()
    private val playback by inject<PlaybackClient>()
    private val openPlayer = MutableStateFlow(false)
    private val requestNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            openPlayer.value = intent.action == ACTION_PLAYER
            // The watch face shortcut to the player is a notification.
            if (Build.VERSION.SDK_INT >= 33) requestNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        setContent { WatchUi(openPlayer) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == ACTION_PLAYER) openPlayer.value = true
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
    }
}
