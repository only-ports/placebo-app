package io.github.onlyports.placebo

import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable

/**
 * @param text the link or the file it was made from, a secret
 * @param list id of the list it belongs to, or empty
 * @param entry its id in that list
 * @param isNamed the title was given by hand and stays
 */
@Serializable
data class Server(
    val id: String,
    val title: String,
    val protocol: String,
    val address: String,
    val text: String,
    val list: String = "",
    val entry: String = "",
    val isNamed: Boolean = false,
)

@Serializable
enum class Look { System, Light, Dark }

/** Everything a person has chosen. */
@Serializable
data class Kept(
    val servers: List<Server> = emptyList(),
    val chosen: String = "",
    /** To another protocol of the same way when the chosen server does not answer. */
    val goesOn: Boolean = true,
    /** Sites and applications that go past the servers. */
    val sites: List<String> = emptyList(),
    val apps: Set<String> = emptySet(),

    /** The other way around: only these applications go through the servers. Both lists stay when somebody changes between them. */
    val isOnlySome: Boolean = false,
    val someApps: Set<String> = emptySet(),
    val isOnlySomeSites: Boolean = false,
    val someSites: List<String> = emptyList(),
    val look: Look = Look.System,
    /** What is known about the lists of the servers, by their ids. */
    val lists: Map<String, Known> = emptyMap(),
    /** Servers of the lists that were deleted by hand. */
    val deleted: List<Server> = emptyList(),
)

/** The list of applications that counts now. */
val Kept.listed get() = if (isOnlySome) someApps else apps

fun Kept.withListed(apps: Set<String>) = if (isOnlySome) copy(someApps = apps) else copy(apps = apps)

/** The list of sites that counts now. */
val Kept.listedSites get() = if (isOnlySomeSites) someSites else sites

fun Kept.withListedSites(sites: List<String>) = sites.distinct().sorted().let { if (isOnlySomeSites) copy(someSites = it) else copy(sites = it) }

/** A place for one text that only this app can read. It is replaced as a whole or not at all. */
interface Drawer {
    /** Null when nothing was put there yet. */
    fun read(): String?
    fun write(text: String)
}

/** Keeps the choices. They hold secrets, so they never leave the device by themselves. */
object Store {
    private lateinit var drawer: Drawer
    private val lock = Lock()
    private val state = MutableStateFlow(Kept())
    val kept: StateFlow<Kept> = state

    fun open(drawer: Drawer) {
        this.drawer = drawer
        drawer.read()?.let { state.value = json.decodeFromString(it) }
        Engine.apply(state.value)
    }

    fun change(edit: (Kept) -> Kept) = lock.hold {
        val old = state.value
        val new = edit(old)
        if (new != old) {
            Engine.apply(new) // refuses what makes no sense
            drawer.write(json.encodeToString(new))
            state.value = new
        }
    }

    /** Adds what is not there yet and returns the ids of everything that was given. */
    fun add(found: List<Found>, title: String): List<String> {
        val ids = mutableListOf<String>()
        change { kept ->
            var next = kept
            for (f in found) {
                next.deleted.find { it.text == f.text }?.let { next = next.back(it.id) }
                val old = next.servers.find { it.text == f.text }?.also { s -> next = next.wantAgain(s) }
                val server = old ?: Server(newId(), f.title.ifBlank { title }, f.protocol, f.address, f.text)
                ids += server.id
                if (old == null) next = next.copy(servers = next.servers + server)
                if (next.chosen.isEmpty()) next = next.copy(chosen = server.id)
            }
            next
        }
        return ids
    }

    fun remove(id: String) = change { it.without(id) }

    fun back(id: String) = change { it.back(id) }
}

@OptIn(ExperimentalUuidApi::class)
internal fun newId() = Uuid.random().toString()
