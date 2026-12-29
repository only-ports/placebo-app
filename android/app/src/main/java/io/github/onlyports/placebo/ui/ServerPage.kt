package io.github.onlyports.placebo.ui

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.onlyports.placebo.R
import io.github.onlyports.placebo.Server
import io.github.onlyports.placebo.Store
import io.github.onlyports.placebo.protocolName
import io.github.onlyports.placebo.say
import kotlinx.coroutines.launch

@Composable
fun ServerPage(server: Server?, onBack: () -> Unit) {
    if (server == null) { // it has just been deleted
        LaunchedEffect(Unit) { onBack() }
        return
    }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var title by remember { mutableStateOf(server.title) }
    var checked by remember { mutableStateOf<Checked?>(null) }
    var isAsking by remember { mutableStateOf(false) }

    Page(server.title, onBack) {
        Column(Modifier.padding(edge, 20.dp), Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.name), style = Type.small, color = colors.text2)
            Input(title, { text ->
                title = text
                if (text.isNotBlank()) Store.change { kept -> kept.copy(servers = kept.servers.map { if (it.id == server.id) it.copy(title = text.trim()) else it }) }
            }, stringResource(R.string.name))
        }
        Line()
        ListRow(stringResource(R.string.protocol), note = protocolName(server.protocol))
        ListRow(stringResource(R.string.address), note = server.address, noteStyle = Type.mono)
        Column(Modifier.padding(edge, 20.dp), Arrangement.spacedBy(8.dp)) {
            when (val c = checked) {
                is Checked.Works -> Text(stringResource(R.string.works, c.took), color = colors.good)
                is Checked.Fails -> Notice(context.say(c.problem))
                else -> {}
            }
            Button(stringResource(R.string.check), {
                checked = Checked.Running
                scope.launch { checked = check(server) }
            }, Modifier.fillMaxWidth(), isBusy = checked == Checked.Running)
            Button(stringResource(R.string.share), {
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, server.text)
                context.startActivity(Intent.createChooser(send, null))
            }, Modifier.fillMaxWidth())
            Text(stringResource(R.string.share_about), style = Type.small, color = colors.text2)
            Button(stringResource(R.string.delete), { isAsking = true }, Modifier.fillMaxWidth().padding(top = 16.dp), icon = R.drawable.trash)
        }
    }
    if (isAsking) {
        Ask(stringResource(R.string.delete_title, server.title), stringResource(R.string.delete_about), stringResource(R.string.delete), {
            isAsking = false
            Store.remove(server.id)
        }) { isAsking = false }
    }
}
