package dev.mxd.engine.core

import android.app.ActivityManager
import android.content.Context
import android.net.ConnectivityManager
import java.security.SecureRandom

/** What the user can change, plus the private token that guards the engine. */
class Settings(private val context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    val totalRamMb: Int
        get() = ActivityManager.MemoryInfo().also {
            context.getSystemService(ActivityManager::class.java).getMemoryInfo(it)
        }.let { (it.totalMem shr 20).toInt() }

    val maxCpus: Int get() = Runtime.getRuntime().availableProcessors()

    var ramMb: Int
        get() = prefs.getInt("ram", defaultRam(totalRamMb))
        set(v) = prefs.edit().putInt("ram", v).apply()

    var cpus: Int
        get() = prefs.getInt("cpus", minOf(4, maxCpus))
        set(v) = prefs.edit().putInt("cpus", v).apply()

    /** The disk file is sparse: it only takes the space that is really used. It can grow, not shrink. */
    var diskGb: Int
        get() = prefs.getInt("disk", 32)
        set(v) = prefs.edit().putInt("disk", maxOf(v, diskGb)).apply()

    /** Lets other devices on the same network open published ports. The Docker API always stays private. */
    var shareOnNetwork: Boolean
        get() = prefs.getBoolean("lan", false)
        set(v) = prefs.edit().putBoolean("lan", v).apply()

    var startOnBoot: Boolean
        get() = prefs.getBoolean("boot", false)
        set(v) = prefs.edit().putBoolean("boot", v).apply()

    val token: String
        get() = prefs.getString("token", null) ?: ByteArray(32)
            .also { SecureRandom().nextBytes(it) }
            .joinToString("") { "%02x".format(it) }
            .also { prefs.edit().putString("token", it).commit() }

    /** Android has no resolv.conf, so the VM gets the phone's current DNS servers directly. */
    fun dnsServers(): List<String> {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val v4 = cm.getLinkProperties(cm.activeNetwork)?.dnsServers.orEmpty()
            .mapNotNull { it.hostAddress }.filter { ':' !in it }
        return (v4 + listOf("1.1.1.1", "8.8.8.8")).distinct().take(3)
    }

    companion object {
        /** A quarter of the phone's memory, between 768 MB and 4 GB, in steps of 256 MB. */
        fun defaultRam(totalMb: Int) = (totalMb / 4 / 256 * 256).coerceIn(768, 4096)
    }
}
