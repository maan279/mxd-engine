package dev.mxd.engine.core

import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Runs the engine's starter program as root. Works with Magisk, KernelSU and APatch, which all provide su. */
class Root(private val starter: File, private val dir: File) {
    fun command(action: String) = listOf("su", "-c", "exec ${quote(starter.path)} native $action ${quote(dir.path)}")

    /** Shows the root manager's question the first time. Its answer is remembered there. */
    fun ask() {
        val p = try {
            ProcessBuilder("su", "-c", "id -u").redirectErrorStream(true).start()
        } catch (e: IOException) {
            throw IOException("This phone isn't rooted. MXD Engine needs Magisk, KernelSU or APatch.")
        }
        p.outputStream.close()
        if (!p.waitFor(60, TimeUnit.SECONDS)) {
            p.destroyForcibly()
            throw IOException("Nobody answered the root question. Start again and allow MXD Engine.")
        }
        if (p.inputStream.bufferedReader().readText().trim().lines().lastOrNull() != "0") {
            throw IOException("Root access was refused. Allow MXD Engine in your root manager's Superuser list, then start again.")
        }
    }

    /** The engine runs for as long as this process and its input stay open. */
    fun start(log: File): Process =
        ProcessBuilder(command("start")).redirectErrorStream(true).redirectOutput(log).start()

    /** Ends an engine that no longer answers. */
    fun forceStop() {
        runCatching { ProcessBuilder(command("stop")).start().also { it.outputStream.close() }.waitFor(60, TimeUnit.SECONDS) }
    }

    companion object {
        fun quote(s: String) = "'" + s.replace("'", "'\\''") + "'"
    }
}
