package ai.antigem.data.teams.run

import ai.antigem.data.teams.engine.EngineSession
import ai.antigem.domain.model.ChatMessage
import ai.antigem.domain.model.MessageRole
import ai.antigem.domain.model.TokenUsage
import kotlinx.coroutines.delay

/**
 * Runs one turn on a member session and waits for it to settle (docs/teams/02-runtime.md § Ends of a turn): sent →
 * seen working → idle for a moment, or never started within the grace time, or no progress for too long.
 */
object TurnRunner {

    data class UsageSummary(
        val inputTokens: Long,
        val outputTokens: Long,
        val cachedTokens: Long,
        val cacheCreationTokens: Long,
        val reasoningTokens: Long,
        val totalTokens: Long,
        val costUsd: Double?,
        /** provider_reported | estimated | mixed */
        val source: String,
        /** Null when the turn used more than one model or the provider did not identify its model. */
        val modelId: String?,
        /** API requests reported by transcript adapters; a lower bound when call details are unavailable. */
        val requestCount: Int
    )

    data class Outcome(
        /** done | failed | timeout | stopped */
        val status: String,
        val text: String,
        val error: String?,
        val needsApproval: Boolean,
        val startedAt: Long,
        val endedAt: Long,
        /** Null means the provider did not supply usage for this turn. */
        val usage: UsageSummary? = null
    )

    data class Timing(
        val pollMs: Long = 700,
        /** A turn that never shows as running within this time is taken as finished (or failed when nothing came). */
        val startGraceMs: Long = 25_000,
        /** Idle this long after running = settled. */
        val settleMs: Long = 1_500,
        /** No visible progress for this long = stopped as timed out. */
        val noProgressMs: Long = 20 * 60_000L,
        /** Hard cap for one turn. */
        val maxMs: Long = 60 * 60_000L
    )

    suspend fun run(
        s: EngineSession, text: String, timing: Timing = Timing(),
        onSent: () -> Unit = {}, onProgress: (EngineSession.Snapshot) -> Unit = {}
    ): Outcome {
        val startedAt = System.currentTimeMillis()
        val before = runCatching { s.messages().size }.getOrDefault(s.snapshot().messageCount)
        s.send(text)
        onSent()
        var seenRunning = false
        var lastSig = ""
        var progressAt = startedAt
        var idleSince = 0L
        var needsApproval = false
        while (true) {
            delay(timing.pollMs)
            val now = System.currentTimeMillis()
            val snap = s.snapshot()
            onProgress(snap)
            if (snap.sig != lastSig) { lastSig = snap.sig; progressAt = now }
            needsApproval = snap.needsApproval
            // the member's own team tools never wait for the user
            if (snap.needsApproval && s.approveTeamTools()) continue
            if (snap.running || snap.needsApproval) {
                seenRunning = true
                idleSince = 0L
                // waiting for an approval is not "no progress" (the user decides)
                if (snap.needsApproval) progressAt = now
                if (now - progressAt > timing.noProgressMs || now - startedAt > timing.maxMs) {
                    runCatching { s.stop() }
                    return finish(s, before, "timeout", startedAt, needsApproval, "No progress for \${(now - progressAt) / 60_000} min")
                }
                continue
            }
            if (seenRunning) {
                if (idleSince == 0L) idleSince = now
                if (now - idleSince >= timing.settleMs) return finish(s, before, "done", startedAt, false, snap.error)
            } else if (now - startedAt > timing.startGraceMs) {
                // some agents finish before the watcher ever sees them running: a reply after the message counts
                val r = finish(s, before, "done", startedAt, false, snap.error)
                return if (r.text.isBlank() && r.error == null) r.copy(status = "failed", error = "The agent never started the turn") else r
            }
        }
    }

    /**
     * Aggregates only assistant replies created after [fromIndex]. Historical messages must never be charged again
     * every time a Teams session continues.
     */
    internal fun summarizeUsage(messages: List<ChatMessage>, fromIndex: Int = 0): UsageSummary? {
        val replies = messages.drop(fromIndex.coerceAtLeast(0)).filter { it.role == MessageRole.ASSISTANT }
        val rows = replies.mapNotNull { message ->
            message.tokenUsage?.let { usage -> usage to (usage.model ?: message.modelId) }
        }
        if (rows.isEmpty()) return null

        fun sum(field: (TokenUsage) -> Int): Long =
            rows.sumOf { (usage, _) -> field(usage).coerceAtLeast(0).toLong() }

        val prompt = sum { it.promptTokens }
        val output = sum { it.outputTokens }
        val cached = sum { it.cachedTokens }
        val cacheCreation = sum { it.cacheCreationTokens }
        val reasoning = sum { it.reasoningTokens }
        val total = rows.sumOf { (usage, _) ->
            if (usage.totalTokens > 0) {
                usage.totalTokens.toLong()
            } else {
                usage.promptTokens.coerceAtLeast(0).toLong() +
                    usage.cachedTokens.coerceAtLeast(0).toLong() +
                    usage.cacheCreationTokens.coerceAtLeast(0).toLong() +
                    usage.outputTokens.coerceAtLeast(0).toLong()
            }
        }
        val estimated = rows.any { (usage, _) -> usage.isEstimated }
        val reported = rows.any { (usage, _) -> !usage.isEstimated }
        val source = when {
            estimated && reported -> "mixed"
            estimated -> "estimated"
            else -> "provider_reported"
        }
        val models = rows.mapNotNull { (_, model) -> model?.takeIf { it.isNotBlank() } }.distinct()
        val costs = rows.mapNotNull { (usage, _) ->
            usage.costUsd?.takeIf { it.isFinite() && it >= 0.0 }
        }
        val requests = rows.sumOf { (usage, _) -> usage.apiCalls.size.coerceAtLeast(1) }

        if (prompt == 0L && output == 0L && cached == 0L && cacheCreation == 0L && reasoning == 0L &&
            total == 0L && costs.isEmpty()
        ) return null

        return UsageSummary(
            inputTokens = prompt,
            outputTokens = output,
            cachedTokens = cached,
            cacheCreationTokens = cacheCreation,
            reasoningTokens = reasoning,
            totalTokens = total,
            costUsd = costs.takeIf { it.isNotEmpty() }?.sum(),
            source = source,
            modelId = models.singleOrNull(),
            requestCount = requests
        )
    }

    private suspend fun finish(
        s: EngineSession,
        before: Int,
        status: String,
        startedAt: Long,
        needsApproval: Boolean,
        error: String?
    ): Outcome {
        val msgs = runCatching { s.messages() }.getOrDefault(emptyList())
        val ft = FinalText.of(msgs, before)
        val err = error ?: ft.error
        val st = if (status == "done" && err != null && ft.text.isBlank()) "failed" else status
        return Outcome(
            status = st,
            text = ft.text,
            error = err,
            needsApproval = needsApproval,
            startedAt = startedAt,
            endedAt = System.currentTimeMillis(),
            usage = summarizeUsage(msgs, before)
        )
    }
}
