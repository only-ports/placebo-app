package io.github.onlyports.placebo

import java.io.IOException
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** The tunnel of a computer. The service holds it, this only tells how it is. */
object ComputerTunnel : Tunnel {
    private val current = MutableStateFlow(Status())
    override val status: StateFlow<Status> = current
    private val lost = MutableStateFlow(false)
    override val isLost: StateFlow<Boolean> = lost
    private var isStopping = false

    /** A service that has broken down comes back without a tunnel, and everything would go past the server until somebody sees it. */
    @Volatile
    private var isWanted = false

    override fun refresh() {
        try {
            show(Engine.state(-1, 0))
        } catch (_: IOException) {
            // follow notices it too
        }
    }

    private fun show(now: Status) {
        val before = current.value.phase
        current.value = now
        if (now.phase != Phase.Off) {
            lost.value = false
            isWanted = true
        } else if (before != Phase.Off && !isStopping) lost.value = true
    }

    /** Shows every change as long as the window is open. */
    fun follow() = thread(name = "status", isDaemon = true) {
        var seen = -1
        while (true) {
            try {
                val now = Engine.state(seen, 30_000)
                show(now)
                seen = now.version
                if (now.phase == Phase.Connected) Lists.connected(now)
            } catch (_: IOException) { // the service was stopped or is being replaced
                show(Status())
                seen = -1
                Thread.sleep(1000)
                try {
                    Service.connect()
                    Engine.apply(Store.kept.value) // a new one knows nothing
                    if (isWanted) Engine.start()
                } catch (_: IOException) {
                    // once more in a second
                } catch (_: Refusal) {
                    isWanted = false // the page shows that the connection was lost
                }
            }
        }
    }

    fun start() {
        isStopping = false
        lost.value = false
        Engine.start()
        refresh()
    }

    fun stop() {
        isStopping = true
        isWanted = false
        Engine.stop()
        refresh()
    }
}
