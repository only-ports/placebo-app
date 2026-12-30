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

/** What went wrong and what to do about it. */
fun Context.say(p: Problem): String {
    fun value(name: String) = p.values[name].orEmpty()
    return when (p.code) {
        "link-unknown" -> getString(R.string.problem_link_unknown)
        "link-damaged" -> getString(R.string.problem_link_damaged)
        "link-unsupported" -> getString(R.string.problem_link_unsupported, value("name"))
        "file-damaged" -> getString(R.string.problem_file_damaged, value("line"))
        "file-unsupported" -> getString(R.string.problem_file_unsupported, value("name"), value("line"))
        "file-incomplete" -> getString(R.string.problem_file_incomplete, value("name"))
        "file-peers" -> getString(R.string.problem_file_peers)
        "file-refused" -> getString(R.string.problem_file_refused, value("detail"))
        "site-wrong" -> getString(R.string.problem_site_wrong, value("site"))
        "access-unknown" -> getString(R.string.problem_access_unknown)
        "access-ended" -> getString(R.string.problem_access_ended, DateFormat.getDateInstance(DateFormat.LONG).format(Date((value("since").toLongOrNull() ?: 0) * 1000)))
        "certificate-wrong" -> getString(R.string.problem_certificate_wrong)
        "server-old" -> getString(R.string.problem_server_old)
        "app-old" -> getString(R.string.problem_app_old)
        "name-not-found" -> getString(R.string.problem_name_not_found, value("name"))
        "no-server" -> getString(R.string.problem_no_server)
        "no-answer" -> getString(R.string.problem_no_answer)
        else -> p.code
    }
}

/** A line of the journal. */
fun Context.say(e: Event): String {
    val id = e.values["server"].orEmpty()
    val server = Store.kept.value.servers.find { it.id == id }?.title ?: getString(R.string.removed_server)
    return when (e.code) {
        "connected" -> getString(R.string.event_connected, server, e.values["took"].orEmpty())
        "failed" -> getString(R.string.event_failed, server, say(Problem(e.values["problem"].orEmpty())))
        "silent" -> getString(R.string.event_silent, server)
        "moved" -> getString(R.string.event_moved)
        "no-network" -> getString(R.string.event_no_network)
        else -> e.code
    }
}
