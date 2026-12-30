package io.github.onlyports.placebo.ui

import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.onlyports.placebo.Place
import io.github.onlyports.placebo.Problem
import io.github.onlyports.placebo.R
import io.github.onlyports.placebo.say
import java.io.IOException

private const val LARGEST_FILE = 256 * 1024

@Composable
fun AddPage(problem: Problem?, onAdd: (String, String) -> Boolean, onBack: () -> Unit, onGo: (Place) -> Unit) {
    val context = LocalContext.current
    Page(stringResource(R.string.add), onBack) {
        Column {
            Unfold(problem) { Notice(context.say(it), Modifier.padding(bottom = 16.dp), isDanger = true) }
            AddWays(onAdd, onGo) {}
        }
    }
}

/** The ways in which a server comes to the phone. onRefused is called when the text had none. */
@Composable
fun AddWays(onAdd: (String, String) -> Boolean, onGo: (Place) -> Unit, onRefused: () -> Unit) {
    val context = LocalContext.current
    val file = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && !onAdd(context.textOf(uri), context.nameOf(uri))) onRefused()
    }
    Block {
        ListRow(stringResource(R.string.link), start = { Mark(R.drawable.link) }, below = { Chips("placebo://", "vless://") })
        Button(
            stringResource(R.string.paste), { if (!onAdd(context.clipboard(), "")) onRefused() },
            Modifier.padding(start = edge, end = edge, bottom = edge).fillMaxWidth(), Kind.Main, R.drawable.paste,
        )
        Line()
        ListRow(stringResource(R.string.scan), start = { Mark(R.drawable.scan) }, onClick = { onGo(Place.Scan) }) { Icon(R.drawable.next, color = colors.text3, size = 18.dp) }
        Line()
        ListRow(stringResource(R.string.file), start = { Mark(R.drawable.file) }, below = { Chips("AmneziaWG", "WireGuard") }, onClick = { file.launch(arrayOf("*/*")) }) {
            Icon(R.drawable.next, color = colors.text3, size = 18.dp)
        }
    }
}

@Composable
private fun Chips(vararg texts: String) = FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
    for (t in texts) Chip(t, isData = true)
}

private fun Context.clipboard(): String =
    getSystemService(ClipboardManager::class.java).primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()

private fun Context.textOf(uri: Uri): String = try {
    contentResolver.openInputStream(uri)?.use { input ->
        val data = ByteArray(LARGEST_FILE)
        var size = 0
        while (size < data.size) {
            val n = input.read(data, size, data.size - size)
            if (n < 0) break
            size += n
        }
        data.decodeToString(0, size)
    }.orEmpty()
} catch (_: IOException) {
    ""
}

/** The name of a file without its end, "warsaw-1" for "warsaw-1.conf". */
private fun Context.nameOf(uri: Uri): String = contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
    if (it.moveToFirst()) it.getString(0)?.substringBeforeLast(".") else null
}.orEmpty()
