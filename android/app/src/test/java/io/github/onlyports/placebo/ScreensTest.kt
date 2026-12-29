package io.github.onlyports.placebo

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.RoborazziTaskType
import com.github.takahirom.roborazzi.captureRoboImage
import io.github.onlyports.placebo.ui.AddPage
import io.github.onlyports.placebo.ui.Ask
import io.github.onlyports.placebo.ui.HomePage
import io.github.onlyports.placebo.ui.Journal
import io.github.onlyports.placebo.ui.ServerPage
import io.github.onlyports.placebo.ui.SettingsPage
import io.github.onlyports.placebo.ui.SitesPage
import io.github.onlyports.placebo.ui.Theme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Draws every page without a phone. The pictures are in build/screens, for people to look at. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "w393dp-h852dp-420dpi")
class ScreensTest(private val name: String, private val page: @Composable () -> Unit) {
    @get:Rule
    val screen = createAndroidComposeRule<ComponentActivity>()

    @Test fun light() = draw("light", "+en-notnight")
    @Test fun dark() = draw("dark", "+ru-night")
    @Test @Config(qualifiers = "w320dp-h640dp-320dpi", fontScale = 1.5f)
    fun smallWithLargeText() = draw("small", "+ru-notnight")

    @OptIn(ExperimentalRoborazziApi::class)
    private fun draw(kind: String, qualifiers: String) {
        RuntimeEnvironment.setQualifiers(qualifiers)
        screen.activityRule.scenario.recreate()
        screen.activityRule.scenario.onActivity { it.setContentWith { Theme(Look.System) { page() } } }
        screen.onRoot().captureRoboImage("build/screens/$name-$kind.png", RoborazziOptions(taskType = RoborazziTaskType.Record))
    }

    private fun ComponentActivity.setContentWith(content: @Composable () -> Unit) =
        setContentView(androidx.compose.ui.platform.ComposeView(this).apply { setContent(content) })

    companion object {
        private val servers = listOf(
            Server("a", "Warsaw Placebo", "placebo", "203.0.113.10:8443", ""),
            Server("b", "Warsaw VLESS XHTTP", "vless", "203.0.113.10:443", ""),
            Server("c", "A server with a name that is much longer than usual", "amneziawg", "[2001:db8:85a3::8a2e:370:7334]:51820", ""),
        )
        private val kept = Kept(servers, "a", sites = listOf("example.com", "org"), apps = setOf("com.example.bank"), lists = mapOf("x" to Known("2027-03-01", 1, 1_800_000_000_000)))
        private fun home(status: Status, trouble: Int? = null): @Composable () -> Unit = { HomePage(kept, status, trouble, {}, { _, _ -> true }) {} }

        private val pages: Map<String, @Composable () -> Unit> = mapOf(
            "empty" to { HomePage(Kept(), Status(), null, {}, { _, _ -> true }) {} },
            "off" to home(Status()),
            "lost" to home(Status(), R.string.lost),
            "connecting" to home(Status(phase = Phase.Connecting, server = "b")),
            "connected" to home(Status(phase = Phase.Connected, server = "a", took = 48, received = 73_400_320, sent = 2_411_724)),
            "spare" to home(Status(phase = Phase.Connected, server = "b", took = 112, received = 1_048_576, sent = 20_480)),
            "waiting" to home(Status(phase = Phase.Waiting, server = "a", problem = Problem("access-unknown"))),
            "no-network" to home(Status(phase = Phase.NoNetwork)),
            "add" to { AddPage(Problem("link-damaged"), { _, _ -> true }, {}) {} },
            "server" to { ServerPage(kept, servers[0]) {} },
            "listed" to { ServerPage(kept, servers[1].copy(list = "x")) {} },
            "delete" to { Ask("Delete Warsaw Placebo?", "To add it again you need the link or the file", "Delete", {}, {}) },
            "settings" to { SettingsPage(kept, {}) {} },
            "sites" to { SitesPage(kept) {} },
            "journal" to {
                Journal(
                    listOf(Site("www.example.com", false), Site("example.org", true)),
                    listOf(Event(1_800_000_000, "silent", mapOf("server" to "x")), Event(1_799_999_000, "failed", mapOf("server" to "x", "problem" to "no-answer")), Event(1_799_998_000, "moved", emptyMap())),
                ) {}
            },
        )

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun all() = pages.map { arrayOf(it.key, it.value) }
    }
}
