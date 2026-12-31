package io.github.onlyports.placebo

import org.junit.Assert.assertEquals
import org.junit.Test

class GroupsTest {
    private fun server(entry: String, title: String, list: String = "anna", isNamed: Boolean = false) = Server("$list $entry $title", title, "vless", "x", "", list, entry, isNamed)
    private fun List<Server>.shown() = grouped().map { g -> g.title + g.servers.map(g::label) }

    @Test
    fun protocolsOfOneWayStandTogether() = assertEquals(
        listOf("Home[AmneziaWG, VLESS, VLESS XHTTP]", "Link[Link]", "Home, Oslo[Placebo, VLESS]"),
        listOf(
            server("a/1/home", "Home AmneziaWG"), server("", "Link", ""), server("a/2/home", "Home VLESS"),
            server("b/1/home", "Home, Oslo Placebo"), server("a/3/home", "Home VLESS XHTTP"), server("b/2/home", "Home, Oslo VLESS"),
        ).shown(),
    )

    @Test
    fun onlyTheSameWayStandsIn() {
        val servers = listOf(
            server("a/1/home", "Home Placebo"), server("", "Link", ""), server("a/1/work", "Work Placebo"), server("b/1/home", "Home, Oslo Placebo"),
            server("a/2/home", "Home VLESS"), server("a/3/home", "Home VLESS", "boris"), server("a/4/home", "Mine", isNamed = true),
        )
        fun candidates(title: String) = Kept(servers, servers.first { it.title == title }.id).candidates().map { it.title }
        assertEquals(listOf("Home Placebo", "Home VLESS", "Mine"), candidates("Home Placebo"))
        assertEquals(listOf("Work Placebo"), candidates("Work Placebo"))
        assertEquals(listOf("Link"), candidates("Link"))
        assertEquals(emptyList<String>(), Kept(servers, "gone").candidates().map { it.title })
    }

    @Test
    fun aServerAloneKeepsItsWholeName() = assertEquals(
        listOf("Home VLESS[Home VLESS]", "Away[Away]"), listOf(server("a/1/home", "Home VLESS"), server("a/1/away", "Away")).shown(),
    )

    @Test
    fun ownNamesStay() = assertEquals(
        listOf("Home[Fast, VLESS]"), listOf(server("a/1/home", "Fast", isNamed = true), server("a/2/home", "Home VLESS")).shown(),
    )

    @Test
    fun ofTwoListsWithOneNameNothingIsMixed() = assertEquals(
        listOf("Home[Placebo, VLESS]", "Home[Placebo, VLESS]"),
        listOf("anna", "boris").flatMap { listOf(server("a/1/home", "Home Placebo", it), server("a/2/home", "Home VLESS", it)) }.shown(),
    )
}
