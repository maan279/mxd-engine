package dev.mxd.engine

import dev.mxd.engine.core.*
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

    @Test fun ports() {
        val ports = listOf(PublishedPort(80, "tcp", "a"), PublishedPort(10080, "tcp", "b"), PublishedPort(53, "udp", "c"), PublishedPort(23750, "tcp", "d"))
        val w = PortPlan.wanted(ports, false)
        // 10080 belongs to b, the API port is never given away.
        assertEquals(setOf(10080 to 10080, 10053 to 53), w.map { it.phonePort to it.guestPort }.toSet())
        assertTrue(w.all { it.bind == "127.0.0.1" })
        val (remove, add) = PortPlan.changes(w, PortPlan.wanted(ports, true))
        assertEquals(2, remove.size); assertEquals(2, add.size)
        assertEquals("hostfwd_add n0 udp:127.0.0.1:10053-10.0.2.15:53", w.first { it.proto == "udp" }.add)
    }

    @Test fun qemuDiskOrderMatchesTheGuest() {
        val c = QemuCommand.build(File("/q"), File("/d"), 1024, 4, kvm = false)
        assertEquals(listOf("sys", "data", "cfg"), c.filter { it.startsWith("virtio-blk-pci") }.map { it.substringAfter("drive=") })
        assertTrue(c.contains("user,id=n0,hostfwd=tcp:127.0.0.1:23750-:2375"))
        assertTrue(QemuCommand.build(File("/q"), File("/d"), 1024, 4, kvm = true).contains("kvm"))
    }

    @Test fun defaultMemory() {
        assertEquals(1792, Settings.defaultRam(7680))
        assertEquals(768, Settings.defaultRam(2000))
        assertEquals(4096, Settings.defaultRam(24000))
    }
}
