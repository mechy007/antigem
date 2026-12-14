package ai.antigem.ui.teams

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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import ai.antigem.data.teams.Member
import ai.antigem.data.teams.TeamCore
import ai.antigem.data.teams.TeamSession
import ai.antigem.data.teams.health.MemberHealth
import ai.antigem.ui.chat.ChatViewModel
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import ai.antigem.i18n.L
import ai.antigem.ui.components.mergedIntoRow
import ai.antigem.ui.components.toggleRowSemantics

/** A member's page: face and state, Message, and the tabs Chats · Activity · Growth. */
@Composable
fun MemberPage(
    vm: ChatViewModel, memberId: String, onBack: () -> Unit, onEdit: () -> Unit,
    onOpenChat: (TeamSession) -> Unit, onNewChat: (Member) -> Unit, onDeleted: () -> Unit
) {
    val members by TeamCore.members.collectAsState()
    val version by TeamCore.version.collectAsState()
    val m = members.firstOrNull { it.id == memberId }
    if (m == null) {
        LaunchedEffect(Unit) { onBack() }
        return
    }
    val h = remember(m, version) { MemberHealth.check(vm, m) }
    val working = remember(m.id, version) { TeamCore.isWorking(m.id) }
    val scope = rememberCoroutineScope()
    var tab by rememberSaveable { mutableStateOf(0) }
    val pager = rememberPagerState(initialPage = tab) { 3 }
    LaunchedEffect(pager.currentPage) { tab = pager.currentPage }
    var confirmDelete by remember { mutableStateOf(false) }
    var deleteError by remember { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf(false) }
    var confirmReset by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize().statusBarsPadding()) {
        Column(Modifier.fillMaxSize()) {
            TeamsTopBar(title = m.name, onBack = onBack) {
                var menu by remember { mutableStateOf(false) }
                IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, contentDescription = L.teams.member.more) }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text(L.teams.member.edit) }, onClick = { menu = false; onEdit() })
                    DropdownMenuItem(text = { Text(L.teams.member.praise) }, onClick = {
                        menu = false
                        ai.antigem.data.teams.growth.Growth.praise(m.id)
                        ai.antigem.ui.components.AppToastHelper.showToast(L.teams.member.nameGetsYourPraiseInThe(m.name), ai.antigem.ui.components.ChatToastType.SUCCESS)
                    })
                    DropdownMenuItem(text = { Text(L.teams.member.resetGrowth) }, onClick = { menu = false; confirmReset = true })
                    DropdownMenuItem(text = { Text(if (m.paused) L.teams.member.resume else L.teams.member.pause) }, onClick = {
                        menu = false
                        TeamCore.updateMember(m.copy(paused = !m.paused))
                    })
                    DropdownMenuItem(text = { Text(L.teams.member.delete) }, onClick = { menu = false; confirmDelete = true })
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                MemberFace(m, 64.dp, faceStateOf(m.id, m.paused, working, h.ok))
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(listOf(m.role, MemberHealth.agentName(m.agentKind)).filter { it.isNotBlank() }.joinToString(" · "),
                        style = MaterialTheme.typography.bodyMedium)
                    val model = listOf(h.model.ifBlank { L.teams.member.defaultModel }, h.effort).filter { it.isNotBlank() }.joinToString(" · ")
                    Text(model + if (h.onBackup) L.teams.member.backupModel else "", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        when {
                            m.paused -> L.common.paused
                            working -> TeamCore.stateLine(m.id).replaceFirstChar { it.uppercase() }
                            !h.ok -> L.teams.member.cantWorkReason(h.reason)
                            else -> L.teams.member.ready
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (!h.ok && !m.paused) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            if (!h.ok && !m.paused && h.fix == MemberHealth.Fix.PICK_MODEL) {
                OutlinedButton(onClick = onEdit, modifier = Modifier.padding(horizontal = 16.dp)) { Text(L.teams.member.pickAnotherModel) }
            }
            if (m.about.isNotBlank()) Text(m.about, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
            TabRow(selectedTabIndex = pager.currentPage) {
                listOf(L.teams.member.chats, L.teams.member.activity, L.teams.member.growth).forEachIndexed { i, label ->
                    Tab(selected = pager.currentPage == i, onClick = { scope.launch { pager.animateScrollToPage(i) } }, text = { Text(label) })
                }
            }
            HorizontalPager(state = pager, modifier = Modifier.weight(1f).fillMaxWidth()) { page ->
                when (page) {
                    0 -> MemberChats(m, version, onOpenChat)
                    1 -> MemberActivity(m, version)
                    else -> MemberGrowth(m, version, visible = pager.currentPage == 2)
                }
            }
        }
        ExtendedFloatingActionButton(
            onClick = { onNewChat(m) },
            icon = { Icon(Icons.AutoMirrored.Outlined.Chat, contentDescription = null) },
            text = { Text(L.teams.member.message) },
            modifier = Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(16.dp)
        )
    }
    if (confirmReset) AlertDialog(
        onDismissRequest = { confirmReset = false },
        title = { Text(L.teams.member.resetNameSGrowth(m.name)) },
        text = { Text(L.teams.member.lessonsAndNotesAboutPeopleAre) },
        confirmButton = { Button(onClick = { confirmReset = false; ai.antigem.data.teams.growth.Growth.resetGrowth(m.id) }) { Text(L.teams.member.reset) } },
        dismissButton = { TextButton(onClick = { confirmReset = false }) { Text(L.teams.member.cancel) } }
    )
    if (confirmDelete) AlertDialog(
        onDismissRequest = { if (!deleting) confirmDelete = false },
        title = { Text(L.teams.member.deleteName(m.name)) },
        text = { Text(deleteError ?: L.teams.member.itsPersonalityMemoryAndNotesAre(MemberHealth.agentName(m.agentKind))) },
        confirmButton = {
            Button(enabled = !deleting, onClick = {
                scope.launch {
                    deleting = true
                    deleteError = null
                    try {
                        TeamCore.deleteMember(m.id)
                        confirmDelete = false
                        onDeleted()
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        deleteError = failure.message ?: "The member could not be deleted. Retry after the OpenCode agent cleanup succeeds."
                    } finally {
                        deleting = false
                    }
                }
            }) { Text(if (deleting) "Deleting…" else L.teams.member.delete) }
        },
        dismissButton = { TextButton(enabled = !deleting, onClick = { confirmDelete = false }) { Text(L.teams.member.cancel) } }
    )
}

@Composable
private fun MemberChats(m: Member, version: Long, onOpenChat: (TeamSession) -> Unit) {
    val topics = remember(m.id, version) { TeamCore.dmTopics(m.id) }
    if (topics.isEmpty()) {
        Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            Text(L.teams.member.noChatsWithNameYetTap(m.name), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
        items(topics, key = { it.id }) { s -> TopicRow(m, s, showName = false) { onOpenChat(s) } }
    }
}

@Composable
private fun MemberActivity(m: Member, version: Long) {
    val lines = remember(m.id, version) { TeamCore.lifeOf(m.id) }
    if (lines.isEmpty()) {
        Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            Text(L.teams.member.nothingYetWhatNameDoesShows(m.name), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    val fmt = remember { SimpleDateFormat("EEE HH:mm", Locale.getDefault()) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 96.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(lines, key = { it.seq }) { l ->
            Column {
                Text("${fmt.format(Date(l.at))} · ${l.place}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(l.text, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

/**
 * Growth (docs/teams/05-growth.md): learning switches, feedback waiting for the next turn, the member's lessons, notes about
 * people and memory (editable), and the history of every change with Undo.
 */
@Composable
private fun MemberGrowth(m: Member, version: Long, visible: Boolean) {
    val g = ai.antigem.data.teams.growth.Growth
    val self = remember(m.id, version) { TeamCore.readFile(m.id, "SELF.md") }
    val people = remember(m.id, version) { TeamCore.readFile(m.id, "PEOPLE.md") }
    val memory = remember(m.id, version) { TeamCore.readFile(m.id, "MEMORY.md") }
    val waiting = remember(m.id, version) { g.pendingFeedback(m.id).size }
    val history = remember(m.id, version) { g.history(m.id) }
    // opening the tab clears the "new lesson" mark on the Teams page
    LaunchedEffect(m.id, visible, version) { if (visible) g.markGrowthSeen(m.id) }
    val fmt = remember { SimpleDateFormat("d MMM HH:mm", Locale.getDefault()) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp, 8.dp, 16.dp, 96.dp)) {
        SwitchRow(L.teams.member.learnsFromFeedback, L.teams.member.yourCorrectionsAndReviewsReachName(m.name), m.growth) {
            TeamCore.updateMember(m.copy(growth = it))
        }
        SwitchRow(L.teams.member.askMeBeforeKeepingALesson, L.teams.member.newLessonsWaitInNeedsYou, m.askBeforeSelf) {
            TeamCore.updateMember(m.copy(askBeforeSelf = it))
        }
        if (waiting > 0 && m.growth) Text(L.teams.member.countFeedbackItemsWaitForThe(waiting), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(vertical = 4.dp))
        EditableBlock(L.teams.member.lessons, self, L.teams.member.habitsAndLessonsNamePicksUp(m.name)) { TeamCore.writeFile(m.id, "SELF.md", it) }
        EditableBlock(L.teams.member.aboutPeople, people, L.teams.member.whatNameNotedAboutColleaguesAnd(m.name)) { TeamCore.writeFile(m.id, "PEOPLE.md", it) }
        EditableBlock(L.teams.member.memory, memory, L.teams.member.factsNameSavedForItself(m.name)) { TeamCore.writeFile(m.id, "MEMORY.md", it) }
        Text(L.teams.member.history, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 12.dp))
        if (history.isEmpty()) Text(L.teams.member.noChangesYet, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        history.forEach { row ->
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.Top) {
                Column(Modifier.weight(1f)) {
                    val op = when (row.op) { "add" -> L.teams.member.added; "forget" -> L.teams.member.forgot; else -> L.teams.member.reset }
                    Text("${fmt.format(Date(row.at))} · $op · ${g.fileLabel(row.file)}", style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    (row.after ?: row.before)?.takeIf { row.op != "reset" }?.let { Text(it.removePrefix("- "), style = MaterialTheme.typography.bodyMedium) }
                    row.because?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
                if (row.undoneAt != null) Text(L.teams.member.undone, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 8.dp, top = 12.dp))
                else TextButton(onClick = {
                    g.undo(row.id).onFailure {
                        ai.antigem.ui.components.AppToastHelper.showToast(L.teams.member.couldntUndoError(it.message ?: ""), ai.antigem.ui.components.ChatToastType.ERROR)
                    }
                }) { Text(L.teams.member.undo) }
            }
        }
    }
}

@Composable
private fun SwitchRow(title: String, sub: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    // TalkBack: the row is one item that toggles (A11y.kt)
    Row(Modifier.fillMaxWidth().toggleRowSemantics(checked, onChange).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChange, modifier = Modifier.mergedIntoRow())
    }
}

/** A file the user can read and edit in place (the member reads it in every turn). */
@Composable
private fun EditableBlock(title: String, text: String, empty: String, onSave: (String) -> Unit) {
    var editing by remember(title) { mutableStateOf(false) }
    var draft by remember(title, text) { mutableStateOf(text) }
    Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        if (!editing) TextButton(onClick = { draft = text; editing = true }) { Text(L.teams.member.edit) }
    }
    if (editing) {
        OutlinedTextField(value = draft, onValueChange = { draft = it }, modifier = Modifier.fillMaxWidth(), minLines = 3)
        Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
            TextButton(onClick = { editing = false }) { Text(L.teams.member.cancel) }
            TextButton(onClick = { onSave(draft.trim().let { if (it.isEmpty()) "" else it + "\n" }); editing = false }) { Text(L.teams.member.save) }
        }
    } else if (text.isBlank()) Text(empty, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    else SelectionContainer { Text(text.trim(), style = MaterialTheme.typography.bodyMedium) }
}
