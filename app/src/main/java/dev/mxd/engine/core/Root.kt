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

    /** Starts the engine. It follows this process's input: see [askToStop]. */
    fun start(log: File): Process {
        // A new file: after an app update the old engine is still writing its last lines to the old one.
        log.delete()
        return ProcessBuilder(command("start")).redirectErrorStream(true).redirectOutput(log).start().also(::introduce)
    }

    /**
     * Takes hold of an engine that kept running while the phone closed the app. The process ends
     * when the engine does. Null when there is no such engine.
     */
    fun attach(): Process? {
        val p = ProcessBuilder(command("attach")).redirectError(File("/dev/null")).start()
        if (p.inputStream.bufferedReader().readLine() == "attached") return p.also(::introduce)
        p.destroy()
        return null
    }

    /** Says that the user wants the engine to end. Without this, it takes a closed input for a killed app. */
    fun askToStop(p: Process) {
        runCatching { p.outputStream.run { write("stop\n".toByteArray()); flush() } }
        runCatching { p.outputStream.close() }
    }

    /** With the process number, the engine can look up why Android ended the app. */
    private fun introduce(p: Process) {
        runCatching { p.outputStream.run { write("app ${android.os.Process.myPid()}\n".toByteArray()); flush() } }
    }

    /** Ends an engine that no longer answers. */
    fun forceStop() {
        runCatching { ProcessBuilder(command("stop")).start().also { it.outputStream.close() }.waitFor(60, TimeUnit.SECONDS) }
    }

    companion object {
        fun quote(s: String) = "'" + s.replace("'", "'\\''") + "'"
    }
}
