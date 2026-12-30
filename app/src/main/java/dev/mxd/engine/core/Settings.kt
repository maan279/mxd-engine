package dev.mxd.engine.core

import android.content.Context
import android.net.ConnectivityManager
import android.os.Process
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

    /** The one phone folder that containers can use as /phone. Null when sharing is off. */
    var phoneFolder: String?
        get() = prefs.getString("phoneFolder", null)
        set(v) = prefs.edit().putString("phoneFolder", v).apply()

    var phoneReadOnly: Boolean
        get() = prefs.getBoolean("phoneReadOnly", true)
        set(v) = prefs.edit().putBoolean("phoneReadOnly", v).apply()

    /** Text size of the terminal. Pinching changes it too. */
    var terminalSize: Float
        get() = prefs.getFloat("terminalSize", 8f)
        set(v) = prefs.edit().putFloat("terminalSize", v).apply()

    /** "bar", "block" or "underline". */
    var terminalCursor: String
        get() = prefs.getString("terminalCursor", null) ?: "bar"
        set(v) = prefs.edit().putString("terminalCursor", v).apply()

    var terminalBlink: Boolean
        get() = prefs.getBoolean("terminalBlink", true)
        set(v) = prefs.edit().putBoolean("terminalBlink", v).apply()

    var terminalKeys: Boolean
        get() = prefs.getBoolean("terminalKeys", true)
        set(v) = prefs.edit().putBoolean("terminalKeys", v).apply()

    var terminalAwake: Boolean
        get() = prefs.getBoolean("terminalAwake", false)
        set(v) = prefs.edit().putBoolean("terminalAwake", v).apply()

    /** Projects that came from the store, with the names people know them by. */
    var storeApps: Map<String, String>
        get() = (prefs.getString("storeApps", null) ?: "").lines().filter { '\t' in it }.associate { it.substringBefore('\t') to it.substringAfter('\t') }
        set(v) = prefs.edit().putString("storeApps", v.entries.joinToString("\n") { "${it.key}\t${it.value.replace(Regex("[\\t\\n]"), " ")}" }).apply()

    /** Links to the lists of apps that the store shows below the tested tools. */
    var catalogs: List<String>
        get() = (prefs.getString("catalogs", null) ?: Catalog.COMMUNITY).lines().filter { it.isNotBlank() }
        set(v) = prefs.edit().putString("catalogs", v.joinToString("\n")).apply()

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

/**
 * Turns what Android's folder picker returns, such as "primary:Documents/MXD", into the folder's
 * place in the phone's storage. Null for places that are not a real folder, such as a cloud drive.
 */
fun phonePath(authority: String?, documentId: String, user: Int = Process.myUid() / 100_000): String? {
    if (authority != "com.android.externalstorage.documents") return null
    val volume = documentId.substringBefore(':', "")
    val path = documentId.substringAfter(':').trim('/')
    val base = when {
        volume == "primary" -> "/mnt/user/$user/emulated/$user"
        volume == "home" -> "/mnt/user/$user/emulated/$user/Documents"
        Regex("[0-9A-F]{4}-[0-9A-F]{4}").matches(volume) -> "/mnt/user/$user/$volume"
        else -> return null
    }
    if (path.split('/').any { it == ".." || it == "." }) return null
    return if (path.isEmpty()) base else "$base/$path"
}

/** The folder as people know it, without Android's internal prefix. */
fun phoneFolderName(path: String) = path.replace(Regex("^/mnt/user/[0-9]+/(emulated/[0-9]+)?/?"), "").ifEmpty { "All of the phone's storage" }
