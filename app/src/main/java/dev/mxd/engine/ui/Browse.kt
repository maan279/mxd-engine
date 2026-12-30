package dev.mxd.engine.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.mxd.engine.core.AppPort
import dev.mxd.engine.core.Catalog
import dev.mxd.engine.core.Found
import dev.mxd.engine.core.ImageInfo
import dev.mxd.engine.core.RepoApp
import dev.mxd.engine.core.StoreApp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.TimeZone

private enum class Source(val label: String) { All("All"), Apps("Apps"), GitHub("GitHub"), Hub("Docker Hub") }

/** Sections of the "All" view stay this short. The chip of a source shows the rest. */
private const val FEW = 5

/** Everything that can be installed. Only shows what the engine can run. */
@Composable
internal fun BrowseScreen(m: Model) {
    var query by rememberSaveable { mutableStateOf("") }
    var source by rememberSaveable { mutableStateOf(Source.All) }
    var category by rememberSaveable { mutableStateOf<String?>(null) }
    var app by remember { mutableStateOf<StoreApp?>(null) }
    var repo by remember { mutableStateOf<RepoApp?>(null) }
    var links by remember { mutableStateOf(false) }
    val text = query.trim()
    val searching = text.length >= 2
    LaunchedEffect(Unit) { m.loadStore() }
    LaunchedEffect(text, source) {
        if (text.isNotEmpty()) delay(800)
        if (source == Source.GitHub && text.isEmpty() || searching && source in setOf(Source.All, Source.GitHub)) m.searchRepos(text)
        if (searching && source in setOf(Source.All, Source.Hub)) m.searchHub(text)
    }
    BackHandler { if (query.isNotEmpty()) query = "" else m.browsing = false }

    val words = text.lowercase().split(' ').filter { it.isNotEmpty() }
    fun fits(vararg texts: String) = words.all { w -> texts.any { w in it.lowercase() } }
    val tested = m.tools.filter { it.id !in m.projects && fits(it.name, it.summary) }
    val community = m.community
    val categories = remember(community) { community.flatMap { it.categories }.groupingBy { it }.eachCount().entries.filter { it.value >= 8 }.sortedByDescending { it.value }.map { it.key } }
    val apps = remember(community, words, category) { community.filter { (category == null || words.isNotEmpty() || category in it.categories) && fits(it.title, it.about) } }
    val repos = m.repos?.takeIf { it.query == text }
    val hub = m.hub?.takeIf { it.query == text }
    val all = source == Source.All
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
        item {
            Title("Browse") {
                IconButton(onClick = { links = true }) { Icon(Icons.Outlined.Tune, "Choose catalogs") }
                IconButton(onClick = { m.browsing = false }) { Icon(Icons.Outlined.Close, "Close") }
            }
        }
        item {
            OutlinedTextField(
                query, { query = it }, Modifier.fillMaxWidth().padding(horizontal = 24.dp), singleLine = true, shape = RoundedCornerShape(16.dp),
                placeholder = { Text("What do you need?", maxLines = 1) }, leadingIcon = { Icon(Icons.Outlined.Search, null) },
                trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Outlined.Close, "Clear") } },
            )
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Source.entries.forEach { s -> FilterChip(source == s, { source = s }, { Text(s.label) }) }
            }
        }
        if (all && tested.isNotEmpty()) {
            item { Heading("Tested on a phone", "Set up for you, with passwords made on your phone.") }
            items(tested, key = { "tool " + it.id }) { t -> ToolRow(m, t, null) }
        }
        if (source == Source.Apps || all && (words.isEmpty() || apps.isNotEmpty())) {
            item {
                Heading("Apps", when {
                    community.isNotEmpty() -> "${apps.size} that your phone can run, the most used first."
                    m.storeLoading -> "Loading the list. It takes a moment the first time."
                    else -> m.storeError?.let { "The list could not be loaded. $it" } ?: "No catalog is chosen."
                })
                if (community.isEmpty()) {
                    if (m.storeLoading) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp))
                    else FilledTonalButton(onClick = { m.loadStore(true) }, Modifier.padding(horizontal = 24.dp)) { Text("Try again") }
                } else if (words.isEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 24.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    categories.forEach { c -> FilterChip(category == c, { category = if (category == c) null else c }, { Text(c) }) }
                }
            }
            val some = if (all && (words.isNotEmpty() || category == null)) apps.take(if (words.isEmpty()) 12 else FEW) else apps
            items(some, key = { "app ${it.id} ${it.image ?: it.stack}" }) { a -> ResultRow(a.title, a.about.ifEmpty { a.note }, a.id in m.projects) { app = a } }
            if (some.size < apps.size) item { TextButton(onClick = { source = Source.Apps }, Modifier.padding(start = 12.dp)) { Text("Show all ${apps.size} apps") } }
        }
        if (source == Source.GitHub || all && searching) {
            item { Heading("GitHub", outcome(repos, "projects", if (searching) null else "Well-known projects that you can host yourself.")); Checking(repos) }
            val list = repos?.items.orEmpty()
            items(if (all) list.take(FEW) else list, key = { "repo " + it.repo }) { r -> ResultRow(r.name, r.about.ifEmpty { r.repo }, r.id in m.projects) { repo = r } }
            if (repos != null && !repos.searching) item {
                if (repos.error != null) FilledTonalButton(onClick = { m.searchRepos(text) }, Modifier.padding(horizontal = 24.dp)) { Text("Try again") }
                else if (all && list.size > FEW) TextButton(onClick = { source = Source.GitHub }, Modifier.padding(start = 12.dp)) { Text("Show all ${list.size} projects") }
                else TextButton(onClick = { m.searchRepos(text, more = true) }, Modifier.padding(start = 12.dp)) { Text("Look further") }
            }
        }
        if (source == Source.Hub || all && searching) {
            item { Heading("Docker Hub", if (!searching) "Type what you are looking for. Anyone can publish images there." else outcome(hub, "images", null)); Checking(hub) }
            val list = hub?.items.orEmpty()
            items(if (all) list.take(FEW) else list, key = { "hub " + it.title }) { a -> ResultRow(a.title, a.about.ifEmpty { a.note }, a.id in m.projects) { app = a } }
            if (all && list.size > FEW) item { TextButton(onClick = { source = Source.Hub }, Modifier.padding(start = 12.dp)) { Text("Show all ${list.size} images") } }
            if (hub?.error != null) item { FilledTonalButton(onClick = { m.searchHub(text) }, Modifier.padding(horizontal = 24.dp)) { Text("Try again") } }
        }
    }
    app?.let { a -> AppSheet(m, a, { app = null }) { file, env -> app = null; m.edit(a.id, mapOf("compose.yaml" to file, ProjectEdit.ENV to env), a.title) } }
    repo?.let { r -> RepoSheet(m, r) { repo = null } }
    if (links) CatalogDialog(m) { links = false }
}

/** Says what the search found and how much of it was left out. */
private fun outcome(f: Found<*>?, things: String, intro: String?): String = when {
    f == null -> "Searching"
    f.error != null -> f.error
    f.searching && f.waiting == 0 && f.items.isEmpty() -> "Searching"
    f.searching -> "Checking ${f.waiting} more"
    f.items.isEmpty() -> "Nothing here that your phone can run."
    else -> listOfNotNull(intro, "Your phone can run these.".takeIf { intro == null }, "${f.left} other $things were left out.".takeIf { f.left > 0 && intro == null }).joinToString(" ")
}

@Composable
private fun Checking(f: Found<*>?) { if (f == null || f.searching) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp)) }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RepoSheet(m: Model, r: RepoApp, onClose: () -> Unit) {
    var file by remember { mutableStateOf(false) }
    val uri = androidx.compose.ui.platform.LocalUriHandler.current
    ModalBottomSheet(onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(true), containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
            Text(r.name, style = MaterialTheme.typography.headlineSmall)
            Muted("${r.repo.substringBefore('/')} on GitHub, ${"%,d".format(r.stars)} stars", Modifier.padding(top = 4.dp))
            if (r.about.isNotEmpty()) Text(r.about, Modifier.padding(top = 12.dp))
            Muted(
                if (r.needs.builds) "Your phone can run it, but builds a part of it itself. That can take long and needs a good connection."
                else "Your phone can run it. Everything it needs is ready to download.", Modifier.padding(top = 12.dp),
            )
            r.needs.images.forEach { Text(it, Modifier.padding(top = 6.dp), fontFamily = FontFamily.Monospace, fontSize = 13.sp) }
            Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = { runCatching { uri.openUri("https://github.com/${r.repo}") } }) { Text("Open page") }
                FilledTonalButton(onClick = { file = !file }) { Text(if (file) "Hide file" else "Show file") }
            }
            if (file) SelectionContainer {
                Text(r.text.take(12_000), Modifier.horizontalScroll(rememberScrollState()).padding(top = 12.dp), fontFamily = FontFamily.Monospace, fontSize = 12.sp)
            }
            if (r.id in m.projects) {
                Muted("A project with this name is already there. You find it on Home.", Modifier.padding(top = 16.dp))
                Button(onClick = { onClose(); m.browsing = false; m.tab = Tab.Home }, Modifier.fillMaxWidth().padding(top = 12.dp).height(52.dp)) { Text("Show it on Home") }
            } else {
                Muted("Some projects want settings first. Its page says which. Only install what you trust.", Modifier.padding(top = 16.dp))
                OutlinedButton(onClick = { onClose(); m.installRepo(r, start = false) }, Modifier.fillMaxWidth().padding(top = 12.dp).height(52.dp)) { Text("Set it up first") }
                Button(onClick = { onClose(); m.installRepo(r) }, Modifier.fillMaxWidth().padding(top = 12.dp).height(52.dp)) { Text("Install") }
            }
        }
    }
}

@Composable
private fun Heading(text: String, detail: String, first: Boolean = false) =
    Column(Modifier.padding(start = 24.dp, end = 24.dp, top = if (first) 8.dp else 28.dp, bottom = 8.dp)) {
        Text(text, style = MaterialTheme.typography.titleLarge)
        Muted(detail)
    }

@Composable
private fun ResultRow(title: String, detail: String, installed: Boolean, onClick: () -> Unit) =
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 24.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(48.dp).clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh), contentAlignment = Alignment.Center) {
            Text(title.substringAfterLast('/').take(1).uppercase(), style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (installed) "Installed" else detail, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.Outlined.ChevronRight, null, tint = MaterialTheme.colorScheme.outline)
    }

/** What an app is, what it wants to know, and the button that installs it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppSheet(m: Model, a: StoreApp, onClose: () -> Unit, onReview: (String, String) -> Unit) {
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
                Button(onClick = { onClose(); m.browsing = false; m.tab = Tab.Home }, Modifier.fillMaxWidth().padding(top = 12.dp).height(52.dp)) { Text("Show it on Home") }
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
                            m.fetch(a.stack!!).onSuccess { onReview(it, a.env(answers)) }.onFailure { problem = "Could not download it. ${it.message}" }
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
