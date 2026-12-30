package dev.mxd.engine

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import dev.mxd.engine.core.*
import dev.mxd.engine.ui.Tab
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Uses the test engine's token instead of making a private one. */
class LiveApp : App() {
    override fun onCreate() {
        getSharedPreferences("settings", 0).edit().putString("token", "testtoken").commit()
        super.onCreate()
    }
}

/**
 * Drives the real screens against a real engine on this computer. Skipped unless MXD_LIVE is set.
 * Start one with KEEP=1 engine/tests/phone/test.sh, which listens on port 23750 with token "testtoken",
 * then: MXD_LIVE=/tmp/shots ./gradlew :app:testDebugUnitTest --tests '*LiveScreensTest'
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], application = LiveApp::class, qualifiers = "w400dp-h860dp-night-xxhdpi")
class LiveScreensTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val app get() = rule.activity.application as App
    private val out get() = File(System.getenv("MXD_LIVE")!!)

    @Before fun live() { assumeTrue(System.getenv("MXD_LIVE") != null); out.mkdirs() }

    private fun shot(name: String) {
        rule.waitForIdle()
        val v: View = rule.activity.window.decorView
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888)
        rule.runOnUiThread { v.draw(Canvas(b)) }
        File(out, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 90, it) }
    }

    private fun until(what: String, seconds: Int = 120, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1000
        while (!ok()) {
            if (System.currentTimeMillis() > end) { shot("timeout"); fail("timed out: $what") }
            Thread.sleep(200)
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(200))
            rule.mainClock.advanceTimeBy(200)
        }
    }

    @Test fun screens() {
        shot("off")
        val m = app.model
        m.engine.mutableState.value = EngineState.Running(m.engine.api.status())
        until("first load") { m.loaded }

        assertNull(m.runInput("docker run -d --name web -p 8088:80 nginx:alpine"))
        until("nginx started", 300) { m.task?.exit != null }
        assertEquals(m.task!!.output, 0, m.task!!.exit)
        shot("task")
        rule.runOnUiThread { m.task = null }
        until("container listed") { m.containers.any { it.name == "web" && it.running } }
        val ports = m.engine.api.ports()
        assertTrue(ports.toString(), ports.any { it.port == 8088 && it.container == "web" })
        m.engine.mutablePorts.value = ports

        val shop = "services:\n  cache:\n    image: redis:8-alpine\n  web:\n    image: nginx:alpine\n    ports: [\"${'$'}{PORT}:80\"]\n"
        rule.runOnUiThread { m.edit("shop", mapOf("compose.yaml" to shop, ".env" to "PORT=8090\n")) }
        until("editor") { m.editing!!.loaded }
        rule.runOnUiThread { m.saveEdit(true) }
        until("project up", 300) { m.task?.exit != null }
        assertEquals(m.task!!.output, 0, m.task!!.exit)
        rule.runOnUiThread { m.task = null }
        until("project containers") { m.containers.count { it.project == "shop" && it.running } == 2 }
        m.containerAction(m.containers.first { it.name == "shop-cache-1" }, "stop")
        until("stopped") { m.containers.any { it.name == "shop-cache-1" && !it.running } }
        rule.runOnUiThread { m.tab = Tab.Home }
        until("live memory") { m.usage.isNotEmpty() }
        rule.onNodeWithText("shop", useUnmergedTree = true).performClick()
        shot("home")
        rule.runOnUiThread { m.tab = Tab.Tools }; shot("tools")
        rule.runOnUiThread { m.tab = Tab.Engine }; shot("engine")

        rule.runOnUiThread { m.openTerminal() }
        val term = m.terminals.last()
        fun screen() = synchronized(term.emulator) { (0 until term.emulator.rows).joinToString("\n") { term.emulator.text(it) } }
        until("prompt") { "mxd" in screen() }
        term.send("docker ps --format 'table {{.Names}}\\t{{.Status}}'; echo d''one\r")
        until("command output") { "\ndone" in screen() }
        assertTrue(screen(), "web" in screen())
        shot("terminal")

        m.deleteProject("shop")
        until("deleted", 200) { "shop" !in m.projects }
        m.removeContainer(m.containers.first { it.name == "web" })
        until("removed") { m.containers.none { it.name == "web" } }
    }
}
