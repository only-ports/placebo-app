package io.github.onlyports.placebo.ui

import org.jetbrains.compose.resources.DrawableResource
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.onlyports.placebo.ui.res.*

val corners = RoundedCornerShape(6.dp)
val edge = 16.dp

@Composable
fun Text(text: String, modifier: Modifier = Modifier, style: TextStyle = Type.body, color: Color = colors.text, maxLines: Int = Int.MAX_VALUE, align: TextAlign = TextAlign.Start) {
    BasicText(text, modifier, style.copy(color = color, textAlign = align), overflow = TextOverflow.Ellipsis, maxLines = maxLines)
}

@Composable
fun Icon(drawing: DrawableResource, modifier: Modifier = Modifier, color: Color = colors.text, size: Dp = 20.dp) {
    Image(painterResource(drawing), null, modifier.size(size), colorFilter = ColorFilter.tint(color))
}

/** Turns as long as something is on its way. */
@Composable
fun Spinner(color: Color = colors.text2, size: Dp = 18.dp) {
    val angle by rememberInfiniteTransition().animateFloat(0f, 360f, infiniteRepeatable(tween(900, easing = LinearEasing)))
    Icon(Res.drawable.loader, Modifier.graphicsLayer { rotationZ = angle }, color, size)
}

@Composable
fun Line(color: Color = colors.lineSoft) = Box(Modifier.fillMaxWidth().height(1.dp).background(color))

/** The color under a finger or a mouse. */
@Composable
fun pressed(source: MutableInteractionSource, usual: Color, press: Color): Color {
    val isPressed by source.collectIsPressedAsState()
    val isUnder by source.collectIsHoveredAsState() // a mouse
    return animateColorAsState(if (isPressed) press else if (isUnder) lerp(usual, press, 0.5f) else usual, quick()).value
}

enum class Kind { Main, Usual, Danger, Sure }

/** Main is the one of a screen, Danger warns by its color, and Sure is what a question of a dialog is about. A short one shows only its icon. */
@Composable
fun Button(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, kind: Kind = Kind.Usual, icon: DrawableResource? = null, isBusy: Boolean = false, isEnabled: Boolean = true, isShort: Boolean = false) {
    val source = remember { MutableInteractionSource() }
    val (back, front) = when (kind) {
        Kind.Main -> pressed(source, colors.ink, colors.inkPress) to colors.onInk
        Kind.Usual -> pressed(source, colors.block, colors.press) to colors.text
        Kind.Danger -> pressed(source, colors.block, colors.dangerSoft) to colors.danger
        Kind.Sure -> pressed(source, colors.dangerFill, colors.dangerLine) to Color.White
    }
    val frame = when (kind) {
        Kind.Usual -> colors.control
        Kind.Danger -> colors.dangerLine
        else -> Color.Transparent
    }
    Row(
        modifier.heightIn(min = 48.dp).graphicsLayer { alpha = if (isEnabled) 1f else 0.4f }.clip(corners).background(back).border(1.dp, frame, corners)
            .clickable(source, null, isEnabled && !isBusy, role = Role.Button, onClick = onClick)
            .then(if (isShort) Modifier.semantics { contentDescription = text } else Modifier).padding(horizontal = 14.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically,
    ) {
        if (isBusy) Spinner(front) else if (icon != null) Icon(icon, color = front, size = 18.dp)
        if (!isShort) Text(text, Modifier.weight(1f, fill = false), Type.strong, front, align = TextAlign.Center)
    }
}

@Composable
fun IconButton(drawing: DrawableResource, label: String, modifier: Modifier = Modifier, color: Color = colors.text2, isBusy: Boolean = false, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Box(
        modifier.size(48.dp).padding(2.dp).clip(corners).background(pressed(source, colors.press.copy(alpha = 0f), colors.press))
            .clickable(source, null, !isBusy, role = Role.Button, onClick = onClick).semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { if (isBusy) Spinner(color) else Icon(drawing, color = color) }
}

/** A question mark. What not everybody has to read opens by it. */
@Composable
fun Info(isOpen: Boolean, onChange: (Boolean) -> Unit) {
    val back by animateColorAsState(if (isOpen) colors.fill else colors.fill.copy(alpha = 0f), quick())
    val label = stringResource(Res.string.explain)
    Box(
        Modifier.size(26.dp).clip(CircleShape).background(back).clickable(role = Role.Button) { onChange(!isOpen) }.semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { Icon(Res.drawable.help, color = if (isOpen) colors.text else colors.text3, size = 16.dp) }
}

/** Points down when something below it is open. */
@Composable
fun Arrow(isOpen: Boolean, color: Color = colors.text3) {
    val angle by animateFloatAsState(if (isOpen) 0f else -90f, move())
    Icon(Res.drawable.chevron, Modifier.rotate(angle), color, 18.dp)
}

@Composable
fun Switch(isOn: Boolean) {
    val back by animateColorAsState(if (isOn) colors.accent else colors.block, move())
    val frame by animateColorAsState(if (isOn) colors.accent else colors.control, move())
    val knob by animateColorAsState(if (isOn) colors.onAccent else colors.control, move())
    val at by animateDpAsState(if (isOn) 20.dp else 4.dp, move())
    Box(Modifier.size(40.dp, 24.dp).background(back, CircleShape).border(1.5.dp, frame, CircleShape)) {
        Box(Modifier.offset { IntOffset(at.roundToPx(), 4.dp.roundToPx()) }.size(16.dp).background(knob, CircleShape))
    }
}

/** One of a few. The mark under the chosen one glides from one to the next. */
@Composable
fun <T> Choice(options: List<Triple<T, String, DrawableResource>>, chosen: T, onChoose: (T) -> Unit) {
    val at by animateFloatAsState(options.indexOfFirst { it.first == chosen }.toFloat(), move())
    val (back, mark, soft) = Triple(colors.chosen, colors.accent, colors.line)
    Row(
        Modifier.fillMaxWidth().clip(corners).drawBehind {
            val one = size.width / options.size
            drawRect(back, Offset(at * one, 0f), Size(one, size.height))
            drawRect(mark, Offset(at * one, size.height - 3.dp.toPx()), Size(one, 3.dp.toPx()))
            for (i in 1 until options.size) drawRect(soft, Offset(i * one, 0f), Size(1.dp.toPx(), size.height))
        }.border(1.dp, colors.control, corners),
    ) {
        for ((value, label, icon) in options) {
            val color by animateColorAsState(if (value == chosen) colors.text else colors.text2, move())
            Column(
                Modifier.weight(1f).selectable(value == chosen, role = Role.RadioButton) { onChoose(value) }.padding(4.dp, 10.dp),
                Arrangement.spacedBy(4.dp), Alignment.CenterHorizontally,
            ) {
                Icon(icon, color = color, size = 18.dp)
                Text(label, style = Type.small, color = color, maxLines = 1)
            }
        }
    }
}

@Composable
fun Input(value: String, onChange: (String) -> Unit, hint: String, modifier: Modifier = Modifier, icon: DrawableResource? = null, problem: String? = null, onDone: () -> Unit = {}) {
    val source = remember { MutableInteractionSource() }
    val isFocused by source.collectIsFocusedAsState()
    val frame by animateColorAsState(if (problem != null) colors.dangerLine else if (isFocused) colors.accent else colors.control, quick())
    Column(modifier) {
        BasicTextField(
            value, onChange, Modifier.fillMaxWidth().semantics { contentDescription = hint }, textStyle = Type.body.copy(color = colors.text),
            singleLine = true, cursorBrush = SolidColor(colors.accent), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions { onDone() }, interactionSource = source,
            decorationBox = { field ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).background(if (problem == null) colors.block else colors.dangerSoft, corners)
                        .border(if (isFocused) 1.5.dp else 1.dp, frame, corners).padding(horizontal = 12.dp),
                    Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
                ) {
                    if (icon != null) Icon(icon, color = colors.text3, size = 18.dp)
                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                        if (value.isEmpty()) Text(hint, color = colors.text3, maxLines = 1)
                        field()
                    }
                }
            },
        )
        Unfold(problem) { Text(it, Modifier.padding(top = 6.dp), Type.small, colors.danger) }
    }
}

@Composable
fun Ask(title: String, about: String, yes: String, onYes: () -> Unit, kind: Kind = Kind.Sure, onNo: () -> Unit) {
    val shape = RoundedCornerShape(8.dp)
    Dialog(onNo, DialogProperties()) {
        Column(
            Modifier.widthIn(max = 420.dp).fillMaxWidth().clip(shape).background(colors.block).border(1.dp, colors.line, shape).verticalScroll(rememberScrollState()).padding(20.dp),
        ) {
            Text(title, style = Type.title)
            Text(about, Modifier.padding(top = 8.dp, bottom = 20.dp), color = colors.text2)
            FlowRow(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp)) {
                Button(stringResource(Res.string.cancel), onNo, Modifier.weight(1f))
                Button(yes, onYes, Modifier.weight(1f), kind)
            }
        }
    }
}
