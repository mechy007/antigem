package ai.antigem.ui.teams

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ai.antigem.data.teams.ChatKind
import ai.antigem.data.teams.Member
import ai.antigem.data.teams.TeamChat
import ai.antigem.data.teams.TeamCore
import ai.antigem.data.teams.TeamSession
import ai.antigem.data.teams.health.MemberHealth
import ai.antigem.ui.chat.ChatViewModel
import ai.antigem.i18n.L

/** People: each team as a section (tap its name → the team page), then members in no team. */
@Composable
fun PeopleByTeam(vm: ChatViewModel, members: List<Member>, version: Long, onMember: (String) -> Unit, onNewMember: () -> Unit, onTeam: (String) -> Unit) {
    val teams by TeamCore.teams.collectAsState()
    if (members.isEmpty()) {
        Column(Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.padding(top = 80.dp))
            Text(L.teams.homeLists.noMembersYet, style = MaterialTheme.typography.titleMedium)
            Text(L.teams.homeLists.membersAreAiColleaguesEachHas,
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
            TextButton(onClick = onNewMember, modifier = Modifier.padding(top = 8.dp)) { Text(L.teams.homeLists.createYourFirstMember) }
        }
        return
    }
    val inTeams = teams.flatMap { it.members }.toSet()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
        teams.forEach { t ->
            item(key = "t" + t.id) {
                Row(Modifier.fillMaxWidth().clickable { onTeam(t.id) }.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(t.name.uppercase(), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                        if (t.purpose.isNotBlank()) Text(t.purpose, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    val chat = remember(t.id, version) { TeamCore.chats().firstOrNull { it.kind == ChatKind.TEAM && it.teamId == t.id } }
                    val unread = remember(chat, version) { chat?.let { TeamCore.unread(it) } ?: 0 }
                    Text(L.teams.homeLists.teamChat, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    if (unread > 0) UnreadDot()
                }
            }
            items(members.filter { it.id in t.members }, key = { "m" + t.id + it.id }) { m -> PersonRow(vm, m, version, if (m.id == t.lead) L.teams.homeLists.lead else null) { onMember(m.id) } }
        }
        val rest = members.filter { it.id !in inTeams }
        if (rest.isNotEmpty()) {
            if (teams.isNotEmpty()) item(key = "rest") {
                Text(L.teams.homeLists.notInATeam, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 16.dp, top = 14.dp, bottom = 4.dp))
            }
            items(rest, key = { "r" + it.id }) { m -> PersonRow(vm, m, version, null) { onMember(m.id) } }
        }
    }
}

@Composable
private fun PersonRow(vm: ChatViewModel, m: Member, version: Long, badge: String?, onClick: () -> Unit) {
    val h = remember(m, version) { MemberHealth.check(vm, m) }
    val working = remember(m.id, version) { TeamCore.isWorking(m.id) }
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        MemberFace(m, 42.dp, faceStateOf(m.id, m.paused, working, h.ok))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(m.name + (badge?.let { " · $it" } ?: ""), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                // saved a lesson or a note about someone since the user last opened its Growth tab (docs/teams/05-growth.md)
                if (remember(m.id, version) { ai.antigem.data.teams.growth.Growth.grew(m.id) }) Text(L.teams.homeLists.newLesson,
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(start = 8.dp))
            }
            Text(
                when {
                    m.paused -> L.teams.homeLists.paused
                    working -> TeamCore.stateLine(m.id).replaceFirstChar { it.uppercase() }
                    !h.ok -> L.teams.homeLists.cantWorkReason(h.reason)
                    else -> listOf(m.role, MemberHealth.agentName(m.agentKind)).filter { it.isNotBlank() }.joinToString(" · ")
                },
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun UnreadDot() {
    Box(Modifier.padding(start = 6.dp).size(8.dp).background(MaterialTheme.colorScheme.primary, CircleShape))
}

/** Chats: team chats and groups (dot = something for you), DM topics, then members' side chats (muted, read-only). */
@Composable
fun ChatsAll(members: List<Member>, version: Long, onOpenChat: (TeamSession) -> Unit, onChat: (String) -> Unit) {
    val chats = remember(version) { TeamCore.chats() }
    val topics = remember(members, version) {
        members.flatMap { m -> TeamCore.dmTopics(m.id).map { m to it } }.sortedByDescending { maxOf(it.second.lastTurnAt, it.second.createdAt) }
    }
    val talk = chats.filter { it.kind != ChatKind.SIDE }
    val side = chats.filter { it.kind == ChatKind.SIDE }
    if (talk.isEmpty() && topics.isEmpty() && side.isEmpty()) {
        Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            Text(L.teams.homeLists.noChatsYetTapNewTo, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
        items(talk, key = { "c" + it.id }) { ch -> ChatRow(ch, version, muted = false) { onChat(ch.id) } }
        items(topics, key = { "d" + it.second.id }) { (m, s) -> TopicRow(m, s, showName = true) { onOpenChat(s) } }
        if (side.isNotEmpty()) {
            item(key = "side") {
                Text(L.teams.homeLists.membersSideChatsYouCanRead, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 16.dp, top = 14.dp, bottom = 4.dp))
            }
            items(side, key = { "s" + it.id }) { ch -> ChatRow(ch, version, muted = true) { onChat(ch.id) } }
        }
    }
}

@Composable
private fun ChatRow(ch: TeamChat, version: Long, muted: Boolean, onClick: () -> Unit) {
    val last = remember(ch.id, version) { TeamCore.lines(ch.id, 1).lastOrNull() }
    val unread = remember(ch, version) { if (muted) 0 else TeamCore.unread(ch) }
    val faces = ch.memberIds.mapNotNull { TeamCore.member(it) }.take(3)
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(40.dp)) {
            faces.forEachIndexed { i, m -> MemberFace(m, 26.dp, modifier = Modifier.padding(start = (i * 7).dp, top = (i * 7).dp)) }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(ch.title + when (ch.kind) { ChatKind.TEAM -> L.teams.homeLists.teamChat2; ChatKind.SIDE -> ""; else -> " · group" },
                style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val who = last?.let { l -> when (l.speaker) { "user" -> "You"; "core" -> "AntiGem"; else -> TeamCore.member(l.speaker)?.name ?: "" } }
            Text(last?.let { "$who: ${it.text}" } ?: L.teams.homeLists.noMessagesYet, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (unread > 0) UnreadDot()
    }
}


@Composable
private fun TeamsUsageOverview(usage: ai.antigem.data.teams.store.TeamsDb.UsageOverview) {
    val number = remember {
        java.text.NumberFormat.getIntegerInstance(java.util.Locale.getDefault())
    }
    val cost = usage.costUsd?.let { "USD " + String.format(java.util.Locale.US, "%.4f", it) } ?: "—"

    Column(
        Modifier
            .fillMaxWidth()
            .padding(bottom = 14.dp)
            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(14.dp))
            .padding(14.dp)
    ) {
        Text(
            "Token usage · last 30 days",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold
        )
        Text(
            "Provider-reported ${number.format(usage.providerReportedTurns)} · estimated ${number.format(usage.estimatedTurns)} · mixed ${number.format(usage.mixedTurns)} · unknown ${number.format(usage.unknownTurns)}",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 3.dp, bottom = 10.dp)
        )
        Row(Modifier.fillMaxWidth()) {
            UsageMetric(L.components.tokenUsageDetails.inputTokens, number.format(usage.inputTokens), Modifier.weight(1f))
            UsageMetric(L.components.tokenUsageDetails.outputTokens, number.format(usage.outputTokens), Modifier.weight(1f))
        }
        Row(Modifier.fillMaxWidth().padding(top = 8.dp)) {
            UsageMetric(L.components.tokenUsageDetails.cacheRead, number.format(usage.cachedTokens), Modifier.weight(1f))
            UsageMetric(L.components.tokenUsageDetails.total, number.format(usage.totalTokens), Modifier.weight(1f))
        }
        Row(Modifier.fillMaxWidth().padding(top = 8.dp)) {
            UsageMetric(L.components.tokenUsageDetails.apiRequests, number.format(usage.apiCalls), Modifier.weight(1f))
            UsageMetric(L.components.tokenUsageDetails.cost, cost, Modifier.weight(1f))
        }
    }
}

@Composable
private fun UsageMetric(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier.padding(end = 8.dp)) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
    }
}

/** Activity: everything members did, side chats included (level 0: nothing here ever notifies). */
@Composable
fun ActivityFeed(version: Long) {
    val rows = remember(version) { TeamCore.activity(200) }
    val usage = remember(version) {
        TeamCore.usageOverview(System.currentTimeMillis() - 30L * 24 * 60 * 60 * 1000)
    }
    if (rows.isEmpty() && usage.turns == 0L) {
        Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            Text(L.teams.homeLists.nothingYetWhatMembersDoShows, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    val fmt = remember { java.text.SimpleDateFormat("EEE HH:mm", java.util.Locale.getDefault()) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 96.dp)) {
        item(key = "teams-token-usage") {
            TeamsUsageOverview(usage)
        }
        items(rows.size) { i ->
            val (at, text) = rows[i]
            Column(Modifier.padding(vertical = 5.dp)) {
                Text(fmt.format(java.util.Date(at)), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(text, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}
