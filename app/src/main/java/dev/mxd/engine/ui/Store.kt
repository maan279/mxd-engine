package dev.mxd.engine.ui

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import dev.mxd.engine.core.AppPort
import dev.mxd.engine.core.Catalog
import dev.mxd.engine.core.ImageInfo
import dev.mxd.engine.core.StoreApp
import dev.mxd.engine.core.Tool
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.TimeZone

private val icons = mapOf(
    "ai-agents" to Icons.Outlined.SmartToy, "kali" to Icons.Outlined.Security, "postgres" to Icons.Outlined.Storage,
    "neo4j" to Icons.Outlined.Hub, "litellm" to Icons.Outlined.AltRoute,
)

@Composable
internal fun StoreScreen(m: Model) {
    var query by rememberSaveable { mutableStateOf("") }
    var category by rememberSaveable { mutableStateOf<String?>(null) }
    var sheet by remember { mutableStateOf<StoreApp?>(null) }
    var draft by remember { mutableStateOf<Triple<String, String, String>?>(null) }
    var links by remember { mutableStateOf(false) }
    var hub by remember { mutableStateOf<Result<List<StoreApp>>?>(null) }
    LaunchedEffect(Unit) { m.loadStore() }
    LaunchedEffect(query) {
        hub = null
        if (query.trim().length >= 2) { delay(600); hub = m.searchHub(query.trim()) }
    }
    draft?.let { (name, text, env) -> Editor(m, name, text, env) { draft = null }; return }

    val words = query.trim().lowercase().split(' ').filter { it.isNotEmpty() }
    fun fits(vararg texts: String) = words.all { w -> texts.any { w in it.lowercase() } }
    val (installed, rest) = m.tools.filter { fits(it.name, it.summary) }.partition { it.id in m.projects }
    val community = m.community
    val categories = remember(community) { community.flatMap { it.categories }.groupingBy { it }.eachCount().entries.filter { it.value >= 8 }.sortedByDescending { it.value }.map { it.key } }
    val shown = remember(community, words, category) { community.filter { (category == null || category in it.categories) && fits(it.title, it.about) } }
    val hues = projectHues(m)
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
        item { Title("Tools") { IconButton(onClick = { links = true }) { Icon(Icons.Outlined.Tune, "Choose catalogs") } } }
        item {
            OutlinedTextField(
                query, { query = it }, Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 12.dp), singleLine = true, shape = RoundedCornerShape(16.dp),
                placeholder = { Text("Search tools and Docker Hub") }, leadingIcon = { Icon(Icons.Outlined.Search, null) },
                trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Outlined.Close, "Clear") } },
            )
        }
        items(installed, key = { "tool " + it.id }) { t -> ToolRow(m, t, hue(hues.getValue(t.id))) }
        if (rest.isNotEmpty()) item {
            Heading("Tested on a phone", "The engine downloads what each tool needs. Use Wi-Fi for the big ones.", installed.isEmpty())
        }
        items(rest, key = { "tool " + it.id }) { t -> ToolRow(m, t, null) }

        if (words.isEmpty() || shown.isNotEmpty()) item {
            Heading("From the community", when {
                community.isNotEmpty() -> "${if (words.isEmpty() && category == null) community.size else shown.size} apps from online catalogs. Nobody tested them on a phone, so some won't work. Only install what you trust."
                m.storeLoading -> "Loading the catalog. It takes a moment the first time."
                else -> m.storeError?.let { "The catalog could not be loaded. $it" } ?: "No catalog is chosen."
            })
        }
        if (community.isEmpty() && words.isEmpty()) item {
            if (m.storeLoading) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp))
            else FilledTonalButton(onClick = { m.loadStore(true) }, Modifier.padding(horizontal = 24.dp)) { Text("Try again") }
        }
        if (community.isNotEmpty() && words.isEmpty()) item {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                categories.forEach { c -> FilterChip(category == c, { category = if (category == c) null else c }, { Text(c) }) }
            }
        }
        items(shown, key = { "app ${it.id} ${it.image ?: it.stack}" }) { a -> AppRow(a, a.id in m.projects) { sheet = a } }

        if (words.isNotEmpty()) {
            val found = hub
            item {
                Heading("Docker Hub", when {
                    query.trim().length < 2 -> "Type two letters or more."
                    found == null -> "Searching"
                    found.isFailure -> "The search didn't work. Check your connection."
                    found.getOrThrow().isEmpty() -> "Nothing found."
                    else -> "Anyone can publish here. Prefer official images and those with many downloads."
                })
            }
            items(found?.getOrNull().orEmpty(), key = { "hub " + it.title }) { a -> AppRow(a, a.id in m.projects) { sheet = a } }
        }
    }
    sheet?.let { a -> AppSheet(m, a, { sheet = null }) { name, text, env -> sheet = null; draft = Triple(name, text, env) } }
    if (links) CatalogDialog(m) { links = false }
}

@Composable
private fun Heading(text: String, detail: String, first: Boolean = false) =
    Column(Modifier.padding(start = 24.dp, end = 24.dp, top = if (first) 8.dp else 28.dp, bottom = 8.dp)) {
        Text(text, style = MaterialTheme.typography.titleLarge)
        Muted(detail)
    }

@Composable
private fun AppRow(a: StoreApp, installed: Boolean, onClick: () -> Unit) =
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 24.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(48.dp).clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh), contentAlignment = Alignment.Center) {
            Text(a.title.substringAfterLast('/').take(1).uppercase(), style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
            Text(a.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (installed) "Installed" else a.about.ifEmpty { a.note }, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.Outlined.ChevronRight, null, tint = MaterialTheme.colorScheme.outline)
    }

/** What an app is, what it wants to know, and the button that installs it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppSheet(m: Model, a: StoreApp, onClose: () -> Unit, onReview: (String, String, String) -> Unit) {
    val taken = remember { m.takenPorts() }
    val scope = rememberCoroutineScope()
    var info by remember { mutableStateOf<ImageInfo?>(null) }
    var looking by remember { mutableStateOf(a.image != null) }
    var fetching by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    val phonePorts = remember { mutableStateMapOf<AppPort, String>() }
    val answers = remember { mutableStateMapOf<String, String>() }
    LaunchedEffect(a) {
        a.settings.firstOrNull { it.name == "TZ" }?.let { answers["TZ"] = TimeZone.getDefault().id }
        a.image?.let { info = m.imageInfo(it) }
        looking = false
    }
    // Docker Hub's search says nothing about ports and folders, so the image itself is asked.
    val ports = a.ports.ifEmpty { info?.ports.orEmpty() }
    val folders = a.folders.ifEmpty { info?.folders.orEmpty() }
    val chosen = ports.mapNotNull { p -> (phonePorts[p] ?: "${Catalog.freePort(p.phone, taken)}").toIntOrNull()?.takeIf { it in 1..65535 }?.let { p.copy(phone = it) } }
    val exists = a.id in m.projects
    ModalBottomSheet(onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(true), containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp).imePadding()) {
            Text(a.title, style = MaterialTheme.typography.headlineSmall)
            if (a.about.isNotEmpty()) Muted(a.about, Modifier.padding(top = 8.dp))
            if (a.note.isNotEmpty() && a.note != a.about) Muted(a.note.take(600), Modifier.padding(top = 8.dp))
            Text(a.image ?: a.stack!!.removePrefix("https://raw.githubusercontent.com/"), Modifier.padding(top = 12.dp), fontFamily = FontFamily.Monospace, fontSize = 13.sp)
            if (a.image != null) Muted(
                when {
                    looking -> "Checking whether it is made for phones"
                    info == null -> "Could not check whether it is made for phones."
                    info!!.phoneVersion -> "It has a version for phones."
                    else -> "It is only made for PCs. The engine can translate it, but it will be slow."
                }, Modifier.padding(top = 4.dp),
            )
            ports.forEach { p ->
                OutlinedTextField(
                    phonePorts[p] ?: "${Catalog.freePort(p.phone, taken)}", { t -> phonePorts[p] = t.filter(Char::isDigit).take(5) }, Modifier.fillMaxWidth().padding(top = 8.dp),
                    label = { Text("Port on the phone for ${p.inside}" + if (p.proto == "udp") " (UDP)" else "") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
            }
            a.settings.filter { !it.hidden }.forEach { s ->
                OutlinedTextField(answers[s.name] ?: s.value, { answers[s.name] = it }, Modifier.fillMaxWidth().padding(top = 8.dp), label = { Text(s.label) }, singleLine = true)
            }
            problem?.let { Text(it, Modifier.padding(top = 12.dp), color = MaterialTheme.colorScheme.error) }
            if (exists) {
                Muted("A project with this name is already there. You find it on Home.", Modifier.padding(top = 16.dp))
                Button(onClick = { onClose(); m.tab = Tab.Home }, Modifier.fillMaxWidth().padding(top = 12.dp).height(52.dp)) { Text("Show it on Home") }
            } else if (a.image != null) {
                Button(
                    onClick = { onClose(); m.installApp(a.copy(folders = folders), a.id, chosen, answers.toMap()) },
                    Modifier.fillMaxWidth().padding(top = 20.dp).height(52.dp),
                    // Without its own list of ports the app would start but could not be opened.
                    enabled = !(looking && a.ports.isEmpty()) && chosen.size == ports.size,
                ) { Text(if (looking && a.ports.isEmpty()) "Reading its settings" else "Install") }
            } else {
                Muted("It comes as a compose file. You can read and change it before it starts.", Modifier.padding(top = 16.dp))
                Button(
                    onClick = {
                        fetching = true; problem = null
                        scope.launch {
                            m.fetch(a.stack!!).onSuccess { onReview(a.id, it, a.env(answers)) }.onFailure { problem = "Could not download it. ${it.message}" }
                            fetching = false
                        }
                    },
                    Modifier.fillMaxWidth().padding(top = 12.dp).height(52.dp), enabled = !fetching,
                ) { Text(if (fetching) "Downloading the file" else "Review and install") }
            }
        }
    }
}

@Composable
private fun CatalogDialog(m: Model, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf(m.engine.settings.catalogs.joinToString("\n")) }
    val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
    val bad = lines.any { !it.startsWith("https://") }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text("Catalogs") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("Links to app lists in Portainer's template format, one on each line. The tested tools are always there.")
                OutlinedTextField(
                    text, { text = it }, Modifier.fillMaxWidth().padding(top = 12.dp), textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp), isError = bad,
                    supportingText = { if (bad) Text("Every link has to start with https://") },
                )
                TextButton(onClick = { text = Catalog.COMMUNITY }) { Text("Use the standard list") }
            }
        },
        confirmButton = { TextButton(onClick = { m.engine.settings.catalogs = lines; m.loadStore(true); onDismiss() }, enabled = !bad) { Text("Save and reload") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** [color] is the project's colour once the tool is installed. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ToolRow(m: Model, t: Tool, color: Color?) {
    val context = LocalContext.current
    val mine = m.containers.filter { it.project == t.id }
    val running = mine.count { it.running }
    var install by remember { mutableStateOf(false) }
    var remove by remember { mutableStateOf(false) }
    var passwords by remember { mutableStateOf(false) }
    var more by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 14.dp)) {
        Box(
            Modifier.size(48.dp).clip(RoundedCornerShape(14.dp)).background(color?.copy(alpha = 0.18f) ?: MaterialTheme.colorScheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center,
        ) { Icon(icons[t.id] ?: Icons.Outlined.Widgets, null, tint = color ?: MaterialTheme.colorScheme.onSurfaceVariant) }
        Column(Modifier.weight(1f).padding(start = 16.dp)) {
            Text(t.name, style = MaterialTheme.typography.titleMedium)
            Muted(
                when {
                    color == null -> t.summary
                    mine.isEmpty() -> "Not finished"
                    running == 0 -> "Stopped"
                    running == mine.size -> "Running"
                    else -> "$running of ${mine.size} running"
                }
            )
            if (color == null) Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${t.size} storage, ${t.memory} memory", Modifier.weight(1f), style = MaterialTheme.typography.labelMedium)
                FilledTonalButton(onClick = { install = true }) { Text("Install") }
            } else FlowRow(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (mine.isEmpty()) Button(onClick = { m.continueInstall(t) }) { Text("Continue installing") }
                else if (running == 0) Button(onClick = { m.compose(t.id, "Start", "up", "-d") }) { Text("Start") }
                if (running > 0 && t.port > 0) Button(onClick = { openPort(context, t.port) }) { Text("Open") }
                if (running > 0 && t.shell.isNotEmpty()) FilledTonalButton(onClick = { m.toolShell(t) }) { Text("Terminal") }
                Box {
                    IconButton(onClick = { more = true }) { Icon(Icons.Outlined.MoreVert, "More for ${t.name}") }
                    DropdownMenu(more, { more = false }) {
                        if (running in 1 until mine.size) DropdownMenuItem({ Text("Start the rest") }, { more = false; m.compose(t.id, "Start", "up", "-d") }, leadingIcon = { Icon(Icons.Outlined.PlayArrow, null) })
                        if (running > 0) DropdownMenuItem({ Text("Stop") }, { more = false; m.compose(t.id, "Stop", "stop") }, leadingIcon = { Icon(Icons.Outlined.Stop, null) })
                        DropdownMenuItem({ Text("Update") }, { more = false; m.updateTool(t) }, leadingIcon = { Icon(Icons.Outlined.Refresh, null) })
                        if (t.secrets.isNotEmpty()) DropdownMenuItem({ Text("Passwords") }, { more = false; passwords = true }, leadingIcon = { Icon(Icons.Outlined.Key, null) })
                        DropdownMenuItem({ Text("Remove") }, { more = false; remove = true }, leadingIcon = { Icon(Icons.Outlined.Delete, null) })
                    }
                }
            }
        }
    }
    if (install) InstallDialog(t, { install = false }) { m.installTool(t, it) }
    if (remove) RemoveDialog(t, { remove = false }) { m.removeTool(t, it) }
    if (passwords) PasswordsDialog(m, t) { passwords = false }
}

@Composable
private fun InstallDialog(t: Tool, onDismiss: () -> Unit, onInstall: (Map<String, String>) -> Unit) {
    val answers = remember { mutableStateMapOf<String, String>() }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text("Install ${t.name}?") },
        text = {
            Column {
                Text("It takes about ${t.size} of storage, and ${t.memory} of memory while it runs. The download goes on if you leave the app.")
                if (t.secrets.isNotEmpty()) Muted("Passwords are made for you. You find them under Passwords.", Modifier.padding(top = 8.dp))
                t.asks.forEach { (key, label) ->
                    OutlinedTextField(answers[key].orEmpty(), { answers[key] = it }, Modifier.fillMaxWidth().padding(top = 8.dp), label = { Text(label) }, singleLine = true)
                }
            }
        },
        confirmButton = { TextButton(onClick = { onDismiss(); onInstall(answers.toMap()) }) { Text("Install") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun RemoveDialog(t: Tool, onDismiss: () -> Unit, onRemove: (Boolean) -> Unit) {
    var data by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text("Remove ${t.name}?") },
        text = {
            Column {
                Text("Its containers, settings and downloads are deleted.")
                Toggle(
                    "Delete its data too", if (data) "Everything saved in it is deleted for good." else "Its data stays in the engine. Its old passwords are deleted, so write them down first.",
                    data,
                ) { data = it }
            }
        },
        confirmButton = { TextButton(onClick = { onDismiss(); onRemove(data) }) { Text("Remove") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun PasswordsDialog(m: Model, t: Tool, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf("") }
    LaunchedEffect(t.id) { text = m.toolSettings(t) }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text("${t.name} passwords") },
        text = { SelectionContainer { Text(text, fontFamily = FontFamily.Monospace, fontSize = 13.sp) } },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

/** The name and size of a file the user picked. The size is 0 when it isn't known. */
internal fun fileInfo(context: Context, uri: Uri): Pair<String, Long> =
    context.contentResolver.query(uri, null, null, null, null)?.use { c ->
        if (!c.moveToFirst()) return@use null
        val name = c.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let(c::getString)
        val size = c.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 && !c.isNull(it) }?.let(c::getLong)
        (name ?: "file") to (size ?: 0L)
    } ?: ("file" to 0L)
