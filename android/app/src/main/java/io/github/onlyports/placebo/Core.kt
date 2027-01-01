package io.github.onlyports.placebo

import java.net.InetAddress
import java.net.InetSocketAddress

/** The core, written in Go: core/android/main.go. Questions and answers are JSON in UTF-8. */
object Core : CoreApi {
    init {
        System.loadLibrary("core")
    }

    private external fun answer(method: String, args: ByteArray): ByteArray
    private external fun guard(isOn: Boolean)

    /** Takes the descriptor of the tunnel for itself. */
    external fun start(tunnel: Int)
    external fun stop()

    /** The device has moved to another network, or has none. */
    external fun moved(isOnline: Boolean)

    override fun ask(method: String, args: String) = answer(method, args.encodeToByteArray()).decodeToString()

    /** Tells whether the application with such a connection may use the tunnel. Without it nobody is asked about. */
    @Volatile
    var guard: ((protocol: Int, from: InetSocketAddress, to: InetSocketAddress) -> Boolean)? = null
        set(value) {
            field = value
            guard(value != null)
        }

    /** The core calls this from threads of its own. */
    @Suppress("unused")
    private fun mayEnter(protocol: Int, from: ByteArray, fromPort: Int, to: ByteArray, toPort: Int): Boolean =
        guard?.invoke(protocol, InetSocketAddress(InetAddress.getByAddress(from), fromPort), InetSocketAddress(InetAddress.getByAddress(to), toPort)) ?: true
}
