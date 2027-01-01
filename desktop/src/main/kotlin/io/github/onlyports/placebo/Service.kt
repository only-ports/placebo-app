package io.github.onlyports.placebo

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.ByteBuffer
import java.nio.channels.SocketChannel
import java.nio.file.Files
import java.nio.file.Path as FilePath
import java.util.concurrent.TimeUnit

/** Which one this computer has. */
enum class Os {
    Windows, Mac, Linux;

    companion object {
        val now = System.getProperty("os.name").let { if (it.startsWith("Windows")) Windows else if (it.startsWith("Mac")) Mac else Linux }
    }
}

/** The core behind a socket: a question is a line of JSON, the answer ends with the connection. */
class SocketCore(private val socket: FilePath) : CoreApi {
    override fun ask(method: String, args: String): String = try {
        send(method, args)
    } catch (e: IOException) {
        // It is being replaced or was stopped. Whoever follows the status notices that and tells the next one everything.
        when (method) {
            "status", "about" -> throw e
            "set" -> "{}"
            "journal" -> "[]"
            else -> """{"problem":{"code":"no-service"}}"""
        }
    }

    private fun send(method: String, args: String): String = SocketChannel.open(StandardProtocolFamily.UNIX).use { c ->
        c.connect(UnixDomainSocketAddress.of(socket))
        val question = ByteBuffer.wrap("""{"method":"$method","args":$args}${'\n'}""".encodeToByteArray())
        while (question.hasRemaining()) c.write(question)
        val answer = ByteArrayOutputStream()
        val piece = ByteBuffer.allocate(64 * 1024)
        // The answer is one line. Windows sometimes never tells that the connection was closed after it.
        while (c.read(piece) >= 0) {
            answer.write(piece.array(), 0, piece.position())
            if (piece.position() > 0 && piece.get(piece.position() - 1) == '\n'.code.toByte()) break
            piece.clear()
        }
        if (answer.size() == 0) throw IOException("the service has closed the connection")
        answer.toByteArray().decodeToString()
    }

    fun isThere() = try {
        Engine.aboutOf(this)
        true
    } catch (_: IOException) {
        false
    }
}

/**
 * The program with the core. Installed as a service of the system it may hold the tunnel, and there is one for the computer. Until
 * then the window starts one without any rights for itself: it reads links and checks servers, but does not connect.
 */
object Service {
    private val packed: FilePath = FilePath.of(
        System.getProperty("placebo.service") ?: "${System.getProperty("compose.application.resources.dir")}/placebo-service${if (Os.now == Os.Windows) ".exe" else ""}",
    )

    /** Only this user can look inside. It goes away together with the window. */
    private val folder: FilePath by lazy {
        Files.createTempDirectory("placebo").also { Runtime.getRuntime().addShutdownHook(Thread { it.toFile().deleteRecursively() }) }
    }

    /** The packer of Java takes the right to run away from files of a program, then a copy gets it. */
    private val program: FilePath by lazy {
        if (Files.isExecutable(packed)) packed
        else Files.copy(packed, folder.resolve(packed.fileName)).also { it.toFile().setExecutable(true) }
    }
    private val shared = SocketCore(
        when (Os.now) {
            Os.Linux -> FilePath.of("/run/placebo/service.sock")
            Os.Mac -> FilePath.of("/var/run/placebo/service.sock")
            Os.Windows -> FilePath.of(System.getenv("ProgramData") ?: "C:\\ProgramData", "Placebo", "service.sock")
        },
    )

    /** Finds the service of the system or starts an own one. */
    fun connect() {
        Engine.core = if (shared.isThere()) shared else own()
    }

    private var helpers = 0

    /** One without rights, for this window alone. */
    internal fun own(): SocketCore {
        val socket = folder.resolve("${++helpers}/s") // short, a path of a socket has at most a hundred letters
        val core = SocketCore(socket)
        // It ends together with the window, which holds the other end of its input.
        val process = ProcessBuilder(program.toString(), "run", "--socket", socket.toString(), "--helper")
            .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.INHERIT).start()
        Runtime.getRuntime().addShutdownHook(Thread {
            process.destroy()
            process.waitFor(2, TimeUnit.SECONDS)
        })
        repeat(100) {
            if (core.isThere()) return core
            if (!process.isAlive) throw IOException("the program with the core has ended: ${process.exitValue()}")
            Thread.sleep(50)
        }
        throw IOException("the program with the core does not answer")
    }

    enum class State { Ready, Missing, Old }

    fun state(): State {
        val about = Engine.about()
        return if (!about.canTunnel) State.Missing else if (about.version != version()) State.Old else State.Ready
    }

    private fun version() = ProcessBuilder(program.toString(), "version").start().inputStream.bufferedReader().readText().trim()

    /** Asks the system for the rights of an administrator and installs the service with them. Throws a Refusal when that fails. */
    fun install() {
        val path = program.toString()
        val command = when (Os.now) {
            Os.Mac -> listOf("osascript", "-e", "on run argv", "-e", "do shell script quoted form of (item 1 of argv) & \" install\" with administrator privileges", "-e", "end run", path)
            Os.Linux -> listOf("pkexec", path, "install")
            Os.Windows -> listOf(
                "powershell", "-NoProfile", "-NonInteractive", "-Command",
                "\$p = Start-Process -FilePath \$env:PLACEBO_SERVICE -ArgumentList install -Verb RunAs -WindowStyle Hidden -Wait -PassThru; exit \$p.ExitCode",
            )
        }
        val process = try {
            ProcessBuilder(command).redirectErrorStream(true).also { it.environment()["PLACEBO_SERVICE"] = path }.start()
        } catch (e: IOException) {
            throw Refusal(Problem("no-service", mapOf("detail" to e.message.orEmpty())))
        }
        val said = process.inputStream.bufferedReader().readText().trim().lines().last()
        if (process.waitFor() != 0 || !shared.isThere()) throw Refusal(Problem("no-service", mapOf("detail" to said.take(300))))
        Engine.core = shared
        Engine.apply(Store.kept.value)
    }
}
