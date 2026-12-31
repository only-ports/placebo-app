package io.github.onlyports.placebo

import org.json.JSONArray
import org.json.JSONObject

/** The core, written in Go: core/android/main.go. Answers are JSON in UTF-8. */
object Core {
    init {
        System.loadLibrary("core")
    }

    private external fun read(text: String): ByteArray
    private external fun cleanSite(text: String): ByteArray
    private external fun check(text: String): ByteArray
    private external fun list(id: String, text: String, phone: Int): ByteArray
    private external fun set(settings: String): ByteArray
    private external fun network(): ByteArray
    private external fun status(seen: Int, wait: Int): ByteArray
    private external fun journal(): ByteArray

    /** Takes the descriptor of the tunnel for itself. */
    external fun start(tunnel: Int)
    external fun stop()

    /** The device has moved to another network, or has none. */
    external fun moved(isOnline: Boolean)

    class Refusal(val problem: Problem) : Exception(problem.code)

    private fun open(answer: ByteArray): JSONObject {
        val data = JSONObject(answer.decodeToString())
        if (!data.has("version")) data.optJSONObject("problem")?.let { throw Refusal(problemOf(it)) }
        return data
    }

    private fun valuesOf(o: JSONObject?): Map<String, String> = o?.keys()?.asSequence()?.associateWith { o.getString(it) }.orEmpty()
    private fun problemOf(o: JSONObject) = Problem(o.getString("code"), valuesOf(o.optJSONObject("values")))

    /** Finds servers in a text or throws a Refusal. */
    fun find(text: String): List<Found> = open(read(text)).getJSONArray("servers").objects().map {
        Found(it.getString("title"), it.getString("protocol"), it.getString("address"), it.getString("text"))
    }

    fun site(text: String): String = open(cleanSite(text)).getString("site")

    /** How many milliseconds a tiny page takes through a server, and by HTTP/3 or HTTP/2 if there is a choice. Slow. */
    fun time(text: String): Pair<Long, String> = open(check(text)).let { it.getLong("took") to it.getString("by") }

    /** Asks a server for everything the access includes, or throws a Refusal. Slow. */
    fun list(server: Server, phone: Int): Listed = open(list(server.id, server.text, phone)).getJSONObject("list").let { l ->
        Listed(
            l.getString("id"), l.getString("title"), l.getString("until"), l.getInt("phone"), l.getString("this"),
            l.getJSONArray("servers").objects().map {
                Listed.Entry(it.getString("id"), Found(it.getString("title"), it.getString("protocol"), it.getString("address"), it.getString("text")))
            },
        )
    }

    fun apply(kept: Kept) {
        val servers = JSONArray(kept.candidates().map { JSONObject().put("id", it.id).put("text", it.text) })
        open(set(JSONObject().put("servers", servers).put("chosen", kept.chosen).put("goesOn", kept.goesOn).put("direct", JSONArray(kept.sites)).toString()))
    }

    class Network(val mtu: Int, val dns: String, val addresses: List<String>)

    /** How the system has to set up the tunnel. */
    fun tunnel(): Network = open(network()).let { Network(it.getInt("mtu"), it.getString("dns"), it.getJSONArray("addresses").strings()) }

    /** Waits until something changes after the version that was seen, but not longer than the milliseconds. */
    fun state(seen: Int, wait: Int): Status = open(status(seen, wait)).let { s ->
        Status(
            s.getInt("version"), Phase.of(s.getString("phase")), s.getString("server"), s.getLong("since"), s.getLong("took"),
            s.optJSONObject("problem")?.let(::problemOf), s.getLong("in"), s.getLong("out"),
            s.getJSONArray("sites").objects().map { Site(it.getString("name"), it.getBoolean("direct")) },
            s.getJSONArray("paths").objects().map { Path(it.getString("name"), it.getString("over"), it.getLong("in") + it.getLong("out")) }, s.getString("quic"),
        )
    }

    fun events(): List<Event> = JSONArray(journal().decodeToString()).objects().map {
        Event(it.getLong("at"), it.getString("code"), valuesOf(it.optJSONObject("values")))
    }
}

data class Problem(val code: String, val values: Map<String, String> = emptyMap())
class Found(val title: String, val protocol: String, val address: String, val text: String)
/** A part of what a server carries: by which protocol, over TCP or UDP, and how much so far. */
data class Path(val name: String, val over: String, val bytes: Long)
data class Site(val name: String, val isDirect: Boolean)
class Event(val at: Long, val code: String, val values: Map<String, String>)

enum class Phase(private val code: String) {
    Off("off"), Connecting("connecting"), Connected("connected"), Waiting("waiting"), NoNetwork("no-network");

    companion object {
        fun of(code: String) = entries.first { it.code == code }
    }
}

data class Status(
    val version: Int = -1,
    val phase: Phase = Phase.Off,
    /** Id of the server that works or is being tried. */
    val server: String = "",
    val since: Long = 0,
    val took: Long = 0,
    val problem: Problem? = null,
    val received: Long = 0,
    val sent: Long = 0,
    val sites: List<Site> = emptyList(),
    val paths: List<Path> = emptyList(),
    /** How the network treats HTTP/3: works, slow, blocked, or empty when that does not matter. */
    val quic: String = "",
)

fun JSONArray.objects(): List<JSONObject> = List(length()) { getJSONObject(it) }
fun JSONArray.strings(): List<String> = List(length()) { getString(it) }
