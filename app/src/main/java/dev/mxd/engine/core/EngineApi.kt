package dev.mxd.engine.core

import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.net.URLEncoder

data class ProjectFile(val path: String, val size: Long)

data class Container(
    val id: String, val name: String, val image: String, val state: String, val status: String, val project: String?,
    val networks: List<String> = emptyList(),
) {
    val running get() = state == "running"
}

/** [named] is false for the ones Docker makes by itself for a container. */
data class Volume(val name: String, val size: Long, val named: Boolean, val usedBy: List<String>, val running: Boolean)

data class Network(val id: String, val name: String, val subnet: String?, val internal: Boolean) {
    val builtIn get() = name in setOf("bridge", "host", "none")
}

data class Image(val id: String, val tags: List<String>, val size: Long)

data class EngineStatus(
    val ready: Boolean, val docker: String, val compose: String,
    val diskFree: Long, val diskTotal: Long, val memAvailable: Long, val memTotal: Long, val uptime: Int,
)

/** What containers have used: memory in bytes, processor time in microseconds since each one started. */
data class Usage(val time: Long, val cpus: Int, val containers: Map<String, Pair<Long, Long>>)

/** A port a container publishes. [open] is false when the phone could not open it. */
data class PublishedPort(val port: Int, val proto: String, val container: String, val open: Boolean)

/** Talks to the agent in the engine, which passes everything outside /_engine/ to Docker. */
class EngineApi(private val token: String, private val port: Int = PORT) {
    private fun open(method: String, path: String, readTimeout: Int = 30_000): HttpURLConnection =
        (URL("http://127.0.0.1:$port$path").openConnection(java.net.Proxy.NO_PROXY) as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 3_000
            this.readTimeout = readTimeout
            setRequestProperty("Authorization", "Bearer $token")
        }

    private fun HttpURLConnection.checked(): InputStream {
        if (responseCode < 400) return inputStream
        val body = errorStream?.bufferedReader()?.readText().orEmpty()
        throw IOException(runCatching { JSONObject(body).getString("message") }.getOrDefault("The engine answered $responseCode"))
    }

    fun request(method: String, path: String, body: ByteArray? = null, timeout: Int = 30_000): String {
        val c = open(method, path, timeout)
        if (body != null) {
            c.doOutput = true
            if (body.isNotEmpty()) c.setRequestProperty("Content-Type", "application/json")
            c.setFixedLengthStreamingMode(body.size)
            c.outputStream.use { it.write(body) }
        }
        return c.checked().bufferedReader().use { it.readText() }
    }

    fun status(): EngineStatus = JSONObject(request("GET", "/_engine/status", timeout = 40_000)).run {
        EngineStatus(
            optBoolean("ready"), optString("docker"), optString("compose"),
            optLong("diskFree"), optLong("diskTotal"), optLong("memAvailable"), optLong("memTotal"), optInt("uptime"),
        )
    }

    fun ports(): List<PublishedPort> = JSONArray(request("GET", "/_engine/ports")).objects().map {
        PublishedPort(it.getInt("port"), it.getString("proto"), it.getString("name"), it.optBoolean("open"))
    }

    fun usage(): Usage = JSONObject(request("GET", "/_engine/stats")).run {
        val all = getJSONObject("containers")
        Usage(getLong("time"), getInt("cpus"), all.keys().asSequence().associateWith { id ->
            all.getJSONObject(id).run { getLong("memory") to getLong("cpu") }
        })
    }

    fun containers(): List<Container> = JSONArray(request("GET", "/containers/json?all=1")).objects().map {
        Container(
            it.getString("Id"), it.getJSONArray("Names").optString(0).removePrefix("/"), it.getString("Image"),
            it.getString("State"), it.getString("Status"),
            it.optJSONObject("Labels")?.optString("com.docker.compose.project")?.ifEmpty { null },
            it.optJSONObject("NetworkSettings")?.optJSONObject("Networks")?.keys()?.asSequence()?.toList().orEmpty(),
        )
    }

    fun images(): List<Image> = JSONArray(request("GET", "/images/json")).objects().map {
        val tags = it.optJSONArray("RepoTags")
        Image(it.getString("Id"), (0 until (tags?.length() ?: 0)).map { i -> tags!!.getString(i) }, it.getLong("Size"))
    }

    fun containerAction(id: String, action: String) { request("POST", "/containers/$id/$action", ByteArray(0), 60_000) }
    fun removeContainer(id: String) { request("DELETE", "/containers/$id?force=1", timeout = 60_000) }
    fun removeImage(id: String) { request("DELETE", "/images/${enc(id)}", timeout = 120_000) }

    /** Measures every volume, which takes a while when they are big. */
    fun volumes(): List<Volume> = JSONArray(request("GET", "/_engine/volumes", timeout = 300_000)).objects().map {
        val users = it.getJSONArray("usedBy")
        Volume(it.getString("name"), it.getLong("size"), it.getBoolean("named"), List(users.length()) { i -> users.getString(i) }, it.getBoolean("running"))
    }.sortedWith(compareBy({ !it.named }, { it.name }))

    fun createVolume(name: String) { request("POST", "/volumes/create", JSONObject().put("Name", name).toString().toByteArray()) }
    fun removeVolume(name: String) { request("DELETE", "/volumes/${enc(name)}", timeout = 120_000) }

    fun backupVolume(name: String, out: java.io.OutputStream, onSaved: (Long) -> Unit) {
        open("GET", "/_engine/volumes/${enc(name)}/backup", 0).checked().use { copy(it, out, onSaved) }
    }

    fun restoreVolume(name: String, file: InputStream, onSent: (Long) -> Unit) {
        val c = open("POST", "/_engine/volumes/${enc(name)}/restore", 0)
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/gzip")
        c.setChunkedStreamingMode(1 shl 18)
        // The engine stops reading as soon as it finds a problem. Its answer says more than the broken connection.
        val sent = runCatching { c.outputStream.use { copy(file, it, onSent) } }
        runCatching { c.checked().close() }.exceptionOrNull()?.let { e -> throw e }
        sent.getOrThrow()
    }

    fun networks(): List<Network> = JSONArray(request("GET", "/networks")).objects().map {
        Network(it.getString("Id"), it.getString("Name"), it.optJSONObject("IPAM")?.optJSONArray("Config")?.optJSONObject(0)?.optString("Subnet")?.ifEmpty { null }, it.optBoolean("Internal"))
    }.sortedWith(compareBy({ it.builtIn }, { it.name }))

    fun createNetwork(name: String, internal: Boolean) {
        request("POST", "/networks/create", JSONObject().put("Name", name).put("Internal", internal).toString().toByteArray())
    }
    fun removeNetwork(id: String) { request("DELETE", "/networks/$id") }

    fun projects(): List<String> = JSONArray(request("GET", "/_engine/projects")).let { a -> List(a.length()) { a.getString(it) } }
    /** The project's files, and whether there are more than the engine lists. */
    fun files(project: String): Pair<List<ProjectFile>, Boolean> = JSONObject(request("GET", "/_engine/projects/$project/files")).run {
        getJSONArray("files").objects().map { ProjectFile(it.getString("path"), it.getLong("size")) } to getBoolean("more")
    }
    fun readFile(project: String, path: String = "compose.yaml") = request("GET", "/_engine/projects/$project/file?path=${enc(path)}")
    fun writeFile(project: String, text: String, path: String = "compose.yaml") {
        request("PUT", "/_engine/projects/$project/file?path=${enc(path)}", text.toByteArray())
    }
    fun deleteProject(project: String) { request("DELETE", "/_engine/projects/$project") }

    /** Hands an image file, as docker save makes it, to Docker. Returns what was added. */
    fun loadImages(file: InputStream, onSent: (Long) -> Unit): List<String> {
        val c = open("POST", "/images/load?quiet=1", 0)
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/x-tar")
        c.setChunkedStreamingMode(1 shl 18)
        c.outputStream.use { copy(file, it, onSent) }
        val r = LoadResult()
        c.checked().bufferedReader().useLines { lines -> lines.forEach(r::line) }
        r.error?.let { throw IOException(it) }
        return r.loaded
    }

    fun saveImage(tag: String, out: java.io.OutputStream, onSaved: (Long) -> Unit) {
        open("GET", "/images/get?names=${enc(tag)}", 0).checked().use { copy(it, out, onSaved) }
    }

    private fun copy(from: InputStream, to: java.io.OutputStream, onBytes: (Long) -> Unit) {
        val buf = ByteArray(1 shl 18)
        var total = 0L
        while (true) {
            val n = from.read(buf)
            if (n < 0) break
            to.write(buf, 0, n)
            total += n
            onBytes(total)
        }
        to.flush()
    }

    /** Runs a command in the engine, passing output on as it arrives. Returns the exit code. */
    fun run(argv: List<String>, project: String? = null, onOutput: (String) -> Unit): Int {
        val c = open("POST", "/_engine/run", 0)
        c.doOutput = true
        val body = JSONObject().put("argv", JSONArray(argv)).put("project", project ?: "")
        c.outputStream.use { it.write(body.toString().toByteArray()) }
        val parser = RunOutput(onOutput)
        c.checked().reader().use { r ->
            val buf = CharArray(4096)
            while (true) {
                val n = r.read(buf)
                if (n < 0) break
                parser.accept(String(buf, 0, n))
            }
        }
        return parser.exitCode ?: throw IOException("The connection to the engine was lost")
    }

    fun terminal(argv: List<String> = emptyList()) = TerminalLink(port, token, argv)

    private fun JSONArray.objects() = List(length()) { getJSONObject(it) }

    companion object {
        const val PORT = 23750

        fun enc(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
    }
}

/** Splits the engine's "\u0000exit N" line from the text before it, wherever the chunks break. */
class RunOutput(private val onOutput: (String) -> Unit) {
    private val end = StringBuilder()
    private var ending = false

    fun accept(chunk: String) {
        if (ending) { end.append(chunk); return }
        val i = chunk.indexOf('\u0000')
        if (i < 0) { onOutput(chunk); return }
        if (i > 0) onOutput(chunk.substring(0, i))
        ending = true
        end.append(chunk, i + 1, chunk.length)
    }

    val exitCode: Int? get() = end.toString().trim().removePrefix("exit ").toIntOrNull()
}

/** A live terminal in the engine: small frames out, raw bytes in. */
class TerminalLink(port: Int, token: String, argv: List<String>) : Closeable {
    private val socket = Socket()
    val input: InputStream

    init {
        socket.connect(InetSocketAddress("127.0.0.1", port), 3_000)
        socket.tcpNoDelay = true
        val query = argv.joinToString("&") { "arg=" + EngineApi.enc(it) }
        socket.getOutputStream().write(
            "GET /_engine/pty?$query HTTP/1.1\r\nHost: engine\r\nAuthorization: Bearer $token\r\nConnection: Upgrade\r\nUpgrade: mxd-pty\r\n\r\n".toByteArray()
        )
        input = socket.getInputStream()
        val head = StringBuilder()
        while (!head.endsWith("\r\n\r\n")) {
            val b = input.read()
            if (b < 0) throw IOException("The engine closed the terminal")
            head.append(b.toChar())
        }
        if (!head.startsWith("HTTP/1.1 101")) { socket.close(); throw IOException("The engine refused the terminal") }
    }

    fun send(data: ByteArray) = data.asList().chunked(32_000).forEach { frame(0, it.toByteArray()) }

    fun resize(cols: Int, rows: Int) =
        frame(1, byteArrayOf((cols shr 8).toByte(), cols.toByte(), (rows shr 8).toByte(), rows.toByte()))

    @Synchronized
    private fun frame(kind: Int, p: ByteArray) {
        socket.getOutputStream().write(byteArrayOf(kind.toByte(), (p.size shr 8).toByte(), p.size.toByte()) + p)
    }

    override fun close() = socket.close()
}
