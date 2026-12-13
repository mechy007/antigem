package ai.antigem.ui.workspace

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.runtime.mutableFloatStateOf
import kotlin.math.roundToInt
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Assignment
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Chat
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.Notes
import androidx.compose.material.icons.outlined.Send
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ai.antigem.data.teams.ChatKind
import ai.antigem.data.teams.TeamCore
import ai.antigem.data.teams.tasks.TaskEngine
import ai.antigem.data.workspace.WorkspaceNote
import ai.antigem.data.workspace.WorkspaceCanvasPosition
import ai.antigem.data.workspace.WorkspaceStore
import ai.antigem.domain.model.Conversation
import ai.antigem.ui.chat.ChatViewModel
import coil.compose.AsyncImage
import androidx.compose.ui.layout.ContentScale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * AntiGem's primary workspace surface. It is a native Compose screen sharing the existing chat,
 * attachment, project, and Teams runtime rather than launching a second app or embedding Morphy.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WorkspaceScreen(
    viewModel: ChatViewModel,
    onOpenChat: () -> Unit,
    onOpenTeams: () -> Unit,
    onOpenIde: () -> Unit,
    onOpenTerminal: () -> Unit,
    onOpenBrowser: () -> Unit,
    onOpenNotes: () -> Unit,
    onOpenFiles: () -> Unit,
    onOpenRun: () -> Unit,
    isActive: Boolean = true
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val notes by WorkspaceStore.notes.collectAsState()
    val canvasPositions by WorkspaceStore.canvasPositions.collectAsState()
    val members by TeamCore.members.collectAsState()
    val teams by TeamCore.teams.collectAsState()
    val teamVersion by TeamCore.version.collectAsState()
    val teamWorking = remember(members, teamVersion) { members.associate { it.id to TeamCore.isWorking(it.id) } }
    val conversations by viewModel.conversations.collectAsState()
    val currentConversation by viewModel.currentConversation.collectAsState()
    val isUploading by viewModel.isUploadingAttachment.collectAsState()
    var prompt by rememberSaveable { mutableStateOf("") }
    val attachments by viewModel.attachments.collectAsState()
    val attachmentProgress by viewModel.attachmentProgress.collectAsState()
    var noteDialogOpen by rememberSaveable { mutableStateOf(false) }
    var editingNoteId by rememberSaveable { mutableStateOf<String?>(null) }
    var noteTitle by rememberSaveable { mutableStateOf("") }
    var noteBody by rememberSaveable { mutableStateOf("") }
    var taskDialogOpen by rememberSaveable { mutableStateOf(false) }
    var taskTarget by rememberSaveable { mutableStateOf("") }
    var taskTitle by rememberSaveable { mutableStateOf("") }
    var taskBrief by rememberSaveable { mutableStateOf("") }
    var taskDoneWhen by rememberSaveable { mutableStateOf("") }
    var taskError by rememberSaveable { mutableStateOf<String?>(null) }
    var workspaceError by rememberSaveable { mutableStateOf<String?>(null) }
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(context) { WorkspaceStore.initialize(context) }
    LaunchedEffect(workspaceError, isActive) {
        val message = workspaceError
        if (isActive && message != null) {
            snackbarHostState.showSnackbar(message)
            if (workspaceError == message) workspaceError = null
        }
    }

    val attachmentPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> ->
        if (uris.isNotEmpty()) viewModel.addAttachmentsFromUris(uris, context)
    }

    fun editNote(note: WorkspaceNote?) {
        editingNoteId = note?.id
        noteTitle = note?.title.orEmpty()
        noteBody = note?.body.orEmpty()
        noteDialogOpen = true
    }

    val projectLabel = currentConversation?.workspaceUri
        ?.takeIf { it.isNotBlank() }
        ?.let { runCatching { ai.antigem.data.remote.HostFileUri.name(it) }.getOrNull() }
        ?.takeIf { it.isNotBlank() }
        ?: "No project selected"
    val recentConversations = conversations.take(4)

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("AntiGem Workspace", fontWeight = FontWeight.SemiBold)
                        Text(
                            text = projectLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                },
                actions = {
                    IconButton(onClick = onOpenTeams) {
                        Icon(Icons.Outlined.Groups, contentDescription = "Open Teams")
                    }
                    IconButton(onClick = onOpenChat) {
                        Icon(Icons.Outlined.Chat, contentDescription = "Open chat")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        },
        bottomBar = {
            Surface(
                tonalElevation = 3.dp,
                color = MaterialTheme.colorScheme.surface
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                ) {
                    if (attachments.isNotEmpty() || isUploading) {
                        Text(
                            text = if (isUploading) "Preparing attachments…" else "${attachments.size} attachment(s) ready",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier.padding(start = 8.dp, bottom = 4.dp)
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            attachments.forEach { attachment ->
                                ElevatedCard(shape = RoundedCornerShape(14.dp)) {
                                    Row(
                                        modifier = Modifier.padding(start = 8.dp, end = 2.dp, top = 4.dp, bottom = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        if (attachment.isImage && !attachment.localUri.isNullOrBlank()) {
                                            AsyncImage(
                                                model = Uri.parse(attachment.localUri),
                                                contentDescription = "Preview of ${attachment.name}",
                                                modifier = Modifier.size(44.dp).clip(RoundedCornerShape(8.dp)),
                                                contentScale = ContentScale.Crop
                                            )
                                        } else {
                                            Surface(
                                                color = MaterialTheme.colorScheme.secondaryContainer,
                                                shape = RoundedCornerShape(8.dp),
                                                modifier = Modifier.size(44.dp)
                                            ) {
                                                Box(contentAlignment = Alignment.Center) {
                                                    Icon(Icons.Outlined.AttachFile, contentDescription = null)
                                                }
                                            }
                                        }
                                        Spacer(Modifier.width(8.dp))
                                        Column(Modifier.widthIn(max = 150.dp)) {
                                            Text(
                                                attachment.name,
                                                style = MaterialTheme.typography.labelMedium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            val progress = attachmentProgress[attachment.id]
                                            Text(
                                                when {
                                                    progress != null -> "Uploading ${(progress * 100).toInt()}%"
                                                    attachment.isImage -> "Image · ${attachment.mimeType ?: "image"}"
                                                    attachment.isAudio -> "Audio · ${attachment.mimeType ?: "audio"}"
                                                    else -> attachment.mimeType ?: "File"
                                                },
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        IconButton(onClick = { viewModel.removeAttachment(attachment.id) }) {
                                            Icon(Icons.Outlined.Delete, contentDescription = "Remove ${attachment.name}")
                                        }
                                    }
                                }
                            }
                        }
                    }
                    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        IconButton(onClick = { attachmentPicker.launch(arrayOf("*/*")) }) {
                            Icon(Icons.Outlined.AttachFile, contentDescription = "Attach photos, audio, video or documents")
                        }
                        OutlinedTextField(
                            value = prompt,
                            onValueChange = { prompt = it },
                            modifier = Modifier.weight(1f),
                            placeholder = { Text("Give your agents a task…") },
                            minLines = 1,
                            maxLines = 4,
                            shape = RoundedCornerShape(22.dp)
                        )
                        IconButton(
                            enabled = (prompt.isNotBlank() || attachments.isNotEmpty()) && currentConversation?.readOnly != true,
                            onClick = {
                                val message = prompt.trim().ifBlank { "Please review the attached files." }
                                scope.launch {
                                    if (viewModel.currentConversation.value == null) {
                                        viewModel.startNewChat()
                                        kotlinx.coroutines.withTimeoutOrNull(8_000L) {
                                            viewModel.currentConversation.first { it != null }
                                        }
                                    }
                                    if (viewModel.currentConversation.value != null) {
                                        viewModel.sendMessage(message)
                                        prompt = ""
                                        onOpenChat()
                                    } else {
                                        ai.antigem.ui.components.AppToastHelper.showToast(
                                            "No agent chat is ready. Open Chat and select an available agent first.",
                                            ai.antigem.ui.components.ChatToastType.ERROR
                                        )
                                    }
                                }
                            }
                        ) {
                            Icon(Icons.Outlined.Send, contentDescription = "Send task to current agent")
                        }
                    }
                    Text(
                        "Uses your current provider session and AntiGem's normal attachment handling.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 8.dp, top = 4.dp)
                    )
                }
            }
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                start = 16.dp, end = 16.dp, top = 12.dp, bottom = 20.dp
            ),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer
                    ),
                    shape = RoundedCornerShape(24.dp)
                ) {
                    Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("One place for your work", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        Text(
                            "Chats, agents, project files, notes and tools live together. Start with one task or continue an existing conversation.",
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(modifier = Modifier.weight(1f), onClick = onOpenChat) {
                                    Icon(Icons.Outlined.Chat, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Open chat", maxLines = 1)
                                }
                                OutlinedButton(modifier = Modifier.weight(1f), onClick = { editNote(null) }) {
                                    Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("New note", maxLines = 1)
                                }
                            }
                            OutlinedButton(
                                modifier = Modifier.fillMaxWidth(),
                                onClick = {
                                    taskTarget = TeamCore.teams.value.firstOrNull()?.name
                                        ?: TeamCore.members.value.firstOrNull()?.name.orEmpty()
                                    taskTitle = ""
                                    taskBrief = prompt
                                    taskDoneWhen = ""
                                    taskError = null
                                    taskDialogOpen = true
                                }
                            ) {
                                Icon(Icons.Outlined.Assignment, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Delegate task", maxLines = 1)
                            }
                        }
                    }
                }
            }

            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Project canvas", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.weight(1f))
                        Text("Drag card headers · swipe sideways", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                    ) {
                        Box(
                            modifier = Modifier
                                .width(680.dp)
                                .height(500.dp)
                                .clip(RoundedCornerShape(22.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
                        ) {
                            CanvasCard(
                                id = "chat",
                                title = "Chat workspace",
                                subtitle = "Current provider session",
                                position = canvasPositions["chat"] ?: WorkspaceCanvasPosition("chat", 16, 16),
                                onMove = { WorkspaceStore.saveCanvasPosition(it) },
                                onMoveFailed = { error -> workspaceError = "Could not save canvas position: ${error.message ?: "storage error"}" }
                            ) {
                                Text(
                                    "Continue a conversation or give the active agent a multimodal task.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                TextButton(onClick = onOpenChat) { Text("Open chat") }
                            }
                            CanvasCard(
                                id = "team",
                                title = "AI team",
                                subtitle = "${members.size} members · ${teams.size} teams",
                                position = canvasPositions["team"] ?: WorkspaceCanvasPosition("team", 350, 16),
                                onMove = { WorkspaceStore.saveCanvasPosition(it) },
                                onMoveFailed = { error -> workspaceError = "Could not save canvas position: ${error.message ?: "storage error"}" }
                            ) {
                                Text(
                                    "${members.count { teamWorking[it.id] == true }} working · ${members.count { teamWorking[it.id] != true && !it.paused }} available",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                members.take(2).forEach { member ->
                                    Text(
                                        "${member.name} · ${TeamCore.stateLine(member.id)}",
                                        style = MaterialTheme.typography.labelSmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                TextButton(onClick = onOpenTeams) { Text("Open Teams") }
                            }
                            CanvasCard(
                                id = "recent",
                                title = "Recent chats",
                                subtitle = "Pick up where you left off",
                                position = canvasPositions["recent"] ?: WorkspaceCanvasPosition("recent", 16, 250),
                                onMove = { WorkspaceStore.saveCanvasPosition(it) },
                                onMoveFailed = { error -> workspaceError = "Could not save canvas position: ${error.message ?: "storage error"}" }
                            ) {
                                if (recentConversations.isEmpty()) {
                                    Text("No conversations yet.", style = MaterialTheme.typography.bodySmall)
                                } else {
                                    recentConversations.take(2).forEach { conversation ->
                                        TextButton(
                                            onClick = {
                                                viewModel.selectConversation(conversation.id, conversation.agent)
                                                onOpenChat()
                                            }
                                        ) {
                                            Text(
                                                conversation.title.ifBlank { conversation.agent.name },
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                            }
                            CanvasCard(
                                id = "notes",
                                title = "Project notes",
                                subtitle = "${notes.size} saved notes",
                                position = canvasPositions["notes"] ?: WorkspaceCanvasPosition("notes", 350, 250),
                                onMove = { WorkspaceStore.saveCanvasPosition(it) },
                                onMoveFailed = { error -> workspaceError = "Could not save canvas position: ${error.message ?: "storage error"}" }
                            ) {
                                val latest = notes.firstOrNull()
                                Text(
                                    latest?.title ?: "Keep decisions and useful context here.",
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                TextButton(onClick = { editNote(latest) }) { Text(if (latest == null) "Create note" else "Edit latest") }
                            }
                        }
                    }
                }
            }

            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Workspace tools", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        WorkspaceAction("Teams", Icons.Outlined.Groups, onOpenTeams)
                        WorkspaceAction("Code", Icons.Outlined.Code, onOpenIde)
                        WorkspaceAction("Terminal", Icons.Outlined.Terminal, onOpenTerminal)
                        WorkspaceAction("Browser", Icons.Outlined.Public, onOpenBrowser)
                        WorkspaceAction("Notes", Icons.Outlined.Notes, onOpenNotes)
                        WorkspaceAction("Files", Icons.Outlined.FolderOpen, onOpenFiles)
                        WorkspaceAction("Runs", Icons.Outlined.Send, onOpenRun)
                    }
                }
            }

            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Your AI team", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = onOpenTeams) { Text("Manage") }
                    }
                    ElevatedCard(shape = RoundedCornerShape(20.dp)) {
                        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (members.isEmpty()) {
                                Text(
                                    "No team members are configured yet. Configure members in Teams to see their live status here.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            } else {
                                Text(
                                    "${members.size} member(s) · ${teams.size} team(s) · ${members.count { teamWorking[it.id] == true }} working",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                members.take(6).forEach { member ->
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Surface(
                                            shape = RoundedCornerShape(50),
                                            color = if (teamWorking[member.id] == true)
                                                MaterialTheme.colorScheme.primaryContainer
                                            else MaterialTheme.colorScheme.surfaceVariant,
                                            modifier = Modifier.size(34.dp)
                                        ) {
                                            Box(contentAlignment = Alignment.Center) {
                                                Text(member.name.take(1).uppercase(), fontWeight = FontWeight.Bold)
                                            }
                                        }
                                        Spacer(Modifier.width(10.dp))
                                        Column(Modifier.weight(1f)) {
                                            Text(member.name, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Text(
                                                listOf(member.role, member.agent, TeamCore.stateLine(member.id))
                                                    .filter { it.isNotBlank() }.joinToString(" · "),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                                if (members.size > 6) {
                                    Text("And ${members.size - 6} more…", style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                }
            }

            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Recent conversations", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = onOpenChat) { Text("All chats") }
                    }
                    if (recentConversations.isEmpty()) {
                        Text("Your recent chats will appear here.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        recentConversations.forEach { conversation ->
                            RecentConversationCard(
                                conversation = conversation,
                                onClick = {
                                    viewModel.selectConversation(conversation.id, conversation.agent)
                                    onOpenChat()
                                }
                            )
                        }
                    }
                }
            }

            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Workspace notes", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = { editNote(null) }) {
                        Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Add")
                    }
                }
            }
            if (notes.isEmpty()) {
                item {
                    Text(
                        "No notes yet. Create a note to keep decisions, prompts and project context beside your agents.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                items(notes, key = { it.id }) { note ->
                    ElevatedCard(shape = RoundedCornerShape(18.dp)) {
                        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(note.title, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                                IconButton(onClick = { editNote(note) }) {
                                    Icon(Icons.Outlined.Edit, contentDescription = "Edit note")
                                }
                                IconButton(onClick = {
                                    scope.launch {
                                        try {
                                            WorkspaceStore.deleteNote(note.id)
                                        } catch (cancelled: CancellationException) {
                                            throw cancelled
                                        } catch (error: Exception) {
                                            workspaceError = "Could not delete note: ${error.message ?: "storage error"}"
                                        }
                                    }
                                }) {
                                    Icon(Icons.Outlined.Delete, contentDescription = "Delete note")
                                }
                            }
                            Text(
                                note.body.ifBlank { "Empty note" },
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 5,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
            item {
                Text(
                    "Notes are stored in AntiGem's private app storage. Provider credentials and private-space secrets are not copied into the workspace.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }

    if (taskDialogOpen) {
        AlertDialog(
            onDismissRequest = { taskDialogOpen = false },
            title = { Text("Delegate a task") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "Assign a task to a team or member. The existing AntiGem Teams task engine handles dispatch, dependencies, reviews and failure states.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = taskTarget,
                        onValueChange = { taskTarget = it },
                        label = { Text("Team or member") },
                        singleLine = true
                    )
                    Text(
                        "Available teams: " + TeamCore.teams.value.joinToString { it.name }.ifBlank { "none configured" },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = taskTitle,
                        onValueChange = { taskTitle = it.take(60) },
                        label = { Text("Task title") },
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = taskBrief,
                        onValueChange = { taskBrief = it.take(8_000) },
                        label = { Text("Task brief") },
                        minLines = 3,
                        maxLines = 6
                    )
                    OutlinedTextField(
                        value = taskDoneWhen,
                        onValueChange = { taskDoneWhen = it.take(1_000) },
                        label = { Text("Completion conditions (optional)") },
                        minLines = 1,
                        maxLines = 3
                    )
                    taskError?.let {
                        Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val target = taskTarget.trim()
                        val team = TeamCore.teams.value.firstOrNull {
                            it.id == target || it.name.replace(" ", "").equals(target.removePrefix("@").replace(" ", ""), true)
                        }
                        val person = TeamCore.members.value.firstOrNull {
                            it.id == target || it.name.equals(target.removePrefix("@"), true)
                        }
                        val ownerTeam = team?.id ?: person?.teams?.firstOrNull()
                        val teamChat = ownerTeam?.let { id ->
                            TeamCore.chats().firstOrNull { it.kind == ChatKind.TEAM && it.teamId == id }?.id
                        }
                        TaskEngine.create(
                            TaskEngine.NewTask(
                                requester = "user",
                                requesterSession = null,
                                to = target,
                                title = taskTitle,
                                brief = taskBrief,
                                doneWhen = taskDoneWhen.takeIf { it.isNotBlank() },
                                cardChat = teamChat,
                                userWords = taskBrief
                            )
                        ).onSuccess { task ->
                            taskDialogOpen = false
                            ai.antigem.ui.components.AppToastHelper.showToast(
                                "Task #${task.num} accepted by the Teams task engine.",
                                ai.antigem.ui.components.ChatToastType.INFO
                            )
                            onOpenTeams()
                        }.onFailure { error ->
                            taskError = error.message ?: "The task could not be created."
                        }
                    },
                    enabled = taskTarget.isNotBlank() && taskBrief.isNotBlank()
                ) { Text("Assign task") }
            },
            dismissButton = {
                TextButton(onClick = { taskDialogOpen = false }) { Text("Cancel") }
            }
        )
    }

    if (noteDialogOpen) {
        AlertDialog(
            onDismissRequest = { noteDialogOpen = false },
            title = { Text(if (editingNoteId == null) "New workspace note" else "Edit workspace note") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = noteTitle,
                        onValueChange = { noteTitle = it.take(120) },
                        label = { Text("Title") },
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = noteBody,
                        onValueChange = { noteBody = it.take(30_000) },
                        label = { Text("Note") },
                        minLines = 4,
                        maxLines = 8
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        scope.launch {
                            try {
                                WorkspaceStore.saveNote(editingNoteId, noteTitle, noteBody)
                                noteDialogOpen = false
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (error: Exception) {
                                workspaceError = "Could not save note: ${error.message ?: "storage error"}"
                            }
                        }
                    },
                    enabled = noteTitle.isNotBlank() || noteBody.isNotBlank()
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { noteDialogOpen = false }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun CanvasCard(
    id: String,
    title: String,
    subtitle: String,
    position: WorkspaceCanvasPosition,
    onMove: suspend (WorkspaceCanvasPosition) -> Unit,
    onMoveFailed: (Exception) -> Unit,
    content: @Composable ColumnScope.() -> Unit
) {
    val density = LocalDensity.current
    val cardScope = rememberCoroutineScope()
    var x by remember(id) { mutableFloatStateOf(position.x.toFloat()) }
    var y by remember(id) { mutableFloatStateOf(position.y.toFloat()) }
    var dragging by remember(id) { mutableStateOf(false) }

    LaunchedEffect(position.x, position.y) {
        if (!dragging) {
            x = position.x.toFloat()
            y = position.y.toFloat()
        }
    }

    ElevatedCard(
        modifier = Modifier
            .offset(x = x.dp, y = y.dp)
            .width(310.dp),
        shape = RoundedCornerShape(18.dp)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .pointerInput(id) {
                        detectDragGestures(
                            onDragStart = { dragging = true },
                            onDragEnd = {
                                val saved = WorkspaceCanvasPosition(
                                    id = id,
                                    x = x.roundToInt().coerceIn(0, 370),
                                    y = y.roundToInt().coerceIn(0, 300)
                                )
                                cardScope.launch {
                                    try {
                                        onMove(saved)
                                    } catch (cancelled: CancellationException) {
                                        throw cancelled
                                    } catch (error: Exception) {
                                        x = position.x.toFloat()
                                        y = position.y.toFloat()
                                        onMoveFailed(error)
                                    } finally {
                                        dragging = false
                                    }
                                }
                            },
                            onDragCancel = { dragging = false }
                        ) { change, dragAmount ->
                            change.consume()
                            x = (x + dragAmount.x / density.density).coerceIn(0f, 370f)
                            y = (y + dragAmount.y / density.density).coerceIn(0f, 300f)
                        }
                    },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("⠿", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(end = 8.dp))
                Column(Modifier.weight(1f)) {
                    Text(title, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(subtitle, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Text("Drag", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            content()
        }
    }
}

@Composable
private fun WorkspaceAction(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit
) {
    OutlinedButton(onClick = onClick, shape = RoundedCornerShape(16.dp)) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(6.dp))
        Text(label)
    }
}

@Composable
private fun RecentConversationCard(
    conversation: Conversation,
    onClick: () -> Unit
) {
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.size(38.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.Chat, contentDescription = null)
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    conversation.title.ifBlank { "Untitled conversation" },
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    conversation.agent.name,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text("Open", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        }
    }
}
