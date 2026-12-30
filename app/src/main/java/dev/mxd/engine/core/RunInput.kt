package dev.mxd.engine.core

/** What the user typed or pasted into "Run", turned into something the engine can do. */
sealed interface RunInput {
    data class Command(val argv: List<String>) : RunInput
    data class Interactive(val argv: List<String>) : RunInput
    data class Repository(val url: String, val name: String) : RunInput
    data class ComposeFile(val url: String, val name: String) : RunInput
    data class Invalid(val reason: String) : RunInput

    companion object {
        private val interactive = setOf("-it", "-ti", "-i", "-t", "--tty", "--interactive")
        private val image = Regex("""^[a-z0-9]+([._:/@-]+[A-Za-z0-9_]+)*$""")

        fun parse(text: String): RunInput {
            val t = text.trim().removePrefix("$ ").trim()
            if (t.isEmpty()) return Invalid("Type an image name, a docker command or a link")
            if (t.startsWith("http://") || t.startsWith("https://")) {
                val path = t.substringBefore('?').trimEnd('/')
                if (path.endsWith(".yml") || path.endsWith(".yaml")) {
                    // GitHub's page for a file isn't the file itself.
                    val raw = Regex("""^https://github\.com/([^/]+/[^/]+)/blob/(.+)$""").replace(path, "https://raw.githubusercontent.com/$1/$2")
                    return ComposeFile(if (raw != path) raw else t, projectName(path.split('/').dropLast(1).last()))
                }
                if (path.count { it == '/' } < 3) return Invalid("That link has no project in it")
                return Repository(path, projectName(path.substringAfterLast('/').removeSuffix(".git")))
            }
            val words = split(t) ?: return Invalid("A quote is not closed")
            if (words.size == 1 && image.matches(words[0])) {
                val name = projectName(words[0].substringBefore('@').substringAfterLast('/').substringBefore(':'))
                return Command(listOf("docker", "run", "-d", "--name", name, "--restart", "unless-stopped", "-P", words[0]))
            }
            // Something that wants a keyboard belongs in the terminal.
            if (words[0] == "docker" && words.getOrNull(1) in setOf("run", "exec", "compose") && words.any { it in interactive }) {
                return Interactive(words)
            }
            return Command(words)
        }

        fun projectName(s: String) = s.lowercase().replace(Regex("[^a-z0-9_-]+"), "-").trim('-', '_').take(40).ifEmpty { "project" }

        /** Splits like a shell does: quotes, backslashes and line continuations, but no expansion. */
        fun split(s: String): List<String>? {
            val out = mutableListOf<String>()
            val cur = StringBuilder()
            var inWord = false
            var quote: Char? = null
            var i = 0
            while (i < s.length) {
                val c = s[i]
                when {
                    c == '\\' && quote != '\'' && i + 1 < s.length -> {
                        i++
                        if (s[i] == '\r' && s.getOrNull(i + 1) == '\n') i++
                        if (s[i] != '\n') {
                            if (quote == '"' && s[i] !in "\"\\$`") cur.append('\\')
                            cur.append(s[i]); inWord = true
                        }
                    }
                    quote != null -> if (c == quote) quote = null else cur.append(c)
                    c == '"' || c == '\'' -> { quote = c; inWord = true }
                    c.isWhitespace() -> if (inWord) { out += cur.toString(); cur.clear(); inWord = false }
                    else -> { cur.append(c); inWord = true }
                }
                i++
            }
            if (quote != null) return null
            if (inWord) out += cur.toString()
            return out
        }
    }
}
