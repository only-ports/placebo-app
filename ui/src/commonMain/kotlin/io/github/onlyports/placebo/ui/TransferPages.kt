package io.github.onlyports.placebo.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.github.onlyports.placebo.Kept
import io.github.onlyports.placebo.Parcel
import io.github.onlyports.placebo.Part
import io.github.onlyports.placebo.Problem
import io.github.onlyports.placebo.Refusal
import io.github.onlyports.placebo.Rules
import io.github.onlyports.placebo.Transfer
import io.github.onlyports.placebo.listed
import io.github.onlyports.placebo.listedSites
import io.github.onlyports.placebo.ui.res.*
import kotlin.time.Clock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.stringResource

/** A file that somebody has opened, until it is decided what to take from it. */
class Opened(val data: ByteArray, val name: String, val parcel: Parcel?, val problem: Problem? = null)

/** A part that can be taken or left. */
@Composable
private fun PartRow(part: Part, note: String, count: Int, isOn: Boolean, onChange: (Boolean) -> Unit) {
    val (title, icon) = when (part) {
        Part.Servers -> Res.string.servers to Res.drawable.nodes
        Part.Apps -> Res.string.apps to Res.drawable.apps
        Part.Sites -> Res.string.sites to Res.drawable.globe
    }
    ListRow(
        stringResource(title), Modifier.toggleable(isOn, role = Role.Switch, onValueChange = onChange), { Mark(icon) },
        below = { Text(note, style = Type.small, color = colors.text2, maxLines = 2) },
    ) {
        Count(count)
        Switch(isOn)
    }
}

private fun <T> Set<T>.with(one: T, isIn: Boolean) = if (isIn) this + one else this - one

@Composable
private fun modeOf(isOnly: Boolean) = stringResource(if (isOnly) Res.string.only_some else Res.string.all_but)

/** Saves the choices to a file and opens such files, also those of other apps. */
@Composable
fun TransferPage(kept: Kept, problem: Problem?, onOpen: (ByteArray, String) -> Unit, onBack: () -> Unit) {
    val device = LocalDevice.current
    val scope = rememberCoroutineScope()
    var left by remember { mutableStateOf(emptySet<Part>()) }
    var password by remember { mutableStateOf("") }
    var isBusy by remember { mutableStateOf(false) }
    var isSaved by remember { mutableStateOf<Boolean?>(null) }
    val parts = buildList {
        if (kept.servers.isNotEmpty()) add(Triple(Part.Servers, kept.servers.joinToString { it.title }, kept.servers.size))
        if (device.hasApps) add(Triple(Part.Apps, modeOf(kept.isOnlySome), kept.listed.size))
        add(Triple(Part.Sites, modeOf(kept.isOnlySomeSites), kept.listedSites.size))
    }
    val wanted = parts.map { it.first }.toSet() - left
    val open = device.files(onOpen)
    val save = device.saving { isSaved = it }
    fun start() {
        isBusy = true
        isSaved = null
        scope.launch {
            val day = Clock.System.now().toString().substringBefore("T")
            val file = withContext(Dispatchers.IO) { Transfer.save(kept, wanted, password) }
            isBusy = false
            save(if (password.isEmpty()) "placebo-$day.zip" else "placebo-$day.placebo", file)
        }
    }
    Page(stringResource(Res.string.transfer), onBack) {
        Column {
            Unfold(problem) { Notice(say(it), Modifier.padding(bottom = 16.dp), isDanger = true) }
            Section(stringResource(Res.string.load), Res.drawable.down, info = stringResource(Res.string.load_about)) {
                Button(stringResource(Res.string.choose_file), open, Modifier.padding(edge).fillMaxWidth(), icon = Res.drawable.file)
            }
        }
        Section(stringResource(Res.string.save), Res.drawable.up, info = stringResource(Res.string.save_about)) {
            parts.forEachIndexed { i, (part, note, count) ->
                if (i > 0) Line()
                PartRow(part, note, count, part in wanted) { left = left.with(part, !it); isSaved = null }
            }
            Line()
            Column(Modifier.padding(edge), Arrangement.spacedBy(12.dp)) {
                Input(password, { password = it; isSaved = null }, stringResource(Res.string.password_new))
                Unfold(Part.Servers in wanted && password.isEmpty()) { Text(stringResource(Res.string.save_secret), style = Type.small, color = colors.text3) }
                Unfold(isSaved == false) { Notice(Said(stringResource(Res.string.save_failed)), isDanger = true) }
                Button(
                    stringResource(if (isSaved == true) Res.string.saved else Res.string.save), ::start, Modifier.fillMaxWidth(), Kind.Main,
                    if (isSaved == true) Res.drawable.check else Res.drawable.file, isBusy, wanted.isNotEmpty(),
                )
            }
        }
    }
}

/** Shows what a file has before anything changes. */
@Composable
fun LoadPage(opened: Opened, onPassword: (String) -> Unit, onTake: (Parcel, Set<Part>, Boolean) -> Unit, onBack: () -> Unit) {
    Page(stringResource(Res.string.load), onBack) {
        val parcel = opened.parcel
        if (parcel == null) Locked(opened, onPassword) else Contents(parcel, onTake)
    }
}

@Composable
private fun Locked(opened: Opened, onPassword: (String) -> Unit) {
    var password by remember { mutableStateOf("") }
    var isBusy by remember(opened) { mutableStateOf(false) }
    fun open() {
        if (password.isEmpty()) return
        isBusy = true
        onPassword(password)
    }
    Section(opened.name.ifEmpty { stringResource(Res.string.file) }, Res.drawable.file) {
        Column(Modifier.padding(edge), Arrangement.spacedBy(12.dp)) {
            val problem = opened.problem?.takeIf { it.code != "password-needed" }
            Input(password, { password = it }, stringResource(Res.string.password), problem = problem?.let { say(it).title }, onDone = ::open)
            Button(stringResource(Res.string.open), ::open, Modifier.fillMaxWidth(), Kind.Main, isBusy = isBusy, isEnabled = password.isNotEmpty())
        }
    }
}

@Composable
private fun Contents(parcel: Parcel, onTake: (Parcel, Set<Part>, Boolean) -> Unit) {
    var wanted by remember(parcel) { mutableStateOf(parcel.parts) }
    var isReplaced by remember(parcel) { mutableStateOf(false) }
    @Composable
    fun note(rules: Rules) = rules.isOnly?.let { modeOf(it) } ?: stringResource(Res.string.list_current)
    Section(stringResource(Res.string.load_what), Res.drawable.file) {
        parcel.parts.forEachIndexed { i, part ->
            if (i > 0) Line()
            val (note, count) = when (part) {
                Part.Servers -> parcel.servers.joinToString { it.title.ifBlank { it.address } } to parcel.servers.size
                Part.Apps -> note(parcel.apps) to parcel.apps.size
                Part.Sites -> note(parcel.sites) to parcel.sites.size
            }
            PartRow(part, note, count, part in wanted) { wanted = wanted.with(part, it) }
        }
    }
    if (parcel.skipped > 0) Notice(Said(stringResource(Res.string.skipped, parcel.skipped), stringResource(Res.string.skipped_more)))
    Choice(
        listOf(Triple(false, stringResource(Res.string.load_add), Res.drawable.plus), Triple(true, stringResource(Res.string.load_replace), Res.drawable.refresh)),
        isReplaced,
    ) { isReplaced = it }
    Unfold(isReplaced) { Text(stringResource(Res.string.load_replace_about), style = Type.small, color = colors.text2) }
    Button(stringResource(Res.string.load), { onTake(parcel, wanted, isReplaced) }, Modifier.fillMaxWidth(), Kind.Main, isEnabled = wanted.isNotEmpty())
}

/** Copies a list, and adds one from the clipboard in any form that other apps use. */
@Composable
fun CopyAndPaste(part: Part, text: () -> String, isEmpty: Boolean, onProblem: (Problem?) -> Unit, onPaste: (Parcel) -> Unit) {
    val device = LocalDevice.current
    var isCopied by remember { mutableStateOf(false) }
    if (isCopied) LaunchedEffect(Unit) {
        delay(1500)
        isCopied = false
    }
    if (!isEmpty) IconButton(if (isCopied) Res.drawable.check else Res.drawable.copy, stringResource(Res.string.list_copy), color = if (isCopied) colors.good else colors.text2) {
        device.copy(text())
        isCopied = true
    }
    IconButton(Res.drawable.paste, stringResource(Res.string.list_paste)) {
        try {
            onPaste(Transfer.read(device.clipboard(), part))
            onProblem(null)
        } catch (e: Refusal) {
            onProblem(e.problem)
        }
    }
}
