package dev.mxd.engine.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.mxd.engine.core.Container
import dev.mxd.engine.core.Engine
import dev.mxd.engine.core.Image
import dev.mxd.engine.core.RunInput
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A command whose output is shown while it runs. */
class Task(val title: String) {
    var output by mutableStateOf("")
    var exit by mutableStateOf<Int?>(null)
    var job: Job? = null
}

/** What the screens show. Lives as long as the app, so long downloads survive rotation. */
class Model(val engine: Engine) {
    private val scope: CoroutineScope = MainScope()
    private val api get() = engine.api
    var containers by mutableStateOf<List<Container>>(emptyList()); private set
    var images by mutableStateOf<List<Image>>(emptyList()); private set
    var projects by mutableStateOf<List<String>>(emptyList()); private set
    var loaded by mutableStateOf(false); private set
    var message by mutableStateOf<String?>(null)
    var task by mutableStateOf<Task?>(null)
    val busy = mutableStateListOf<String>()
    val terminals = mutableStateListOf<TerminalSession>()
    var terminal by mutableStateOf(0)
    var tab by mutableStateOf(Tab.Containers)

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
    }

    fun reset() {
        containers = emptyList(); images = emptyList(); projects = emptyList(); loaded = false
        terminals.forEach { it.close() }; terminals.clear(); terminal = 0
    }

    private fun act(key: String, block: () -> Unit) {
        if (key in busy) return
        busy += key
        scope.launch {
            withContext(Dispatchers.IO) { runCatching(block) }.onFailure { message = it.message }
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

    fun saveProject(name: String, text: String, start: Boolean) =
        if (start) run("Start $name", listOf("docker", "compose", "--progress", "plain", "up", "-d", "--build"), name, before = { api.writeFile(name, text) })
        else act(name) { api.writeFile(name, text) }

    suspend fun readProject(name: String) = withContext(Dispatchers.IO) { runCatching { api.readFile(name) }.getOrDefault("") }

    /** Stops the project's containers first, so nothing is left running without its file. */
    fun deleteProject(name: String) = run(
        "Delete $name", listOf("docker", "compose", "--progress", "plain", "down", "--remove-orphans"), name,
        after = { code -> if (code == 0) act(name) { api.deleteProject(name) } },
    )

    fun logs(c: Container) = openTerminal("${c.name} log", listOf("docker", "logs", "-f", "--tail", "300", c.id))
    fun shell(c: Container) = openTerminal(c.name, listOf("docker", "exec", "-it", c.id, "sh", "-c", "command -v bash >/dev/null && exec bash; exec sh"))

    fun openTerminal(title: String = "Engine", argv: List<String> = emptyList()) {
        terminals += TerminalSession(title) { api.terminal(argv) }
        terminal = terminals.lastIndex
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
