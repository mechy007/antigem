package ai.antigem.data.teams.collaboration

import ai.antigem.data.teams.Access
import ai.antigem.data.teams.Member
import ai.antigem.data.teams.TeamCore
import ai.antigem.data.teams.TeamTurns
import ai.antigem.i18n.L
import android.content.Context
import android.util.AtomicFile
import android.util.Log
import java.io.File
import java.io.IOException
import java.nio.charset.StandardCharsets
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * A bounded multi-member collaboration workflow built on AntiGem Teams' existing member sessions.
 *
 * It deliberately does not create a second provider runtime: every participant uses TeamTurns/EngineRunner,
 * its own configured provider login, model, health checks, quota reporting and permission policy.
 * The first pass is independent; the second is a cross-review; one selected lead arbitrates the collected
 * evidence. There is no unbounded debate/retry loop and no automatic code execution.
 */
object WorkspaceCollaboration {
    const val MAX_PARTICIPANTS = 4
    const val MAX_ANALYSIS_CHARS = 5_000
    const val MAX_REVIEW_CHARS = 1_500

    @Serializable
    data class AgentResult(
        val memberId: String,
        val memberName: String,
        val provider: String,
        val model: String,
        val status: String,
        val text: String = "",
        val error: String? = null,
        val nativeConversationId: String? = null,
        val teamSessionId: String? = null,
        val durationMs: Long? = null
    )

    @Serializable
    data class Snapshot(
        val id: String = "",
        val objective: String = "",
        /** idle | independent_analysis | peer_review | arbitration | completed | failed */
        val phase: String = "idle",
        val participantIds: List<String> = emptyList(),
        val analyses: List<AgentResult> = emptyList(),
        val reviews: List<AgentResult> = emptyList(),
        val decision: AgentResult? = null,
        val error: String? = null,
        val startedAt: Long? = null,
        val completedAt: Long? = null,
        @Transient val persistenceWarning: String? = null
    ) {
        val isRunning: Boolean
            get() = phase in setOf("independent_analysis", "peer_review", "arbitration")
    }

    private const val TAG = "WorkspaceCollaboration"
    private const val SCHEMA_VERSION = 1
    private val snapshotJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val mutex = Mutex()
    private val persistenceMutex = Mutex()
    private val _state = MutableStateFlow(Snapshot())
    val state: StateFlow<Snapshot> = _state.asStateFlow()
    private var atomicFile: AtomicFile? = null
    private var baseFile: File? = null
    private var persistenceLoaded = false
    private var persistenceBlocked = false
    private var persistenceWarning: String? = null

    @Serializable
    private data class DiskSnapshot(val schemaVersion: Int, val snapshot: Snapshot)

    /** Restore the last collaboration result from app-private storage; never overwrite unreadable/future data. */
    suspend fun initialize(context: Context) = withContext(Dispatchers.IO) {
        persistenceMutex.withLock {
            if (persistenceLoaded) return@withLock
            val directory = File(context.applicationContext.filesDir, "workspace")
            if (!directory.exists() && !directory.mkdirs() && !directory.isDirectory) {
                throw IOException("Could not create workspace storage.")
            }
            val file = File(directory, "latest-collaboration.json")
            baseFile = file
            atomicFile = AtomicFile(file)
            if (file.exists() || File(file.path + ".bak").exists()) {
                try {
                    val snapshot = atomicFile!!.openRead().bufferedReader(StandardCharsets.UTF_8).use {
                        snapshotJson.decodeFromString<DiskSnapshot>(it.readText())
                    }
                    require(snapshot.schemaVersion == SCHEMA_VERSION) {
                        "Unsupported collaboration snapshot schema: ${snapshot.schemaVersion}"
                    }
                    val restored = snapshot.snapshot
                    _state.value = if (restored.isRunning) {
                        restored.copy(
                            phase = "failed",
                            error = "AntiGem closed before this collaboration finished. Its provider conversations are retained; restart the review to continue.",
                            completedAt = System.currentTimeMillis()
                        )
                    } else {
                        restored
                    }
                } catch (error: Exception) {
                    persistenceBlocked = true
                    persistenceWarning = L.workspace.main.collaborationRestoreFailed
                    _state.value = _state.value.copy(persistenceWarning = persistenceWarning)
                    Log.w(TAG, "Could not restore collaboration snapshot; preserving the file", error)
                }
            }
            persistenceLoaded = true
        }
    }

    private suspend fun persistSnapshot() = withContext(Dispatchers.IO) {
        persistenceMutex.withLock {
            if (!persistenceLoaded || persistenceBlocked) return@withLock
            val target = atomicFile ?: return@withLock
            val bytes = snapshotJson.encodeToString(
                DiskSnapshot(SCHEMA_VERSION, _state.value.copy(persistenceWarning = null))
            ).toByteArray(StandardCharsets.UTF_8)
            val stream = try {
                target.startWrite()
            } catch (error: Exception) {
                persistenceBlocked = true
                persistenceWarning = L.workspace.main.collaborationSaveFailed(error.message ?: L.workspace.main.storageError)
                _state.value = _state.value.copy(persistenceWarning = persistenceWarning)
                Log.w(TAG, "Could not start collaboration snapshot write", error)
                return@withLock
            }
            try {
                stream.write(bytes)
                stream.fd.sync()
                target.finishWrite(stream)
                val recovered = target.openRead().use { it.readBytes() }
                if (!recovered.contentEquals(bytes)) {
                    throw IOException("The collaboration snapshot was not committed; AtomicFile recovery would restore an older snapshot.")
                }
                persistenceWarning = null
                _state.value = _state.value.copy(persistenceWarning = null)
            } catch (error: Exception) {
                runCatching { target.failWrite(stream) }
                persistenceBlocked = true
                persistenceWarning = L.workspace.main.collaborationSaveFailed(error.message ?: L.workspace.main.storageError)
                _state.value = _state.value.copy(persistenceWarning = persistenceWarning)
                Log.w(TAG, "Could not commit collaboration snapshot", error)
            }
        }
    }

    /**
     * Runs one independent-analysis → peer-review → arbitration cycle.
     *
     * Selected members must have Talk or Read access. This keeps this analysis workflow from escalating
     * their configured permissions. The workflow never enables global tools and does not run implementation.
     */
    suspend fun run(objective: String, memberIds: List<String>): Snapshot = mutex.withLock {
        try {
        check(TeamCore.attached) { "AntiGem Teams is not ready yet." }
        val brief = objective.trim()
        require(brief.isNotBlank()) { "Enter a project objective first." }
        require(brief.length <= 8_000) { "The objective must be 8,000 characters or fewer." }

        val distinctIds = memberIds.distinct()
        require(distinctIds.size in 2..MAX_PARTICIPANTS) {
            "Choose between 2 and $MAX_PARTICIPANTS AI team members."
        }
        val membersById = TeamCore.members.value.associateBy { it.id }
        val selected = distinctIds.map { id ->
            membersById[id] ?: error("A selected team member is no longer available.")
        }
        val unsafe = selected.filter { Access.rank(it.access) > Access.rank(Access.READ) }
        require(unsafe.isEmpty()) {
            "Review-only collaboration requires Talk or Read access. Change access for: ${unsafe.joinToString { it.name }}."
        }
        val id = UUID.randomUUID().toString()
        _state.value = Snapshot(
            id = id,
            objective = brief,
            phase = "independent_analysis",
            participantIds = distinctIds,
            analyses = selected.map { queuedResult(it) },
            startedAt = System.currentTimeMillis(),
            persistenceWarning = persistenceWarning
        )
        persistSnapshot()

        val analyses = selected.mapInParallel { member ->
            updateResult(member.id, "analyses", "running")
            val result = invoke(
                member = member,
                prompt = independentPrompt(brief),
                newTopic = true
            )
            updateResult(member.id, "analyses", result.status, result)
            result
        }
        _state.value = _state.value.copy(analyses = analyses)
        persistSnapshot()

        val successfulAnalyses = analyses.filter { it.status == "done" && it.text.isNotBlank() }
        if (successfulAnalyses.size < 2) {
            return@withLock finishFailure(
                "Fewer than two members returned a usable independent analysis. Check provider availability and team member health."
            )
        }

        _state.value = _state.value.copy(
            phase = "peer_review",
            reviews = successfulAnalyses.map { queuedResult(selected.first { member -> member.id == it.memberId }) }
        )
        persistSnapshot()
        val reviews = successfulAnalyses.mapInParallel { reviewer ->
            updateResult(reviewer.memberId, "reviews", "running")
            val result = asyncResult(reviewer, selected, successfulAnalyses, brief)
            updateResult(reviewer.memberId, "reviews", result.status, result)
            result
        }
        _state.value = _state.value.copy(reviews = reviews)
        persistSnapshot()

        val successfulReviews = reviews.filter { it.status == "done" && it.text.isNotBlank() }
        if (successfulReviews.isEmpty()) {
            return@withLock finishFailure(
                "Independent analyses were collected, but no peer review completed. No decision was published."
            )
        }

        val lead = selected.firstOrNull { it.id == successfulAnalyses.first().memberId } ?: selected.first()
        _state.value = _state.value.copy(phase = "arbitration")
        persistSnapshot()
        val decisionPrompt = arbitrationPrompt(brief, successfulAnalyses, successfulReviews)
        val leadAnalysis = successfulAnalyses.first { it.memberId == lead.id }
        val leadReview = successfulReviews.firstOrNull { it.memberId == lead.id }
        val decision = invoke(
            lead,
            decisionPrompt,
            newTopic = false,
            topicId = leadReview?.teamSessionId ?: leadAnalysis.teamSessionId
        )
        _state.value = _state.value.copy(
            decision = decision,
            phase = if (decision.status == "done" && decision.text.isNotBlank()) "completed" else "failed",
            error = decision.error ?: if (decision.text.isBlank()) "The arbitration agent returned no decision." else null,
            completedAt = System.currentTimeMillis()
        )
        persistSnapshot()
        _state.value
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) {
                if (_state.value.isRunning) {
                    _state.value = _state.value.copy(
                        phase = "failed",
                        error = "Collaboration was interrupted before it finished. Completed provider conversations are retained; start a new review to continue.",
                        completedAt = System.currentTimeMillis(),
                        persistenceWarning = persistenceWarning
                    )
                }
                persistSnapshot()
            }
            throw cancelled
        }
    }

    private suspend fun asyncResult(
        reviewer: AgentResult,
        selected: List<Member>,
        analyses: List<AgentResult>,
        objective: String
    ): AgentResult {
        val member = selected.first { it.id == reviewer.memberId }
        val otherAnalyses = analyses.filterNot { it.memberId == reviewer.memberId }
        val prompt = buildString {
            appendLine("PEER REVIEW ONLY — do not implement or change files.")
            appendLine("Objective: ${objective.take(4_000)}")
            appendLine()
            appendLine("Review the following independent proposals. Identify incorrect assumptions, missing requirements, unsupported claims, security/safety risks, and the smallest set of tests or evidence needed.")
            appendLine("Do not merely agree. Distinguish verified facts from assumptions. Give concrete corrections and explain any unresolved disagreement.")
            otherAnalyses.forEach { analysis ->
                appendLine()
                appendLine("Proposal from ${analysis.memberName} (${analysis.provider}/${analysis.model}):")
                appendLine(analysis.text.take(2_500))
            }
            appendLine()
            appendLine("Return: critical findings, evidence/verification gaps, recommended corrections, and a one-line verdict.")
        }
        return invoke(member, prompt, newTopic = false, topicId = reviewer.teamSessionId).copy(memberName = reviewer.memberName)
    }

    private fun queuedResult(member: Member) = AgentResult(
        memberId = member.id,
        memberName = member.name,
        provider = member.agentKind.name,
        model = member.talk.model.ifBlank { member.agent },
        status = "queued"
    )

    private suspend fun updateResult(
        memberId: String,
        field: String,
        status: String,
        result: AgentResult? = null
    ) {
        _state.update { current ->
            fun replaced(rows: List<AgentResult>): List<AgentResult> = rows.map { row ->
                if (row.memberId != memberId) row else result ?: row.copy(status = status)
            }
            when (field) {
                "analyses" -> current.copy(analyses = replaced(current.analyses))
                "reviews" -> current.copy(reviews = replaced(current.reviews))
                else -> current
            }
        }
        persistSnapshot()
    }

    private suspend fun invoke(member: Member, prompt: String, newTopic: Boolean, topicId: String? = null): AgentResult {
        return try {
            require(newTopic || !topicId.isNullOrBlank()) {
                "The collaboration topic is unavailable; refusing to send review content to an unrelated DM."
            }
            val reply = TeamTurns.dm(
                m0 = member,
                text = prompt,
                newTopic = newTopic,
                allowGlobal = false,
                listed = false,
                topicId = topicId,
                reviewOnly = true
            )
            AgentResult(
                memberId = member.id,
                memberName = member.name,
                provider = member.agentKind.name,
                model = member.talk.model.ifBlank { member.agent },
                status = reply.status,
                text = reply.text.take(MAX_ANALYSIS_CHARS),
                error = reply.error,
                nativeConversationId = reply.nativeId,
                teamSessionId = reply.sessionId,
                durationMs = reply.ms
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            AgentResult(
                memberId = member.id,
                memberName = member.name,
                provider = member.agentKind.name,
                model = member.workChoice.model.ifBlank { member.talk.model },
                status = "failed",
                error = error.message ?: error::class.java.simpleName
            )
        }
    }

    private suspend fun <T, R> List<T>.mapInParallel(block: suspend (T) -> R): List<R> =
        coroutineScope { map { value -> async(Dispatchers.IO) { block(value) } }.awaitAll() }

    private suspend fun finishFailure(message: String): Snapshot {
        _state.value = _state.value.copy(
            phase = "failed",
            error = message,
            completedAt = System.currentTimeMillis()
        )
        persistSnapshot()
        return _state.value
    }

    private fun independentPrompt(objective: String) = """
        INDEPENDENT ANALYSIS ONLY — do not implement, execute commands, or change files.
        Work independently. Do not assume other agents' conclusions.
        
        Project objective:
        $objective
        
        Produce a practical proposal with:
        1. Your understanding of the objective and explicit assumptions.
        2. Proposed architecture/work breakdown and dependencies.
        3. Risks, failure modes, security/privacy concerns and constraints.
        4. Evidence that would confirm or falsify your approach.
        5. Test and verification plan.
        6. Open questions or unresolved trade-offs.
        
        Label facts, estimates and assumptions separately. Be precise; do not claim tests or actions were performed when they were not.
    """.trim().take(10_000)

    private fun arbitrationPrompt(
        objective: String,
        analyses: List<AgentResult>,
        reviews: List<AgentResult>
    ) = buildString {
        appendLine("ARBITRATION — synthesize the collected analyses and peer reviews into one evidence-aware plan.")
        appendLine("Do not invent consensus. State unresolved dissent and missing evidence.")
        appendLine()
        appendLine("Objective: ${objective.take(4_000)}")
        analyses.forEach { result ->
            appendLine()
            appendLine("Independent analysis — ${result.memberName} (${result.provider}/${result.model}):")
            appendLine(result.text.take(2_500))
        }
        reviews.forEach { result ->
            appendLine()
            appendLine("Peer review — ${result.memberName}:")
            appendLine(result.text.take(MAX_REVIEW_CHARS))
        }
        appendLine()
        appendLine("Return a unified recommendation, why it wins, the strongest objections, evidence gaps, dependencies, and a staged implementation/verification checklist. Clearly mark what remains unverified.")
    }
}
