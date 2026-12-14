package ai.antigem.ui.teams

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ai.antigem.data.teams.Member
import ai.antigem.data.teams.Place
import ai.antigem.data.teams.TeamCore
import ai.antigem.data.teams.TeamSession
import ai.antigem.data.teams.health.MemberHealth
import ai.antigem.ui.chat.ChatViewModel
import kotlinx.coroutines.launch
import ai.antigem.i18n.L

/** Where the Teams page is (a small stack: back goes one step). */
sealed interface TeamsRoute {
    data object Home : TeamsRoute
    data class MemberPage(val id: String) : TeamsRoute
    data class Edit(val id: String?) : TeamsRoute
    data object Settings : TeamsRoute
    data class TeamRoute(val id: String) : TeamsRoute
    data class ChatRoute(val id: String) : TeamsRoute
    data class TaskRoute(val id: String) : TeamsRoute
    data object Routines : TeamsRoute
    data object ProjectRuns : TeamsRoute
    /** A team from a template (null) or an imported file, for the user to review. */
    data class Plan(val imported: ai.antigem.data.teams.share.TeamPlan?) : TeamsRoute
}

/** The Teams page (docs/teams/08-ui.md): People and Chats; a member's page; the member editor; Settings → Teams. */
@Composable
fun TeamsScreen(vm: ChatViewModel, isVisible: Boolean, onClose: () -> Unit, onShowChat: () -> Unit) {
    val stack = remember { mutableStateListOf<TeamsRoute>(TeamsRoute.Home) }
    val route = stack.lastOrNull() ?: TeamsRoute.Home
    // a page leaves only itself, only while it is on top: a page that closes twice (Delete, then "my team is gone")
    // must not take the page below with it (found 2026-12-05: deleting a team emptied the stack and crashed)
    fun popIf(r: TeamsRoute) { if (stack.size > 1 && stack.last() == r) stack.removeAt(stack.lastIndex) }
    val wanted by TeamsNav.member.collectAsState()
    LaunchedEffect(wanted) {
        val id = wanted ?: return@LaunchedEffect
        stack.removeAll { it !is TeamsRoute.Home }
        stack.add(TeamsRoute.MemberPage(id))
        TeamsNav.memberShown()
    }
    val wantedChat by TeamsNav.chat.collectAsState()
    LaunchedEffect(wantedChat) {
        val id = wantedChat ?: return@LaunchedEffect
        stack.removeAll { it !is TeamsRoute.Home }
        stack.add(TeamsRoute.ChatRoute(id))
        TeamsNav.chatShown()
    }
    val wantedTask by TeamsNav.task.collectAsState()
    LaunchedEffect(wantedTask) {
        val id = wantedTask ?: return@LaunchedEffect
        stack.add(TeamsRoute.TaskRoute(id))
        TeamsNav.taskShown()
    }
    BackHandler(enabled = isVisible && stack.size > 1) { stack.removeAt(stack.lastIndex) }
    val scope = rememberCoroutineScope()
    val openChat: (TeamSession) -> Unit = { s ->
        vm.openChatFromOutside(s.nativeChatId, s.agent)
        onShowChat()
    }
    val newChat: (Member) -> Unit = { m ->
        scope.launch { if (TeamsNav.startChatWith(vm, m)) onShowChat() }
    }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        AnimatedContent(
            targetState = route,
            transitionSpec = {
                val forward = stack.size > 1 && targetState == stack.last() && initialState !is TeamsRoute.Edit
                (slideInHorizontally { w -> if (forward) w else -w }) togetherWith (slideOutHorizontally { w -> if (forward) -w else w })
            },
            label = "teams"
        ) { r ->
            when (r) {
                TeamsRoute.Home -> TeamsHome(
                    vm = vm, onClose = onClose,
                    onMember = { stack.add(TeamsRoute.MemberPage(it)) },
                    onNewMember = { stack.add(TeamsRoute.Edit(null)) },
                    onSettings = { stack.add(TeamsRoute.Settings) },
                    onOpenChat = openChat, onNewChat = newChat,
                    onTeam = { stack.add(TeamsRoute.TeamRoute(it)) }, onChatRoute = { stack.add(TeamsRoute.ChatRoute(it)) },
                    onTask = { stack.add(TeamsRoute.TaskRoute(it)) }, onRoutines = { stack.add(TeamsRoute.Routines) },
                    onProjectRuns = { stack.add(TeamsRoute.ProjectRuns) }, onPlan = { stack.add(TeamsRoute.Plan(it)) }
                )
                is TeamsRoute.MemberPage -> MemberPage(
                    vm = vm, memberId = r.id, onBack = { popIf(r) },
                    onEdit = { stack.add(TeamsRoute.Edit(r.id)) }, onOpenChat = openChat, onNewChat = newChat,
                    onDeleted = { stack.removeAll { it !is TeamsRoute.Home } }
                )
                is TeamsRoute.Edit -> MemberEditor(
                    vm = vm, memberId = r.id, onDone = { created ->
                        popIf(r)
                        if (r.id == null && created != null) stack.add(TeamsRoute.MemberPage(created))
                    }
                )
                TeamsRoute.Settings -> TeamsSettings(vm = vm, onBack = { popIf(r) })
                is TeamsRoute.Plan -> TeamPlanPage(vm = vm, imported = r.imported, onBack = { popIf(r) },
                    onCreated = { popIf(r) })
                TeamsRoute.Routines -> RoutinesPage(onBack = { popIf(r) }, onChat = { stack.add(TeamsRoute.ChatRoute(it)) })
                TeamsRoute.ProjectRuns -> {
                    Column(Modifier.fillMaxSize()) {
                        TeamsTopBar(title = "Project runs", onBack = { popIf(r) })
                        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
                            ai.antigem.ui.workspace.ProjectRunsSection(
                                workspaceRef = null,
                                initialObjective = "",
                                onError = { message ->
                                    ai.antigem.ui.components.AppToastHelper.showToast(
                                        message, ai.antigem.ui.components.ChatToastType.ERROR
                                    )
                                }
                            )
                        }
                    }
                }
                is TeamsRoute.TeamRoute -> TeamPage(vm = vm, teamId = r.id, isVisible = isVisible, onBack = { popIf(r) },
                    onMember = { stack.add(TeamsRoute.MemberPage(it)) })
                is TeamsRoute.ChatRoute -> TeamChatPage(chatId = r.id, isVisible = isVisible, onBack = { popIf(r) })
                is TeamsRoute.TaskRoute -> TaskPage(vm = vm, taskId = r.id, onBack = { popIf(r) },
                    onTask = { stack.add(TeamsRoute.TaskRoute(it)) },
                    onOpenWork = { sid ->
                        TeamCore.sessionRow(sid)?.let { s -> vm.openChatFromOutside(s.nativeChatId, s.agent); onShowChat() }
                    })
            }
        }
    }
}

@Composable
private fun TeamsHome(
    vm: ChatViewModel, onClose: () -> Unit, onMember: (String) -> Unit, onNewMember: () -> Unit, onSettings: () -> Unit,
    onOpenChat: (TeamSession) -> Unit, onNewChat: (Member) -> Unit, onTeam: (String) -> Unit, onChatRoute: (String) -> Unit,
    onTask: (String) -> Unit, onRoutines: () -> Unit, onProjectRuns: () -> Unit,
    onPlan: (ai.antigem.data.teams.share.TeamPlan?) -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var exportAll by remember { mutableStateOf(false) }
    // Import a team: the file is only read here; the review page makes nothing until Create
    val importer = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) runCatching { context.contentResolver.openInputStream(uri)?.use { String(it.readBytes()) } ?: error("empty") }
            .mapCatching { ai.antigem.data.teams.share.TeamShare.parse(it).getOrThrow() }
            .fold({ onPlan(it) }, { ai.antigem.ui.components.AppToastHelper.showToast(L.teams.screen.couldntReadItError(it.message ?: ""), ai.antigem.ui.components.ChatToastType.ERROR) })
    }
    if (exportAll) ExportDialog(emptyList(), L.teams.screen.everyone) { exportAll = false }
    val members by TeamCore.members.collectAsState()
    val version by TeamCore.version.collectAsState()
    var tab by rememberSaveable { mutableStateOf(0) }
    val pager = rememberPagerState(initialPage = tab) { 4 }
    LaunchedEffect(pager.currentPage) { tab = pager.currentPage }
    val scope = rememberCoroutineScope()
    var pickFor by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize().statusBarsPadding()) {
        Column(Modifier.fillMaxSize()) {
            TeamsTopBar(title = L.teams.screen.teams, onBack = onClose) {
                var menu by remember { mutableStateOf(false) }
                IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, contentDescription = L.teams.screen.more) }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text(L.teams.screen.routines) }, onClick = { menu = false; onRoutines() })
                    DropdownMenuItem(text = { Text("Project runs") }, onClick = { menu = false; onProjectRuns() })
                    DropdownMenuItem(text = { Text(L.teams.screen.importATeam) }, onClick = { menu = false; importer.launch(arrayOf("*/*")) })
                    if (members.isNotEmpty()) DropdownMenuItem(text = { Text(L.teams.screen.exportEveryone) }, onClick = { menu = false; exportAll = true })
                    DropdownMenuItem(text = { Text(L.teams.screen.settings) }, onClick = { menu = false; onSettings() })
                    val company by TeamCore.company.collectAsState()
                    DropdownMenuItem(text = { Text(if (company.paused) L.teams.screen.resumeEveryone else L.teams.screen.pauseEveryone) },
                        onClick = { menu = false; TeamCore.setPausedAll(!company.paused) })
                }
            }
            var needsOpen by remember { mutableStateOf(false) }
            val needsWanted by TeamsNav.needs.collectAsState()
            LaunchedEffect(needsWanted) { if (needsWanted) { needsOpen = true; TeamsNav.needsShown() } }
            HeldStrip()
            NeedsStrip { needsOpen = true }
            if (needsOpen) NeedsDialog { needsOpen = false }
            TabRow(selectedTabIndex = pager.currentPage) {
                listOf(L.teams.screen.people, L.teams.screen.chats, L.teams.screen.tasks, L.teams.screen.activity).forEachIndexed { i, label ->
                    Tab(selected = pager.currentPage == i, onClick = { scope.launch { pager.animateScrollToPage(i) } }, text = { Text(label) })
                }
            }
            HorizontalPager(state = pager, modifier = Modifier.weight(1f).fillMaxWidth()) { page ->
                if (page == 0) PeopleByTeam(vm, members, version, onMember, onNewMember, onTeam)
                else if (page == 1) ChatsAll(members, version, onOpenChat, onChatRoute)
                else if (page == 2) TasksList(null, version, onTask)
                else ActivityFeed(version)
            }
        }
        // the main action, fixed at the bottom (docs/teams/08-ui.md rules)
        var newMenu by remember { mutableStateOf(false) }
        var newTeam by remember { mutableStateOf(false) }
        var newGroup by remember { mutableStateOf(false) }
        var newTask by remember { mutableStateOf(false) }
        Box(Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(16.dp)) {
            DropdownMenu(expanded = newMenu, onDismissRequest = { newMenu = false }) {
                DropdownMenuItem(text = { Text(L.teams.screen.newMember) }, onClick = { newMenu = false; onNewMember() })
                DropdownMenuItem(text = { Text("Project runs") }, onClick = { newMenu = false; onProjectRuns() })
                DropdownMenuItem(text = { Text(L.teams.screen.fromATemplate) }, onClick = { newMenu = false; onPlan(null) })
                if (members.isNotEmpty()) {
                    DropdownMenuItem(text = { Text(L.teams.screen.newTeam) }, onClick = { newMenu = false; newTeam = true })
                    DropdownMenuItem(text = { Text(L.teams.screen.newGroupChat) }, onClick = { newMenu = false; newGroup = true })
                    DropdownMenuItem(text = { Text(L.teams.screen.newTask) }, onClick = { newMenu = false; newTask = true })
                    DropdownMenuItem(text = { Text(L.teams.screen.chatWithAMember) }, onClick = { newMenu = false; pickFor = true })
                }
            }
        }
        if (newTeam) TeamDialog(existing = null, onDismiss = { newTeam = false }, onCreated = onTeam)
        if (newGroup) GroupDialog(onDismiss = { newGroup = false }, onCreated = onChatRoute)
        if (newTask) NewTaskDialog(onDismiss = { newTask = false }, onCreated = onTask)
        ExtendedFloatingActionButton(
            onClick = { newMenu = true },
            icon = { Icon(Icons.Outlined.Add, contentDescription = null) },
            text = { Text(if (members.isEmpty()) L.teams.screen.newMember else L.teams.screen.new) },
            modifier = Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(16.dp)
        )
        if (pickFor) MemberPickDialog(members, onDismiss = { pickFor = false }) { m -> pickFor = false; onNewChat(m) }
    }
}

@Composable
fun TeamsTopBar(title: String, onBack: () -> Unit, actions: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = L.teams.screen.back) }
        Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        actions()
    }
}

@Composable
private fun PeopleList(vm: ChatViewModel, members: List<Member>, version: Long, onMember: (String) -> Unit, onNewMember: () -> Unit) {
    if (members.isEmpty()) {
        Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            Text(L.teams.screen.noMembersYet, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            Text(
                L.teams.screen.membersAreAiColleaguesEachHas,
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(12.dp))
            TextButton(onClick = onNewMember) { Text(L.teams.screen.createYourFirstMember) }
        }
        return
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
        items(members, key = { it.id }) { m ->
            val h = remember(m, version) { MemberHealth.check(vm, m) }
            val working = remember(m.id, version) { TeamCore.isWorking(m.id) }
            Row(
                Modifier.fillMaxWidth().clickable { onMember(m.id) }.padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                MemberFace(m, 44.dp, faceStateOf(m.id, m.paused, working, h.ok))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(m.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    val line = when {
                        m.paused -> L.common.paused
                        working -> TeamCore.stateLine(m.id).replaceFirstChar { it.uppercase() }
                        !h.ok -> L.teams.screen.cantWorkReason(h.reason)
                        else -> listOf(m.role, MemberHealth.agentName(m.agentKind)).filter { it.isNotBlank() }.joinToString(" · ")
                    }
                    Text(line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun ChatsList(members: List<Member>, version: Long, onOpenChat: (TeamSession) -> Unit) {
    val topics = remember(members, version) {
        members.flatMap { m -> TeamCore.dmTopics(m.id).map { m to it } }.sortedByDescending { maxOf(it.second.lastTurnAt, it.second.createdAt) }
    }
    if (topics.isEmpty()) {
        Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            Text(L.teams.screen.noChatsYetOpenAMember, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
        items(topics, key = { it.second.id }) { (m, s) -> TopicRow(m, s, showName = true) { onOpenChat(s) } }
    }
}

@Composable
fun TopicRow(m: Member, s: TeamSession, showName: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        if (showName) {
            MemberFace(m, 36.dp)
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(if (showName) m.name else topicTitle(s), style = MaterialTheme.typography.titleSmall, maxLines = 1)
            Text(
                listOfNotNull(if (showName) topicTitle(s) else null, relativeTime(maxOf(s.lastTurnAt, s.createdAt)),
                    if (s.freshCount > 0) L.teams.screen.startedFreshFreshcount(s.freshCount) else null).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        }
    }
    HorizontalDivider(Modifier.padding(start = if (showName) 64.dp else 16.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
}

/** A DM topic's name: the chat's own title from its agent, else when it started. */
fun topicTitle(s: TeamSession): String {
    val conv = runCatching { TeamCore.vm.allConversations.value.firstOrNull { it.id == s.nativeChatId } }.getOrNull()
    return conv?.title?.takeIf { it.isNotBlank() && it != "New Chat" && !it.startsWith("◆") } ?: L.teams.screen.chatFromRelativetime(relativeTime(s.createdAt))
}

fun relativeTime(at: Long): String {
    if (at <= 0) return ""
    val d = System.currentTimeMillis() - at
    return when {
        d < 60_000 -> L.teams.screen.justNow
        d < 3_600_000 -> L.teams.screen.valueMinAgo(d / 60_000)
        d < 86_400_000 -> L.teams.screen.valueHAgo(d / 3_600_000)
        else -> L.teams.screen.valueDAgo(d / 86_400_000)
    }
}

@Composable
fun MemberPickDialog(members: List<Member>, onDismiss: () -> Unit, onPick: (Member) -> Unit) {
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(L.teams.screen.cancel) } },
        title = { Text(L.teams.screen.chatWith) },
        text = {
            if (members.isEmpty()) Text(L.teams.screen.createAMemberFirst)
            else LazyColumn {
                items(members, key = { it.id }) { m ->
                    Row(Modifier.fillMaxWidth().clickable { onPick(m) }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        MemberFace(m, 36.dp)
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Text(m.name, style = MaterialTheme.typography.titleSmall)
                            Text(listOf(m.role, MemberHealth.agentName(m.agentKind)).filter { it.isNotBlank() }.joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    )
}
