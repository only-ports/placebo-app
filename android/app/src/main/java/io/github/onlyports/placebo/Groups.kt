package io.github.onlyports.placebo

/** Entries that lead the same way by different protocols. A server alone is a group too. */
data class Group(val id: String, val title: String, val servers: List<Server>) {
    /** What tells a server from the others of its group. */
    fun label(server: Server) = if (servers.size == 1 || server.isNamed) server.title else server.title.removePrefix(title).trim()
}

/** How protocols are called in titles, see docs/list.md of Hopium. The longer one goes first. */
private val protocols = listOf("VLESS XHTTP", "VLESS", "Placebo", "AmneziaWG")

/** The way without the protocol: "Home" from "Home VLESS". */
private fun way(title: String) = protocols.firstOrNull { title.endsWith(" $it") }?.let { title.removeSuffix(it).trim() }

/** Puts together what a list has under one name. The groups stand where their first servers do. */
fun List<Server>.grouped(): List<Group> = groupBy { s ->
    // An entry is called server/entry/route. A route can begin at several servers, and those are different ways.
    val parts = s.entry.split('/')
    if (s.list.isEmpty() || parts.size != 3) s.id else listOf(s.list, parts[0], parts[2]).joinToString("/")
}.flatMap { (id, servers) ->
    val title = servers.filter { !it.isNamed }.firstNotNullOfOrNull { way(it.title) }
    if (servers.size == 1 || title == null) servers.map { Group(it.id, it.title, listOf(it)) } else listOf(Group(id, title, servers))
}
