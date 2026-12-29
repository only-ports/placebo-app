package io.github.onlyports.placebo

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.IpPrefix
import android.net.Network
import android.net.VpnService
import android.os.Build
import android.service.quicksettings.TileService
import android.util.Log
import java.net.InetAddress
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Holds the tunnel of the device open. What goes through it is up to the core. */
class TunnelService : VpnService() {
    companion object {
        private const val STOP = "stop"
        private const val REOPEN = "reopen"
        private const val CHANNEL = "state"
        private const val NOTIFICATION = 1
        private val local = listOf("10.0.0.0" to 8, "172.16.0.0" to 12, "192.168.0.0" to 16)

        private val current = MutableStateFlow(Status())
        val status: StateFlow<Status> = current

        /** The system has not opened the tunnel, or another VPN has taken it. */
        private val lost = MutableStateFlow(false)
        val isLost: StateFlow<Boolean> = lost

        fun start(context: Context) {
            context.startForegroundService(Intent(context, TunnelService::class.java))
        }

        fun stop(context: Context) {
            if (current.value.phase != Phase.Off) context.startService(Intent(context, TunnelService::class.java).setAction(STOP))
        }

        /** For what is fixed when the tunnel opens. */
        fun reopen(context: Context) {
            if (current.value.phase != Phase.Off) context.startService(Intent(context, TunnelService::class.java).setAction(REOPEN))
        }

        /** Counters do not wake anybody up, whoever shows them asks. */
        fun refresh() {
            if (isRunning) current.value = Core.state(-1, 0)
        }

        @Volatile
        private var isRunning = false
    }

    private var network: Network? = null
    private val networks = object : ConnectivityManager.NetworkCallback() {
        // This app is outside of its own tunnel, so it sees the real network here.
        override fun onAvailable(now: Network) {
            if (network != now) Core.moved(true)
            network = now
        }

        override fun onLost(old: Network) {
            if (network == old) {
                network = null
                Core.moved(false)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when {
            intent?.action == STOP -> {
                shutdown()
                return START_NOT_STICKY
            }
            isRunning && intent?.action != REOPEN -> return START_STICKY
        }
        if (!isRunning) show(Status(phase = Phase.Connecting)) // the system wants to see it soon
        val isOpen = open()
        lost.value = !isOpen
        if (!isOpen) {
            shutdown()
            return START_NOT_STICKY
        }
        if (!isRunning) {
            isRunning = true
            val connectivity = getSystemService(ConnectivityManager::class.java)
            network = connectivity.activeNetwork
            Core.moved(network != null)
            connectivity.registerDefaultNetworkCallback(networks)
            follow()
        }
        return START_STICKY
    }

    private fun open(): Boolean {
        val wanted = Core.tunnel()
        val kept = Store.kept.value
        if (kept.servers.isEmpty()) return false
        try {
            val builder = Builder().setSession(getString(R.string.app_name)).setMtu(wanted.mtu).addDnsServer(wanted.dns)
                .addRoute("0.0.0.0", 0).addRoute("::", 0).addDisallowedApplication(packageName)
                .setConfigureIntent(open(MainActivity::class.java))
            for (address in wanted.addresses) builder.addAddress(address.substringBefore("/"), address.substringAfter("/").toInt())
            for (app in kept.apps) {
                try {
                    builder.addDisallowedApplication(app)
                } catch (_: PackageManager.NameNotFoundException) {
                    // it was removed from the phone
                }
            }
            if (Build.VERSION.SDK_INT >= 29) builder.setMetered(false)
            if (Build.VERSION.SDK_INT >= 33) {
                for ((address, size) in local) builder.excludeRoute(IpPrefix(InetAddress.getByName(address), size))
            }
            Core.start((builder.establish() ?: return false).detachFd())
            return true
        } catch (e: RuntimeException) {
            Log.w("placebo", "the tunnel does not open", e)
            return false
        }
    }

    /** Shows every change of the status until the service stops. */
    private fun follow() = thread(name = "status") {
        var seen = -1
        while (isRunning) {
            val now = Core.state(seen, 60_000)
            if (!isRunning) break
            if (now.version != seen && now.phase != Phase.Off) { // it is off for a moment while the tunnel opens anew
                current.value = now
                show(now)
            }
            seen = now.version
            if (now.phase == Phase.Connected) Lists.connected(now.server)
        }
    }

    private fun open(screen: Class<*>) = PendingIntent.getActivity(this, 0, Intent(this, screen), PendingIntent.FLAG_IMMUTABLE)

    private fun show(now: Status) {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.channel), NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 1, Intent(this, TunnelService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        val server = Store.kept.value.servers.find { it.id == now.server }?.title
        val notification = Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.mark)
            .setContentTitle(getString(textOf(now.phase))).setContentText(server)
            .setContentIntent(open(MainActivity::class.java)).setOngoing(true).setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null, getString(R.string.disconnect), stop).build()).build()
        if (isRunning) {
            manager.notify(NOTIFICATION, notification)
        } else if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED)
        } else {
            startForeground(NOTIFICATION, notification)
        }
        if (!isRunning) current.value = now
        TileService.requestListeningState(this, ComponentName(this, Tile::class.java))
    }

    /** The system keeps the service while the tunnel is open, so that is closed first. */
    private fun shutdown() {
        if (isRunning) {
            isRunning = false
            getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(networks)
        }
        Core.stop()
        current.value = Status()
        stopForeground(STOP_FOREGROUND_REMOVE)
        TileService.requestListeningState(this, ComponentName(this, Tile::class.java))
        stopSelf()
    }

    override fun onRevoke() {
        lost.value = true
        shutdown()
    }

    override fun onDestroy() {
        if (isRunning) shutdown()
        super.onDestroy()
    }
}
