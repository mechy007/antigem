package ai.antigem.data.teams

import ai.antigem.domain.model.AgentKind
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Teams' data shapes (docs/teams/01-concepts.md, 10-storage-and-tools.md). Saved as JSON next to the Markdown files. */

internal val TeamJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
    prettyPrint = true
}

/** A model and its thinking level on the member's agent ("" = the agent's default). */
@Serializable
data class ModelChoice(val model: String = "", val effort: String = "")

/** A member's face: a pet (kind + colour set, or a picture pet pack), or an emoji on a colour. */
@Serializable
data class MemberLook(
    /** "pet" | "pack" | "emoji" */
    val kind: String = "pet",
    val pet: String = "GEMMY",
    val colorSet: Int = 0,
    val packId: String? = null,
    val emoji: String = "",
    val color: String = ""
)

/** Access levels (docs/teams/09-safety.md). */
object Access {
    const val TALK = "talk"
    const val READ = "read"
    const val EDIT = "edit"
    const val AUTO = "auto"
    const val FULL = "full"
    val ORDER = listOf(TALK, READ, EDIT, AUTO, FULL)
    fun rank(level: String): Int = ORDER.indexOf(level).let { if (it < 0) ORDER.indexOf(EDIT) else it }
}

@Serializable
data class Member(
    val id: String,
    /** One word, unique in the company, @-mentionable. */
    val name: String,
    val role: String = "",
    val about: String = "",
    val look: MemberLook = MemberLook(),
    /** Team ids; the first is the home team. */
    val teams: List<String> = emptyList(),
    val reportsTo: String? = null,
    /** [AgentKind] name. One agent per member. */
    val agent: String,
    /** Model and thinking level for chats. */
    val talk: ModelChoice = ModelChoice(),
    /** Model and thinking level for tasks (null = same as [talk]). */
    val work: ModelChoice? = null,
    val backupModels: List<String> = emptyList(),
    val access: String = Access.EDIT,
    val accessCeiling: String = Access.EDIT,
    val folder: String? = null,
    /** The user's own MCP servers this member may use (names). */
    val mcpServers: List<String> = emptyList(),
    val browser: Boolean = false,
    val growth: Boolean = true,
    val askBeforeSelf: Boolean = false,
    /** "smart" | "needs_you" | "off" */
    val notify: String = "smart",
    val paused: Boolean = false,
    /** Own fresh-chat rules (null = the agent's card in Settings → Teams → Fresh chats). */
    val fresh: FreshCard? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
) {
    val agentKind: AgentKind get() = runCatching { AgentKind.valueOf(agent) }.getOrDefault(AgentKind.CLAUDE)
    val workChoice: ModelChoice get() = work ?: talk
}

@Serializable
data class Team(
    val id: String,
    val name: String,
    val purpose: String = "",
    val lead: String? = null,
    val members: List<String> = emptyList(),
    val folder: String? = null,
    /** "leads" | "everyone" */
    val reach: String = "leads",
    val paused: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

@Serializable
data class CompanySettings(
    val schema: Int = 1,
    val workingAtOnce: Int = 2,
    val chiefId: String? = null,
    /** Show member-made team chats in the normal chat list too (power users). */
    val showTeamChatsInList: Boolean = false,
    /** Antigravity / DeepSeek Harness need a global MCP entry: "ask" | "allowed" | "declined" per agent name. */
    val globalTools: Map<String, String> = emptyMap(),
    /**
     * Fresh-chat rules (docs/teams/02-runtime.md § Fresh chats): one card per agent ([AgentKind] name) and optional cards
     * for one model ("CLAUDE:claude-opus-4-5"); a model card wins over its agent's card; no card = [FreshCard] defaults.
     */
    val fresh: Map<String, FreshCard> = emptyMap(),
    /** Everyone paused (Teams ⋮ → Pause all): no member starts work; DMs the user writes still answer. */
    val paused: Boolean = false,
    /** Let members work with fewer questions for a while: null (each its own level) | "auto" | "full" (never above a ceiling). */
    val raiseTo: String? = null,
    /** Member turns a day for work the user didn't directly ask for (0 = no limit). */
    val dayTurnCap: Int = 300,
    /** The day the cap was raised for ("yyyy-MM-dd"): no cap that day. */
    val capRaisedOn: String? = null,
    /** "smart" | "needs_you" | "off" (docs/teams/06-notifications.md § Step 5). */
    val notifyMode: String = "smart",
    val quiet: QuietHours = QuietHours(),
    /** Routines run at all (docs/teams/04-tasks.md § Recurring). Only routines the user added or accepted exist. */
    val routinesOn: Boolean = true,
    /** A run missed while AntiGem was closed: false = skip it; true = run the newest once when AntiGem is running again (≤ 12 h late). */
    val catchUpMissed: Boolean = false,
    /** One notification at a time of day with what happened since the last one (off unless the user turns it on). */
    val morning: MorningSummary = MorningSummary(),
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

@Serializable
data class MorningSummary(val on: Boolean = false, /** "HH:mm" */ val at: String = "08:00")

/** Quiet hours: notifications held, one summary when they end (docs/teams/06-notifications.md § Step 5). */
@Serializable
data class QuietHours(
    val followDnd: Boolean = true,
    val ownHours: Boolean = false,
    /** "HH:mm" */
    val from: String = "23:00",
    val to: String = "07:00",
    /** Still tell me when work is blocked on me (Needs you) during quiet hours. */
    val stillBlocked: Boolean = false
)

/** One "after X idle, when bigger than Y, start fresh" row. */
@Serializable
data class FreshRule(val idleMinutes: Int = 60, val minTokens: Int = 40_000)

/** The user's fresh-chat settings for one agent (or one model, or one member). Every field is user-controlled. */
@Serializable
data class FreshCard(
    /** "smart" (the rules) | "continue" (never fresh) | "fresh" (fresh after the first rule's idle time, any size) */
    val mode: String = "smart",
    /** Checked top to bottom; the first match starts fresh. */
    val rules: List<FreshRule> = listOf(FreshRule()),
    /** Sessions smaller than this always continue. */
    val neverBelowTokens: Int = 8_000,
    /** Start fresh whenever the session passes this size, idle or not (0 = off). */
    val hardLimitTokens: Int = 0,
    val dms: Boolean = true,
    val chats: Boolean = true,
    val side: Boolean = true,
    val tasks: Boolean = false,
    /** About how long the summary of the old chat is (300 – 8,000). */
    val summaryTokens: Int = 1_500,
    /** Newest lines of the old chat copied word for word after the summary (0 – 50). */
    val keepLines: Int = 10,
    val withLifeLog: Boolean = true,
    val withOpenTasks: Boolean = true,
    val withNotes: Boolean = true,
    /** Model that writes the summary ("" = the member's talk model). */
    val summaryModel: String = "",
    /** A short line in the new chat's activity ("Started fresh · saved ~92k tokens"). */
    val showInChat: Boolean = true
)

/** Where a session works (docs/teams/02-runtime.md § Sessions). */
object Place {
    const val DM = "dm"
    const val CHAT = "chat"
    const val SIDE = "side"
    const val TASK = "task"
    const val HELPER = "helper"
}

/** One native agent chat a member works in (`sessions` table). */
data class TeamSession(
    val id: String,
    val memberId: String,
    val agent: AgentKind,
    val nativeChatId: String,
    val place: String,
    val chatId: String? = null,
    val taskId: String? = null,
    val title: String = "",
    /** A DM the user opened: listed in the normal chat list. */
    val listed: Boolean = false,
    val setupHash: String = "",
    /** Last known size of the session's context (estimated from its messages when the agent gives none). */
    val contextTokens: Long = 0,
    /** The member's last life-log line this session was told about ("since you were last here"). */
    val lastLifeSeq: Long = 0,
    /** The last chat line (Teams transcript) this session has seen. */
    val lastLineSeq: Long = 0,
    /** The session this one continues (a fresh start), and how many fresh starts the topic had. */
    val freshFrom: String? = null,
    val freshCount: Int = 0,
    val archived: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val lastTurnAt: Long = 0,
    /** A provider-enforced no-execution session; persisted so opening it cannot restore worker tools. */
    val readOnlyRole: String? = null
)

/** Chat kinds of Teams' own transcripts (DMs are native chats, see [TeamSession]). */
object ChatKind {
    const val GROUP = "group"
    const val TEAM = "team"
    const val SIDE = "side"
}

/** A group, team chat or side chat (docs/teams/03-conversations.md). */
data class TeamChat(
    val id: String,
    val kind: String,
    val title: String,
    val memberIds: List<String>,
    /** Answers when nobody is named (the lead of a team chat). */
    val hostId: String? = null,
    val teamId: String? = null,
    val mutedUntil: Long = 0,
    /** "default" | "all" | "off" */
    val notifyMode: String = "default",
    /** The newest line the user has seen (unread = level ≥ 1 lines after it). */
    val lastReadSeq: Long = 0,
    /** Members held in this chat ("pause @Raj here"): skipped until released. */
    val holds: Set<String> = emptySet(),
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

/** One line of a chat transcript: only final words cross between members. */
data class ChatLine(
    val seq: Long = 0,
    val chatId: String,
    /** "user", "core" or a member id. */
    val speaker: String,
    val text: String,
    val replyTo: Long? = null,
    /** Member ids named in the line. */
    val mentions: List<String> = emptyList(),
    /** "[What Raj did: ran 3 commands, edited 2 files]" (made by code). */
    val digest: String? = null,
    val taskRef: String? = null,
    val reactions: String? = null,
    /** 0 log · 1 badge · 2 message · 3 needs you (docs/teams/06-notifications.md). */
    val level: Int = 0,
    /** The user line (seq) this line belongs to (one round of answers). */
    val round: Long? = null,
    val createdAt: Long = System.currentTimeMillis()
)

/** Everything that makes a member act (docs/teams/02-runtime.md § Letters and mailboxes). */
data class Letter(
    val id: String,
    /** Member id. */
    val to: String,
    /** message | answer | system */
    val kind: String,
    val chatId: String? = null,
    val taskId: String? = null,
    /** "user", "core" or a member id. */
    val from: String,
    val text: String,
    /** The session an answer goes back to (a side-chat answer resumes the asker where it asked). */
    val replyToSession: String? = null,
    val priority: Int = 5,
    val rootId: String? = null,
    val createdAt: Long = System.currentTimeMillis()
)

/** Task statuses (docs/teams/04-tasks.md § States). */
object TaskStatus {
    const val TODO = "todo"
    const val DOING = "doing"
    const val WAITING = "waiting"
    const val NEEDS_YOU = "needs_you"
    const val REVIEW = "review"
    const val DONE = "done"
    const val FAILED = "failed"
    const val CANCELLED = "cancelled"
    val SETTLED = setOf(DONE, FAILED, CANCELLED)
}

/** The one way work is handed out (docs/teams/04-tasks.md). */
data class TeamTask(
    val id: String,
    val num: Int,
    val title: String,
    val brief: String,
    val doneWhen: String? = null,
    val owner: String,
    val team: String? = null,
    /** "user" or a member id. */
    val requester: String,
    /** Where the requester asked (a session id; null for the user). The report goes back there. */
    val requesterSession: String? = null,
    /** The chat whose card shows this task (and where a user's report is posted). */
    val cardChat: String? = null,
    val cardSeq: Long? = null,
    val parent: String? = null,
    val rootId: String,
    val depth: Int = 0,
    val needs: List<String> = emptyList(),
    val reviewer: String? = null,
    val status: String = TaskStatus.TODO,
    /** One line about the latest change ("Raj: writing the endpoint", "Review found 2 issues"). */
    val note: String = "",
    val result: String = "",
    val evidence: String = "",
    val question: String? = null,
    val sessionId: String? = null,
    /** Owner turns run on this task. */
    val attempts: Int = 0,
    val rework: Int = 0,
    /** The user's own words that started the tree (quoted in every brief card). */
    val userWords: String? = null,
    /** Questions asked on this task and their answers, one per line (the reviewer reads them too). */
    val qa: String = "",
    /** The routine this task is a run of (its result goes to the routine's chat, not a report). */
    val routineId: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val startedAt: Long? = null,
    val doneAt: Long? = null,
    val updatedAt: Long = System.currentTimeMillis(),
    /** Project-run and routing metadata; null on legacy/non-project tasks. */
    val projectRunId: String? = null,
    val primaryCategory: String? = null,
    val secondaryCategories: List<String> = emptyList(),
    val customCategoryName: String? = null,
    val assignmentMode: String? = null,
    val assignmentLocked: Boolean = false,
    val fallbackAllowed: Boolean = false,
    val assignmentSource: String? = null,
    val assignmentReason: String? = null,
    val assignmentUpdatedAt: Long? = null
) {
    val settled: Boolean get() = status in TaskStatus.SETTLED
}

/**
 * A routine (docs/teams/04-tasks.md § Recurring): the user's recurring work for one member. Only the user makes them
 * (or accepts a member's suggestion); each run is a task whose final words go to [postTo] ("NOTHING NEW" posts nothing).
 */
data class Routine(
    val id: String,
    val memberId: String,
    val title: String,
    /** A [ai.antigem.data.teams.timers.RoutineSchedule] spec: "daily 09:00", "weekdays 09:00", "weekly mon,thu 09:00", "every 3h", "once 2026-12-06 09:00". */
    val schedule: String,
    val instructions: String,
    /** The Teams chat its results go to. */
    val postTo: String?,
    /** Results as level 2 (a notification) instead of level 1 (a badge). */
    val notify: Boolean = false,
    val alsoAtNight: Boolean = false,
    val paused: Boolean = false,
    val lastRunAt: Long = 0,
    val nextRunAt: Long = 0,
    /** JSON: runs, skipped, nothingNew, fails, failsInRow, last ("what happened last"), day + runsToday. */
    val stats: String = "{}",
    val createdAt: Long = System.currentTimeMillis()
)
