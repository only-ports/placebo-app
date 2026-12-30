package io.github.onlyports.placebo.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import kotlinx.coroutines.flow.first

// The system makes all of this instant when somebody has turned animations off.

private const val QUICK = 120
private const val MOVE = 220
private val ease = CubicBezierEasing(0.2f, 0.7f, 0.2f, 1f)

fun <T> quick() = tween<T>(QUICK)
fun <T> move(time: Int = MOVE) = tween<T>(time, easing = ease)

/** A page that is coming: where it is drawn and from which side it comes. */
private class Coming(val scope: AnimatedVisibilityScope, val side: Int)

private val LocalComing = staticCompositionLocalOf<Coming?> { null }

/**
 * Shows the last of the places, or the first page when there are none. The next page covers the last one at once and only what
 * is in it moves, so the bar with the title stays where it is. A page remembers how far it was scrolled while it is under others.
 */
@Composable
fun <T : Any> Turn(places: List<T>, page: @Composable (T?) -> Unit) {
    val pages = rememberSaveableStateHolder()
    val before = remember { mutableListOf<T>() }
    val now = places.toList()
    val side = remember(now) {
        val isBack = now.size < before.size
        for (gone in before - now.toSet()) pages.removeState(gone.toString())
        before.clear()
        before += now
        if (isBack) -1 else 1
    }
    AnimatedContent(now.lastOrNull(), transitionSpec = { EnterTransition.None togetherWith ExitTransition.None }) { place ->
        val coming = remember { Coming(this, side) }
        CompositionLocalProvider(LocalComing provides coming) {
            pages.SaveableStateProvider(place?.toString() ?: "first") { page(place) }
        }
    }
}

/** Fades in with a new page. What is below the bar comes a little from the side too. */
@Composable
fun Modifier.comes(isMoving: Boolean = true): Modifier {
    val coming = LocalComing.current ?: return this
    val enter = if (isMoving) fadeIn(move()) + slideInHorizontally(move()) { it / 16 * coming.side } else fadeIn(move())
    return with(coming.scope) { animateEnterExit(enter, ExitTransition.None) }
}

/** A part of a page that opens and closes. Its own distances belong inside, they fold together with it. */
@Composable
fun Unfold(isOpen: Boolean, content: @Composable () -> Unit) {
    AnimatedVisibility(isOpen, enter = expandVertically(move(), Alignment.Top) + fadeIn(move()), exit = shrinkVertically(move(), Alignment.Top) + fadeOut(quick())) { Column { content() } }
}

/** The same for something that is there or not. The last one stays in sight while it folds. */
@Composable
fun <T : Any> Unfold(value: T?, content: @Composable (T) -> Unit) {
    var last by remember { mutableStateOf(value) }
    if (value != null) last = value
    Unfold(value != null) { last?.let { content(it) } }
}

/** One text or picture instead of another. */
@Composable
fun <T> Change(value: T, modifier: Modifier = Modifier, content: @Composable (T) -> Unit) {
    AnimatedContent(
        value, modifier, contentAlignment = Alignment.Center,
        transitionSpec = {
            // the old one is almost gone when the new one comes, two texts over each other can not be read
            val enter = fadeIn(tween(MOVE, 70)) + slideInVertically(tween(MOVE, 70, ease)) { it / 4 }
            enter togetherWith fadeOut(tween(90)) using SizeTransform(clip = false) { _, _ -> move() }
        },
    ) { content(it) }
}

private class Held<T>(val key: Any, item: T, isNew: Boolean) {
    var item by mutableStateOf(item)
    val shown = MutableTransitionState(!isNew).apply { targetState = true }
}

/** Lines of a list with hairlines between them. New ones unfold, those that leave fold up. */
@Composable
fun <T> Rows(items: List<T>, key: (T) -> Any, row: @Composable (T) -> Unit) {
    val held = remember { mutableListOf<Held<T>>() }
    var gone by remember { mutableIntStateOf(0) }
    val isFirst = remember { booleanArrayOf(true) }
    val rows = remember(items, gone) {
        val next = items.mapTo(mutableListOf()) { item ->
            held.find { it.key == key(item) }?.also { it.item = item; it.shown.targetState = true } ?: Held(key(item), item, !isFirst[0])
        }
        held.forEachIndexed { i, old ->
            if (old in next || old.shown.isIdle && !old.shown.currentState) return@forEachIndexed
            old.shown.targetState = false
            next.add(if (i == 0) 0 else next.indexOf(held[i - 1]) + 1, old)
        }
        held.clear()
        held += next
        isFirst[0] = false
        next
    }
    rows.forEachIndexed { i, h ->
        key(h.key) {
            AnimatedVisibility(h.shown, enter = expandVertically(move()) + fadeIn(move()), exit = shrinkVertically(move()) + fadeOut(quick())) {
                Column {
                    if (i > 0) Line()
                    row(h.item)
                }
            }
            LaunchedEffect(h) {
                snapshotFlow { h.shown.isIdle && !h.shown.currentState }.first { it }
                gone++
            }
        }
    }
}
