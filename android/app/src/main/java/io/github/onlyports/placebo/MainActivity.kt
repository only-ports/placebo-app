package io.github.onlyports.placebo

import android.Manifest
import android.content.ContentResolver
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.core.content.IntentCompat
import androidx.lifecycle.lifecycleScope
import io.github.onlyports.placebo.ui.App
import io.github.onlyports.placebo.ui.LocalDevice
import io.github.onlyports.placebo.ui.Place
import io.github.onlyports.placebo.ui.Theme
import io.github.onlyports.placebo.ui.isDark

class MainActivity : ComponentActivity() {
    private val app = App(lifecycleScope)

    private val permission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (VpnService.prepare(this) == null) TunnelService.start(this) else app.trouble = Problem(DENIED)
    }
    private val notifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ask() }

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        app.unnamed = getString(R.string.new_server)
        if (saved == null) take(intent)
        setContent {
            val kept by Store.kept.collectAsState()
            val isDark = isDark(kept.look)
            LaunchedEffect(isDark) {
                val bars = if (isDark) SystemBarStyle.dark(Color.TRANSPARENT) else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                enableEdgeToEdge(bars, bars)
            }
            BackHandler(app.places.isNotEmpty()) { app.back() }
            CompositionLocalProvider(LocalDevice provides remember { Phone(this) }) {
                Theme(kept.look) {
                    app.Pages(::toggle) { place, problem ->
                        when (place) {
                            Place.Scan -> ScanPage(problem, { app.add(it) }, app::back)
                            Place.Apps -> AppsPage(kept, app::back)
                            else -> Unit
                        }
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
        val file = if (intent.action == Intent.ACTION_SEND) IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java) else null
        if (file != null && file.scheme == ContentResolver.SCHEME_CONTENT) { // a path could lead into the folder of this app
            val phone = Phone(this)
            phone.read(file)?.let { app.open(it, phone.nameOf(file)) }
            return
        }
        when (intent.action) {
            Intent.ACTION_VIEW -> intent.dataString
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
            else -> null
        }?.let(app::take)
    }

    private fun toggle() {
        app.trouble = null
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
