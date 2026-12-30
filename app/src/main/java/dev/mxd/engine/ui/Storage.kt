package dev.mxd.engine.ui

import android.net.Uri
import android.provider.DocumentsContract
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.mxd.engine.core.Volume

private val nameRule = Regex("[a-zA-Z0-9][a-zA-Z0-9_.-]+")

private fun names(l: List<String>) = when (l.size) { 1 -> l[0]; 2 -> "${l[0]} and ${l[1]}"; else -> "${l[0]} and ${l.size - 1} others" }

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun VolumesScreen(m: Model, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    val context = LocalContext.current
    var create by remember { mutableStateOf(false) }
    var tidy by remember { mutableStateOf(false) }
    var backup by remember { mutableStateOf<Volume?>(null) }
    var restore by remember { mutableStateOf<Volume?>(null) }
    var delete by remember { mutableStateOf<Volume?>(null) }
    // The file picker can outlive this screen's process, so the name is kept.
    var picked by rememberSaveable { mutableStateOf("") }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/gzip")) { uri ->
        if (uri != null) m.backupVolume(picked, { context.contentResolver.openOutputStream(uri) }) { runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) } }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            val (_, size) = fileInfo(context, uri)
            m.restoreVolume(picked, size) { context.contentResolver.openInputStream(uri) }
        }
    }
    LaunchedEffect(Unit) { m.loadVolumes() }
    val all = m.volumes
    val leftovers = all.orEmpty().filter { !it.named && it.usedBy.isEmpty() }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
        item { Title("Volumes") { IconButton(onClick = onClose) { Icon(Icons.Outlined.Close, "Close") } } }
        item {
            Column(Modifier.padding(start = 24.dp, end = 24.dp, bottom = 12.dp)) {
                Muted("Volumes hold what containers save. Back one up to keep its data safe outside the engine.")
                FlowRow(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(onClick = { create = true }) { Text("Create") }
                    if (leftovers.isNotEmpty()) FilledTonalButton(onClick = { tidy = true }) { Text("Delete leftovers") }
                }
            }
        }
        if (all == null) item { LinearProgressIndicator(Modifier.fillMaxWidth().padding(24.dp)) }
        else if (all.isEmpty()) item { Muted("No volumes yet. Most tools make one when you install them.", Modifier.padding(24.dp)) }
        items(all.orEmpty(), key = { it.name }) { v ->
            Entry(
                if (v.named) v.name else "Unnamed ${v.name.take(12)}",
                Formatter.formatShortFileSize(context, v.size) + if (v.usedBy.isEmpty()) ", not in use" else ", used by ${names(v.usedBy)}",
                v.name in m.busy,
            ) { close ->
                DropdownMenuItem({ Text("Back up") }, { close(); picked = v.name; if (v.running) backup = v else save.launch("${v.name.take(40)}.tar.gz") }, leadingIcon = { Icon(Icons.Outlined.Save, null) })
                DropdownMenuItem({ Text("Restore") }, { close(); picked = v.name; restore = v }, leadingIcon = { Icon(Icons.Outlined.Restore, null) })
                DropdownMenuItem(
                    { Column { Text("Delete"); if (v.usedBy.isNotEmpty()) Muted("Remove ${names(v.usedBy)} first") } },
                    { close(); delete = v }, enabled = v.usedBy.isEmpty(), leadingIcon = { Icon(Icons.Outlined.Delete, null) },
                )
            }
        }
    }
    if (create) NameDialog("Create a volume", all.orEmpty().map { it.name }, null, { create = false }) { n, _ -> m.createVolume(n) }
    if (tidy) Confirm(
        "Delete ${leftovers.size} leftover volumes?",
        "They have no name and no container uses them. ${Formatter.formatShortFileSize(context, leftovers.sumOf { it.size })} is freed. Their data is deleted for good.",
        "Delete", { tidy = false },
    ) { m.deleteVolumes(leftovers) }
    backup?.let { v ->
        Confirm("Back up ${v.name}?", "${names(v.usedBy)} will be stopped while the files are copied, so the backup is complete. It starts again by itself.", "Choose a place", { backup = null }) { save.launch("${v.name.take(40)}.tar.gz") }
    }
    restore?.let { v ->
        Confirm(
            "Replace what is in ${v.name}?",
            "Everything in it now is deleted and replaced by the backup. A file that is damaged changes nothing." + if (v.running) " ${names(v.usedBy)} will be restarted." else "",
            "Choose a backup", { restore = null },
        ) { open.launch(arrayOf("*/*")) }
    }
    delete?.let { v -> Confirm("Delete ${v.name}?", "${Formatter.formatShortFileSize(context, v.size)} of data is deleted for good.", "Delete", { delete = null }) { m.deleteVolumes(listOf(v)) } }
}

@Composable
internal fun NetworksScreen(m: Model, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    var create by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { m.loadNetworks() }
    val all = m.networks
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
        item { Title("Networks") { IconButton(onClick = onClose) { Icon(Icons.Outlined.Close, "Close") } } }
        item {
            Column(Modifier.padding(start = 24.dp, end = 24.dp, bottom = 12.dp)) {
                Muted("Containers in the same network find each other by name. Each project gets its own.")
                FilledTonalButton(onClick = { create = true }, Modifier.padding(top = 12.dp)) { Text("Create") }
            }
        }
        if (all == null) item { LinearProgressIndicator(Modifier.fillMaxWidth().padding(24.dp)) }
        items(all.orEmpty(), key = { it.id }) { n ->
            val users = m.containers.filter { n.name in it.networks }.map { it.name }
            val about = listOfNotNull(
                when (n.name) { "bridge" -> "For containers without a project"; "host" -> "The engine's own network"; "none" -> "No network at all"; else -> n.subnet },
                "no internet".takeIf { n.internal }, if (users.isEmpty()) "not in use".takeIf { !n.builtIn } else "used by ${names(users)}",
            )
            Entry(n.name, about.joinToString(", "), n.id in m.busy, menu = if (n.builtIn) null else { close ->
                DropdownMenuItem(
                    { Column { Text("Delete"); if (users.isNotEmpty()) Muted("Remove ${names(users)} first") } },
                    { close(); m.deleteNetwork(n) }, enabled = users.isEmpty(), leadingIcon = { Icon(Icons.Outlined.Delete, null) },
                )
            })
        }
    }
    if (create) NameDialog("Create a network", all.orEmpty().map { it.name }, "No internet", { create = false }) { n, closed -> m.createNetwork(n, closed) }
}

@Composable
private fun Entry(title: String, detail: String, busy: Boolean, menu: (@Composable ColumnScope.(close: () -> Unit) -> Unit)?) {
    var more by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(start = 24.dp, end = 12.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
            Muted(detail)
        }
        if (busy) CircularProgressIndicator(Modifier.padding(12.dp).size(24.dp), strokeWidth = 2.dp)
        else if (menu != null) Box {
            IconButton(onClick = { more = true }) { Icon(Icons.Outlined.MoreVert, "More for $title") }
            DropdownMenu(more, { more = false }) { menu { more = false } }
        }
    }
}

/** Asks for a name, and with [option] also for a yes or no. */
@Composable
private fun NameDialog(title: String, taken: List<String>, option: String?, onDismiss: () -> Unit, onCreate: (String, Boolean) -> Unit) {
    var name by remember { mutableStateOf("") }
    var on by remember { mutableStateOf(false) }
    val problem = when {
        name.isEmpty() -> null
        name in taken -> "$name already exists"
        !nameRule.matches(name) -> "Use two or more letters, numbers, dots, dashes or underscores"
        else -> null
    }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text(title) },
        text = {
            Column {
                OutlinedTextField(name, { name = it.trim() }, label = { Text("Name") }, singleLine = true, isError = problem != null, supportingText = { Text(problem ?: "") })
                if (option != null) Toggle(option, "Its containers only reach each other.", on) { on = it }
            }
        },
        confirmButton = { TextButton(onClick = { onDismiss(); onCreate(name, on) }, enabled = name.isNotEmpty() && problem == null) { Text("Create") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
