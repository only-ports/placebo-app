package io.github.onlyports.placebo

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

private class Memory(var text: String? = null) : Drawer {
    override fun read() = text
    override fun write(text: String) {
        this.text = text
    }
}

class StoreTest {
    private val asked = mutableListOf<String>()
    private var answer = "{}"

    init {
        Engine.core = CoreApi { method, args -> asked += "$method $args"; answer }
    }

    /** Written by an app that is out there already. */
    private val old = """{"servers":[{"id":"a","title":"Home Placebo","protocol":"placebo","address":"203.0.113.10:443","text":"placebo:\/\/x","list":"anna","entry":"one\/p\/home","isNamed":false},
        {"id":"b","title":"Link","protocol":"vless","address":"203.0.113.11:443","text":"vless:\/\/y","list":"","entry":"","isNamed":true}],"deleted":[],"chosen":"a","goesOn":true,
        "sites":["example.com"],"apps":["com.example.bank"],"look":"Dark","lists":{"anna":{"until":"2027-03-01","phone":2,"at":1800000000000,"unwanted":["one\/v\/home"]}}}"""

    @Test
    fun theFileOfAnOlderAppIsRead() {
        val drawer = Memory(old)
        Store.open(drawer)
        val kept = Store.kept.value
        assertEquals(listOf("Home Placebo", "Link"), kept.servers.map { it.title })
        assertEquals(Known("2027-03-01", 2, 1_800_000_000_000, setOf("one/v/home")), kept.lists["anna"])
        assertEquals(listOf<Any>(Look.Dark, "a", setOf("com.example.bank"), true), listOf(kept.look, kept.chosen, kept.apps, kept.servers[1].isNamed))
        assertEquals("""set {"settings":{"servers":[{"id":"a","text":"placebo://x"}],"chosen":"a","goesOn":true,"sites":["example.com"],"only":false}}""", asked.single())

        Store.change { it.copy(chosen = "b") }
        Store.open(Memory(drawer.text))
        assertEquals(kept.copy(chosen = "b"), Store.kept.value)
    }

    @Test
    fun aRefusalChangesNothing() {
        val drawer = Memory(old)
        Store.open(drawer)
        answer = """{"problem":{"code":"site-wrong","values":{"site":"?"}}}"""
        assertEquals(Problem("site-wrong", mapOf("site" to "?")), assertFailsWith<Refusal> { Store.change { it.copy(sites = listOf("?")) } }.problem)
        assertTrue(drawer.text == old && Store.kept.value.sites == listOf("example.com"))
    }

    @Test
    fun aStatusMayHaveAProblem() {
        answer = """{"version":7,"phase":"no-network","server":"a","since":5,"took":48,"problem":{"code":"no-answer"},"in":10,"out":2,"sites":[{"name":"example.com","direct":true}],
            "paths":[{"name":"HTTP/3","over":"UDP","in":7,"out":1}],"quic":"slow","newer":1}"""
        val now = Engine.state(-1, 0)
        assertEquals(Status(7, Phase.NoNetwork, "a", 5, 48, Problem("no-answer"), 10, 2, listOf(Site("example.com", true)), listOf(Path("HTTP/3", "UDP", 7, 1)), "slow"), now)
        assertEquals(8, now.paths.single().bytes)
        answer = """[{"at":1,"code":"connected","values":{"server":"a"}},{"at":2,"code":"moved"}]"""
        assertEquals(listOf("connected", "moved"), Engine.events().map { it.code })
    }

    /** Every answer as the core really gives it. */
    @Test
    fun otherAnswersAreRead() {
        val row = """{"title":"One","protocol":"vless","address":"203.0.113.10:443","text":"vless://x"}"""
        answer = """{"servers":[$row]}"""
        assertEquals(listOf("One", "vless", "203.0.113.10:443", "vless://x"), Engine.find("x").single().run { listOf(title, protocol, address, text) })
        answer = """{"site":"example.com"}"""
        assertEquals("example.com", Engine.site("x"))
        answer = """{"took":48,"by":"HTTP/3"}"""
        assertEquals(48L to "HTTP/3", Engine.time("x"))
        answer = """{"list":{"id":"anna@1","title":"Anna","until":"","phone":2,"this":"a/b/c","servers":[{"id":"a/b/c",${row.drop(1)}]}}"""
        val list = Engine.list(Server("a", "", "placebo", "", "t"), 2)
        assertEquals(listOf<Any>("anna@1", 2, "a/b/c", "One"), listOf(list.id, list.phone, list.asked, list.entries.single().found.title))
        answer = """{"mtu":9000,"dns":"198.18.0.2","addresses":["198.18.0.1/30","fd00::1/126"]}"""
        assertEquals(9000 to 2, Engine.tunnel().run { mtu to addresses.size })
        answer = """{"version":"1.0","canTunnel":true}"""
        assertEquals("1.0" to true, Engine.about().run { version to canTunnel })
    }
}
