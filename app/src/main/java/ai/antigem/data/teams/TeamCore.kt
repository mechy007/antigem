package ai.antigem.data.teams

import android.app.Application
import android.util.Log
import ai.antigem.data.agent.AgentTeamLinks
import ai.antigem.data.agent.HiddenChats
import ai.antigem.data.local.LocalEnvironmentManager
import ai.antigem.data.teams.engine.EngineRunner
import ai.antigem.data.teams.engine.EngineSession
import ai.antigem.data.teams.health.MemberHealth
import ai.antigem.data.teams.run.Persona
import ai.antigem.data.teams.run.TurnRunner
import ai.antigem.data.teams.store.TeamFiles
import ai.antigem.data.teams.chats.ChatRouter as ChatRouterOrder
import ai.antigem.data.teams.store.TeamsDb
import ai.antigem.domain.model.AgentKind
import ai.antigem.ui.chat.ChatViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * The Team core (docs/teams/02-runtime.md): the only entry point for Teams' screens and tools. Members and their files,
 * member sessions on every agent with persona and `team_mcp`, one turn at a time per member, the life log, the hidden-chat
 * gate. Turns themselves: [TeamTurns]. Letters, group chats and tasks come with their phases.
 */
object TeamCore {
    private const val TAG = "TeamCore"
    /** A tool call still counts this long after its member's turn ended (agents finish their last calls late). */
    private const val TOOL_GRACE_MS = 15_000L

    internal lateinit var app: Application
    internal lateinit var vm: ChatViewModel
    lateinit var files: TeamFiles
        private set
    internal lateinit var db: TeamsDb
    internal lateinit var engine: EngineRunner
    internal val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Volatile
    var attached = false
        private set

    private val _members = MutableStateFlow<List<Member>>(emptyList())
    val members: StateFlow<List<Member>> = _members.asStateFlow()
    private val _teams = MutableStateFlow<List<Team>>(emptyList())
    val teams: StateFlow<List<Team>> = _teams.asStateFlow()
    private val _company = MutableStateFlow(CompanySettings())
    val company: StateFlow<CompanySettings> = _company.asStateFlow()
    /** Bumps whenever sessions, the life log or member states change (screens re-read then). */
    private val _version = MutableStateFlow(0L)
    val version: StateFlow<Long> = _version.asStateFlow()

    /** Live engine sessions by our session id. */
    internal val live = ConcurrentHashMap<String, EngineSession>()
    /** Session id → 0 while its turn runs, else when it ended (for [isTurnLive]). */
    internal val turnState = ConcurrentHashMap<String, Long>()
    /** Member id → what it is doing now (one line). */
    internal val working = ConcurrentHashMap<String, String>()
    internal val memberLocks = ConcurrentHashMap<String, Mutex>()
    /** Empty chats on screen the user linked to a member (chat id → member id): its first message starts the member's DM. */
    internal val pendingLinks = ConcurrentHashMap<String, String>()
    /** DM sessions whose next message starts fresh (chat ⋮ → Start fresh now). */
    internal val forceFresh: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val _pending = MutableStateFlow<Map<String, String>>(emptyMap())
    val pending: StateFlow<Map<String, String>> = _pending.asStateFlow()

    fun attach(application: Application, viewModel: ChatViewModel) {
        if (attached) return
        app = application
        vm = viewModel
        TeamSecret.init(app)
        files = TeamFiles.under(LocalEnvironmentManager.getHomeDir(app))
        files.root.mkdirs()
        db = TeamsDb(app, files.dbFile)
        engine = EngineRunner(app, scope, vm)
        // Initialize and probe the portable Rust core at the same lifecycle boundary as Teams.
        // A missing native library is diagnostic only; existing provider sessions remain available.
        val rustRuntime = ai.antigem.data.rust.NativeRuntimeBridge.runtimeInfo()
        if (rustRuntime == null) {
            Log.w(TAG, "Rust runtime unavailable; native token/context operations are disabled")
        } else {
            Log.i(TAG, "Rust runtime ready: $rustRuntime")
        }
        // a member's chat on the normal chat screen keeps its persona and tools
        AgentTeamLinks.claude = { id ->
            screenSetup(id)?.let { setup ->
                if (setup.readOnlyRole == "planning" || setup.readOnlyRole == "review") {
                    engine.claudePlanningSetup(setup)
                } else {
                    engine.claudeSetup(setup)
                }
            }
        }
        AgentTeamLinks.codex = { id -> screenSetup(id)?.let { engine.codexSetup(it) } }
        attached = true
        scope.launch {
            runCatching { reload(); refreshHidden() }.onFailure { Log.w(TAG, "load: ${it.message}") }
            ai.antigem.data.teams.mail.Scheduler.start()
            ai.antigem.data.teams.mail.Scheduler.kick()
            ai.antigem.data.teams.safety.TeamNeeds.reload()
            ai.antigem.data.teams.safety.Broker.start()
            // routines the user set: the next one's time wakes the clock while AntiGem runs in the background
            runCatching { ai.antigem.data.teams.timers.RoutineAlarm.schedule(app) }
            // every minute: quiet hours end → one summary; routines due; the morning summary (docs/teams/06, 04 § Recurring)
            while (true) {
                kotlinx.coroutines.delay(60_000)
                runCatching { ai.antigem.data.teams.attention.TeamNotifier.tick() }
                runCatching { ai.antigem.data.teams.timers.Routines.tick(ai.antigem.data.teams.mail.Scheduler.startedAt) }
                runCatching { ai.antigem.data.teams.attention.TeamNotifier.morningTick() }
            }
        }
    }

    fun reload() {
        _members.value = files.listMembers()
        _teams.value = files.listTeams()
        _company.value = files.readCompany()
        bump()
    }

    internal fun bump() { _version.value = _version.value + 1 }

    internal fun refreshHidden() {
        val (all, listed) = db.allNativeIds()
        HiddenChats.set(all, listed, files.readCompany().showTeamChatsInList)
        listedMembers = db.listedMembers()
        bump()
    }

    /** Native chat id → member id of the member chats in the chat list (kept in memory: the list asks for every row). */
    @Volatile
    private var listedMembers: Map<String, String> = emptyMap()

    /** The member whose DM [nativeId] is, when it is in the chat list (its row shows the member's face and name). */
    fun memberOfListedChat(nativeId: String): Member? = if (!attached) null else listedMembers[nativeId]?.let { member(it) }

    /** "Teams: 2 working · 1 needs you" for AntiGem's own notification; null while nothing is going on. */
    fun statusLine(): String? {
        if (!attached) return null
        val w = working.size
        val n = ai.antigem.data.teams.safety.TeamNeeds.items.value.size
        if (w == 0 && n == 0) return null
        return ai.antigem.i18n.L.teams.teamCore.teamsValue(listOfNotNull(
            w.takeIf { it > 0 }?.let { ai.antigem.i18n.L.teams.teamCore.countWorking(it) },
            n.takeIf { it > 0 }?.let { ai.antigem.i18n.L.teams.teamCore.countNeedYou(it) }
        ).joinToString(" · "))
    }

    fun member(id: String?): Member? = id?.let { k -> _members.value.firstOrNull { it.id == k || it.name.equals(k, true) } }

    // ------------------------------------------------------------------ tool identity

    fun isTurnLive(sessionId: String): Boolean {
        val s = turnState[sessionId] ?: return false
        return s == 0L || System.currentTimeMillis() - s < TOOL_GRACE_MS
    }

    fun sessionIdOfNative(nativeId: String): String? = if (!attached) null else db.sessionByNative(nativeId)?.id

    fun memberOfSession(sessionId: String): Member? {
        if (!attached) return null
        val s = db.session(sessionId) ?: return null
        return member(s.memberId)
    }

    /** The member whose chat [nativeId] is (a DM on screen), or the member an empty chat was linked to. */
    fun memberOfChat(nativeId: String?): Member? {
        if (!attached || nativeId == null) return null
        pendingLinks[nativeId]?.let { return member(it) }
        return db.sessionByNative(nativeId)?.let { member(it.memberId) }
    }

    fun stateLine(memberId: String): String {
        val m = member(memberId) ?: return "gone"
        if (m.paused) return "paused"
        working[m.id]?.let { return it }
        val h = MemberHealth.check(vm, m)
        return if (h.ok) "ready" else "can't work: ${h.reason}"
    }

    fun isWorking(memberId: String) = working.containsKey(memberId)

    /** Member id → (why it can't work, until when): set by a turn that failed for a reason the agent's state doesn't show. */
    private val blocked = ConcurrentHashMap<String, Pair<String, Long>>()
    private val blockingError = Regex("credit|billing|quota|insufficient|payment|subscribe|usage limit|unauthori[sz]ed|\\b401\\b|\\b403\\b|" +
        "not logged in|log ?in again|sign ?in|api key|model .{0,40}(not found|does not exist|not available|not supported)|no such model", RegexOption.IGNORE_CASE)

    /** Why [memberId] can't work right now because of its last failed turn (null: nothing known). */
    fun blockedReason(memberId: String): String? {
        val (why, until) = blocked[memberId] ?: return null
        if (System.currentTimeMillis() > until) { blocked.remove(memberId); return null }
        return why
    }

    /** After every member turn: a failure the agent's own state can't see (no credits, signed out, model gone) blocks it a while. */
    /** Counts one member turn for the daily budget: [userWork] = the user directly asked for it (DMs, rounds, user tasks). */
    fun countTurn(
        memberId: String,
        userWork: Boolean,
        usage: TurnRunner.UsageSummary? = null,
        providerId: String? = null,
        taskId: String? = null,
        projectRunId: String? = null
    ) {
        val task = taskId?.let { db.task(it) }
        val attributedProjectRunId = projectRunId ?: task?.projectRunId
            ?: task?.rootId?.let { rootId -> db.task(rootId)?.projectRunId }
        db.addUsage(
            turnId = UUID.randomUUID().toString(),
            memberId = memberId,
            place = if (userWork) "user" else "free",
            tokensIn = usage?.inputTokens ?: 0,
            tokensOut = usage?.outputTokens ?: 0,
            tokensCached = usage?.cachedTokens ?: 0,
            cost = usage?.costUsd,
            providerId = providerId,
            modelId = usage?.modelId,
            usageSource = usage?.source ?: "unknown",
            tokensCacheCreation = usage?.cacheCreationTokens ?: 0,
            tokensReasoning = usage?.reasoningTokens ?: 0,
            tokensTotal = usage?.totalTokens ?: 0,
            apiCalls = usage?.requestCount ?: 0,
            projectRunId = attributedProjectRunId,
            taskId = taskId
        )
        bump()
    }

    /** Team usage overview for the selected time window; unavailable before Teams storage is attached. */
    fun usageOverview(since: Long = System.currentTimeMillis() - 30L * 24 * 60 * 60 * 1000): TeamsDb.UsageOverview =
        if (attached) db.usageOverview(since) else TeamsDb.UsageOverview()

    /** Source-aware usage for one project run; cached input remains a subset of input tokens. */
    fun projectRunUsageOverview(
        projectRunId: String,
        since: Long = 0L
    ): TeamsDb.UsageOverview =
        if (attached) db.usageOverview(since = since, projectRunId = projectRunId)
        else TeamsDb.UsageOverview()

    /** Teams ⋮ → Pause all / Resume all: running turns stop and go back to the mailbox; DMs the user writes still answer. */
    fun setPausedAll(paused: Boolean) {
        saveCompany(files.readCompany().copy(paused = paused))
        if (paused) stopRunning { true }
        ai.antigem.data.teams.mail.Scheduler.kick()
    }

    fun setTeamPaused(teamId: String, paused: Boolean) {
        val t = _teams.value.firstOrNull { it.id == teamId } ?: return
        files.writeTeam(t.copy(paused = paused))
        reload()
        if (paused) stopRunning { s -> member(s)?.teams?.contains(teamId) == true }
        ai.antigem.data.teams.mail.Scheduler.kick()
    }

    /** A member is paused now: by itself, by a paused team, or everyone. */
    fun isPaused(m: Member): Boolean = m.paused || _company.value.paused || _teams.value.any { it.paused && it.id in m.teams }

    private fun stopRunning(which: (String) -> Boolean) {
        db.sessions().filter { turnState[it.id] == 0L && it.place != Place.DM && which(it.memberId) }.forEach { s ->
            live[s.id]?.let { e -> scope.launch { runCatching { e.stop() } } }
        }
    }

    /** Antigravity / DeepSeek Harness members need one global MCP entry: asked once in Needs you (09-safety.md § Agents…). */
    fun askGlobalToolsOnce(agent: AgentKind) {
        if (!engine.sharedTools(agent)) return
        if (files.readCompany().globalTools[agent.name] != null) return
        ai.antigem.data.teams.safety.TeamNeeds.add(id = "setup-" + agent.name, kind = "setup", memberId = null, taskId = null, chatId = null,
            itemId = agent.name, tool = "setup",
            text = "Add the Teams tools to ${MemberHealth.agentName(agent)}? Members on it can then see colleagues, write to them and take tasks. " +
                "It adds one MCP entry to its settings; other chats are refused by the tools themselves.",
            why = "for members on ${MemberHealth.agentName(agent)}")
    }

    fun afterTurn(memberId: String, ok: Boolean, error: String?) {
        if (ok) { if (blocked.remove(memberId) != null) bump(); return }
        val e = error ?: return
        if (!blockingError.containsMatchIn(e)) return
        val first = blocked[memberId] == null
        blocked[memberId] = e.trim().take(140) to System.currentTimeMillis() + 30 * 60_000L
        if (first) db.addActivity("health", "${member(memberId)?.name ?: "A member"} can't work: ${e.take(120)}", memberId = memberId)
        bump()
    }

    private val messageTimes = ConcurrentHashMap<String, ArrayDeque<Long>>()

    /** team_message rate limit: at most 6 a minute per member (docs/teams/09-safety.md § Loops). */
    fun allowMessage(memberId: String): Boolean {
        val q = messageTimes.getOrPut(memberId) { ArrayDeque() }
        val now = System.currentTimeMillis()
        synchronized(q) {
            while (q.isNotEmpty() && now - q.first() > 60_000) q.removeFirst()
            if (q.size >= 6) return false
            q.addLast(now)
        }
        return true
    }

    /** What [memberId] is doing now (null: nothing); screens refresh. */
    internal fun setWorking(memberId: String, line: String?) {
        if (line == null) working.remove(memberId) else working[memberId] = line
        bump()
    }

    fun recordNote(memberId: String, about: String, text: String) {
        db.addActivity("note", "${member(memberId)?.name ?: "A member"} noted about $about: ${text.take(120)}", memberId = memberId)
        bump()
    }

    // ------------------------------------------------------------------ members

    data class NewMember(
        val name: String, val agent: AgentKind, val role: String = "", val about: String = "",
        val model: String = "", val effort: String = "", val soul: String = "", val access: String = Access.EDIT,
        val folder: String? = null, val look: MemberLook = MemberLook(), val workModel: String = "", val workEffort: String = ""
    )

    fun createMember(n: NewMember): Result<Member> = runCatching {
        check(attached) { "Teams is not ready yet" }
        val name = cleanName(n.name)
        require(name.isNotEmpty()) { "A member needs a one-word name" }
        require(_members.value.none { it.name.equals(name, true) }) { "There is already a member called $name" }
        require(n.agent != AgentKind.LOCAL) { "On-device chats can't be team members" }
        val m = Member(
            id = "m_" + UUID.randomUUID().toString().replace("-", "").take(10), name = name, role = n.role.trim(), about = n.about.trim(),
            look = n.look, agent = n.agent.name, talk = ModelChoice(n.model.trim(), n.effort.trim()),
            work = if (n.workModel.isBlank() && n.workEffort.isBlank()) null else ModelChoice(n.workModel.trim(), n.workEffort.trim()),
            access = n.access, accessCeiling = if (Access.rank(n.access) > Access.rank(Access.EDIT)) n.access else Access.EDIT,
            folder = n.folder
        )
        files.writeMember(m)
        if (n.soul.isNotBlank()) files.writeMemberFile(m.id, "SOUL.md", n.soul.trim() + "\n")
        askGlobalToolsOnce(n.agent)
        reload()
        db.addActivity("member", "${m.name} joined", memberId = m.id)
        m
    }

    fun cleanName(raw: String) = raw.trim().split(Regex("\\s+")).firstOrNull()?.filter { it.isLetterOrDigit() || it == '-' || it == '_' }.orEmpty().take(24)

    /** Saves [m] (the persona reaches its chats on their next message: setups are compared by key). */
    fun updateMember(m: Member): Result<Unit> = runCatching {
        // a changed agent or model: try again at once
        member(m.id)?.let { old -> if (old.agent != m.agent || old.talk != m.talk || old.work != m.work) blocked.remove(m.id) }
        require(_members.value.none { it.id != m.id && it.name.equals(m.name, true) }) { "There is already a member called ${m.name}" }
        files.writeMember(m.copy(updatedAt = System.currentTimeMillis()))
        reload()
    }

    fun readFile(memberId: String, name: String) = files.readMemberFile(memberId, name)

    fun writeFile(memberId: String, name: String, text: String) {
        files.writeMemberFile(memberId, name, text)
        bump()
    }

    suspend fun deleteMember(id: String) {
        val sessions = db.sessions(id, includeArchived = true)
        sessions.forEach { s ->
            // Removing an OpenCode agent is a durable config + live-reload operation. If it fails,
            // abort member deletion and keep the member's files/identity so cleanup can be retried.
            if (s.agent == AgentKind.OPENCODE) engine.removeOpenCodeAgent(s.id)
            live.remove(s.id)?.let { runCatching { it.release() } }
        }
        // its chats stay in their agents, hidden: the gate keeps their ids
        val name = member(id)?.name ?: "A member"
        files.deleteMember(id)
        reload()
        db.addActivity("member", "$name left", memberId = id)
    }

    fun health(memberId: String): MemberHealth.Status? = member(memberId)?.let { MemberHealth.check(vm, it) }

    fun sessionsOf(memberId: String): List<TeamSession> = db.sessions(memberId)

    fun sessionRow(id: String): TeamSession? = if (attached) db.session(id) else null

    /** The member's DM topics, newest first (the chats the user can open). */
    fun dmTopics(memberId: String): List<TeamSession> = db.sessions(memberId).filter { it.place == Place.DM }

    /** The member's life log, newest first (the Activity of its page). */
    fun lifeOf(memberId: String, limit: Int = 100) = db.lifeSince(memberId, 0, limit).asReversed()

    // ------------------------------------------------------------------ DMs

    /** Sends [text] to [memberId] in its DM (a new topic when [newTopic]) and waits for its answer (tests, Jarvis later). */
    suspend fun dm(memberId: String, text: String, newTopic: Boolean = false, allowGlobal: Boolean = false, listed: Boolean = false): TeamTurns.TurnReply {
        check(attached) { "Teams is not ready yet" }
        val m = member(memberId) ?: error("No member $memberId")
        return TeamTurns.dm(m, text, newTopic, listed, allowGlobal)
    }

    /** The chat screen: a message typed in a member's chat (see [TeamTurns.intercept]). */
    fun interceptScreenMessage(chatId: String?, text: String): String? = TeamTurns.intercept(chatId, text)

    /** An empty chat on screen becomes [memberId]'s new DM: its first message starts it (agent chip → Members, New chat). */
    fun linkEmptyChat(chatId: String, memberId: String) {
        pendingLinks[chatId] = memberId
        _pending.value = HashMap(pendingLinks)
    }

    fun unlinkEmptyChat(chatId: String) {
        pendingLinks.remove(chatId)
        _pending.value = HashMap(pendingLinks)
    }

    /** "Make this chat Raj's": an existing chat of the member's agent becomes one of its DM topics from the next message on. */
    fun adoptChat(nativeId: String, memberId: String): Result<Unit> = runCatching {
        val m = member(memberId) ?: error("No member")
        require(db.sessionByNative(nativeId) == null) { "This chat already belongs to a member" }
        val conv = vm.allConversations.value.firstOrNull { it.id == nativeId } ?: error("Chat not found")
        require(conv.agent == m.agentKind) { "${m.name} works on another agent" }
        db.putSession(TeamSession(id = "s_" + UUID.randomUUID().toString().replace("-", "").take(12), memberId = m.id, agent = m.agentKind,
            nativeChatId = nativeId, place = Place.DM, title = conv.title, listed = true))
        refreshHidden()
        db.addActivity("member", "${m.name} took over the chat \"${conv.title.take(40)}\"", memberId = m.id)
    }

    /**
     * "Continue with a member…": a new DM topic of [memberId] that starts with the end of chat [conv] (its final words,
     * hidden) and opens on screen. Returns at once; the member's answer arrives in the new chat.
     */
    fun continueWith(memberId: String, conv: ai.antigem.domain.model.Conversation, messages: List<ai.antigem.domain.model.ChatMessage>) {
        val m = member(memberId) ?: return
        val tail = ai.antigem.data.teams.run.FreshChats.transcriptOf(messages, maxChars = 12_000)
        val carry = "The user handed you their chat \"${conv.title.take(80)}\" to continue. Its end (\"Member\" = the agent that " +
            "worked there, not you):\n\n$tail\n\nSay in two or three lines what you understood and what you would do next."
        scope.launch {
            TeamTurns.dm(m, "Continue my chat \"${conv.title.take(60)}\".", newTopic = true, listed = true, allowGlobal = false, carryIn = carry) { id ->
                vm.openChatFromOutside(id, m.agentKind)
            }
        }
    }

    /** Chat ⋮ → Start fresh now: the member chat [nativeId]'s next message continues in a fresh chat with a summary. */
    fun startFreshNext(nativeId: String): Boolean {
        val s = db.sessionByNative(nativeId) ?: return false
        if (s.place != Place.DM) return false
        forceFresh += s.id
        return true
    }

    // ------------------------------------------------------------------ letters, teams, chats (Phase 2)

    /** Puts a letter in a member's mailbox (the scheduler runs it). */
    fun post(letter: Letter) {
        db.addLetter(letter)
        bump()
    }

    fun chats(): List<TeamChat> = if (attached) db.chats() else emptyList()

    fun chat(id: String): TeamChat? = if (attached) db.chat(id) else null

    fun lines(chatId: String, limit: Int = 300): List<ChatLine> = db.lines(chatId, 0, limit)

    fun unread(chat: TeamChat): Int = db.unreadFor(chat.id, chat.lastReadSeq)

    fun markRead(chatId: String) {
        val chat = db.chat(chatId) ?: return
        val last = db.lastLineSeq(chatId)
        if (last > chat.lastReadSeq) { db.putChat(chat.copy(lastReadSeq = last)); bump() }
    }

    fun activity(limit: Int = 200) = db.activity(limit)

    /** A new team: its folder of notes, its team chat (the lead hosts it), and the members' home teams. */
    fun createTeam(name: String, purpose: String, leadId: String?, memberIds: List<String>): Result<Team> = runCatching {
        require(name.isNotBlank()) { "A team needs a name" }
        require(_teams.value.none { it.name.equals(name.trim(), true) }) { "There is already a team called ${name.trim()}" }
        val ids = (listOfNotNull(leadId) + memberIds).distinct().filter { member(it) != null }
        val t = Team(id = "t_" + UUID.randomUUID().toString().replace("-", "").take(8), name = name.trim(), purpose = purpose.trim(),
            lead = leadId ?: ids.firstOrNull(), members = ids)
        files.writeTeam(t)
        ids.forEach { id -> member(id)?.let { m -> if (t.id !in m.teams) files.writeMember(m.copy(teams = m.teams + t.id)) } }
        db.putChat(TeamChat(id = "c_" + UUID.randomUUID().toString().replace("-", "").take(10), kind = ChatKind.TEAM, title = t.name,
            memberIds = ChatRouterOrder.ordered(ids, t.lead), hostId = t.lead, teamId = t.id))
        reload()
        db.addActivity("team", "Team ${t.name} was made", teamId = t.id)
        t
    }

    fun updateTeam(t: Team): Result<Unit> = runCatching {
        val old = _teams.value.firstOrNull { it.id == t.id } ?: error("No team")
        files.writeTeam(t.copy(updatedAt = System.currentTimeMillis()))
        (old.members - t.members.toSet()).forEach { id -> member(id)?.let { files.writeMember(it.copy(teams = it.teams - t.id)) } }
        (t.members - old.members.toSet()).forEach { id -> member(id)?.let { if (t.id !in it.teams) files.writeMember(it.copy(teams = it.teams + t.id)) } }
        db.chats().firstOrNull { it.kind == ChatKind.TEAM && it.teamId == t.id }?.let {
            db.putChat(it.copy(title = t.name, memberIds = ChatRouterOrder.ordered(t.members, t.lead), hostId = t.lead))
        }
        reload()
    }

    fun writeTeamNotes(teamId: String, text: String) {
        TeamFiles.writeText(java.io.File(files.teamDir(teamId), "TEAM.md"), text)
        bump()
    }

    fun deleteTeam(teamId: String) {
        val t = _teams.value.firstOrNull { it.id == teamId } ?: return
        t.members.forEach { id -> member(id)?.let { files.writeMember(it.copy(teams = it.teams - teamId)) } }
        db.chats().filter { it.teamId == teamId }.forEach { db.deleteChat(it.id) }
        files.deleteTeam(teamId)
        reload()
    }

    /** A group chat of the user and [memberIds]; [hostId] answers when nobody is named. */
    fun createGroup(title: String, memberIds: List<String>, hostId: String?): Result<TeamChat> = runCatching {
        val ids = memberIds.distinct().filter { member(it) != null }
        require(ids.isNotEmpty()) { "Pick at least one member" }
        val host = hostId?.takeIf { it in ids } ?: ids.first()
        val chat = TeamChat(id = "c_" + UUID.randomUUID().toString().replace("-", "").take(10), kind = ChatKind.GROUP,
            title = title.trim().ifBlank { ids.mapNotNull { member(it)?.name }.joinToString(", ") }, memberIds = ChatRouterOrder.ordered(ids, host), hostId = host)
        db.putChat(chat)
        bump()
        chat
    }

    /** Chat ⋮ → Mute (0 = unmute): no notifications from this chat until then. */
    fun muteChat(chatId: String, until: Long) {
        db.chat(chatId)?.let { db.putChat(it.copy(mutedUntil = until)) }
        bump()
    }

    fun deleteChat(chatId: String) {
        db.deleteChat(chatId)
        bump()
    }

    // ------------------------------------------------------------------ setups

    /** The setup of the member chat [nativeId] for the screen's backends (null: not a member's chat). */
    private fun screenSetup(nativeId: String): EngineRunner.Setup? {
        if (!attached) return null
        val session = db.sessionByNative(nativeId) ?: return null
        val inferredRole = session.readOnlyRole ?: when (session.place) {
            Place.HELPER -> "planning".takeIf { db.projectRuns().any { run -> run.planningSessionId == session.id } }
            Place.TASK -> "review".takeIf {
                session.taskId?.let { id -> db.task(id) }?.let { task ->
                    task.projectRunId != null && task.reviewer == session.memberId
                } == true
            }
            else -> null
        }
        if (inferredRole != null) {
            // Resolve the isolation contract before looking up the member. A deleted member must
            // never turn a persisted planner/reviewer transcript into an ordinary executable chat.
            if (inferredRole !in setOf("planning", "review")) return null
            if (session.readOnlyRole != inferredRole) db.putSession(session.copy(readOnlyRole = inferredRole))
            val snapshot = when (inferredRole) {
                "planning" -> db.projectRuns().firstOrNull { it.planningSessionId == session.id }?.planningModel
                "review" -> session.taskId?.let { db.task(it) }?.projectRunId?.let { db.projectRun(it) }
                    ?.workers?.firstOrNull { it.memberId == session.memberId }
                else -> null
            }
            val agent = snapshot?.agentId?.let { id -> runCatching { AgentKind.valueOf(id) }.getOrNull() }
                ?: session.agent
            if (!ai.antigem.data.teams.project.PlanningProviderPolicy.supports(agent)) return null
            val model = snapshot?.modelId?.takeIf { it.isNotBlank() }.orEmpty()
            val effort = snapshot?.effort.orEmpty()
            val member = member(session.memberId)
            if (member == null) {
                return EngineRunner.Setup(
                    key = "readonly:${inferredRole}:${session.id}",
                    sessionId = session.id,
                    persona = "AntiGem isolated read-only session. No execution, shell, edits, writes, task dispatch, or Team MCP access. ${ai.antigem.data.teams.project.PlanningProviderPolicy.READ_ONLY_PERSONA_MARKER}",
                    token = "",
                    access = Access.READ,
                    folder = null,
                    model = model,
                    effort = effort,
                    title = "Read-only · ${session.title}",
                    readOnlyRole = inferredRole
                )
            }
            val readOnlyMember = member.copy(
                agent = agent.name,
                talk = ModelChoice(model, effort),
                work = ModelChoice(model, effort),
                backupModels = emptyList(),
                access = Access.READ
            )
            val health = MemberHealth.Status(ok = true, model = model, effort = effort)
            val base = if (inferredRole == "review") {
                reviewSetupFor(readOnlyMember, session.id, health)
            } else {
                planningSetupFor(readOnlyMember, session.id, health)
            }
            return base.copy(readOnlyRole = inferredRole)
        }
        val m = member(session.memberId) ?: return null
        return setupFor(m, session.id, MemberHealth.check(vm, m))
    }

    internal fun setupFor(
        m: Member,
        sessionId: String,
        h: MemberHealth.Status,
        work: Boolean = false,
        modelOverride: String? = null,
        effortOverride: String? = null,
        planningOnly: Boolean = false,
        readOnlyRole: String = "planning"
    ): EngineRunner.Setup {
        val shared = engine.sharedTools(m.agentKind)
        val token = TeamSecret.token(sessionId)
        val persona = Persona.build(Persona.Input(
            member = m,
            soul = files.readMemberFile(m.id, "SOUL.md"),
            self = files.readMemberFile(m.id, "SELF.md"),
            people = files.readMemberFile(m.id, "PEOPLE.md"),
            memory = files.readMemberFile(m.id, "MEMORY.md"),
            you = files.readYou(),
            teams = _teams.value,
            teamNotes = _teams.value.associate { it.id to files.readTeamNotes(it.id) },
            roster = _members.value,
            hasTools = !planningOnly && (!shared || globalAllowed(m.agentKind)),
            hasReadOnlyTools = planningOnly,
            readOnlyRole = readOnlyRole,
            meToken = if (shared && !planningOnly) token else null,
            stats = _members.value.filter { it.id != m.id }.mapNotNull { o -> ai.antigem.data.teams.growth.Growth.statsLine(m.id, o.id)?.let { o.id to it } }.toMap()
        ))
        val choice = if (work) m.workChoice else m.talk
        val selectedModel = modelOverride?.takeIf { it.isNotBlank() } ?: h.model.ifBlank { choice.model }
        val selectedEffort = effortOverride ?: h.effort.ifBlank { choice.effort }
        return EngineRunner.Setup(
            key = Persona.hash(persona, m.access, selectedModel, selectedEffort),
            sessionId = sessionId, persona = persona, token = if (planningOnly) "" else token,
            access = if (planningOnly) Access.TALK else m.access,
            folder = m.folder, model = selectedModel, effort = selectedEffort,
            title = "◆ ${m.name}",
            readOnlyRole = if (planningOnly) readOnlyRole else null
        )
    }

    /** Build a boss persona with no team token/MCP tools and explicit read-only analysis capabilities. */
    internal fun planningSetupFor(
        m: Member,
        sessionId: String,
        health: MemberHealth.Status
    ): EngineRunner.Setup = setupFor(m, sessionId, health, planningOnly = true)

    /** Build an independent project peer-review session with no Team MCP tools or execution access. */
    internal fun reviewSetupFor(
        m: Member,
        sessionId: String,
        health: MemberHealth.Status
    ): EngineRunner.Setup = setupFor(m, sessionId, health, work = true, planningOnly = true, readOnlyRole = "review")

    internal fun globalAllowed(agent: AgentKind) = files.readCompany().globalTools[agent.name] == "allowed"

    internal fun allowGlobalTools(agent: AgentKind) {
        val c = files.readCompany()
        if (c.globalTools[agent.name] == "allowed") return
        saveCompany(c.copy(globalTools = c.globalTools + (agent.name to "allowed")))
    }

    fun saveCompany(c: CompanySettings) {
        files.writeCompany(c.copy(updatedAt = System.currentTimeMillis()))
        _company.value = files.readCompany()
        refreshHidden()
    }

    // ------------------------------------------------------------------ debug admin

    fun hiddenSnapshot(): Pair<Set<String>, Set<String>> = HiddenChats.team.value to HiddenChats.hiddenFromList.value

    fun listedInDrawer(nativeId: String): Boolean = vm.conversations.value.any { it.id == nativeId }
}
