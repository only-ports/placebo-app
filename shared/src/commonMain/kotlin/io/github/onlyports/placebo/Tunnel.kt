package io.github.onlyports.placebo

import kotlinx.coroutines.flow.StateFlow

/** The tunnel of the device. What goes through it is up to the core. */
interface Tunnel {
    val status: StateFlow<Status>

    /** The system has not opened the tunnel, or something else has closed it. */
    val isLost: StateFlow<Boolean>

    /** Counters do not wake anybody up, whoever shows them asks. */
    fun refresh()

    companion object {
        /** Is there before anything else of the app. */
        lateinit var now: Tunnel
    }
}
