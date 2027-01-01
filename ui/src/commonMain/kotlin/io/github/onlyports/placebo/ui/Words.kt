package io.github.onlyports.placebo.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import io.github.onlyports.placebo.DENIED
import io.github.onlyports.placebo.Event
import io.github.onlyports.placebo.LOST
import io.github.onlyports.placebo.Phase
import io.github.onlyports.placebo.Problem
import io.github.onlyports.placebo.Status
import io.github.onlyports.placebo.Store
import io.github.onlyports.placebo.ui.res.*
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

fun textOf(phase: Phase): StringResource = when (phase) {
    Phase.Off -> Res.string.phase_off
    Phase.Connecting -> Res.string.phase_connecting
    Phase.Connected -> Res.string.phase_connected
    Phase.Waiting -> Res.string.phase_waiting
    Phase.NoNetwork -> Res.string.phase_no_network
}

/** Something to tell: the short of it, and the rest for those who want to know. */
data class Said(val title: String, val more: String = "")

/** What went wrong and what to do about it. */
@Composable
fun say(p: Problem): Said {
    fun value(name: String) = p.values[name].orEmpty()
    return when (p.code) {
        "link-unknown" -> Said(stringResource(Res.string.problem_link_unknown))
        "link-damaged" -> Said(stringResource(Res.string.problem_link_damaged), stringResource(Res.string.problem_link_damaged_more))
        "link-unsupported" -> Said(stringResource(Res.string.problem_link_unsupported), value("name"))
        "file-damaged" -> Said(stringResource(Res.string.problem_file_damaged, value("line")))
        "file-unsupported" -> Said(stringResource(Res.string.problem_file_unsupported, value("line")), value("name"))
        "file-incomplete" -> Said(stringResource(Res.string.problem_file_incomplete, value("name")))
        "file-peers" -> Said(stringResource(Res.string.problem_file_peers), stringResource(Res.string.problem_file_peers_more))
        "file-refused" -> Said(stringResource(Res.string.problem_file_refused), value("detail"))
        "site-wrong" -> Said(stringResource(Res.string.problem_site_wrong, value("site")))
        "access-unknown" -> Said(stringResource(Res.string.problem_access_unknown), stringResource(Res.string.problem_access_unknown_more))
        "access-ended" -> Said(stringResource(Res.string.problem_access_ended, longDate((value("since").toLongOrNull() ?: 0) * 1000)))
        "certificate-wrong" -> Said(stringResource(Res.string.problem_certificate_wrong), stringResource(Res.string.problem_certificate_wrong_more))
        "server-old" -> Said(stringResource(Res.string.problem_server_old), stringResource(Res.string.problem_server_old_more))
        "app-old" -> Said(stringResource(Res.string.problem_app_old), stringResource(Res.string.problem_app_old_more))
        "name-not-found" -> Said(stringResource(Res.string.problem_name_not_found), value("name"))
        "no-server" -> Said(stringResource(Res.string.problem_no_server))
        "no-answer" -> Said(stringResource(Res.string.problem_no_answer))
        "no-rights" -> Said(stringResource(Res.string.problem_no_rights), stringResource(Res.string.problem_no_rights_more))
        "tunnel-failed" -> Said(stringResource(Res.string.problem_tunnel_failed), value("detail"))
        "no-service" -> Said(stringResource(Res.string.problem_no_service), value("detail"))
        "list-unknown" -> Said(stringResource(Res.string.problem_list_unknown), stringResource(Res.string.problem_list_unknown_more))
        "file-unknown" -> Said(stringResource(Res.string.problem_file_unknown))
        "file-broken" -> Said(stringResource(Res.string.problem_file_broken))
        "file-large" -> Said(stringResource(Res.string.problem_file_large))
        "file-newer" -> Said(stringResource(Res.string.problem_file_newer), stringResource(Res.string.problem_file_newer_more))
        "password-wrong" -> Said(stringResource(Res.string.problem_password_wrong))
        DENIED -> Said(stringResource(Res.string.denied), stringResource(Res.string.denied_more))
        LOST -> Said(stringResource(Res.string.lost), stringResource(Res.string.lost_more))
        else -> Said(p.code)
    }
}

/** Why traffic goes the way it does, or nothing to say. */
fun reasonOf(status: Status): StringResource? = when (status.quic) {
    "works" -> Res.string.quic_works
    "slow" -> Res.string.quic_slow
    "blocked" -> Res.string.quic_blocked
    else -> null
}

/** A line of the journal: what has happened, and to which server. */
@Composable
fun say(e: Event): Said {
    val kept by Store.kept.collectAsState()
    val removed = stringResource(Res.string.removed_server)
    fun title(id: String) = kept.servers.find { it.id == id }?.title ?: removed
    val server = title(e.values["server"].orEmpty())
    return when (e.code) {
        "connected" -> Said(stringResource(Res.string.phase_connected), listOfNotNull(server, e.values["instead"]?.let { stringResource(Res.string.event_instead, title(it)) }).joinToString("\n"))
        "quic-slow" -> Said(stringResource(Res.string.event_quic_slow), server + "\n" + stringResource(Res.string.event_quic_slow_more))
        "quic-blocked" -> Said(stringResource(Res.string.event_quic_blocked), server + "\n" + stringResource(Res.string.event_quic_blocked_more))
        "quic-works" -> Said(stringResource(Res.string.event_quic_works), server)
        "failed" -> Said(stringResource(Res.string.event_failed), server + "\n" + say(Problem(e.values["problem"].orEmpty())).title)
        "silent" -> Said(stringResource(Res.string.event_silent), server)
        "moved" -> Said(stringResource(Res.string.event_moved))
        "no-network" -> Said(stringResource(Res.string.event_no_network))
        else -> Said(e.code)
    }
}

/** "2.4 MB" */
@Composable
fun amount(bytes: Long): String {
    val units = listOf(Res.string.unit_b, Res.string.unit_kb, Res.string.unit_mb, Res.string.unit_gb, Res.string.unit_tb)
    var value = bytes.toDouble()
    var unit = 0
    while (value > 900 && unit < units.lastIndex) {
        value /= 1000
        unit++
    }
    val digits = if (unit == 0 || value >= 10) 0 else if (value >= 1) 1 else 2
    return stringResource(units[unit], decimal(value, digits))
}
