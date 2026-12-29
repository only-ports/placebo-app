package io.github.onlyports.placebo

import android.os.SystemClock
import java.util.UUID
import java.util.concurrent.Executors

/** What a server has said about everything an access includes. */
class Listed(val id: String, val title: String, val until: String, val phone: Int, val asked: String, val entries: List<Entry>) {
    class Entry(val id: String, val found: Found)
}

/**
 * @param phone whose files of AmneziaWG we have, 0 when it is not known
 * @param at when the list has come, in milliseconds
 * @param unwanted entries that were deleted by hand and do not come back
 */
data class Known(val until: String, val phone: Int, val at: Long, val unwanted: Set<String> = emptySet())

/** Brings the servers to what a list says. Chosen servers, their own names and places stay. */
fun Kept.with(l: Listed, carrier: String, now: Long, newId: () -> String = { UUID.randomUUID().toString() }): Kept {
    val unwanted = lists[l.id]?.unwanted.orEmpty()
    val next = servers.toMutableList()
    for (e in l.entries) {
        // The server that was asked may have been added as a link long ago, the others too.
        val at = next.indexOfFirst { it.list == l.id && it.entry == e.id }.takeIf { it >= 0 }
            ?: next.indexOfFirst { it.list.isEmpty() && it.text == e.found.text }.takeIf { it >= 0 }
            ?: next.indexOfFirst { it.list.isEmpty() && it.id == carrier && e.id == l.asked }
        if (at >= 0) {
            val old = next[at]
            next[at] = old.copy(
                title = if (old.isNamed || e.found.title.isBlank()) old.title else e.found.title,
                protocol = e.found.protocol, address = e.found.address, text = e.found.text, list = l.id, entry = e.id,
            )
        } else if (e.id !in unwanted) {
            next += Server(newId(), e.found.title, e.found.protocol, e.found.address, e.found.text, l.id, e.id)
        }
    }
    val ids = l.entries.map { it.id }.toSet()
    next.removeAll { it.list == l.id && it.entry !in ids }
    return copy(
        servers = next,
        chosen = if (next.any { it.id == chosen }) chosen else (next.find { it.list == l.id } ?: next.firstOrNull())?.id.orEmpty(),
        lists = lists + (l.id to Known(l.until, l.phone, now, unwanted)),
    )
}

/** Deletes a server. When it belongs to a list, the next one does not bring it back. */
fun Kept.without(id: String): Kept {
    val gone = servers.find { it.id == id } ?: return this
    val left = servers.filter { it.id != id }
    val known = lists[gone.list]
    return copy(
        servers = left,
        chosen = if (chosen == id) left.firstOrNull()?.id.orEmpty() else chosen,
        lists = when {
            known == null -> lists
            left.none { it.list == gone.list } -> lists - gone.list // nobody is left to ask
            else -> lists + (gone.list to known.copy(unwanted = known.unwanted + gone.entry))
        },
    )
}

/** Somebody adds a deleted server by hand. */
fun Kept.wantAgain(s: Server): Kept {
    val known = lists[s.list] ?: return this
    return copy(lists = lists + (s.list to known.copy(unwanted = known.unwanted - s.entry)))
}

/** Asks the servers for their lists. */
object Lists {
    private const val OFTEN = 6 * 60 * 60 * 1000L
    private const val SOON = 10 * 60 * 1000L
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "lists") }
    private val canTell = setOf("placebo", "amneziawg")
    private var last = 0L
    private var lastServer = ""

    /** A server works, so the others may have something new. A spare is in use when something has changed, that is asked soon. */
    fun connected(server: String) {
        val now = SystemClock.elapsedRealtime()
        val pause = if (server == lastServer) OFTEN else SOON
        if (last != 0L && now - last < pause) return
        last = now
        lastServer = server
        refresh(Store.kept.value.servers.map { it.id })
    }

    /** Every list is asked for once, through any server that knows it. */
    fun refresh(ids: List<String>) = worker.execute {
        val done = mutableSetOf<String>()
        val used = TunnelService.status.value.server
        for (id in ids.sortedByDescending { it == used }) {
            val server = Store.kept.value.servers.find { it.id == id } ?: continue
            if (server.protocol !in canTell || server.list in done) continue
            try {
                val list = Core.list(server, Store.kept.value.lists[server.list]?.phone ?: 0)
                Store.change { it.with(list, server.id, System.currentTimeMillis()) }
                done += list.id
            } catch (_: Core.Refusal) {
                // it knows no lists or does not answer, another one may
            }
        }
    }
}
