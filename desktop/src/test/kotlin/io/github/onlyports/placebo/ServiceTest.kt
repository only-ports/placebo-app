package io.github.onlyports.placebo

import java.io.File
import java.nio.file.Files
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.concurrent.thread
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** The real program with the core, as the window starts it for itself. It was built by build-service.sh. */
class ServiceTest {
    private val program = System.getProperty("placebo.service")

    @Test
    fun theWindowUnderstandsTheCore() {
        assumeTrue("run build-service.sh first", File(program).exists())
        val service = Service.own()
        Engine.core = service
        assertFalse(Engine.about().canTunnel)
        assertEquals(Service.State.Missing, Service.state())
        Store.open(object : Drawer {
            override fun read() = null
            override fun write(text: String) = Unit
        })

        val link = "vless://8a9f7a4e-2d5c-4b11-9a55-0d7c1f0c2f11@203.0.113.10:443?security=tls&type=xhttp&sni=www.example.com#My%20server"
        assertEquals("My server", Engine.find(link).single().title)
        Store.add(Engine.find("text $link text"), "")
        assertEquals("203.0.113.10:443", Store.kept.value.servers.single().address)
        assertEquals("link-unknown", assertFailsWith<Refusal> { Engine.find("hello") }.problem.code)
        assertEquals("example.com", Engine.site("https://Example.com/page"))
        assertEquals(listOf("example.com", "203.0.113.0/24") to listOf("a,b"), Engine.sites(listOf("*.example.com", "203.0.113.7/24", "a,b")))

        Store.change { it.copy(sites = listOf("org"), someApps = setOf("com.example.chat")) }
        for (password in listOf("", "\u043f\u0430\u0440\u043e\u043b\u044c")) {
            val file = Transfer.save(Store.kept.value, Part.entries.toSet(), password)
            val parcel = Transfer.open(file, "x.zip", password)
            assertEquals(Store.kept.value, Store.kept.value.with(parcel, parcel.parts, false))
            assertEquals(Part.entries.toSet(), parcel.parts)
            if (password.isNotEmpty()) assertEquals("password-needed", assertFailsWith<Refusal> { Transfer.open(file, "x") }.problem.code)
        }
        assertEquals(setOf(Part.Sites), Transfer.open("example.com\nexample.org".encodeToByteArray(), "sites.txt").parts)
        assertEquals("file-unknown", assertFailsWith<Refusal> { Transfer.open(byteArrayOf(0, 1, 2), "x") }.problem.code)
        assertEquals(Phase.Off, Engine.state(-1, 0).phase)
        assertEquals("no-rights", assertFailsWith<Refusal> { Engine.start() }.problem.code)
        assertTrue(Engine.events().isEmpty())
    }

    /** Windows sometimes never tells that a connection was closed. The window must not wait for that. */
    @Test(timeout = 60_000)
    fun everyQuestionHasAnAnswer() {
        assumeTrue("run build-service.sh first", File(program).exists())
        Engine.core = Service.own()
        val failures = ConcurrentLinkedQueue<Throwable>()
        val askers = List(4) {
            thread {
                try {
                    repeat(1000) { Engine.about() }
                } catch (e: Throwable) {
                    failures += e
                }
            }
        }
        askers.forEach { it.join() }
        assertEquals(emptyList(), failures.toList())
    }

    @Test
    fun settingsAreForThisUserOnly() {
        val folder = Files.createTempDirectory("placebo-test")
        val file = SettingsFile(folder.resolve("a"))
        assertEquals(null, file.read())
        file.write("one")
        file.write("two")
        assertEquals("two", file.read())
        assertEquals(1, folder.resolve("a").toFile().list()!!.size)
        if (Os.now != Os.Windows) assertEquals("rw-------", java.nio.file.attribute.PosixFilePermissions.toString(Files.getPosixFilePermissions(folder.resolve("a/settings.json"))))
        folder.toFile().deleteRecursively()
    }
}
