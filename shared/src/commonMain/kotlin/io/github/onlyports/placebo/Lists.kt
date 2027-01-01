package io.github.onlyports.placebo

import kotlin.time.Clock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

/** What a server has said about everything an access includes. */
class Listed(val id: String, val title: String, val until: String, val phone: Int, val asked: String, val entries: List<Entry>) {
    class Entry(val id: String, val found: Found)
}

/**
 * @param phone whose files of AmneziaWG we have, 0 when it is not known
 * @param at when the list has come, in milliseconds
 * @param unwanted entries that were deleted by hand and come back only when somebody wants it
 */
@Serializable
data class Known(val until: String, val phone: Int, val at: Long, val unwanted: Set<String> = emptySet())

/** Brings the servers to what a list says. Chosen servers, their own names and places stay. */
fun Kept.with(l: Listed, carrier: String, now: Long, newId: () -> String = ::newId): Kept {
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
    // The deleted ones are kept up to date too, so that they work as soon as they are back.
    val away = l.entries.filter { e -> e.id in unwanted && next.none { it.list == l.id && it.entry == e.id } }.map { e ->
        val old = deleted.find { it.list == l.id && it.entry == e.id }
        Server(old?.id ?: newId(), if (old?.isNamed == true) old.title else e.found.title, e.found.protocol, e.found.address, e.found.text, l.id, e.id, old?.isNamed == true)
    }
    return copy(
        servers = next,
        deleted = deleted.filter { it.list != l.id } + away,
        chosen = if (next.any { it.id == chosen }) chosen else (next.find { it.list == l.id } ?: next.firstOrNull())?.id.orEmpty(),
        lists = lists + (l.id to Known(l.until, l.phone, now, unwanted)),
    )
}

/** Deletes a server. When it belongs to a list, the next one does not bring it back, but a person can. */
fun Kept.without(id: String): Kept {
    val gone = servers.find { it.id == id } ?: return this
    val left = servers.filter { it.id != id }
    val known = lists[gone.list]
    return copy(
        servers = left,
        chosen = if (chosen == id) left.firstOrNull()?.id.orEmpty() else chosen,
        deleted = if (left.any { it.list == gone.list } && known != null) deleted + gone else deleted.filter { known == null || it.list != gone.list },
        lists = when {
            known == null -> lists
            left.none { it.list == gone.list } -> lists - gone.list // nobody is left to ask
            else -> lists + (gone.list to known.copy(unwanted = known.unwanted + gone.entry))
        },
    )
}

/** Brings a deleted server back. */
fun Kept.back(id: String): Kept {
    val server = deleted.find { it.id == id } ?: return this
    return copy(servers = servers + server, deleted = deleted - server).wantAgain(server)
}

/** The next list may change a server again. */
fun Kept.wantAgain(s: Server): Kept {
    val known = lists[s.list] ?: return this
    return copy(lists = lists + (s.list to known.copy(unwanted = known.unwanted - s.entry)))
}

/** Decides when it is time to ask for the lists. Times are in milliseconds since any moment. */
class Schedule {
    private var asked = Long.MIN_VALUE
    private var connection = 0L
    private var isAnswered = false

    /** @param now the time, @param since when the connection was made: another one may know something new */
    fun isTimeFor(now: Long, since: Long): Boolean {
        return passed(now) >= if (since != connection) MINUTE else if (isAnswered) 6 * 60 * MINUTE else 15 * MINUTE
    }

    /** Somebody has opened the app, maybe to see what has changed. */
    fun isTimeToShow(now: Long) = passed(now) >= MINUTE

    /** A clock that was set back must not make it wait for years. */
    private fun passed(now: Long) = if (asked == Long.MIN_VALUE || now < asked) Long.MAX_VALUE else now - asked

    fun begin(now: Long, since: Long) {
        asked = now
        connection = since
        isAnswered = false
    }

    fun answered() {
        isAnswered = true
    }

    private companion object {
        const val MINUTE = 60_000L
    }
}

/** Asks the servers for their lists. */
object Lists {
    // One after the other.
    private val worker = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val canTell = setOf("placebo", "amneziawg")
    private val lock = Lock()
    private val schedule = Schedule()

    /** Milliseconds that go on while the device sleeps. A clock that is set anew only makes it ask once more or a little later. */
    private fun now() = Clock.System.now().toEpochMilliseconds()

    /** Is called again and again while a server works. */
    fun connected(status: Status) = lock.hold { if (schedule.isTimeFor(now(), status.since)) begin(status) }

    fun opened() = lock.hold {
        val status = Tunnel.now.status.value
        if (status.phase == Phase.Connected && schedule.isTimeToShow(now())) begin(status)
    }

    private fun begin(status: Status) {
        schedule.begin(now(), status.since)
        refresh(Store.kept.value.servers.map { it.id })
    }

    /** Every list is asked for once, through any server that knows it. */
    fun refresh(ids: List<String>) {
        worker.launch {
            val done = mutableSetOf<String>()
            val used = Tunnel.now.status.value.server
            for (id in ids.sortedByDescending { it == used }) {
                val server = Store.kept.value.servers.find { it.id == id } ?: continue
                if (server.protocol !in canTell || server.list in done) continue
                try {
                    val list = Engine.list(server, Store.kept.value.lists[server.list]?.phone ?: 0)
                    Store.change { it.with(list, server.id, now()) }
                    done += list.id
                    lock.hold { schedule.answered() }
                } catch (e: Refusal) {
                    // An ordinary server has no lists, there is no hurry to ask it again. Another one may have them.
                    if (e.problem.code == "no-list") lock.hold { schedule.answered() }
                }
            }
        }
    }
}
