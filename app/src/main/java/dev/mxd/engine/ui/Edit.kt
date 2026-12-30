package dev.mxd.engine.ui

import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.mxd.engine.core.EnvFile
import dev.mxd.engine.core.ProjectFile

/** An open project: its files, and what was changed but not saved. Survives rotation because the model holds it. */
class ProjectEdit(val name: String, drafts: Map<String, String> = emptyMap(), val title: String? = null) {
    var files by mutableStateOf<List<ProjectFile>>(emptyList())
    var more by mutableStateOf(false)
    var loaded by mutableStateOf(false)
    var compose by mutableStateOf(drafts.keys.firstOrNull { it in COMPOSE } ?: COMPOSE[0])
    var path by mutableStateOf(if (drafts[ENV].isNullOrBlank()) compose else ENV)
    val saved = mutableStateMapOf<String, String>()
    val drafts = mutableStateMapOf<String, String>().apply { putAll(drafts) }

    fun text(path: String) = drafts[path] ?: saved[path]
    val changed: Set<String> get() = drafts.filter { (p, t) -> saved[p] != t && !(p !in saved && t.isEmpty()) }.keys

    companion object {
        const val ENV = ".env"

        /** Projects from the internet use one of four names. Docker takes the first of these that is there. */
        val COMPOSE = listOf("compose.yaml", "compose.yml", "docker-compose.yml", "docker-compose.yaml")
    }
}

@Composable
internal fun EditScreen(m: Model, e: ProjectEdit) {
    var asText by remember { mutableStateOf(false) }
    var leaving by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    val running = m.containers.any { it.project == e.name && it.running }
    val changed = e.changed
    val close: () -> Unit = { if (changed.isEmpty()) m.editing = null else leaving = true }
    BackHandler(onBack = close)
    Column(Modifier.fillMaxSize()) {
        Title(e.name) { IconButton(onClick = close) { Icon(Icons.Outlined.Close, "Close") } }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 24.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            (listOf(e.compose, ProjectEdit.ENV) + (e.saved.keys + e.drafts.keys).sorted()).distinct().forEach { p ->
                FilterChip(
                    e.path == p, { e.path = p }, { Text(if (p == ProjectEdit.ENV) "Settings" else p) },
                    leadingIcon = if (p in changed) ({ Box(Modifier.size(8.dp).background(MaterialTheme.colorScheme.primary, CircleShape).semantics { contentDescription = "Not saved" }) }) else null,
                )
            }
            AssistChip({ picking = true }, { Text("Other files") })
        }
        val text = e.text(e.path)
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (text == null) LinearProgressIndicator(Modifier.fillMaxWidth().padding(24.dp))
            else if (EnvFile.isEnv(e.path) && !asText) Settings(m, e, text) { asText = true }
            else Column(Modifier.fillMaxSize().padding(horizontal = 24.dp)) {
                if (EnvFile.isEnv(e.path)) TextButton(onClick = { asText = false }) { Text("Show as a form") }
                else m.toolName(e.name)?.takeIf { e.path in m.toolFiles(e.name) }?.let {
                    Muted("Updating $it puts its own version of this file back. Your settings stay.", Modifier.padding(vertical = 8.dp))
                }
                OutlinedTextField(
                    text, { e.drafts[e.path] = it }, Modifier.weight(1f).fillMaxWidth(), label = { Text(e.path) },
                    textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp), keyboardOptions = plainKeys,
                )
            }
        }
        Row(Modifier.padding(horizontal = 24.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = { m.saveEdit(false) }, Modifier.weight(1f), enabled = changed.isNotEmpty() && e.name !in m.busy) { Text("Save") }
            Button(onClick = { m.saveEdit(true) }, Modifier.weight(1.4f), enabled = e.loaded && e.name !in m.busy) { Text(if (running) "Save and apply" else "Save and start") }
        }
    }
    if (leaving) Confirm("Leave without saving?", "Your changes in ${changed.joinToString { if (it == ProjectEdit.ENV) "Settings" else it }} are lost.", "Leave", { leaving = false }) { m.editing = null }
    if (picking) FileSheet(e, { picking = false }) { picking = false; m.openFile(it) }
}

private val plainKeys = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false)

/** Each setting as a field. What the compose file asks for is listed too when it isn't set yet. */
@Composable
private fun Settings(m: Model, e: ProjectEdit, text: String, onText: () -> Unit) {
    val env = remember(text) { EnvFile(text) }
    val compose = e.text(e.compose).orEmpty()
    // Fixed while the form is open, so a field stays in its place while someone types in it.
    val wanted = remember(e.path, compose) { if (e.path == ProjectEdit.ENV) EnvFile.wanted(compose).filter { EnvFile(text)[it.key] == null } else emptyList() }
    val linked = remember(e.path) { env.entries.filter { it.linked }.map { it.key }.toSet() }
    val entries = env.entries.filter { x -> wanted.none { it.key == x.key } }
    var adding by remember { mutableStateOf(false) }
    val before = remember(e.saved[e.path]) { EnvFile(e.saved[e.path].orEmpty()) }
    val password = m.containers.any { it.project == e.name } && before.entries.any { EnvFile.isSecret(it.key) && it.value.isNotEmpty() && env[it.key]?.value != it.value }
    fun put(key: String, value: String) { e.drafts[e.path] = env.set(key, value, key in linked) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 24.dp, end = 24.dp, bottom = 16.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { adding = true }, contentPadding = PaddingValues(end = 12.dp)) { Text("Add a setting") }
                TextButton(onClick = onText) { Text("Edit as text") }
            }
        }
        if (password) item {
            Text(
                "A database keeps the password from its first start. If you only change it here, programs may no longer get in.",
                Modifier.fillMaxWidth().padding(bottom = 12.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.errorContainer).padding(12.dp),
                color = MaterialTheme.colorScheme.onErrorContainer, style = MaterialTheme.typography.bodyMedium,
            )
        }
        if (entries.isEmpty() && wanted.isEmpty()) item { Muted("This project has no settings. Many projects work without any.", Modifier.padding(vertical = 12.dp)) }
        items(entries, key = { it.key }) { x -> Setting(x.key, x.value, x.note, "") { put(x.key, it) } }
        if (wanted.isNotEmpty()) item { Text("Asked for by ${e.compose}", Modifier.padding(top = 20.dp, bottom = 4.dp), style = MaterialTheme.typography.titleMedium) }
        items(wanted, key = { "wanted " + it.key }) { w ->
            val note = w.need?.let { it.ifEmpty { "It doesn't start without this." } } ?: if (w.default.isEmpty()) "Not set" else "Normally ${w.default}"
            Setting(w.key, env[w.key]?.value.orEmpty(), note, w.default) { if (it.isEmpty()) e.drafts[e.path] = env.remove(w.key) else put(w.key, it) }
        }
    }
    if (adding) AddSetting(env, { adding = false }) { k, v -> adding = false; put(k, v) }
}

@Composable
private fun Setting(key: String, value: String, note: String, hint: String, onChange: (String) -> Unit) {
    val secret = EnvFile.isSecret(key)
    var shown by remember { mutableStateOf(false) }
    OutlinedTextField(
        value, onChange, Modifier.fillMaxWidth().padding(vertical = 6.dp), label = { Text(key, maxLines = 1, overflow = TextOverflow.MiddleEllipsis) },
        placeholder = if (hint.isEmpty()) null else ({ Text(hint, maxLines = 1) }),
        supportingText = if (note.isEmpty()) null else ({ Text(note, maxLines = 3, overflow = TextOverflow.Ellipsis) }),
        visualTransformation = if (secret && !shown) PasswordVisualTransformation() else VisualTransformation.None,
        trailingIcon = if (!secret) null else ({
            IconButton(onClick = { shown = !shown }) { Icon(if (shown) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility, if (shown) "Hide $key" else "Show $key") }
        }),
        singleLine = '\n' !in value,
        keyboardOptions = if (secret) plainKeys.copy(keyboardType = KeyboardType.Password) else plainKeys,
    )
}

@Composable
private fun AddSetting(env: EnvFile, onDismiss: () -> Unit, onAdd: (String, String) -> Unit) {
    var key by remember { mutableStateOf("") }
    var value by remember { mutableStateOf("") }
    val there = env[key] != null
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text("Add a setting") },
        text = {
            Column {
                OutlinedTextField(
                    key, { key = it.trim() }, Modifier.fillMaxWidth(), label = { Text("Name") }, singleLine = true, isError = there, keyboardOptions = plainKeys,
                    supportingText = if (there) ({ Text("This setting is already there") }) else null,
                )
                OutlinedTextField(value, { value = it }, Modifier.fillMaxWidth().padding(top = 8.dp), label = { Text("Value") }, singleLine = true, keyboardOptions = plainKeys)
            }
        },
        confirmButton = { TextButton(onClick = { onAdd(key, value) }, enabled = !there && Regex("[A-Za-z_]\\w*").matches(key)) { Text("Add") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FileSheet(e: ProjectEdit, onClose: () -> Unit, onOpen: (String) -> Unit) {
    val context = LocalContext.current
    var name by remember { mutableStateOf("") }
    val shown = e.files.filter { name.isBlank() || name.trim().lowercase() in it.path.lowercase() }
    val new = name.trim().takeIf { n -> n.isNotEmpty() && !n.startsWith("/") && !n.endsWith("/") && n.split('/').none { it.isEmpty() || it == "." || it == ".." } && e.files.none { it.path == n } }
    ModalBottomSheet(onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(true), containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.imePadding()) {
            Text("Files", Modifier.padding(horizontal = 24.dp), style = MaterialTheme.typography.headlineSmall)
            OutlinedTextField(
                name, { name = it }, Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp), singleLine = true, shape = RoundedCornerShape(16.dp),
                placeholder = { Text("Find a file, or name a new one", maxLines = 1) }, keyboardOptions = plainKeys,
            )
            LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
                items(shown, key = { it.path }) { f ->
                    Row(Modifier.fillMaxWidth().clickable { onOpen(f.path) }.padding(horizontal = 24.dp, vertical = 14.dp)) {
                        Text(f.path, Modifier.weight(1f).padding(end = 12.dp), maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                        Muted(Formatter.formatShortFileSize(context, f.size))
                    }
                }
                if (new != null) item { TextButton(onClick = { onOpen(new) }, Modifier.padding(start = 12.dp)) { Text("Create $new", maxLines = 1, overflow = TextOverflow.MiddleEllipsis) } }
                if (e.more) item { Muted("There are more files than fit here. The terminal shows all of them.", Modifier.padding(horizontal = 24.dp, vertical = 12.dp)) }
            }
        }
    }
}
