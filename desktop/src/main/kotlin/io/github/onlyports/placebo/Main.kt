package io.github.onlyports.placebo

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import io.github.onlyports.placebo.ui.App
import io.github.onlyports.placebo.ui.Ask
import io.github.onlyports.placebo.ui.Kind
import io.github.onlyports.placebo.ui.LocalDevice
import io.github.onlyports.placebo.ui.Theme
import io.github.onlyports.placebo.ui.res.*
import java.awt.Dimension
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

fun main() {
    Tunnel.now = ComputerTunnel
    Service.connect()
    Store.open(SettingsFile())
    ComputerTunnel.follow()
    application {
        val state = rememberWindowState(size = DpSize(440.dp, 800.dp))
        val scope = rememberCoroutineScope()
        val app = remember { App(scope) }
        Window(
            ::exitApplication, state, title = "Placebo", icon = painterResource(Res.drawable.mark),
            onKeyEvent = { e -> (e.key == Key.Escape && e.type == KeyEventType.KeyDown && app.places.isNotEmpty()).also { if (it) app.back() } },
        ) {
            remember { window.minimumSize = Dimension(360, 480) }
            CompositionLocalProvider(LocalDevice provides remember { Computer { window } }) { Content(app) }
        }
    }
}

@Composable
fun Content(app: App) {
    val kept by Store.kept.collectAsState()
    val scope = rememberCoroutineScope()
    /** What has to be done before the tunnel can open. */
    var question by remember { mutableStateOf<Service.State?>(null) }

    fun work(what: () -> Unit) {
        app.trouble = null
        scope.launch {
            try {
                withContext(Dispatchers.IO) { what() }
            } catch (e: Refusal) {
                app.trouble = e.problem
            }
        }
    }

    Theme(kept.look) {
        app.Pages(onToggle = {
            if (ComputerTunnel.status.value.phase != Phase.Off) work(ComputerTunnel::stop)
            else work { if (Service.state() == Service.State.Ready) ComputerTunnel.start() else question = Service.state() }
        })
        question?.let { now ->
            val isOld = now == Service.State.Old
            Ask(
                stringResource(if (isOld) Res.string.service_old else Res.string.service), stringResource(if (isOld) Res.string.service_old_about else Res.string.service_about),
                stringResource(if (isOld) Res.string.update else Res.string.install),
                {
                    question = null
                    work {
                        Service.install()
                        ComputerTunnel.start()
                    }
                },
                Kind.Main,
            ) { question = null }
        }
    }
}
