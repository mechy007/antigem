package ai.antigem.ui.workspace

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Divider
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
import ai.antigem.data.teams.Access
import ai.antigem.data.teams.collaboration.WorkspaceCollaboration
import ai.antigem.ui.workspace.ProjectRunsSection
import ai.antigem.data.teams.tasks.TaskEngine
import ai.antigem.data.workspace.WorkspaceNote
import ai.antigem.data.workspace.WorkspaceCanvasPosition
import ai.antigem.data.workspace.WorkspaceStore
import ai.antigem.domain.model.Conversation
import ai.antigem.i18n.L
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
    val storeLoadError by WorkspaceStore.loadError.collectAsState()
    val members by TeamCore.members.collectAsState()
    val teams by TeamCore.teams.collectAsState()
    val teamVersion by TeamCore.version.collectAsState()
    val teamWorking = remember(members, teamVersion) { members.associate { it.id to TeamCore.isWorking(it.id) } }
    val collaboration by WorkspaceCollaboration.state.collectAsState()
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
    var collaborationDialogOpen by rememberSaveable { mutableStateOf(false) }
    var collaborationObjective by rememberSaveable { mutableStateOf("") }
    var selectedCollaborationMembers by remember { mutableStateOf<Set<String>>(emptySet()) }
    var taskTarget by rememberSaveable { mutableStateOf("") }
    var taskTitle by rememberSaveable { mutableStateOf("") }
    var taskBrief by rememberSaveable { mutableStateOf("") }
    var taskDoneWhen by rememberSaveable { mutableStateOf("") }
    var taskError by rememberSaveable { mutableStateOf<String?>(null) }
    var workspaceError by rememberSaveable { mutableStateOf<String?>(null) }
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(context) {
        WorkspaceStore.initialize(context)?.let {
            workspaceError = L.workspace.main.couldNotSaveCanvas(it.message ?: L.workspace.main.storageError)
        }
        runCatching { WorkspaceCollaboration.initialize(context) }
            .onFailure { workspaceError = L.workspace.main.collaborationError(it.message ?: L.workspace.main.storageError) }
    }
    LaunchedEffect(storeLoadError) {
        storeLoadError?.let { workspaceError = L.workspace.main.workspaceRestoreFailed(it) }
    }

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
        ?: L.workspace.main.noProjectSelected
    val recentConversations = conversations.take(4)

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(L.workspace.main.antiGemWorkspace, fontWeight = FontWeight.SemiBold)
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
                        Icon(Icons.Outlined.Groups, contentDescription = L.workspace.main.openTeams)
                    }
                    IconButton(onClick = onOpenChat) {
                        Icon(Icons.Outlined.Chat, contentDescription = L.workspace.main.openChat)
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
                            text = if (isUploading) L.workspace.main.preparingAttachments else L.workspace.main.attachmentsReady(attachments.size),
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
                                                contentDescription = L.workspace.main.previewOf(attachment.name),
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
                                                    progress != null -> L.workspace.main.uploadingPercent((progress * 100).toInt())
                                                    attachment.isImage -> L.workspace.main.imageType(attachment.mimeType ?: "image")
                                                    attachment.isAudio -> L.workspace.main.audioType(attachment.mimeType ?: "audio")
                                                    else -> attachment.mimeType ?: L.workspace.main.file
                                                },
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        IconButton(onClick = { viewModel.removeAttachment(attachment.id) }) {
                                            Icon(Icons.Outlined.Delete, contentDescription = L.workspace.main.removeAttachment(attachment.name))
                                        }
                                    }
                                }
                            }
                        }
                    }
                    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        IconButton(onClick = { attachmentPicker.launch(arrayOf("*/*")) }) {
                            Icon(Icons.Outlined.AttachFile, contentDescription = L.workspace.main.attachFiles)
                        }
                        OutlinedTextField(
                            value = prompt,
                            onValueChange = { prompt = it },
                            modifier = Modifier.weight(1f),
                            placeholder = { Text(L.workspace.main.giveAgentsTask) },
                            minLines = 1,
                            maxLines = 4,
                            shape = RoundedCornerShape(22.dp)
                        )
                        IconButton(
                            enabled = (prompt.isNotBlank() || attachments.isNotEmpty()) && !isUploading && currentConversation?.readOnly != true,
                            onClick = {
                                val message = prompt.trim().ifBlank { L.workspace.main.pleaseReviewAttachments }
                                scope.launch {
                                    if (viewModel.currentConversation.value == null) {
                                        viewModel.startNewChat()
                                        kotlinx.coroutines.withTimeoutOrNull(8_000L) {
                                            viewModel.currentConversation.first { it != null }
                                        }
                                    }
                                    if (viewModel.currentConversation.value != null && viewModel.isUploadingAttachment.value) {
                                        workspaceError = L.workspace.main.preparingAttachments
                                    } else if (viewModel.currentConversation.value != null) {
                                        viewModel.sendMessage(message)
                                        prompt = ""
                                        onOpenChat()
                                    } else {
                                        workspaceError = L.workspace.main.noAgentChatReady
                                    }
                                }
                            }
                        ) {
                            Icon(Icons.Outlined.Send, contentDescription = L.workspace.main.sendTaskCurrentAgent)
                        }
                    }
                    Text(
                        L.workspace.main.usesCurrentProviderSession,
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
                        Text(L.workspace.main.onePlaceForWork, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        Text(
                            L.workspace.main.workspaceDescription,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(modifier = Modifier.weight(1f), onClick = onOpenChat) {
                                    Icon(Icons.Outlined.Chat, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(L.workspace.main.openChat, maxLines = 1)
                                }
                                OutlinedButton(modifier = Modifier.weight(1f), onClick = { editNote(null) }) {
                                    Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(L.workspace.main.newNote, maxLines = 1)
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
                                Text(L.workspace.main.delegateTask, maxLines = 1)
                            }
                        }
                    }
                }
            }

            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(L.workspace.main.projectCanvas, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.weight(1f))
                        Text(L.workspace.main.dragCanvasHelp, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
                                title = L.workspace.main.chatWorkspace,
                                subtitle = L.workspace.main.currentProviderSession,
                                position = canvasPositions["chat"] ?: WorkspaceCanvasPosition("chat", 16, 16),
                                onMove = { WorkspaceStore.saveCanvasPosition(it) },
                                onMoveFailed = { error -> workspaceError = L.workspace.main.couldNotSaveCanvas(error.message ?: L.workspace.main.storageError) }
                            ) {
                                Text(
                                    L.workspace.main.continueConversation,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                TextButton(onClick = onOpenChat) { Text(L.workspace.main.openChat) }
                            }
                            CanvasCard(
                                id = "team",
                                title = L.workspace.main.aiTeam,
                                subtitle = L.workspace.main.teamSubtitle(members.size, teams.size),
                                position = canvasPositions["team"] ?: WorkspaceCanvasPosition("team", 350, 16),
                                onMove = { WorkspaceStore.saveCanvasPosition(it) },
                                onMoveFailed = { error -> workspaceError = L.workspace.main.couldNotSaveCanvas(error.message ?: L.workspace.main.storageError) }
                            ) {
                                Text(
                                    L.workspace.main.workingAvailable(members.count { teamWorking[it.id] == true }, members.count { teamWorking[it.id] != true && !it.paused }),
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
                                TextButton(onClick = onOpenTeams) { Text(L.workspace.main.openTeamsButton) }
                            }
                            CanvasCard(
                                id = "recent",
                                title = L.workspace.main.recentConversations,
                                subtitle = L.workspace.main.pickUpConversations,
                                position = canvasPositions["recent"] ?: WorkspaceCanvasPosition("recent", 16, 250),
                                onMove = { WorkspaceStore.saveCanvasPosition(it) },
                                onMoveFailed = { error -> workspaceError = L.workspace.main.couldNotSaveCanvas(error.message ?: L.workspace.main.storageError) }
                            ) {
                                if (recentConversations.isEmpty()) {
                                    Text(L.workspace.main.noConversations, style = MaterialTheme.typography.bodySmall)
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
                                title = L.workspace.main.projectNotes,
                                subtitle = L.workspace.main.savedNotes(notes.size),
                                position = canvasPositions["notes"] ?: WorkspaceCanvasPosition("notes", 350, 250),
                                onMove = { WorkspaceStore.saveCanvasPosition(it) },
                                onMoveFailed = { error -> workspaceError = L.workspace.main.couldNotSaveCanvas(error.message ?: L.workspace.main.storageError) }
                            ) {
                                val latest = notes.firstOrNull()
                                Text(
                                    latest?.title ?: L.workspace.main.keepDecisions,
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                TextButton(onClick = { editNote(latest) }) { Text(if (latest == null) L.workspace.main.createNote else L.workspace.main.editLatest) }
                            }
                        }
                    }
                }
            }

            item {
                ProjectRunsSection(
                    workspaceRef = currentConversation?.workspaceUri,
                    initialObjective = prompt,
                    onError = { workspaceError = it }
                )
            }

            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(L.workspace.main.workspaceTools, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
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
                        Text(L.workspace.main.yourAiTeam, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = onOpenTeams) { Text(L.workspace.main.manage) }
                    }
                    ElevatedCard(shape = RoundedCornerShape(20.dp)) {
                        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (members.isEmpty()) {
                                Text(
                                    L.workspace.main.noMembersConfigured,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            } else {
                                Text(
                                    L.workspace.main.memberTeamWorking(members.size, teams.size, members.count { teamWorking[it.id] == true }),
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
                                    Text(L.workspace.main.andMore(members.size - 6), style = MaterialTheme.typography.labelSmall)
                                }
                            }
                            val eligibleMembers = members.filter { Access.rank(it.access) <= Access.rank(Access.READ) }
                            Button(
                                onClick = {
                                    collaborationObjective = prompt.trim()
                                    selectedCollaborationMembers = eligibleMembers.take(3).map { it.id }.toSet()
                                    collaborationDialogOpen = true
                                },
                                enabled = eligibleMembers.size >= 2 && !collaboration.isRunning
                            ) { Text(L.workspace.main.runAiReview) }
                            collaboration.persistenceWarning?.let {
                                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall)
                            }
                            if (collaboration.id.isNotBlank()) {
                                Divider(color = MaterialTheme.colorScheme.outlineVariant)
                                Text(
                                    when (collaboration.phase) {
                                        "independent_analysis" -> L.workspace.main.independentAnalysis
                                        "peer_review" -> L.workspace.main.peerReview
                                        "arbitration" -> L.workspace.main.arbitration
                                        "completed" -> L.workspace.main.completed
                                        "failed" -> L.workspace.main.failed
                                        else -> collaboration.phase
                                    } + " · " + L.workspace.main.participants(collaboration.participantIds.size),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                collaboration.analyses.forEach { result ->
                                    Text(
                                        L.workspace.main.agentAnalysis(result.memberName, result.provider, result.status),
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        when {
                                            result.status == "queued" -> L.workspace.main.queued
                                            result.status == "running" -> L.workspace.main.running
                                            else -> result.text.ifBlank { result.error ?: L.workspace.main.resultUnavailable }.take(700)
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        maxLines = 5,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                collaboration.reviews.forEach { result ->
                                    Text(
                                        L.workspace.main.agentReview(result.memberName, result.status),
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        when {
                                            result.status == "queued" -> L.workspace.main.queued
                                            result.status == "running" -> L.workspace.main.running
                                            else -> result.text.ifBlank { result.error ?: L.workspace.main.resultUnavailable }.take(500)
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        maxLines = 4,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                collaboration.decision?.let { decision ->
                                    Text(L.workspace.main.decision, fontWeight = FontWeight.SemiBold)
                                    Text(
                                        decision.text.ifBlank { decision.error ?: L.workspace.main.resultUnavailable },
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                    if (collaboration.phase == "completed") {
                                        OutlinedButton(
                                            modifier = Modifier.fillMaxWidth(),
                                            onClick = {
                                                val writableLead = TeamCore.teams.value.firstOrNull { team ->
                                                    team.lead?.let { leadId ->
                                                        TeamCore.members.value.firstOrNull { it.id == leadId }?.let {
                                                            Access.rank(it.access) > Access.rank(Access.READ)
                                                        } == true
                                                    } == true
                                                }?.name
                                                val writableMember = TeamCore.members.value.firstOrNull {
                                                    Access.rank(it.access) > Access.rank(Access.READ)
                                                }?.name
                                                taskTarget = writableLead ?: writableMember.orEmpty()
                                                taskTitle = L.workspace.main.implementAgreedPlan
                                                taskBrief = decision.text
                                                taskDoneWhen = L.workspace.main.implementationDoneWhen
                                                taskError = null
                                                taskDialogOpen = true
                                            }
                                        ) { Text(L.workspace.main.delegateApprovedPlan) }
                                    }
                                }
                                collaboration.error?.let {
                                    Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                                }
                                Text(L.workspace.main.notExecuted, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            } else {
                                Text(L.workspace.main.noCollaborationYet, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }

            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(L.workspace.main.recentConversations, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = onOpenChat) { Text(L.workspace.main.allChats) }
                    }
                    if (recentConversations.isEmpty()) {
                        Text(L.workspace.main.recentChatsAppear, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
                    Text(L.workspace.main.workspaceNotes, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = { editNote(null) }) {
                        Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(L.workspace.main.add)
                    }
                }
            }
            if (notes.isEmpty()) {
                item {
                    Text(
                        L.workspace.main.noNotesYet,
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
                                    Icon(Icons.Outlined.Edit, contentDescription = L.workspace.main.editNote)
                                }
                                IconButton(onClick = {
                                    scope.launch {
                                        try {
                                            WorkspaceStore.deleteNote(note.id)
                                        } catch (cancelled: CancellationException) {
                                            throw cancelled
                                        } catch (error: Exception) {
                                            workspaceError = L.workspace.main.couldNotDeleteNote(error.message ?: L.workspace.main.storageError)
                                        }
                                    }
                                }) {
                                    Icon(Icons.Outlined.Delete, contentDescription = L.workspace.main.deleteNote)
                                }
                            }
                            Text(
                                note.body.ifBlank { L.workspace.main.emptyNote },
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
                    L.workspace.main.notesPrivateStorage,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }

    if (collaborationDialogOpen) {
        AlertDialog(
            onDismissRequest = { if (!collaboration.isRunning) collaborationDialogOpen = false },
            title = { Text(L.workspace.main.collaborationTitle) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()).heightIn(max = 480.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(L.workspace.main.collaborationDescription, style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(
                        value = collaborationObjective,
                        onValueChange = { collaborationObjective = it.take(8_000) },
                        label = { Text(L.workspace.main.collaborationObjective) },
                        minLines = 3,
                        maxLines = 6,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(L.workspace.main.chooseMembers, fontWeight = FontWeight.SemiBold)
                    Text(L.workspace.main.reviewAccessOnly, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    members.forEach { member ->
                        val canReview = Access.rank(member.access) <= Access.rank(Access.READ)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(
                                checked = member.id in selectedCollaborationMembers,
                                enabled = canReview && !collaboration.isRunning,
                                onCheckedChange = { checked ->
                                    selectedCollaborationMembers = if (checked) {
                                        selectedCollaborationMembers + member.id
                                    } else {
                                        selectedCollaborationMembers - member.id
                                    }
                                }
                            )
                            Column(Modifier.weight(1f)) {
                                Text(member.name, fontWeight = FontWeight.Medium)
                                Text(
                                    "${member.agentKind.name} · ${member.talk.model.ifBlank { "default model" }} · ${member.access}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !collaboration.isRunning && collaborationObjective.isNotBlank() &&
                        selectedCollaborationMembers.size in 2..WorkspaceCollaboration.MAX_PARTICIPANTS,
                    onClick = {
                        val objective = collaborationObjective.trim()
                        val selected = selectedCollaborationMembers.toList()
                        scope.launch {
                            try {
                                collaborationDialogOpen = false
                                WorkspaceCollaboration.run(objective, selected)
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (error: Exception) {
                                workspaceError = L.workspace.main.collaborationError(error.message ?: error::class.java.simpleName)
                            }
                        }
                    }
                ) { Text(L.workspace.main.startCollaboration) }
            },
            dismissButton = {
                TextButton(
                    onClick = { collaborationDialogOpen = false },
                    enabled = !collaboration.isRunning
                ) { Text(L.workspace.main.cancel) }
            }
        )
    }

    if (taskDialogOpen) {
        AlertDialog(
            onDismissRequest = { taskDialogOpen = false },
            title = { Text(L.workspace.main.delegateDialogTitle) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        L.workspace.main.assignTaskHelp,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = taskTarget,
                        onValueChange = { taskTarget = it },
                        label = { Text(L.workspace.main.teamOrMember) },
                        singleLine = true
                    )
                    Text(
                        L.workspace.main.availableTeams(TeamCore.teams.value.joinToString { it.name }.ifBlank { L.workspace.main.noneConfigured }),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = taskTitle,
                        onValueChange = { taskTitle = it.take(60) },
                        label = { Text(L.workspace.main.taskTitle) },
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = taskBrief,
                        onValueChange = { taskBrief = it.take(8_000) },
                        label = { Text(L.workspace.main.taskBrief) },
                        minLines = 3,
                        maxLines = 6
                    )
                    OutlinedTextField(
                        value = taskDoneWhen,
                        onValueChange = { taskDoneWhen = it.take(1_000) },
                        label = { Text(L.workspace.main.completionConditionsOptional) },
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
                                L.workspace.main.taskAccepted(task.num),
                                ai.antigem.ui.components.ChatToastType.INFO
                            )
                            onOpenTeams()
                        }.onFailure { error ->
                            taskError = error.message ?: L.workspace.main.taskFailed
                        }
                    },
                    enabled = taskTarget.isNotBlank() && taskBrief.isNotBlank()
                ) { Text(L.workspace.main.assignTask) }
            },
            dismissButton = {
                TextButton(onClick = { taskDialogOpen = false }) { Text(L.workspace.main.cancel) }
            }
        )
    }

    if (noteDialogOpen) {
        AlertDialog(
            onDismissRequest = { noteDialogOpen = false },
            title = { Text(if (editingNoteId == null) L.workspace.main.newWorkspaceNote else L.workspace.main.editWorkspaceNote) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = noteTitle,
                        onValueChange = { noteTitle = it.take(120) },
                        label = { Text(L.workspace.main.title) },
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = noteBody,
                        onValueChange = { noteBody = it.take(30_000) },
                        label = { Text(L.workspace.main.note) },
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
                                workspaceError = L.workspace.main.couldNotSaveNote(error.message ?: L.workspace.main.storageError)
                            }
                        }
                    },
                    enabled = noteTitle.isNotBlank() || noteBody.isNotBlank()
                ) { Text(L.workspace.main.save) }
            },
            dismissButton = {
                TextButton(onClick = { noteDialogOpen = false }) { Text(L.workspace.main.cancel) }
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
    val latestCommittedPosition by androidx.compose.runtime.rememberUpdatedState(position)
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
                                        x = latestCommittedPosition.x.toFloat()
                                        y = latestCommittedPosition.y.toFloat()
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
                Text(L.workspace.main.dragCard, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
                    conversation.title.ifBlank { L.workspace.main.untitledConversation },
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
            Text(L.workspace.main.open, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        }
    }
}
