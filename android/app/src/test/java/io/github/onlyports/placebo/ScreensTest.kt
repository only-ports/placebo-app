package io.github.onlyports.placebo

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.core.graphics.createBitmap
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.RoborazziTaskType
import com.github.takahirom.roborazzi.captureRoboImage
import io.github.onlyports.placebo.ui.AddPage
import io.github.onlyports.placebo.ui.Ask
import io.github.onlyports.placebo.ui.Checked
import io.github.onlyports.placebo.ui.Checks
import io.github.onlyports.placebo.ui.HomePage
import io.github.onlyports.placebo.ui.Journal
import io.github.onlyports.placebo.ui.Licenses
import io.github.onlyports.placebo.ui.Pace
import io.github.onlyports.placebo.ui.ServerPage
import io.github.onlyports.placebo.ui.SettingsPage
import io.github.onlyports.placebo.ui.SitesPage
import io.github.onlyports.placebo.ui.LoadPage
import io.github.onlyports.placebo.ui.LocalDevice
import io.github.onlyports.placebo.ui.Opened
import io.github.onlyports.placebo.ui.Theme
import io.github.onlyports.placebo.ui.TransferPage
import io.github.onlyports.placebo.ui.res.*
import kotlin.math.sin
import org.jetbrains.compose.resources.stringResource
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
    init {
        Tunnel.now = TunnelService
    }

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
        screen.activityRule.scenario.onActivity { it.setContentWith { CompositionLocalProvider(LocalDevice provides Phone(it)) { Theme(Look.System) { page() } } } }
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
        private val apps by lazy {
            listOf("Bank" to 0xFF2563EB, "Browser" to 0xFFD9A13B, "Mail" to 0xFF12894A, "An application with a rather long name" to 0xFF525252).map { (name, color) ->
                Installed(name.lowercase(), name, false, createBitmap(96, 96).apply { eraseColor(color.toInt()) }.asImageBitmap())
            }
        }
        private val parcel = Parcel(servers, Rules(true, onlyThese = setOf("com.example.bank", "com.example.chat")), Rules(null, loose = setOf("example.com")), 12)
        private val listed = kept.copy(servers = kept.servers.map { if (it.id == "b") it.copy(list = "x") else it })
        private val ways = listOf("Warsaw" to "w", "Through Paris" to "p").flatMap { (name, id) ->
            listOf("AmneziaWG" to "amneziawg", "Placebo" to "placebo", "VLESS XHTTP" to "vless", "VLESS" to "vless").mapIndexed { i, (title, protocol) ->
                Server("$id${i + 1}".replace("w", "g"), "$name $title", protocol, "203.0.113.10:${if (i == 0) 8443 else 443}", "", "x", "$id/$i/$id")
            }
        } + servers[0]
        private val grouped = kept.copy(servers = ways, chosen = "g4")
        private val pace = Pace().apply {
            var total = 0L
            for (i in 0..60) {
                val sum = total.also { total += (900_000 * (1 + sin(i / 4.0)) * (i % 7) / 6).toLong() }
                add(Status(received = sum, paths = listOf(Path("HTTP/3", "UDP", sum / 20, 0), Path("HTTP/2", "TCP", sum, 0))), 1000L * (i + 1))
            }
        }

        @Composable
        private fun checks(vararg done: Pair<Server, Checked>) = Checks(rememberCoroutineScope()).also { for ((server, checked) in done) it[server] = checked }

        private fun home(status: Status, trouble: String? = null, kept: Kept = this.kept, vararg done: Pair<Server, Checked>): @Composable () -> Unit =
            { HomePage(kept, status, trouble?.let(::Problem), checks(*done), pace, {}, { true }, { _, _ -> }) {} }

        private val pages: Map<String, @Composable () -> Unit> = mapOf(
            "empty" to home(Status(), kept = Kept()),
            "off" to home(Status()),
            "lost" to home(Status(), LOST),
            "connecting" to home(Status(phase = Phase.Connecting, server = "b")),
            "connected" to home(Status(phase = Phase.Connected, server = "a", took = 48, received = 73_400_320, sent = 2_411_724, paths = listOf(Path("HTTP/3", "UDP", 6_291_456, 0), Path("HTTP/2", "TCP", 71_303_168, 0)), quic = "slow")),
            "one-path" to home(Status(phase = Phase.Connected, server = "b", took = 48, received = 73_400_320, sent = 2_411_724, paths = listOf(Path("XHTTP", "TCP", 0, 0))), kept = kept.copy(chosen = "b")),
            "spare" to home(Status(phase = Phase.Connected, server = "b", took = 112, received = 1_048_576, sent = 20_480)),
            "waiting" to home(Status(phase = Phase.Waiting, server = "a", problem = Problem("access-unknown"))),
            "no-network" to home(Status(phase = Phase.NoNetwork)),
            "checked" to home(
                Status(), null, kept, servers[0] to Checked.Works(48, "HTTP/3"), servers[1] to Checked.Fails(Problem("certificate-wrong")), servers[2] to Checked.Running,
            ),
            "groups" to home(Status(phase = Phase.Connected, server = "g4", took = 48, received = 73_400_320, sent = 2_411_724), null, grouped, ways[0] to Checked.Works(131, ""), ways[1] to Checked.Works(48, "HTTP/3")),
            "groups-folded" to home(Status(), null, grouped.copy(chosen = "a"), ways[4] to Checked.Works(131, ""), ways[5] to Checked.Works(48, "HTTP/3")),
            "deleted" to home(Status(), null, kept.copy(servers = servers.take(1), deleted = servers.drop(1))),
            "add" to { AddPage(Problem("link-damaged"), { true }, { _, _ -> }, {}) {} },
            "scan" to { Finder(true, false, Problem("link-unknown"), {}, {}) {} },
            "no-camera" to { Finder(false, true, null, {}, {}) {} },
            "server" to { ServerPage(kept, servers[0], checks(servers[0] to Checked.Works(48, "HTTP/3"))) {} },
            "listed" to { ServerPage(listed, listed.servers[1], checks(servers[1] to Checked.Fails(Problem("access-unknown")))) {} },
            "long" to { ServerPage(kept, servers[2], checks()) {} },
            "delete" to { Ask(stringResource(Res.string.delete_title, "Warsaw Placebo"), stringResource(Res.string.delete_about), stringResource(Res.string.delete), {}) {} },
            "settings" to { SettingsPage(kept, {}) {} },
            "apps" to { Apps(apps, Kept(apps = setOf("bank")), {}, {}, {}) { _, _ -> } },
            "apps-only" to { Apps(apps, Kept(isOnlySome = true), {}, {}, {}) { _, _ -> } },
            "apps-coming" to { Apps(null, Kept(apps = setOf("bank")), {}, {}, {}) { _, _ -> } },
            "sites" to { SitesPage(kept) {} },
            "sites-only" to { SitesPage(kept.copy(isOnlySomeSites = true)) {} },
            "transfer" to { TransferPage(kept, null, { _, _ -> }) {} },
            "load" to { LoadPage(Opened(ByteArray(0), "", parcel), {}, { _, _, _ -> }) {} },
            "load-locked" to { LoadPage(Opened(ByteArray(0), "placebo-2027-03-01.placebo", null, Problem("password-wrong")), {}, { _, _, _ -> }) {} },
            "journal" to {
                Journal(
                    listOf(Site("www.example.com", false), Site("example.org", true), Site("a-very-long-name-of-a-server.static.cdn.example.net", false)),
                    listOf(
                        Event(1_800_000_000, "connected", mapOf("server" to "x", "took" to "48")), Event(1_799_999_900, "silent", mapOf("server" to "x")),
                        Event(1_799_999_000, "failed", mapOf("server" to "x", "problem" to "no-answer")), Event(1_799_998_000, "moved", emptyMap()),
                        Event(1_799_997_000, "quic-slow", mapOf("server" to "x")), Event(1_799_996_000, "connected", mapOf("server" to "x", "instead" to "y")),
                    ),
                ) {}
            },
            "licenses" to { Licenses(listOf("The app\n\nA text", "Lucide, the icons\n\nISC License", "example.org/a/library v1.2.3\n\nA text"), {}) },
        )

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun all() = pages.map { arrayOf(it.key, it.value) }
    }
}
