package io.github.onlyports.placebo.ui

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import io.github.onlyports.placebo.Engine
import io.github.onlyports.placebo.Found
import io.github.onlyports.placebo.LOST
import io.github.onlyports.placebo.Lists
import io.github.onlyports.placebo.Parcel
import io.github.onlyports.placebo.Part
import io.github.onlyports.placebo.Phase
import io.github.onlyports.placebo.Problem
import io.github.onlyports.placebo.Refusal
import io.github.onlyports.placebo.Store
import io.github.onlyports.placebo.Transfer
import io.github.onlyports.placebo.Tunnel
import io.github.onlyports.placebo.ui.res.*
import io.github.onlyports.placebo.with
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.stringResource

sealed interface Place {
    data object Add : Place
    data object Scan : Place
    data object Settings : Place
    data object Apps : Place
    data object Sites : Place
    data object Journal : Place
    data object Licenses : Place
    data object Transfer : Place
    data object Load : Place
    data class OneServer(val id: String) : Place
}

/** What is on the screen. It outlives the pages. */
class App(private val scope: CoroutineScope) {
    /** Pages over the first one. */
    val places = mutableStateListOf<Place>()

    /** A text that came from another app or from the camera and could not be read. */
    private var problem by mutableStateOf<Problem?>(null)

    private var opened by mutableStateOf<Opened?>(null)

    /** Why the tunnel does not open, until somebody tries again. */
    var trouble by mutableStateOf<Problem?>(null)
    private val checks = Checks(scope)
    private val pace = Pace()

    /** How a server without a name is called. A link may come before the first page is drawn. */
    var unnamed = ""

    fun back() {
        places.removeLastOrNull()
        problem = null
    }

    /** Keeps the servers from a text and goes back to the list. Returns false when there is nothing of use in it. */
    fun add(text: String): Boolean {
        try {
            added(Store.add(Engine.find(text), unnamed))
        } catch (e: Refusal) {
            problem = e.problem
            val parcel = try { // maybe a list of sites, or something else from another app
                Transfer.read(text)
            } catch (_: Refusal) {
                return false
            }
            show(Opened(ByteArray(0), "", parcel))
        }
        return true
    }

    private fun added(ids: List<String>) {
        Lists.refresh(ids)
        problem = null
        places.clear()
    }

    private fun show(file: Opened) {
        opened = file
        problem = null
        if (places.lastOrNull() != Place.Load) places += Place.Load
    }

    /** Opens a file. When it has only servers, they are added at once, and otherwise somebody has to choose. */
    fun open(data: ByteArray, name: String, password: String = "") {
        scope.launch {
            try {
                val parcel = withContext(Dispatchers.IO) { Transfer.open(data, name, password) }
                if (parcel.parts == setOf(Part.Servers) && !parcel.isOurs) {
                    added(Store.add(parcel.servers.map { Found(it.title, it.protocol, it.address, it.text) }, unnamed))
                } else {
                    show(Opened(data, name, parcel))
                }
            } catch (e: Refusal) {
                if (e.problem.code.startsWith("password-")) {
                    show(Opened(data, name, null, e.problem))
                } else {
                    places.remove(Place.Load)
                    problem = e.problem
                    if (places.lastOrNull() != Place.Transfer && places.lastOrNull() != Place.Add) places += Place.Add
                }
            }
        }
    }

    private fun take(parcel: Parcel, parts: Set<Part>, isReplaced: Boolean) {
        Store.change { it.with(parcel.named(unnamed), parts, isReplaced) }
        added(if (Part.Servers in parts) Store.kept.value.servers.map { it.id } else emptyList())
        opened = null
    }

    /** A link that was opened in another app. */
    fun take(text: String) {
        if (!add(text) && places.lastOrNull() != Place.Add) places += Place.Add
    }

    /** `others` draws the pages that only some systems have. */
    @Composable
    fun Pages(onToggle: () -> Unit, others: @Composable (Place, Problem?) -> Unit = { _, _ -> }) {
        unnamed = stringResource(Res.string.new_server)
        BoxWithConstraints {
            CompositionLocalProvider(LocalIsWide provides (maxWidth >= 840.dp)) { Turning(onToggle, others) }
        }
    }

    @Composable
    private fun Turning(onToggle: () -> Unit, others: @Composable (Place, Problem?) -> Unit) {
        val kept by Store.kept.collectAsState()
        Turn(places) { place ->
            when (place) {
                null -> {
                    val status by Tunnel.now.status.collectAsState()
                    val isLost by Tunnel.now.isLost.collectAsState()
                    val trouble = trouble ?: if (isLost && status.phase == Phase.Off) Problem(LOST) else null
                    HomePage(kept, status, trouble, checks, pace, onToggle, ::add, ::open) { places += it }
                }
                Place.Add -> AddPage(problem, ::add, ::open, ::back) { places += it }
                Place.Settings -> SettingsPage(kept, ::back) { places += it }
                Place.Sites -> SitesPage(kept, ::back)
                Place.Journal -> JournalPage(::back)
                Place.Licenses -> LicensesPage(::back)
                Place.Transfer -> TransferPage(kept, problem, ::open, ::back)
                Place.Load -> opened?.let { file ->
                    val device = LocalDevice.current
                    LoadPage(file, { open(file.data, file.name, it) }, { parcel, parts, isReplaced ->
                        take(parcel, parts, isReplaced)
                        if (Part.Apps in parts) device.appsChanged()
                    }, ::back)
                }
                is Place.OneServer -> ServerPage(kept, kept.servers.find { it.id == place.id }, checks, ::back)
                else -> others(place, problem)
            }
        }
    }
}
