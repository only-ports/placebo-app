package io.github.onlyports.placebo.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.provider.Settings
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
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
    Page(stringResource(R.string.settings), onBack) {
        Heading(stringResource(R.string.blocked))
        SwitchRow(stringResource(R.string.goes_on), stringResource(R.string.goes_on_about), kept.goesOn) { on -> Store.change { it.copy(goesOn = on) } }

        Heading(stringResource(R.string.past))
        GoRow(stringResource(R.string.apps), if (kept.apps.isEmpty()) stringResource(R.string.none) else pluralStringResource(R.plurals.apps, kept.apps.size, kept.apps.size)) { onGo(Place.Apps) }
        GoRow(stringResource(R.string.sites), if (kept.sites.isEmpty()) stringResource(R.string.none) else pluralStringResource(R.plurals.sites, kept.sites.size, kept.sites.size)) { onGo(Place.Sites) }

        Heading(stringResource(R.string.by_itself))
        GoRow(stringResource(R.string.always), stringResource(R.string.always_about)) { context.startActivity(Intent(Settings.ACTION_VPN_SETTINGS)) }

        Heading(stringResource(R.string.look))
        Column(Modifier.padding(edge)) {
            Choice(listOf(Look.System to stringResource(R.string.look_system), Look.Light to stringResource(R.string.look_light), Look.Dark to stringResource(R.string.look_dark)), kept.look) { look ->
                Store.change { it.copy(look = look) }
            }
        }

        Heading(stringResource(R.string.about))
        GoRow(stringResource(R.string.journal), stringResource(R.string.journal_about)) { onGo(Place.Journal) }
        GoRow(stringResource(R.string.licenses)) { onGo(Place.Licenses) }
        Text("Placebo " + version(context), Modifier.padding(edge), Type.small, colors.text2)
    }
}

private fun version(context: Context) = context.packageManager.getPackageInfo(context.packageName, 0).versionName

private class Installed(val id: String, val name: String, val isSystem: Boolean, val icon: ImageBitmap)

/** Applications that can go to the internet. */
private fun installed(context: Context): List<Installed> {
    val manager = context.packageManager
    @Suppress("DEPRECATION") // the new one is only for Android 13 and later
    return manager.getInstalledPackages(android.content.pm.PackageManager.GET_PERMISSIONS).mapNotNull { p ->
        val app = p.applicationInfo ?: return@mapNotNull null
        if (p.packageName == context.packageName || p.requestedPermissions?.contains(Manifest.permission.INTERNET) != true) return@mapNotNull null
        val isSystem = app.flags and ApplicationInfo.FLAG_SYSTEM != 0 && manager.getLaunchIntentForPackage(p.packageName) == null
        Installed(p.packageName, app.loadLabel(manager).toString(), isSystem, app.loadIcon(manager).toBitmap(96, 96).asImageBitmap())
    }
}

@Composable
fun AppsPage(kept: Kept, onBack: () -> Unit) {
    val context = LocalContext.current
    val atFirst = remember { kept.apps }
    val apps by produceState<List<Installed>?>(null) {
        value = withContext(Dispatchers.IO) {
            installed(context).sortedWith(compareBy<Installed> { it.id !in atFirst }.thenBy { it.isSystem }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name })
        }
    }
    var search by remember { mutableStateOf("") }
    DisposableEffect(Unit) { // the tunnel opens anew, so not after every single switch
        onDispose { if (Store.kept.value.apps != atFirst) TunnelService.reopen(context) }
    }
    Page(stringResource(R.string.apps), onBack, isScrolling = false) {
        LazyColumn(Modifier.fillMaxSize()) {
            item {
                Column(Modifier.padding(edge), Arrangement.spacedBy(16.dp)) {
                    Text(stringResource(R.string.apps_about), color = colors.text2)
                    Input(search, { search = it }, stringResource(R.string.search))
                }
                Line()
            }
            val list = apps
            if (list == null) {
                item { Row(Modifier.padding(edge)) { Spinner() } }
            } else {
                items(list.filter { it.name.contains(search.trim(), true) || it.id.contains(search.trim(), true) }, { it.id }) { app ->
                    SwitchRow(app.name, null, app.id in kept.apps, { Image(app.icon, null, Modifier.size(32.dp)) }) { on ->
                        Store.change { it.copy(apps = if (on) it.apps + app.id else it.apps - app.id) }
                    }
                }
            }
        }
    }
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
    Page(stringResource(R.string.sites), onBack) {
        Column(Modifier.padding(edge), Arrangement.spacedBy(16.dp)) {
            Text(stringResource(R.string.sites_about), color = colors.text2)
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                Input(text, { text = it; problem = null }, stringResource(R.string.site_example), Modifier.weight(1f), problem?.let(context::say), ::add)
                Button(stringResource(R.string.add_site), ::add, isEnabled = text.isNotBlank())
            }
        }
        Line()
        for (site in kept.sites) {
            ListRow(java.net.IDN.toUnicode(site), end = {
                IconButton(R.drawable.close, stringResource(R.string.remove_site, site)) { Store.change { it.copy(sites = it.sites - site) } }
            })
        }
    }
}

@Composable
fun JournalPage(onBack: () -> Unit) {
    val status = TunnelService.status
    val events by produceState(emptyList<Event>(), status) { status.collect { value = withContext(Dispatchers.IO) { Core.events() } } }
    val sites by produceState(emptyList<Site>(), status) {
        while (true) {
            if (status.value.phase != Phase.Off) withContext(Dispatchers.IO) { TunnelService.refresh() }
            value = status.value.sites
            delay(1000)
        }
    }
    Journal(sites, events, onBack)
}

@Composable
fun Journal(sites: List<Site>, events: List<Event>, onBack: () -> Unit) {
    val context = LocalContext.current
    val time = remember { DateFormat.getTimeInstance(DateFormat.MEDIUM) }
    Page(stringResource(R.string.journal), onBack) {
        Heading(stringResource(R.string.recent))
        if (sites.isEmpty()) ListRow(stringResource(R.string.recent_none))
        for (site in sites.take(12)) {
            ListRow(site.name, end = { Text(stringResource(if (site.isDirect) R.string.went_past else R.string.went_through), style = Type.small, color = colors.text2) })
        }
        Heading(stringResource(R.string.events))
        if (events.isEmpty()) ListRow(stringResource(R.string.events_none))
        for (e in events) ListRow(context.say(e), note = time.format(Date(e.at * 1000)), noteStyle = Type.mono)
    }
}

@Composable
fun LicensesPage(onBack: () -> Unit) {
    val context = LocalContext.current
    val parts by produceState(emptyList<String>()) {
        value = withContext(Dispatchers.IO) { context.assets.open("licenses.txt").bufferedReader().readText().split("\n\u000c\n") }
    }
    Page(stringResource(R.string.licenses), onBack, isScrolling = false) {
        LazyColumn(Modifier.fillMaxSize()) {
            items(parts) {
                Text(it.trim(), Modifier.padding(edge), Type.mono, colors.text2)
                Line()
            }
        }
    }
}
