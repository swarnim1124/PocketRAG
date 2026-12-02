package dev.pocketrag

import android.app.Application
import android.os.Bundle
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments
import androidx.activity.viewModels
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.*
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.HiltAndroidApp
import dev.pocketrag.data.*
import dev.pocketrag.presentation.*
import androidx.compose.ui.graphics.vector.ImageVector
import io.noties.markwon.Markwon
import java.text.DateFormat
import java.time.Instant
import java.util.Date

@HiltAndroidApp
class PocketApplication : Application()

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    private val model by viewModels<PocketViewModel>()
    override fun onCreate(savedInstanceState: Bundle?) {
        val splash = installSplashScreen()
        super.onCreate(savedInstanceState)
        splash.setOnExitAnimationListener { provider ->
            provider.view.animate().alpha(0f).setDuration(220).withEndAction { provider.remove() }.start()
        }
        enableEdgeToEdge()
        setContent { PocketRag(model) }
    }
}

private val Light = lightColorScheme(
    primary = Color(0xFF176347), onPrimary = Color.White, primaryContainer = Color(0xFFD0F3DC),
    onPrimaryContainer = Color(0xFF12392A), surface = Color(0xFFF8FAF6),
    background = Color(0xFFF8FAF6), surfaceVariant = Color(0xFFE6EDE5),
    onSurface = Color(0xFF192820), onSurfaceVariant = Color(0xFF43564A)
)
private val Dark = darkColorScheme(
    primary = Color(0xFFA0DFB6), onPrimary = Color(0xFF103A27), primaryContainer = Color(0xFF24523C),
    onPrimaryContainer = Color(0xFFD9F9E3), surface = Color(0xFF111D17),
    background = Color(0xFF111D17), surfaceVariant = Color(0xFF25372C),
    onSurface = Color(0xFFE3EFE5), onSurfaceVariant = Color(0xFFBBCEBF)
)

private data class Tab(val name: String, val icon: ImageVector)
private val tabs = listOf(Tab("Home", Icons.Outlined.Home), Tab("Library", Icons.Outlined.Folder),
    Tab("Chat", Icons.Outlined.ChatBubbleOutline), Tab("Settings", Icons.Outlined.Settings))

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PocketRag(vm: PocketViewModel) {
    val config by vm.settings.collectAsStateWithLifecycle()
    val state by vm.state.collectAsStateWithLifecycle()
    val conversations by vm.conversations.collectAsStateWithLifecycle()
    val dark = when (config.theme) { "Dark" -> true; "Light" -> false; else -> isSystemInDarkTheme() }
    val nav = rememberNavController()
    val current by nav.currentBackStackEntryAsState()
    val page = current?.destination?.route ?: "Home"
    val snack = remember { SnackbarHostState() }
    var action by rememberSaveable { mutableStateOf("chat") }
    val picker = rememberLauncherForActivityResult(OpenMultipleDocuments()) { if (it.isNotEmpty()) vm.upload(it) }
    val upload: () -> Unit = {
        picker.launch(arrayOf("application/pdf", "text/plain",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document"))
    }
    fun go(destination: String) {
        nav.navigate(destination) { popUpTo("Home"); launchSingleTop = true }
    }
    LaunchedEffect(state.notice) {
        state.notice?.let { snack.showSnackbar(it); vm.dismiss() }
    }
    MaterialTheme(colorScheme = if (dark) Dark else Light) {
        Scaffold(
            snackbarHost = { SnackbarHost(snack) },
            topBar = {
                TopAppBar(title = {
                    Text(if (page == "Home") "PocketRAG" else page, fontWeight = FontWeight.SemiBold)
                }, actions = {
                    if (page == "Library") IconButton(vm::refreshNow) {
                        Icon(Icons.Outlined.Refresh, "Refresh library")
                    }
                    if (page == "Chat") IconButton({ vm.newChat(); action = "chat" }, enabled = !state.answering) {
                        Icon(Icons.Outlined.Add, "New conversation")
                    }
                })
            },
            bottomBar = {
                NavigationBar {
                    tabs.forEach { tab ->
                        NavigationBarItem(selected = page == tab.name, onClick = {
                            if (page != tab.name) { action = "chat"; go(tab.name) }
                        }, icon = { Icon(tab.icon, null) }, label = { Text(tab.name) })
                    }
                }
            }
        ) { padding ->
            NavHost(nav, "Home", Modifier.padding(padding).fillMaxSize()) {
                composable("Home") {
                    Home(state, conversations, upload, config.token.isNotBlank(), { go("Settings") }, { mode ->
                        vm.newChat()
                        action = mode
                        go(if (state.selected.isEmpty()) "Library" else "Chat")
                    }, { vm.open(it); action = "chat"; go("Chat") }, vm::remove)
                }
                composable("Library") {
                    Library(state, vm, upload, { ids ->
                        vm.newChat(ids); go("Chat")
                    })
                }
                composable("Chat") { ChatPanel(state, vm, action, { action = "chat" }, { go("Library") }) }
                composable("Settings") { SettingsPanel(config, state.busy, vm) }
            }
            if (state.busy) LinearProgressIndicator(Modifier.padding(top = padding.calculateTopPadding()).fillMaxWidth())
        }
    }
}

@Composable
private fun Home(
    state: ScreenState, history: List<Conversation>, upload: () -> Unit,
    connected: Boolean, connect: () -> Unit,
    start: (String) -> Unit, open: (Conversation) -> Unit, remove: (Conversation) -> Unit
) {
    var delete by remember { mutableStateOf<Conversation?>(null) }
    LazyColumn(contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier.fillMaxSize()) {
        item {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                shape = RoundedCornerShape(28.dp)) {
                Column(Modifier.fillMaxWidth().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(Icons.Outlined.AutoAwesome, null)
                    Text("Make sense of your documents", style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold)
                    Text("Ask questions, review sources, and turn reading into study material.")
                    Button(if (connected) upload else connect, enabled = !state.busy && !state.answering) {
                        Icon(if (connected) Icons.Outlined.FileUpload else Icons.Outlined.Settings, null)
                        Spacer(Modifier.width(8.dp))
                        Text(if (connected) "Upload documents" else "Connect backend")
                    }
                }
            }
        }
        item {
            Text("Quick actions", style = MaterialTheme.typography.titleLarge)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf("chat" to "Ask", "summary" to "Summarize", "notes" to "Study notes").forEach { (mode, label) ->
                    AssistChip(onClick = { start(mode) }, label = { Text(label) }, enabled = !state.answering)
                }
            }
        }
        item { Text("Recent documents", style = MaterialTheme.typography.titleLarge) }
        if (state.documents.isEmpty()) item { Text("Your uploaded documents will appear here.") }
        items(state.documents.take(3), key = { it.id }) { DocumentCard(it) }
        item { Text("Recent conversations", style = MaterialTheme.typography.titleLarge) }
        if (history.isEmpty()) item { Text("Your chats will be saved here.") }
        items(history, key = { it.id }) { entry ->
            Card(onClick = { open(entry) }, enabled = !state.answering, modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.ChatBubbleOutline, null)
                    Text(entry.title, Modifier.weight(1f).padding(12.dp), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    IconButton({ delete = entry }, enabled = !state.busy && !state.answering) {
                        Icon(Icons.Outlined.Delete, "Delete conversation")
                    }
                }
            }
        }
    }
    delete?.let { entry ->
        Confirm("Delete conversation?", entry.title, { delete = null }) { remove(entry); delete = null }
    }
}

@Composable
private fun DocumentCard(document: Document, controls: @Composable RowScope.() -> Unit = {}) {
    val date = runCatching {
        DateFormat.getDateInstance().format(Date.from(Instant.parse(document.uploadedAt)))
    }.getOrDefault(document.uploadedAt.take(10))
    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(when (document.type) {
                    "pdf" -> Icons.Outlined.PictureAsPdf
                    "docx" -> Icons.Outlined.Description
                    else -> Icons.Outlined.TextSnippet
                }, null, tint = MaterialTheme.colorScheme.primary)
                Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                    Text(document.name, maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
                    Text("${document.type.uppercase()} · ${android.text.format.Formatter.formatShortFileSize(androidx.compose.ui.platform.LocalContext.current, document.size)} · $date",
                        style = MaterialTheme.typography.bodySmall)
                }
                controls()
            }
            Text(document.status.replaceFirstChar { it.uppercase() }, style = MaterialTheme.typography.labelMedium)
            if (document.status == "queued" || document.status == "processing") {
                LinearProgressIndicator(progress = { document.progress / 100f }, modifier = Modifier.fillMaxWidth())
            }
            document.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }
}

@Composable
private fun Library(state: ScreenState, vm: PocketViewModel, upload: () -> Unit, start: (Set<String>) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var select by remember(state.conversation) { mutableStateOf(state.selected) }
    var rename by remember { mutableStateOf<Document?>(null) }
    var delete by remember { mutableStateOf<Document?>(null) }
    var name by remember { mutableStateOf("") }
    val ready = state.documents.filter { it.status == "ready" }.map { it.id }.toSet()
    val selected = select.intersect(ready)
    val visible = state.documents.filter { it.name.contains(query.trim(), ignoreCase = true) }
    val enabled = !state.busy && !state.answering
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            OutlinedTextField(query, { query = it; vm.clearSearch() }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text("Find documents") }, leadingIcon = { Icon(Icons.Outlined.Search, null) })
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(upload, enabled = enabled) { Text("Upload") }
                TextButton({ vm.search(query) }, enabled = enabled && query.isNotBlank()) { Text("Search contents") }
            }
            Button({ start(selected) }, enabled = selected.isNotEmpty() && enabled) {
                Text("Chat with ${selected.size} selected")
            }
        }
        state.matches?.let { matches ->
            item { Text("Passage matches", style = MaterialTheme.typography.titleMedium) }
            if (matches.isEmpty()) item { Text("No passages found.") }
            items(matches, key = { "match-${it.id}" }) { Citation(it) }
        }
        if (visible.isEmpty()) item {
            Text(if (state.documents.isEmpty()) "Upload a PDF, DOCX, or TXT to get started." else "No matching filenames.")
        }
        items(visible, key = { it.id }) { document ->
            DocumentCard(document) {
                Checkbox(document.id in selected,
                    { select = if (it) select + document.id else select - document.id },
                    enabled = document.id in ready && enabled)
                Box {
                    var menu by remember { mutableStateOf(false) }
                    IconButton({ menu = true }, enabled = enabled) { Icon(Icons.Outlined.MoreVert, "Document options") }
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem({ Text("Rename") }, { menu = false; rename = document; name = document.name })
                        DropdownMenuItem({ Text("Delete") }, { menu = false; delete = document })
                    }
                }
            }
        }
    }
    rename?.let { document ->
        AlertDialog(onDismissRequest = { rename = null }, title = { Text("Rename document") },
            text = { OutlinedTextField(name, { name = it }, singleLine = true, label = { Text("Filename") }) },
            confirmButton = {
                TextButton({ vm.rename(document.id, name.trim()); rename = null },
                    enabled = name.isNotBlank() && name.length <= 180) { Text("Save") }
            }, dismissButton = { TextButton({ rename = null }) { Text("Cancel") } })
    }
    delete?.let { document -> Confirm("Delete document?", document.name, { delete = null }) {
        vm.delete(document.id); delete = null
    } }
}

@Composable
private fun ChatPanel(state: ScreenState, vm: PocketViewModel, action: String, clearAction: () -> Unit, pick: () -> Unit) {
    var input by rememberSaveable(state.conversation) { mutableStateOf("") }
    var submitted by rememberSaveable(state.conversation) { mutableStateOf<String?>(null) }
    var sizeAtSubmission by rememberSaveable(state.conversation) { mutableIntStateOf(0) }
    val list = rememberLazyListState()
    LaunchedEffect(state.messages, state.answering) {
        val previous = submitted
        if (!state.answering && previous != null && state.messages.size > sizeAtSubmission &&
            state.messages.lastOrNull()?.role == "assistant" &&
            state.messages.getOrNull(state.messages.lastIndex - 1)?.text == previous.trim()) {
            if (input == previous) input = ""
            submitted = null
        }
    }
    val clipboard = LocalClipboardManager.current
    val available = state.selected.isNotEmpty() && state.selected.all { id ->
        state.documents.any { it.id == id && it.status == "ready" }
    }
    val canSend = available && !state.answering && !state.busy
    val count = 1 + state.messages.size + if (state.answering) 1 else 0
    LaunchedEffect(count) { if (count > 1) list.animateScrollToItem(count - 1) }
    LaunchedEffect(action, canSend) {
        if (canSend && action != "chat" && state.messages.isEmpty()) {
            vm.ask(if (action == "summary") "Summarize these documents" else "Create study notes", action)
            clearAction()
        }
    }
    Column(Modifier.fillMaxSize().imePadding().padding(horizontal = 16.dp)) {
        val names = state.documents.filter { it.id in state.selected }.joinToString { it.name }
        AssistChip(onClick = pick, label = {
            Text(if (available) names else "Select ready documents", maxLines = 1, overflow = TextOverflow.Ellipsis)
        }, leadingIcon = { Icon(Icons.Outlined.FolderOpen, null) })
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list,
            verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(vertical = 10.dp)) {
            item {
                if (state.messages.isEmpty()) {
                    Text("Ask your documents", style = MaterialTheme.typography.headlineSmall)
                    Text("Answers include passages you can check against the source.")
                    TextButton({ vm.ask("What are the key points?") }, enabled = canSend) { Text("What are the key points?") }
                    TextButton({ vm.ask("Summarize these documents", "summary") }, enabled = canSend) { Text("Summarize") }
                    TextButton({ vm.ask("Create study notes", "notes") }, enabled = canSend) { Text("Create study notes") }
                    TextButton({ vm.ask("Generate a quiz", "quiz") }, enabled = canSend) { Text("Generate a quiz") }
                }
            }
            items(state.messages.size) { index ->
                val turn = state.messages[index]
                val user = turn.role == "user"
                Column(Modifier.fillMaxWidth(), horizontalAlignment = if (user) Alignment.End else Alignment.Start) {
                    Surface(shape = RoundedCornerShape(20.dp), modifier = Modifier.widthIn(max = 630.dp),
                        color = if (user) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (user) Text(turn.text) else Markdown(turn.text)
                            turn.sources.forEachIndexed { i, source -> Citation(source, i + 1) }
                        }
                    }
                    if (!user) Row {
                        TextButton({ clipboard.setText(AnnotatedString(turn.text)) }) { Text("Copy") }
                        if (index == state.messages.lastIndex && index > 0) {
                            TextButton({
                                val prompt = state.messages[index - 1].text
                                val mode = state.messages[index - 1].mode
                                vm.ask(prompt, mode, regenerate = true)
                            }, enabled = canSend) { Text("Regenerate") }
                        }
                    }
                }
            }
            if (state.answering) item {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Text("Reading source passages…")
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(input, { if (it.length <= 4000) input = it },
                Modifier.weight(1f), placeholder = { Text("Ask a question") }, shape = RoundedCornerShape(24.dp),
                maxLines = 4)
            IconButton(onClick = {
                submitted = input
                sizeAtSubmission = state.messages.size
                vm.ask(input)
            }, enabled = canSend && input.isNotBlank()) {
                Icon(Icons.Outlined.Send, "Send question")
            }
        }
    }
}

@Composable
private fun Citation(source: Source, number: Int? = null) {
    var expanded by remember(source.id, source.excerpt) { mutableStateOf(false) }
    OutlinedCard(onClick = { expanded = !expanded }, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(listOfNotNull(number?.let { "[$it]" }, source.name, source.page?.let { "Page $it" })
                .joinToString(" · "), style = MaterialTheme.typography.labelLarge)
            AnimatedVisibility(expanded) { Text(source.excerpt, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

@Composable
private fun Markdown(text: String) {
    val color = MaterialTheme.colorScheme.onSurface.toArgb()
    AndroidView(factory = { context ->
        TextView(context).apply { textSize = 16f; setTextIsSelectable(true) }
    }, update = { view ->
        view.setTextColor(color)
        Markwon.create(view.context).setMarkdown(view, text)
        view.movementMethod = null
    })
}

@Composable
private fun SettingsPanel(config: Settings, busy: Boolean, vm: PocketViewModel) {
    var address by rememberSaveable(config.url) { mutableStateOf(config.url) }
    var token by remember(config.token) { mutableStateOf(config.token) }
    var confirm by remember { mutableStateOf(false) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Text("Appearance", style = MaterialTheme.typography.titleLarge) }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("System", "Light", "Dark").forEach { style ->
                    FilterChip(style == config.theme, { vm.setTheme(style) }, { Text(style) })
                }
            }
        }
        item { Text("Backend connection", style = MaterialTheme.typography.titleLarge) }
        item {
            OutlinedTextField(address, { address = it }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text("Backend URL") })
        }
        item {
            OutlinedTextField(token, { token = it }, Modifier.fillMaxWidth(), singleLine = true,
                label = { Text("Access token") }, visualTransformation = PasswordVisualTransformation())
        }
        item { Button({ vm.connect(address, token) }, enabled = !busy && address.isNotBlank() && token.isNotBlank()) {
            Text("Test and save connection")
        } }
        item { HorizontalDivider() }
        item { OutlinedButton({ confirm = true }, enabled = !busy) { Text("Clear conversation history") } }
        item { Text("About PocketRAG", style = MaterialTheme.typography.titleLarge) }
        item { Text("Version 1.0 · A document assistant with local chat history and source citations.") }
    }
    if (confirm) Confirm("Clear conversation history?", "This deletes conversations saved on this device.",
        { confirm = false }) { vm.clearHistory(); confirm = false }
}

@Composable
private fun Confirm(title: String, detail: String, close: () -> Unit, accept: () -> Unit) {
    AlertDialog(onDismissRequest = close, title = { Text(title) }, text = { Text(detail) },
        confirmButton = { TextButton(accept) { Text("Delete") } },
        dismissButton = { TextButton(close) { Text("Cancel") } })
}
