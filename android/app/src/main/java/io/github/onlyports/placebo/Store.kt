package io.github.onlyports.placebo

import android.app.Application
import android.content.Context
import android.util.AtomicFile
import java.io.FileNotFoundException
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * @param text the link or the file it was made from, a secret
 * @param list id of the list it belongs to, or empty
 * @param entry its id in that list
 * @param isNamed the title was given by hand and stays
 */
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

enum class Look { System, Light, Dark }

/** Everything a person has chosen. */
data class Kept(
    val servers: List<Server> = emptyList(),
    val chosen: String = "",
    val goesOn: Boolean = true,
    /** Sites and applications that go past the servers. */
    val sites: List<String> = emptyList(),
    val apps: Set<String> = emptySet(),
    val look: Look = Look.System,
    /** What is known about the lists of the servers, by their ids. */
    val lists: Map<String, Known> = emptyMap(),
)

/** Keeps the choices in the private folder of the app. It is left out of backups, because it holds secrets. */
object Store {
    private lateinit var file: AtomicFile
    private val state = MutableStateFlow(Kept())
    val kept: StateFlow<Kept> = state

    fun open(context: Context) {
        file = AtomicFile(context.filesDir.resolve("settings.json"))
        try {
            state.value = read(JSONObject(file.readFully().decodeToString()))
        } catch (_: FileNotFoundException) {
            // the first start
        }
        Core.apply(state.value)
    }

    @Synchronized
    fun change(edit: (Kept) -> Kept) {
        val old = state.value
        val new = edit(old)
        if (new == old) return
        Core.apply(new) // refuses what makes no sense
        val out = file.startWrite()
        try {
            out.write(write(new).toString().encodeToByteArray())
            file.finishWrite(out)
        } catch (e: Exception) {
            file.failWrite(out)
            throw e
        }
        state.value = new
    }

    /** Adds what is not there yet and returns the ids of everything that was given. */
    fun add(found: List<Found>, title: String): List<String> {
        val ids = mutableListOf<String>()
        change { kept ->
            var next = kept
            for (f in found) {
                val old = next.servers.find { it.text == f.text }?.also { s -> next = next.wantAgain(s) }
                val server = old ?: Server(UUID.randomUUID().toString(), f.title.ifBlank { title }, f.protocol, f.address, f.text)
                ids += server.id
                if (old == null) next = next.copy(servers = next.servers + server)
                if (next.chosen.isEmpty()) next = next.copy(chosen = server.id)
            }
            next
        }
        return ids
    }

    fun remove(id: String) = change { it.without(id) }

    private fun read(o: JSONObject) = Kept(
        o.getJSONArray("servers").objects().map {
            Server(
                it.getString("id"), it.getString("title"), it.getString("protocol"), it.getString("address"), it.getString("text"),
                it.optString("list"), it.optString("entry"), it.optBoolean("isNamed"),
            )
        },
        o.getString("chosen"), o.getBoolean("goesOn"), o.getJSONArray("sites").strings(), o.getJSONArray("apps").strings().toSet(),
        Look.valueOf(o.getString("look")),
        o.optJSONObject("lists")?.let { all ->
            all.keys().asSequence().associateWith { id ->
                all.getJSONObject(id).let { Known(it.getString("until"), it.getInt("phone"), it.getLong("at"), it.getJSONArray("unwanted").strings().toSet()) }
            }
        }.orEmpty(),
    )

    private fun write(k: Kept) = JSONObject()
        .put("servers", JSONArray(k.servers.map { JSONObject().put("id", it.id).put("title", it.title).put("protocol", it.protocol).put("address", it.address).put("text", it.text).put("list", it.list).put("entry", it.entry).put("isNamed", it.isNamed) }))
        .put("chosen", k.chosen).put("goesOn", k.goesOn).put("sites", JSONArray(k.sites)).put("apps", JSONArray(k.apps)).put("look", k.look.name)
        .put("lists", JSONObject().also { all -> for ((id, l) in k.lists) all.put(id, JSONObject().put("until", l.until).put("phone", l.phone).put("at", l.at).put("unwanted", JSONArray(l.unwanted))) })
}

class PlaceboApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Store.open(this)
    }
}
