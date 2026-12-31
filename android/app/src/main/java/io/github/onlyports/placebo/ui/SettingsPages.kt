package io.github.onlyports.placebo.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.compose.foundation.Image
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
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import io.github.onlyports.placebo.Core
import io.github.onlyports.placebo.Event
import io.github.onlyports.placebo.Kept
import io.github.onlyports.placebo.Look
import io.github.onlyports.placebo.Phase
import io.github.onlyports.placebo.Place
import io.github.onlyports.placebo.Problem
import io.github.onlyports.placebo.R
import io.github.onlyports.placebo.Site
import io.github.onlyports.placebo.Store
import io.github.onlyports.placebo.TunnelService
import io.github.onlyports.placebo.say
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
fun SettingsPage(kept: Kept, onBack: () -> Unit, onGo: (Place) -> Unit) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { Applications.load(context) } // it takes a while, and the next page may be the one with them
    Page(stringResource(R.string.settings), onBack) {
        Section(stringResource(R.string.channel), R.drawable.power) {
            SwitchRow(stringResource(R.string.goes_on), kept.goesOn, stringResource(R.string.goes_on_about), { Mark(R.drawable.nodes) }) { on -> Store.change { it.copy(goesOn = on) } }
            Line()
            GoRow(stringResource(R.string.always), R.drawable.refresh, stringResource(R.string.always_about), isOutside = true) { context.startActivity(Intent(Settings.ACTION_VPN_SETTINGS)) }
        }
        Section(stringResource(R.string.directly), R.drawable.split, info = stringResource(R.string.directly_about)) {
            GoRow(stringResource(R.string.apps), R.drawable.apps, count = kept.apps.size) { onGo(Place.Apps) }
            Line()
            GoRow(stringResource(R.string.sites), R.drawable.globe, count = kept.sites.size) { onGo(Place.Sites) }
        }
        Section(stringResource(R.string.look), R.drawable.sun) {
            Column(Modifier.padding(edge)) {
                Choice(
                    listOf(
                        Triple(Look.System, stringResource(R.string.look_system), R.drawable.phone),
                        Triple(Look.Light, stringResource(R.string.look_light), R.drawable.sun),
                        Triple(Look.Dark, stringResource(R.string.look_dark), R.drawable.moon),
                    ),
                    kept.look,
                ) { look -> Store.change { it.copy(look = look) } }
            }
        }
        Block {
            GoRow(stringResource(R.string.journal), R.drawable.history) { onGo(Place.Journal) }
            Line()
            GoRow(stringResource(R.string.licenses), R.drawable.file) { onGo(Place.Licenses) }
        }
        Text(stringResource(R.string.app_name) + " " + version(context), Modifier.padding(4.dp), Type.data, colors.text3)
    }
}

private fun version(context: Context) = context.packageManager.getPackageInfo(context.packageName, 0).versionName

class Installed(val id: String, val name: String, val isSystem: Boolean, val icon: ImageBitmap)

/** Applications that can go to the internet. */
private object Applications {
    var list by mutableStateOf<List<Installed>?>(null)
        private set

    suspend fun load(context: Context) {
        list = withContext(Dispatchers.IO) { read(context.packageManager, context.packageName) }
    }

    private fun read(manager: PackageManager, own: String): List<Installed> {
        @Suppress("DEPRECATION") // the new one is only for Android 13 and later
        return manager.getInstalledPackages(PackageManager.GET_PERMISSIONS).mapNotNull { p ->
            val app = p.applicationInfo ?: return@mapNotNull null
            if (p.packageName == own || p.requestedPermissions?.contains(Manifest.permission.INTERNET) != true) return@mapNotNull null
            val isSystem = app.flags and ApplicationInfo.FLAG_SYSTEM != 0 && manager.getLaunchIntentForPackage(p.packageName) == null
            Installed(p.packageName, app.loadLabel(manager).toString(), isSystem, app.loadIcon(manager).toBitmap(96, 96).asImageBitmap())
        }
    }
}

@Composable
fun AppsPage(kept: Kept, onBack: () -> Unit) {
    val context = LocalContext.current
    val atFirst = remember { kept.apps }
    LaunchedEffect(Unit) { if (Applications.list == null) Applications.load(context) }
    DisposableEffect(Unit) { // the tunnel opens anew, so not after every single switch
        onDispose { if (Store.kept.value.apps != atFirst) TunnelService.reopen(context) }
    }
    Apps(Applications.list, kept.apps, onBack) { id, on -> Store.change { it.copy(apps = if (on) it.apps + id else it.apps - id) } }
}

@Composable
fun Apps(all: List<Installed>?, chosen: Set<String>, onBack: () -> Unit, onChange: (String, Boolean) -> Unit) {
    val atFirst = remember { chosen }
    val sorted = remember(all) { all?.sortedWith(compareBy<Installed> { it.id !in atFirst }.thenBy { it.isSystem }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }) }
    var search by remember { mutableStateOf("") }
    Page(stringResource(R.string.apps), onBack, stringResource(R.string.apps_about), isScrolling = false, action = {
        if (chosen.isNotEmpty()) Row(Modifier.padding(end = 12.dp)) { Count(chosen.size) }
    }) {
        Column(Modifier.widthIn(max = widest).weight(1f).navigationBarsPadding().padding(edge), Arrangement.spacedBy(12.dp)) {
            Input(search, { search = it }, stringResource(R.string.search), icon = R.drawable.search)
            if (sorted == null) {
                Block { repeat(8) { i -> if (i > 0) Line(); Blank() } }
            } else {
                val found = remember(sorted, search) { sorted.filter { it.name.contains(search.trim(), true) || it.id.contains(search.trim(), true) } }
                Block {
                    if (found.isEmpty()) NoRows(stringResource(R.string.search_none))
                    LazyColumn(Modifier.fillMaxWidth()) {
                        itemsIndexed(found, { _, app -> app.id }) { i, app ->
                            Column(Modifier.animateItem(move(), move(), quick())) {
                                if (i > 0) Line()
                                SwitchRow(app.name, app.id in chosen, start = { Image(app.icon, null, Modifier.size(36.dp)) }) { on -> onChange(app.id, on) }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** The place of a row that is still being read. */
@Composable
private fun Blank() = Row(Modifier.fillMaxWidth().height(60.dp).padding(horizontal = edge), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
    Box(Modifier.size(36.dp).background(colors.fill, corners))
    Box(Modifier.size(120.dp, 12.dp).background(colors.fill, corners))
}

@Composable
fun SitesPage(kept: Kept, onBack: () -> Unit) {
    val context = LocalContext.current
    var text by remember { mutableStateOf("") }
    var problem by remember { mutableStateOf<Problem?>(null) }
    fun add() {
        try {
            val site = Core.site(text)
            Store.change { it.copy(sites = (it.sites + site).distinct().sorted()) }
            text = ""
            problem = null
        } catch (e: Core.Refusal) {
            problem = e.problem
        }
    }
    Page(stringResource(R.string.sites), onBack, stringResource(R.string.sites_about)) {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
            Input(text, { text = it; problem = null }, stringResource(R.string.site_example), Modifier.weight(1f), R.drawable.globe, problem?.let { context.say(it).title }, ::add)
            Button(stringResource(R.string.add_site), ::add, kind = Kind.Main, icon = R.drawable.plus, isEnabled = text.isNotBlank(), isShort = true)
        }
        Section(stringResource(R.string.directly), R.drawable.split, kept.sites.size) {
            Unfold(kept.sites.isEmpty()) { NoRows(stringResource(R.string.none)) }
            Rows(kept.sites, { it }) { site ->
                Row(Modifier.fillMaxWidth().padding(start = edge, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(java.net.IDN.toUnicode(site), Modifier.weight(1f).padding(vertical = 12.dp), Type.mono)
                    IconButton(R.drawable.close, stringResource(R.string.remove_site, site), color = colors.text3) { Store.change { it.copy(sites = it.sites - site) } }
                }
            }
        }
    }
}

@Composable
fun JournalPage(onBack: () -> Unit) {
    val status = TunnelService.status
    val events by produceState<List<Event>?>(null, status) { status.collect { value = withContext(Dispatchers.IO) { Core.events() } } }
    val sites by produceState<List<Site>?>(null, status) {
        while (true) {
            if (status.value.phase != Phase.Off) withContext(Dispatchers.IO) { TunnelService.refresh() }
            value = status.value.sites
            delay(1000)
        }
    }
    Journal(sites, events, onBack)
}

/** Both are null until they are known. */
@Composable
fun Journal(sites: List<Site>?, events: List<Event>?, onBack: () -> Unit) {
    val context = LocalContext.current
    val time = remember { DateFormat.getTimeInstance(DateFormat.SHORT) }
    Page(stringResource(R.string.journal), onBack) {
        Section(stringResource(R.string.recent), R.drawable.globe) {
            Unfold(sites?.isEmpty() == true) { NoRows(stringResource(R.string.recent_none)) }
            Rows(sites.orEmpty().take(12), { it }) { site ->
                FlowRow(Modifier.fillMaxWidth().padding(edge, 11.dp), Arrangement.SpaceBetween, Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
                    Text(site.name, Modifier.padding(end = 12.dp), Type.mono)
                    if (site.isDirect) Chip(stringResource(R.string.went_past), R.drawable.split) else Chip(stringResource(R.string.went_through), R.drawable.nodes)
                }
            }
        }
        Section(stringResource(R.string.events), R.drawable.history) {
            Unfold(events?.isEmpty() == true) { NoRows(stringResource(R.string.events_none)) }
            Rows(events.orEmpty(), { Triple(it.at, it.code, it.values) }) { e ->
                val said = context.say(e)
                val (icon, tint) = when (e.code) {
                    "connected" -> R.drawable.check to colors.good
                    "failed" -> R.drawable.close to colors.danger
                    "silent", "quic-slow", "quic-blocked" -> R.drawable.warning to colors.warning
                    "quic-works" -> R.drawable.pulse to colors.good
                    "no-network" -> R.drawable.no_network to colors.warning
                    else -> R.drawable.phone to colors.text2
                }
                Row(Modifier.fillMaxWidth().padding(edge, 11.dp), Arrangement.spacedBy(12.dp)) {
                    Mark(icon, tint, isSmall = true)
                    Column(Modifier.weight(1f).padding(top = 1.dp), Arrangement.spacedBy(2.dp)) {
                        Text(said.title, style = Type.strong)
                        if (said.more.isNotEmpty()) Text(said.more, style = Type.small, color = colors.text2)
                    }
                    Text(time.format(Date(e.at * 1000)), Modifier.padding(top = 4.dp), Type.data, colors.text3, 1)
                }
            }
        }
    }
}

@Composable
fun LicensesPage(onBack: () -> Unit) {
    val context = LocalContext.current
    val parts by produceState(emptyList<String>()) {
        value = withContext(Dispatchers.IO) { context.assets.open("licenses.txt").bufferedReader().readText().split("\n\u000c\n") }
    }
    Licenses(parts, onBack)
}

@Composable
fun Licenses(parts: List<String>, onBack: () -> Unit) {
    val open = remember { mutableStateMapOf<Int, Boolean>() }
    Page(stringResource(R.string.licenses), onBack, isScrolling = false) {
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
