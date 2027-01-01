package io.github.onlyports.placebo

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import io.github.onlyports.placebo.ui.Device
import io.github.onlyports.placebo.ui.LARGEST_FILE
import io.github.onlyports.placebo.ui.res.*
import java.io.ByteArrayOutputStream
import java.io.IOException

/** What the pages need from Android. */
class Phone(private val context: Context) : Device {
    override val version: String = context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
    override val picture = Res.drawable.phone
    override val hasCamera = true
    override val hasApps = true
    override val hasAutostart = true

    override fun openAutostart() = context.startActivity(Intent(Settings.ACTION_VPN_SETTINGS))

    override fun clipboard(): String =
        context.getSystemService(ClipboardManager::class.java).primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()

    override fun copy(text: String) = context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(null, text))

    override val canShare = true

    override fun share(text: String) {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        context.startActivity(Intent.createChooser(send, null))
    }

    override fun licenses() = context.assets.open("licenses.txt").bufferedReader().readText()

    @Composable
    override fun files(onFile: (ByteArray, String) -> Unit): () -> Unit {
        val file = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) read(uri)?.let { onFile(it, nameOf(uri)) } }
        return { file.launch(arrayOf("*/*")) }
    }

    @Composable
    override fun saving(onDone: (Boolean) -> Unit): (String, ByteArray) -> Unit {
        // The system may draw this page anew while somebody looks for a folder.
        val file = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
            val data = waiting
            waiting = null
            if (uri != null) onDone(data != null && write(uri, data))
        }
        return { name, data ->
            waiting = data
            file.launch(name)
        }
    }

    override fun appsChanged() = TunnelService.reopen(context)

    /** One byte more than the core takes is enough for it to say that the file is too large. */
    fun read(uri: Uri): ByteArray? = try {
        context.contentResolver.openInputStream(uri)?.use { input ->
            val data = ByteArrayOutputStream()
            val buffer = ByteArray(64 * 1024)
            while (data.size() <= LARGEST_FILE) {
                val n = input.read(buffer)
                if (n < 0) break
                data.write(buffer, 0, n)
            }
            data.toByteArray()
        }
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) { // the other app has not allowed it
        null
    }

    private fun write(uri: Uri, data: ByteArray) = try {
        context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(data) } != null
    } catch (_: IOException) {
        false
    }

    fun nameOf(uri: Uri): String = try {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }.orEmpty()
    } catch (_: SecurityException) {
        ""
    }

    private companion object {
        /** A file that has no place yet. */
        var waiting: ByteArray? = null
    }
}
