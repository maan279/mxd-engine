package dev.mxd.engine.core

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** A value an app from a catalog wants, such as a time zone or a password. */
data class AppSetting(val name: String, val label: String, val value: String, val hidden: Boolean = false)

/** A port inside the container, and the one the catalog suggests on the phone. */
data class AppPort(val inside: Int, val proto: String, val phone: Int)

/**
 * An app from an online catalog or Docker Hub. Nobody tested these on a phone.
 * Either [image] is set, or [stack] is the address of a compose file.
 */
data class StoreApp(
    val title: String, val about: String, val categories: List<String>, val note: String = "",
    val image: String? = null, val stack: String? = null, val ports: List<AppPort> = emptyList(),
    val folders: List<String> = emptyList(), val settings: List<AppSetting> = emptyList(), val command: List<String> = emptyList(),
    /** Downloads of its image. Sorts the well-known ones to the top. */
    val pulls: Long = 0,
) {
    val id = RunInput.projectName(title)

    /** The project file. Data goes into volumes, never into folders of the phone. */
    fun compose(ports: List<AppPort>, answers: Map<String, String>): String = buildString {
        append("# ${title.oneLine()}\nservices:\n  app:\n    image: ${quote(image!!)}\n    restart: unless-stopped\n")
        if (command.isNotEmpty()) append("    command: [${command.joinToString(", ") { quote(it) }}]\n")
        if (ports.isNotEmpty()) append("    ports:\n")
        ports.forEach { append("      - \"${it.phone}:${it.inside}/${it.proto}\"\n") }
        val set = settings.map { it.name to (answers[it.name] ?: it.value) }.filter { it.second.isNotEmpty() }
        if (set.isNotEmpty()) append("    environment:\n")
        set.forEach { (k, v) -> append("      ${quote(k)}: ${quote(v)}\n") }
        if (folders.isNotEmpty()) append("    volumes:\n")
        folders.forEachIndexed { i, f -> append("      - ${quote("${volume(i)}:$f")}\n") }
        if (folders.isNotEmpty()) append("volumes:\n")
        folders.indices.forEach { append("  ${volume(it)}:\n") }
    }

    /** Settings for a compose file, which looks them up by name. */
    fun env(answers: Map<String, String>) = settings.joinToString("") { s ->
        "${s.name}='${(answers[s.name] ?: s.value).oneLine().replace("'", "")}'\n"
    }

    private fun volume(i: Int) = if (i == 0) "data" else "data-${i + 1}"
    private fun String.oneLine() = filter { it >= ' ' && it != '\u007f' }

    /** JSON text is valid in YAML. Compose would replace anything after a single dollar sign. */
    private fun quote(s: String) = JSONObject.quote(s.replace("$", "$$"))
}

/** What Docker knows about an image before it is downloaded. */
data class ImageInfo(val phoneVersion: Boolean, val ports: List<AppPort>, val folders: List<String>) {
    companion object {
        /** Reads the output of "docker buildx imagetools inspect": one image, or one for each kind of processor. */
        fun parse(json: String): ImageInfo {
            val o = JSONObject(json)
            val all = if (o.has("architecture")) listOf(o) else o.keys().asSequence().mapNotNull { o.optJSONObject(it) }.toList()
            val arm = all.firstOrNull { it.optString("architecture") == "arm64" }
            val config = (arm ?: all.firstOrNull())?.optJSONObject("config")
            return ImageInfo(
                arm != null,
                config?.optJSONObject("ExposedPorts")?.keys()?.asSequence()?.mapNotNull(Catalog::port)?.sortedBy { it.inside }?.toList().orEmpty().take(8),
                config?.optJSONObject("Volumes")?.keys()?.asSequence()?.sorted()?.toList().orEmpty(),
            )
        }
    }
}

object Catalog {
    /**
     * Apps collected by the community, in the format of Portainer's templates. GitHub checks every week
     * which of them the engine can run: scripts/check-catalog.py.
     */
    const val COMMUNITY = "https://raw.githubusercontent.com/maan279/mxd-engine/main/catalog/apps.json"

    /** The tools that were tested on a phone. New ones appear in the app without an update. */
    const val TOOLS = "https://raw.githubusercontent.com/maan279/mxd-engine/main/app/src/main/assets/tools"

    private val imageName = Regex("""[a-z0-9][A-Za-z0-9._:/@-]*""")
    private val settingName = Regex("""[A-Za-z_][A-Za-z0-9_.-]*""")
    fun isImage(s: String) = imageName.matches(s)

    fun parse(json: String): List<StoreApp> {
        val list = if (json.trimStart().startsWith("[")) JSONArray(json) else JSONObject(json).getJSONArray("templates")
        return List(list.length()) { i -> list.optJSONObject(i)?.let(::app) }.filterNotNull().distinctBy { it.id to (it.image ?: it.stack) }
            .sortedWith(compareBy({ -it.pulls }, { it.title.lowercase() }))
    }

    /** Null when the entry can't work here: it needs parts of the phone that containers never get. */
    private fun app(o: JSONObject): StoreApp? {
        val title = o.optString("title").trim().ifEmpty { return null }
        val about = plain(o.optString("description"))
        val categories = o.optJSONArray("categories").texts()
        val settings = o.optJSONArray("env").objects().mapNotNull(::setting)
        val repo = o.optJSONObject("repository")
        if (repo != null) {
            val m = Regex("""https://github\.com/([\w.-]+)/([\w.-]+?)(\.git)?/?""").matchEntire(repo.optString("url")) ?: return null
            val file = repo.optString("stackfile").trimStart('/')
            if (file.isEmpty() || ".." in file) return null
            val address = "https://raw.githubusercontent.com/${m.groupValues[1]}/${m.groupValues[2]}/HEAD/" + file.split('/').joinToString("/", transform = EngineApi::enc)
            return StoreApp(title, about, categories, plain(o.optString("note")), stack = address, settings = settings, pulls = o.optLong("pulls"))
        }
        val image = o.optString("image").trim()
        val network = o.optString("network")
        val binds = o.optJSONArray("volumes").objects()
        if (!isImage(image) || o.optBoolean("privileged") || network == "host" || binds.any { b -> reserved.any { b.optString("bind").trim().startsWith(it) } }) return null
        return StoreApp(
            title, about, categories, plain(o.optString("note")), image,
            ports = o.optJSONArray("ports").texts().mapNotNull(::port).distinctBy { it.inside to it.proto },
            folders = binds.filter { !it.optString("bind").trim().startsWith("/etc/") }.map { it.optString("container").substringBefore(':').trim() }
                .filter { it.startsWith("/") && !file.containsMatchIn(it) }.distinct(),
            settings = settings,
            command = o.optString("command").trim().takeIf { it.isNotEmpty() }?.let(RunInput::split).orEmpty(), pulls = o.optLong("pulls"),
        )
    }

    private val reserved = listOf("/var/run", "/run", "/proc", "/sys", "/dev", "/lib")
    private val file = Regex("""\.(conf|cfg|ini|json|ya?ml|toml|env|sock|db)$""")

    private fun setting(o: JSONObject): AppSetting? {
        val name = o.optString("name").takeIf(settingName::matches) ?: return null
        val choice = o.optJSONArray("select").objects().let { s -> s.firstOrNull { it.optBoolean("default") } ?: s.firstOrNull() }
        val value = choice?.optString("value") ?: o.optString("default").ifEmpty { o.optString("set") }
        return AppSetting(name, o.optString("label").trim().ifEmpty { name }, value, o.optBoolean("preset"))
    }

    /** Understands "80", "80/tcp", "8080:80/tcp" and "127.0.0.1:8080:80". */
    fun port(s: String): AppPort? {
        val proto = s.substringAfter('/', "tcp").lowercase()
        val parts = s.substringBefore('/').split(':')
        val inside = parts.last().toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        // Ranges and placeholders are skipped rather than guessed.
        val phone = if (parts.size == 1) inside else parts[parts.size - 2].toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
        return if (proto == "tcp" || proto == "udp") AppPort(inside, proto, phone) else null
    }

    /** The suggested port, or one like it when something else has it already. */
    fun freePort(wanted: Int, taken: Set<Int>): Int =
        generateSequence(wanted) { if (it + 10_000 <= 65_535) it + 10_000 else it % 10_000 + 1_025 }.take(200).firstOrNull { it !in taken && it != EngineApi.PORT } ?: wanted

    fun hub(json: String): List<StoreApp> = JSONObject(json).optJSONArray("results").objects().mapNotNull { o ->
        val name = o.optString("repo_name").takeIf(::isImage) ?: return@mapNotNull null
        StoreApp(name, plain(o.optString("short_description")), emptyList(), downloads(o.optLong("pull_count")), "$name:latest")
    }

    private fun downloads(n: Long) = when {
        n >= 1_000_000_000 -> "${n / 1_000_000_000} billion downloads"
        n >= 1_000_000 -> "${n / 1_000_000} million downloads"
        n >= 1_000 -> "${n / 1_000} thousand downloads"
        else -> "$n downloads"
    }

    private fun plain(s: String) = s.replace(Regex("<[^>]*>"), " ").replace(Regex("\\s+"), " ").trim()
    private fun JSONArray?.objects() = if (this == null) emptyList() else List(length()) { optJSONObject(it) }.filterNotNull()
    private fun JSONArray?.texts() = if (this == null) emptyList() else List(length()) { optString(it).trim() }.filter { it.isNotEmpty() }
}

/** Reads small text files from the internet and keeps a copy, so the store also opens without a connection. */
class Online(private val cache: File) {
    private fun open(url: String): HttpURLConnection {
        if (!url.startsWith("https://")) throw IOException("Only links that start with https:// work")
        return (URL(url).openConnection() as HttpURLConnection).apply { connectTimeout = 15_000; readTimeout = 30_000 }
    }

    /** Null when there is nothing at that address. */
    fun find(url: String): String? = try { get(url) } catch (_: java.io.FileNotFoundException) { null }

    /** Reads every answer to its end, so the connection can be used again. That makes many small requests much faster. */
    fun get(url: String, accept: String? = null, token: String? = null): String {
        val c = open(url)
        if (accept != null) c.setRequestProperty("Accept", accept)
        if (token != null) c.setRequestProperty("Authorization", "Bearer $token")
        var clean = false
        try {
            if (c.responseCode >= 400) {
                c.errorStream?.use { it.readBytes() }
                clean = true
            }
            if (c.responseCode == 404) throw java.io.FileNotFoundException("${URL(url).host} doesn't have it")
            if (c.responseCode == 401) throw Refused(c.getHeaderField("WWW-Authenticate").orEmpty())
            if (c.responseCode in setOf(403, 429)) throw IOException("${URL(url).host} only allows a few searches a minute. Wait a moment, then try again.")
            if (c.responseCode != 200) throw IOException("${URL(url).host} answered ${c.responseCode}")
            val out = java.io.ByteArrayOutputStream()
            c.inputStream.use { s ->
                val buf = ByteArray(1 shl 16)
                while (true) {
                    val n = s.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > MAX) throw IOException("That file is too big for a catalog")
                }
            }
            clean = true
            return out.toString("UTF-8")
        } finally { if (!clean) c.disconnect() }
    }

    private fun kept(url: String) = File(cache, "catalog-" + Integer.toHexString(url.hashCode()) + ".json")
    fun saved(url: String): String? = runCatching { kept(url).readText() }.getOrNull()
    fun isFresh(url: String) = System.currentTimeMillis() - kept(url).lastModified() in 0..DAY
    fun save(url: String, text: String) {
        val part = File(cache, kept(url).name + ".part")
        part.writeText(text)
        part.renameTo(kept(url))
    }

    companion object {
        private const val MAX = 12 shl 20
        private const val DAY = 24 * 3_600_000L
    }
}
