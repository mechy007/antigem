package ai.antigem.ui.teams

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ai.antigem.data.teams.ChatKind
import ai.antigem.data.teams.TaskStatus
import ai.antigem.data.teams.TeamCore
import ai.antigem.data.teams.TeamTask
import ai.antigem.data.teams.tasks.TaskEngine
import ai.antigem.ui.chat.ChatViewModel
import ai.antigem.i18n.L
import ai.antigem.ui.components.LocalTalkBackOn
import ai.antigem.ui.components.a11yMinTouchTarget

/** Chip filters of the task lists (remembered per list). */
private val FILTERS = listOf("open", "mine", "todo", "doing", "waiting", "needs_you", "review", "done")

private fun filterLabel(f: String) = when (f) {
    "open" -> L.teams.tasksUi.open
    "mine" -> L.teams.tasksUi.mine
    "todo" -> L.teams.tasksUi.toDo
    "doing" -> L.teams.tasksUi.doing
    "waiting" -> L.teams.tasksUi.waiting
    "needs_you" -> L.teams.tasksUi.needsYou
    "review" -> L.teams.tasksUi.review
    else -> L.teams.tasksUi.done
}

private fun matches(t: TeamTask, f: String) = when (f) {
    "open" -> !t.settled
    "mine" -> t.requester == "user"
    "done" -> t.settled
    else -> t.status == f
}

/** Tasks (Teams home) or a team's Board: top-level tasks with their children folded under them. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TasksList(teamId: String?, version: Long, onTask: (String) -> Unit) {
    var filter by rememberSaveable(teamId) { mutableStateOf("open") }
    val all = remember(version) { if (TeamCore.attached) TeamCore.db.tasks() else emptyList() }
    val shown = all.filter { (teamId == null || it.team == teamId) && it.parent == null && matches(it, filter) }.sortedByDescending { it.num }
    Column(Modifier.fillMaxSize()) {
        LazyRow(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(FILTERS) { f ->
                val n = all.count { (teamId == null || it.team == teamId) && it.parent == null && matches(it, f) }
                FilterChip(selected = filter == f, onClick = { filter = f }, label = { Text(if (n > 0 && f != "done") "${filterLabel(f)} $n" else filterLabel(f)) })
            }
        }
        if (shown.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                Text(L.teams.tasksUi.noTasksHereGiveOneWith, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            return
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
            items(shown, key = { it.id }) { t ->
                Column {
                    TaskRow(t, 0, onTask)
                    all.filter { it.parent == t.id }.sortedBy { it.num }.forEach { k -> TaskRow(k, 1, onTask) }
                }
            }
        }
    }
}

@Composable
private fun TaskRow(t: TeamTask, indent: Int, onTask: (String) -> Unit) {
    val owner = TeamCore.member(t.owner)
    Row(Modifier.fillMaxWidth().clickable { onTask(t.id) }.padding(start = (16 + indent * 28).dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (owner != null) MemberFace(owner, if (indent == 0) 34.dp else 26.dp)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text("#${t.num} ${t.title}", style = if (indent == 0) MaterialTheme.typography.titleSmall else MaterialTheme.typography.bodyMedium,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(listOfNotNull(owner?.name, TaskEngine.statusWord(t.status), t.note.takeIf { it.isNotBlank() && !t.settled }).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = if (t.status == TaskStatus.NEEDS_YOU || t.status == TaskStatus.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** A task: brief, state, report (what the app saw first, then the owner's own words), children, and the user's actions. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TaskPage(vm: ChatViewModel, taskId: String, onBack: () -> Unit, onTask: (String) -> Unit, onOpenWork: (String) -> Unit) {
    val version by TeamCore.version.collectAsState()
    val t = remember(taskId, version) { TeamCore.db.task(taskId) }
    if (t == null) {
        LaunchedEffect(Unit) { onBack() }
        return
    }
    val kids = remember(taskId, version) { TeamCore.db.tasks("parent = ?", arrayOf(taskId)).sortedBy { it.num } }
    var answer by remember(taskId) { mutableStateOf("") }
    var reassign by remember { mutableStateOf(false) }
    var reassignError by remember(taskId) { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxSize().statusBarsPadding().imePadding()) {
        TeamsTopBar(title = "#${t.num} ${t.title}", onBack = onBack)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            Text("${TaskEngine.statusWord(t.status)}${if (t.note.isNotBlank()) " · ${t.note}" else ""}", style = MaterialTheme.typography.titleSmall,
                color = if (t.status == TaskStatus.NEEDS_YOU || t.status == TaskStatus.FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
            Text(L.teams.tasksUi.forNameofByNameof2ValueValue2(TaskEngine.nameOf(t.requester), TaskEngine.nameOf(t.owner), (t.reviewer?.let { L.teams.tasksUi.reviewedByNameof(TaskEngine.nameOf(it)) } ?: ""), (t.parent?.let { p -> TeamCore.db.task(p)?.let { L.teams.tasksUi.partOfNum(it.num) } } ?: "")),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            reassignError?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            Section(L.teams.tasksUi.brief) { SelectionContainer { Text(t.brief, style = MaterialTheme.typography.bodyMedium) } }
            t.doneWhen?.let { Section(L.teams.tasksUi.doneWhen) { Text(it, style = MaterialTheme.typography.bodyMedium) } }
            if (t.needs.isNotEmpty()) Section(L.teams.tasksUi.startsAfter) {
                t.needs.mapNotNull { TeamCore.db.task(it) }.forEach { n ->
                    Text("#${n.num} ${n.title} · ${TaskEngine.statusWord(n.status)}", modifier = Modifier.a11yMinTouchTarget(LocalTalkBackOn.current).clickable { onTask(n.id) }.padding(vertical = 2.dp))
                }
            }
            t.question?.takeIf { t.status == TaskStatus.NEEDS_YOU }?.let { q ->
                Section(L.teams.tasksUi.nameAsks(TaskEngine.nameOf(t.owner))) {
                    Text(q, style = MaterialTheme.typography.bodyMedium)
                    OutlinedTextField(value = answer, onValueChange = { answer = it }, modifier = Modifier.fillMaxWidth(), placeholder = { Text(L.teams.tasksUi.yourAnswer) })
                    TextButton(enabled = answer.isNotBlank(), onClick = {
                        if (TaskEngine.answer(t, answer.trim(), "user")) {
                            answer = ""
                            reassignError = null
                        } else {
                            reassignError = "The task changed before the answer was saved. Refresh its status and try again if it is still waiting."
                        }
                    }) { Text(L.teams.tasksUi.sendAnswer) }
                }
            }
            if (t.evidence.isNotBlank() || t.result.isNotBlank()) Section(L.teams.tasksUi.report) {
                if (t.evidence.isNotBlank()) Text(L.teams.tasksUi.seenByTheAppEvidence(t.evidence), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                if (t.result.isNotBlank()) {
                    Text(L.teams.tasksUi.nameofSOwnWordsNotChecked(TaskEngine.nameOf(t.owner)), style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
                    Box(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(8.dp)).padding(10.dp)) {
                        ai.antigem.ui.components.MarkdownContent(content = t.result)
                    }
                }
            }
            if (kids.isNotEmpty()) Section(L.teams.tasksUi.handedOut) {
                kids.forEach { k ->
                    Row(Modifier.fillMaxWidth().a11yMinTouchTarget(LocalTalkBackOn.current).clickable { onTask(k.id) }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        TeamCore.member(k.owner)?.let { MemberFace(it, 24.dp) }
                        Spacer(Modifier.width(8.dp))
                        Text("#${k.num} ${k.title} · ${TaskEngine.nameOf(k.owner)} · ${TaskEngine.statusWord(k.status)}", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                t.sessionId?.let { sid -> OutlinedButton(onClick = { onOpenWork(sid) }) { Text(L.teams.tasksUi.openWork) } }
                if (t.status == TaskStatus.FAILED || t.status == TaskStatus.CANCELLED) OutlinedButton(onClick = {
                    if (!TaskEngine.retry(t.id)) reassignError = "The task changed before retry could be scheduled. Refresh and try again."
                    else reassignError = null
                }) { Text(L.teams.tasksUi.retry) }
                if (!t.settled) OutlinedButton(onClick = { reassign = true }) { Text(L.teams.tasksUi.giveToSomeoneElse) }
                if (!t.settled) OutlinedButton(onClick = {
                    if (!TaskEngine.cancel(t.id)) reassignError = "The task changed before cancellation completed. Refresh its status and try again."
                    else reassignError = null
                }) { Text(L.teams.tasksUi.cancel) }
            }
            Spacer(Modifier.height(40.dp))
        }
    }
    if (reassign) {
        val members by TeamCore.members.collectAsState()
        val runWorkers = when {
            t.projectRunId == null -> null
            else -> TeamCore.db.projectRun(t.projectRunId)?.workerMemberIds?.toSet().orEmpty()
        }
        val confirmsManualPlaceholder = t.projectRunId != null &&
            t.assignmentMode == ai.antigem.data.teams.project.AssignmentMode.MANUAL &&
            t.assignmentSource == "manual_pending_user"
        val assignable = members.filter { member ->
            (member.id != t.owner || confirmsManualPlaceholder) &&
                member.id != t.reviewer &&
                (runWorkers == null || member.id in runWorkers)
        }
        MemberPickDialog(assignable, onDismiss = { reassign = false }) { m ->
            TaskEngine.reassign(t.id, m.id, actor = "user").fold(
                onSuccess = {
                    reassign = false
                    reassignError = null
                },
                onFailure = { failure ->
                    reassign = false
                    reassignError = failure.message ?: "Could not reassign this task."
                }
            )
        }
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 14.dp, bottom = 4.dp))
    content()
}

/** New task: to a member or a team (its lead splits it), what, done when, who checks it. Its card goes to the team's chat. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NewTaskDialog(presetBrief: String = "", onDismiss: () -> Unit, onCreated: (String) -> Unit) {
    val members by TeamCore.members.collectAsState()
    val teams by TeamCore.teams.collectAsState()
    var to by remember { mutableStateOf<String?>(null) }
    var title by remember { mutableStateOf("") }
    var brief by remember { mutableStateOf(presetBrief) }
    var doneWhen by remember { mutableStateOf("") }
    var reviewer by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(L.teams.tasksUi.newTask) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                Text(L.teams.tasksUi.forText, style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    teams.forEach { tm -> FilterChip(selected = to == tm.id, onClick = { to = tm.id }, label = { Text(L.teams.tasksUi.nameTeam(tm.name)) }) }
                    members.forEach { m -> FilterChip(selected = to == m.id, onClick = { to = m.id }, label = { Text(m.name) }) }
                }
                OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text(L.teams.tasksUi.title) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = brief, onValueChange = { brief = it }, label = { Text(L.teams.tasksUi.whatToDo) }, minLines = 3, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = doneWhen, onValueChange = { doneWhen = it }, label = { Text(L.teams.tasksUi.doneWhenOptional) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Text(L.teams.tasksUi.checkedByOptional, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(selected = reviewer == null, onClick = { reviewer = null }, label = { Text(L.teams.tasksUi.nobody) })
                    members.forEach { m -> FilterChip(selected = reviewer == m.id, onClick = { reviewer = m.id }, label = { Text(m.name) }) }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val target = to ?: run { error = L.teams.tasksUi.pickWhoDoesIt; return@TextButton }
                val ownerTeam = teams.firstOrNull { it.id == target }?.id ?: members.firstOrNull { it.id == target }?.teams?.firstOrNull()
                val chat = ownerTeam?.let { tid -> TeamCore.chats().firstOrNull { it.kind == ChatKind.TEAM && it.teamId == tid }?.id }
                TaskEngine.create(TaskEngine.NewTask(requester = "user", requesterSession = null, to = target, title = title, brief = brief,
                    doneWhen = doneWhen.takeIf { it.isNotBlank() }, reviewer = reviewer, cardChat = chat, userWords = brief))
                    .onSuccess { onDismiss(); onCreated(it.id) }.onFailure { error = it.message }
            }) { Text(L.teams.tasksUi.give) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(L.teams.tasksUi.cancel) } }
    )
}
