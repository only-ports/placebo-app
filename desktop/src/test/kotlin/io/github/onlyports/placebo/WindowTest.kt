package io.github.onlyports.placebo

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import androidx.compose.ui.use
import io.github.onlyports.placebo.ui.App
import io.github.onlyports.placebo.ui.LocalDevice
import io.github.onlyports.placebo.ui.Place
import java.io.File
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.jetbrains.skia.EncodedImageFormat

/** Draws the window without opening one. The pictures are in build/screens, for people to look at. */
class WindowTest {
    private val status = """{"version":1,"phase":"connected","server":"a","since":1,"took":48,"in":73400320,"out":2411724,
        "sites":[{"name":"www.example.com","direct":false},{"name":"example.org","direct":true}],
        "paths":[{"name":"HTTP/3","over":"UDP","in":6291456,"out":0},{"name":"HTTP/2","over":"TCP","in":67108864,"out":2411724}],"quic":"slow"}"""

    private val settings = object : Drawer {
        override fun read() = """{"servers":[
            {"id":"a","title":"Warsaw Placebo","protocol":"placebo","address":"203.0.113.10:443","text":"x","list":"anna","entry":"w/p/w"},
            {"id":"b","title":"Warsaw AmneziaWG","protocol":"amneziawg","address":"203.0.113.10:8443","text":"y","list":"anna","entry":"w/a/w"},
            {"id":"c","title":"Paris VLESS","protocol":"vless","address":"203.0.113.20:443","text":"z"}],
            "chosen":"a","lists":{"anna":{"until":"2027-03-01","phone":1,"at":1800000000000}}}"""
        override fun write(text: String) = Unit
    }

    private fun draw(name: String, language: String, look: Look, width: Int = 440, height: Int = 800, vararg places: Place) {
        Locale.setDefault(Locale.forLanguageTag(language))
        Engine.core = CoreApi { method, _ ->
            when (method) {
                "status" -> status
                "journal" -> """[{"at":1800000000,"code":"connected","values":{"server":"a"}},{"at":1799999000,"code":"quic-slow","values":{"server":"a"}}]"""
                else -> "{}"
            }
        }
        Tunnel.now = ComputerTunnel
        Store.open(settings)
        Store.change { it.copy(look = look) }
        ComputerTunnel.refresh()
        val app = App(CoroutineScope(Dispatchers.Default)).apply { this.places += places }
        ImageComposeScene(width * 2, height * 2, Density(2f)) { Window(app) }.use { scene ->
            var image = scene.render(0)
            for (i in 1..40) { // until nothing moves any more
                Thread.sleep(10)
                image = scene.render(i * 50_000_000L)
            }
            File("build/screens").mkdirs()
            File("build/screens/$name.png").writeBytes(assertNotNull(image.encodeToData(EncodedImageFormat.PNG)).bytes)
        }
    }

    @Composable
    private fun Window(app: App) = CompositionLocalProvider(LocalDevice provides Computer { null }) { Content(app) }

    @Test
    fun everyPage() {
        draw("home-dark", "ru", Look.Dark)
        draw("home-light", "en", Look.Light)
        draw("home-wide", "en", Look.Light, 1000, 700)
        draw("add", "ru", Look.Light, places = arrayOf(Place.Add))
        draw("settings", "ru", Look.Dark, places = arrayOf(Place.Settings))
        draw("server", "en", Look.Light, places = arrayOf(Place.OneServer("a")))
        draw("sites", "ru", Look.Dark, places = arrayOf(Place.Sites))
        draw("journal", "ru", Look.Light, places = arrayOf(Place.Journal))
        draw("transfer", "ru", Look.Light, places = arrayOf(Place.Transfer))
        assertEquals(9, File("build/screens").listFiles()!!.size)
    }
}
