package io.github.onlyports.placebo

import android.Manifest
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import io.github.onlyports.placebo.ui.Block
import io.github.onlyports.placebo.ui.Choice
import io.github.onlyports.placebo.ui.CopyAndPaste
import io.github.onlyports.placebo.ui.Count
import io.github.onlyports.placebo.ui.Input
import io.github.onlyports.placebo.ui.Line
import io.github.onlyports.placebo.ui.NoRows
import io.github.onlyports.placebo.ui.Notice
import io.github.onlyports.placebo.ui.Page
import io.github.onlyports.placebo.ui.Said
import io.github.onlyports.placebo.ui.SwitchRow
import io.github.onlyports.placebo.ui.Unfold
import io.github.onlyports.placebo.ui.colors
import io.github.onlyports.placebo.ui.corners
import io.github.onlyports.placebo.ui.edge
import io.github.onlyports.placebo.ui.move
import io.github.onlyports.placebo.ui.quick
import io.github.onlyports.placebo.ui.res.*
import io.github.onlyports.placebo.ui.say
import io.github.onlyports.placebo.ui.widest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.stringResource

class Installed(val id: String, val name: String, val isSystem: Boolean, val icon: ImageBitmap)

/** Applications that can go to the internet. */
object Applications {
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
    val atFirst = remember { kept.isOnlySome to kept.listed }
    LaunchedEffect(Unit) { if (Applications.list == null) Applications.load(context) }
    DisposableEffect(Unit) { // the tunnel opens anew, so not after every single switch
        onDispose { if (Store.kept.value.run { isOnlySome to listed } != atFirst) TunnelService.reopen(context) }
    }
    Apps(Applications.list, kept, onBack, { only -> Store.change { it.copy(isOnlySome = only) } }, { found -> Store.change { it.with(found, setOf(Part.Apps), false) } }) { id, on ->
        Store.change { it.withListed(if (on) it.listed + id else it.listed - id) }
    }
}

@Composable
fun Apps(all: List<Installed>?, kept: Kept, onBack: () -> Unit, onMode: (Boolean) -> Unit, onPaste: (Parcel) -> Unit, onChange: (String, Boolean) -> Unit) {
    val chosen = kept.listed
    val isOnlySome = kept.isOnlySome
    var problem by remember { mutableStateOf<Problem?>(null) }
    val atFirst = remember(isOnlySome) { chosen }
    val sorted = remember(all, isOnlySome) { all?.sortedWith(compareBy<Installed> { it.id !in atFirst }.thenBy { it.isSystem }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }) }
    var search by remember { mutableStateOf("") }
    Page(stringResource(Res.string.apps), onBack, stringResource(Res.string.apps_about), isScrolling = false, action = {
        // Applications that are not on this phone stay in the list, but nobody sees them here.
        val seen = all?.count { it.id in chosen } ?: chosen.size
        if (seen > 0) Row(Modifier.padding(end = 4.dp)) { Count(seen) }
        CopyAndPaste(Part.Apps, { Transfer.textOfApps(kept) }, chosen.isEmpty(), { problem = it }, onPaste)
    }) {
        Column(Modifier.widthIn(max = widest).weight(1f).navigationBarsPadding().padding(edge), Arrangement.spacedBy(12.dp)) {
            Choice(
                listOf(Triple(false, stringResource(Res.string.all_but), Res.drawable.split), Triple(true, stringResource(Res.string.only_some), Res.drawable.nodes)),
                isOnlySome, onMode,
            )
            Unfold(isOnlySome && chosen.isEmpty()) { Notice(Said(stringResource(Res.string.only_none))) }
            Unfold(problem) { Notice(say(it), isDanger = true) }
            Input(search, { search = it }, stringResource(Res.string.search), icon = Res.drawable.search)
            if (sorted == null) {
                Block { repeat(8) { i -> if (i > 0) Line(); Blank() } }
            } else {
                val found = remember(sorted, search) { sorted.filter { it.name.contains(search.trim(), true) || it.id.contains(search.trim(), true) } }
                Block {
                    if (found.isEmpty()) NoRows(stringResource(Res.string.search_none))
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
