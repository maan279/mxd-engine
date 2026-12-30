package dev.mxd.engine

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.inspector.WindowInspector
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import dev.mxd.engine.core.*
import dev.mxd.engine.ui.Load
import dev.mxd.engine.ui.Tab
import dev.mxd.engine.ui.TerminalSession
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.IOException

/** Opens every screen with made-up contents and saves a picture of each in app/build/previews. Needs no engine. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PreviewTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val m get() = (rule.activity.application as App).model
    private val state get() = m.engine.mutableState

    @Test @Config(sdk = [36], qualifiers = "w400dp-h860dp-night-xhdpi") fun dark() = all("dark")
    @Test @Config(sdk = [36], qualifiers = "w400dp-h860dp-notnight-xhdpi") fun light() = all("light")
    @Test @Config(sdk = [36], qualifiers = "w320dp-h640dp-night-xhdpi", fontScale = 1.3f) fun smallWithLargeText() = all("small")

    private fun shot(name: String) {
        rule.waitForIdle()
        val out = File("build/previews").apply { mkdirs() }
        rule.runOnUiThread {
            val views = WindowInspector.getGlobalWindowViews().filter { it.width > 0 }
            val b = Bitmap.createBitmap(views.maxOf { it.width }, views.maxOf { it.height }, Bitmap.Config.ARGB_8888)
            views.forEach { it.draw(Canvas(b)) }
            File(out, "$name.png").outputStream().use { f -> b.compress(Bitmap.CompressFormat.PNG, 90, f) }
        }
    }

    private fun fill() {
        fun c(name: String, project: String?, state: String = "running", image: String = "nginx:alpine") =
            Container(name, name, image, state, if (state == "running") "Up 2 hours" else "Exited (0) 5 minutes ago", project)
        val c = listOf(
            c("ai-agents-agent-1", "ai-agents"), c("ai-agents-litellm-1", "ai-agents"), c("ai-agents-postgres-1", "ai-agents"),
            c("ai-agents-neo4j-1", "ai-agents"), c("ai-agents-kali-1", "ai-agents"), c("kali-kali-1", "kali"),
            c("postgres-db-1", "postgres", "exited"), c("postgres-adminer-1", "postgres", "exited"), c("web", null),
        )
        val mb = listOf(86, 412, 21, 384, 4, 5, 0, 0, 9)
        val use = c.zip(mb).filter { it.second > 0 }.associate { (x, n) -> x.id to Load(n * 1_000_000L, n / 60f) }
        val images = listOf("nginx:alpine" to 62L, "docker.litellm.ai/berriai/litellm:main-stable" to 2480L, "neo4j:2026-community" to 1090L)
            .map { (t, n) -> Image("sha256:$t", listOf(t), n * 1_000_000) }
        m.engine.mutablePorts.value = listOf(PublishedPort(8080, "tcp", "web", true), PublishedPort(80, "tcp", "web", false), PublishedPort(7474, "tcp", "ai-agents-neo4j-1", true))
        rule.runOnUiThread { m.show(c, images, listOf("ai-agents", "kali", "postgres"), use) }
    }

    private fun all(kind: String) {
        shot("$kind-off")
        state.value = EngineState.Starting("Starting Docker"); shot("$kind-starting")
        state.value = EngineState.Failed("Root access was refused. Allow MXD Engine in your root manager, then try again."); shot("$kind-failed")
        state.value = EngineState.Running(EngineStatus(true, "29.10.2", "5.8.1", 24_000_000_000, 33_000_000_000, 2_300_000_000, 7_860_000_000, 7200))
        rule.waitForIdle()
        rule.runOnUiThread { m.show(emptyList(), emptyList(), emptyList(), emptyMap()) }; shot("$kind-empty")
        fill(); shot("$kind-home")
        rule.onNodeWithText("AI agent workbench").performClick(); shot("$kind-home-open")
        rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("web"))
        rule.onNodeWithText("web").performClick(); shot("$kind-container")
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.runOnUiThread { m.tab = Tab.Tools }; shot("$kind-tools")
        // Real output of the engine's shell, recorded with a terminal 48 characters wide.
        val t = TerminalSession("mxd") { throw IOException("offline") }
        rule.runOnUiThread { m.terminals += t; m.tab = Tab.Terminal }; rule.waitForIdle(); Thread.sleep(300)
        synchronized(t.emulator) { t.emulator.write("\u001bc".toByteArray()); t.emulator.write(javaClass.getResource("/shell.txt")!!.readBytes()) }
        rule.runOnUiThread { t.onChange() }; shot("$kind-terminal")
        rule.runOnUiThread { m.tab = Tab.Engine }; shot("$kind-engine")
        rule.onNodeWithText("Images").performScrollTo().performClick(); shot("$kind-images")
    }
}
