package dev.mxd.engine

import dev.mxd.engine.core.*
import dev.mxd.engine.ui.*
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

    @Test fun processorUseNeedsTwoReadings() {
        val a = Usage(1_000_000, 8, mapOf("x" to (500L to 100L)))
        assertEquals(Load(500, 0f), loads(null, a)["x"])
        val b = Usage(2_000_000, 8, mapOf("x" to (600L to 2_000_100L), "new" to (1L to 9L)))
        assertEquals(mapOf("x" to Load(600, 25f), "new" to Load(1, 0f)), loads(a, b))
        // A restarted container counts from zero again.
        assertEquals(0f, loads(b, Usage(3_000_000, 8, mapOf("x" to (5L to 7L))))["x"]!!.cpu)
    }

    @Test fun projectsKeepTheirOwnColours() {
        val h = hueIndexes(listOf("kali", "postgres", "neo4j", "ai-agents", "web", "shop"))
        assertEquals(6, h.values.toSet().size)
        assertEquals(h, hueIndexes(listOf("shop", "web", "ai-agents", "neo4j", "postgres", "kali")))
        assertEquals(9, hueIndexes((1..9).map { "p$it" }).size)
    }

    @Test fun containersAreGroupedByProject() {
        fun c(name: String, state: String, project: String?) = Container(name, name, "i", state, "", project)
        val g = groups(listOf("a", "idle"), listOf(c("a-1", "running", "a"), c("a-2", "exited", "a"), c("solo", "running", null)))
        assertEquals(listOf("a", "solo", "idle"), g.map { it.key })
        assertEquals(1, g[0].running)
        assertNull(g[1].project)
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
        assertEquals(tools.map { it.id }.toSet(), dir.listFiles()!!.filter { it.isDirectory && it.name != "common" }.map { it.name }.toSet())
        for (t in tools) {
            assertEquals(t.id, RunInput.projectName(t.id))
            val own = File(dir, t.id).list()!!.toSet()
            assertEquals(t.id, own, t.files.toSet() intersect own)
            (t.files - own).forEach { assertTrue("${t.id} $it", File(dir, "common/$it").exists()) }
            val compose = File(dir, "${t.id}/compose.yaml").readText()
            // Every password the project insists on is made, and nothing is made or asked for in vain.
            val needed = Regex("""\$\{(\w+):\?""").findAll(compose).map { it.groupValues[1] }.toSet()
            assertEquals(t.id, needed, t.secrets.keys)
            t.asks.keys.forEach { assertTrue("${t.id} $it", "\${$it" in compose) }
            if (t.port > 0) assertTrue(t.id, "\"${t.port}:" in compose)
            assertTrue(t.id, "\n  ${t.shell[0]}:\n" in compose)
        }
    }

    @Test fun readsACommunityCatalog() {
        val apps = Catalog.parse(javaClass.getResource("/templates.json")!!.readText())
        // Apps that want the phone's devices, Docker itself or full rights are left out.
        assertEquals(listOf("Activepieces", "Uptime Kuma", "Vaultwarden"), apps.map { it.title })
        val v = apps.last()
        assertEquals(listOf(AppPort(80, "tcp", 8100)), v.ports)
        assertEquals(listOf("/data"), v.folders)
        val yaml = v.compose(listOf(AppPort(80, "tcp", 18100)), mapOf("ADMIN_TOKEN" to "a\"b: ${'$'}c\nx"))
        assertTrue(yaml, "- \"18100:80/tcp\"" in yaml)
        assertTrue(yaml, "\"ADMIN_TOKEN\": \"a\\\"b: ${'$'}${'$'}c\\nx\"" in yaml)
        assertTrue(yaml, yaml.endsWith("volumes:\n  data:\n"))
        val stack = apps.first()
        assertEquals("https://raw.githubusercontent.com/xneo1/portainer_templates/HEAD/Template/Stack/activepieces.yml", stack.stack)
        assertEquals("AP_KEY='abB=1'\n", stack.env(mapOf("AP_KEY" to "a'b\nB=1")))
    }

    @Test fun readsPortsAndImages() {
        assertEquals(AppPort(80, "tcp", 8080), Catalog.port("127.0.0.1:8080:80"))
        assertEquals(AppPort(53, "udp", 53), Catalog.port("53/udp"))
        assertNull(Catalog.port("8000-8010:80"))
        assertEquals(18080, Catalog.freePort(8080, setOf(8080)))
        assertNotEquals(EngineApi.PORT, Catalog.freePort(EngineApi.PORT, emptySet()))
        assertFalse(Catalog.isImage("-v /:/x"))
        val info = ImageInfo.parse("""{"linux/amd64":{"architecture":"amd64"},"linux/arm64":{"architecture":"arm64","config":{"ExposedPorts":{"80/tcp":{}},"Volumes":{"/data":{}}}}}""")
        assertEquals(ImageInfo(true, listOf(AppPort(80, "tcp", 80)), listOf("/data")), info)
        assertFalse(ImageInfo.parse("""{"architecture":"amd64","config":{}}""").phoneVersion)
        assertEquals("vaultwarden/server:latest", Catalog.hub("""{"results":[{"repo_name":"vaultwarden/server","pull_count":389245684},{"repo_name":"-x"}]}""").single().image)
    }

    @Test fun tellsWhatAComposeFileNeeds() {
        fun needs(body: String) = ComposeNeeds.read("services:\n  app:\n$body")
        val plain = needs("    image: ghcr.io/a/b:${'$'}{TAG:-1.2}\n    volumes:\n      - data:/data\n      - /etc/localtime:/etc/localtime:ro\n    # privileged: true\n")
        assertEquals(ComposeNeeds(listOf("ghcr.io/a/b:1.2"), false, false, null), plain)
        assertTrue(needs("    image: x\n    volumes:\n      - ./conf:/conf\n").needsFiles)
        assertTrue(needs("    build: .\n").run { builds && needsFiles && problem == null })
        for (bad in listOf(
            "    image: x\n    privileged: true\n", "    image: x\n    network_mode: host\n", "    image: x\n    volumes:\n      - /var/run/docker.sock:/var/run/docker.sock\n",
            "    image: x\n    devices:\n      - /dev/dri:/dev/dri\n", "    image: x\n    volumes:\n      - \"/proc:/host/proc\"\n", "    image: ${'$'}{IMAGE}\n", "    restart: always\n",
        )) assertNotNull(bad, needs(bad).problem)
        assertNotNull(ComposeNeeds.read("hello: world").problem)
        assertNotNull(needs("    image: x\n    deploy:\n      resources:\n        reservations:\n          devices:\n            - driver: nvidia\n").problem)
    }

    @Test fun changesOneSettingAndKeepsTheRest() {
        val d = "${'$'}"
        val text = "# Web\n# The name\nNAME=shop # shown\n\nexport PASS='a${d}b#c'\nURL=\"http://${d}{NAME}/\\\"x\"\nEMPTY=\nCERT=\"one\nPASS=no\"\n#OFF=1\nNAME2 = x\r\nLAST=y"
        val e = EnvFile(text)
        assertEquals(listOf("NAME", "PASS", "URL", "EMPTY", "CERT", "NAME2", "LAST"), e.entries.map { it.key })
        assertEquals(listOf("shop", "a${d}b#c", "http://${d}{NAME}/\"x", "", "one\nPASS=no", "x", "y"), e.entries.map { it.value })
        assertEquals("Web The name", e["NAME"]!!.note)
        assertEquals(listOf("URL"), e.entries.filter { it.linked }.map { it.key })
        assertEquals(text.replace("NAME=shop #", "NAME='my shop' #"), e.set("NAME", "my shop"))
        assertEquals(text.replace("NAME2 = x", "NAME2 = z"), e.set("NAME2", "z"))
        assertEquals(text, e.set("PASS", "a${d}b#c"))
        assertEquals("$text\nNEW=1\n", e.set("NEW", "1"))
        assertEquals(text.replace("EMPTY=\n", ""), e.remove("EMPTY"))
        assertEquals("$text\n", EnvFile(e.set("NEW", "1")).remove("NEW"))
        for (v in listOf("", "a b", " x ", "p${d}w", "${d}{X}", "it's", "a\\b", "say \"hi\"", "#1", "a #b", "l1\nl2", "\\n", "'\"\\${d}x", "ü€")) for (k in listOf("NAME", "PASS", "URL", "EMPTY", "NEW")) {
            val after = EnvFile(e.set(k, v))
            assertEquals("$k to $v", v, after[k]!!.value)
            assertFalse(v, after[k]!!.linked)
            assertEquals(e.entries.filter { it.key != k }.map { it.value }, after.entries.filter { it.key != k }.map { it.value })
        }
        val linked = EnvFile(e.set("URL", "https://${d}{NAME} \"a\"", linked = true))["URL"]!!
        assertEquals("https://${d}{NAME} \"a\"" to true, linked.value to linked.linked)
    }

    @Test fun findsTheSettingsAComposeFileAsksFor() {
        val d = "${'$'}"
        val file = "# ${d}{OLD}\nimage: x:${d}{TAG:-1.2}\na: ${d}PLAIN\nb: ${d}${d}NOT\nc: ${d}{TAG}\nd: ${d}{MUST:?set it}\ne: ${d}{HOME}/x\nf: ${d}{ON:+yes}\n"
        assertEquals(listOf(EnvFile.Companion.Wanted("TAG", "1.2", null), EnvFile.Companion.Wanted("PLAIN", "", null), EnvFile.Companion.Wanted("MUST", "", "set it"), EnvFile.Companion.Wanted("ON", "", null)), EnvFile.wanted(file))
        assertTrue(listOf("DB_PASSWORD", "API_KEY", "JWT_SECRET", "SALT").all(EnvFile::isSecret))
        assertFalse(listOf("KEYCLOAK_URL", "PORT", "MONKEY").any(EnvFile::isSecret))
        assertTrue(listOf(".env", "a/stack.env", ".env.local").all(EnvFile::isEnv)); assertFalse(EnvFile.isEnv("a/environment.yml"))
    }

    @Test fun takesImageNamesApart() {
        assertEquals(Triple("docker.io", "library/nginx", "latest"), Finder.split("nginx"))
        assertEquals(Triple("docker.io", "louislam/uptime-kuma", "2"), Finder.split("louislam/uptime-kuma:2"))
        assertEquals(Triple("ghcr.io", "a/b/c", "sha256:12"), Finder.split("ghcr.io/a/b/c:1@sha256:12"))
        assertEquals(Triple("localhost:5000", "x", "latest"), Finder.split("localhost:5000/x"))
        assertEquals("https://ghcr.io/token?service=ghcr.io&scope=repository%3Aa%2Fb%3Apull", Refused("Bearer realm=\"https://ghcr.io/token\",service=\"ghcr.io\"").tokenUrl("a/b"))
        assertNull(Refused("Bearer realm=\"http://x\"").tokenUrl("a"))
    }

    @Test fun refusesToolsThatLeaveTheirFolder() {
        val good = File("src/main/assets/tools/catalog.json").readText()
        assertThrows(IllegalArgumentException::class.java) { Tool.parse(good.replace("\"check.py\"", "\"../check.py\"")) }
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
