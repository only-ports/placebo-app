package io.github.onlyports.placebo.ui

import org.jetbrains.compose.resources.DrawableResource
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.onlyports.placebo.ui.res.*

private val frame = RoundedCornerShape(8.dp)

/** A page is not wider than this on a tablet. */
val widest = 640.dp

/** There is room for two columns: a tablet on its side, or a large window. */
val LocalIsWide = staticCompositionLocalOf { false }
private val twoColumns = 1080.dp

/** A bar with a title over a page. The title of the first page is the name of the app, so it has no way back. */
@Composable
fun Page(
    title: String,
    onBack: (() -> Unit)?,
    info: String? = null,
    isScrolling: Boolean = true,
    hasColumns: Boolean = false,
    action: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    var isTold by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().background(colors.page)) {
        Column(Modifier.fillMaxWidth().background(colors.block).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))) {
            Row(Modifier.comes(isMoving = false).fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (onBack != null) IconButton(Res.drawable.left, stringResource(Res.string.back), onClick = onBack) else Icon(Res.drawable.mark, Modifier.padding(start = 12.dp, end = 10.dp), colors.accent, 22.dp)
                Text(title, Modifier.weight(1f).semantics { heading() }, Type.title, maxLines = 1)
                if (info != null) Box(Modifier.padding(end = 12.dp)) { Info(isTold) { isTold = it } }
                action()
            }
            if (info != null) Unfold(isTold) { Text(info, Modifier.padding(edge, 0.dp, edge, 14.dp), Type.small, colors.text2) }
        }
        Line(colors.line)
        Box(
            Modifier.comes().fillMaxWidth().weight(1f).imePadding().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                .let { if (isScrolling) it.verticalScroll(rememberScrollState()) else it },
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                if (isScrolling) Modifier.widthIn(max = if (hasColumns) twoColumns else widest).fillMaxWidth().windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom)).padding(edge) else Modifier.fillMaxSize(),
                if (isScrolling) Arrangement.spacedBy(16.dp) else Arrangement.Top,
                Alignment.CenterHorizontally, content,
            )
        }
    }
}

/** A white part of a page with a hairline around it. */
@Composable
fun Block(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().clip(frame).background(colors.block).border(1.dp, colors.line, frame).padding(1.dp), content = content)
}

/** A block with a name. What it is for opens by a question mark. */
@Composable
fun Section(title: String, icon: DrawableResource, count: Int? = null, info: String? = null, action: @Composable RowScope.() -> Unit = {}, content: @Composable ColumnScope.() -> Unit) {
    var isTold by remember { mutableStateOf(false) }
    Block {
        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(start = edge, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                Icon(icon, color = colors.text3, size = 18.dp)
                Text(title, Modifier.weight(1f, fill = false).semantics { heading() }, Type.heading)
                if (count != null) Count(count)
                if (info != null) Info(isTold) { isTold = it }
            }
            action()
        }
        if (info != null) Unfold(isTold) { Text(info, Modifier.padding(edge, 0.dp, edge, 14.dp), Type.small, colors.text2) }
        Line()
        content()
    }
}

/** A line of a list: a picture, what it is, something about it below and something at the end. What folds has its distance inside. */
@Composable
fun ListRow(
    title: String,
    modifier: Modifier = Modifier,
    start: (@Composable () -> Unit)? = null,
    info: String? = null,
    below: (@Composable () -> Unit)? = null,
    folding: (@Composable () -> Unit)? = null,
    least: Dp = 60.dp,
    back: Color = colors.block,
    onClick: (() -> Unit)? = null,
    end: @Composable RowScope.() -> Unit = {},
) {
    val source = remember { MutableInteractionSource() }
    var isTold by remember { mutableStateOf(false) }
    Column(Modifier.background(pressed(source, back, colors.press)).then(if (onClick != null) modifier.clickable(source, null, role = Role.Button, onClick = onClick) else modifier)) {
        Row(Modifier.fillMaxWidth().heightIn(min = least).padding(horizontal = edge, vertical = 11.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            start?.invoke()
            Column(Modifier.weight(1f)) {
                Row(Modifier, Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
                    Text(title, Modifier.weight(1f, fill = false), Type.strong, maxLines = 3)
                    if (info != null) Info(isTold) { isTold = it }
                }
                if (below != null) Column(Modifier.padding(top = 4.dp)) { below() }
                folding?.invoke()
            }
            end()
        }
        if (info != null) Unfold(isTold) { Text(info, Modifier.padding(edge, 0.dp, edge, 14.dp), Type.small, colors.text2) }
    }
}

/** A row that leads somewhere. */
@Composable
fun GoRow(title: String, icon: DrawableResource, note: String? = null, count: Int? = null, isOutside: Boolean = false, onClick: () -> Unit) = ListRow(
    title, start = { Mark(icon) }, onClick = onClick,
    below = note?.let { { Text(it, style = Type.small, color = colors.text2) } },
) {
    if (count != null) Count(count)
    Icon(if (isOutside) Res.drawable.external else Res.drawable.next, color = colors.text3, size = 18.dp)
}

@Composable
fun SwitchRow(title: String, isOn: Boolean, info: String? = null, start: @Composable () -> Unit, onChange: (Boolean) -> Unit) =
    ListRow(title, Modifier.toggleable(isOn, role = Role.Switch, onValueChange = onChange), start, info) { Switch(isOn) }

/** Where a list has nothing yet. */
@Composable
fun NoRows(text: String) = Text(text, Modifier.padding(edge, 18.dp), Type.small, colors.text3)

/** Something that asks for attention: what it is, and the rest of the story behind the arrow. */
@Composable
fun Notice(said: Said, modifier: Modifier = Modifier, isDanger: Boolean = false) {
    var isOpen by remember(said) { mutableStateOf(false) }
    val (color, line, soft) = if (isDanger) Triple(colors.danger, colors.dangerLine, colors.dangerSoft) else Triple(colors.warning, colors.warningLine, colors.warningSoft)
    Column(
        modifier.fillMaxWidth().clip(corners).background(soft).border(1.dp, line, corners)
            .then(if (said.more.isEmpty()) Modifier else Modifier.clickable(role = Role.Button) { isOpen = !isOpen }),
    ) {
        Row(Modifier.heightIn(min = 44.dp).padding(12.dp, 10.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
            Icon(Res.drawable.warning, color = color, size = 18.dp)
            Text(said.title, Modifier.weight(1f), Type.small.copy(fontWeight = Type.strong.fontWeight))
            if (said.more.isNotEmpty()) Arrow(isOpen, colors.text2)
        }
        Unfold(isOpen) { Text(said.more, Modifier.padding(start = 40.dp, end = 12.dp, bottom = 12.dp), Type.small, colors.text2) }
    }
}
