package io.github.onlyports.placebo

import android.content.Context
import java.text.DateFormat
import java.util.Date

fun textOf(phase: Phase): Int = when (phase) {
    Phase.Off -> R.string.phase_off
    Phase.Connecting -> R.string.phase_connecting
    Phase.Connected -> R.string.phase_connected
    Phase.Waiting -> R.string.phase_waiting
    Phase.NoNetwork -> R.string.phase_no_network
}

fun protocolName(id: String) = when (id) {
    "placebo" -> "Placebo"
    "vless" -> "VLESS"
    "amneziawg" -> "AmneziaWG"
    else -> id
}

/** Something to tell: the short of it, and the rest for those who want to know. */
data class Said(val title: String, val more: String = "")

/** What went wrong and what to do about it. */
fun Context.say(p: Problem): Said {
    fun value(name: String) = p.values[name].orEmpty()
    return when (p.code) {
        "link-unknown" -> Said(getString(R.string.problem_link_unknown))
        "link-damaged" -> Said(getString(R.string.problem_link_damaged), getString(R.string.problem_link_damaged_more))
        "link-unsupported" -> Said(getString(R.string.problem_link_unsupported), value("name"))
        "file-damaged" -> Said(getString(R.string.problem_file_damaged, value("line")))
        "file-unsupported" -> Said(getString(R.string.problem_file_unsupported, value("line")), value("name"))
        "file-incomplete" -> Said(getString(R.string.problem_file_incomplete, value("name")))
        "file-peers" -> Said(getString(R.string.problem_file_peers), getString(R.string.problem_file_peers_more))
        "file-refused" -> Said(getString(R.string.problem_file_refused), value("detail"))
        "site-wrong" -> Said(getString(R.string.problem_site_wrong, value("site")))
        "access-unknown" -> Said(getString(R.string.problem_access_unknown), getString(R.string.problem_access_unknown_more))
        "access-ended" -> Said(getString(R.string.problem_access_ended, DateFormat.getDateInstance(DateFormat.LONG).format(Date((value("since").toLongOrNull() ?: 0) * 1000))))
        "certificate-wrong" -> Said(getString(R.string.problem_certificate_wrong), getString(R.string.problem_certificate_wrong_more))
        "server-old" -> Said(getString(R.string.problem_server_old), getString(R.string.problem_server_old_more))
        "app-old" -> Said(getString(R.string.problem_app_old), getString(R.string.problem_app_old_more))
        "name-not-found" -> Said(getString(R.string.problem_name_not_found), value("name"))
        "no-server" -> Said(getString(R.string.problem_no_server))
        "no-answer" -> Said(getString(R.string.problem_no_answer))
        DENIED -> Said(getString(R.string.denied), getString(R.string.denied_more))
        LOST -> Said(getString(R.string.lost), getString(R.string.lost_more))
        else -> Said(p.code)
    }
}

/** Why traffic goes the way it does, or nothing to say. */
fun reasonOf(status: Status): Int? = when (status.quic) {
    "works" -> R.string.quic_works
    "slow" -> R.string.quic_slow
    "blocked" -> R.string.quic_blocked
    else -> null
}

/** Troubles that the app finds by itself, the core does not know about them. */
const val DENIED = "vpn-denied"
const val LOST = "vpn-lost"

/** A line of the journal: what has happened, and to which server. */
fun Context.say(e: Event): Said {
    fun title(id: String) = Store.kept.value.servers.find { it.id == id }?.title ?: getString(R.string.removed_server)
    val server = title(e.values["server"].orEmpty())
    return when (e.code) {
        "connected" -> Said(getString(R.string.phase_connected), listOfNotNull(server, e.values["instead"]?.let { getString(R.string.event_instead, title(it)) }).joinToString("\n"))
        "quic-slow" -> Said(getString(R.string.event_quic_slow), server + "\n" + getString(R.string.event_quic_slow_more))
        "quic-blocked" -> Said(getString(R.string.event_quic_blocked), server + "\n" + getString(R.string.event_quic_blocked_more))
        "quic-works" -> Said(getString(R.string.event_quic_works), server)
        "failed" -> Said(getString(R.string.event_failed), server + "\n" + say(Problem(e.values["problem"].orEmpty())).title)
        "silent" -> Said(getString(R.string.event_silent), server)
        "moved" -> Said(getString(R.string.event_moved))
        "no-network" -> Said(getString(R.string.event_no_network))
        else -> Said(e.code)
    }
}
