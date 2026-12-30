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
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import dev.mxd.engine.R
import dev.mxd.engine.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

enum class Tab(val label: String, val icon: ImageVector) {
    Home("Home", Icons.Outlined.ViewAgenda),
    Tools("Tools", Icons.Outlined.Widgets),
    Terminal("Terminal", Icons.Outlined.Terminal),
    Engine("Engine", Icons.Outlined.Tune),
}

@Composable
fun MainScreen(m: Model) {
    val state by m.engine.state.collectAsState()
    val running = state is EngineState.Running
    val snack = remember { SnackbarHostState() }
    // Keeps what each tab shows, such as an opened project or how far a list was scrolled.
    val pages = rememberSaveableStateHolder()
    val browsing = running && m.browsing
    LaunchedEffect(running) { if (running) m.poll() else m.reset() }
    LaunchedEffect(m.message) { m.message?.let { snack.showSnackbar(it); m.message = null } }
    Scaffold(
        snackbarHost = { SnackbarHost(snack) },
        bottomBar = {
            if (!browsing) NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
                Tab.entries.forEach { t ->
                    NavigationBarItem(
                        selected = m.tab == t, onClick = { m.tab = t }, icon = { Icon(t.icon, null) },
                        label = { Text(t.label, maxLines = 1) },
                    )
                }
            }
        },
    ) { pad ->
        Box(Modifier.padding(pad).consumeWindowInsets(pad).imePadding().fillMaxSize()) {
            when {
                browsing -> pages.SaveableStateProvider("browse") { BrowseScreen(m) }
                m.tab == Tab.Engine -> pages.SaveableStateProvider("Engine") { EngineScreen(m, state) }
                !running -> StartScreen(m, state)
                else -> pages.SaveableStateProvider(m.tab.name) {
                    when (m.tab) {
                        Tab.Home -> HomeScreen(m, state as EngineState.Running)
                        Tab.Tools -> ToolsScreen(m)
                        else -> TerminalScreen(m)
                    }
                }
            }
        }
    }
    m.task?.let { TaskDialog(it) { m.task = null } }
}

@Composable
internal fun Title(text: String, action: @Composable RowScope.() -> Unit = {}) =
    Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 16.dp, top = 24.dp, bottom = 12.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = MaterialTheme.typography.headlineMedium, modifier = Modifier.weight(1f))
        action()
    }

@Composable
internal fun Muted(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)

@Composable
private fun StartScreen(m: Model, state: EngineState) = Column(
    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
) {
    Boxes(state is EngineState.Starting, Modifier.padding(top = 56.dp, bottom = 48.dp).size(176.dp))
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
    Text(heading, style = MaterialTheme.typography.displaySmall)
    Spacer(Modifier.height(12.dp))
    Muted(detail)
    Spacer(Modifier.height(24.dp))
    when (state) {
        is EngineState.Starting -> { LinearProgressIndicator(Modifier.fillMaxWidth()); TextButton(onClick = m.engine::stop) { Text("Cancel") } }
        EngineState.Stopping -> LinearProgressIndicator(Modifier.fillMaxWidth())
        else -> Button(onClick = m.engine::start, Modifier.fillMaxWidth().height(56.dp)) { Text("Start engine") }
    }
}

/** The boxes of the app's icon. They are unlit while the engine is off, and light up in turn while it starts. */
@Composable
private fun Boxes(starting: Boolean, modifier: Modifier) {
    val unlit = MaterialTheme.colorScheme.surfaceContainerHighest
    val lit = listOf(hue(1), hue(2), hue(0), Color(0xFFFFC857))
    // From the bottom up, as they would be stacked: left, top, width on a grid of 44 by 44.
    val places = listOf(Triple(0f, 32f, 20f), Triple(24f, 32f, 20f), Triple(0f, 16f, 44f), Triple(12f, 0f, 28f))
    val at = if (starting) rememberInfiniteTransition(label = "boxes").animateFloat(
        0f, 5f, infiniteRepeatable(tween(2600, easing = LinearEasing)), label = "at",
    ).value else 0f
    Canvas(modifier) {
        val u = size.width / 44f
        places.forEachIndexed { i, (x, y, w) ->
            drawRoundRect(lerp(unlit, lit[i], (at - i).coerceIn(0f, 1f)), Offset(x * u, y * u), Size(w * u, 12 * u), CornerRadius(2.4f * u))
        }
    }
}

internal fun openPort(context: Context, port: Int) {
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("http://127.0.0.1:$port")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

@Composable
internal fun Confirm(title: String, text: String, action: String, onDismiss: () -> Unit, onConfirm: () -> Unit) = AlertDialog(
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NewProject(existing: List<String>, onDismiss: () -> Unit, onCreate: (String, String) -> Unit) {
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
internal fun Editor(m: Model, name: String, draft: String?, env: String? = null, onClose: () -> Unit) {
    var text by rememberSaveable(name) { mutableStateOf(draft) }
    LaunchedEffect(name) { if (text == null) text = m.readProject(name) }
    androidx.activity.compose.BackHandler(onBack = onClose)
    Column(Modifier.fillMaxSize()) {
        Title(name) { IconButton(onClick = onClose) { Icon(Icons.Outlined.Close, "Close") } }
        OutlinedTextField(
            text ?: "", { text = it }, Modifier.weight(1f).fillMaxWidth().padding(horizontal = 24.dp), enabled = text != null,
            label = { Text("compose.yaml") }, textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp),
        )
        Row(Modifier.padding(horizontal = 24.dp, vertical = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = { m.saveProject(name, text!!, false, env); onClose() }, Modifier.weight(1f), enabled = text != null) { Text("Save") }
            Button(onClick = { m.saveProject(name, text!!, true, env); onClose() }, Modifier.weight(1f), enabled = text != null) { Text("Save and start") }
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
                    0 -> Text("Done", color = MaterialTheme.colorScheme.tertiary)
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
private fun ImagesScreen(m: Model, onClose: () -> Unit) {
    androidx.activity.compose.BackHandler(onBack = onClose)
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
        item { Title("Images") { IconButton(onClick = onClose) { Icon(Icons.Outlined.Close, "Close") } } }
        item {
            Row(Modifier.padding(start = 24.dp, end = 24.dp, bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = { open.launch(arrayOf("*/*")) }) { Text("Import") }
                FilledTonalButton(onClick = { m.run("Clean up", listOf("docker", "system", "prune", "-f")) }) { Text("Clean up unused") }
            }
        }
        if (m.loaded && m.images.isEmpty()) item { Muted("Images you run are kept here, so they start faster next time. Import adds one from a file that was made with docker save.", Modifier.padding(24.dp)) }
        items(m.images, key = { it.id }) { i ->
            val c = LocalContext.current
            Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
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
    var alt by remember { mutableStateOf(false) }
    var view by remember { mutableStateOf<TerminalView?>(null) }
    var options by remember { mutableStateOf(false) }
    var keys by remember { mutableStateOf(m.engine.settings.terminalKeys) }
    if (options) TerminalOptions(m, { view?.applySettings(); keys = m.engine.settings.terminalKeys }, { view?.copyAll(); m.message = "Copied the whole terminal" }) { options = false }
    val neon = Color(TerminalView.CURSOR)
    val ink = Color(0xFF04110B)
    val quiet = Color(0xFF13241C)
    Column(Modifier.fillMaxSize().background(Color(TerminalView.BG))) {
        Row(Modifier.fillMaxWidth().padding(start = 8.dp, top = 6.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                m.terminals.forEachIndexed { i, t ->
                    val on = i == m.terminal
                    Row(
                        Modifier.height(36.dp).clip(RoundedCornerShape(8.dp)).background(if (on) neon else quiet).clickable { m.terminal = i }.padding(start = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(t.title, color = if (on) ink else neon, maxLines = 1, style = MaterialTheme.typography.labelLarge)
                        Icon(
                            Icons.Outlined.Close, "Close ${t.title}",
                            Modifier.clickable { m.closeTerminal(i) }.padding(horizontal = 9.dp).size(16.dp), tint = if (on) ink else neon,
                        )
                    }
                }
            }
            IconButton(onClick = { m.openTerminal() }) { Icon(Icons.Outlined.Add, "New terminal", tint = neon) }
            IconButton(onClick = { options = true }) { Icon(Icons.Outlined.TextFields, "Terminal settings", Modifier.size(20.dp), tint = neon) }
            IconButton(onClick = { view?.paste() }) { Icon(Icons.Outlined.ContentPaste, "Paste", Modifier.size(20.dp), tint = neon) }
        }
        key(session) {
            AndroidView(
                { TerminalView(it, session, m.engine.settings).also { v -> view = v; v.onCtrlUsed = { ctrl = false; alt = false } } },
                Modifier.weight(1f).fillMaxWidth(),
            )
        }
        @Composable fun RowScope.k(label: String, on: Boolean = false, repeats: Boolean = false, run: (TerminalView) -> Unit) =
            TerminalKey(label, on, repeats) { view?.let(run) }
        if (keys) Row(Modifier.fillMaxWidth()) {
            k("ESC") { it.send("\u001b") }; k("/") { it.type("/") }; k("-") { it.type("-") }; k("|") { it.type("|") }
            k("HOME") { it.send("\u001b[H") }; k("↑", repeats = true) { it.arrow('A') }; k("END") { it.send("\u001b[F") }; k("PGUP", repeats = true) { it.send("\u001b[5~") }
        }
        if (keys) Row(Modifier.fillMaxWidth()) {
            k("TAB") { it.send("\t") }; k("CTRL", ctrl) { it.ctrl = !it.ctrl; ctrl = it.ctrl }; k("ALT", alt) { it.alt = !it.alt; alt = it.alt }; k("~") { it.type("~") }
            k("←", repeats = true) { it.arrow('D') }; k("↓", repeats = true) { it.arrow('B') }; k("→", repeats = true) { it.arrow('C') }; k("PGDN", repeats = true) { it.send("\u001b[6~") }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun TerminalOptions(m: Model, onChange: () -> Unit, onCopy: () -> Unit, onClose: () -> Unit) {
    val s = m.engine.settings
    var size by remember { mutableFloatStateOf(s.terminalSize) }
    var cursor by remember { mutableStateOf(s.terminalCursor) }
    var blink by remember { mutableStateOf(s.terminalBlink) }
    var keys by remember { mutableStateOf(s.terminalKeys) }
    var awake by remember { mutableStateOf(s.terminalAwake) }
    // No scrim, so the text behind it shows what the settings do.
    ModalBottomSheet(onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(true), containerColor = MaterialTheme.colorScheme.surfaceContainerLow, scrimColor = Color.Transparent) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
            Text("Terminal settings", style = MaterialTheme.typography.headlineSmall)
            Pick("Text size", "${size.roundToInt()}", size, TerminalView.MIN..TerminalView.MAX, 1) { size = it; s.terminalSize = it; onChange() }
            Muted("You can also pinch the terminal with two fingers.")
            Text("Cursor", Modifier.padding(top = 16.dp), style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("bar" to "Bar", "block" to "Block", "underline" to "Underline").forEach { (id, label) ->
                    FilterChip(cursor == id, { cursor = id; s.terminalCursor = id; onChange() }, { Text(label) })
                }
            }
            Toggle("Blinking cursor", "", blink) { blink = it; s.terminalBlink = it; onChange() }
            Toggle("Extra keys", "Two rows with Esc, Tab, Ctrl and arrows.", keys) { keys = it; s.terminalKeys = it; onChange() }
            Toggle("Keep the screen on", "While a terminal is open.", awake) { awake = it; s.terminalAwake = it; onChange() }
            FilledTonalButton(onClick = { onCopy(); onClose() }, Modifier.padding(top = 12.dp)) { Text("Copy the whole terminal") }
        }
    }
}

/** A key of the bar under the terminal. Arrows and page keys repeat while held. */
@Composable
private fun RowScope.TerminalKey(label: String, on: Boolean, repeats: Boolean, run: () -> Unit) {
    val act by rememberUpdatedState(run)
    var down by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Box(
        Modifier.weight(1f).height(40.dp).background(if (on) Color(0xFF00FF9C) else if (down) Color(0xFF13241C) else Color.Transparent)
            .semantics { role = Role.Button; onClick { act(); true } }
            .pointerInput(repeats) {
                detectTapGestures(onPress = {
                    down = true
                    act()
                    val again = if (repeats) scope.launch { delay(400); while (true) { act(); delay(60) } } else null
                    tryAwaitRelease()
                    again?.cancel()
                    down = false
                })
            },
        contentAlignment = Alignment.Center,
    ) {
        // The size follows the key, not the text setting: eight keys have to fit.
        Text(label, color = if (on) Color(0xFF04110B) else Color(0xFF7DFFBF), fontSize = with(LocalDensity.current) { 13.dp.toSp() }, maxLines = 1, fontFamily = TerminalFont)
    }
}

private val TerminalFont = FontFamily(Font(R.font.jetbrains_mono_nerd))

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
    var images by rememberSaveable { mutableStateOf(false) }
    var volumes by rememberSaveable { mutableStateOf(false) }
    var networks by rememberSaveable { mutableStateOf(false) }
    val on = state is EngineState.Running || state is EngineState.Starting
    fun copy(label: String, text: String) = context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(label, text))

    if (images && state is EngineState.Running) { ImagesScreen(m) { images = false }; return }
    if (volumes && state is EngineState.Running) { VolumesScreen(m) { volumes = false }; return }
    if (networks && state is EngineState.Running) { NetworksScreen(m) { networks = false }; return }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 32.dp)) {
        Title(
            when (state) {
                is EngineState.Running -> "Engine is running"
                is EngineState.Starting -> "Engine is starting"
                EngineState.Stopping -> "Engine is stopping"
                else -> "Engine is off"
            }
        ) {
            if (on) FilledTonalButton(onClick = m.engine::stop) { Text("Stop") }
            else Button(onClick = m.engine::start, enabled = state !is EngineState.Stopping) { Text("Start") }
        }
        val text = Modifier.padding(horizontal = 24.dp)
        when (state) {
            is EngineState.Running -> Muted("Docker ${state.info.docker}, Compose ${state.info.compose}", text)
            is EngineState.Failed -> Text(state.message, text, color = MaterialTheme.colorScheme.error)
            is EngineState.Starting -> Muted(state.step, text)
            else -> Unit
        }

        Section("Storage")
        if (state is EngineState.Running) {
            val used = state.info.diskTotal - state.info.diskFree
            LinearProgressIndicator(
                { used.toFloat() / state.info.diskTotal.coerceAtLeast(1) }, text.fillMaxWidth().padding(vertical = 6.dp).height(8.dp),
                color = MaterialTheme.colorScheme.secondary, trackColor = MaterialTheme.colorScheme.surfaceContainerHighest, drawStopIndicator = {},
            )
            Muted("${Formatter.formatShortFileSize(context, used)} of ${Formatter.formatShortFileSize(context, state.info.diskTotal)} used", text)
            Spacer(Modifier.height(6.dp))
            Choice(Icons.Outlined.Layers, "Images", "${m.images.size} downloaded. Import, save or delete them") { images = true }
            Choice(Icons.Outlined.Storage, "Volumes", "What containers saved. Back up, restore or delete it") { volumes = true }
            Choice(Icons.Outlined.Lan, "Networks", "Which containers can reach each other") { networks = true }
        }
        Column(text) {
            Pick("Storage limit", "${disk.roundToInt()} GB", disk, 8f..256f, 8) { disk = maxOf(it, s.diskGb.toFloat()) }
            if (disk.roundToInt() > s.diskGb) FilledTonalButton(onClick = { s.diskGb = disk.roundToInt(); m.message = "Storage limit saved" }) { Text("Raise limit to ${disk.roundToInt()} GB") }
            Muted("Only what containers really use takes space on the phone. The limit can be raised but not lowered." + if (on) " A change applies after you restart the engine." else "")
        }

        Section("Phone folder")
        val shared = folder
        if (shared == null) {
            Muted("Containers can't see your phone's files. Pick one folder to let them use it as /phone.", text)
            Choice(Icons.Outlined.FolderOpen, "Pick a folder", "It starts read only") { pickFolder.launch(null) }
        } else {
            Choice(Icons.Outlined.FolderOpen, phoneFolderName(shared), "Containers find it at /phone. Tap to pick another") { pickFolder.launch(null) }
            Toggle(
                "Read only",
                if (readOnly) "Containers can open the files, but not change them." else "Containers can change and delete the files in this folder for good.",
                readOnly, text,
            ) { readOnly = it; s.phoneReadOnly = it }
            TextButton(onClick = { folder = null; s.phoneFolder = null; readOnly = true; s.phoneReadOnly = true }, Modifier.padding(start = 12.dp)) { Text("Stop sharing") }
        }

        Section("Access")
        Toggle("Share ports on this network", "Other devices on your Wi-Fi can open your containers' ports. Anyone on that network can, so use it at home.", lan, text) { lan = it; s.shareOnNetwork = it }
        Choice(Icons.Outlined.ContentCopy, "Use it from Termux", "Copies setup commands. They contain your private key, so don't share them") {
            copy("Termux setup", termuxSetup(s.token)); m.message = "Copied. Paste it in Termux."
        }

        Section("Keep it running")
        Toggle("Start when the phone starts", "", boot, text) { boot = it; s.startOnBoot = it }
        val power = context.getSystemService(PowerManager::class.java)
        if (power.isIgnoringBatteryOptimizations(context.packageName)) Muted("Battery limits are off for this app.", text)
        else Choice(Icons.Outlined.BatteryAlert, "Allow it to run in the background", "Android may stop the engine to save battery") {
            runCatching { context.startActivity(Intent(ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))) }
        }

        Section("Logs")
        Choice(Icons.Outlined.Description, "Engine log", "How the engine started, and any errors") { log = m.engine.log().trim().ifEmpty { "Nothing logged yet" } }
        if (state is EngineState.Running) Choice(Icons.Outlined.Description, "Docker log", "The last 200 lines") { m.run("Docker log", listOf("tail", "-n", "200", "/data/log/dockerd.log")) }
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
private fun Section(text: String) = Text(text, Modifier.padding(start = 24.dp, end = 24.dp, top = 32.dp, bottom = 6.dp), style = MaterialTheme.typography.titleLarge)

@Composable
private fun Pick(label: String, value: String, v: Float, range: ClosedFloatingPointRange<Float>, step: Int, onChange: (Float) -> Unit) = Column(Modifier.padding(top = 8.dp)) {
    Row { Text(label, Modifier.weight(1f)); Text(value, fontWeight = FontWeight.SemiBold) }
    Slider(v.coerceIn(range), { onChange(((it / step).roundToInt() * step).toFloat().coerceIn(range)) }, valueRange = range)
}

@Composable
internal fun Toggle(label: String, detail: String, on: Boolean, modifier: Modifier = Modifier, onChange: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().clickable { onChange(!on) }.then(modifier).padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
) {
    Column(Modifier.weight(1f).padding(end = 12.dp)) { Text(label, style = MaterialTheme.typography.titleSmall); if (detail.isNotEmpty()) Muted(detail) }
    Switch(on, onChange)
}
