package dev.mxd.engine.ui

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.mxd.engine.core.Tool

@Composable
internal fun StoreScreen(m: Model, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    val tools = remember { m.tools }
    LazyColumn(Modifier.fillMaxSize()) {
        item { Title("Tools") { IconButton(onClick = onClose) { Icon(Icons.Outlined.Close, "Close") } } }
        item { Muted("Tap Install and the engine downloads what the tool needs. Use Wi-Fi for the big ones.", Modifier.padding(horizontal = 20.dp, vertical = 4.dp)) }
        items(tools, key = { it.id }) { ToolRow(m, it) }
    }
}

@Composable
private fun ToolRow(m: Model, t: Tool) {
    val context = LocalContext.current
    val mine = m.containers.filter { it.project == t.id }
    val running = mine.count { it.running }
    val installed = t.id in m.projects
    var install by remember { mutableStateOf(false) }
    var remove by remember { mutableStateOf(false) }
    var passwords by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(10.dp, 28.dp).background(paintFor(t.id)))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(t.name, fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
                Muted(
                    when {
                        !installed -> "Takes about ${t.size} of storage and ${t.memory} of memory"
                        mine.isEmpty() -> "Not finished"
                        else -> "$running of ${mine.size} running"
                    }
                )
            }
            if (!installed) Button(onClick = { install = true }) { Text("Install") }
        }
        Text(t.summary, Modifier.padding(top = 6.dp))
        if (installed) Row(Modifier.horizontalScroll(rememberScrollState())) {
            if (mine.isEmpty()) TextButton(onClick = { m.continueInstall(t) }) { Text("Continue installing") }
            else if (running < mine.size) TextButton(onClick = { m.compose(t.id, "Start", "up", "-d") }) { Text("Start") }
            if (running > 0) {
                if (t.port > 0) TextButton(onClick = { openPort(context, t.port) }) { Text("Open") }
                if (t.shell.isNotEmpty()) TextButton(onClick = { m.toolShell(t) }) { Text("Terminal") }
                TextButton(onClick = { m.compose(t.id, "Stop", "stop") }) { Text("Stop") }
            }
            if (t.secrets.isNotEmpty()) TextButton(onClick = { passwords = true }) { Text("Passwords") }
            TextButton(onClick = { remove = true }) { Text("Remove") }
        }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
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
