package io.github.onlyports.placebo

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.service.quicksettings.Tile as Shown
import android.service.quicksettings.TileService

/** The button in the quick settings. */
class Tile : TileService() {
    override fun onStartListening() {
        val phase = TunnelService.status.value.phase
        qsTile?.apply {
            state = if (phase == Phase.Off) Shown.STATE_INACTIVE else Shown.STATE_ACTIVE
            if (Build.VERSION.SDK_INT >= 29) subtitle = getString(textOf(phase))
            updateTile()
        }
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    override fun onClick() {
        when {
            TunnelService.status.value.phase != Phase.Off -> TunnelService.stop(this)
            Store.kept.value.servers.isNotEmpty() && VpnService.prepare(this) == null -> TunnelService.start(this)
            else -> { // something has to be done by hand first
                val intent = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (Build.VERSION.SDK_INT >= 34) {
                    startActivityAndCollapse(PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE))
                } else {
                    @Suppress("DEPRECATION")
                    startActivityAndCollapse(intent)
                }
            }
        }
    }
}
