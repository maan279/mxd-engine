package dev.mxd.engine.core

/** A file with settings, one KEY=value a line. Changing one leaves everything else in the file as it is. */
class EnvFile(private val text: String) {
    /** [note] is the comment above it. [linked] means that the value takes in other settings, like ${NAME}. */
    data class Entry(val key: String, val value: String, val note: String, val linked: Boolean, internal val line: Int, internal val from: Int, internal val to: Int)

    /** When a name is there twice, the last one counts, as in Docker. */
    val entries: List<Entry> = read().associateBy { it.key }.values.toList()

    operator fun get(key: String) = entries.firstOrNull { it.key == key }

    fun set(key: String, value: String, linked: Boolean = false): String {
        val written = write(value, linked)
        val e = this[key] ?: return text + (if (text.isEmpty() || text.endsWith("\n")) "" else "\n") + "$key=$written\n"
        return if (e.value == value && e.linked == (linked && '$' in value)) text else text.replaceRange(e.from, e.to, written)
    }

    fun remove(key: String): String {
        val e = this[key] ?: return text
        val end = text.indexOf('\n', e.to)
        return text.removeRange(e.line, if (end < 0) text.length else end + 1)
    }

    private fun read(): List<Entry> {
        val found = mutableListOf<Entry>()
        val notes = mutableListOf<String>()
        var at = 0
        while (at < text.length) {
            val end = text.indexOf('\n', at).let { if (it < 0) text.length else it }
            val line = text.substring(at, end)
            val m = start.find(line)
            if (m == null) {
                val t = line.trim()
                if (t.startsWith("#")) t.trim('#', '-', '=', '*', ' ').takeIf { it.isNotEmpty() }?.let(notes::add) else notes.clear()
                at = end + 1
                continue
            }
            val from = at + m.value.length
            val quote = text.getOrNull(from)?.takeIf { it == '\'' || it == '"' }
            val close = quote?.let { closing(from + 1, it) } ?: -1
            if (close >= 0) {
                val raw = text.substring(from + 1, close)
                val linked = quote == '"' && link.containsMatchIn(raw)
                found += Entry(m.groupValues[1], if (quote == '"') plain(raw) else raw.replace("\\'", "'"), notes.joinToString(" "), linked, at, from, close + 1)
                at = text.indexOf('\n', close).let { if (it < 0) text.length else it + 1 }
            } else {
                val raw = text.substring(from, end).let { v -> Regex("""(^|\s)#""").find(v)?.let { v.take(it.range.first) } ?: v }.trimEnd()
                found += Entry(m.groupValues[1], raw, notes.joinToString(" "), link.containsMatchIn(raw), at, from, from + raw.length)
                at = end + 1
            }
            notes.clear()
        }
        return found
    }

    private fun closing(from: Int, quote: Char): Int {
        var i = from
        while (i < text.length) {
            if (text[i] == '\\') i++ else if (text[i] == quote) return i
            i++
        }
        return -1
    }

    companion object {
        private val start = Regex("""^\s*(?:export\s+)?([A-Za-z_][\w.-]*)[ \t]*=[ \t]*""")
        private val link = Regex("""(?<!\\)\$[{A-Za-z_]""")
        private val bare = Regex("""[\w./:@%+,=-]*""")
        private val secret = Regex("""(?i)pass|secret|token|credential|(^|_)(key|salt|pwd)($|_)""")

        fun isSecret(key: String) = secret.containsMatchIn(key)

        fun isEnv(path: String) = path.substringAfterLast('/').let { it == ".env" || it.startsWith(".env.") || it.endsWith(".env") }

        private fun plain(raw: String) = Regex("""\\(.)""", RegexOption.DOT_MATCHES_ALL).replace(raw) { m ->
            when (val c = m.groupValues[1]) { "n" -> "\n"; "r" -> "\r"; "t" -> "\t"; "\"", "\\", "$" -> c; else -> m.value }
        }

        /** Checked against Docker Compose 5.8.1: it reads each of these back as the same text. */
        private fun write(v: String, linked: Boolean) = when {
            bare.matches(v) -> v
            linked || v.any { it in "'\\\n\r" } -> {
                val t = v.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r")
                "\"" + (if (linked) t else t.replace("$", "\\$")) + "\""
            }
            else -> "'$v'"
        }

        /** A setting that a compose file asks for. [need] is its own text for when it is missing, if it can't do without. */
        data class Wanted(val key: String, val default: String, val need: String?)

        private val asked = Regex("""\$(?:\$|\{([A-Za-z_]\w*)(?:(:?[-?+])([^}]*))?\}|([A-Za-z_]\w*))""")

        fun wanted(compose: String): List<Wanted> =
            asked.findAll(compose.lines().filterNot { it.trimStart().startsWith("#") }.joinToString("\n")).mapNotNull { m ->
                val key = m.groupValues[1].ifEmpty { m.groupValues[4] }
                if (key.isEmpty() || key in setOf("HOME", "PWD", "PATH", "USER")) return@mapNotNull null
                val how = m.groupValues[2].removePrefix(":")
                Wanted(key, if (how == "-") m.groupValues[3] else "", if (how == "?") m.groupValues[3] else null)
            }.groupBy { it.key }.values.map { same -> same.firstOrNull { it.need != null } ?: same.firstOrNull { it.default.isNotEmpty() } ?: same.first() }
    }
}
