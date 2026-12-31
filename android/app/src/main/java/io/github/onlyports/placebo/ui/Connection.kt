package io.github.onlyports.placebo.ui

import android.os.SystemClock
import android.text.format.Formatter
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColor
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.onlyports.placebo.Kept
import io.github.onlyports.placebo.Phase
import io.github.onlyports.placebo.Problem
import io.github.onlyports.placebo.R
import io.github.onlyports.placebo.Said
import io.github.onlyports.placebo.Status
import io.github.onlyports.placebo.reasonOf
import io.github.onlyports.placebo.say
import io.github.onlyports.placebo.textOf

/** How fast it goes, from the counters of the last minute. */
class Pace {
    private companion object {
        const val POINTS = 60
    }

    val points = mutableStateListOf<Float>() // bytes in a second
    val byPath = mutableStateMapOf<String, Float>() // the same now, by the names of the paths
    private var last = emptyMap<String, Long>()
    private var total = 0L
    private var at = 0L

    fun add(now: Status, time: Long = SystemClock.elapsedRealtime()) {
        val sum = now.received + now.sent
        val passed = time - at
        if (sum < total) points.clear() // another connection counts from the start
        else if (at != 0L && passed > 0) points += (sum - total) * 1000f / passed
        val paths = now.paths.associate { it.name to it.bytes }
        byPath.keys.retainAll(paths.keys)
        for ((name, bytes) in paths) byPath[name] = if (at != 0L && passed > 0) maxOf(0L, bytes - (last[name] ?: 0)) * 1000f / passed else 0f
        last = paths
        if (points.size > POINTS) points.removeRange(0, points.size - POINTS)
        total = sum
        at = time
    }
}

/** The state of the connection as a picture with the button in the middle of it, in words and in numbers. */
@Composable
fun Connection(kept: Kept, status: Status, trouble: Problem?, pace: Pace, onToggle: () -> Unit) {
    val context = LocalContext.current
    Block {
        Column(Modifier.fillMaxWidth().padding(edge, 24.dp, edge, 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Way(status.phase, onToggle)
            Column(Modifier.padding(top = 10.dp).semantics { liveRegion = LiveRegionMode.Polite }, horizontalAlignment = Alignment.CenterHorizontally) {
                Change(status.phase) { phase ->
                    Row(Modifier, Arrangement.spacedBy(9.dp), Alignment.CenterVertically) {
                        if (phase == Phase.Connected) Dot(colors.good)
                        Text(stringResource(textOf(phase)), Modifier.weight(1f, fill = false), Type.state)
                    }
                }
                val server = kept.servers.find { it.id == status.server } ?: kept.servers.find { it.id == kept.chosen }
                if (server != null) {
                    Change(server, Modifier.padding(top = 10.dp)) {
                        Row(Modifier, Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                            ProtocolMark(it.protocol, isSmall = true)
                            Text(it.title, Modifier.weight(1f, fill = false), Type.strong, colors.text2, maxLines = 2)
                        }
                    }
                }
                Unfold(status.phase == Phase.Connected && status.server != kept.chosen) {
                    Box(Modifier.padding(top = 10.dp)) { Chip(stringResource(R.string.spare), tone = Tone.Warning) }
                }
                Unfold(status.phase == Phase.NoNetwork) { Text(stringResource(R.string.no_network_about), Modifier.padding(top = 8.dp), Type.small, colors.text2, align = TextAlign.Center) }
            }
            val always = Said(stringResource(R.string.phase_waiting), stringResource(R.string.waiting_about))
            val notice = when {
                trouble != null -> context.say(trouble)
                status.phase == Phase.Waiting -> status.problem?.let(context::say)?.let { Said(it.title, "${it.more}\n${always.more}".trim()) } ?: always
                else -> null
            }
            Unfold(notice) { Notice(it, Modifier.padding(top = 16.dp)) }
        }
        Unfold(if (status.phase == Phase.Connected) status else null) {
            Column {
                Numbers(it, pace)
                if (it.paths.isNotEmpty()) Paths(it, pace)
            }
        }
    }
}

/**
 * The way of the traffic from the phone to the internet. The button stands where the server is: when it is off, the way leads
 * around it, and when it is on, through it.
 */
@Composable
private fun Way(phase: Phase, onToggle: () -> Unit) {
    val isOn = phase != Phase.Off
    val c = colors
    val change = updateTransition(phase, "way")
    val around by change.animateFloat({ move(300) }, "around") { if (it == Phase.Off) 1f else 0f }
    val through by change.animateFloat({ move(600) }, "through") { if (it == Phase.Connected) 1f else 0f }
    val broken by change.animateFloat({ move() }, "broken") { if (it == Phase.Waiting || it == Phase.NoNetwork) 1f else 0f }
    val ring by change.animateColor({ move(300) }, "ring") {
        when (it) {
            Phase.Connected -> c.accent
            Phase.Waiting, Phase.NoNetwork -> c.warningLine
            else -> c.line
        }
    }
    Box(Modifier.widthIn(max = 340.dp).fillMaxWidth().height(124.dp + 28.dp * around)) {
        Canvas(Modifier.fillMaxSize()) {
            val left = Offset(44.dp.toPx(), 58.dp.toPx())
            val right = Offset(size.width - left.x, left.y)
            val beside = size.width / 2 - 64.dp.toPx() // where the ring begins
            val dash = PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(), 5.dp.toPx()))
            for (x in listOf(left.x, size.width - beside)) {
                drawLine(c.control, Offset(x, left.y), Offset(x + beside - left.x, left.y), 1.5.dp.toPx(), pathEffect = dash, cap = StrokeCap.Round)
            }
            if (around > 0) around(c.text2.copy(alpha = around), left)
            clipRect(right = left.x + (right.x - left.x) * through) {
                for (x in listOf(left.x, size.width - beside)) drawLine(c.accent, Offset(x, left.y), Offset(x + beside - left.x, left.y), 2.dp.toPx())
            }
            if (broken > 0) {
                val middle = Offset((left.x + beside) / 2, left.y)
                val arm = 5.dp.toPx() * broken
                drawCircle(c.block, 10.dp.toPx(), middle)
                drawLine(c.warning, middle - Offset(arm, arm), middle + Offset(arm, arm), 2.dp.toPx(), StrokeCap.Round)
                drawLine(c.warning, middle - Offset(arm, -arm), middle + Offset(arm, -arm), 2.dp.toPx(), StrokeCap.Round)
            }
            drawCircle(ring, 56.dp.toPx(), Offset(size.width / 2, left.y), style = Stroke(3.dp.toPx()))
        }
        AnimatedVisibility(phase == Phase.Connecting, enter = fadeIn(move()), exit = fadeOut(move())) { Running() }
        Box(Modifier.align(Alignment.TopStart).padding(top = 38.dp)) { End(if (phase == Phase.NoNetwork) R.drawable.no_network else R.drawable.phone, if (phase == Phase.NoNetwork) c.warning else c.text2) }
        Box(Modifier.align(Alignment.TopEnd).padding(top = 38.dp)) { End(R.drawable.globe, lerp(c.text2, c.accent, through)) }
        Text(
            stringResource(R.string.directly), Modifier.align(Alignment.BottomCenter).wrapContentHeight(Alignment.Bottom, unbounded = true).graphicsLayer { alpha = around }.background(c.block).padding(horizontal = 10.dp),
            Type.small, c.text2, 1,
        )
        Power(isOn, through, Modifier.align(Alignment.TopCenter).padding(top = 10.dp), onToggle)
    }
}

/** From under the phone, below the button and up to the internet. */
private fun DrawScope.around(color: Color, left: Offset) {
    val x = 20.dp.toPx()
    val (top, bottom, r) = Triple(left.y + 26.dp.toPx(), 143.dp.toPx(), 10.dp.toPx())
    val path = Path().apply {
        moveTo(x, top)
        lineTo(x, bottom - r)
        quadraticTo(x, bottom, x + r, bottom)
        lineTo(size.width - x - r, bottom)
        quadraticTo(size.width - x, bottom, size.width - x, bottom - r)
        lineTo(size.width - x, top)
    }
    drawPath(path, color, style = Stroke(1.5.dp.toPx()))
}

/** An end of the way. */
@Composable
private fun End(icon: Int, color: Color) {
    val shape = RoundedCornerShape(8.dp)
    Box(Modifier.size(40.dp).background(colors.sunken, shape).border(1.dp, colors.line, shape), contentAlignment = Alignment.Center) { Change(icon) { Icon(it, color = color) } }
}

/** Something goes to the server and looks for an answer. */
@Composable
private fun Running() {
    val color = colors.accent
    val time by rememberInfiniteTransition().animateFloat(0f, 1f, infiniteRepeatable(tween(1100, easing = LinearEasing)))
    Canvas(Modifier.fillMaxSize()) {
        val (from, y) = 44.dp.toPx() to 58.dp.toPx()
        val to = size.width / 2 - 64.dp.toPx()
        val long = (to - from) * 0.45f
        val head = from + (to - from + long) * time
        clipRect(from, 0f, to, size.height) { drawLine(color, Offset(head - long, y), Offset(head, y), 2.dp.toPx(), StrokeCap.Round) }
        val r = 56.dp.toPx()
        drawArc(color, 360 * time - 90, 80f, false, Offset(size.width / 2 - r, y - r), Size(2 * r, 2 * r), style = Stroke(3.dp.toPx(), cap = StrokeCap.Round))
    }
}

/** The main button: ink while there is something to turn on, quiet after that. */
@Composable
private fun Power(isOn: Boolean, through: Float, modifier: Modifier, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val isPressed by source.collectIsPressedAsState()
    val on by animateFloatAsState(if (isOn) 1f else 0f, move(300))
    val scale by animateFloatAsState(if (isPressed) 0.95f else 1f, quick())
    val press by animateFloatAsState(if (isPressed) 1f else 0f, quick())
    val label = stringResource(if (isOn) R.string.disconnect else R.string.connect)
    Box(
        modifier.size(96.dp).graphicsLayer { scaleX = scale; scaleY = scale }.clip(CircleShape)
            .background(lerp(lerp(colors.ink, colors.inkPress, press), lerp(lerp(colors.block, colors.chosen, through), colors.press, press), on))
            .border(1.dp, colors.line.copy(alpha = on), CircleShape)
            .clickable(source, null, role = Role.Button, onClick = onClick).semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { Icon(R.drawable.power, color = lerp(colors.onInk, lerp(colors.text, colors.accent, through), on), size = 34.dp) }
}

/** The answer time, both counters and the pace below them. */
@Composable
private fun Numbers(status: Status, pace: Pace) {
    val context = LocalContext.current
    Line()
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
        Number(R.drawable.pulse, stringResource(R.string.took, status.took), stringResource(R.string.delay))
        Box(Modifier.width(1.dp).fillMaxHeight().background(colors.lineSoft))
        Number(R.drawable.down, Formatter.formatShortFileSize(context, status.received), stringResource(R.string.received))
        Box(Modifier.width(1.dp).fillMaxHeight().background(colors.lineSoft))
        Number(R.drawable.up, Formatter.formatShortFileSize(context, status.sent), stringResource(R.string.sent))
    }
    Line()
    Column(Modifier.background(colors.sunken)) {
        Text(
            stringResource(R.string.pace, Formatter.formatShortFileSize(context, pace.points.lastOrNull()?.toLong() ?: 0)),
            Modifier.padding(edge, 8.dp, edge, 0.dp), Type.data, colors.text2, 1,
        )
        Curve(pace.points)
    }
}

/** By which protocols it goes to the server right now, and why so. */
@Composable
private fun Paths(status: Status, pace: Pace) {
    val context = LocalContext.current
    val all = status.paths.sumOf { it.bytes }
    Line()
    Column(Modifier.fillMaxWidth().padding(edge, 12.dp), Arrangement.spacedBy(12.dp)) {
        for (path in status.paths) Column(Modifier.semantics(mergeDescendants = true) {}, Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                Text(path.name, style = Type.strong, maxLines = 1)
                Chip(path.over)
                if (all > 0) Text(
                    stringResource(R.string.pace, Formatter.formatShortFileSize(context, pace.byPath[path.name]?.toLong() ?: 0)),
                    Modifier.weight(1f), Type.data, colors.text2, 1, TextAlign.End,
                )
            }
            if (all > 0) Share(path.bytes.toFloat() / all)
        }
        reasonOf(status)?.let { Text(stringResource(it), style = Type.small, color = colors.text2) }
    }
}

/** How much of everything it is. */
@Composable
private fun Share(part: Float) {
    val shown by animateFloatAsState(part, move(300))
    val (back, front) = colors.lineSoft to colors.accent
    Canvas(Modifier.fillMaxWidth().height(3.dp)) {
        drawRect(back)
        drawRect(front, size = Size(size.width * shown, size.height))
    }
}

@Composable
private fun RowScope.Number(icon: Int, text: String, about: String) {
    Column(Modifier.weight(1f).padding(8.dp, 12.dp).semantics(mergeDescendants = true) { contentDescription = about }, Arrangement.spacedBy(4.dp), Alignment.CenterHorizontally) {
        Icon(icon, color = colors.text3, size = 16.dp)
        Text(text, style = Type.mono.copy(fontWeight = Type.strong.fontWeight), maxLines = 1)
    }
}

/** The last minute, the newest at the end. Little noise stays low. */
@Composable
private fun Curve(points: List<Float>) {
    val color = colors.accent
    Canvas(Modifier.fillMaxWidth().height(44.dp)) {
        val most = maxOf(64_000f, points.maxOrNull() ?: 0f)
        val step = size.width / 59
        val room = size.height - 6.dp.toPx()
        val start = size.width - step * (points.size - 1).coerceAtLeast(0)
        fun at(i: Int) = Offset(start + i * step, size.height - 2.dp.toPx() - room * points[i] / most)
        val line = Path().apply {
            moveTo(0f, size.height - 2.dp.toPx())
            for (i in points.indices) at(i).let { if (i == 0) { lineTo(it.x, size.height - 2.dp.toPx()); lineTo(it.x, it.y) } else lineTo(it.x, it.y) }
            if (points.isEmpty()) lineTo(size.width, size.height - 2.dp.toPx())
        }
        val area = Path().apply {
            addPath(line)
            lineTo(size.width, size.height)
            lineTo(0f, size.height)
            close()
        }
        drawPath(area, color.copy(alpha = 0.12f))
        drawPath(line, color, style = Stroke(1.5.dp.toPx()))
    }
}
