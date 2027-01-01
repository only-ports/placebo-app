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
import android.os.Process
import android.service.quicksettings.TileService
import android.util.Log
import androidx.annotation.RequiresApi
import java.net.InetAddress
import java.net.InetSocketAddress
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Holds the tunnel of the device open. What goes through it is up to the core. */
class TunnelService : VpnService() {
    companion object : Tunnel {
        private const val STOP = "stop"
        private const val REOPEN = "reopen"
        private const val CHANNEL = "state"
        private const val NOTIFICATION = 1
        private val local = listOf("10.0.0.0" to 8, "172.16.0.0" to 12, "192.168.0.0" to 16)

        private val current = MutableStateFlow(Status())
        override val status: StateFlow<Status> = current

        /** The system has not opened the tunnel, or another VPN has taken it. */
        private val lost = MutableStateFlow(false)
        override val isLost: StateFlow<Boolean> = lost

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
        override fun refresh() {
            if (isRunning) current.value = Engine.state(-1, 0)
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
        val wanted = Engine.tunnel()
        val kept = Store.kept.value
        if (kept.servers.isEmpty()) return false
        try {
            val builder = Builder().setSession(getString(R.string.app_name)).setMtu(wanted.mtu).addDnsServer(wanted.dns)
                .addRoute("0.0.0.0", 0).addRoute("::", 0)
                .setConfigureIntent(open(MainActivity::class.java))
            for (address in wanted.addresses) builder.addAddress(address.substringBefore("/"), address.substringAfter("/").toInt())
            val hasList = builder.choose(kept)
            if (Build.VERSION.SDK_INT >= 29) builder.setMetered(false)
            if (Build.VERSION.SDK_INT >= 33) {
                for ((address, size) in local) builder.excludeRoute(IpPrefix(InetAddress.getByName(address), size))
            }
            val tunnel = builder.establish() ?: return false
            Core.guard = if (hasList && Build.VERSION.SDK_INT >= 29) ::mayEnter else null
            Core.start(tunnel.detachFd())
            return true
        } catch (e: RuntimeException) {
            Log.w("placebo", "the tunnel does not open", e)
            return false
        }
    }

    /**
     * An application that is kept out can still bind a socket to the interface of the tunnel, to find out the address of the server.
     * The system tells the owners only of those connections that belong here.
     */
    @RequiresApi(29)
    private fun mayEnter(protocol: Int, from: InetSocketAddress, to: InetSocketAddress): Boolean = try {
        getSystemService(ConnectivityManager::class.java).getConnectionOwnerUid(protocol, from, to) != Process.INVALID_UID
    } catch (e: RuntimeException) { // another VPN has just taken the place of this one
        Log.w("placebo", "nobody knows whose connection it is", e)
        false
    }

    /**
     * Tells the system which applications go into the tunnel. The app itself never does, or it would go around in a circle.
     * Returns whether there are others that do not.
     */
    private fun Builder.choose(kept: Kept): Boolean {
        fun each(apps: Set<String>, add: (String) -> Unit) = apps.count {
            try {
                add(it)
                true
            } catch (_: PackageManager.NameNotFoundException) {
                false // it was removed from the phone
            }
        }
        // The system takes one of the two lists. An empty one of the first kind would mean everything, the app too.
        if (kept.isOnlySome && each(kept.someApps - packageName) { addAllowedApplication(it) } > 0) return true
        addDisallowedApplication(packageName)
        return !kept.isOnlySome && each(kept.apps) { addDisallowedApplication(it) } > 0
    }

    /** Shows every change of the status until the service stops. */
    private fun follow() = thread(name = "status") {
        var seen = -1
        while (isRunning) {
            val now = Engine.state(seen, 60_000)
            if (!isRunning) break
            if (now.version != seen && now.phase != Phase.Off) { // it is off for a moment while the tunnel opens anew
                current.value = now
                show(now)
            }
            seen = now.version
            if (now.phase == Phase.Connected) Lists.connected(now)
        }
    }

    private fun open(screen: Class<*>) = PendingIntent.getActivity(this, 0, Intent(this, screen), PendingIntent.FLAG_IMMUTABLE)

    private fun show(now: Status) {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.channel), NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 1, Intent(this, TunnelService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        val server = Store.kept.value.servers.find { it.id == now.server }?.title
        val notification = Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.mark)
            .setContentTitle(getString(nameOf(now.phase))).setContentText(server)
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

/** For the parts that the system draws. The pages take the same texts in their own way. */
fun nameOf(phase: Phase): Int = when (phase) {
    Phase.Off -> R.string.phase_off
    Phase.Connecting -> R.string.phase_connecting
    Phase.Connected -> R.string.phase_connected
    Phase.Waiting -> R.string.phase_waiting
    Phase.NoNetwork -> R.string.phase_no_network
}
