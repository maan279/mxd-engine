package dev.mxd.engine.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.mxd.engine.core.AppPort
import dev.mxd.engine.core.Catalog
import dev.mxd.engine.core.Container
import dev.mxd.engine.core.Engine
import dev.mxd.engine.core.EngineApi
import dev.mxd.engine.core.EnvFile
import dev.mxd.engine.core.Finder
import dev.mxd.engine.core.Found
import dev.mxd.engine.core.Image
import dev.mxd.engine.core.ImageInfo
import dev.mxd.engine.core.Network
import dev.mxd.engine.core.Online
import dev.mxd.engine.core.ProjectFile
import dev.mxd.engine.core.RepoApp
import dev.mxd.engine.core.RunInput
import dev.mxd.engine.core.StoreApp
import dev.mxd.engine.core.Tool
import dev.mxd.engine.core.Usage
import dev.mxd.engine.core.Volume
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** A command whose output is shown while it runs. */
class Task(val title: String) {
    var output by mutableStateOf("")
    var exit by mutableStateOf<Int?>(null)
    var job: Job? = null
}

/** Memory in bytes, and the share of the whole processor in percent. */
data class Load(val memory: Long, val cpu: Float)

/** Turns two readings into a load. The first reading has nothing to compare with, so it shows no processor use. */
internal fun loads(before: Usage?, now: Usage): Map<String, Load> = now.containers.mapValues { (id, use) ->
    val span = now.time - (before?.time ?: now.time)
    val spent = before?.containers?.get(id)?.let { use.second - it.second } ?: 0
    Load(use.first, if (span > 0 && spent > 0) (100f * spent / span / now.cpus.coerceAtLeast(1)).coerceAtMost(100f) else 0f)
}

/** What the screens show. Lives as long as the app, so long downloads survive rotation. */
class Model(val engine: Engine, private val online: Online? = null, private val asset: (String) -> String = { error("no tools") }) {
    private val scope: CoroutineScope = MainScope()
    private val api get() = engine.api
    var containers by mutableStateOf<List<Container>>(emptyList()); private set
    var images by mutableStateOf<List<Image>>(emptyList()); private set
    var projects by mutableStateOf<List<String>>(emptyList()); private set
    var volumes by mutableStateOf<List<Volume>?>(null); private set
    var networks by mutableStateOf<List<Network>?>(null); private set
    var loaded by mutableStateOf(false); private set
    var usage by mutableStateOf<Map<String, Load>>(emptyMap()); private set
    private var lastUsage: Usage? = null
    var message by mutableStateOf<String?>(null)
    var task by mutableStateOf<Task?>(null)
    val busy = mutableStateListOf<String>()
    val terminals = mutableStateListOf<TerminalSession>()
    var terminal by mutableStateOf(0)
    /** The page with everything that can be installed. It covers the tabs. */
    var browsing by mutableStateOf(false)
    var tab by mutableStateOf(Tab.Home)

    suspend fun poll() {
        while (true) {
            refresh()
            delay(3000)
        }
    }

    suspend fun refresh() {
        withContext(Dispatchers.IO) { runCatching { Triple(api.containers(), api.images(), api.projects()) } }.onSuccess { (c, i, p) ->
            containers = c.sortedWith(compareBy({ !it.running }, { it.project ?: it.name }, { it.name })); images = i; projects = p; loaded = true
        }
        withContext(Dispatchers.IO) { runCatching { api.usage() } }.onSuccess { usage = loads(lastUsage, it); lastUsage = it }
    }

    /** Fills the screens without an engine, for the pictures the tests make. */
    internal fun show(c: List<Container>, i: List<Image>, p: List<String>, u: Map<String, Load>) {
        containers = c; images = i; projects = p; usage = u; loaded = true
    }

    internal fun showMore(v: List<Volume>, n: List<Network>, apps: List<StoreApp>) { volumes = v; networks = n; community = apps; storeLoaded = true }

    fun reset() {
        browsing = false
        volumes = null; networks = null; editing = null
        usage = emptyMap(); lastUsage = null
        containers = emptyList(); images = emptyList(); projects = emptyList(); loaded = false
        terminals.forEach { it.close() }; terminals.clear(); terminal = 0
    }

    private fun act(key: String, after: suspend () -> Unit = {}, block: () -> Unit) {
        if (key in busy) return
        busy += key
        scope.launch {
            withContext(Dispatchers.IO) { runCatching(block) }.onFailure { message = it.message }
            after()
            busy -= key
            refresh()
        }
    }

    fun containerAction(c: Container, action: String) = act(c.id) { api.containerAction(c.id, action) }
    fun removeContainer(c: Container) = act(c.id) { api.removeContainer(c.id) }
    fun removeImage(i: Image) = act(i.id) { api.removeImage(i.id) }

    fun run(title: String, argv: List<String>, project: String? = null, before: () -> Unit = {}, after: (Int) -> Unit = {}) {
        val t = Task(title)
        task = t
        t.job = scope.launch {
            val code = withContext(Dispatchers.IO) {
                runCatching {
                    before()
                    api.run(argv, project) { text -> scope.launch { t.output = clean(t.output + text) } }
                }.getOrElse { e -> scope.launch { t.output += "\n${e.message}\n" }; -1 }
            }
            t.exit = code
            refresh()
            after(code)
        }
    }

    /** Returns a reason when the input can't be used. */
    fun runInput(text: String): String? {
        when (val r = RunInput.parse(text)) {
            is RunInput.Invalid -> return r.reason
            is RunInput.Command -> run(r.argv.last(), r.argv)
            is RunInput.Interactive -> openTerminal(r.argv.last(), r.argv)
            is RunInput.ComposeFile -> run(
                r.name, listOf("sh", "-c", "curl -fsSL \"$1\" -o compose.yaml && docker compose --progress plain up -d", "sh", r.url),
                r.name, before = { api.writeFile(r.name, r.url + "\n", ".source") },
            )
            is RunInput.Repository -> run(
                r.name,
                listOf("sh", "-c", "git clone --depth 1 -- \"$1\" \"/data/projects/$2\" && cd \"/data/projects/$2\" && docker compose --progress plain up -d --build", "sh", r.url, r.name),
            )
        }
        return null
    }

    fun compose(project: String, title: String, vararg args: String) =
        run("$title $project", listOf("docker", "compose", "--progress", "plain") + args, project)

    /** The project that is open in the editor. */
    var editing by mutableStateOf<ProjectEdit?>(null)

    /** [drafts] are files that aren't saved yet, for a new project. [title] is its name when it comes from the store. */
    fun edit(name: String, drafts: Map<String, String> = emptyMap(), title: String? = null) {
        val e = ProjectEdit(name, drafts, title)
        editing = e
        scope.launch {
            val (files, more) = withContext(Dispatchers.IO) { runCatching { if (name in projects || drafts.isEmpty()) api.files(name) else null }.getOrNull() } ?: (emptyList<ProjectFile>() to false)
            e.files = files; e.more = more
            ProjectEdit.COMPOSE.firstOrNull { c -> files.any { it.path == c } }?.let { if (e.path == e.compose) e.path = it; e.compose = it }
            for (p in listOf(e.compose, ProjectEdit.ENV)) load(e, p)
            // Settings are what most people come for. The compose file opens when there are none.
            if (drafts.isEmpty() && e.path == e.compose && (e.saved[ProjectEdit.ENV] != null || EnvFile.wanted(e.text(e.compose).orEmpty()).isNotEmpty())) e.path = ProjectEdit.ENV
            e.loaded = true
        }
    }

    /** Opens one more file. A name that isn't there yet starts empty. */
    fun openFile(path: String) {
        val e = editing ?: return
        scope.launch { if (e.text(path) != null || load(e, path)) e.path = path }
    }

    private suspend fun load(e: ProjectEdit, path: String): Boolean {
        if (e.files.none { it.path == path }) { if (e.text(path) == null) e.drafts[path] = ""; return true }
        return withContext(Dispatchers.IO) { runCatching { api.readFile(e.name, path) } }
            .onSuccess { e.saved[path] = it }.onFailure { message = "$path: ${it.message}" }.isSuccess
    }

    fun saveEdit(start: Boolean) {
        val e = editing ?: return
        val files = e.drafts.filterKeys { it in e.changed }.toMutableMap()
        // Stacks made for Portainer read their settings from this name.
        val stack = "stack.env"
        if (stack in e.text(e.compose).orEmpty() && e.files.none { it.path == stack } && stack !in files) files[stack] = e.text(ProjectEdit.ENV).orEmpty()
        val title = e.title
        fun write() {
            files.forEach { (p, t) -> api.writeFile(e.name, t, p) }
            scope.launch {
                e.saved.putAll(files)
                // What was typed while it was being saved stays a change.
                files.forEach { (p, t) -> if (e.drafts[p] == t) e.drafts.remove(p) }
                e.files = (e.files + files.map { (p, t) -> ProjectFile(p, t.toByteArray().size.toLong()) }).associateBy { it.path }.values.sortedBy { it.path }
                if (title != null) remember(e.name, title)
            }
        }
        if (!start) return act(e.name, after = { if (files.keys.all { it in e.saved && it !in e.changed }) message = "Saved" }) { write() }
        // Docker only notices changes in the compose file and in settings. Programs read other files when they start.
        val again = files.keys.any { it != e.compose && it != ProjectEdit.ENV }
        run(
            "Start ${e.name}", listOf("docker", "compose", "--progress", "plain", "up", "-d", "--build") + if (again) listOf("--force-recreate") else emptyList(),
            e.name, before = ::write, after = { code -> if (code == 0 && editing === e && e.changed.isEmpty()) editing = null },
        )
    }

    /** Stops the project's containers first, so nothing is left running without its file. */
    fun deleteProject(name: String) = run(
        "Delete $name",
        // Compose can't clean up when its file has a mistake. The containers and networks are then found by their label.
        listOf(
            "sh", "-c",
            "if docker compose config -q; then exec docker compose --progress plain down --remove-orphans; fi; l=label=com.docker.compose.project=$" + "1; " +
                "c=$" + "(docker ps -aq --filter \"$" + "l\"); [ -z \"$" + "c\" ] || docker rm -f $" + "c || exit 1; n=$" + "(docker network ls -q --filter \"$" + "l\"); [ -z \"$" + "n\" ] || docker network rm $" + "n",
            "sh", name,
        ),
        name,
        after = { code -> if (code == 0) { act(name) { api.deleteProject(name) }; forget(name) } },
    )

    fun updateProject(name: String) = run(
        "Update $name", listOf("sh", "-c", "docker compose --progress plain pull --ignore-buildable && docker compose --progress plain up -d --build"), name,
    )

    fun projectLogs(name: String) =
        openTerminal("$name log", listOf("docker", "compose", "--project-directory", "/data/projects/$name", "logs", "-f", "--tail", "200"))

    // ---- Tools ----

    private val ownTools by lazy { Tool.parse(asset("tools/catalog.json")) }
    private var newerTools by mutableStateOf<List<Tool>?>(null)

    /** The tested tools: the list on the internet when it was read, otherwise the one in the app. */
    val tools: List<Tool> get() = newerTools ?: ownTools
    var community by mutableStateOf<List<StoreApp>>(emptyList()); private set
    var storeLoading by mutableStateOf(false); private set
    var storeError by mutableStateOf<String?>(null); private set
    private var storeLoaded = false

    /** Reads the catalogs at most once a day, unless [again] is set. Copies from last time show at once. */
    fun loadStore(again: Boolean = false) {
        val net = online ?: return
        if (storeLoading || storeLoaded && !again) return
        storeLoading = true; storeError = null
        val links = engine.settings.catalogs
        scope.launch {
            withContext(Dispatchers.IO) {
                fun show(texts: List<String?>) {
                    val tested = texts.firstOrNull()?.let { t -> runCatching { Tool.parse(t) }.getOrNull() }
                    val apps = texts.drop(1).flatMap { t -> t?.let { runCatching { Catalog.parse(it) }.getOrNull() }.orEmpty() }.distinctBy { it.id to (it.image ?: it.stack) }
                    scope.launch { if (tested != null) newerTools = tested; community = apps }
                }
                val all = listOf(Catalog.TOOLS + "/catalog.json") + links
                val texts = all.map(net::saved).toMutableList()
                show(texts)
                val problems = all.mapIndexedNotNull { i, url ->
                    if (!again && texts[i] != null && net.isFresh(url)) return@mapIndexedNotNull null
                    runCatching {
                        val t = net.get(url)
                        if (i == 0) Tool.parse(t) else Catalog.parse(t)
                        net.save(url, t); texts[i] = t
                    }.exceptionOrNull()?.let { "$url: ${it.message}" }
                }
                show(texts)
                scope.launch { storeError = problems.firstOrNull(); storeLoaded = problems.isEmpty(); storeLoading = false }
            }
        }
    }

    // ---- Searching online ----

    private val finder = online?.let(::Finder)
    var hub by mutableStateOf<Found<StoreApp>?>(null); private set
    var repos by mutableStateOf<Found<RepoApp>?>(null); private set
    private var hubJob: Job? = null
    private var repoJob: Job? = null

    /** Finds images on Docker Hub and drops those that are only made for PCs. */
    fun searchHub(text: String) {
        if (hub?.query == text && hub?.error == null) return
        hubJob?.cancel()
        hubJob = search(Found<StoreApp>(text), { hub = it }, {
            Catalog.hub(online!!.get("https://hub.docker.com/v2/search/repositories?page_size=25&query=" + EngineApi.enc(text)))
        }) { a -> a.takeIf { finder!!.forPhones(it.image!!) == true } }
    }

    /** Finds projects on GitHub that come with a compose file the engine can run. [more] looks further down the list. */
    fun searchRepos(text: String, more: Boolean = false) {
        val before = repos?.takeIf { it.query == text && it.error == null }
        if (before != null && (!more || before.searching)) return
        repoJob?.cancel()
        repoPage = if (before != null) repoPage + 1 else 1
        repoJob = search(before?.copy(searching = true) ?: Found<RepoApp>(text), { repos = it }, { finder!!.repos(text, repoPage) }) { finder!!.check(it) }
    }
    private var repoPage = 1

    /** Checks everything that was found, a few at a time, and shows what passes as soon as it is known. */
    private fun <R, T> search(start: Found<T>, show: (Found<T>) -> Unit, find: () -> List<R>, check: (R) -> T?): Job {
        var now = start
        show(now)
        return scope.launch {
            val list = withContext(Dispatchers.IO) { runCatching { if (online == null) throw IOException("offline"); find() } }.getOrElse {
                if (isActive) show(now.copy(searching = false, error = it.message ?: "The search didn't work"))
                return@launch
            }
            now = now.copy(waiting = list.size); show(now)
            val turns = Semaphore(12)
            // Shown as soon as they are known, in the order of the search.
            val passed = java.util.TreeMap<Int, T>()
            coroutineScope {
                list.forEachIndexed { i, r ->
                    launch {
                        val ok = turns.withPermit { withContext(Dispatchers.IO) { runCatching { check(r) }.getOrNull() } }
                        if (ok != null) passed[i] = ok
                        now = now.copy(items = (start.items + passed.values).distinct(), left = now.left + if (ok == null) 1 else 0, waiting = now.waiting - 1)
                        show(now)
                    }
                }
            }
            show(now.copy(searching = false))
        }
    }

    internal fun showFound(r: Found<RepoApp>, h: Found<StoreApp>) { repos = r; hub = h }

    // ---- Apps from the store ----

    /** Installed apps that aren't one of the tested tools: project name and the name to show. */
    var storeApps by mutableStateOf(engine.settings.storeApps); private set

    private fun remember(id: String, title: String) { storeApps = storeApps + (id to title); engine.settings.storeApps = storeApps }

    private fun forget(id: String) { if (id in storeApps) { storeApps = storeApps - id; engine.settings.storeApps = storeApps } }

    /** With [start] off, the project is only downloaded and its settings open. */
    fun installRepo(r: RepoApp, start: Boolean = true) {
        remember(r.id, r.name)
        // Without files to build or mount, only the top folder is downloaded.
        val clone = "git clone --depth 1 " + (if (r.needs.needsFiles) "" else "--filter=blob:none --sparse ") + "-- \"$1\" \"/data/projects/$2\""
        val settings = "[ -e .env ] || for f in .env.example .env.sample env.example; do [ -f $" + "f ] && { cp $" + "f .env; echo \"Settings copied from $" + "f\"; break; }; done"
        val then = if (start) "exec sh /usr/lib/mxd/tool-install \"$2\"" else "true"
        run(
            if (start) "Install ${r.name}" else "Download ${r.name}",
            listOf("sh", "-c", "$clone && cd \"/data/projects/$2\" && { $settings; $then; }", "sh", "https://github.com/${r.repo}", r.id),
            after = { code -> if (!start && code == 0) { task = null; edit(r.id) } },
        )
    }

    suspend fun fetch(url: String): Result<String> = withContext(Dispatchers.IO) { runCatching { (online ?: throw IOException("offline")).get(url) } }

    /** Asks the image's registry which ports and folders it uses and whether it is made for phones. */
    suspend fun imageInfo(image: String): ImageInfo? = withContext(Dispatchers.IO) {
        runCatching {
            val out = StringBuilder()
            val code = api.run(listOf("sh", "-c", "exec timeout 60 docker buildx imagetools inspect \"$1\" --format '{{json .Image}}' 2>/dev/null", "sh", image)) { out.append(it) }
            if (code == 0) ImageInfo.parse(out.toString()) else null
        }.getOrNull()
    }

    fun takenPorts(): Set<Int> = engine.ports.value.map { it.port }.toSet()

    fun installApp(a: StoreApp, name: String, ports: List<AppPort>, answers: Map<String, String>) {
        remember(name, a.title)
        run("Install ${a.title}", listOf("sh", "/usr/lib/mxd/tool-install", name), before = { api.writeFile(name, a.compose(ports, answers)) })
    }

    /** Files that come with a tested tool. An update writes them again. */
    fun toolFiles(id: String): List<String> = tools.firstOrNull { it.id == id }?.files.orEmpty()

    fun toolName(id: String): String? = runCatching { tools }.getOrNull()?.firstOrNull { it.id == id }?.name

    fun installTool(t: Tool, answers: Map<String, String>) = run("Install ${t.name}", listOf("sh", "/usr/lib/mxd/tool-install", t.id), before = {
        writeToolFiles(t)
        api.writeFile(t.id, t.env(answers), ".env")
    })

    /** Files that several tools share are in the common folder. */
    private fun writeToolFiles(t: Tool) {
        fun all(read: (String) -> String) = t.files.map { f -> f to runCatching { read("${t.id}/$f") }.getOrElse { read("common/$f") } }
        // Never a mix of old and new files: all from the internet, or all from the app.
        val files = runCatching { all { online!!.get("${Catalog.TOOLS}/$it") } }.getOrElse { e ->
            if (t in ownTools) all { asset("tools/$it") } else throw IOException("Could not download the tool's files: ${e.message}")
        }
        files.forEach { (f, text) -> api.writeFile(t.id, text, f) }
    }

    /** Puts this app's version of the tool in place and downloads newer images. Settings and data stay. */
    fun updateTool(t: Tool) = run(
        "Update ${t.name}",
        listOf("sh", "-c", "docker compose --progress plain pull --ignore-buildable && docker compose --progress plain up -d --build"), t.id,
        before = { writeToolFiles(t) },
    )

    /** Shows an installation that is still going on, or takes up one that failed. */
    fun continueInstall(t: Tool) = continueInstall(t.id, t.name)
    fun continueInstall(id: String, title: String) = run("Install $title", listOf("sh", "/usr/lib/mxd/tool-install", id))

    fun toolShell(t: Tool) {
        // Only a service name means: an ordinary shell in that container.
        if (t.shell.size == 1) containers.firstOrNull { it.project == t.id && it.running && "-${t.shell[0]}-" in it.name }?.let(::shell)
        else openToolProgram(t)
    }

    private fun openToolProgram(t: Tool) = openTerminal(t.name, listOf("docker", "compose", "--project-directory", "/data/projects/${t.id}", "exec") + t.shell)

    suspend fun toolSettings(t: Tool): String =
        withContext(Dispatchers.IO) { runCatching { api.readFile(t.id, ".env") }.getOrElse { it.message ?: "Could not read them" } }

    fun removeTool(t: Tool, data: Boolean) = run(
        "Remove ${t.name}",
        listOf("docker", "compose", "--progress", "plain", "down", "--remove-orphans", "--rmi", "all") + if (data) listOf("--volumes") else emptyList(),
        t.id, after = { code -> if (code == 0) act(t.id) { api.deleteProject(t.id) } },
    )

    // ---- Volumes and networks ----

    suspend fun loadVolumes() { withContext(Dispatchers.IO) { runCatching { api.volumes() } }.onSuccess { volumes = it }.onFailure { message = it.message } }
    suspend fun loadNetworks() { withContext(Dispatchers.IO) { runCatching { api.networks() } }.onSuccess { networks = it }.onFailure { message = it.message } }

    fun createVolume(name: String) = act("new volume", ::loadVolumes) { api.createVolume(name) }
    fun deleteVolumes(all: List<Volume>) = act(all.singleOrNull()?.name ?: "volumes", ::loadVolumes) { all.forEach { api.removeVolume(it.name) } }
    fun createNetwork(name: String, internal: Boolean) = act("new network", ::loadNetworks) { api.createNetwork(name, internal) }
    fun deleteNetwork(n: Network) = act(n.id, ::loadNetworks) { api.removeNetwork(n.id) }

    /** [discard] deletes the file when the backup didn't finish, so nobody trusts half of one. */
    fun backupVolume(name: String, open: () -> OutputStream?, discard: () -> Unit) = transfer("Back up $name", "Saved", 0) { progress ->
        try {
            (open() ?: throw IOException("Could not write the file")).use { api.backupVolume(name, it, progress) }
        } catch (e: Exception) {
            discard()
            throw IOException("The backup didn't finish, so its file was deleted. ${e.message}")
        }
        "The backup is ready. Restore puts it back, here or in another MXD Engine."
    }

    fun restoreVolume(name: String, size: Long, open: () -> InputStream?) = transfer("Restore $name", "Read", size, ::loadVolumes) { progress ->
        (open() ?: throw IOException("Could not open the file")).use { api.restoreVolume(name, it, progress) }
        "$name now holds what was in the backup."
    }

    // ---- Image files ----

    fun importImages(name: String, size: Long, open: () -> InputStream?) = transfer("Import $name", "Read", size) { progress ->
        val added = (open() ?: throw IOException("Could not open the file")).use { f ->
            runCatching { api.loadImages(f, progress) }.getOrElse {
                throw IOException("Could not import it: ${it.message}\nOnly files made with docker save, or with Save here, can be imported.")
            }
        }
        if (added.isEmpty()) "No image was found in the file" else "Added:\n" + added.joinToString("\n")
    }

    fun exportImage(tag: String, open: () -> OutputStream?) = transfer("Save $tag", "Saved", 0) { progress ->
        (open() ?: throw IOException("Could not write the file")).use { api.saveImage(tag, it, progress) }
        "The file is ready. Import adds it to this or another MXD Engine without a download."
    }

    private fun transfer(title: String, verb: String, size: Long, after: suspend () -> Unit = {}, work: ((Long) -> Unit) -> String) {
        val t = Task(title)
        task = t
        t.job = scope.launch {
            var shown = 0L
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    work { n ->
                        val now = System.currentTimeMillis()
                        if (now - shown > 500) {
                            shown = now
                            scope.launch { if (t.exit == null) t.output = "$verb ${n shr 20} MB" + if (size > 0) " of ${size shr 20} MB" else "" }
                        }
                    }
                }
            }
            t.exit = if (result.isSuccess) 0 else 1
            t.output = result.getOrElse { it.message ?: "It stopped unexpectedly" }
            after()
            refresh()
        }
    }

    fun logs(c: Container) = openTerminal("${c.name} log", listOf("docker", "logs", "-f", "--tail", "300", c.id))

    /** A shell in a container, with the same look as the engine's own terminal. Nothing in the container is changed. */
    fun shell(c: Container) = openTerminal(c.name, listOf(
        "docker", "exec", "-it", "-e", "TERM=xterm-256color", "-e", "COLORTERM=truecolor", "-e", "LANG=C.UTF-8",
        "-e", "MXD_NAME=${c.name}", "-e", "MXD_RC=" + asset("tools/common/shell.sh"), c.id, "sh", "-c", asset("tools/common/enter.sh"),
    ))

    fun openTerminal(title: String = "Engine", argv: List<String> = emptyList()) {
        terminals += TerminalSession(title) { api.terminal(argv) }
        terminal = terminals.lastIndex
        browsing = false
        tab = Tab.Terminal
    }

    fun closeTerminal(i: Int) {
        terminals.removeAt(i).close()
        terminal = terminal.coerceIn(0, maxOf(0, terminals.lastIndex))
    }

    companion object {
        /** Drops colour codes and keeps the end of long output. */
        fun clean(s: String) = s.replace(Regex("\u001b\\[[0-9;?]*[A-Za-z]"), "").takeLast(40_000)
    }
}
