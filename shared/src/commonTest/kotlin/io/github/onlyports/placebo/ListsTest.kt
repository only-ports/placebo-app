package io.github.onlyports.placebo

import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.Test

class ListsTest {
    private fun entry(id: String, text: String, title: String = id) = Listed.Entry(id, Found(title, "placebo", text, text))
    private fun list(vararg entries: Listed.Entry, asked: String = "one") = Listed("anna", "Anna", "", 2, asked, entries.toList())
    private fun Kept.shown() = servers.joinToString { "${it.title}=${it.text}" }
    private var ids = 0
    private fun Kept.take(l: Listed, carrier: String = "a") = with(l, carrier, 5) { "new${++ids}" }

    private val mine = Server("z", "Other", "vless", "x", "other")
    private val first = Kept(listOf(Server("a", "Link", "placebo", "x", "old"), mine), chosen = "a")

    @Test
    fun aLinkBecomesAList() {
        val k = first.take(list(entry("one", "old", "Home"), entry("two", "b")))
        assertEquals("Home=old, Other=other, two=b", k.shown())
        assertEquals("a", k.chosen)
        assertEquals(Known("", 2, 5), k.lists["anna"])
        assertEquals(k, k.take(list(entry("one", "old", "Home"), entry("two", "b"))), "the same list changes nothing")
    }

    @Test
    fun theAskedServerIsKnownEvenWithAnotherText() = assertEquals("one=new, Other=other", first.take(list(entry("one", "new"))).shown())

    @Test
    fun changesComeAndOwnNamesStay() {
        var k = first.take(list(entry("one", "old"), entry("two", "b")))
        k = k.copy(servers = k.servers.map { if (it.entry == "one") it.copy(title = "Mine", isNamed = true) else it })
        k = k.take(list(entry("one", "port 2"), entry("three", "c"), asked = "three"))
        assertEquals("Mine=port 2, Other=other, three=c", k.shown())
    }

    @Test
    fun aChosenServerThatIsGoneIsReplacedFromTheSameList() {
        var k = first.take(list(entry("one", "old"), entry("two", "b")))
        k = k.take(list(entry("two", "b"), asked = "two"))
        assertEquals("Other=other, two=b", k.shown())
        assertEquals("two", k.servers.find { it.id == k.chosen }?.entry)
    }

    @Test
    fun aDeletedServerStaysAwayUntilItIsAddedByHand() {
        val both = list(entry("one", "old"), entry("two", "b"))
        var k = first.take(both)
        k = k.without(k.servers.last().id).take(both)
        assertEquals("one=old, Other=other", k.shown())
        k = k.copy(servers = k.servers + Server("n", "Again", "placebo", "x", "b"))
        k = k.take(both)
        assertEquals("one=old, Other=other, two=b", k.shown())
        assertTrue(k.without("a").without("n").lists.isEmpty())
    }

    @Test
    fun aDeletedServerComesBackAsItIsNow() {
        val both = list(entry("one", "old"), entry("two", "b"))
        var k = first.take(both)
        val gone = k.servers.last()
        k = k.without(gone.id)
        assertEquals(listOf(gone), k.deleted)
        k = k.take(list(entry("one", "old"), entry("two", "port 2")))
        assertEquals("one=old, Other=other", k.shown())
        k = k.back(gone.id)
        assertEquals("one=old, Other=other, two=port 2", k.shown())
        assertTrue(k.deleted.isEmpty())
        assertEquals(k, k.take(list(entry("one", "old"), entry("two", "port 2"))), "it stays")

        // An older version remembered only which one it was.
        k = k.without(gone.id).copy(deleted = emptyList()).take(both)
        assertEquals(listOf("two"), k.deleted.map { it.title })
        assertEquals(0, k.take(list(entry("one", "old"))).deleted.size, "what is not there any more can not come back")
        assertEquals(0, k.without("a").deleted.size, "nobody tells about it any more")
        assertEquals(k.deleted, k.without("z").deleted, "another server changes nothing")
    }

    @Test
    fun aListIsAskedForInTime() {
        val minute = 60_000L
        val s = Schedule()
        assertTrue(s.isTimeFor(0, 1), "at once")
        s.begin(0, 1)
        assertEquals(listOf(false, true), listOf(14, 15).map { s.isTimeFor(it * minute, 1) }, "a silent server is asked again soon")
        s.answered()
        assertEquals(listOf(false, true), listOf(359, 360).map { s.isTimeFor(it * minute, 1) }, "and one that has answered later")
        assertEquals(listOf(false, true), listOf(0L, 1L).map { s.isTimeFor(it * minute, 2) }, "a new connection, but not one after another")
        assertEquals(listOf(false, true), listOf(0L, 1L).map { s.isTimeToShow(it * minute) }, "the app is opened")
        assertTrue(s.isTimeFor(-5 * minute, 1), "the clock was set back")
    }
}
