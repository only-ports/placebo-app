package io.github.onlyports.placebo.ui

import org.jetbrains.compose.resources.DrawableResource
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.onlyports.placebo.ui.res.*
import io.github.onlyports.placebo.protocolName

private val small = RoundedCornerShape(4.dp)

/** A small picture of what a line is about. Protocols have colors of their own, everything else is gray. */
@Composable
fun Mark(icon: DrawableResource, tint: Color = colors.text2, isSmall: Boolean = false, label: String? = null) {
    val shape = if (isSmall) corners else RoundedCornerShape(8.dp)
    Box(
        Modifier.size(if (isSmall) 24.dp else 36.dp).background(tint.copy(alpha = 0.09f), shape).border(1.dp, tint.copy(alpha = 0.24f), shape)
            .then(if (label == null) Modifier else Modifier.semantics { contentDescription = label }),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, color = tint, size = if (isSmall) 14.dp else 18.dp) }
}

@Composable
fun ProtocolMark(protocol: String, isSmall: Boolean = false) {
    val (icon, tint) = when (protocol) {
        "placebo" -> Res.drawable.pill to colors.placebo
        "vless" -> Res.drawable.zap to colors.vless
        "amneziawg" -> Res.drawable.amneziawg to colors.amneziawg
        else -> Res.drawable.nodes to colors.text2
    }
    Mark(icon, tint, isSmall, protocolName(protocol))
}

@Composable
fun Count(count: Int) = Text(
    count.toString(), Modifier.background(colors.fill, CircleShape).widthIn(min = 22.dp).padding(6.dp, 2.dp), Type.tiny, colors.text2, 1, TextAlign.Center,
)

enum class Tone { Usual, Good, Warning, Danger }

/** What a machine reads or has found out. */
@Composable
fun Chip(text: String, icon: DrawableResource? = null, tone: Tone = Tone.Usual, isData: Boolean = false) {
    val color = when (tone) {
        Tone.Usual -> if (isData) colors.text else colors.text2
        Tone.Good -> colors.good
        Tone.Warning -> colors.warning
        Tone.Danger -> colors.danger
    }
    Row(
        Modifier.background(if (tone == Tone.Usual) colors.sunken else color.copy(alpha = 0.09f), small)
            .border(1.dp, if (tone == Tone.Usual) colors.line else color.copy(alpha = 0.34f), small).padding(7.dp, 3.dp),
        Arrangement.spacedBy(5.dp), Alignment.CenterVertically,
    ) {
        if (icon != null) Icon(icon, color = if (tone == Tone.Usual) colors.text3 else color, size = 13.dp)
        Text(text, style = if (isData) Type.data else Type.tiny, color = color)
    }
}

/** An address and its port: 203.0.113.10 | 443. The port goes below when there is no room beside. */
@Composable
fun Address(address: String) {
    val port = address.substringAfterLast(":", "").takeIf { address.count { c -> c == ':' } == 1 || "]:" in address }.orEmpty()
    val host = address.removeSuffix(":$port").removeSurrounding("[", "]")
    FlowRow(Modifier.clip(small).background(colors.sunken).border(1.dp, colors.line, small)) {
        Text(host, Modifier.padding(7.dp, 3.dp), Type.data)
        if (port.isNotEmpty()) {
            Row(Modifier.height(IntrinsicSize.Min)) {
                Box(Modifier.width(1.dp).fillMaxHeight().background(colors.line))
                Text(port, Modifier.padding(7.dp, 3.dp), Type.data.copy(fontWeight = FontWeight.SemiBold), maxLines = 1)
            }
        }
    }
}

@Composable
fun Dot(color: Color) = Box(Modifier.size(8.dp).background(color, CircleShape))
