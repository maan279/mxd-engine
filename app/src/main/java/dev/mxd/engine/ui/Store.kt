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
import dev.mxd.engine.core.Tool

private val icons = mapOf(
    "ai-agents" to Icons.Outlined.SmartToy, "kali" to Icons.Outlined.Security, "postgres" to Icons.Outlined.Storage,
    "neo4j" to Icons.Outlined.Hub, "litellm" to Icons.Outlined.AltRoute,
)

/** What is installed: the tested tools and everything else that came from the Browse page. */
@Composable
internal fun ToolsScreen(m: Model) {
    val hues = projectHues(m)
    val tools = m.tools.filter { it.id in m.projects }
    val apps = m.storeApps.filter { (id, _) -> id in m.projects && tools.none { it.id == id } }.toList().sortedBy { it.second.lowercase() }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
        item { Title("Tools") { if (tools.size + apps.size > 0) FilledTonalButton(onClick = { m.browsing = true }) { Text("Browse") } } }
        if (m.loaded && tools.isEmpty() && apps.isEmpty()) item {
            Column(Modifier.padding(horizontal = 24.dp, vertical = 12.dp)) {
                Muted("Nothing is installed yet. Browse has tested tools, hundreds of apps and projects from GitHub.")
                Button(onClick = { m.browsing = true }, Modifier.padding(top = 16.dp)) { Text("Browse tools") }
            }
        }
        items(tools, key = { "tool " + it.id }) { t -> ToolRow(m, t, hue(hues.getValue(t.id))) }
        items(apps, key = { "app " + it.first }) { (id, title) -> InstalledRow(m, id, title, hue(hues.getValue(id))) }
    }
}

private fun stateText(running: Int, all: Int) = when {
    all == 0 -> "Not finished"
    running == 0 -> "Stopped"
    running == all -> "Running"
    else -> "$running of $all running"
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InstalledRow(m: Model, id: String, title: String, color: Color) {
    val context = LocalContext.current
    val ports by m.engine.ports.collectAsState()
    val mine = m.containers.filter { it.project == id }
    val running = mine.filter { it.running }
    val port = ports.filter { p -> p.open && p.proto == "tcp" && running.any { it.name == p.container } }.minByOrNull { it.port }
    var more by remember { mutableStateOf(false) }
    var remove by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 14.dp)) {
        Box(Modifier.size(48.dp).clip(RoundedCornerShape(14.dp)).background(color.copy(alpha = 0.18f)), contentAlignment = Alignment.Center) {
            Text(title.take(1).uppercase(), style = MaterialTheme.typography.titleLarge, color = color)
        }
        Column(Modifier.weight(1f).padding(start = 16.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Muted(stateText(running.size, mine.size))
            FlowRow(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (mine.isEmpty()) Button(onClick = { m.continueInstall(id, title) }) { Text("Continue installing") }
                else if (running.isEmpty()) Button(onClick = { m.compose(id, "Start", "up", "-d") }) { Text("Start") }
                if (port != null) Button(onClick = { openPort(context, port.port) }) { Text("Open") }
                running.firstOrNull()?.let { c -> FilledTonalButton(onClick = { m.shell(c) }) { Text("Terminal") } }
                Box {
                    IconButton(onClick = { more = true }) { Icon(Icons.Outlined.MoreVert, "More for $title") }
                    DropdownMenu(more, { more = false }) {
                        if (running.isNotEmpty()) DropdownMenuItem({ Text("Stop") }, { more = false; m.compose(id, "Stop", "stop") }, leadingIcon = { Icon(Icons.Outlined.Stop, null) })
                        DropdownMenuItem({ Text("Log") }, { more = false; m.projectLogs(id) }, leadingIcon = { Icon(Icons.Outlined.Article, null) })
                        DropdownMenuItem({ Text("Edit") }, { more = false; m.edit(id) }, leadingIcon = { Icon(Icons.Outlined.Edit, null) })
                        DropdownMenuItem({ Text("Update") }, { more = false; m.updateProject(id) }, leadingIcon = { Icon(Icons.Outlined.Refresh, null) })
                        DropdownMenuItem({ Text("Remove") }, { more = false; remove = true }, leadingIcon = { Icon(Icons.Outlined.Delete, null) })
                    }
                }
            }
        }
    }
    if (remove) Confirm("Remove $title?", "Its containers and its project folder are deleted for good, with everything it saved in that folder. Only what it saved in volumes stays: you find it under Engine, Volumes.", "Remove", { remove = false }) { m.deleteProject(id) }
}

/** [color] is the project's colour once the tool is installed. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ToolRow(m: Model, t: Tool, color: Color?) {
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
                    else -> stateText(running, mine.size)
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
                        DropdownMenuItem({ Text("Edit") }, { more = false; m.edit(t.id) }, leadingIcon = { Icon(Icons.Outlined.Edit, null) })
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
