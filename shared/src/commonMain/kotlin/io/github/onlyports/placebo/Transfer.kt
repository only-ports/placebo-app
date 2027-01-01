package io.github.onlyports.placebo

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.intOrNull

/** What can be moved to another device or taken from another app, each part alone. */
enum class Part { Servers, Apps, Sites }

/**
 * A list of what goes past the servers, or the only ones that go through them.
 * @param isOnly which of the lists counts, null when the file does not tell
 * @param loose entries of a list that does not tell which one it is
 */
data class Rules(val isOnly: Boolean?, val allBut: Set<String> = emptySet(), val onlyThese: Set<String> = emptySet(), val loose: Set<String> = emptySet()) {
    val isEmpty get() = allBut.isEmpty() && onlyThese.isEmpty() && loose.isEmpty()
    val size get() = (if (isOnly == true) onlyThese else allBut).size.let { if (it == 0) maxOf(allBut.size, onlyThese.size) else it } + loose.size

    internal operator fun plus(other: Rules) =
        Rules(isOnly ?: other.isOnly, allBut + other.allBut, onlyThese + other.onlyThese, loose + other.loose)
}

/** What was found in a file or in a text, from this app or another one. */
class Parcel(
    val servers: List<Server>,
    val apps: Rules,
    val sites: Rules,
    /** Rules of a kind that this app does not have. */
    val skipped: Int = 0,
    /** Only from this app: what it knows about the lists of the servers, and the choice. */
    internal val lists: Map<String, Known> = emptyMap(),
    internal val deleted: List<Server> = emptyList(),
    internal val chosen: String = "",
    internal val goesOn: Boolean? = null,
) {
    /** A file of this app. */
    val isOurs get() = goesOn != null

    /** Some links have no name. */
    fun named(title: String) = Parcel(servers.map { if (it.title.isBlank()) it.copy(title = title) else it }, apps, sites, skipped, lists, deleted, chosen, goesOn)

    val parts get() = buildSet {
        if (servers.isNotEmpty()) add(Part.Servers)
        if (!apps.isEmpty) add(Part.Apps)
        if (!sites.isEmpty) add(Part.Sites)
    }
}

/** The file of this app. Other apps find what they understand next to it. */
@Serializable
private class Ours(val placebo: Int, val parts: Set<Part>, val settings: Kept)

object Transfer {
    private const val FORMAT = 1
    private const val OURS = "placebo.json"

    /** Puts the parts into one file. */
    fun save(kept: Kept, parts: Set<Part>, password: String = ""): ByteArray = Engine.pack(files(kept, parts), password)

    internal fun files(kept: Kept, parts: Set<Part>): Map<String, String> = buildMap {
        var own = Kept()
        if (Part.Servers in parts) {
            own = own.copy(servers = kept.servers, chosen = kept.chosen, goesOn = kept.goesOn, lists = kept.lists, deleted = kept.deleted)
            val (links, files) = kept.servers.partition { "://" in it.text }
            if (links.isNotEmpty()) put("servers.txt", links.joinToString("\n", postfix = "\n") { it.text })
            for (s in files) {
                val name = s.title.map { if (it.isLetterOrDigit() || it in "-_ ") it else '-' }.joinToString("").trim().ifEmpty { "server" }
                put(generateSequence(1) { it + 1 }.map { if (it == 1) "$name.conf" else "$name $it.conf" }.first { it !in this }, s.text)
            }
        }
        if (Part.Apps in parts) {
            own = own.copy(apps = kept.apps, isOnlySome = kept.isOnlySome, someApps = kept.someApps)
            put("apps.txt", textOfApps(kept))
        }
        if (Part.Sites in parts) {
            own = own.copy(sites = kept.sites, isOnlySomeSites = kept.isOnlySomeSites, someSites = kept.someSites)
            put("sites.txt", textOfSites(kept))
        }
        put(OURS, json.encodeToString(Ours(FORMAT, parts, own)))
    }

    /** As many other apps write it: first whether the list goes past the VPN. */
    fun textOfApps(kept: Kept) = (listOf("${!kept.isOnlySome}") + kept.listed.sorted()).joinToString("\n", postfix = "\n")
    fun textOfSites(kept: Kept) = kept.listedSites.joinToString("") { it + "\n" }

    /** Opens a file, or throws a Refusal when there is nothing to take. Slow. */
    fun open(data: ByteArray, name: String, password: String = ""): Parcel {
        val files = Engine.unpack(data, password)
        return read(files.mapKeys { it.key.ifEmpty { name } })
    }

    /** @param kind what the text has to be, when it was pasted into one of the lists */
    fun read(text: String, kind: Part? = null): Parcel = read(mapOf("" to text), kind)

    internal fun read(files: Map<String, String>, kind: Part? = null): Parcel {
        files[OURS]?.let { text -> parse(text)?.let { ours(it) }?.let { return it } }
        val found = Found()
        for ((name, text) in files) found.add(text, name.substringAfterLast("/"), kind)
        val parcel = found.parcel()
        if (parcel.parts.isEmpty()) throw Refusal(found.problem ?: Problem("list-unknown"))
        return parcel
    }

    private fun parse(text: String): JsonElement? = try {
        text.trim().takeIf { it.startsWith("{") || it.startsWith("[") }?.let(json::parseToJsonElement)
    } catch (_: SerializationException) {
        null
    }

    private fun ours(data: JsonElement): Parcel? {
        val format = ((data as? JsonObject)?.get("placebo") as? JsonPrimitive)?.intOrNull ?: return null
        if (format > FORMAT) throw Refusal(Problem("file-newer"))
        val settings = try {
            json.decodeFromJsonElement<Ours>(data).settings
        } catch (_: IllegalArgumentException) {
            throw Refusal(Problem("file-broken"))
        }
        // The file may have been changed by hand, and a wrong site would make everything useless.
        val sites = Engine.sites(settings.sites)
        val some = Engine.sites(settings.someSites)
        return Parcel(
            settings.servers, Rules(settings.isOnlySome, settings.apps, settings.someApps), Rules(settings.isOnlySomeSites, sites.first.toSet(), some.first.toSet()),
            sites.second.size + some.second.size, settings.lists, settings.deleted, settings.chosen, settings.goesOn,
        )
    }

    /** Collects what the files of other apps have. */
    private class Found {
        private val servers = mutableListOf<Server>()
        private var apps = Rules(null)
        private var sites = Rules(null)
        private var skipped = 0

        /** Why there was no server where one should be. */
        var problem: Problem? = null

        fun parcel(): Parcel {
            fun clean(set: Set<String>): Set<String> {
                if (set.isEmpty()) return set
                val (good, wrong) = Engine.sites(set.toList())
                skipped += wrong.size
                return good.toSet()
            }
            val clean = Rules(sites.isOnly, clean(sites.allBut), clean(sites.onlyThese), clean(sites.loose))
            return Parcel(servers.distinctBy { it.text }, apps, clean, skipped)
        }

        fun add(text: String, name: String, kind: Part?) {
            val data = parse(text)
            when {
                data != null && known(data, kind) -> return
                data != null -> problem = problem ?: Problem("list-unknown")
                kind == null && "://" in text && servers(text, name) -> return
                kind == null && "[Interface]" in text -> {
                    appsOfFile(text)
                    servers(text, name)
                }
                else -> if (!lines(text, name, kind) && kind == null) servers(text, name) // links may be wrapped in base64
            }
        }

        private fun servers(text: String, name: String): Boolean = try {
            val title = name.substringBeforeLast(".")
            servers += Engine.find(text).map { Server("", it.title.ifBlank { title }, it.protocol, it.address, it.text) }
            true
        } catch (e: Refusal) {
            problem = problem ?: e.problem
            false
        }

        /** WireGuard keeps the applications in the file of a server. */
        private fun appsOfFile(text: String) {
            fun of(key: String) = text.lines().filter { it.substringBefore("=").trim().equals(key, true) }
                .flatMap { it.substringAfter("=", "").split(",") }.map { it.trim() }.filter(::isApp).toSet()
            val only = of("IncludedApplications")
            val but = of("ExcludedApplications")
            if (only.isNotEmpty() || but.isNotEmpty()) apps += Rules(only.isNotEmpty(), but, only)
        }

        private fun known(data: JsonElement, kind: Part?): Boolean = when (data) {
            is JsonObject -> fields(data)
            is JsonArray -> array(data, kind)
            else -> false
        }

        private fun fields(data: JsonObject): Boolean {
            ours(data)?.let {
                servers += it.servers.map { s -> s.copy(id = "", list = "", entry = "") }
                apps += it.apps
                sites += it.sites
                return true
            }
            // Hiddify: {"include": {"selected": [...]}, "exclude": {...}}
            fun selected(key: String) = ((data[key] as? JsonObject)?.get("selected") as? JsonArray)?.texts().orEmpty().filter(::isApp).toSet()
            if (data["include"] is JsonObject || data["exclude"] is JsonObject) {
                val only = selected("include")
                val but = selected("exclude")
                apps += Rules(if (only.isEmpty() == but.isEmpty()) null else only.isNotEmpty(), but, only)
                return true
            }
            // A backup of Amnezia. Its servers are in a format of their own.
            if (data.keys.none { it.startsWith("Conf/") }) return false
            fun mode(key: String) = when ((data[key] as? JsonPrimitive)?.contentOrNull) {
                "1" -> true
                "2" -> false
                else -> null
            }
            fun names(key: String): Set<String> = when (val v = data[key]) {
                is JsonObject -> v.keys
                is JsonArray -> v.mapNotNull { ((it as? JsonObject)?.let { o -> o["packageName"] ?: o["hostname"] } ?: it).text() }.toSet()
                else -> emptySet()
            }
            sites += Rules(mode("Conf/routeMode"), names("Conf/ExceptSites"), names("Conf/ForwardSites"))
            apps += Rules(mode("Conf/appsRouteMode"), names("Conf/ExceptApps").filter(::isApp).toSet(), names("Conf/ForwardApps").filter(::isApp).toSet())
            return true
        }

        private fun array(data: JsonArray, kind: Part?): Boolean {
            val objects = data.filterIsInstance<JsonObject>()
            return when {
                data.isEmpty() -> false
                objects.isEmpty() -> lines(data.texts().joinToString("\n"), "", kind)
                // Amnezia: [{"hostname": "example.org", "ips": [...]}]
                objects.any { "hostname" in it } -> {
                    sites += Rules(null, loose = objects.mapNotNull { it["hostname"].text()?.takeIf(String::isNotBlank) ?: it["ip"].text() }.toSet())
                    true
                }
                objects.any { "outboundTag" in it } -> {
                    routes(objects.filter { (it["enabled"] as? JsonPrimitive)?.contentOrNull != "false" })
                    true
                }
                else -> false
            }
        }

        /** The rules of v2rayNG and its relatives. */
        private fun routes(rules: List<JsonObject>) {
            val but = mutableSetOf<String>()
            val only = mutableSetOf<String>()
            var isOnly = false
            for (r in rules) {
                val entries = ((r["domain"] as? JsonArray)?.texts().orEmpty() + (r["ip"] as? JsonArray)?.texts().orEmpty())
                val good = entries.mapNotNull(::siteOf)
                when (r["outboundTag"].text()) {
                    "direct" -> {
                        skipped += entries.size - good.size
                        but += good
                        if (entries.isEmpty() && r["port"].text() == "0-65535") isOnly = true // the rest goes past the server
                    }
                    "proxy" -> {
                        skipped += entries.size - good.size
                        only += good
                    }
                    else -> skipped += entries.size
                }
            }
            sites += if (isOnly) Rules(true, onlyThese = only) else Rules(false, but)
        }

        /** Lists of applications or of sites, in all the ways people write them. */
        private fun lines(text: String, name: String, kind: Part?): Boolean {
            val lines = text.lines().map { it.substringBefore(" #").trim() }
                .filter { it.isNotEmpty() && !it.startsWith("#") && !it.startsWith("//") && !it.startsWith("!") && it != "payload:" }
            val mode = lines.firstOrNull()?.lowercase()?.toBooleanStrictOrNull() // true: the applications go past the VPN
            val items = lines.drop(if (mode == null) 0 else 1)
                .flatMap { line -> if (isRule(line)) listOf(line) else line.removePrefix("- ").split(',', ';', ' ', '\t') }
                .map { it.removePrefix("- ").trim().trim('\'', '"') }.filter { it.isNotEmpty() }
            val isApps = when {
                kind != null -> kind == Part.Apps
                mode != null -> true
                else -> looksLikeApps(items, name)
            }
            if (isApps) {
                val good = items.filter(::isApp).toSet()
                if (good.isEmpty()) return false
                skipped += items.size - good.size
                apps += when (mode) {
                    true -> Rules(false, good)
                    false -> Rules(true, onlyThese = good)
                    null -> Rules(null, loose = good)
                }
            } else {
                val good = items.mapNotNull(::siteOf).toSet()
                // A whole zone has no dot, and neither have the words of a letter.
                val sure = good.count { "." in it.trimEnd('.') || ":" in it.trimEnd(':') }
                if (good.isEmpty() || kind == null && (sure == 0 || sure < items.size / 2)) return false
                skipped += items.size - good.size
                sites += Rules(null, loose = good)
            }
            return true
        }
    }

    private fun JsonElement?.text() = (this as? JsonPrimitive)?.contentOrNull
    private fun JsonArray.texts() = mapNotNull { it.text() }

    private val app = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")
    private fun isApp(text: String) = app.matches(text)

    /** Of mihomo: "DOMAIN-SUFFIX,example.org,DIRECT". */
    private fun isRule(line: String) = line.removePrefix("- ").trim('\'', '"').substringBefore(",").let { it == it.uppercase() && (it.startsWith("DOMAIN") || it.startsWith("IP-CIDR")) }

    /** The site of one rule, or null when it is a kind that this app does not have: words, patterns, ready sets. */
    private fun siteOf(rule: String): String? {
        val parts = rule.split(",")
        return when {
            parts.size > 1 -> parts[1].trim().takeIf { parts[0] in setOf("DOMAIN", "DOMAIN-SUFFIX", "IP-CIDR", "IP-CIDR6") }
            rule.startsWith("||") -> rule.removePrefix("||").substringBefore("^")
            rule.startsWith("+.") -> rule.removePrefix("+.")
            else -> when (rule.substringBefore(":", "")) {
                "domain", "full" -> rule.substringAfter(":")
                "geosite", "geoip", "keyword", "regexp", "ext", "ext-domain", "ext-ip" -> null
                else -> rule
            }
        }?.takeIf { it.isNotEmpty() && "*" !in it.removePrefix("*.") }
    }

    /** "com.example.bank" is an application, and "bank.example.com" is a site. The zone stands at the other end. */
    private fun looksLikeApps(items: List<String>, name: String): Boolean {
        val zones = setOf("com", "org", "net", "app", "info", "dev", "edu", "gov")
        fun isZone(label: String) = label.length == 2 || label.lowercase() in zones
        val apps = items.count { isApp(it) && isZone(it.substringBefore(".")) && !isZone(it.substringAfterLast(".")) }
        val sites = items.count { isZone(it.substringAfterLast(".")) && !isZone(it.substringBefore(".")) }
        return if (apps == sites) "app" in name.lowercase() || "package" in name.lowercase() else apps > sites
    }
}

/** What a list becomes together with another one. */
private fun merge(isReplaced: Boolean, old: Set<String>, new: Set<String>) = if (isReplaced) new else old + new

/** Takes the wanted parts. Whoever replaces a part wants nothing of the old one to stay. */
fun Kept.with(p: Parcel, wanted: Set<Part>, isReplaced: Boolean, newId: () -> String = ::newId): Kept {
    var next = this
    if (Part.Servers in wanted && p.servers.isNotEmpty()) next = next.withServers(p, isReplaced, newId)
    if (Part.Apps in wanted && !p.apps.isEmpty) {
        val isOnly = p.apps.isOnly ?: isOnlySome
        next = next.copy(
            isOnlySome = isOnly,
            apps = merge(isReplaced, apps, p.apps.allBut + if (isOnly) emptySet() else p.apps.loose),
            someApps = merge(isReplaced, someApps, p.apps.onlyThese + if (isOnly) p.apps.loose else emptySet()),
        )
    }
    if (Part.Sites in wanted && !p.sites.isEmpty) {
        val isOnly = p.sites.isOnly ?: isOnlySomeSites
        next = next.copy(
            isOnlySomeSites = isOnly,
            sites = merge(isReplaced, sites.toSet(), p.sites.allBut + if (isOnly) emptySet() else p.sites.loose).sorted(),
            someSites = merge(isReplaced, someSites.toSet(), p.sites.onlyThese + if (isOnly) p.sites.loose else emptySet()).sorted(),
        )
    }
    return next
}

private fun Kept.withServers(p: Parcel, isReplaced: Boolean, newId: () -> String): Kept {
    val again = if (isReplaced) null else deleted.find { d -> p.servers.any { it.text == d.text } }
    if (again != null) return back(again.id).withServers(p, false, newId)
    val old = if (isReplaced) emptyList() else servers
    val ids = mutableMapOf<String, String>() // of the other device, to those of this one
    val next = old.toMutableList()
    for (s in p.servers) {
        val same = next.find { it.text == s.text || s.list.isNotEmpty() && it.list == s.list && it.entry == s.entry }
        val server = same ?: s.copy(id = newId())
        if (same == null) next += server
        if (s.id.isNotEmpty()) ids[s.id] = server.id
    }
    val known = if (isReplaced) emptyMap() else lists
    // The number of a phone stays with the phone: two of them with one key of AmneziaWG would push each other out.
    val fresh = p.lists.filterKeys { it !in known }.mapValues { (id, list) -> list.copy(phone = lists[id]?.phone ?: 0) }
    return copy(
        servers = next,
        chosen = if (next.any { it.id == chosen }) chosen else ids[p.chosen] ?: next.firstOrNull()?.id.orEmpty(),
        goesOn = if (isReplaced) p.goesOn ?: goesOn else goesOn,
        lists = known + fresh,
        deleted = (if (isReplaced) emptyList() else deleted) + p.deleted.filter { it.list in fresh }.map { it.copy(id = newId()) },
    )
}
