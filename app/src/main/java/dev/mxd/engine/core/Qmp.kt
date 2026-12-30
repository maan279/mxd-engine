package dev.mxd.engine.core

import android.net.LocalSocket
import android.net.LocalSocketAddress
import org.json.JSONObject
import java.io.BufferedReader
import java.io.Closeable
import java.io.File
import java.io.IOException

/** QEMU's control socket. Used for port forwards while the VM runs. */
class Qmp(path: File) : Closeable {
    private val socket = LocalSocket().apply {
        connect(LocalSocketAddress(path.path, LocalSocketAddress.Namespace.FILESYSTEM))
        soTimeout = 10_000
    }
    private val reader: BufferedReader = socket.inputStream.bufferedReader()

    init {
        reader.readLine()
        execute("qmp_capabilities")
    }

    @Synchronized
    fun execute(command: String, args: JSONObject? = null): Any? {
        val request = JSONObject().put("execute", command)
        if (args != null) request.put("arguments", args)
        socket.outputStream.write((request.toString() + "\n").toByteArray())
        while (true) {
            val reply = JSONObject(reader.readLine() ?: throw IOException("QEMU closed its control socket"))
            if (reply.has("return")) return reply.get("return")
            if (reply.has("error")) throw IOException(reply.getJSONObject("error").optString("desc"))
        }
    }

    /** Returns QEMU's message, which is empty when it worked. */
    fun monitor(line: String): String =
        execute("human-monitor-command", JSONObject().put("command-line", line)).toString().trim()

    override fun close() = socket.close()
}
