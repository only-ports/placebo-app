package io.github.onlyports.placebo.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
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
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import io.github.onlyports.placebo.R

private val shape = RoundedCornerShape(6.dp)
val edge = 16.dp

@Composable
fun Text(text: String, modifier: Modifier = Modifier, style: TextStyle = Type.body, color: Color = colors.text, maxLines: Int = Int.MAX_VALUE) {
    BasicText(text, modifier, style.copy(color = color), overflow = TextOverflow.Ellipsis, maxLines = maxLines)
}

@Composable
fun Icon(drawing: Int, modifier: Modifier = Modifier, color: Color = colors.text) {
    Image(painterResource(drawing), null, modifier.size(20.dp), colorFilter = ColorFilter.tint(color))
}

/** Turns as long as something is on its way. */
@Composable
fun Spinner(color: Color = colors.text2) {
    val angle by rememberInfiniteTransition().animateFloat(0f, 360f, infiniteRepeatable(tween(900, easing = LinearEasing)))
    Icon(R.drawable.loader, Modifier.size(18.dp).rotate(angle), color)
}

@Composable
fun Line() = Box(Modifier.fillMaxWidth().height(1.dp).background(colors.line))

/** A page under a bar with a title. */
@Composable
fun Page(title: String, onBack: () -> Unit, action: @Composable RowScope.() -> Unit = {}, isScrolling: Boolean = true, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize().background(colors.page).windowInsetsPadding(WindowInsets.safeDrawing)) {
        Row(Modifier.fillMaxWidth().height(56.dp).padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(R.drawable.left, stringResource(R.string.back), onClick = onBack)
            Text(title, Modifier.weight(1f).semantics { heading() }, Type.title, maxLines = 1)
            action()
        }
        Line()
        Column(Modifier.fillMaxWidth().weight(1f).let { if (isScrolling) it.verticalScroll(rememberScrollState()) else it }, content = content)
    }
}

/** The heading of a group of rows. */
@Composable
fun Heading(text: String, action: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = edge, end = 4.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f).semantics { heading() }, Type.small, colors.text2)
        action()
    }
    Line()
}

@Composable
private fun pressed(source: MutableInteractionSource, usual: Color, press: Color): Color {
    val isPressed by source.collectIsPressedAsState()
    return if (isPressed) press else usual
}

enum class Kind { Main, Usual, Danger }

@Composable
fun Button(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, kind: Kind = Kind.Usual, icon: Int? = null, isBusy: Boolean = false, isEnabled: Boolean = true) {
    val source = remember { MutableInteractionSource() }
    val (back, front) = when (kind) {
        Kind.Main -> pressed(source, colors.ink, colors.inkPress) to colors.onInk
        Kind.Usual -> pressed(source, colors.page, colors.press) to colors.text
        Kind.Danger -> pressed(source, colors.dangerFill, colors.danger) to Color.White
    }
    val shade = if (isEnabled) 1f else 0.4f
    Row(
        modifier.heightIn(min = 48.dp).clip(shape).background(back.copy(alpha = back.alpha * shade))
            .then(if (kind == Kind.Usual) Modifier.border(1.dp, colors.control.copy(alpha = shade), shape) else Modifier)
            .clickable(source, null, isEnabled && !isBusy, role = Role.Button, onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically,
    ) {
        if (isBusy) Spinner(front) else if (icon != null) Icon(icon, color = front.copy(alpha = shade))
        Text(text, style = Type.strong, color = front.copy(alpha = shade))
    }
}

@Composable
fun IconButton(drawing: Int, label: String, modifier: Modifier = Modifier, color: Color = colors.text2, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Box(
        modifier.size(48.dp).clip(shape).background(pressed(source, colors.page, colors.press))
            .clickable(source, null, role = Role.Button, onClick = onClick).semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { Icon(drawing, color = color) }
}

/** A button without a frame, for things of little weight. */
@Composable
fun Quiet(text: String, isEnabled: Boolean = true, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Box(
        Modifier.heightIn(min = 48.dp).clip(shape).background(pressed(source, colors.page, colors.press))
            .clickable(source, null, isEnabled, role = Role.Button, onClick = onClick).padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, style = Type.small, color = if (isEnabled) colors.text else colors.text3) }
}

/** A line of a list: what it is, a note below and something at the end. */
@Composable
fun ListRow(
    title: String,
    modifier: Modifier = Modifier,
    note: String? = null,
    noteStyle: TextStyle = Type.small,
    noteColor: Color = colors.text2,
    onClick: (() -> Unit)? = null,
    start: (@Composable () -> Unit)? = null,
    end: (@Composable RowScope.() -> Unit)? = null,
) {
    val source = remember { MutableInteractionSource() }
    Row(
        Modifier.fillMaxWidth().background(pressed(source, colors.page, colors.press))
            .then(if (onClick != null) modifier.clickable(source, null, role = Role.Button, onClick = onClick) else modifier)
            .heightIn(min = 60.dp).padding(horizontal = edge, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        start?.invoke()
        Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
            Text(title, style = Type.strong, maxLines = 2)
            if (note != null) Text(note, style = noteStyle, color = noteColor)
        }
        end?.invoke(this)
    }
    Line()
}

/** A row that leads to another page. */
@Composable
fun GoRow(title: String, note: String? = null, onClick: () -> Unit) =
    ListRow(title, note = note, onClick = onClick, end = { Icon(R.drawable.right, color = colors.text3) })

@Composable
fun Circle(isChosen: Boolean) {
    Box(Modifier.size(20.dp).border(if (isChosen) 6.dp else 1.5.dp, if (isChosen) colors.accent else colors.control, CircleShape))
}

@Composable
fun SwitchRow(title: String, note: String? = null, isOn: Boolean, start: (@Composable () -> Unit)? = null, onChange: (Boolean) -> Unit) {
    ListRow(title, Modifier.toggleable(isOn, role = Role.Switch, onValueChange = onChange), note, start = start, end = {
        val isDark = colors.isDark
        Box(
            Modifier.size(40.dp, 24.dp).clip(CircleShape).background(if (isOn) colors.accent else Color.Transparent)
                .border(1.5.dp, if (isOn) colors.accent else colors.control, CircleShape),
        ) {
            Box(
                Modifier.offset(x = if (isOn) 19.dp else 4.dp, y = 4.dp).size(16.dp)
                    .background(if (!isOn) colors.control else if (isDark) Color(0xFF0A0A0A) else Color.White, CircleShape),
            )
        }
    })
}

@Composable
fun <T> Choice(options: List<Pair<T, String>>, chosen: T, onChoose: (T) -> Unit) {
    Row(Modifier.fillMaxWidth().height(44.dp).clip(shape).border(1.dp, colors.control, shape)) {
        options.forEachIndexed { i, (value, label) ->
            if (i > 0) Box(Modifier.size(1.dp, 44.dp).background(colors.control))
            Box(
                Modifier.weight(1f).fillMaxSize().background(if (value == chosen) colors.ink else Color.Transparent)
                    .selectable(value == chosen, role = Role.RadioButton) { onChoose(value) },
                contentAlignment = Alignment.Center,
            ) { Text(label, style = Type.small, color = if (value == chosen) colors.onInk else colors.text, maxLines = 1) }
        }
    }
}

@Composable
fun Input(value: String, onChange: (String) -> Unit, hint: String, modifier: Modifier = Modifier, problem: String? = null, onDone: () -> Unit = {}) {
    Column(modifier, Arrangement.spacedBy(6.dp)) {
        BasicTextField(
            value, onChange, Modifier.fillMaxWidth().semantics { contentDescription = hint }, textStyle = Type.body.copy(color = colors.text),
            singleLine = true, cursorBrush = SolidColor(colors.text), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions { onDone() },
            decorationBox = { field ->
                Box(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).border(1.dp, if (problem == null) colors.control else colors.danger, shape).padding(horizontal = 12.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (value.isEmpty()) Text(hint, color = colors.text3, maxLines = 1)
                    field()
                }
            },
        )
        if (problem != null) Text(problem, style = Type.small, color = colors.danger)
    }
}

/** Something that asks for attention. */
@Composable
fun Notice(text: String, modifier: Modifier = Modifier, color: Color = colors.danger) {
    Row(modifier.fillMaxWidth().border(1.dp, color, shape).padding(12.dp), Arrangement.spacedBy(10.dp)) {
        Icon(R.drawable.warning, color = color)
        Text(text, Modifier.weight(1f), Type.small)
    }
}

@Composable
fun Ask(title: String, about: String, yes: String, onYes: () -> Unit, onNo: () -> Unit) {
    Dialog(onNo) {
        Column(Modifier.widthIn(max = 420.dp).fillMaxWidth().clip(shape).background(colors.page).border(1.dp, colors.line, shape).padding(20.dp), Arrangement.spacedBy(12.dp)) {
            Text(title, style = Type.title)
            Text(about, color = colors.text2)
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), Arrangement.spacedBy(8.dp, Alignment.End)) {
                Button(stringResource(R.string.cancel), onNo)
                Button(yes, onYes, kind = Kind.Danger)
            }
        }
    }
}
