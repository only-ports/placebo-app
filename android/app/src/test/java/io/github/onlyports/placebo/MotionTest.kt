package io.github.onlyports.placebo

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.RoborazziTaskType
import com.github.takahirom.roborazzi.captureRoboImage
import io.github.onlyports.placebo.ui.Checked
import io.github.onlyports.placebo.ui.Checks
import io.github.onlyports.placebo.ui.HomePage
import io.github.onlyports.placebo.ui.Licenses
import io.github.onlyports.placebo.ui.LocalDevice
import io.github.onlyports.placebo.ui.Pace
import io.github.onlyports.placebo.ui.Place
import io.github.onlyports.placebo.ui.Rows
import io.github.onlyports.placebo.ui.ServerPage
import io.github.onlyports.placebo.ui.SettingsPage
import io.github.onlyports.placebo.ui.SitesPage
import io.github.onlyports.placebo.ui.Text
import io.github.onlyports.placebo.ui.Theme
import io.github.onlyports.placebo.ui.Turn
import io.github.onlyports.placebo.ui.Unfold
import kotlin.math.abs
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private val kept = Kept(listOf(Server("a", "Warsaw Placebo", "placebo", "203.0.113.10:8443", ""), Server("b", "Warsaw VLESS", "vless", "203.0.113.10:443", "")), "a", sites = listOf("example.com", "example.org", "org"))

@Composable
private fun Home(status: Status, now: Kept = kept) = HomePage(now, status, null, Checks(rememberCoroutineScope()), Pace(), {}, { true }, { _, _ -> }) {}

@Composable
private fun Light(page: @Composable () -> Unit) = CompositionLocalProvider(LocalDevice provides Phone(LocalContext.current)) { Theme(Look.Light) { page() } }

/** Draws what moves, picture by picture. They are in build/screens/moves, for people to look at. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "w393dp-h700dp-160dpi")
class MotionTest {
    init {
        Tunnel.now = TunnelService
    }

    @get:Rule
    val screen = createAndroidComposeRule<ComponentActivity>()

    @OptIn(ExperimentalRoborazziApi::class)
    private fun save(name: String) = screen.onRoot().captureRoboImage("build/screens/moves/$name.png", RoborazziOptions(taskType = RoborazziTaskType.Record))

    private fun film(name: String, times: Int = 6, change: () -> Unit) {
        screen.mainClock.autoAdvance = false
        screen.runOnIdle(change)
        repeat(times) { i ->
            screen.mainClock.advanceTimeBy(if (i == 0) 16 else 48)
            save("$name-$i")
        }
        screen.mainClock.autoAdvance = true
        screen.waitForIdle()
    }

    @Test
    fun connection() {
        var status by mutableStateOf(Status())
        screen.setContent { Light { Home(status) } }
        film("connecting") { status = Status(phase = Phase.Connecting, server = "a") }
        film("connected", 10) { status = Status(phase = Phase.Connected, server = "a", took = 48) }
        film("waiting") { status = Status(phase = Phase.Waiting, server = "a", problem = Problem("no-answer")) }
        film("off", 8) { status = Status() }
    }

    @Test
    fun pages() {
        val places = mutableStateListOf<Place>()
        screen.setContent { Light { Turn(places) { if (it == null) Home(Status()) else SettingsPage(kept, {}) {} } } }
        film("forward") { places += Place.Settings }
        film("back") { places.clear() }
    }

    @Test
    fun lists() {
        var now by mutableStateOf(kept)
        screen.setContent { Light { SitesPage(now) {} } }
        film("gone") { now = kept.copy(sites = listOf("example.com", "org")) }
        film("added") { now = kept.copy(sites = listOf("a.example.com", "example.com", "org")) }
        screen.onNodeWithText("example.org").assertDoesNotExist()
    }

    /** The name of a group may only glide while the group opens and closes. */
    @Test
    fun groups() {
        val servers = listOf("Placebo" to "placebo", "VLESS" to "vless").mapIndexed { i, (title, protocol) -> Server("$i", "Oslo $title", protocol, "203.0.113.10:443", "", "x", "a/$i/oslo") }
        screen.setContent { Light { Home(Status(), kept.copy(servers = kept.servers.take(1) + servers)) } }
        val name = screen.onNodeWithText("Oslo", useUnmergedTree = true)
        fun top() = name.fetchSemanticsNode().positionInRoot.y
        for (step in listOf("open", "close")) {
            screen.mainClock.autoAdvance = false
            name.performClick()
            val tops = List(30) { screen.mainClock.advanceTimeByFrame(); top() }
            val steps = tops.zipWithNext { a, b -> b - a }
            assertTrue("$step: $tops", steps.takeLast(3).all { it == 0f } && steps.all { abs(it) <= 5f } && (steps.all { it >= 0 } || steps.all { it <= 0 }))
            assertTrue("$step ends with a jump: $tops", abs(steps.last { it != 0f }) <= 1f)
            screen.mainClock.autoAdvance = true
            screen.waitForIdle()
        }
    }

    /** Everything that is folded at first. */
    @Test
    fun opened() {
        val failed = Problem("access-unknown")
        val pages = listOf<Triple<String, List<String>, @Composable () -> Unit>>(
            Triple("settings", listOf("Explain"), { SettingsPage(kept, {}) {} }),
            Triple("sites", listOf("Explain"), { SitesPage(kept.copy(sites = emptyList())) {} }),
            Triple("server", listOf("Rename", "The server does not know this access"), { ServerPage(kept, kept.servers[0], Checks(rememberCoroutineScope()).also { it[kept.servers[0]] = Checked.Fails(failed) }) {} }),
            Triple("deleted", listOf("Deleted"), { Home(Status(), kept.copy(servers = kept.servers.take(1), deleted = kept.servers.drop(1))) }),
            Triple("waiting", listOf("The server does not know this access"), { Home(Status(phase = Phase.Waiting, problem = failed)) }),
            Triple("licenses", listOf("The icons"), { Licenses(listOf("The app\n\nA text", "The icons\n\nPermission to use, copy, modify, and/or distribute", "The fonts\n\nA text")) {} }),
        )
        var now by mutableStateOf(pages[0])
        screen.setContent { Light { key(now) { now.third() } } }
        for (page in pages) {
            screen.runOnIdle { now = page }
            for (label in page.second) {
                val byText = screen.onAllNodesWithText(label)
                (if (byText.fetchSemanticsNodes().isEmpty()) screen.onAllNodesWithContentDescription(label) else byText).onLast().performClick()
            }
            save("opened-" + page.first)
        }
    }
}

/** Somebody who has turned animations off sees the end of every one at once. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class)
class StillTest {
    @get:Rule
    val screen = createComposeRule(object : MotionDurationScale {
        override val scaleFactor = 0f
    })

    private fun after(change: () -> Unit) {
        screen.runOnIdle(change)
        repeat(4) { // about seventy milliseconds, less than any of the animations
            screen.mainClock.advanceTimeByFrame()
            screen.waitForIdle()
        }
    }

    @Test
    fun nothingMoves() {
        var isOpen by mutableStateOf(false)
        val places = mutableStateListOf<String>()
        screen.setContent {
            Light {
                Turn(places) { place ->
                    Column {
                        Unfold(isOpen) { Text("open") }
                        Rows(if (isOpen) listOf("two") else listOf("one", "two"), { it }) { Text(it) }
                        Text(place ?: "first")
                    }
                }
            }
        }
        screen.mainClock.autoAdvance = false
        after { isOpen = true }
        screen.onNodeWithText("open").assertIsDisplayed()
        screen.onNodeWithText("one").assertDoesNotExist()
        after { places += "second" }
        screen.onNodeWithText("second").assertIsDisplayed()
        screen.onNodeWithText("first").assertDoesNotExist()
    }
}
