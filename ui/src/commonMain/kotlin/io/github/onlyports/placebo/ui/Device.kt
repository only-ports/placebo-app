package io.github.onlyports.placebo.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import org.jetbrains.compose.resources.DrawableResource

/** What every system does in its own way. Pages that a system does not have are not offered. */
interface Device {
    val version: String

    /** What stands at the beginning of the way: a phone or a computer. */
    val picture: DrawableResource
    val hasCamera: Boolean
    val hasApps: Boolean

    /** The system can connect by itself, and there is a page of its settings for that. */
    val hasAutostart: Boolean

    fun openAutostart()
    fun clipboard(): String

    fun copy(text: String)

    /** Without a way to share, a text is copied. */
    val canShare: Boolean
    fun share(text: String)
    fun licenses(): String

    /** Returns what opens the choice of a file. */
    @Composable
    fun files(onFile: (data: ByteArray, name: String) -> Unit): () -> Unit

    /** Returns what asks where to put a new file. It tells whether that has worked, and nothing when somebody has changed their mind. */
    @Composable
    fun saving(onDone: (Boolean) -> Unit): (name: String, data: ByteArray) -> Unit

    /** Another choice of applications, which some systems need to know before the tunnel opens. */
    fun appsChanged() = Unit
}

val LocalDevice = staticCompositionLocalOf<Device> { error("there is no device") }

/** The largest file that the core opens. */
const val LARGEST_FILE = 4 * 1024 * 1024

// Dates and numbers as people write them in the language of the system. The times are in milliseconds since 1970.
expect fun longDate(time: Long): String

/** "2027-03-01" */
expect fun longDate(day: String): String
expect fun dateAndTime(time: Long): String
expect fun hourAndMinute(time: Long): String
expect fun decimal(value: Double, digits: Int): String

/** A name of a site with the letters of its language. */
expect fun readable(site: String): String
