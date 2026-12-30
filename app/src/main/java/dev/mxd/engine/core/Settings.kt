package dev.mxd.engine.core

import android.content.Context
import android.net.ConnectivityManager
import java.security.SecureRandom

/** What the user can change, plus the private token that guards the engine. */
class Settings(private val context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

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

    /** The phone's current DNS servers. Android has no resolv.conf, so the engine is told about them. */
    fun dnsServers(): List<String> {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val v4 = cm.getLinkProperties(cm.activeNetwork)?.dnsServers.orEmpty()
            .mapNotNull { it.hostAddress }.filter { ':' !in it }
        return v4.ifEmpty { listOf("1.1.1.1") }.take(3)
    }
}
