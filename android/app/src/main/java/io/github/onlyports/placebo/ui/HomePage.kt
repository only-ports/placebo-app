package io.github.onlyports.placebo.ui

import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.github.onlyports.placebo.Core
import io.github.onlyports.placebo.Kept
import io.github.onlyports.placebo.Phase
import io.github.onlyports.placebo.Place
import io.github.onlyports.placebo.Problem
import io.github.onlyports.placebo.R
import io.github.onlyports.placebo.Server
import io.github.onlyports.placebo.Status
import io.github.onlyports.placebo.Store
import io.github.onlyports.placebo.TunnelService
import io.github.onlyports.placebo.protocolName
import io.github.onlyports.placebo.say
import io.github.onlyports.placebo.textOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** How a check of a server has ended, or that it is on its way. */
sealed interface Checked {
    data object Running : Checked
    data class Works(val took: Long, val by: String) : Checked
    data class Fails(val problem: Problem) : Checked
}

suspend fun check(server: Server): Checked = withContext(Dispatchers.IO) {
    try {
        val (took, by) = Core.time(server.text)
        Checked.Works(took, by)
    } catch (e: Core.Refusal) {
        Checked.Fails(e.problem)
    }
}

@Composable
fun HomePage(kept: Kept, status: Status, trouble: Int?, onToggle: () -> Unit, onAdd: (String, String) -> Boolean, onGo: (Place) -> Unit) {
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(status.phase) { // the counters, only while somebody looks
        if (status.phase == Phase.Connected) {
            owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (true) {
                    withContext(Dispatchers.IO) { TunnelService.refresh() }
                    delay(1000)
                }
            }
        }
    }
    Column(Modifier.fillMaxSize().background(colors.page).windowInsetsPadding(WindowInsets.safeDrawing)) {
        Row(Modifier.fillMaxWidth().height(56.dp).padding(start = edge, end = 4.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
            Icon(R.drawable.mark, Modifier, colors.accent)
            Text(stringResource(R.string.app_name), Modifier.weight(1f), Type.strong)
            IconButton(R.drawable.settings, stringResource(R.string.settings)) { onGo(Place.Settings) }
        }
        Line()
        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())) {
            if (kept.servers.isEmpty()) {
                Empty(onAdd, onGo)
            } else {
                State(kept, status, trouble, onToggle)
                Servers(kept, status, onGo)
            }
        }
    }
}

@Composable
private fun Empty(onAdd: (String, String) -> Boolean, onGo: (Place) -> Unit) {
    Column(Modifier.padding(edge, 32.dp), Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.empty_title), style = Type.state)
        Text(stringResource(R.string.empty_about), color = colors.text2)
    }
    AddWays(onAdd, onGo) { onGo(Place.Add) }
}

@Composable
private fun State(kept: Kept, status: Status, trouble: Int?, onToggle: () -> Unit) {
    val context = LocalContext.current
    val isOn = status.phase != Phase.Off
    Column(Modifier.padding(edge, 32.dp, edge, 24.dp), Arrangement.spacedBy(20.dp)) {
        Column(Modifier.fillMaxWidth().heightIn(min = 100.dp).semantics { liveRegion = LiveRegionMode.Polite }, Arrangement.spacedBy(6.dp)) {
            Row(Modifier, Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                Text(
                    stringResource(textOf(status.phase)), Modifier.weight(1f, fill = false), Type.state,
                    when (status.phase) {
                        Phase.Connected -> colors.good
                        Phase.Waiting, Phase.NoNetwork -> colors.warning
                        else -> colors.text
                    },
                )
                if (status.phase == Phase.Connecting) Spinner()
            }
            val server = kept.servers.find { it.id == status.server }?.title
            when (status.phase) {
                Phase.Off -> Text(stringResource(R.string.off_about), color = colors.text2)
                Phase.Connecting -> if (server != null) Text(stringResource(R.string.trying, server), color = colors.text2)
                Phase.NoNetwork -> Text(stringResource(R.string.no_network_about), color = colors.text2)
                Phase.Waiting -> {
                    status.problem?.let { Text(context.say(it)) }
                    Text(stringResource(R.string.waiting_about), color = colors.text2)
                }
                Phase.Connected -> {
                    if (server != null) Text(stringResource(R.string.through, server))
                    if (status.server != kept.chosen) Text(stringResource(R.string.spare_about), style = Type.small, color = colors.text2)
                    Text(
                        stringResource(R.string.traffic, status.took, Formatter.formatShortFileSize(context, status.received), Formatter.formatShortFileSize(context, status.sent)),
                        style = Type.mono, color = colors.text2,
                    )
                }
            }
        }
        if (trouble != null) Notice(stringResource(trouble))
        Button(stringResource(if (isOn) R.string.disconnect else R.string.connect), onToggle, Modifier.fillMaxWidth(), if (isOn) Kind.Usual else Kind.Main)
    }
}

@Composable
private fun Servers(kept: Kept, status: Status, onGo: (Place) -> Unit) {
    val scope = rememberCoroutineScope()
    val checks = remember { mutableStateMapOf<String, Checked>() }
    val isChecking = checks.values.any { it == Checked.Running }
    val context = LocalContext.current
    Heading(stringResource(R.string.servers)) {
        Quiet(stringResource(if (isChecking) R.string.checking else R.string.check_all), !isChecking) {
            for (s in kept.servers) {
                checks[s.id] = Checked.Running
                scope.launch { checks[s.id] = check(s) }
            }
        }
    }
    for (server in kept.servers) {
        val checked = checks[server.id]
        val isUsed = status.phase == Phase.Connected && status.server == server.id
        ListRow(
            server.title,
            Modifier.selectable(server.id == kept.chosen, role = Role.RadioButton) { Store.change { it.copy(chosen = server.id) } },
            if (checked is Checked.Fails) context.say(checked.problem) else protocolName(server.protocol) + "  \u00b7  " + server.address,
            noteColor = if (checked is Checked.Fails) colors.danger else colors.text2,
            start = { Circle(server.id == kept.chosen) },
        ) {
            when {
                checked is Checked.Running -> Spinner()
                checked is Checked.Works -> Text(stringResource(R.string.took, checked.took), style = Type.mono, color = colors.good)
                isUsed -> Text(stringResource(R.string.used), style = Type.small, color = colors.good)
            }
            IconButton(R.drawable.more, stringResource(R.string.about_server, server.title)) { onGo(Place.OneServer(server.id)) }
        }
    }
    Column(Modifier.padding(edge)) { Button(stringResource(R.string.add), { onGo(Place.Add) }, Modifier.fillMaxWidth(), icon = R.drawable.plus) }
}
