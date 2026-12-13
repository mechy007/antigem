package ai.antigem.data.teams.mail

import android.util.Log
import ai.antigem.data.teams.Letter
import ai.antigem.data.teams.TeamCore
import ai.antigem.data.teams.chats.ChatTurns
import ai.antigem.data.teams.health.MemberHealth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * The mailbox scheduler (docs/teams/02-runtime.md § The scheduler): members with letters, not busy, not paused, able to
 * work, at most "members working at once" together; all letters of one member for the same place go into one turn.
 * Letters stay in teams.db until their turn ran. Letters left from before AntiGem closed (a killed app, a cut turn) are
 * **held**: nothing runs by itself after a restart; the user sees them and picks Continue or Drop.
 */
object Scheduler {
    private const val TAG = "TeamScheduler"
    private val c get() = TeamCore
    private val kicks = Channel<Unit>(Channel.CONFLATED)
    private val running = ConcurrentHashMap<String, Job>()
    /** Member id → the chat its running turn is in (Stop). */
    private val runningChat = ConcurrentHashMap<String, String>()
    @Volatile
    private var started = false
    /** When this AntiGem process started Teams: letters older than this are held until the user decides. */
    @Volatile
    var startedAt = System.currentTimeMillis()
        private set
    @Volatile
    private var released = false

    /** What waits from before AntiGem closed: one line per member and place ("Raj · Core", "Lin · task #9"). */
    data class Held(val count: Int, val places: List<String>)
    private val _held = kotlinx.coroutines.flow.MutableStateFlow(Held(0, emptyList()))
    val held: kotlinx.coroutines.flow.StateFlow<Held> = _held

    fun start() {
        if (started) return
        started = true
        startedAt = System.currentTimeMillis()
        c.scope.launch {
            while (true) {
                withTimeoutOrNull(30_000L) { kicks.receive() }
                runCatching { tick() }.onFailure { Log.w(TAG, "tick: ${it.message}") }
            }
        }
    }

    fun kick() { kicks.trySend(Unit) }

    fun isRunning(memberId: String) = running.containsKey(memberId)

    /** Stop the member's turn in [chatId] (the chat's Stop button). */
    fun stopTurn(memberId: String, chatId: String) {
        if (runningChat[memberId] != chatId) return
        val row = c.db.sessions(memberId).firstOrNull { it.chatId == chatId && !it.archived } ?: return
        c.live[row.id]?.let { s -> c.scope.launch { runCatching { s.stop() } } }
    }

    /** Stop the member's turn on task [taskId] (cancel, reassign). */
    fun stopTask(memberId: String, taskId: String) {
        val row = c.db.sessions(memberId).firstOrNull { it.taskId == taskId && !it.archived } ?: return
        c.live[row.id]?.let { s -> c.scope.launch { runCatching { s.stop() } } }
    }

    /** The user directly asked for this: a round they started, or a task whose request came from them. */
    fun userWork(batch: List<Letter>): Boolean = batch.any { l ->
        when {
            l.taskId != null -> c.db.task(l.taskId)?.let { t -> c.db.task(t.rootId)?.requester == "user" } == true
            l.chatId != null -> l.from == "core" && l.kind == "message" || l.kind == "report"
            else -> false
        }
    }

    private fun isHeld(l: Letter) = !released && l.createdAt < startedAt

    /** The user: Continue the work that waited from before AntiGem closed (each turn is told it may have been cut). */
    fun continueHeld() {
        c.db.pendingLetters().filter { isHeld(it) }.forEach { l ->
            c.db.updateLetterText(l.id, "(AntiGem was closed while this waited or ran: check what is already done before redoing anything.) " + l.text)
        }
        released = true
        _held.value = Held(0, emptyList())
        c.db.addActivity("resume", "You continued the work that waited from before AntiGem closed")
        c.bump()
        kick()
    }

    /** The user: Drop it. Its tasks are cancelled quietly (no reports, nobody is woken), chat turns are forgotten. */
    fun dropHeld() {
        val list = c.db.pendingLetters().filter { isHeld(it) }
        c.db.markDelivered(list.map { it.id })
        list.mapNotNull { l -> l.taskId?.let { c.db.task(it)?.rootId } }.distinct()
            .forEach { ai.antigem.data.teams.tasks.TaskEngine.dropTreeQuietly(it, "dropped: AntiGem closed while it waited") }
        released = true
        _held.value = Held(0, emptyList())
        c.db.addActivity("resume", "You dropped ${list.size} things that waited from before AntiGem closed")
        c.bump()
    }

    private fun publishHeld(pending: List<Letter>) {
        if (released) return
        val held = pending.filter { isHeld(it) }
        val places = held.groupBy { it.to to placeOf(it) }.keys.map { (to, place) ->
            val name = c.member(to)?.name ?: "A member"
            when {
                place.startsWith("t:") -> "$name · task #${c.db.task(place.removePrefix("t:"))?.num ?: "?"}"
                place.startsWith("c:") -> "$name · ${c.db.chat(place.removePrefix("c:"))?.title ?: "a chat"}"
                else -> "$name · a DM"
            }
        }
        val h = Held(held.size, places)
        if (h != _held.value) _held.value = h
    }

    private fun placeOf(l: Letter) = l.taskId?.let { "t:$it" } ?: l.chatId?.let { "c:$it" } ?: l.replyToSession?.let { "s:$it" } ?: "x"

    @Synchronized
    private fun tick() {
        val all = c.db.pendingLetters()
        publishHeld(all)
        val pending = all.filter { !isHeld(it) }
        if (pending.isEmpty()) return
        // battery saver, low battery or a hot phone: one at a time, only what the user asked for
        val low = Power.low(c.app)
        val limit = if (low) 1 else c.company.value.workingAtOnce.coerceIn(1, 4)
        val byMember = pending.groupBy { it.to }
        val order = byMember.entries.sortedWith(compareBy({ e -> e.value.minOf { it.priority } }, { e -> e.value.minOf { it.createdAt } }))
        for ((memberId, letters) in order) {
            if (running.size >= limit) break
            if (running.containsKey(memberId)) continue
            val m = c.member(memberId)
            if (m == null) { c.db.markDelivered(letters.map { it.id }); continue }
            if (c.isPaused(m)) continue
            val lock = c.memberLocks.getOrPut(m.id) { Mutex() }
            if (lock.isLocked) continue // busy in a DM: answers when free
            val first = letters.minWith(compareBy({ it.priority }, { it.createdAt }))
            val place = placeOf(first)
            val batch = letters.filter { placeOf(it) == place }
            val hasProjectWork = batch.any { letter ->
                letter.taskId?.let { c.db.task(it)?.projectRunId != null } == true
            }
            // Project TaskTurns validates the immutable captured provider/model snapshot itself.
            // Mixed batches are safe too: each ordinary task performs its own health check in sessionFor.
            if (!hasProjectWork && !MemberHealth.check(c.vm, m).ok) continue
            if (low && !userWork(batch)) continue
            // the daily budget: work the user didn't directly ask for waits (docs/teams/09-safety.md § Budgets)
            if (!userWork(batch) && ai.antigem.data.teams.safety.Budget.exhausted()) {
                ai.antigem.data.teams.safety.TeamNeeds.add(id = "budget-" + ai.antigem.data.teams.safety.Budget.today(), kind = "budget",
                    memberId = null, taskId = null, chatId = null, itemId = "", tool = "budget",
                    text = "Today's team budget (${c.company.value.dayTurnCap} member turns) is used. Work members started waits until tomorrow; your own chats still answer.",
                    why = "the daily budget in Teams settings")
                continue
            }
            first.chatId?.let { runningChat[m.id] = it }
            running[m.id] = c.scope.launch {
                val retryTaskIds = linkedSetOf<String>()
                val redispatchTaskIds = linkedSetOf<String>()
                try {
                    // a DM answer takes the member's lock itself (TeamTurns.answerInDm)
                    val dmAnswer = first.taskId == null && first.chatId == null && c.db.session(first.replyToSession.orEmpty())?.chatId == null
                    when {
                        dmAnswer -> ChatTurns.run(m, batch)
                        first.taskId != null -> lock.withLock {
                            // A place batch can contain several independent tasks. Run each task's
                            // letters separately so processing one cannot consume the others.
                            batch.filter { it.taskId != null }
                                .groupBy { it.taskId!! }
                                .forEach { (taskId, taskLetters) ->
                                    try {
                                        when (ai.antigem.data.teams.tasks.TaskTurns.run(m, taskLetters)) {
                                            ai.antigem.data.teams.tasks.TaskTurns.RunResult.RETRY -> retryTaskIds += taskId
                                            ai.antigem.data.teams.tasks.TaskTurns.RunResult.REDISPATCH -> redispatchTaskIds += taskId
                                            ai.antigem.data.teams.tasks.TaskTurns.RunResult.NONE -> Unit
                                        }
                                    } catch (cancelled: CancellationException) {
                                        throw cancelled
                                    } catch (failure: Throwable) {
                                        Log.w(TAG, "task $taskId turn: ${failure.message}")
                                    }
                                }
                        }
                        else -> lock.withLock { ChatTurns.run(m, batch) }
                    }
                } catch (t: Throwable) {
                    Log.w(TAG, "turn of ${m.name}: ${t.message}")
                } finally {
                    try {
                        c.db.markDelivered(batch.map { it.id })
                    } catch (failure: Exception) {
                        Log.w(TAG, "could not acknowledge task batch for ${m.name}: ${failure.message}")
                    }
                    // Redispatch a TODO task when the old owner turn discovered a superseded assignment
                    // (including A→B→A). Retry only when the owner turn explicitly requested another attempt.
                    // dispatchIfReady atomically deduplicates pending start letters by task and owner.
                    (retryTaskIds + redispatchTaskIds).forEach { taskId ->
                        runCatching {
                            c.db.task(taskId)?.takeIf { it.status == ai.antigem.data.teams.TaskStatus.TODO }
                                ?.let { ai.antigem.data.teams.tasks.TaskEngine.dispatchIfReady(it) }
                        }.onFailure { failure -> Log.w(TAG, "could not redispatch task $taskId: ${failure.message}") }
                    }
                    running.remove(m.id)
                    runningChat.remove(m.id)
                    kick()
                }
            }
        }
    }
}
