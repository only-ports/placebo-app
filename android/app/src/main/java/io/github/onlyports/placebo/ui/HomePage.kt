package io.github.onlyports.placebo.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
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
import io.github.onlyports.placebo.say
import kotlinx.coroutines.CoroutineScope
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

/** The checks of the servers. They outlive a page, so the list and the page of a server tell the same. */
class Checks(private val scope: CoroutineScope) {
    private val done = mutableStateMapOf<String, Checked>()
    val isRunning get() = done.values.any { it == Checked.Running }

    operator fun get(server: Server) = done[server.id]
    operator fun set(server: Server, checked: Checked) = done.set(server.id, checked)

    fun run(server: Server) {
        this[server] = Checked.Running
        scope.launch {
            this@Checks[server] = withContext(Dispatchers.IO) {
                try {
                    val (took, by) = Core.time(server.text)
                    Checked.Works(took, by)
                } catch (e: Core.Refusal) {
                    Checked.Fails(e.problem)
                }
            }
        }
    }
}

@Composable
fun HomePage(kept: Kept, status: Status, trouble: Problem?, checks: Checks, pace: Pace, onToggle: () -> Unit, onAdd: (String, String) -> Boolean, onGo: (Place) -> Unit) {
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(status.phase) { // the counters, only while somebody looks
        if (status.phase == Phase.Connected) {
            owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (true) {
                    withContext(Dispatchers.IO) { TunnelService.refresh() }
                    TunnelService.status.value.let { if (it.phase == Phase.Connected) pace.add(it) }
                    delay(1000)
                }
            }
        }
    }
    Page(stringResource(R.string.app_name), null, action = { IconButton(R.drawable.settings, stringResource(R.string.settings)) { onGo(Place.Settings) } }) {
        Change(kept.servers.isEmpty()) { isEmpty ->
            Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(16.dp)) {
                if (isEmpty) {
                    Empty()
                    AddWays(onAdd, onGo) { onGo(Place.Add) }
                } else {
                    Connection(kept, status, trouble, pace, onToggle)
                    Servers(kept, status, checks, onGo)
                }
            }
        }
    }
}

@Composable
private fun Empty() {
    Column(Modifier.fillMaxWidth().padding(edge, 28.dp, edge, 12.dp), Arrangement.spacedBy(6.dp), Alignment.CenterHorizontally) {
        Box(Modifier.padding(bottom = 10.dp).size(72.dp).background(colors.block, CircleShape).border(1.dp, colors.line, CircleShape), contentAlignment = Alignment.Center) {
            Icon(R.drawable.nodes, color = colors.text3, size = 28.dp)
        }
        Text(stringResource(R.string.empty_title), style = Type.state)
        Text(stringResource(R.string.empty_about), color = colors.text2, align = TextAlign.Center)
    }
}

@Composable
private fun Servers(kept: Kept, status: Status, checks: Checks, onGo: (Place) -> Unit) {
    Section(stringResource(R.string.servers), R.drawable.nodes, kept.servers.size, action = {
        IconButton(R.drawable.pulse, stringResource(R.string.check), isBusy = checks.isRunning) { kept.servers.forEach(checks::run) }
        IconButton(R.drawable.plus, stringResource(R.string.add)) { onGo(Place.Add) }
    }) {
        Rows(kept.servers, { it.id }) { ServerRow(it, it.id == kept.chosen, status.phase == Phase.Connected && status.server == it.id, checks[it], onGo) }
        Unfold(kept.deleted.ifEmpty { null }) { Deleted(it) }
    }
}

/** Servers that were deleted here, while others still tell about them. */
@Composable
private fun Deleted(servers: List<Server>) {
    var isOpen by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.background(colors.page)) {
        Line()
        Row(
            Modifier.fillMaxWidth().clickable(role = Role.Button) { isOpen = !isOpen }.heightIn(min = 48.dp).padding(horizontal = edge),
            Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
        ) {
            Icon(R.drawable.trash, color = colors.text3, size = 18.dp)
            Row(Modifier.weight(1f), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                Text(stringResource(R.string.deleted), Modifier.weight(1f, fill = false), Type.small, colors.text2)
                Count(servers.size)
            }
            Arrow(isOpen)
        }
        Unfold(isOpen) {
            Column {
                Line()
                Rows(servers, { it.id }) { server ->
                    ListRow(server.title, start = { ProtocolMark(server.protocol) }, back = colors.page, below = { Address(server.address) }) {
                        IconButton(R.drawable.undo, stringResource(R.string.bring_back, server.title), Modifier.offset(12.dp)) { Store.back(server.id) }
                    }
                }
            }
        }
    }
}

@Composable
private fun ServerRow(server: Server, isChosen: Boolean, isUsed: Boolean, checked: Checked?, onGo: (Place) -> Unit) {
    val context = LocalContext.current
    val accent = colors.accent
    val chosen by animateFloatAsState(if (isChosen) 1f else 0f, move())
    val back by animateColorAsState(if (isChosen) colors.chosen else colors.block, move())
    ListRow(
        server.title,
        Modifier.selectable(isChosen, role = Role.RadioButton) { Store.change { it.copy(chosen = server.id) } }
            .drawBehind { drawRect(accent, size = Size(3.dp.toPx(), size.height), alpha = chosen) },
        start = {
            Box {
                ProtocolMark(server.protocol)
                Box(
                    Modifier.align(Alignment.BottomEnd).offset(5.dp, 5.dp).graphicsLayer { scaleX = chosen; scaleY = chosen; alpha = chosen }.size(18.dp)
                        .background(accent, CircleShape).border(1.5.dp, back, CircleShape),
                    contentAlignment = Alignment.Center,
                ) { Icon(R.drawable.check, color = colors.onAccent, size = 11.dp) }
            }
        },
        back = back,
        below = {
            FlowRow(Modifier.animateContentSize(move()), Arrangement.spacedBy(6.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
                Address(server.address)
                if (checked != null && checked !is Checked.Fails) Change(checked) {
                    if (it is Checked.Works) Chip(stringResource(R.string.took, it.took), tone = Tone.Good, isData = true) else Spinner(size = 16.dp)
                }
            }
            Unfold((checked as? Checked.Fails)?.problem) { Text(context.say(it).title, style = Type.small, color = colors.danger) }
        },
    ) {
        val used = stringResource(R.string.used)
        if (isUsed) Box(Modifier.semantics { contentDescription = used }) { Dot(colors.good) }
        IconButton(R.drawable.next, stringResource(R.string.about_server, server.title), Modifier.offset(12.dp)) { onGo(Place.OneServer(server.id)) }
    }
}
