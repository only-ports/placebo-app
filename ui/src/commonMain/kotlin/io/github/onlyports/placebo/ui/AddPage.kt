package io.github.onlyports.placebo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.unit.dp
import io.github.onlyports.placebo.Problem
import io.github.onlyports.placebo.ui.res.*

@Composable
fun AddPage(problem: Problem?, onAdd: (String) -> Boolean, onFile: (ByteArray, String) -> Unit, onBack: () -> Unit, onGo: (Place) -> Unit) {
    Page(stringResource(Res.string.add), onBack) {
        Column {
            Unfold(problem) { Notice(say(it), Modifier.padding(bottom = 16.dp), isDanger = true) }
            AddWays(onAdd, onFile, onGo) {}
        }
    }
}

/** The ways in which a server comes to the app. onRefused is called when the text had none. */
@Composable
fun AddWays(onAdd: (String) -> Boolean, onFile: (ByteArray, String) -> Unit, onGo: (Place) -> Unit, onRefused: () -> Unit) {
    val device = LocalDevice.current
    val openFile = device.files(onFile)
    Block {
        ListRow(stringResource(Res.string.link), start = { Mark(Res.drawable.link) }, below = { Chips("placebo://", "vless://") })
        Button(
            stringResource(Res.string.paste), { if (!onAdd(device.clipboard())) onRefused() },
            Modifier.padding(start = edge, end = edge, bottom = edge).fillMaxWidth(), Kind.Main, Res.drawable.paste,
        )
        Line()
        if (device.hasCamera) {
            ListRow(stringResource(Res.string.scan), start = { Mark(Res.drawable.scan) }, onClick = { onGo(Place.Scan) }) { Icon(Res.drawable.next, color = colors.text3, size = 18.dp) }
            Line()
        }
        ListRow(stringResource(Res.string.file), start = { Mark(Res.drawable.file) }, below = { Chips("AmneziaWG", "WireGuard", "ZIP") }, onClick = openFile) {
            Icon(Res.drawable.next, color = colors.text3, size = 18.dp)
        }
    }
}

@Composable
private fun Chips(vararg texts: String) = FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
    for (t in texts) Chip(t, isData = true)
}
