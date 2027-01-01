package io.github.onlyports.placebo

import androidx.compose.runtime.Composable
import io.github.onlyports.placebo.ui.Device
import io.github.onlyports.placebo.ui.LARGEST_FILE
import io.github.onlyports.placebo.ui.res.*
import java.awt.FileDialog
import java.awt.Frame
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path as FilePath
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions

/** What the pages need from a computer. */
class Computer(private val window: () -> Frame?) : Device {
    override val version = System.getProperty("placebo.version").orEmpty()
    override val picture = Res.drawable.computer
    override val hasCamera = false
    override val hasApps = false
    override val hasAutostart = false
    override fun openAutostart() = Unit

    override fun clipboard(): String = try {
        Toolkit.getDefaultToolkit().systemClipboard.getData(DataFlavor.stringFlavor) as String
    } catch (_: Exception) {
        "" // a picture, or nothing
    }

    override val canShare = false
    override fun share(text: String) = copy(text)
    override fun copy(text: String) = Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null)
    override fun licenses() = javaClass.getResourceAsStream("/licenses.txt")?.use { it.readBytes().decodeToString() }.orEmpty()

    @Composable
    override fun files(onFile: (ByteArray, String) -> Unit): () -> Unit = {
        val dialog = FileDialog(window(), "Placebo", FileDialog.LOAD)
        dialog.isVisible = true // returns when something was chosen
        dialog.files.firstOrNull()?.let { dataOf(it)?.let { data -> onFile(data, it.name) } }
    }

    @Composable
    override fun saving(onDone: (Boolean) -> Unit): (String, ByteArray) -> Unit = { name, data ->
        val dialog = FileDialog(window(), "Placebo", FileDialog.SAVE)
        dialog.file = name
        dialog.isVisible = true
        dialog.files.firstOrNull()?.let { onDone(save(it.toPath(), data)) }
    }
}

/** One byte more than the core takes is enough for it to say that the file is too large. */
private fun dataOf(file: File): ByteArray? = try {
    file.inputStream().use { it.readNBytes(LARGEST_FILE + 1) }
} catch (_: IOException) {
    null
}

/** There may be keys inside, so the file is for this user only. */
private fun save(file: FilePath, data: ByteArray) = try {
    Files.write(file, data)
    if (Os.now != Os.Windows) Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"))
    true
} catch (_: IOException) {
    false
} catch (_: UnsupportedOperationException) {
    true // a disk without rights, like most sticks
}

/** A file in the folder for settings of this user. Nobody else can read it, because it holds secrets. */
class SettingsFile(private val folder: FilePath = usual()) : Drawer {
    private val file = folder.resolve("settings.json")

    override fun read(): String? = if (Files.exists(file)) Files.readString(file) else null

    override fun write(text: String) {
        Files.createDirectories(folder)
        val fresh = if (Os.now == Os.Windows) Files.createTempFile(folder, "settings", ".new") // the folder is private there
        else Files.createTempFile(folder, "settings", ".new", PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
        try {
            Files.writeString(fresh, text)
            Files.move(fresh, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } finally {
            Files.deleteIfExists(fresh)
        }
    }

    private companion object {
        fun usual(): FilePath {
            val home = System.getProperty("user.home")
            return when (Os.now) {
                Os.Mac -> FilePath.of(home, "Library", "Application Support", "Placebo")
                Os.Windows -> FilePath.of(System.getenv("APPDATA") ?: "$home\\AppData\\Roaming", "Placebo")
                Os.Linux -> FilePath.of(System.getenv("XDG_CONFIG_HOME") ?: "$home/.config", "placebo")
            }
        }
    }
}
