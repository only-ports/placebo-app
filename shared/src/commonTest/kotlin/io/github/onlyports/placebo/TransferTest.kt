package io.github.onlyports.placebo

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class TransferTest {
    /** Does what the real core does, only worse. */
    init {
        Engine.core = CoreApi { method, args ->
            val a = json.parseToJsonElement(args).jsonObject
            fun list(texts: List<String>) = texts.joinToString(",", "[", "]") { "\"$it\"" }
            when (method) {
                "sites" -> a.getValue("texts").jsonArray.map { it.jsonPrimitive.content }.partition { '!' !in it }.let { (good, wrong) -> """{"sites":${list(good)},"wrong":${list(wrong)}}""" }
                "read" -> {
                    val text = a.getValue("text").jsonPrimitive.content
                    val found = if ("[Interface]" in text) listOf("file") else text.lines().filter { it.startsWith("vless://") }
                    if (found.isEmpty()) """{"problem":{"code":"link-unknown"}}"""
                    else """{"servers":${found.joinToString(",", "[", "]") { """{"title":"${it.substringAfter("#", "")}","protocol":"p","address":"a","text":"$it"}""" }}}"""
                }
                else -> error(method)
            }
        }
    }

    private val kept = Kept(
        listOf(Server("1", "Home", "placebo", "a", "placebo://x", "anna", "one"), Server("2", "My: file", "amneziawg", "b", "[Interface]"), Server("3", "My/ file", "amneziawg", "b", "[Interface]2")),
        chosen = "2", goesOn = false, sites = listOf("example.com"), apps = setOf("com.example.bank"), isOnlySome = true, someApps = setOf("com.example.chat"),
        lists = mapOf("anna" to Known("2027-03-01", 2, 5)),
    )

    private fun read(text: String, name: String = "", kind: Part? = null) = Transfer.read(mapOf(name to text), kind)

    @Test
    fun everythingComesBack() {
        val files = Transfer.files(kept, Part.entries.toSet())
        assertEquals(setOf("servers.txt", "My- file.conf", "My- file 2.conf", "apps.txt", "sites.txt", "placebo.json"), files.keys)
        assertEquals("false\ncom.example.chat\n", files["apps.txt"])
        val parcel = Transfer.read(files)
        assertEquals(Part.entries.toSet(), parcel.parts)
        var id = 10
        val new = Kept().with(parcel, Part.entries.toSet(), true) { "${id++}" }
        // Another device gets a number of its own from the server.
        assertEquals(kept.copy(servers = kept.servers.mapIndexed { i, s -> s.copy(id = "${10 + i}") }, chosen = "11", lists = mapOf("anna" to Known("2027-03-01", 0, 5))), new)
        assertEquals(kept, kept.with(parcel, Part.entries.toSet(), false))
        assertEquals(kept.lists, kept.with(parcel, Part.entries.toSet(), true).lists)
    }

    @Test
    fun onlyTheWantedParts() {
        val files = Transfer.files(kept, setOf(Part.Sites))
        assertTrue("placebo://" !in files.values.joinToString() && "com.example" !in files.values.joinToString())
        val parcel = Transfer.read(files)
        assertEquals(setOf(Part.Sites), parcel.parts)
        assertEquals(kept, kept.with(parcel, emptySet(), true))
        val other = Kept(sites = listOf("a.example"))
        assertEquals(listOf("a.example", "example.com"), other.with(parcel, setOf(Part.Sites), false).sites)
        assertEquals(listOf("example.com"), other.with(parcel, setOf(Part.Sites), true).sites)
    }

    @Test
    fun newerAndBrokenFiles() {
        assertEquals("file-newer", assertFailsWith<Refusal> { read("""{"placebo":2,"parts":["Else"]}""") }.problem.code)
        assertEquals("file-broken", assertFailsWith<Refusal> { read("""{"placebo":1,"settings":7}""") }.problem.code)
        for (text in listOf("", "hello", "a letter to somebody, without anything of use.", "{}", "[]", "[[1]]", "{\"a\": 1}", "true")) assertFailsWith<Refusal>(text) { read(text) }
    }

    @Test
    fun listsOfApplications() {
        val two = setOf("com.example.bank", "org.example.chat")
        assertEquals(Rules(false, two), read("true\ncom.example.bank\norg.example.chat\n").apps) // v2rayNG, NekoBox
        assertEquals(Rules(true, onlyThese = two), read("false\ncom.example.bank\norg.example.chat").apps)
        for (text in listOf("com.example.bank\norg.example.chat", "com.example.bank, org.example.chat", "- com.example.bank\n- org.example.chat", """["com.example.bank","org.example.chat"]"""))
            assertEquals(Rules(null, loose = two), read(text).apps, text)
        assertEquals(Rules(true, onlyThese = two), read("""{"include":{"selected":["com.example.bank","org.example.chat"],"deselected":["a.b"]},"exclude":{"selected":[]}}""").apps)
        assertEquals(Rules(null, setOf("a.b"), two), read("""{"include":{"selected":["com.example.bank","org.example.chat"]},"exclude":{"selected":["a.b"]}}""").apps)
        assertEquals(Rules(null, loose = setOf("shop.example.app.one")), read("shop.example.app.one", kind = Part.Apps).apps)
        assertEquals(Rules(null, loose = setOf("shop.one.two")), read("shop.one.two", "packages.txt").apps)
    }

    @Test
    fun listsOfSites() {
        fun sites(text: String) = read(text).sites
        assertEquals(setOf("example.com", "zone.example.org"), sites("# mine\nexample.com\nzone.example.org # two").loose)
        assertEquals(setOf("example.com", "example.org"), sites("payload:\n  - '+.example.com'\n  - \"example.org\"").loose)
        assertEquals(setOf("zone", "example.com", "example.org"), sites("zone\nexample.com\nexample.org").loose)
        val rules = read("DOMAIN-SUFFIX,example.com,DIRECT\nDOMAIN,www.example.org\nIP-CIDR,203.0.113.0/24,no-resolve\nDOMAIN-KEYWORD,example")
        assertEquals(setOf("example.com", "www.example.org", "203.0.113.0/24"), rules.sites.loose)
        assertEquals(1, rules.skipped)
        assertEquals(setOf("example.com"), sites("||example.com^").loose)
        assertEquals(setOf("https://example.com/a"), sites("https://example.com/a").loose)
        assertEquals(setOf("example.com", "203.0.113.7"), sites("""[{"hostname":"example.com","ips":["203.0.113.1"],"ip":""},{"hostname":"","ip":"203.0.113.7"}]""").loose)
        val pasted = read("zone, example.com wrong!", kind = Part.Sites)
        assertEquals(setOf("zone", "example.com"), pasted.sites.loose)
        assertEquals(1, pasted.skipped)
    }

    @Test
    fun rulesOfRoutes() {
        val but = read("""[{"outboundTag":"direct","domain":["domain:example.com","geosite:private"],"ip":["203.0.113.0/24"]},{"outboundTag":"block","domain":["full:ads.example"]},
            {"outboundTag":"direct","domain":["off.example"],"enabled":false}]""")
        assertEquals(Rules(false, setOf("example.com", "203.0.113.0/24")), but.sites)
        assertEquals(2, but.skipped)
        val only = read("""[{"outboundTag":"proxy","domain":["domain:example.com"]},{"outboundTag":"direct","port":"0-65535"}]""")
        assertEquals(Rules(true, onlyThese = setOf("example.com")), only.sites)
    }

    @Test
    fun aBackupOfAmnezia() {
        val p = read("""{"Conf/routeMode":1,"Conf/ForwardSites":{"example.com":"203.0.113.1"},"Conf/ExceptSites":{},"Conf/appsRouteMode":"2","Conf/ExceptApps":[{"packageName":"com.example.bank","appName":"Bank"}]}""")
        assertEquals(Rules(true, onlyThese = setOf("example.com")), p.sites)
        assertEquals(Rules(false, setOf("com.example.bank")), p.apps)
    }

    @Test
    fun anArchiveOfFiles() {
        val p = Transfer.read(mapOf("home.conf" to "[Interface]\nExcludedApplications = com.example.bank, com.example.chat\n", "links.txt" to "vless://a#One\nvless://b", "notes.md" to "hello", "sites.txt" to "example.com"))
        assertEquals(listOf("home", "One", "links"), p.servers.map { it.title })
        assertEquals(Rules(false, setOf("com.example.bank", "com.example.chat")), p.apps)
        assertEquals(setOf("example.com"), p.sites.loose)
        val new = Kept(isOnlySomeSites = true).with(p, p.parts, false)
        assertEquals(listOf("example.com"), new.someSites)
        assertEquals(new.servers[0].id, new.chosen)
        assertEquals(3, new.with(p, p.parts, false).servers.size)
    }

    @Test
    fun aDeletedServerComesBackOnce() {
        val two = kept.copy(servers = kept.servers + Server("4", "Other", "vless", "c", "vless://c", "anna", "two"))
        val old = two.without("1")
        assertEquals(listOf("1"), old.deleted.map { it.id })
        val new = old.with(Parcel(listOf(Server("", "x", "placebo", "a", "placebo://x")), Rules(null), Rules(null)), setOf(Part.Servers), false)
        assertEquals(emptyList(), new.deleted)
        assertEquals(two.servers.toSet(), new.servers.toSet())
        assertEquals(emptySet(), new.lists.getValue("anna").unwanted)
    }
}
