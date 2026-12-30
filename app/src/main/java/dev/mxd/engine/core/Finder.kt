package dev.mxd.engine.core

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/** What a compose file needs, as far as its text tells. [problem] says why the engine can't run it. */
data class ComposeNeeds(val images: List<String>, val builds: Boolean, val needsFiles: Boolean, val problem: String?) {
    companion object {
        private val blockers = listOf(
            Regex("""docker\.sock""") to "It wants to control Docker itself",
            Regex("""(?m)^\s*privileged:\s*["']?true""") to "It wants full rights over the phone",
            Regex("""(?m)^\s*network_mode:\s*["']?host""") to "It wants the phone's own network",
            Regex("""(?m)^\s*(pid|ipc):\s*["']?host""") to "It wants to see the phone's own programs",
            Regex("""(?mi)^\s*(?:-\s*)?(driver|runtime):\s*["']?nvidia""") to "It needs an Nvidia graphics card",
            Regex("""(?m)^\s*devices:\s*(\[\s*["']?/|$)(?!\s*-\s*(driver|capabilities))""") to "It wants the phone's hardware",
            Regex("""(?m)^\s*-\s*["']?/(dev|sys|proc|lib|run|boot)(/|:)""") to "It wants the phone's system folders",
        )
        private val image = Regex("""(?m)^\s*(?:-\s*)?image:\s*["']?([^"'\s#]+)""")
        private val variable = Regex("""\$\{\w+(?::?-([^}]*))?[^}]*\}|\$\w+""")

        fun read(text: String): ComposeNeeds {
            val t = text.lines().filterNot { it.trimStart().startsWith("#") }.joinToString("\n")
            val images = image.findAll(t).map { m -> variable.replace(m.groupValues[1]) { v -> v.groupValues[1].ifEmpty { "\u0000" } } }.distinct().toList()
            val builds = Regex("""(?m)^\s+build:""").containsMatchIn(t)
            val problem = when {
                !Regex("""(?m)^services:""").containsMatchIn(t) -> "It isn't a compose file"
                images.isEmpty() && !builds -> "It names no image"
                else -> blockers.firstOrNull { it.first.containsMatchIn(t) }?.second
                    ?: "Its image depends on a setting".takeIf { images.any { "\u0000" in it } }
            }
            // Without these, the compose file alone is enough and the rest of the project isn't downloaded.
            val files = builds || Regex("""(?m)env_file|^\s*file:|["'\s]\.{1,2}/""").containsMatchIn(t)
            return ComposeNeeds(images, builds, files, problem)
        }
    }
}

/** A project on GitHub that was checked: it has a compose file, and the engine can run what is in it. */
data class RepoApp(val repo: String, val about: String, val stars: Int, val file: String, val text: String, val needs: ComposeNeeds) {
    val name get() = repo.substringAfter('/')
    val id = RunInput.projectName(name)
}

/** The outcome of a search. [left] counts what was found but can't run here. */
data class Found<T>(val query: String, val items: List<T> = emptyList(), val left: Int = 0, val waiting: Int = 0, val searching: Boolean = true, val error: String? = null)

/** Looks at projects and images on the internet to find out whether the engine can run them. */
class Finder(private val online: Online) {
    data class Repo(val name: String, val about: String, val stars: Int)

    fun repos(query: String, page: Int = 1): List<Repo> {
        val q = if (query.isBlank()) "topic:self-hosted topic:docker archived:false" else "$query in:name,description,topics archived:false"
        val sort = if (query.isBlank()) "&sort=stars" else ""
        return parseRepos(online.get("https://api.github.com/search/repositories?per_page=30&page=$page$sort&q=" + EngineApi.enc(q)))
    }

    /** Null when the project has nothing the engine can start. */
    fun check(r: Repo): RepoApp? {
        val file = NAMES.firstOrNull { online.exists("$RAW${r.name}/HEAD/$it") } ?: return null
        val text = online.get("$RAW${r.name}/HEAD/$file")
        val needs = ComposeNeeds.read(text)
        if (needs.problem != null || needs.images.size > 12) return null
        // An image that the project builds itself has a name, but is on no server.
        val made = needs.images.map { forPhones(it) }
        if (if (needs.builds) made.any { it == false } else made.any { it != true }) return null
        return RepoApp(r.name, r.about, r.stars, file, text, needs)
    }

    private val known = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    /** Whether an image has a version for phones' processors. Null when that can't be found out. */
    fun forPhones(image: String): Boolean? = known[image] ?: runCatching {
        val (host, name, ref) = split(image)
        // Docker Hub's website answers without counting it as a download.
        if (host == HUB) architectures(online.get("https://hub.docker.com/v2/repositories/$name/tags/$ref")) else ask(host, name, ref)
    }.getOrNull()?.contains("arm64")?.also { known[image] = it }

    private fun architectures(json: String): Set<String> = JSONObject(json).getJSONArray("images").let { a -> List(a.length()) { a.getJSONObject(it).optString("architecture") }.toSet() }

    private fun ask(host: String, name: String, ref: String): Set<String> {
        val base = "https://$host/v2/$name"
        var token: String? = null
        val text = try {
            online.get("$base/manifests/$ref", MANIFESTS)
        } catch (e: Refused) {
            token = online.get(e.tokenUrl(name) ?: throw e).let { JSONObject(it) }.run { optString("token").ifEmpty { getString("access_token") } }
            online.get("$base/manifests/$ref", MANIFESTS, token)
        }
        val m = JSONObject(text)
        val list = m.optJSONArray("manifests") ?: return setOf(
            JSONObject(online.get("$base/blobs/${m.getJSONObject("config").getString("digest")}", null, token)).optString("architecture"),
        )
        return List(list.length()) { list.getJSONObject(it).optJSONObject("platform")?.optString("architecture").orEmpty() }.toSet()
    }

    companion object {
        const val RAW = "https://raw.githubusercontent.com/"
        private const val HUB = "docker.io"
        private val NAMES = listOf("compose.yaml", "docker-compose.yml", "compose.yml", "docker-compose.yaml")
        private const val MANIFESTS = "application/vnd.oci.image.index.v1+json, application/vnd.docker.distribution.manifest.list.v2+json, " +
            "application/vnd.oci.image.manifest.v1+json, application/vnd.docker.distribution.manifest.v2+json"

        internal fun parseRepos(json: String): List<Repo> = (JSONObject(json).optJSONArray("items") ?: JSONArray()).let { a ->
            List(a.length()) { a.getJSONObject(it) }.filter { Regex("""[\w.-]+/[\w.-]+""").matches(it.optString("full_name")) }
                .map { Repo(it.getString("full_name"), if (it.isNull("description")) "" else it.optString("description"), it.optInt("stargazers_count")) }
        }

        /** Server, name and version of an image, with everything Docker lets people leave out. */
        internal fun split(image: String): Triple<String, String, String> {
            val first = image.substringBefore('/', "")
            val named = '.' in first || ':' in first || first == "localhost"
            val host = if (named && first != "index.docker.io") first else HUB
            val rest = if (named) image.substringAfter('/') else image
            val name = rest.substringBefore('@').substringBefore(':')
            val ref = rest.substringAfter('@', "").ifEmpty { rest.substringAfter(':', "").ifEmpty { "latest" } }
            return Triple(host, if (host == HUB && '/' !in name) "library/$name" else name, ref)
        }
    }
}

/** A registry that wants a token first, which it also gives to visitors without an account. */
class Refused(private val challenge: String) : IOException("It is private") {
    fun tokenUrl(name: String): String? {
        val parts = Regex("""(\w+)="([^"]*)"""").findAll(challenge).associate { it.groupValues[1] to it.groupValues[2] }
        val realm = parts["realm"]?.takeIf { it.startsWith("https://") } ?: return null
        return "$realm?service=${EngineApi.enc(parts["service"].orEmpty())}&scope=${EngineApi.enc("repository:$name:pull")}"
    }
}
