package io.github.onlyports.placebo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.unit.dp
import io.github.onlyports.placebo.Kept
import io.github.onlyports.placebo.ui.res.*
import io.github.onlyports.placebo.Server
import io.github.onlyports.placebo.Store
import io.github.onlyports.placebo.protocolName

@Composable
fun ServerPage(kept: Kept, server: Server?, checks: Checks, onBack: () -> Unit) {
    if (server == null) { // it has just been deleted
        LaunchedEffect(Unit) { onBack() }
        return
    }
    val device = LocalDevice.current
    var title by remember { mutableStateOf(server.title) }
    var isNaming by remember { mutableStateOf(false) }
    var isAsking by remember { mutableStateOf(false) }
    var isCopied by remember { mutableStateOf(false) }
    LaunchedEffect(isCopied) {
        delay(2000)
        isCopied = false
    }

    Page(stringResource(Res.string.new_server), onBack) {
        Block {
            Row(Modifier.padding(edge, edge, 4.dp, edge), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                ProtocolMark(server.protocol)
                Text(server.title, Modifier.weight(1f), Type.title)
                IconButton(if (isNaming) Res.drawable.check else Res.drawable.edit, stringResource(Res.string.rename)) { isNaming = !isNaming }
            }
            Unfold(isNaming) {
                Input(title, { text ->
                    title = text
                    if (text.isNotBlank()) Store.change { kept -> kept.copy(servers = kept.servers.map { if (it.id == server.id) it.copy(title = text.trim(), isNamed = true) else it }) }
                }, stringResource(Res.string.name), Modifier.padding(start = edge, end = edge, bottom = edge)) { isNaming = false }
            }
            Line()
            Column(Modifier.padding(edge, 8.dp)) {
                Fact(Res.string.protocol) { Chip(protocolName(server.protocol)) }
                Fact(Res.string.address) { Address(server.address) }
                kept.lists[server.list]?.let { known ->
                    if (known.until.isNotEmpty()) Fact(Res.string.until) { Chip(longDate(known.until), Res.drawable.calendar) }
                    Fact(Res.string.updates) { Text(dateAndTime(known.at), style = Type.small, color = colors.text2) }
                }
            }
        }
        Block {
            val checked = checks[server]
            FlowRow(Modifier.fillMaxWidth().padding(edge, 12.dp), Arrangement.SpaceBetween, Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                Change(checked) {
                    Row(Modifier.padding(end = 12.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                        when (it) {
                            is Checked.Works -> {
                                Dot(colors.good)
                                Text(stringResource(Res.string.took, it.took), style = Type.heading)
                                if (it.by.isNotEmpty()) Chip(it.by, isData = true)
                            }
                            is Checked.Fails -> Text(stringResource(Res.string.fails), style = Type.strong, color = colors.danger)
                            Checked.Running -> Text(stringResource(Res.string.checking), color = colors.text2)
                            null -> Text(stringResource(Res.string.not_checked), color = colors.text3)
                        }
                    }
                }
                Button(stringResource(Res.string.check), { checks.run(server) }, icon = Res.drawable.pulse, isBusy = checked == Checked.Running)
            }
            Unfold((checked as? Checked.Fails)?.problem) { Notice(say(it), Modifier.padding(start = edge, end = edge, bottom = edge), isDanger = true) }
        }
        Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
            FlowRow(Modifier, Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp)) {
                if (device.canShare) Button(stringResource(Res.string.share), { device.share(server.text) }, Modifier.weight(1f), icon = Res.drawable.share)
                else Button(stringResource(if (isCopied) Res.string.copied else Res.string.copy), {
                    device.share(server.text)
                    isCopied = true
                }, Modifier.weight(1f), icon = if (isCopied) Res.drawable.check else Res.drawable.copy)
                Button(stringResource(Res.string.delete), { isAsking = true }, Modifier.weight(1f), Kind.Danger, Res.drawable.trash)
            }
            Text(stringResource(Res.string.share_about), style = Type.small, color = colors.text3)
        }
    }
    if (isAsking) {
        Ask(stringResource(Res.string.delete_title, server.title), stringResource(if (server.list.isNotEmpty() && kept.servers.count { it.list == server.list } > 1) Res.string.delete_listed else Res.string.delete_about), stringResource(Res.string.delete), {
            isAsking = false
            Store.remove(server.id)
        }) { isAsking = false }
    }
}

@Composable
private fun Fact(name: StringResource, value: @Composable () -> Unit) {
    FlowRow(Modifier.fillMaxWidth().padding(vertical = 7.dp), Arrangement.SpaceBetween, Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
        Text(stringResource(name), Modifier.padding(end = 12.dp), color = colors.text2)
        value()
    }
}
