package io.github.onlyports.placebo.ui

import android.content.Intent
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.onlyports.placebo.Kept
import io.github.onlyports.placebo.R
import io.github.onlyports.placebo.Server
import io.github.onlyports.placebo.Store
import io.github.onlyports.placebo.protocolName
import io.github.onlyports.placebo.say
import java.text.DateFormat
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Date

@Composable
fun ServerPage(kept: Kept, server: Server?, checks: Checks, onBack: () -> Unit) {
    if (server == null) { // it has just been deleted
        LaunchedEffect(Unit) { onBack() }
        return
    }
    val context = LocalContext.current
    var title by remember { mutableStateOf(server.title) }
    var isNaming by remember { mutableStateOf(false) }
    var isAsking by remember { mutableStateOf(false) }

    Page(stringResource(R.string.new_server), onBack) {
        Block {
            Row(Modifier.padding(edge, edge, 4.dp, edge), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                ProtocolMark(server.protocol)
                Text(server.title, Modifier.weight(1f), Type.title)
                IconButton(if (isNaming) R.drawable.check else R.drawable.edit, stringResource(R.string.rename)) { isNaming = !isNaming }
            }
            Unfold(isNaming) {
                Input(title, { text ->
                    title = text
                    if (text.isNotBlank()) Store.change { kept -> kept.copy(servers = kept.servers.map { if (it.id == server.id) it.copy(title = text.trim(), isNamed = true) else it }) }
                }, stringResource(R.string.name), Modifier.padding(start = edge, end = edge, bottom = edge)) { isNaming = false }
            }
            Line()
            Column(Modifier.padding(edge, 8.dp)) {
                Fact(R.string.protocol) { Chip(protocolName(server.protocol)) }
                Fact(R.string.address) { Address(server.address) }
                kept.lists[server.list]?.let { known ->
                    val day = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }
                    if (known.until.isNotEmpty()) Fact(R.string.until) { Chip(LocalDate.parse(known.until).format(DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG)), R.drawable.calendar) }
                    Fact(R.string.updates) { Text(day.format(Date(known.at)), style = Type.small, color = colors.text2) }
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
                                Text(stringResource(R.string.took, it.took), style = Type.heading)
                                if (it.by.isNotEmpty()) Chip(it.by, isData = true)
                            }
                            is Checked.Fails -> Text(stringResource(R.string.fails), style = Type.strong, color = colors.danger)
                            Checked.Running -> Text(stringResource(R.string.checking), color = colors.text2)
                            null -> Text(stringResource(R.string.not_checked), color = colors.text3)
                        }
                    }
                }
                Button(stringResource(R.string.check), { checks.run(server) }, icon = R.drawable.pulse, isBusy = checked == Checked.Running)
            }
            Unfold((checked as? Checked.Fails)?.problem) { Notice(context.say(it), Modifier.padding(start = edge, end = edge, bottom = edge), isDanger = true) }
        }
        Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
            FlowRow(Modifier, Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp)) {
                Button(stringResource(R.string.share), {
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, server.text)
                    context.startActivity(Intent.createChooser(send, null))
                }, Modifier.weight(1f), icon = R.drawable.share)
                Button(stringResource(R.string.delete), { isAsking = true }, Modifier.weight(1f), Kind.Danger, R.drawable.trash)
            }
            Text(stringResource(R.string.share_about), style = Type.small, color = colors.text3)
        }
    }
    if (isAsking) {
        Ask(stringResource(R.string.delete_title, server.title), stringResource(if (server.list.isNotEmpty() && kept.servers.count { it.list == server.list } > 1) R.string.delete_listed else R.string.delete_about), stringResource(R.string.delete), {
            isAsking = false
            Store.remove(server.id)
        }) { isAsking = false }
    }
}

@Composable
private fun Fact(name: Int, value: @Composable () -> Unit) {
    FlowRow(Modifier.fillMaxWidth().padding(vertical = 7.dp), Arrangement.SpaceBetween, Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
        Text(stringResource(name), Modifier.padding(end = 12.dp), color = colors.text2)
        value()
    }
}
