package io.github.onlyports.placebo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.github.onlyports.placebo.Engine
import io.github.onlyports.placebo.Event
import io.github.onlyports.placebo.Kept
import io.github.onlyports.placebo.Look
import io.github.onlyports.placebo.Phase
import io.github.onlyports.placebo.Problem
import io.github.onlyports.placebo.ui.res.*
import io.github.onlyports.placebo.Site
import io.github.onlyports.placebo.Store
import io.github.onlyports.placebo.Part
import io.github.onlyports.placebo.Transfer
import io.github.onlyports.placebo.listed
import io.github.onlyports.placebo.listedSites
import io.github.onlyports.placebo.with
import io.github.onlyports.placebo.withListedSites
import io.github.onlyports.placebo.Refusal
import io.github.onlyports.placebo.Tunnel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
fun SettingsPage(kept: Kept, onBack: () -> Unit, onGo: (Place) -> Unit) {
    val device = LocalDevice.current
    Page(stringResource(Res.string.settings), onBack) {
        Section(stringResource(Res.string.channel), Res.drawable.power) {
            SwitchRow(stringResource(Res.string.goes_on), kept.goesOn, stringResource(Res.string.goes_on_about), { Mark(Res.drawable.nodes) }) { on -> Store.change { it.copy(goesOn = on) } }
            if (device.hasAutostart) {
                Line()
                GoRow(stringResource(Res.string.always), Res.drawable.refresh, stringResource(Res.string.always_about), isOutside = true) { device.openAutostart() }
            }
        }
        Section(stringResource(Res.string.rules), Res.drawable.split, info = stringResource(Res.string.rules_about)) {
            if (device.hasApps) {
                GoRow(stringResource(Res.string.apps), Res.drawable.apps, stringResource(if (kept.isOnlySome) Res.string.only_some else Res.string.all_but), kept.listed.size) { onGo(Place.Apps) }
                Line()
            }
            GoRow(stringResource(Res.string.sites), Res.drawable.globe, stringResource(if (kept.isOnlySomeSites) Res.string.only_some else Res.string.all_but), kept.listedSites.size) { onGo(Place.Sites) }
        }
        Section(stringResource(Res.string.look), Res.drawable.sun) {
            Column(Modifier.padding(edge)) {
                Choice(
                    listOf(
                        Triple(Look.System, stringResource(Res.string.look_system), device.picture),
                        Triple(Look.Light, stringResource(Res.string.look_light), Res.drawable.sun),
                        Triple(Look.Dark, stringResource(Res.string.look_dark), Res.drawable.moon),
                    ),
                    kept.look,
                ) { look -> Store.change { it.copy(look = look) } }
            }
        }
        Block {
            GoRow(stringResource(Res.string.transfer), Res.drawable.share, stringResource(Res.string.transfer_about)) { onGo(Place.Transfer) }
            Line()
            GoRow(stringResource(Res.string.journal), Res.drawable.history) { onGo(Place.Journal) }
            Line()
            GoRow(stringResource(Res.string.licenses), Res.drawable.file) { onGo(Place.Licenses) }
        }
        Text(stringResource(Res.string.app_name) + " " + device.version, Modifier.padding(4.dp), Type.data, colors.text3)
    }
}

@Composable
fun SitesPage(kept: Kept, onBack: () -> Unit) {
    var text by remember { mutableStateOf("") }
    var problem by remember { mutableStateOf<Problem?>(null) }
    fun add() {
        try {
            val site = Engine.site(text)
            Store.change { it.withListedSites(it.listedSites + site) }
            text = ""
            problem = null
        } catch (e: Refusal) {
            problem = e.problem
        }
    }
    Page(stringResource(Res.string.sites), onBack, stringResource(Res.string.sites_about)) {
        Column(Modifier, Arrangement.spacedBy(12.dp)) {
            Choice(
                listOf(Triple(false, stringResource(Res.string.all_but), Res.drawable.split), Triple(true, stringResource(Res.string.only_some), Res.drawable.nodes)),
                kept.isOnlySomeSites,
            ) { only -> Store.change { it.copy(isOnlySomeSites = only) } }
            Unfold(kept.isOnlySomeSites && kept.someSites.isEmpty()) { Notice(Said(stringResource(Res.string.only_none))) }
        }
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
            Input(text, { text = it; problem = null }, stringResource(Res.string.site_example), Modifier.weight(1f), Res.drawable.globe, problem?.let { say(it).title }, ::add)
            Button(stringResource(Res.string.add_site), ::add, kind = Kind.Main, icon = Res.drawable.plus, isEnabled = text.isNotBlank(), isShort = true)
        }
        Section(stringResource(Res.string.sites), Res.drawable.globe, kept.listedSites.size, action = {
            CopyAndPaste(Part.Sites, { Transfer.textOfSites(kept) }, kept.listedSites.isEmpty(), { problem = it }) { found ->
                Store.change { it.with(found, setOf(Part.Sites), false) }
            }
        }) {
            Unfold(kept.listedSites.isEmpty()) { NoRows(stringResource(Res.string.none)) }
            Rows(kept.listedSites, { it }) { site ->
                Row(Modifier.fillMaxWidth().padding(start = edge, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(readable(site), Modifier.weight(1f).padding(vertical = 12.dp), Type.mono)
                    IconButton(Res.drawable.close, stringResource(Res.string.remove_site, site), color = colors.text3) { Store.change { it.withListedSites(it.listedSites - site) } }
                }
            }
        }
    }
}

@Composable
fun JournalPage(onBack: () -> Unit) {
    val status = Tunnel.now.status
    val events by produceState<List<Event>?>(null, status) { status.collect { value = withContext(Dispatchers.IO) { Engine.events() } } }
    val sites by produceState<List<Site>?>(null, status) {
        while (true) {
            if (status.value.phase != Phase.Off) withContext(Dispatchers.IO) { Tunnel.now.refresh() }
            value = status.value.sites
            delay(1000)
        }
    }
    Journal(sites, events, onBack)
}

/** Both are null until they are known. */
@Composable
fun Journal(sites: List<Site>?, events: List<Event>?, onBack: () -> Unit) {
    val device = LocalDevice.current
    Page(stringResource(Res.string.journal), onBack) {
        Section(stringResource(Res.string.recent), Res.drawable.globe) {
            Unfold(sites?.isEmpty() == true) { NoRows(stringResource(Res.string.recent_none)) }
            Rows(sites.orEmpty().take(12), { it }) { site ->
                FlowRow(Modifier.fillMaxWidth().padding(edge, 11.dp), Arrangement.SpaceBetween, Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
                    Text(site.name, Modifier.padding(end = 12.dp), Type.mono)
                    if (site.isDirect) Chip(stringResource(Res.string.went_past), Res.drawable.split) else Chip(stringResource(Res.string.went_through), Res.drawable.nodes)
                }
            }
        }
        Section(stringResource(Res.string.events), Res.drawable.history) {
            Unfold(events?.isEmpty() == true) { NoRows(stringResource(Res.string.events_none)) }
            Rows(events.orEmpty(), { Triple(it.at, it.code, it.values) }) { e ->
                val said = say(e)
                val (icon, tint) = when (e.code) {
                    "connected" -> Res.drawable.check to colors.good
                    "failed" -> Res.drawable.close to colors.danger
                    "silent", "quic-slow", "quic-blocked" -> Res.drawable.warning to colors.warning
                    "quic-works" -> Res.drawable.pulse to colors.good
                    "no-network" -> Res.drawable.no_network to colors.warning
                    else -> device.picture to colors.text2
                }
                Row(Modifier.fillMaxWidth().padding(edge, 11.dp), Arrangement.spacedBy(12.dp)) {
                    Mark(icon, tint, isSmall = true)
                    Column(Modifier.weight(1f).padding(top = 1.dp), Arrangement.spacedBy(2.dp)) {
                        Text(said.title, style = Type.strong)
                        if (said.more.isNotEmpty()) Text(said.more, style = Type.small, color = colors.text2)
                    }
                    Text(hourAndMinute(e.at * 1000), Modifier.padding(top = 4.dp), Type.data, colors.text3, 1)
                }
            }
        }
    }
}

@Composable
fun LicensesPage(onBack: () -> Unit) {
    val device = LocalDevice.current
    val parts by produceState(emptyList<String>()) {
        value = withContext(Dispatchers.IO) { device.licenses().split("\n\u000c\n") }
    }
    Licenses(parts, onBack)
}

@Composable
fun Licenses(parts: List<String>, onBack: () -> Unit) {
    val open = remember { mutableStateMapOf<Int, Boolean>() }
    Page(stringResource(Res.string.licenses), onBack, isScrolling = false) {
        Block(Modifier.widthIn(max = widest).weight(1f, fill = false).navigationBarsPadding().padding(edge)) {
            LazyColumn(Modifier.fillMaxWidth()) {
                itemsIndexed(parts) { i, part ->
                    val isOpen = open[i] == true
                    if (i > 0) Line()
                    Row(
                        Modifier.fillMaxWidth().clickable(role = Role.Button) { open[i] = !isOpen }.heightIn(min = 48.dp).padding(edge, 12.dp),
                        Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
                    ) {
                        Text(part.trim().substringBefore("\n"), Modifier.weight(1f), Type.small)
                        Arrow(isOpen)
                    }
                    Unfold(isOpen) { Text(part.trim().substringAfter("\n").trim('\n'), Modifier.padding(edge, 0.dp, edge, edge), Type.data, colors.text2) }
                }
            }
        }
    }
}
