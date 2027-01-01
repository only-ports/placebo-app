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
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import io.github.onlyports.placebo.Engine
import io.github.onlyports.placebo.Group
import io.github.onlyports.placebo.Kept
import io.github.onlyports.placebo.Phase
import io.github.onlyports.placebo.Problem
import io.github.onlyports.placebo.ui.res.*
import io.github.onlyports.placebo.Server
import io.github.onlyports.placebo.Status
import io.github.onlyports.placebo.Store
import io.github.onlyports.placebo.Refusal
import io.github.onlyports.placebo.Tunnel
import io.github.onlyports.placebo.grouped
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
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
                    val (took, by) = Engine.time(server.text)
                    Checked.Works(took, by)
                } catch (e: Refusal) {
                    Checked.Fails(e.problem)
                }
            }
        }
    }
}

@Composable
fun HomePage(kept: Kept, status: Status, trouble: Problem?, checks: Checks, pace: Pace, onToggle: () -> Unit, onAdd: (String) -> Boolean, onFile: (ByteArray, String) -> Unit, onGo: (Place) -> Unit) {
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(status.phase) { // the counters, only while somebody looks
        if (status.phase == Phase.Connected) {
            owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (true) {
                    withContext(Dispatchers.IO) { Tunnel.now.refresh() }
                    Tunnel.now.status.value.let { if (it.phase == Phase.Connected) pace.add(it) }
                    delay(1000)
                }
            }
        }
    }
    val isWide = LocalIsWide.current && kept.servers.isNotEmpty()
    Page(stringResource(Res.string.app_name), null, hasColumns = isWide, action = { IconButton(Res.drawable.settings, stringResource(Res.string.settings)) { onGo(Place.Settings) } }) {
        Change(kept.servers.isEmpty()) { isEmpty ->
            Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(16.dp)) {
                if (isEmpty) {
                    Empty()
                    AddWays(onAdd, onFile, onGo) { onGo(Place.Add) }
                } else if (isWide) {
                    Row(Modifier, Arrangement.spacedBy(16.dp)) {
                        Box(Modifier.weight(1f)) { Connection(kept, status, trouble, pace, onToggle) }
                        Box(Modifier.weight(1f)) { Servers(kept, status, checks, onGo) }
                    }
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
            Icon(Res.drawable.nodes, color = colors.text3, size = 28.dp)
        }
        Text(stringResource(Res.string.empty_title), style = Type.state)
        Text(stringResource(Res.string.empty_about), color = colors.text2, align = TextAlign.Center)
    }
}

@Composable
private fun Servers(kept: Kept, status: Status, checks: Checks, onGo: (Place) -> Unit) {
    val groups = remember(kept.servers) { kept.servers.grouped() }
    Section(stringResource(Res.string.servers), Res.drawable.nodes, groups.size, action = {
        IconButton(Res.drawable.pulse, stringResource(Res.string.check), isBusy = checks.isRunning) { kept.servers.forEach(checks::run) }
        IconButton(Res.drawable.plus, stringResource(Res.string.add)) { onGo(Place.Add) }
    }) {
        val used = if (status.phase == Phase.Connected) status.server else ""
        Rows(groups, { it.id }) { group ->
            if (group.servers.size == 1) group.servers[0].let { ServerRow(it, it.title, it.id == kept.chosen, it.id == used, checks[it], onGo) }
            else GroupRow(group, kept.chosen, used, checks, onGo)
        }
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
            Icon(Res.drawable.trash, color = colors.text3, size = 18.dp)
            Row(Modifier.weight(1f), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                Text(stringResource(Res.string.deleted), Modifier.weight(1f, fill = false), Type.small, colors.text2)
                Count(servers.size)
            }
            Arrow(isOpen)
        }
        Unfold(isOpen) {
            Column {
                Line()
                Rows(servers, { it.id }) { server ->
                    ListRow(server.title, start = { ProtocolMark(server.protocol) }, back = colors.page, below = { Address(server.address) }) {
                        IconButton(Res.drawable.undo, stringResource(Res.string.bring_back, server.title), Modifier.offset(12.dp)) { Store.back(server.id) }
                    }
                }
            }
        }
    }
}

/** One way with several protocols. They are behind the arrow, open at first where the chosen one is. */
@Composable
private fun GroupRow(group: Group, chosen: String, used: String, checks: Checks, onGo: (Place) -> Unit) {
    val mine = group.servers.find { it.id == chosen }
    var isOpen by rememberSaveable(group.id) { mutableStateOf(mine != null) }
    val accent = colors.accent
    val lit by animateFloatAsState(if (mine != null && !isOpen) 1f else 0f, move())
    val back by animateColorAsState(if (mine != null && !isOpen) colors.chosen else colors.block, move())
    val best = group.servers.mapNotNull { (checks[it] as? Checked.Works)?.took }.minOrNull()
    Column {
        ListRow(
            group.title,
            Modifier.drawBehind { drawRect(accent, size = Size(3.dp.toPx(), size.height), alpha = lit) },
            start = { Ticked(if (mine != null) 1f else 0f, back) { Mark(Res.drawable.nodes) } },
            // As high as with the line that folds, so only the name glides.
            least = with(LocalDensity.current) { Type.strong.lineHeight.toDp() } + 50.dp,
            back = back,
            onClick = { isOpen = !isOpen },
            folding = {
                Unfold(!isOpen) {
                    Row(Modifier.padding(top = 4.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
                        if (mine != null) {
                            ProtocolMark(mine.protocol, isSmall = true)
                            Text(group.label(mine), style = Type.small, color = colors.text2)
                        } else group.servers.map { it.protocol }.distinct().forEach { ProtocolMark(it, isSmall = true) }
                    }
                }
            },
        ) {
            if (best != null) Chip(stringResource(Res.string.took, best), tone = Tone.Good, isData = true)
            if (!isOpen && group.servers.any { it.id == used }) UsedDot()
            Arrow(isOpen)
        }
        Unfold(isOpen) {
            Column(Modifier.background(colors.page)) {
                Line()
                Rows(group.servers, { it.id }) { ServerRow(it, group.label(it), it.id == chosen, it.id == used, checks[it], onGo, usual = colors.page) }
            }
        }
    }
}

@Composable
private fun UsedDot() {
    val used = stringResource(Res.string.used)
    Box(Modifier.semantics { contentDescription = used }) { Dot(colors.good) }
}

/** A mark with a tick, as far as it is chosen. */
@Composable
private fun Ticked(chosen: Float, back: Color, mark: @Composable () -> Unit) = Box {
    mark()
    Box(
        Modifier.align(Alignment.BottomEnd).offset(5.dp, 5.dp).graphicsLayer { scaleX = chosen; scaleY = chosen; alpha = chosen }.size(18.dp)
            .background(colors.accent, CircleShape).border(1.5.dp, back, CircleShape),
        contentAlignment = Alignment.Center,
    ) { Icon(Res.drawable.check, color = colors.onAccent, size = 11.dp) }
}

@Composable
private fun ServerRow(server: Server, title: String, isChosen: Boolean, isUsed: Boolean, checked: Checked?, onGo: (Place) -> Unit, usual: Color = colors.block) {
    val accent = colors.accent
    val chosen by animateFloatAsState(if (isChosen) 1f else 0f, move())
    val back by animateColorAsState(if (isChosen) colors.chosen else usual, move())
    ListRow(
        title,
        Modifier.selectable(isChosen, role = Role.RadioButton) { Store.change { it.copy(chosen = server.id) } }
            .drawBehind { drawRect(accent, size = Size(3.dp.toPx(), size.height), alpha = chosen) },
        start = { Ticked(chosen, back) { ProtocolMark(server.protocol) } },
        back = back,
        below = {
            FlowRow(Modifier.animateContentSize(move()), Arrangement.spacedBy(6.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
                Address(server.address)
                if (checked != null && checked !is Checked.Fails) Change(checked) {
                    if (it is Checked.Works) Chip(stringResource(Res.string.took, it.took), tone = Tone.Good, isData = true) else Spinner(size = 16.dp)
                }
            }
        },
        folding = {
            Unfold((checked as? Checked.Fails)?.problem) { Text(say(it).title, Modifier.padding(top = 4.dp), style = Type.small, color = colors.danger) }
        },
    ) {
        if (isUsed) UsedDot()
        IconButton(Res.drawable.next, stringResource(Res.string.about_server, server.title), Modifier.offset(12.dp)) { onGo(Place.OneServer(server.id)) }
    }
}
