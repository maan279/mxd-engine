package dev.mxd.engine.ui

import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.mxd.engine.core.Container
import dev.mxd.engine.core.EngineState
import dev.mxd.engine.core.PublishedPort

/** A project with its containers, or one container that belongs to no project. */
internal data class Group(val key: String, val project: String?, val containers: List<Container>) {
    val running get() = containers.count { it.running }
}

/** What runs comes first. Projects without containers are listed too, so they can be started. */
internal fun groups(projects: List<String>, containers: List<Container>): List<Group> {
    val named = (projects + containers.mapNotNull { it.project }).distinct().map { p -> Group(p, p, containers.filter { it.project == p }) }
    return (named + containers.filter { it.project == null }.map { Group(it.name, null, listOf(it)) })
        .sortedWith(compareBy({ it.running == 0 }, { it.key }))
}

internal fun projectHues(m: Model) = hueIndexes(groups(m.projects, m.containers).map { it.key })

@Composable
private fun size(bytes: Long) = Formatter.formatShortFileSize(LocalContext.current, bytes)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HomeScreen(m: Model, state: EngineState.Running) {
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var draft by rememberSaveable { mutableStateOf<String?>(null) }
    var adding by remember { mutableStateOf(false) }
    var creating by remember { mutableStateOf(false) }
    var shown by remember { mutableStateOf<String?>(null) }
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    val ports by m.engine.ports.collectAsState()
    editing?.let { name -> Editor(m, name, draft) { editing = null; draft = null }; return }

    val groups = groups(m.projects, m.containers)
    val hues = hueIndexes(groups.map { it.key })
    val running = m.containers.count { it.running }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
        item {
            Title(if (running == 0) "Nothing is running" else if (running == 1) "1 container running" else "$running containers running") {
                FilledIconButton(onClick = { adding = true }, Modifier.size(48.dp), shape = RoundedCornerShape(16.dp)) { Icon(Icons.Outlined.Add, "Run something new") }
            }
        }
        item { LoadBar(m, groups, hues, state) }
        if (m.loaded && groups.isEmpty()) item { Empty(m) { adding = true } }
        items(groups, key = { it.key + (it.project == null) }) { g ->
            GroupRow(m, g, hue(hues.getValue(g.key)), open == g.key, ports, { open = if (open == g.key) null else g.key }, { editing = it }, { shown = it.id })
        }
    }
    m.containers.firstOrNull { it.id == shown }?.let { c -> ContainerSheet(m, c, ports.filter { it.container == c.name }) { shown = null } }
    if (adding) AddSheet(m, { adding = false }) { adding = false; creating = true }
    if (creating) NewProject(m.projects, { creating = false }) { n, text -> creating = false; draft = text; editing = n }
}

/** The phone's memory as one bar: a section for each project, then the phone's own use, then what is free. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LoadBar(m: Model, groups: List<Group>, hues: Map<String, Int>, state: EngineState.Running) {
    val total = state.info.memTotal.coerceAtLeast(1)
    val used = groups.map { g -> g to g.containers.sumOf { m.usage[it.id]?.memory ?: 0L } }.filter { it.second > 0 }.sortedByDescending { it.second }
    val ours = used.sumOf { it.second }
    val other = (total - state.info.memAvailable - ours).coerceAtLeast(0)
    val free = state.info.memAvailable
    val words = "Containers use ${size(ours)} of memory, the rest of the phone ${size(other)}, ${size(free)} of ${size(total)} is free"
    Column(Modifier.padding(start = 24.dp, end = 24.dp, top = 4.dp, bottom = 20.dp)) {
        Row(
            Modifier.fillMaxWidth().height(40.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceContainerLow)
                .semantics { contentDescription = words },
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            used.forEach { (g, bytes) -> key(g.key) { Part(bytes.toFloat() / total, hue(hues.getValue(g.key))) } }
            Part(other.toFloat() / total, MaterialTheme.colorScheme.surfaceContainerHighest)
            Spacer(Modifier.weight((free.toFloat() / total).coerceAtLeast(0.01f)))
        }
        FlowRow(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("${size(ours)} containers", Modifier.padding(end = 12.dp), style = MaterialTheme.typography.labelMedium)
            Text("${size(other)} phone", Modifier.padding(end = 12.dp), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("${size(free)} free", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun RowScope.Part(share: Float, color: Color) {
    val w by animateFloatAsState(share.coerceAtLeast(0.008f), label = "share")
    Box(Modifier.weight(w).fillMaxHeight().background(color))
}

@Composable
private fun Empty(m: Model, onAdd: () -> Unit) = Column(Modifier.padding(horizontal = 24.dp, vertical = 12.dp)) {
    Muted("Install a ready-made tool, or run any Docker image, command or link.")
    Row(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Button(onClick = { m.browsing = true }) { Text("Browse tools") }
        OutlinedButton(onClick = onAdd) { Text("Run something") }
    }
}

@Composable
private fun GroupRow(
    m: Model, g: Group, color: Color, open: Boolean, ports: List<PublishedPort>,
    onToggle: () -> Unit, onEdit: (String) -> Unit, onContainer: (Container) -> Unit,
) {
    val single = g.containers.singleOrNull().takeIf { g.project == null }
    val memory = g.containers.sumOf { m.usage[it.id]?.memory ?: 0L }
    val turn by animateFloatAsState(if (open) 180f else 0f, label = "turn")
    Column(
        Modifier.padding(horizontal = 12.dp, vertical = 2.dp).fillMaxWidth().clip(RoundedCornerShape(18.dp))
            .background(if (open) MaterialTheme.colorScheme.surfaceContainerLow else Color.Transparent),
    ) {
        Row(
            Modifier.fillMaxWidth().clickable { if (single != null) onContainer(single) else onToggle() }.padding(horizontal = 12.dp).heightIn(min = 68.dp).padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(12.dp, 36.dp).clip(RoundedCornerShape(4.dp)).background(if (g.running > 0) color else MaterialTheme.colorScheme.surfaceContainerHighest))
            Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                Text(m.toolName(g.key) ?: g.key, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Muted(
                    when {
                        single != null -> single.status
                        g.containers.isEmpty() -> "Not started"
                        g.running == 0 -> "Stopped"
                        g.running == g.containers.size -> if (g.running == 1) "Running" else "All ${g.running} running"
                        else -> "${g.running} of ${g.containers.size} running"
                    }
                )
            }
            if (memory > 0) Text(size(memory), style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(end = 8.dp))
            if (g.key in m.busy || single?.id in m.busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            else if (single == null) Icon(Icons.Outlined.ExpandMore, if (open) "Show less" else "Show more", Modifier.rotate(turn), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (g.project != null) AnimatedVisibility(open) {
            Column(Modifier.padding(bottom = 10.dp)) {
                g.containers.forEach { ContainerLine(m, g.project, it, color, ports) { onContainer(it) } }
                ProjectActions(m, g.project, g.containers, ports, onEdit)
            }
        }
    }
}

@Composable
private fun ContainerLine(m: Model, project: String, c: Container, color: Color, ports: List<PublishedPort>, onClick: () -> Unit) {
    val use = m.usage[c.id]
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 48.dp).padding(start = 14.dp, end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(if (c.running) color else MaterialTheme.colorScheme.outline))
        // Compose names containers project-service-1; the project is already the heading.
        Column(Modifier.weight(1f).padding(start = 16.dp, end = 8.dp)) {
            Text(c.name.removePrefix("$project-").removeSuffix("-1"), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
            ports.firstOrNull { it.container == c.name && it.proto == "tcp" }?.let { Muted("Port ${it.port}") }
        }
        if (use != null) {
            Text(cpuText(use.cpu), Modifier.width(48.dp), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.End)
            Text(size(use.memory), Modifier.width(76.dp), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.End)
        } else Muted(if (c.running) "" else "Stopped")
    }
}

internal fun cpuText(percent: Float) = when {
    percent < 0.05f -> "0%"
    percent < 10f -> String.format(java.util.Locale.US, "%.1f%%", percent)
    else -> "${percent.toInt()}%"
}

@Composable
private fun ProjectActions(m: Model, p: String, mine: List<Container>, ports: List<PublishedPort>, onEdit: (String) -> Unit) {
    val context = LocalContext.current
    var more by remember { mutableStateOf(false) }
    var delete by remember { mutableStateOf(false) }
    val running = mine.any { it.running }
    val port = ports.firstOrNull { q -> q.proto == "tcp" && q.open && mine.any { it.name == q.container } }
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(start = 12.dp, end = 12.dp, top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (port != null) Button(onClick = { openPort(context, port.port) }) { Text("Open") }
        if (running) FilledTonalButton(onClick = { m.compose(p, "Stop", "stop") }) { Text("Stop") }
        if (mine.isEmpty() || mine.any { !it.running }) FilledTonalButton(onClick = { m.compose(p, "Start", "up", "-d") }) { Text("Start") }
        if (mine.isNotEmpty()) FilledTonalButton(onClick = { m.projectLogs(p) }) { Text("Logs") }
        Box {
            IconButton(onClick = { more = true }) { Icon(Icons.Outlined.MoreVert, "More for $p") }
            DropdownMenu(more, { more = false }) {
                DropdownMenuItem({ Text("Edit") }, { more = false; onEdit(p) }, leadingIcon = { Icon(Icons.Outlined.Edit, null) })
                DropdownMenuItem({ Text("Update") }, { more = false; m.updateProject(p) }, leadingIcon = { Icon(Icons.Outlined.Refresh, null) })
                DropdownMenuItem({ Text("Delete") }, { more = false; delete = true }, leadingIcon = { Icon(Icons.Outlined.Delete, null) })
            }
        }
    }
    if (delete) Confirm("Delete $p?", "Its containers and its folder are deleted for good, with everything saved in that folder. Volumes are kept.", "Delete", { delete = false }) { m.deleteProject(p) }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun ContainerSheet(m: Model, c: Container, ports: List<PublishedPort>, onClose: () -> Unit) {
    val context = LocalContext.current
    val use = m.usage[c.id]
    var confirm by remember { mutableStateOf(false) }
    val busy = c.id in m.busy
    ModalBottomSheet(onDismissRequest = onClose, containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 28.dp)) {
            Text(c.name, style = MaterialTheme.typography.headlineSmall)
            Muted(c.status)
            Text(c.image, Modifier.padding(top = 10.dp), fontFamily = FontFamily.Monospace, fontSize = 13.sp)
            if (use != null) Row(Modifier.padding(top = 18.dp), horizontalArrangement = Arrangement.spacedBy(36.dp)) {
                Column { Text(size(use.memory), style = MaterialTheme.typography.titleLarge); Muted("Memory") }
                Column { Text(cpuText(use.cpu), style = MaterialTheme.typography.titleLarge); Muted("Processor") }
            }
            ports.filter { !it.open }.forEach { Muted("Port ${it.port} isn't open, because another app on the phone uses it.", Modifier.padding(top = 10.dp)) }
            FlowRow(Modifier.padding(top = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                ports.filter { it.proto == "tcp" && it.open }.forEach { p -> Button(onClick = { openPort(context, p.port) }) { Text("Open :${p.port}") } }
                @Composable fun act(label: String, run: () -> Unit) = FilledTonalButton(run, enabled = !busy) { Text(label) }
                if (c.state == "paused") act("Unpause") { m.containerAction(c, "unpause") }
                if (c.running) {
                    act("Terminal") { onClose(); m.shell(c) }
                    act("Stop") { m.containerAction(c, "stop") }
                    act("Restart") { m.containerAction(c, "restart") }
                } else if (c.state != "paused") act("Start") { m.containerAction(c, "start") }
                act("Logs") { onClose(); m.logs(c) }
                TextButton(onClick = { confirm = true }, enabled = !busy) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            }
        }
    }
    if (confirm) Confirm("Delete ${c.name}?", "The container and anything saved only inside it are deleted. Volumes are kept.", "Delete", { confirm = false }) { onClose(); m.removeContainer(c) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddSheet(m: Model, onClose: () -> Unit, onNewProject: () -> Unit) {
    val context = LocalContext.current
    var text by rememberSaveable { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val file = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val (name, size) = fileInfo(context, uri)
            m.importImages(name, size) { context.contentResolver.openInputStream(uri) }
        }
        onClose()
    }
    ModalBottomSheet(onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(true), containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.padding(bottom = 24.dp).imePadding()) {
            Text("Run something new", Modifier.padding(horizontal = 24.dp), style = MaterialTheme.typography.headlineSmall)
            OutlinedTextField(
                text, { text = it; error = null }, Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp), maxLines = 6, isError = error != null,
                label = { Text("Image, docker command or link") }, textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 14.sp),
                supportingText = { Text(error ?: "For example nginx, or a link to a compose file or repository") },
            )
            Button(onClick = { error = m.runInput(text); if (error == null) onClose() }, Modifier.fillMaxWidth().padding(horizontal = 24.dp).height(52.dp), enabled = text.isNotBlank()) { Text("Run") }
            Spacer(Modifier.height(12.dp))
            Choice(Icons.Outlined.Widgets, "Browse tools", "Tested tools, apps and GitHub projects") { onClose(); m.browsing = true }
            Choice(Icons.Outlined.EditNote, "New project", "Write a compose file or start from a template", onNewProject)
            Choice(Icons.Outlined.FolderOpen, "Import an image file", "A file made with docker save") { file.launch(arrayOf("*/*")) }
        }
    }
}

@Composable
internal fun Choice(icon: ImageVector, title: String, detail: String, onClick: () -> Unit) =
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 24.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(Modifier.weight(1f).padding(start = 18.dp)) { Text(title, style = MaterialTheme.typography.titleSmall); Muted(detail) }
        Icon(Icons.Outlined.ChevronRight, null, tint = MaterialTheme.colorScheme.outline)
    }
