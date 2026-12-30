package dev.mxd.engine.core

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/** Puts the files the engine starts from in place. */
class EngineFiles(private val context: Context, private val dir: File) {
    private val marker = File(dir, "version")
    private val bundled by lazy { context.assets.open("engine/version").bufferedReader().use { it.readText() }.trim() }

    /** False after an app update that brought a new engine. */
    fun isCurrent() = marker.exists() && marker.readText() == bundled

    /** Copies the system image out of the app, once per version. */
    fun install(onStep: (String) -> Unit) {
        dir.mkdirs()
        if (isCurrent()) return
        onStep(if (marker.exists()) "Updating the engine" else "Unpacking the engine")
        marker.delete()
        val image = File(dir, "system.img")
        val tmp = File(dir, "system.img.tmp")
        context.assets.open("engine/system.img").use { input -> tmp.outputStream().use { input.copyTo(it, 1 shl 20) } }
        if (!tmp.renameTo(image)) throw IOException("Could not save the engine's system")
        marker.writeText(bundled)
    }

    /** Creates or grows the data disk. The file is sparse, so unused space costs nothing. */
    fun prepareDisk(gb: Int) {
        RandomAccessFile(File(dir, "data.img"), "rw").use {
            val want = gb.toLong() shl 30
            if (it.length() < want) it.setLength(want)
        }
    }

    /** The engine reads this at the start, and again whenever it changes: DNS and sharing apply at once. */
    fun writeConfig(settings: Settings) {
        val text = JSONObject()
            .put("token", settings.token).put("dns", JSONArray(settings.dnsServers()))
            .put("share", settings.shareOnNetwork).put("forward", "127.0.0.1:${EngineApi.PORT}")
            .put("phone", JSONObject().put("path", settings.phoneFolder ?: "").put("readOnly", settings.phoneReadOnly))
            .put("stopWithStdin", true).toString()
        val file = File(dir, "native.json")
        if (file.exists() && file.readText() == text) return
        val tmp = File(dir, "native.json.tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(file)) throw IOException("Could not save the engine's settings")
    }
}
