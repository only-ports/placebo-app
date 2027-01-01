package io.github.onlyports.placebo

import kotlin.io.encoding.Base64
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/**
 * The core, written in Go. It is a part of the app on phones and a service on computers, and everywhere it understands the same
 * questions: a name and JSON with what belongs to it. The answer is JSON too. Some answers take a while.
 */
fun interface CoreApi {
    fun ask(method: String, args: String): String
}

class Refusal(val problem: Problem) : Exception(problem.code)

internal val json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

/** Asks the core and reads what it says. */
object Engine {
    /** Is there before anything else of the app. */
    lateinit var core: CoreApi

    private fun ask(method: String, args: JsonObject = JsonObject(emptyMap())) = json.parseToJsonElement(core.ask(method, args.toString()))

    private fun open(method: String, args: JsonObject = JsonObject(emptyMap())): JsonObject {
        val data = ask(method, args).jsonObject
        // A status has a problem of its own, which is no refusal.
        if ("version" !in data) (data["problem"] as? JsonObject)?.let { throw Refusal(json.decodeFromJsonElement(it)) }
        return data
    }

    private fun text(text: String) = buildJsonObject { put("text", text) }

    /** Finds servers in a text or throws a Refusal. */
    fun find(text: String): List<Found> = json.decodeFromJsonElement(open("read", text(text)).getValue("servers"))

    fun site(text: String): String = (open("site", text(text)).getValue("site") as JsonPrimitive).content

    @Serializable
    private class Cleaned(val sites: List<String>, val wrong: List<String>)

    /** Cleans a whole list. The second part is what is no site. */
    fun sites(texts: List<String>): Pair<List<String>, List<String>> {
        val args = buildJsonObject { put("texts", JsonArray(texts.map(::JsonPrimitive))) }
        return json.decodeFromJsonElement<Cleaned>(open("sites", args)).let { it.sites to it.wrong }
    }

    /** Makes one file of several. Nobody can open it without the password, if there is one. Slow. */
    fun pack(files: Map<String, String>, password: String): ByteArray {
        val args = buildJsonObject {
            put("files", JsonObject(files.mapValues { JsonPrimitive(it.value) }))
            put("password", password)
        }
        return Base64.decode((open("pack", args).getValue("data") as JsonPrimitive).content)
    }

    /** Opens what pack has made, and archives of other apps. Something else comes back as one text without a name. Slow. */
    fun unpack(data: ByteArray, password: String): Map<String, String> {
        val args = buildJsonObject {
            put("data", Base64.encode(data))
            put("password", password)
        }
        return json.decodeFromJsonElement(open("unpack", args).getValue("files"))
    }

    @Serializable
    private class Time(val took: Long, val by: String)

    /** How many milliseconds a tiny page takes through a server, and by HTTP/3 or HTTP/2 if there is a choice. Slow. */
    fun time(text: String): Pair<Long, String> = json.decodeFromJsonElement<Time>(open("check", text(text))).let { it.took to it.by }

    @Serializable
    private class Row(val id: String, val title: String, val protocol: String, val address: String, val text: String)

    @Serializable
    private class Answer(val id: String, val title: String, val until: String, val phone: Int, val `this`: String, val servers: List<Row>)

    /** Asks a server for everything the access includes, or throws a Refusal. Slow. */
    fun list(server: Server, phone: Int): Listed {
        val args = buildJsonObject {
            put("id", server.id)
            put("text", server.text)
            put("phone", phone)
        }
        return json.decodeFromJsonElement<Answer>(open("list", args).getValue("list")).let { a ->
            Listed(a.id, a.title, a.until, a.phone, a.`this`, a.servers.map { Listed.Entry(it.id, Found(it.title, it.protocol, it.address, it.text)) })
        }
    }

    fun apply(kept: Kept) {
        open("set", buildJsonObject {
            put("settings", buildJsonObject {
                put("servers", JsonArray(kept.candidates().map { buildJsonObject { put("id", it.id); put("text", it.text) } }))
                put("chosen", kept.chosen)
                put("goesOn", kept.goesOn)
                put("sites", JsonArray(kept.listedSites.map(::JsonPrimitive)))
                put("only", kept.isOnlySomeSites && kept.someSites.isNotEmpty()) // nothing chosen means everything
            })
        })
    }

    @Serializable
    private class Now(
        val version: Int, val phase: Phase, val server: String, val since: Long, val took: Long, val problem: Problem? = null,
        val `in`: Long, val out: Long, val sites: List<Site>, val paths: List<Path>, val quic: String,
    )

    /** Waits until something changes after the version that was seen, but not longer than the milliseconds. */
    fun state(seen: Int, wait: Int): Status {
        val args = buildJsonObject {
            put("seen", seen)
            put("wait", wait)
        }
        return json.decodeFromJsonElement<Now>(open("status", args)).run { Status(version, phase, server, since, took, problem, `in`, out, sites, paths, quic) }
    }

    fun events(): List<Event> = ask("journal").jsonArray.map { json.decodeFromJsonElement(it) }

    /** How the system has to set up the tunnel, where the app does it. */
    fun tunnel(): Network = json.decodeFromJsonElement(open("network"))

    @Serializable
    class About(val version: String, val canTunnel: Boolean)

    /** About a core that is a service. */
    fun about(): About = aboutOf(core)
    fun aboutOf(core: CoreApi): About = json.decodeFromString(core.ask("about", "{}"))

    fun start() {
        open("start")
    }

    fun stop() {
        open("stop")
    }
}

@Serializable
data class Problem(val code: String, val values: Map<String, String> = emptyMap())

@Serializable
class Found(val title: String, val protocol: String, val address: String, val text: String)

/** A part of what a server carries: by which protocol, over TCP or UDP, and how much so far. */
@Serializable
data class Path(val name: String, val over: String, val `in`: Long, val out: Long) {
    val bytes get() = `in` + out
}

@Serializable
data class Site(val name: String, @SerialName("direct") val isDirect: Boolean)

@Serializable
class Event(val at: Long, val code: String, val values: Map<String, String> = emptyMap())

@Serializable
class Network(val mtu: Int, val dns: String, val addresses: List<String>)

@Serializable
enum class Phase {
    @SerialName("off") Off,
    @SerialName("connecting") Connecting,
    @SerialName("connected") Connected,
    @SerialName("waiting") Waiting,
    @SerialName("no-network") NoNetwork,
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

fun protocolName(id: String) = when (id) {
    "placebo" -> "Placebo"
    "vless" -> "VLESS"
    "amneziawg" -> "AmneziaWG"
    else -> id
}

/** Troubles that the app finds by itself, the core does not know about them. */
const val DENIED = "vpn-denied"
const val LOST = "vpn-lost"
