package dev.mxd.engine.core

import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom

/** A tool that installs with one tap: a small project that comes with the app. Its images are downloaded. */
data class Tool(
    val id: String, val name: String, val summary: String, val size: String, val memory: String,
    val port: Int, val files: List<String>, val shell: List<String>,
    /** Passwords that are made up for each phone, with what they must start with. */
    val secrets: Map<String, String>,
    /** Values only the user has, with the text that asks for them. */
    val asks: Map<String, String>,
) {
    /** The settings file. Everything the user types is kept on one line and can't end the quotes. */
    fun env(answers: Map<String, String>, random: (Int) -> String = ::randomHex): String = buildString {
        secrets.forEach { (k, start) -> append("$k=$start${random(12)}\n") }
        asks.keys.forEach { k ->
            val v = answers[k].orEmpty().filter { it > ' ' && it != '\'' && it != '\u007f' }
            append("$k='$v'\n")
        }
    }

    companion object {
        private val safe = Regex("[A-Za-z0-9][A-Za-z0-9._-]*")

        /** The list can come from the internet, so names that could lead out of the tool's folder are refused. */
        fun parse(json: String): List<Tool> = read(json).onEach { t ->
            require(safe.matches(t.id) && t.files.all(safe::matches)) { "The tool list has a bad name in it" }
        }

        private fun read(json: String): List<Tool> = JSONArray(json).let { a ->
            List(a.length()) { i ->
                a.getJSONObject(i).run {
                    Tool(
                        getString("id"), getString("name"), getString("summary"), getString("size"), getString("memory"),
                        getInt("port"), getJSONArray("files").strings(), getJSONArray("shell").strings(),
                        getJSONObject("secrets").strings(), getJSONObject("asks").strings(),
                    )
                }
            }
        }

        private fun JSONArray.strings() = List(length()) { getString(it) }
        private fun JSONObject.strings() = keys().asSequence().associateWith { getString(it) }

        fun randomHex(bytes: Int): String =
            ByteArray(bytes).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
    }
}

/** Follows what Docker answers while it reads an image file: one JSON object per line. */
class LoadResult {
    val loaded = mutableListOf<String>()
    var error: String? = null
        private set

    fun line(text: String) {
        val o = runCatching { JSONObject(text) }.getOrNull() ?: return
        o.optString("error").ifEmpty { null }?.let { error = it }
        val said = o.optString("stream").trim()
        for (start in listOf("Loaded image: ", "Loaded image ID: ")) if (said.startsWith(start)) loaded += said.removePrefix(start)
    }
}
