package dev.mxd.engine.ui

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.DocumentsContract
import android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import dev.mxd.engine.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

enum class Tab(val label: String, val icon: ImageVector) {
    Containers("Containers", Icons.Outlined.ViewAgenda),
    Projects("Projects", Icons.Outlined.AccountTree),
    Images("Images", Icons.Outlined.Layers),
    Terminal("Terminal", Icons.Outlined.Terminal),
    Engine("Engine", Icons.Outlined.Tune),
}

@Composable
fun MainScreen(m: Model) {
    val state by m.engine.state.collectAsState()
    val running = state is EngineState.Running
    val snack = remember { SnackbarHostState() }
    LaunchedEffect(running) { if (running) m.poll() else m.reset() }
    LaunchedEffect(m.message) { m.message?.let { snack.showSnackbar(it); m.message = null } }
    Scaffold(
        snackbarHost = { SnackbarHost(snack) },
        bottomBar = {
            NavigationBar {
                Tab.entries.forEach { t ->
                    NavigationBarItem(
                        selected = m.tab == t, onClick = { m.tab = t }, icon = { Icon(t.icon, null) },
                        label = { Text(t.label, maxLines = 1, fontSize = 11.sp) },
                    )
                }
            }
        },
    ) { pad ->
        Box(Modifier.padding(pad).consumeWindowInsets(pad).imePadding().fillMaxSize()) {
            when {
                m.tab == Tab.Engine -> EngineScreen(m, state)
                !running -> StartScreen(m, state)
                else -> when (m.tab) {
                    Tab.Containers -> ContainersScreen(m)
                    Tab.Projects -> ProjectsScreen(m)
                    Tab.Images -> ImagesScreen(m)
                    else -> TerminalScreen(m)
                }
            }
        }
    }
    m.task?.let { TaskDialog(it) { m.task = null } }
}

@Composable
internal fun Title(text: String, action: @Composable RowScope.() -> Unit = {}) =
    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 20.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        action()
    }

@Composable
internal fun Muted(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)

@Composable
private fun StartScreen(m: Model, state: EngineState) = Column(
    Modifier.fillMaxSize().padding(28.dp), verticalArrangement = Arrangement.Bottom,
) {
    val heading = when (state) {
        is EngineState.Starting -> state.step
        EngineState.Stopping -> "Stopping"
        is EngineState.Failed -> "The engine didn't start"
        else -> "The engine is off"
    }
    val detail = when (state) {
        is EngineState.Starting -> "The first start takes longest. If your root manager asks, allow MXD Engine."
        EngineState.Stopping -> "Containers are shutting down cleanly."
        is EngineState.Failed -> state.message
        else -> "Start it to run containers. It keeps running until you stop it, and everything in it is kept."
    }
    Text(heading, style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.SemiBold)
    Spacer(Modifier.height(12.dp))
    Muted(detail)
    Spacer(Modifier.height(24.dp))
    when (state) {
        is EngineState.Starting -> { LinearProgressIndicator(Modifier.fillMaxWidth()); TextButton(onClick = m.engine::stop) { Text("Cancel") } }
        EngineState.Stopping -> LinearProgressIndicator(Modifier.fillMaxWidth())
        else -> Button(onClick = m.engine::start, Modifier.fillMaxWidth().height(56.dp)) { Text("Start engine") }
    }
}

// ---- Containers: a stack of painted blocks, one per container ----

@Composable
private fun ContainersScreen(m: Model) {
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    val ports by m.engine.ports.collectAsState()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item { Title("Containers") }
        item { RunBox(m) }
        if (m.loaded && m.containers.isEmpty()) item {
            Muted("Nothing here yet. Try nginx, or paste a docker run command from any project's page.", Modifier.padding(20.dp))
        }
        items(m.containers, key = { it.id }) { c ->
            ContainerBlock(m, c, open == c.id, ports.filter { it.container == c.name }) { open = if (open == c.id) null else c.id }
        }
    }
}

@Composable
private fun RunBox(m: Model) {
    var text by rememberSaveable { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    Column(Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp)) {
        OutlinedTextField(
            text, { text = it; error = null }, Modifier.fillMaxWidth(), maxLines = 6, isError = error != null,
            label = { Text("Image, docker command or link") }, textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 14.sp),
            supportingText = { Text(error ?: "Links can be a compose file or a repository that has one") },
            trailingIcon = {
                FilledIconButton(onClick = { error = m.runInput(text); if (error == null) text = "" }, enabled = text.isNotBlank()) {
                    Icon(Icons.Outlined.PlayArrow, "Run")
                }
            },
        )
    }
}

@Composable
private fun ContainerBlock(m: Model, c: Container, open: Boolean, ports: List<PublishedPort>, onClick: () -> Unit) {
    val paint = if (c.running) paintFor(c.project ?: c.name) else MaterialTheme.colorScheme.surfaceContainerHigh
    val ink = if (c.running) Color.White else MaterialTheme.colorScheme.onSurfaceVariant
    val context = LocalContext.current
    var confirm by remember { mutableStateOf(false) }
    Box(Modifier.padding(horizontal = 16.dp, vertical = 2.dp).fillMaxWidth().background(paint).clickable(onClick = onClick).animateContentSize()) {
        // The ribs of a shipping container's side wall.
        Canvas(Modifier.matchParentSize()) {
            val step = 12.dp.toPx()
            var x = 0f
            while (x < size.width) { drawRect(Color.Black.copy(alpha = 0.07f), Offset(x, 0f), Size(step / 2, size.height)); x += step }
        }
        Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(c.name, color = ink, fontWeight = FontWeight.SemiBold, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(c.status, color = ink.copy(alpha = 0.85f), fontSize = 13.sp)
                }
                ports.firstOrNull { it.proto == "tcp" && it.open }?.let { f ->
                    TextButton(onClick = { openPort(context, f.port) }) { Text("Open :${f.port}", color = ink) }
                }
                if (c.id in m.busy) CircularProgressIndicator(Modifier.size(20.dp), color = ink, strokeWidth = 2.dp)
            }
            if (open) {
                Spacer(Modifier.height(10.dp))
                Text(c.image, color = ink, fontSize = 13.sp, fontFamily = FontFamily.Monospace)
                ports.forEach {
                    val note = if (it.open) "" else ", not open because another app on the phone uses it"
                    Text("Port ${it.port} (${it.proto})$note", color = ink, fontSize = 13.sp)
                }
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 6.dp)) {
                    val colors = ButtonDefaults.textButtonColors(contentColor = ink)
                    @Composable fun act(label: String, run: () -> Unit) = TextButton(run, enabled = c.id !in m.busy, colors = colors) { Text(label) }
                    if (c.state == "paused") act("Unpause") { m.containerAction(c, "unpause") }
                    if (c.running) {
                        act("Stop") { m.containerAction(c, "stop") }
                        act("Restart") { m.containerAction(c, "restart") }
                        act("Shell") { m.shell(c) }
                    } else if (c.state != "paused") act("Start") { m.containerAction(c, "start") }
                    act("Log") { m.logs(c) }
                    act("Delete") { confirm = true }
                }
            }
        }
    }
    if (confirm) Confirm("Delete ${c.name}?", "The container and anything saved only inside it are deleted. Volumes are kept.", "Delete", { confirm = false }) { m.removeContainer(c) }
}

internal fun openPort(context: Context, port: Int) {
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("http://127.0.0.1:$port")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

@Composable
private fun Confirm(title: String, text: String, action: String, onDismiss: () -> Unit, onConfirm: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss, title = { Text(title) }, text = { Text(text) },
    confirmButton = { TextButton(onClick = { onDismiss(); onConfirm() }) { Text(action) } },
    dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
)

// ---- Projects ----

/** Names the project after its template, unless the user typed a name. "Empty" gives none. */
internal fun templateName(typed: String, previous: String, picked: String?): String =
    if (typed.isBlank() || typed == RunInput.projectName(previous)) picked?.let(RunInput::projectName).orEmpty() else typed

private val templates = listOf(
    "Empty" to "services:\n  web:\n    image: nginx:alpine\n    ports:\n      - \"8080:80\"\n    restart: unless-stopped\n",
    "Uptime Kuma" to "services:\n  kuma:\n    image: louislam/uptime-kuma:1\n    ports:\n      - \"3001:3001\"\n    volumes:\n      - data:/app/data\n    restart: unless-stopped\nvolumes:\n  data:\n",
    "n8n" to "services:\n  n8n:\n    image: n8nio/n8n\n    ports:\n      - \"5678:5678\"\n    environment:\n      N8N_SECURE_COOKIE: \"false\"\n    volumes:\n      - data:/home/node/.n8n\n    restart: unless-stopped\nvolumes:\n  data:\n",
    "Gitea" to "services:\n  gitea:\n    image: gitea/gitea:latest\n    ports:\n      - \"3000:3000\"\n      - \"2222:22\"\n    volumes:\n      - data:/data\n    restart: unless-stopped\nvolumes:\n  data:\n",
    "PostgreSQL + Adminer" to "services:\n  db:\n    image: postgres:17-alpine\n    environment:\n      POSTGRES_PASSWORD: change-me\n    volumes:\n      - data:/var/lib/postgresql/data\n    restart: unless-stopped\n  adminer:\n    image: adminer\n    ports:\n      - \"8081:8080\"\n    depends_on:\n      - db\nvolumes:\n  data:\n",
)

@Composable
private fun ProjectsScreen(m: Model) {
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var creating by remember { mutableStateOf(false) }
    var draft by rememberSaveable { mutableStateOf<String?>(null) }
    var store by rememberSaveable { mutableStateOf(false) }
    if (store) { StoreScreen(m) { store = false }; return }
    val name = editing
    if (name != null) { Editor(m, name, draft) { editing = null; draft = null }; return }
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Title("Projects") {
                OutlinedButton(onClick = { creating = true }) { Text("New") }
                Spacer(Modifier.width(8.dp))
                Button(onClick = { store = true }) { Text("Tools") }
            }
        }
        if (m.projects.isEmpty()) item { Muted("A project is a compose file and its containers. Install one from Tools, create your own, or paste a link on the Containers tab.", Modifier.padding(20.dp)) }
        items(m.projects) { p ->
            val mine = m.containers.filter { it.project == p }
            var delete by remember { mutableStateOf(false) }
            Column(Modifier.fillMaxWidth().clickable { editing = p }.padding(horizontal = 20.dp, vertical = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(10.dp, 28.dp).background(paintFor(p)))
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(p, fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
                        Muted(if (mine.isEmpty()) "Not started" else "${mine.count { it.running }} of ${mine.size} running")
                    }
                }
                Row(Modifier.horizontalScroll(rememberScrollState())) {
                    TextButton(onClick = { m.compose(p, "Start", "up", "-d", "--build") }) { Text("Start") }
                    TextButton(onClick = { m.compose(p, "Stop", "stop") }, enabled = mine.any { it.running }) { Text("Stop") }
                    TextButton(onClick = {
                        m.run("Update $p", listOf("sh", "-c", "docker compose --progress plain pull --ignore-buildable && docker compose --progress plain up -d --build"), p)
                    }) { Text("Update") }
                    TextButton(onClick = { m.openTerminal("$p log", listOf("docker", "compose", "--project-directory", "/data/projects/$p", "logs", "-f", "--tail", "200")) }, enabled = mine.isNotEmpty()) { Text("Logs") }
                    TextButton(onClick = { delete = true }) { Text("Delete") }
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            if (delete) Confirm("Delete $p?", "Its containers and project files are deleted. Named volumes are kept.", "Delete", { delete = false }) { m.deleteProject(p) }
        }
    }
    if (creating) NewProject(m.projects, { creating = false }) { n, text -> creating = false; draft = text; editing = n }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NewProject(existing: List<String>, onDismiss: () -> Unit, onCreate: (String, String) -> Unit) {
    var name by remember { mutableStateOf("") }
    var pick by remember { mutableIntStateOf(0) }
    val clean = RunInput.projectName(name)
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text("New project") },
        text = {
            Column {
                OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, supportingText = {
                    Text(if (clean in existing) "$clean already exists" else if (name.isNotBlank() && clean != name) "Saved as $clean" else "")
                })
                Text("Start from", Modifier.padding(top = 8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    templates.forEachIndexed { i, (label, _) -> FilterChip(pick == i, {
                        name = templateName(name, templates[pick].first, label.takeIf { i > 0 })
                        pick = i
                    }, { Text(label) }) }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onCreate(clean, templates[pick].second) }, enabled = name.isNotBlank() && clean !in existing) { Text("Create") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun Editor(m: Model, name: String, draft: String?, onClose: () -> Unit) {
    var text by rememberSaveable(name) { mutableStateOf(draft) }
    LaunchedEffect(name) { if (text == null) text = m.readProject(name) }
    androidx.activity.compose.BackHandler(onBack = onClose)
    Column(Modifier.fillMaxSize()) {
        Title(name) { IconButton(onClick = onClose) { Icon(Icons.Outlined.Close, "Close") } }
        OutlinedTextField(
            text ?: "", { text = it }, Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp), enabled = text != null,
            label = { Text("compose.yaml") }, textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp),
        )
        Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = { m.saveProject(name, text!!, false); onClose() }, Modifier.weight(1f), enabled = text != null) { Text("Save") }
            Button(onClick = { m.saveProject(name, text!!, true); onClose() }, Modifier.weight(1f), enabled = text != null) { Text("Save and start") }
        }
    }
}

@Composable
private fun TaskDialog(t: Task, onDismiss: () -> Unit) {
    val scroll = rememberScrollState()
    LaunchedEffect(t.output) { scroll.scrollTo(scroll.maxValue) }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(t.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column {
                when (t.exit) {
                    null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    0 -> Text("Done", color = MaterialTheme.colorScheme.secondary)
                    else -> Text("Failed with code ${t.exit}", color = MaterialTheme.colorScheme.error)
                }
                SelectionContainer(Modifier.padding(top = 12.dp).heightIn(max = 360.dp).verticalScroll(scroll)) {
                    Text(t.output.ifEmpty { "Working" }, fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 16.sp)
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(if (t.exit == null) "Continue in background" else "Close") } },
        dismissButton = { if (t.exit == null) TextButton(onClick = { t.job?.cancel(); onDismiss() }) { Text("Stop watching") } },
    )
}

// ---- Images ----

@Composable
private fun ImagesScreen(m: Model) {
    val context = LocalContext.current
    var saving by remember { mutableStateOf<String?>(null) }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val (name, size) = fileInfo(context, uri)
            m.importImages(name, size) { context.contentResolver.openInputStream(uri) }
        }
    }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/x-tar")) { uri ->
        val tag = saving
        if (uri != null && tag != null) m.exportImage(tag) { context.contentResolver.openOutputStream(uri) }
    }
    LazyColumn(Modifier.fillMaxSize()) {
        item { Title("Images") {
            TextButton(onClick = { open.launch(arrayOf("*/*")) }) { Text("Import") }
            TextButton(onClick = { m.run("Clean up", listOf("docker", "system", "prune", "-f")) }) { Text("Clean up") }
        } }
        if (m.loaded && m.images.isEmpty()) item { Muted("Images you run are kept here, so they start faster next time. Import adds one from a file that was made with docker save.", Modifier.padding(20.dp)) }
        items(m.images, key = { it.id }) { i ->
            val c = LocalContext.current
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(i.tags.firstOrNull() ?: "Untagged ${i.id.removePrefix("sha256:").take(12)}", maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                    Muted(Formatter.formatShortFileSize(c, i.size))
                }
                i.tags.firstOrNull()?.let { tag ->
                    TextButton(onClick = { saving = tag; save.launch(tag.substringAfterLast('/').replace(':', '-') + ".tar") }) { Text("Save") }
                }
                IconButton(onClick = { m.removeImage(i) }, enabled = i.id !in m.busy) { Icon(Icons.Outlined.Delete, "Delete ${i.tags.firstOrNull() ?: "image"}") }
            }
        }
    }
}

// ---- Terminal ----

@Composable
private fun TerminalScreen(m: Model) {
    LaunchedEffect(Unit) { if (m.terminals.isEmpty()) m.openTerminal() }
    val session = m.terminals.getOrNull(m.terminal) ?: return
    var ctrl by remember { mutableStateOf(false) }
    var view by remember { mutableStateOf<TerminalView?>(null) }
    Column(Modifier.fillMaxSize().background(Color(TerminalView.BG))) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
            m.terminals.forEachIndexed { i, t ->
                InputChip(
                    i == m.terminal, { m.terminal = i }, { Text(t.title, maxLines = 1) }, Modifier.padding(start = 8.dp),
                    trailingIcon = { Icon(Icons.Outlined.Close, "Close ${t.title}", Modifier.size(18.dp).clickable { m.closeTerminal(i) }) },
                )
            }
            IconButton(onClick = { m.openTerminal() }) { Icon(Icons.Outlined.Add, "New terminal", tint = Color(TerminalView.FG)) }
        }
        key(session) {
            AndroidView(
                { TerminalView(it, session).also { v -> view = v; v.onCtrlUsed = { ctrl = false } } },
                Modifier.weight(1f).fillMaxWidth().padding(horizontal = 4.dp),
            )
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
            @Composable fun k(label: String, on: Boolean = false, run: (TerminalView) -> Unit) = TextButton(
                { view?.let(run) }, contentPadding = PaddingValues(horizontal = 12.dp), modifier = Modifier.widthIn(min = 44.dp),
                colors = ButtonDefaults.textButtonColors(contentColor = Color(if (on) 0xFFE2B13C.toInt() else TerminalView.FG)),
            ) { Text(label) }
            k("Esc") { it.send("\u001b") }
            k("Tab") { it.send("\t") }
            k("Ctrl", ctrl) { it.ctrl = !it.ctrl; ctrl = it.ctrl }
            k("↑") { it.arrow('A') }; k("↓") { it.arrow('B') }; k("←") { it.arrow('D') }; k("→") { it.arrow('C') }
            k("/") { it.type("/") }; k("-") { it.type("-") }; k("|") { it.type("|") }
            k("Paste") { it.paste() }
        }
    }
}

// ---- Engine ----

@SuppressLint("BatteryLife")
@Composable
private fun EngineScreen(m: Model, state: EngineState) {
    val s = m.engine.settings
    val context = LocalContext.current
    var disk by remember { mutableFloatStateOf(s.diskGb.toFloat()) }
    var lan by remember { mutableStateOf(s.shareOnNetwork) }
    var boot by remember { mutableStateOf(s.startOnBoot) }
    var folder by remember { mutableStateOf(s.phoneFolder) }
    var readOnly by remember { mutableStateOf(s.phoneReadOnly) }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val path = phonePath(uri.authority, DocumentsContract.getTreeDocumentId(uri))
        if (path == null) m.message = "Pick a folder in the phone's own storage or on its SD card"
        else {
            // A new folder always starts read only.
            if (path != folder) { readOnly = true; s.phoneReadOnly = true }
            folder = path; s.phoneFolder = path
        }
    }
    var log by remember { mutableStateOf<String?>(null) }
    val on = state is EngineState.Running || state is EngineState.Starting
    fun copy(label: String, text: String) = context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(label, text))

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 32.dp)) {
        Title("Engine") {
            if (on) OutlinedButton(onClick = m.engine::stop) { Text("Stop engine") }
            else Button(onClick = m.engine::start, enabled = state !is EngineState.Stopping) { Text("Start engine") }
        }
        Column(Modifier.padding(horizontal = 20.dp)) {
            when (state) {
                is EngineState.Running -> {
                    val i = state.info
                    Text("Docker ${i.docker}, Compose ${i.compose}")
                    Muted("${Formatter.formatShortFileSize(context, i.memAvailable)} of ${Formatter.formatShortFileSize(context, i.memTotal)} memory free")
                    Muted("${Formatter.formatShortFileSize(context, i.diskTotal - i.diskFree)} of storage used")
                }
                is EngineState.Failed -> Text(state.message, color = MaterialTheme.colorScheme.error)
                is EngineState.Starting -> Muted(state.step)
                EngineState.Stopping -> Muted("Stopping")
                EngineState.Stopped -> Muted("Off")
            }

            Section("Storage")
            Pick("Storage limit", "${disk.roundToInt()} GB", disk, 8f..256f, 8) { disk = maxOf(it, s.diskGb.toFloat()) }
            if (disk.roundToInt() > s.diskGb) TextButton(onClick = { s.diskGb = disk.roundToInt(); m.message = "Storage limit saved" }) { Text("Raise limit to ${disk.roundToInt()} GB") }
            Muted("Storage only takes the space containers really use. The limit can be raised but not lowered." + if (on) " Changes apply after a restart of the engine." else "")

            Section("Phone folder")
            val shared = folder
            if (shared == null) {
                Muted("Containers can't see your phone's files. Pick one folder to let them use it as /phone.")
                TextButton(onClick = { pickFolder.launch(null) }) { Text("Pick a folder") }
            } else {
                Text(phoneFolderName(shared))
                Muted("Containers find it at /phone. For example: docker run -v /phone:/data nginx")
                Toggle(
                    "Read only",
                    if (readOnly) "Containers can open the files, but not change them." else "Containers can change and delete the files in this folder for good.",
                    readOnly,
                ) { readOnly = it; s.phoneReadOnly = it }
                Row {
                    TextButton(onClick = { pickFolder.launch(null) }) { Text("Pick another") }
                    TextButton(onClick = { folder = null; s.phoneFolder = null; readOnly = true; s.phoneReadOnly = true }) { Text("Stop sharing") }
                }
            }

            Section("Access")
            Toggle("Share ports on this network", "Other devices on your Wi-Fi can open your containers' ports. Anyone on that network can, so use it at home.", lan) { lan = it; s.shareOnNetwork = it }
            Toggle("Start when the phone starts", "", boot) { boot = it; s.startOnBoot = it }
            Text("Use it from Termux", Modifier.padding(top = 12.dp))
            Muted("Copies commands that connect Termux's docker tools to this engine. They contain your private key, so don't share them.")
            TextButton(onClick = { copy("Termux setup", termuxSetup(s.token)); m.message = "Copied. Paste it in Termux." }) { Text("Copy setup commands") }

            Section("Keep it running")
            val power = context.getSystemService(PowerManager::class.java)
            if (power.isIgnoringBatteryOptimizations(context.packageName)) Muted("Battery limits are off for this app.")
            else {
                Muted("Android may stop the engine to save battery.")
                TextButton(onClick = {
                    runCatching { context.startActivity(Intent(ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))) }
                }) { Text("Allow it to run in the background") }
            }

            Section("Logs")
            Row {
                TextButton(onClick = { log = m.engine.log().trim().ifEmpty { "Nothing logged yet" } }) { Text("Engine log") }
                TextButton(onClick = { m.run("Docker log", listOf("tail", "-n", "200", "/data/log/dockerd.log")) }, enabled = state is EngineState.Running) { Text("Docker log") }
            }
        }
    }
    log?.let { text ->
        AlertDialog(
            onDismissRequest = { log = null }, title = { Text("Engine log") },
            text = { SelectionContainer(Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState())) { Text(text, fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 15.sp) } },
            confirmButton = { TextButton(onClick = { copy("Engine log", text); log = null }) { Text("Copy") } },
            dismissButton = { TextButton(onClick = { log = null }) { Text("Close") } },
        )
    }
}

fun termuxSetup(token: String) = """
mkdir -p ~/.docker-mxd
printf '%s' '{"HttpHeaders":{"Authorization":"Bearer $token"}}' > ~/.docker-mxd/config.json
chmod 600 ~/.docker-mxd/config.json
export DOCKER_CONFIG=~/.docker-mxd DOCKER_HOST=tcp://127.0.0.1:${EngineApi.PORT}
docker version
""".trimStart()

@Composable
private fun Section(text: String) = Text(text, Modifier.padding(top = 28.dp, bottom = 6.dp), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)

@Composable
private fun Pick(label: String, value: String, v: Float, range: ClosedFloatingPointRange<Float>, step: Int, onChange: (Float) -> Unit) = Column(Modifier.padding(top = 8.dp)) {
    Row { Text(label, Modifier.weight(1f)); Text(value, fontWeight = FontWeight.SemiBold) }
    Slider(v.coerceIn(range), { onChange(((it / step).roundToInt() * step).toFloat().coerceIn(range)) }, valueRange = range)
}

@Composable
internal fun Toggle(label: String, detail: String, on: Boolean, onChange: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().clickable { onChange(!on) }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
) {
    Column(Modifier.weight(1f).padding(end = 12.dp)) { Text(label); if (detail.isNotEmpty()) Muted(detail) }
    Switch(on, onChange)
}
