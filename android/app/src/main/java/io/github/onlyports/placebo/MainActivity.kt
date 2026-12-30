package io.github.onlyports.placebo

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import io.github.onlyports.placebo.ui.AddPage
import io.github.onlyports.placebo.ui.AppsPage
import io.github.onlyports.placebo.ui.Checks
import io.github.onlyports.placebo.ui.HomePage
import io.github.onlyports.placebo.ui.JournalPage
import io.github.onlyports.placebo.ui.LicensesPage
import io.github.onlyports.placebo.ui.Pace
import io.github.onlyports.placebo.ui.ScanPage
import io.github.onlyports.placebo.ui.ServerPage
import io.github.onlyports.placebo.ui.SettingsPage
import io.github.onlyports.placebo.ui.SitesPage
import io.github.onlyports.placebo.ui.Theme
import io.github.onlyports.placebo.ui.Turn
import io.github.onlyports.placebo.ui.isDark

sealed interface Place {
    data object Add : Place
    data object Scan : Place
    data object Settings : Place
    data object Apps : Place
    data object Sites : Place
    data object Journal : Place
    data object Licenses : Place
    data class OneServer(val id: String) : Place
}

class MainActivity : ComponentActivity() {
    /** Pages over the first one. */
    private val places = mutableStateListOf<Place>()

    /** A text that came from another app or from the camera and could not be read. */
    private var problem by mutableStateOf<Problem?>(null)
    private var isDenied by mutableStateOf(false)
    private val checks = Checks(lifecycleScope)
    private val pace = Pace()

    private val permission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (VpnService.prepare(this) == null) TunnelService.start(this) else isDenied = true
    }
    private val notifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ask() }

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        if (saved == null) take(intent)
        setContent {
            val kept by Store.kept.collectAsState()
            val isDark = isDark(kept.look)
            LaunchedEffect(isDark) {
                val bars = if (isDark) SystemBarStyle.dark(Color.TRANSPARENT) else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                enableEdgeToEdge(bars, bars)
            }
            Theme(kept.look) {
                val back = { places.removeLastOrNull(); problem = null }
                BackHandler(places.isNotEmpty()) { back() }
                Turn(places) { place ->
                    when (place) {
                        null -> {
                            val status by TunnelService.status.collectAsState()
                            val isLost by TunnelService.isLost.collectAsState()
                            val trouble = if (isDenied) Problem(DENIED) else if (isLost && status.phase == Phase.Off) Problem(LOST) else null
                            HomePage(kept, status, trouble, checks, pace, ::toggle, ::add) { places += it }
                        }
                        Place.Add -> AddPage(problem, ::add, back) { places += it }
                        Place.Scan -> ScanPage(problem, { add(it) }, back)
                        Place.Settings -> SettingsPage(kept, back) { places += it }
                        Place.Apps -> AppsPage(kept, back)
                        Place.Sites -> SitesPage(kept, back)
                        Place.Journal -> JournalPage(back)
                        Place.Licenses -> LicensesPage(back)
                        is Place.OneServer -> ServerPage(kept, kept.servers.find { it.id == place.id }, checks, back)
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        Lists.opened()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        take(intent)
    }

    /** A link that was pressed or shared in another app. */
    private fun take(intent: Intent) {
        val text = when (intent.action) {
            Intent.ACTION_VIEW -> intent.dataString
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
            else -> null
        } ?: return
        if (!add(text) && places.lastOrNull() != Place.Add) places += Place.Add
    }

    /** Keeps the servers from a text and goes back to the list. Returns false when there is none in it. */
    private fun add(text: String, title: String = ""): Boolean {
        try {
            Lists.refresh(Store.add(Core.find(text), title.ifBlank { getString(R.string.new_server) }))
        } catch (e: Core.Refusal) {
            problem = e.problem
            return false
        }
        problem = null
        places.clear()
        return true
    }

    private fun toggle() {
        isDenied = false
        when {
            TunnelService.status.value.phase != Phase.Off -> TunnelService.stop(this)
            Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED ->
                notifications.launch(Manifest.permission.POST_NOTIFICATIONS) // it works without them too
            else -> ask()
        }
    }

    private fun ask() {
        val question = VpnService.prepare(this)
        if (question != null) permission.launch(question) else TunnelService.start(this)
    }
}
