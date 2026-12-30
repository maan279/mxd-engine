package dev.mxd.engine

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.inspector.WindowInspector
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import dev.mxd.engine.core.*
import dev.mxd.engine.ui.Load
import dev.mxd.engine.ui.ProjectEdit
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
        val volumes = listOf(
            Volume("ai-agents_neo4j", 540_000_000, true, listOf("ai-agents-neo4j-1"), true), Volume("ai-agents_postgres", 71_000_000, true, listOf("ai-agents-postgres-1"), true),
            Volume("kali_home", 12_000, true, listOf("kali-kali-1"), true), Volume("old_data", 3_400_000, true, emptyList(), false),
            Volume("11110412378ed4c4671583a8378882cccf8ea06210236a739bc5eb69c05693d2", 327_183, false, emptyList(), false),
        )
        val networks = listOf(Network("1", "ai-agents_default", "172.19.0.0/16", false), Network("2", "ai-agents_lab", "172.20.0.0/16", true), Network("3", "bridge", "172.17.0.0/16", false), Network("4", "host", null, false), Network("5", "none", null, false))
        val apps = Catalog.parse(javaClass.getResource("/templates.json")!!.readText())
        val file = "services:\n  app:\n    image: louislam/uptime-kuma:2\n    ports:\n      - 3001:3001\n"
        val kuma = RepoApp("louislam/uptime-kuma", "A fancy self-hosted monitoring tool", 96_102, "compose.yaml", file, ComposeNeeds.read(file))
        val mealie = RepoApp("mealie-recipes/mealie", "A recipe manager and meal planner with a rest API", 9_800, "compose.yaml", file, ComposeNeeds.read(file))
        rule.runOnUiThread {
            m.show(c, images, listOf("ai-agents", "kali", "postgres"), use); m.showMore(volumes, networks, apps)
            m.showFound(Found("monitor", listOf(kuma, mealie), 12, 0, false), Found("monitor", Catalog.hub("""{"results":[{"repo_name":"louislam/uptime-kuma","short_description":"A monitoring tool","pull_count":389245684}]}"""), 7, 0, false))
        }
    }

    private fun closeSheet() {
        rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.Dismiss))[0].performSemanticsAction(SemanticsActions.Dismiss)
        rule.waitForIdle()
    }

    /** Without an engine the screens report a lost connection, which would cover them. */
    private fun quiet() {
        rule.waitForIdle(); Thread.sleep(400); rule.waitForIdle()
        rule.runOnUiThread { m.message = null }
        rule.mainClock.advanceTimeBy(12_000)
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
        val compose = "services:\n  db:\n    image: postgres:18-alpine\n    environment:\n      POSTGRES_PASSWORD: ${'$'}{POSTGRES_PASSWORD}\n      TZ: ${'$'}{TZ:-UTC}\n    ports:\n      - ${'$'}{PORT:?The port to open}:5432\n"
        rule.runOnUiThread {
            m.editing = ProjectEdit("postgres").apply {
                files = listOf(ProjectFile(".env", 120), ProjectFile("compose.yaml", 661), ProjectFile("conf/postgresql.conf", 4_200)); loaded = true
                saved["compose.yaml"] = compose
                saved[".env"] = "# The password of the user postgres\nPOSTGRES_PASSWORD=first\n\n# Shown in the browser\nPOSTGRES_DB=shop\n"
                drafts[".env"] = saved[".env"]!!.replace("first", "second"); path = ".env"
            }
        }
        shot("$kind-settings")
        rule.onNodeWithText("compose.yaml").performClick(); shot("$kind-edit")
        rule.onNodeWithText("Other files").performScrollTo().performClick(); shot("$kind-files"); closeSheet()
        rule.runOnUiThread { m.editing = null }
        rule.runOnUiThread { m.browsing = true }; shot("$kind-browse")
        rule.onNodeWithText("What do you need?").performTextInput("monitor"); rule.mainClock.advanceTimeBy(1_500)
        rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("mealie")); shot("$kind-search")
        rule.onNodeWithText("mealie").performClick(); shot("$kind-repo"); closeSheet()
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }; rule.waitForIdle()
        rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Vaultwarden")); shot("$kind-store")
        rule.onNodeWithText("Vaultwarden").performClick(); shot("$kind-app")
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }; rule.waitForIdle()
        rule.runOnUiThread { m.browsing = false }
        // Real output of the engine's shell, recorded with a terminal 48 characters wide.
        val t = TerminalSession("mxd") { throw IOException("offline") }
        rule.runOnUiThread { m.terminals += t; m.tab = Tab.Terminal }; rule.waitForIdle(); Thread.sleep(300)
        synchronized(t.emulator) { t.emulator.write("\u001bc".toByteArray()); t.emulator.write(javaClass.getResource("/shell.txt")!!.readBytes()) }
        rule.runOnUiThread { t.onChange() }; shot("$kind-terminal")
        rule.onNodeWithContentDescription("Terminal settings").performClick(); shot("$kind-terminal-settings"); closeSheet()
        rule.runOnUiThread { m.tab = Tab.Engine }; shot("$kind-engine")
        rule.onNodeWithText("Images").performScrollTo().performClick(); shot("$kind-images")
        rule.onNodeWithContentDescription("Close").performClick()
        rule.onNodeWithText("Volumes").performScrollTo().performClick(); quiet(); shot("$kind-volumes")
        rule.onNodeWithContentDescription("Close").performClick()
        quiet()
        rule.onNodeWithText("Networks").performScrollTo().performClick(); quiet(); shot("$kind-networks")
    }
}
