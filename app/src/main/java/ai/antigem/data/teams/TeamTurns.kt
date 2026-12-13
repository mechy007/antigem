package ai.antigem.data.teams

import android.util.Log
import ai.antigem.data.attention.AttentionHub
import ai.antigem.data.remote.PromptExpansion
import ai.antigem.data.teams.engine.EngineRunner
import ai.antigem.data.teams.engine.EngineSession
import ai.antigem.data.teams.health.MemberHealth
import ai.antigem.data.teams.run.FreshChats
import ai.antigem.data.teams.run.TurnNotes
import ai.antigem.data.teams.run.TurnRunner
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

/**
 * A member's DM turns (docs/teams/03-conversations.md § DMs): run headlessly by the core, or typed on the chat screen and
 * decorated here. Fresh chats after a long idle (02-runtime.md § Fresh chats) and the life log live here too.
 */
object TeamTurns {
    private const val TAG = "TeamTurns"
    private val c get() = TeamCore

    data class TurnReply(val status: String, val text: String, val error: String?, val sessionId: String?, val nativeId: String?, val ms: Long)

    private fun lock(memberId: String) = c.memberLocks.getOrPut(memberId) { Mutex() }

    /**
     * Sends [text] to [m] in its newest DM topic (a new topic when [newTopic]) and waits for the answer. A topic that
     * waited past its fresh-chat rule continues in a fresh session with a summary. [onSent] gets the native chat id as soon
     * as the message is on its way (the screen opens it then).
     */
    suspend fun dm(
        m0: Member, text: String, newTopic: Boolean, listed: Boolean, allowGlobal: Boolean,
        /** The DM topic to continue (the chat on screen); null = the member's newest topic. */
        topicId: String? = null,
        /** Hidden text the member gets with this first message (a chat handed over to it). */
        carryIn: String? = null,
        /** Hidden news for this turn (a colleague's answer); the visible [text] is then only a marker. */
        extraNotes: String? = null,
        /** Enforce the caller's non-escalation guarantee against the current saved member access. */
        reviewOnly: Boolean = false,
        onSent: (nativeId: String) -> Unit = {}
    ): TurnReply = lock(m0.id).withLock {
        val m = c.member(m0.id) ?: return@withLock TurnReply("failed", "", "The member was deleted", null, null, 0)
        if (reviewOnly && Access.rank(m.access) > Access.rank(Access.READ)) {
            return@withLock TurnReply("failed", "", "Review-only collaboration stopped because this member's access is now above Read.", null, null, 0)
        }
        if (m.paused) return@withLock TurnReply("failed", "", "${m.name} is paused", null, null, 0)
        val h = healthy(m)
        if (!h.ok) return@withLock TurnReply("failed", "", "${m.name} can't work: ${h.reason}", null, null, 0)
        if (allowGlobal && c.engine.sharedTools(m.agentKind)) c.allowGlobalTools(m.agentKind)
        c.askGlobalToolsOnce(m.agentKind)
        var old = when {
            newTopic -> null
            topicId != null -> c.db.session(topicId)?.takeIf { !it.archived }
            else -> c.db.sessions(m.id).firstOrNull { it.place == Place.DM }
        }
        // a fresh start: the old topic is summarized into the first turn of a new session
        var carry: String? = null
        if (old != null) {
            val card = FreshChats.cardFor(c.files.readCompany(), m, h.model)
            val idle = System.currentTimeMillis() - (if (old.lastTurnAt > 0) old.lastTurnAt else old.createdAt)
            if (c.forceFresh.remove(old.id) || FreshChats.shouldStartFresh(card, Place.DM, idle, old.contextTokens)) {
                carry = runCatching { carryOver(m, old, card, h) }.onFailure { Log.w(TAG, "fresh start summary: ${it.message}") }.getOrNull()
                if (carry != null) {
                    c.db.putSession(old.copy(archived = true))
                    c.db.addActivity("fresh", "${m.name}'s chat started fresh (it was ~${old.contextTokens / 1000}k tokens, idle ${idle / 60_000} min)",
                        memberId = m.id)
                }
            }
        }
        val freshFrom = if (carry != null) old else null
        if (carry != null) old = null
        if (carryIn != null) carry = carryIn
        val sessionId = old?.id ?: ("s_" + UUID.randomUUID().toString().replace("-", "").take(12))
        val setup = c.setupFor(m, sessionId, h)
        val session: EngineSession
        var row: TeamSession
        if (old == null) {
            session = c.engine.start(m.agentKind, setup, allowGlobal = c.globalAllowed(m.agentKind))
            row = TeamSession(id = sessionId, memberId = m.id, agent = m.agentKind, nativeChatId = session.nativeId, place = Place.DM,
                title = "◆ ${m.name} · DM", listed = listed || (freshFrom?.listed == true),
                // agents with their own system prompt got the persona at creation
                setupHash = if (c.engine.personaInMessage(m.agentKind)) "" else setup.key,
                freshFrom = freshFrom?.id, freshCount = (freshFrom?.freshCount ?: -1) + 1,
                // a fresh start knows everything up to now through its carry-over
                lastLifeSeq = if (freshFrom != null) c.db.lastLifeSeq(m.id) else 0)
            // the gate knows the chat before the agent lists it: it never shows anywhere for a moment
            c.db.putSession(row)
            c.refreshHidden()
        } else {
            row = old
            session = c.live[sessionId] ?: c.engine.attach(m.agentKind, old.nativeChatId, setup)
        }
        c.live[sessionId] = session
        // "no, that's wrong…": recorded, and handed over with the nudge in this very turn (docs/teams/05-growth.md)
        if (extraNotes == null && carryIn == null && (old != null || freshFrom != null)) ai.antigem.data.teams.growth.Growth.onDmMessage(m, text)
        val why = if (extraNotes != null) "$extraNotes\nContinue where you left off with the user." else "The user writes to you in your DM."
        val notes = notesFor(m, row, setup, why, carry)
        val prompt = PromptExpansion.hidden(notes) + text
        c.turnState[sessionId] = 0L
        c.setWorking(m.id, "in a DM with you")
        val out = try {
            TurnRunner.run(session, prompt, onSent = { onSent(session.nativeId) })
        } finally {
            c.turnState[sessionId] = System.currentTimeMillis()
            c.setWorking(m.id, null)
        }
        val msgs = runCatching { session.messages() }.getOrDefault(emptyList())
        c.afterTurn(m.id, out.status == "done" && out.text.isNotBlank(), out.error)
        c.countTurn(
            m.id,
            userWork = extraNotes == null,
            usage = out.usage,
            providerId = m.agentKind.name
        )
        afterTurn(m, row, setup, if (extraNotes != null) "(a colleague's answer came back: ${extraNotes.take(100)})" else text,
            out.status, out.text, out.error, out.endedAt, msgs)
        TurnReply(out.status, out.text, out.error, sessionId, session.nativeId, out.endedAt - out.startedAt)
    }

    /** A colleague answered what [m] asked from its DM [row]: the member continues there (the user sees it). */
    suspend fun answerInDm(m: Member, row: TeamSession, answers: String) {
        dm(m, "↪ A colleague answered", newTopic = false, listed = row.listed, allowGlobal = false, topicId = row.id, extraNotes = answers)
    }

    /** The health check, waiting a moment for an agent whose first sign-in check has not answered yet (Claude at start). */
    suspend fun healthy(m: Member, work: Boolean = false): MemberHealth.Status {
        var h = MemberHealth.check(c.vm, m, work)
        if (!h.ok && h.fix == MemberHealth.Fix.SIGN_IN && m.agentKind == ai.antigem.domain.model.AgentKind.CLAUDE) {
            c.vm.claudeAccount.refreshStatus()
            repeat(20) {
                delay(500)
                h = MemberHealth.check(c.vm, m, work)
                if (h.ok) return h
            }
        }
        return h
    }

    /** The hidden part of a turn: persona (agents without a system prompt, when new or changed), why, carry-over, life log. */
    private fun notesFor(m: Member, row: TeamSession, setup: EngineRunner.Setup, why: String, carry: String?): String = buildString {
        // agents without a system prompt: whenever it changed; a chat that became the member's: its first turn (soft
        // until the agent's own setup applies)
        if ((c.engine.personaInMessage(m.agentKind) && row.setupHash != setup.key) || row.setupHash.isBlank()) {
            appendLine("Your identity and rules (keep them for this whole chat):")
            appendLine(setup.persona)
            appendLine()
        }
        if (carry != null) {
            appendLine(carry)
            appendLine()
        } else {
            TurnNotes.sinceLastHere(c.db.lifeSince(m.id, row.lastLifeSeq, 50, exceptSession = row.id))?.let { appendLine(it); appendLine() }
        }
        ai.antigem.data.teams.growth.Growth.feedbackFor(m)?.let { appendLine(it); appendLine() }
        append(why)
    }

    /**
     * Life log, session bookkeeping and the session's size after a turn. The life line is made by code (never asked from
     * the model): where, what the user asked, and the start of the member's answer.
     */
    private fun afterTurn(m: Member, row0: TeamSession, setup: EngineRunner.Setup, asked: String, status: String, text: String, error: String?,
                          endedAt: Long, msgs: List<ai.antigem.domain.model.ChatMessage>) {
        val place = "DM \"${clip(topicName(row0), 40)}\""
        val q = clip(PromptExpansion.collapse(asked), 120)
        c.db.addLife(m.id, place, when (status) {
            "done" -> "the user asked: \"$q\" · you answered: \"${clip(text.removePrefix("[${m.name}]").trim(), 220)}\""
            else -> "the user asked: \"$q\" · the turn $status: ${error.orEmpty().take(120)}"
        }, sessionId = row0.id)
        val tokens = if (msgs.isNotEmpty()) FreshChats.estimateTokens(msgs, setup.persona.length) else row0.contextTokens
        c.db.putSession(row0.copy(setupHash = setup.key, lastTurnAt = endedAt, lastLifeSeq = c.db.lastLifeSeq(m.id), contextTokens = tokens))
    }

    /** Summary + last lines (+ life log) of [old] for a fresh session's first turn; null when the old chat can't be read. */
    private suspend fun carryOver(m: Member, old: TeamSession, card: FreshCard, h: MemberHealth.Status): String? {
        val s = c.live[old.id] ?: c.engine.attach(old.agent, old.nativeChatId, c.setupFor(m, old.id, h))
        var msgs = s.messages()
        repeat(16) { if (msgs.isEmpty()) { delay(500); msgs = s.messages() } }
        if (msgs.isEmpty()) return null
        val summary = summarize(m, FreshChats.transcriptOf(msgs), card, h) ?: return null
        c.live.remove(old.id)?.let { runCatching { it.release() } }
        return buildString {
            appendLine("This chat continues an earlier chat with the user (it got long, so it was summarized).")
            appendLine("Summary of the earlier chat:")
            appendLine(summary.trim())
            FreshChats.lastLines(msgs, card.keepLines).takeIf { it.isNotBlank() }?.let { appendLine(); appendLine("Its last lines, word for word:"); appendLine(it) }
            if (card.withLifeLog) TurnNotes.sinceLastHere(c.db.lifeSince(m.id, old.lastLifeSeq, 50, exceptSession = old.id))?.let { appendLine(); appendLine(it) }
        }.trim()
    }

    /** One short helper turn on the member's agent (its summary model or talk model) that writes the summary. */
    private suspend fun summarize(m: Member, transcript: String, card: FreshCard, h: MemberHealth.Status): String? {
        val id = "h_" + UUID.randomUUID().toString().replace("-", "").take(12)
        val helper = m.copy(name = "Summarizer", role = "", about = "", access = Access.TALK,
            talk = ModelChoice(card.summaryModel.ifBlank { h.model }, ""))
        val setup = EngineRunner.Setup(key = "helper", sessionId = id, persona = "You write short, faithful summaries of chats. No tools.",
            token = TeamSecret.token(id), access = Access.TALK, folder = m.folder, model = helper.talk.model, effort = "", title = "◆ summary")
        val s = c.engine.start(m.agentKind, setup, allowGlobal = false)
        c.db.putSession(TeamSession(id = id, memberId = m.id, agent = m.agentKind, nativeChatId = s.nativeId, place = Place.HELPER,
            title = "◆ summary", archived = true))
        c.refreshHidden()
        return try {
            val prompt = (if (c.engine.personaInMessage(m.agentKind)) PromptExpansion.hidden(setup.persona) else "") +
                FreshChats.summaryPrompt(m.name, transcript, card.summaryTokens)
            TurnRunner.run(s, prompt).takeIf { it.status == "done" && it.text.isNotBlank() }?.text
        } finally {
            runCatching { s.release() }
        }
    }

    // ------------------------------------------------------------------ messages typed on the chat screen

    /**
     * A message typed on the chat screen. Not a member's chat: [text] itself (the same instance). A member's chat: the
     * text with the turn's hidden notes, or null when the core sends it itself (first message of a new DM, a fresh start).
     */
    fun intercept(chatId: String?, text: String): String? {
        if (chatId == null || !c.attached) return text
        c.pendingLinks.remove(chatId)?.let { memberId ->
            val m = c.member(memberId) ?: return text
            c.scope.launch { startOnScreen(m, text, newTopic = true) }
            return null
        }
        val row = c.db.sessionByNative(chatId) ?: return text
        val m = c.member(row.memberId) ?: return text
        val h = MemberHealth.check(c.vm, m)
        val card = FreshChats.cardFor(c.files.readCompany(), m, h.model)
        val idle = System.currentTimeMillis() - (if (row.lastTurnAt > 0) row.lastTurnAt else row.createdAt)
        if (row.place == Place.DM && (row.id in c.forceFresh || FreshChats.shouldStartFresh(card, Place.DM, idle, row.contextTokens))) {
            c.scope.launch { startOnScreen(m, text, newTopic = false, topicId = row.id) }
            return null
        }
        val setup = c.setupFor(m, row.id, h)
        ai.antigem.data.teams.growth.Growth.onDmMessage(m, text)
        val notes = notesFor(m, row, setup, "The user writes to you in your DM (on screen).", null)
        c.turnState[row.id] = 0L
        c.setWorking(m.id, "in a DM with you")
        c.scope.launch { watchScreenTurn(m, row, setup, chatId, text) }
        return PromptExpansion.hidden(notes) + text
    }

    /** Runs the turn headlessly and opens the chat on screen as soon as it is sent. */
    private suspend fun startOnScreen(m: Member, text: String, newTopic: Boolean, topicId: String? = null) {
        val r = runCatching {
            dm(m, text, newTopic = newTopic, listed = true, allowGlobal = false, topicId = topicId) { nativeId ->
                c.vm.openChatFromOutside(nativeId, m.agentKind)
            }
        }.getOrElse { TurnReply("failed", "", it.message, null, null, 0) }
        if (r.status == "failed" && r.nativeId == null) {
            ai.antigem.ui.components.AppToastHelper.showToast(r.error ?: "${m.name} could not answer", ai.antigem.ui.components.ChatToastType.ERROR)
        }
    }

    /** Follows a turn the screen's backend runs (the chat on screen) until it settles, then writes the life log. */
    private suspend fun watchScreenTurn(m: Member, row: TeamSession, setup: EngineRunner.Setup, chatId: String, asked: String) {
        val start = System.currentTimeMillis()
        var seen = false
        var idleSince = 0L
        try {
            while (System.currentTimeMillis() - start < 60 * 60_000L) {
                delay(1_000)
                val working = AttentionHub.chats.value[chatId]?.state == AttentionHub.WORKING ||
                    (c.vm.currentConversation.value?.id == chatId && c.vm.isStreaming.value)
                if (working) { seen = true; idleSince = 0L; continue }
                if (!seen && System.currentTimeMillis() - start < 30_000) continue
                if (idleSince == 0L) idleSince = System.currentTimeMillis()
                if (!seen || System.currentTimeMillis() - idleSince >= 2_000) break
            }
        } finally {
            c.turnState[row.id] = System.currentTimeMillis()
            c.setWorking(m.id, null)
        }
        val msgs = if (c.vm.currentConversation.value?.id == chatId) c.vm.messages.value else emptyList()
        val last = msgs.lastOrNull { it.role == ai.antigem.domain.model.MessageRole.ASSISTANT }
        val text = last?.let { ai.antigem.data.teams.run.FinalText.ofRaw(it.content).text }.orEmpty()
        afterTurn(m, c.db.session(row.id) ?: row, setup, asked, if (text.isNotBlank()) "done" else "ended", text, null, System.currentTimeMillis(), msgs)
    }

    private fun clip(s: String, max: Int): String {
        val t = s.trim().replace(Regex("\\s+"), " ")
        return if (t.length <= max) t else t.take(max - 1).trimEnd() + "…"
    }

    /** A DM topic's name for the life log: its chat's title, else when it started. */
    private fun topicName(s: TeamSession): String =
        c.vm.allConversations.value.firstOrNull { it.id == s.nativeChatId }?.title?.takeIf { it.isNotBlank() && it != "New Chat" }
            ?: "started ${java.text.SimpleDateFormat("EEE HH:mm", java.util.Locale.US).format(java.util.Date(s.createdAt))}"
}
