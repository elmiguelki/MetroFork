package com.metrolist.android.playback

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager

/** Listens for Spotify again after a restart of the phone or an update of the app. */
class OtherDeviceStartReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            OtherDeviceService.start(context.applicationContext)
        }
    }

    companion object {
        /** Off by default, so a phone without the feature does not start the app for nothing. */
        fun setEnabled(
            context: Context,
            enabled: Boolean,
        ) = context.packageManager.setComponentEnabledSetting(
            ComponentName(context, OtherDeviceStartReceiver::class.java),
            if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
            PackageManager.DONT_KILL_APP,
        )
    }
}
