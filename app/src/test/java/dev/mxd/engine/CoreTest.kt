package dev.mxd.engine

import dev.mxd.engine.core.*
import dev.mxd.engine.ui.templateName
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class CoreTest {
    private fun argv(s: String) = (RunInput.parse(s) as RunInput.Command).argv

    @Test fun imageNamesBecomeRunCommands() {
        assertEquals(listOf("docker", "run", "-d", "--name", "nginx", "--restart", "unless-stopped", "-P", "nginx"), argv("nginx"))
        assertEquals("ghcr.io/a/b:1.2", argv(" ghcr.io/a/b:1.2 ").last())
        assertEquals("b", argv("ghcr.io/a/b:1.2")[4])
        assertEquals("app", argv("registry.local:5000/app")[4])
    }

    @Test fun pastedDockerCommands() {
        assertEquals(
            listOf("docker", "run", "-e", "A=b c", "-p", "80:80", "x"),
            argv("$ docker run \\\n  -e \"A=b c\" \\\r\n -p 80:80 x"),
        )
        assertEquals(listOf("docker", "run", "-it", "alpine"), (RunInput.parse("docker run -it alpine") as RunInput.Interactive).argv)
        assertTrue(RunInput.parse("docker run 'x") is RunInput.Invalid)
        assertTrue(RunInput.parse("") is RunInput.Invalid)
    }

    @Test fun projectNameFollowsTheTemplate() {
        assertEquals("uptime-kuma", templateName("", "Empty", "Uptime Kuma"))
        assertEquals(RunInput.projectName("Gitea"), templateName("uptime-kuma", "Uptime Kuma", "Gitea"))
        assertEquals("", templateName("uptime-kuma", "Uptime Kuma", null))
        assertEquals("mine", templateName("mine", "Uptime Kuma", "Gitea"))
    }

    @Test fun links() {
        assertEquals(RunInput.Repository("https://github.com/a/My.App", "my-app"), RunInput.parse("https://github.com/a/My.App/"))
        assertEquals(
            RunInput.ComposeFile("https://raw.githubusercontent.com/a/b/main/x/compose.yaml", "x"),
            RunInput.parse("https://github.com/a/b/blob/main/x/compose.yaml"),
        )
    }

    @Test fun runOutputSplitAnywhere() {
        val whole = "hello\n\u0000exit 12\n"
        for (cut in 0..whole.length) {
            val out = StringBuilder()
            val p = RunOutput { out.append(it) }
            p.accept(whole.take(cut)); p.accept(whole.drop(cut))
            assertEquals("hello\n", out.toString())
            assertEquals(12, p.exitCode)
        }
        assertNull(RunOutput {}.apply { accept("cut off") }.exitCode)
    }

    @Test fun rootCommandSurvivesOddPaths() {
        val r = Root(File("/data/app/~~a==/lib/arm64/libmxd.so"), File("/data/user/0/it's/engine"))
        assertEquals("exec '/data/app/~~a==/lib/arm64/libmxd.so' native start '/data/user/0/it'\\''s/engine'", r.command("start").last())
    }

    @Test fun stopReasonPrefersTheRealCause() {
        assertEquals("The engine stopped: no disk", EngineService.stopReason("mxd: a\nFATAL no disk\nmxd: later\n", 1))
        assertEquals("The engine stopped: last", EngineService.stopReason("a\nlast\n\n", 1))
        assertEquals("The engine stopped (code 7)", EngineService.stopReason("", 7))
    }

    @Test fun pickedFolderBecomesAPath() {
        val a = "com.android.externalstorage.documents"
        assertEquals("/mnt/user/0/emulated/0/Documents/My files", phonePath(a, "primary:Documents/My files", 0))
        assertEquals("/mnt/user/10/emulated/10/MXD", phonePath(a, "primary:MXD", 10))
        assertEquals("/mnt/user/0/1A2B-3C4D/Music", phonePath(a, "1A2B-3C4D:Music", 0))
        assertNull(phonePath(a, "primary:a/../..", 0))
        assertNull(phonePath("com.google.android.apps.docs.storage", "primary:MXD", 0))
        assertEquals("Documents/My files", phoneFolderName("/mnt/user/0/emulated/0/Documents/My files"))
        assertEquals("1A2B-3C4D/Music", phoneFolderName("/mnt/user/0/1A2B-3C4D/Music"))
    }

    @Test fun everyToolIsComplete() {
        val dir = File("src/main/assets/tools")
        val tools = Tool.parse(File(dir, "catalog.json").readText())
        assertEquals(tools.size, tools.map { it.id }.toSet().size)
        assertEquals(tools.map { it.id }.toSet(), dir.listFiles()!!.filter { it.isDirectory }.map { it.name }.toSet())
        for (t in tools) {
            assertEquals(t.id, RunInput.projectName(t.id))
            assertEquals(t.id, t.files.toSet(), File(dir, t.id).list()!!.toSet())
            val compose = File(dir, "${t.id}/compose.yaml").readText()
            // Every password the project insists on is made, and nothing is made or asked for in vain.
            val needed = Regex("""\$\{(\w+):\?""").findAll(compose).map { it.groupValues[1] }.toSet()
            assertEquals(t.id, needed, t.secrets.keys)
            t.asks.keys.forEach { assertTrue("${t.id} $it", "\${$it" in compose) }
            if (t.port > 0) assertTrue(t.id, "\"${t.port}:" in compose)
            if (t.shell.isNotEmpty()) assertTrue(t.id, "\n  ${t.shell[0]}:\n" in compose)
        }
    }

    @Test fun toolSettingsStayOnTheirLine() {
        val t = Tool("a", "A", "", "", "", 0, emptyList(), emptyList(), mapOf("KEY" to "sk-"), mapOf("ASK" to "?"))
        assertEquals("KEY=sk-xx\nASK='abKEY=1'\n", t.env(mapOf("ASK" to " a'b\nKEY=1 ")) { "x".repeat(it / 6) })
        assertEquals(24, Tool.randomHex(12).length)
    }

    @Test fun imageFileAnswers() {
        val r = LoadResult()
        r.line("""{"stream":"Loaded image: nginx:alpine\n"}""")
        r.line("not json")
        assertEquals(listOf("nginx:alpine"), r.loaded)
        assertNull(r.error)
        r.line("""{"errorDetail":{"message":"bad"},"error":"bad"}""")
        assertEquals("bad", r.error)
    }
}
