package io.github.onlyports.placebo

import android.app.Application
import android.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException

class PlaceboApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Engine.core = Core
        Tunnel.now = TunnelService
        Store.open(Settings(filesDir.resolve("settings.json")))
    }
}

/** In the private folder of the app. It is left out of backups, because it holds secrets. */
private class Settings(file: File) : Drawer {
    private val file = AtomicFile(file)

    override fun read() = try {
        file.readFully().decodeToString()
    } catch (_: FileNotFoundException) {
        null // the first start
    }

    override fun write(text: String) {
        val out = file.startWrite()
        try {
            out.write(text.encodeToByteArray())
            file.finishWrite(out)
        } catch (e: Exception) {
            file.failWrite(out)
            throw e
        }
    }
}
