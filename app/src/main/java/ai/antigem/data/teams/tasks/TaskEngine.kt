package ai.antigem.data.teams.tasks

import ai.antigem.data.teams.ChatLine
import ai.antigem.data.teams.Letter
import ai.antigem.data.teams.Place
import ai.antigem.data.teams.TaskStatus
import ai.antigem.data.teams.TeamCore
import ai.antigem.data.teams.TeamTask
import ai.antigem.data.teams.project.AssignmentMode
import ai.antigem.data.teams.project.ProjectPlanPolicy
import ai.antigem.data.teams.project.ProjectRunPolicy
import ai.antigem.data.teams.project.ProjectRunStatus
import ai.antigem.data.teams.mail.Scheduler
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Tasks: the one way work is handed out (docs/teams/04-tasks.md). Creates them (with the guards), starts them when their
 * owner is free and what they need is done, takes results and reviews, and sends whoever asked ONE report when everything
 * it handed out from the same place has settled. Every change updates the task's card in place.
 */
object TaskEngine {
    const val MAX_DEPTH = 3
    const val MAX_TASKS_PER_ROOT = 12
    const val MAX_TURNS_PER_ROOT = 40
    const val MAX_FAILS_IN_ROW = 5
    const val MAX_REWORK = 2

    private val c get() = TeamCore
    private val failsInRow = ConcurrentHashMap<String, Int>()

    data class NewTask(
        val requester: String,
        val requesterSession: String?,
        /** A member or team (id or name). */
        val to: String,
        val title: String,
        val brief: String,
        val doneWhen: String? = null,
        /** Task numbers or ids that must be done first. */
        val needs: List<String> = emptyList(),
        val reviewer: String? = null,
        val parent: String? = null,
        val cardChat: String? = null,
        val userWords: String? = null,
        /** A run of this routine (docs/teams/04-tasks.md § Recurring). */
        val routineId: String? = null,
        /** Project-run and category metadata; existing task callers remain source-compatible. */
        val projectRunId: String? = null,
        val primaryCategory: String? = null,
        val secondaryCategories: List<String> = emptyList(),
        val customCategoryName: String? = null,
        val assignmentMode: String? = null,
        val assignmentLocked: Boolean = false,
        val fallbackAllowed: Boolean = false,
        val assignmentSource: String? = null,
        val assignmentReason: String? = null,
        /** Stable coordinator key: retries resume the same task instead of creating a duplicate. */
        val stableId: String? = null,
        /** The validated proposal task this row materializes; used only by the coordinator's deferred batch. */
        val projectPlanTaskId: String? = null,
        /** Project batches create every task and dependency before any worker letter is enqueued. */
        val deferDispatch: Boolean = false
    )

    // ------------------------------------------------------------------ guards (pure, unit-tested)

    /** Why a new task for [owner] under [parent] may not be made (null: it may). [ancestors]: tasks above, nearest first. */
    fun guard(
        owner: String,
        requester: String,
        parent: TeamTask?,
        ancestors: List<TeamTask>,
        tasksInRoot: Int,
        allowManualChildProposal: Boolean = false
    ): String? {
        if (owner == requester && !allowManualChildProposal) return "That's you: do it yourself, or pick a colleague."
        val depth = (parent?.depth ?: -1) + 1
        if (depth > MAX_DEPTH) return "Too deep: tasks can only be split $MAX_DEPTH levels down. Do this part yourself."
        if (!allowManualChildProposal && ancestors.any { it.owner == owner || it.requester == owner }) {
            return "That colleague is above you in this task's chain: work can't go back up. Do it yourself or ask your requester."
        }
        if (tasksInRoot >= MAX_TASKS_PER_ROOT) return "This request already has $MAX_TASKS_PER_ROOT tasks: finish with what you have, or tell your requester."
        return null
    }

    fun ancestorsOf(t: TeamTask?): List<TeamTask> {
        val out = ArrayList<TeamTask>()
        var p = t
        while (p != null && out.size < 10) { out += p; p = p.parent?.let { c.db.task(it) } }
        return out
    }

    // ------------------------------------------------------------------ create and start

    fun create(n: NewTask): Result<TeamTask> = runCatching {
        val members = c.members.value
        val team = c.teams.value.firstOrNull { it.id == n.to || it.name.replace(" ", "").equals(n.to.removePrefix("@").replace(" ", ""), true) }
        var ownerM = team?.lead?.let { c.member(it) } ?: c.member(n.to.removePrefix("@"))
            ?: error("Nobody and no team is called \"${n.to}\". Colleagues: ${members.joinToString { it.name }}.")
        val parent = n.parent?.let { c.db.task(it) }
        if (parent?.projectRunId != null && n.projectRunId != null && parent.projectRunId != n.projectRunId) {
            error("A child task cannot switch to a different project run.")
        }
        val effectiveProjectRunId = n.projectRunId ?: parent?.projectRunId
        val projectRun = effectiveProjectRunId?.let { c.db.projectRun(it) }
        val effectiveAssignmentMode = n.assignmentMode ?: parent?.assignmentMode ?: projectRun?.assignmentMode
        var manualChildProposal = false
        if (effectiveProjectRunId != null) {
            val run = projectRun ?: error("Project run $effectiveProjectRunId was not found or its snapshot could not be read.")
            ProjectRunPolicy.validateRun(run)?.let { error("Invalid project run: $it") }
            val proposedTask = n.projectPlanTaskId?.let { id -> run.plan?.tasks?.singleOrNull { it.id == id } }
            val materializingPlanTask = n.deferDispatch &&
                run.planAcceptedAt == null &&
                proposedTask != null &&
                n.requester == "user" &&
                n.requesterSession == null &&
                n.parent == null &&
                n.routineId == null &&
                n.cardChat == null &&
                n.needs.isEmpty() &&
                n.userWords == run.objective &&
                n.stableId == ProjectPlanPolicy.stableTaskId(run.id, proposedTask.id) &&
                proposedTask.assignedWorkerId == ownerM.id &&
                proposedTask.assignedReviewerId == n.reviewer &&
                proposedTask.title == n.title.trim().take(60) &&
                proposedTask.brief == n.brief.trim().take(8_000) &&
                proposedTask.doneWhen == n.doneWhen?.trim()?.takeIf { it.isNotBlank() } &&
                proposedTask.primaryCategory == n.primaryCategory &&
                proposedTask.secondaryCategories == n.secondaryCategories &&
                proposedTask.customCategoryName == n.customCategoryName &&
                proposedTask.fallbackAllowed == n.fallbackAllowed &&
                proposedTask.assignmentSource == n.assignmentSource &&
                proposedTask.assignmentReason == n.assignmentReason &&
                n.assignmentMode == run.assignmentMode &&
                n.assignmentLocked == (run.assignmentMode == AssignmentMode.HYBRID && proposedTask.assignmentSource == "hybrid_locked")
            if (n.projectPlanTaskId != null && !materializingPlanTask) {
                error("Only the project coordinator may materialize a validated proposal task.")
            }
            if ((run.plan == null || run.planAcceptedAt == null) && !materializingPlanTask) {
                error("The project plan must be explicitly approved before worker tasks can be created.")
            }
            val workerChildTask = run.planAcceptedAt != null &&
                parent != null &&
                parent.projectRunId == run.id &&
                !parent.settled &&
                parent.owner == n.requester
            if (effectiveAssignmentMode == AssignmentMode.MANUAL && n.requester != "user" && !workerChildTask) {
                error("Manual-mode project tasks require an explicit user-selected worker.")
            }
            // In Manual mode a worker may propose a child, but cannot choose its executor.
            // Keep it assigned to the proposing worker as a non-dispatched placeholder until the user reassigns it.
            manualChildProposal = workerChildTask && effectiveAssignmentMode == AssignmentMode.MANUAL
            if (manualChildProposal) {
                ownerM = c.member(n.requester)
                    ?: error("The proposing worker is no longer in the project roster.")
            }
            if (run.status !in ProjectRunStatus.ACCEPTS_TASKS && !materializingPlanTask && !workerChildTask) {
                error("This project run is not accepting new tasks in its current state.")
            }
            if (ownerM.id == run.planningMemberId) error("The Planning Model is the boss and cannot also execute a worker task.")
            if (ownerM.id !in run.workerMemberIds) error("The assigned member is not one of this project's configured Working Models.")
        }
        val inheritsPrimaryCategory = n.primaryCategory == null || n.primaryCategory == parent?.primaryCategory
        val effectivePrimaryCategory = n.primaryCategory ?: parent?.primaryCategory
        val effectiveSecondaryCategories = when {
            n.secondaryCategories.isNotEmpty() -> n.secondaryCategories
            inheritsPrimaryCategory -> parent?.secondaryCategories.orEmpty()
            else -> emptyList()
        }
        val effectiveCustomCategoryName = when {
            n.customCategoryName != null -> n.customCategoryName
            inheritsPrimaryCategory -> parent?.customCategoryName
            else -> null
        }
        if (effectiveProjectRunId != null && effectivePrimaryCategory == null) {
            error("A project task must have a primary task category.")
        }
        ProjectRunPolicy.validateCategories(effectivePrimaryCategory, effectiveSecondaryCategories, effectiveCustomCategoryName)
            ?.let { error("Invalid task categories: $it") }
        if (effectiveAssignmentMode != null && effectiveAssignmentMode !in ai.antigem.data.teams.project.AssignmentMode.ALL) {
            error("Unknown task assignment mode: $effectiveAssignmentMode")
        }
        if (n.assignmentLocked && effectiveAssignmentMode != AssignmentMode.HYBRID) {
            error("A locked task assignment is only valid in Hybrid mode.")
        }
        if (n.fallbackAllowed && effectiveAssignmentMode == AssignmentMode.AUTOMATIC) {
            error("Fallback permission is only valid for Manual or Hybrid assignments.")
        }
        val effectiveAssignmentSource = n.assignmentSource ?: when {
            manualChildProposal -> "manual_pending_user"
            effectiveAssignmentMode == AssignmentMode.MANUAL -> "manual"
            effectiveAssignmentMode == AssignmentMode.HYBRID && n.assignmentLocked -> "hybrid_locked"
            effectiveAssignmentMode == AssignmentMode.HYBRID -> "automatic"
            effectiveAssignmentMode == AssignmentMode.AUTOMATIC -> "automatic"
            else -> null
        }
        n.stableId?.let { stableId ->
            require(stableId.matches(Regex("^k_[A-Za-z0-9_-]{8,48}$"))) { "The coordinator supplied an invalid stable task ID." }
            c.db.task(stableId)?.let { existing ->
                require(
                    existing.projectRunId == effectiveProjectRunId &&
                    existing.status == TaskStatus.TODO &&
                    existing.requester == "user" &&
                    existing.requesterSession == null &&
                    existing.parent == null &&
                    existing.rootId == existing.id &&
                    existing.userWords == projectRun?.objective &&
                    existing.owner == ownerM.id &&
                    existing.reviewer == n.reviewer &&
                    existing.title == n.title.trim().take(60) &&
                    existing.brief.trim().equals(n.brief.trim(), true) &&
                    existing.doneWhen == n.doneWhen?.trim()?.takeIf { it.isNotBlank() } &&
                    existing.primaryCategory == n.primaryCategory &&
                    existing.secondaryCategories == n.secondaryCategories &&
                    existing.customCategoryName == n.customCategoryName &&
                    existing.assignmentMode == n.assignmentMode &&
                    existing.assignmentLocked == n.assignmentLocked &&
                    existing.fallbackAllowed == n.fallbackAllowed &&
                    existing.assignmentSource == n.assignmentSource &&
                    existing.assignmentReason == n.assignmentReason
                ) {
                    "The stable project task ID already belongs to a different task or routing decision."
                }
                return@runCatching existing
            }
        }
        val root = parent?.rootId
        val inRoot = root?.let { r -> c.db.tasks("rootId = ?", arrayOf(r)).size } ?: 0
        guard(ownerM.id, n.requester, parent, ancestorsOf(parent), inRoot, allowManualChildProposal = manualChildProposal)
            ?.let { error(it) }
        // the same brief to the same member under one parent: the task that exists (a routine's runs are each their own)
        if (n.routineId == null && n.projectPlanTaskId == null) c.db.tasks("owner = ? AND status != ?", arrayOf(ownerM.id, TaskStatus.CANCELLED)).firstOrNull {
            it.parent == n.parent && it.requester == n.requester && it.projectRunId == effectiveProjectRunId &&
                it.brief.trim().equals(n.brief.trim(), true)
        }?.let { return@runCatching it }
        val needs = n.needs.mapNotNull { k -> (k.trim().removePrefix("#").toIntOrNull()?.let { c.db.taskByNum(it) } ?: c.db.task(k.trim()))?.id }
        val reviewer = n.reviewer?.takeIf { it.isNotBlank() }?.let { r ->
            val resolved = c.member(r.removePrefix("@"))
            if (resolved == null && effectiveProjectRunId != null) {
                error("The project's persisted independent reviewer is no longer available; approval cannot silently drop the review requirement.")
            }
            resolved?.id
        }?.takeIf { it != ownerM.id }
        val id = n.stableId ?: ("k_" + UUID.randomUUID().toString().replace("-", "").take(10))
        var t = TeamTask(
            id = id, num = c.db.nextTaskNum(), title = n.title.trim().take(60).ifBlank { titleOf(n.brief) },
            brief = n.brief.trim().take(8_000), doneWhen = n.doneWhen?.trim()?.takeIf { it.isNotBlank() }, owner = ownerM.id,
            team = team?.id ?: ownerM.teams.firstOrNull(), requester = n.requester, requesterSession = n.requesterSession,
            cardChat = n.cardChat, parent = parent?.id, rootId = root ?: id, depth = (parent?.depth ?: -1) + 1, needs = needs,
            reviewer = reviewer, userWords = n.userWords ?: parent?.userWords,
            note = if (manualChildProposal) "awaiting user assignment" else "given to ${ownerM.name}", routineId = n.routineId,
            projectRunId = effectiveProjectRunId, primaryCategory = effectivePrimaryCategory,
            secondaryCategories = effectiveSecondaryCategories, customCategoryName = effectiveCustomCategoryName,
            assignmentMode = effectiveAssignmentMode, assignmentLocked = n.assignmentLocked,
            fallbackAllowed = n.fallbackAllowed, assignmentSource = effectiveAssignmentSource,
            assignmentReason = n.assignmentReason,
            assignmentUpdatedAt = if (effectiveAssignmentMode != null) now() else null
        )
        if (t.cardChat != null) {
            val seq = c.db.addLine(ChatLine(chatId = t.cardChat!!, speaker = "core", text = cardText(t), taskRef = t.id, level = 0))
            t = t.copy(cardSeq = seq)
        }
        c.db.putTask(t)
        c.db.addActivity("task", "#${t.num} \"${t.title}\" given to ${ownerM.name} by ${nameOf(t.requester)}", memberId = ownerM.id, taskId = t.id)
        parent?.let { p -> if (p.status == TaskStatus.DOING) c.db.putTask(p.copy(status = TaskStatus.WAITING, note = "waiting on colleagues", updatedAt = now())) }
        if (!n.deferDispatch && !manualChildProposal) dispatchIfReady(t)
        refreshCards(t)
        t
    }

    /** Starts [t] when every task it needs is done (else it waits in To do). */
    fun dispatchIfReady(t0: TeamTask) {
        val t = c.db.task(t0.id) ?: return
        if (t.status != TaskStatus.TODO) return
        if (t.projectRunId != null) {
            val run = c.db.projectRun(t.projectRunId) ?: return
            if (run.planAcceptedAt == null || run.status !in setOf(
                    ProjectRunStatus.RUNNING, ProjectRunStatus.WAITING_FOR_USER, ProjectRunStatus.REVIEW
                )) return
            // Manual child proposals use the proposing worker only as a placeholder owner.
            // They must remain undispatched until an explicit user reassignment changes this source.
            if (t.assignmentMode == AssignmentMode.MANUAL && t.assignmentSource == "manual_pending_user") return
        }
        val needs = t.needs.mapNotNull { c.db.task(it) }
        if (needs.any { !it.settled }) return
        if (needs.any { it.status != TaskStatus.DONE }) {
            if (!update(t.copy(status = TaskStatus.FAILED, note = "a task it needed did not get done"), expectedStatus = TaskStatus.TODO)) return
            settle(c.db.task(t.id)!!)
            return
        }
        val enqueued = c.db.transaction {
            // Serialize the pending-letter check with insertion so concurrent resume/dependency
            // settlement cannot enqueue two starts for the same task-owner assignment.
            if (c.db.pendingLetters().any { it.taskId == t.id && it.kind == "task" && it.to == t.owner }) {
                false
            } else {
                c.post(Letter(id = "l_" + UUID.randomUUID().toString().take(12), to = t.owner, kind = "task", taskId = t.id, from = t.requester,
                    text = "Start task #${t.num}.", priority = 4, rootId = t.rootId))
                true
            }
        }
        if (enqueued) Scheduler.kick()
    }

    // ------------------------------------------------------------------ results

    /** The owner's turn ended with [summary] (its own words) and the evidence the app saw. */
    fun ownerFinished(t: TeamTask, summary: String): Boolean {
        if (t.settled) return false
        if (t.projectRunId != null && t.reviewer != null && c.member(t.reviewer) == null) {
            return escalateForReviewDecision(t, "The required independent project reviewer is no longer available. The task has NOT been marked complete; choose an eligible reviewer or explicitly resolve this review requirement.")
        } else if (t.reviewer != null && c.member(t.reviewer) != null) {
            if (!update(t.copy(status = TaskStatus.REVIEW, result = summary.take(12_000), note = "review by ${nameOf(t.reviewer)}"), expectedStatus = t.status)) return false
            c.post(Letter(id = "l_" + UUID.randomUUID().toString().take(12), to = t.reviewer, kind = "review", taskId = t.id, from = "core",
                text = "Review task #${t.num}.", priority = 3, rootId = t.rootId))
            Scheduler.kick()
        } else {
            if (!update(t.copy(status = TaskStatus.DONE, result = summary.take(12_000), note = "done", doneAt = now()), expectedStatus = t.status)) return false
            settle(c.db.task(t.id)!!)
        }
        return true
    }

    /** A reviewer's verdict: only an explicit PASS completes the task; ISSUES returns it to its owner. */
    fun reviewVerdict(
        t: TeamTask,
        reviewer: String,
        text: String,
        expectedAssignmentRevision: Long? = t.assignmentUpdatedAt
    ) {
        val current = c.db.task(t.id) ?: return
        if (current.status != TaskStatus.REVIEW ||
            current.reviewer != reviewer ||
            current.assignmentUpdatedAt != expectedAssignmentRevision
        ) {
            refreshCards(current)
            return
        }
        if (current.settled) return
        val normalized = text.trim().trimStart('*', '#', ' ')
        val pass = Regex("^PASS(?:\\s|$)", RegexOption.IGNORE_CASE).containsMatchIn(normalized)
        when {
            pass -> {
                if (!update(current.copy(status = TaskStatus.DONE, note = "reviewed by ${nameOf(reviewer)}: pass", doneAt = now()), expectedStatus = TaskStatus.REVIEW)) return
                ai.antigem.data.teams.growth.Growth.onReview(current, reviewer, true, text)
                settle(c.db.task(current.id)!!)
            }
            current.rework >= MAX_REWORK -> {
                if (escalateForReviewDecision(
                    current,
                    "The reviewer still found issues after $MAX_REWORK repair attempts. The task has NOT been marked complete. Review the findings and decide whether to reassign or accept the remaining issues.\\n\\n${text.take(1_200)}"
                )) {
                    ai.antigem.data.teams.growth.Growth.onReview(current, reviewer, false, text)
                }
            }
            else -> {
                if (!update(current.copy(status = TaskStatus.DOING, rework = current.rework + 1, note = "review by ${nameOf(reviewer)} found issues"), expectedStatus = TaskStatus.REVIEW)) return
                ai.antigem.data.teams.growth.Growth.onReview(current, reviewer, false, text)
                c.post(Letter(id = "l_" + UUID.randomUUID().toString().take(12), to = current.owner, kind = "task", taskId = current.id, from = reviewer,
                    text = "${nameOf(reviewer)} reviewed your work and found issues. Fix them, then finish again:\\n$text", priority = 3, rootId = current.rootId))
                Scheduler.kick()
            }
        }
    }

    /** A failed or unavailable reviewer is never converted into a synthetic PASS. */
    fun reviewUnavailable(
        t: TeamTask,
        reviewer: String,
        why: String,
        expectedAssignmentRevision: Long? = t.assignmentUpdatedAt
    ) {
        val current = c.db.task(t.id) ?: return
        if (current.status != TaskStatus.REVIEW ||
            current.reviewer != reviewer ||
            current.assignmentUpdatedAt != expectedAssignmentRevision
        ) {
            refreshCards(current)
            return
        }
        if (current.settled) return
        escalateForReviewDecision(
            current,
            "The reviewer ${nameOf(reviewer)} could not verify this work (${why.take(300)}). The task has NOT been marked complete. Reassign the reviewer or inspect the evidence before deciding."
        )
    }

    private fun escalateForReviewDecision(t: TeamTask, question: String): Boolean {
        val userRequested = t.requester == "user"
        val status = if (userRequested) TaskStatus.NEEDS_YOU else TaskStatus.WAITING
        if (!update(t.copy(
            status = status,
            question = question.take(2_000),
            note = "review decision needed; not verified",
            doneAt = null
        ), expectedStatus = t.status)) return false
        c.db.addActivity(
            "task",
            "Task #${t.num} needs a human review decision; it was not marked complete.",
            memberId = t.owner,
            taskId = t.id
        )
        if (userRequested) {
            t.cardChat?.let { chat ->
                val seq = c.db.addLine(ChatLine(
                    chatId = chat,
                    speaker = "core",
                    text = "Task #${t.num} needs your review decision:\n$question",
                    taskRef = t.id,
                    level = 2
                ))
                c.db.chat(chat)?.let { ai.antigem.data.teams.attention.TeamNotifier.onCore(it, "Task #${t.num}", question, seq) }
            }
        } else {
            val row = t.requesterSession?.let { c.db.session(it) }
            c.post(Letter(
                id = "l_" + UUID.randomUUID().toString().take(12),
                to = t.requester,
                kind = "question",
                from = "core",
                priority = 3,
                rootId = t.rootId,
                taskId = if (row?.place == Place.TASK) row.taskId else null,
                chatId = if (row?.place == Place.CHAT || row?.place == Place.SIDE) row.chatId else null,
                replyToSession = row?.id,
                text = "Task #${t.num} needs a review decision: $question"
            ))
            Scheduler.kick()
        }
        return true
    }

    fun failed(t: TeamTask, why: String): Boolean {
        if (t.settled) return false
        if (!update(t.copy(status = TaskStatus.FAILED, note = "failed: ${why.take(160)}"), expectedStatus = t.status)) return false
        settle(c.db.task(t.id)!!)
        return true
    }

    /**
     * A task settled: its card, the tasks that needed it, and — when everything its requester handed out from the same place
     * has settled — one report to the requester.
     */
    fun settle(t: TeamTask) {
        refreshCards(t)
        // a routine's run: its words go to the routine's chat (or nowhere: NOTHING NEW), no report
        if (t.routineId != null && t.parent == null) {
            ai.antigem.data.teams.timers.Routines.onRunSettled(t)
            return
        }
        val fails = if (t.status == TaskStatus.FAILED) (failsInRow[t.rootId] ?: 0) + 1 else 0
        failsInRow[t.rootId] = fails
        if (fails >= MAX_FAILS_IN_ROW) stopTree(t.rootId, "$MAX_FAILS_IN_ROW tasks failed in a row")
        c.db.tasks("status = ?", arrayOf(TaskStatus.TODO)).filter { t.id in it.needs }.forEach { dispatchIfReady(it) }
        val siblings = c.db.tasks().filter { it.parent == t.parent && it.requester == t.requester && it.requesterSession == t.requesterSession && it.rootId == t.rootId }
        if (siblings.any { !it.settled }) return
        val report = reportOf(siblings.sortedBy { it.num })
        if (t.requester == "user") {
            val chat = t.cardChat ?: siblings.firstNotNullOfOrNull { it.cardChat }
            if (chat != null) {
                val seq = c.db.addLine(ChatLine(chatId = chat, speaker = "core", text = report, taskRef = t.id, level = 2))
                c.db.chat(chat)?.let { ai.antigem.data.teams.attention.TeamNotifier.onCore(it, "Task #${t.num}", report, seq) }
            }
            c.bump()
            return
        }
        val row = t.requesterSession?.let { c.db.session(it) }
        val letter = Letter(id = "l_" + UUID.randomUUID().toString().take(12), to = t.requester, kind = "report", from = "core", text = report,
            priority = 3, rootId = t.rootId,
            taskId = if (row?.place == Place.TASK) row.taskId else null,
            chatId = if (row?.place == Place.CHAT || row?.place == Place.SIDE) row.chatId else null,
            replyToSession = row?.id)
        c.post(letter)
        Scheduler.kick()
    }

    /** "Report on #12 … · done · reviewed …": what the app saw first, then the owner's own words, labelled as such. */
    fun reportOf(tasks: List<TeamTask>): String = buildString {
        tasks.forEachIndexed { i, t ->
            if (i > 0) appendLine()
            appendLine("Report on #${t.num} \"${t.title}\" · ${t.status}${if (t.note.isNotBlank() && t.note != t.status) " · ${t.note}" else ""}")
            if (t.evidence.isNotBlank()) appendLine("Seen by the app: ${t.evidence}")
            if (t.result.isNotBlank()) appendLine("${nameOf(t.owner)}'s own words (not checked): \"${t.result.take(1_500)}\"")
        }
    }.trim()

    // ------------------------------------------------------------------ questions

    /** The owner asks its requester (the user: Needs you on the card; a member: a letter where it asked). */
    fun ask(t0: TeamTask, question: String, blocked: Boolean = false): Boolean {
        val label = if (blocked) "is blocked" else "asks"
        // kept on the task: the reviewer reads the questions and answers too
        val t = t0.copy(qa = qaLine(t0.qa, "${nameOf(t0.owner)} $label: ${question.take(1_000)}"))
        if (t.requester == "user") {
            if (!update(t.copy(status = TaskStatus.NEEDS_YOU, question = question.take(2_000), note = "${nameOf(t.owner)} $label: ${question.take(100)}"), expectedStatus = t.status)) return false
            t.cardChat?.let { chat ->
                val text = "${nameOf(t.owner)} $label about #${t.num}: $question\n(Answer on the task: tap its card.)"
                val seq = c.db.addLine(ChatLine(chatId = chat, speaker = "core", text = text, taskRef = t.id, level = 2))
                c.db.chat(chat)?.let { ai.antigem.data.teams.attention.TeamNotifier.onCore(it, "Task #${t.num}", text, seq) }
            }
            c.bump()
            return true
        }
        if (!update(t.copy(status = TaskStatus.WAITING, question = question.take(2_000), note = "asked ${nameOf(t.requester)}"), expectedStatus = t.status)) return false
        val row = t.requesterSession?.let { c.db.session(it) }
        c.post(Letter(id = "l_" + UUID.randomUUID().toString().take(12), to = t.requester, kind = "question", from = "core", priority = 3, rootId = t.rootId,
            text = "${nameOf(t.owner)} $label about task #${t.num} \"${t.title}\": $question\nAnswer with team_task action=answer task=${t.num} answer=…",
            taskId = if (row?.place == Place.TASK) row.taskId else null,
            chatId = if (row?.place == Place.CHAT || row?.place == Place.SIDE) row.chatId else null, replyToSession = row?.id))
        Scheduler.kick()
        return true
    }

    fun answer(t: TeamTask, answer: String, from: String): Boolean {
        if (t.settled) return false
        val who = if (from == "user") "The user answered (their own words)" else "${nameOf(from)} answered"
        if (!update(t.copy(status = TaskStatus.DOING, question = null, note = "${nameOf(from)} answered", qa = qaLine(t.qa, "$who: ${answer.take(1_000)}")), expectedStatus = t.status)) return false
        c.post(Letter(id = "l_" + UUID.randomUUID().toString().take(12), to = t.owner, kind = "answer", taskId = t.id, from = from, priority = 3,
            rootId = t.rootId, text = "${nameOf(from)} answered your question about task #${t.num}: $answer"))
        Scheduler.kick()
        return true
    }

    // ------------------------------------------------------------------ the user's controls

    fun cancel(taskId: String): Boolean {
        val t = c.db.task(taskId) ?: return false
        if (t.settled) return false
        if (!update(t.copy(status = TaskStatus.CANCELLED, note = "cancelled"), expectedStatus = t.status)) return false
        c.db.tasks("parent = ?", arrayOf(t.id)).forEach { cancel(it.id) }
        c.db.pendingLetters().filter { it.taskId == t.id }.let { l -> c.db.markDelivered(l.map { it.id }) }
        Scheduler.stopTask(t.owner, t.id)
        settle(c.db.task(t.id)!!)
        return true
    }

    fun retry(taskId: String): Boolean {
        val t = c.db.task(taskId) ?: return false
        if (t.status != TaskStatus.FAILED && t.status != TaskStatus.CANCELLED) return false
        val run = t.projectRunId?.let { c.db.projectRun(it) }
        if (t.projectRunId != null && (run?.planAcceptedAt == null ||
                run.status !in setOf(ProjectRunStatus.RUNNING, ProjectRunStatus.WAITING_FOR_USER, ProjectRunStatus.REVIEW))) {
            c.db.addActivity("task", "Retry blocked for project task #${t.num}: start a new project run because its approved run is terminal or no longer accepting work.", taskId = t.id)
            c.bump()
            return false
        }
        failsInRow[t.rootId] = 0
        if (!update(t.copy(status = TaskStatus.TODO, note = "retry", doneAt = null), expectedStatus = t.status)) return false
        dispatchIfReady(c.db.task(t.id)!!)
        return true
    }

    internal fun nextAssignmentRevision(currentRevision: Long?, nowMs: Long): Long =
        maxOf(nowMs, (currentRevision ?: 0L) + 1L)

    internal fun isManualPlaceholderConfirmation(
        assignmentMode: String?, assignmentSource: String?, actor: String,
        currentOwnerId: String, requestedOwnerId: String
    ): Boolean = assignmentMode == AssignmentMode.MANUAL &&
        assignmentSource == "manual_pending_user" && actor == "user" && currentOwnerId == requestedOwnerId

    fun reassign(taskId: String, to: String, actor: String): Result<Unit> = runCatching {
        // Read, validate and write under one SQLite transaction. Otherwise an owner turn can
        // update the same task between our read and write, losing attempts or reverting status.
        val change = c.db.transaction {
            val t = c.db.task(taskId) ?: error("No task")
            val m = c.member(to.removePrefix("@")) ?: error("No member " + to)
            if (t.settled) error("The task is already " + t.status)
            val run = t.projectRunId?.let { c.db.projectRun(it) }
            if (t.projectRunId != null) {
                if (run == null) error("The project-run snapshot is unavailable; this task cannot be reassigned safely.")
                if (run.planAcceptedAt == null || run.status !in setOf(
                        ProjectRunStatus.RUNNING, ProjectRunStatus.WAITING_FOR_USER,
                        ProjectRunStatus.REVIEW
                    )) error("This project run is not accepting assignment changes in its current state.")
                if (actor != "user") error("Project-run assignments are controlled by the Planning Model and the user.")
                val confirmsPlaceholder = isManualPlaceholderConfirmation(
                    t.assignmentMode, t.assignmentSource, actor, t.owner, m.id
                )
                if (m.id == t.owner && !confirmsPlaceholder) error("The task is already assigned to this worker.")
                if (m.id == run.planningMemberId || m.id !in run.workerMemberIds) {
                    error("The new owner must be one of this project's configured Working Models.")
                }
                if (t.reviewer == m.id) error("The task owner and required independent reviewer must be different workers.")
            }
            val updated = t.copy(
                owner = m.id,
                sessionId = null,
                status = TaskStatus.TODO,
                note = "given to " + m.name,
                assignmentMode = if (run != null) AssignmentMode.HYBRID else t.assignmentMode,
                assignmentLocked = if (run != null) true else t.assignmentLocked,
                fallbackAllowed = if (run != null) false else t.fallbackAllowed,
                assignmentSource = if (run != null) "user_locked" else t.assignmentSource,
                assignmentReason = if (run != null) "The user explicitly changed the task owner." else t.assignmentReason,
                // Always advance, even for legacy non-project tasks and rapid A→B→A changes.
                assignmentUpdatedAt = nextAssignmentRevision(t.assignmentUpdatedAt, now())
            ).copy(updatedAt = now())
            c.db.putTask(updated)
            if (run != null) {
                c.db.addActivity(
                    "assignment",
                    "Project task #" + t.num + " explicitly locked to " + m.name + " by the user.",
                    memberId = m.id,
                    taskId = t.id
                )
            }
            Triple(t.owner, updated, run != null)
        }
        Scheduler.stopTask(change.first, taskId)
        refreshCards(change.second)
        change.second.projectRunId?.let { ai.antigem.data.teams.project.ProjectRunCoordinator.refreshProgress(it) }
        dispatchIfReady(change.second)
    }

    /**
     * The user dropped work that waited from before AntiGem closed: every open task of the tree is cancelled without
     * reports or letters (nobody is woken by it).
     */
    fun dropTreeQuietly(rootId: String, why: String) {
        val affectedRuns = c.db.tasks("rootId = ?", arrayOf(rootId)).mapNotNull { it.projectRunId }.toSet()
        c.db.tasks("rootId = ?", arrayOf(rootId)).filter { !it.settled }.forEach { t ->
            c.db.putTask(t.copy(status = TaskStatus.CANCELLED, note = why, updatedAt = now()))
            refreshCards(t)
        }
        c.db.pendingLetters().filter { it.rootId == rootId }.let { l -> c.db.markDelivered(l.map { it.id }) }
        affectedRuns.forEach { ai.antigem.data.teams.project.ProjectRunCoordinator.refreshProgress(it) }
        c.bump()
    }

    private fun stopTree(rootId: String, why: String) {
        c.db.tasks("rootId = ?", arrayOf(rootId)).filter { !it.settled }.forEach { cancel(it.id) }
        c.db.addActivity("task", "A request was stopped: $why")
    }

    // ------------------------------------------------------------------ cards

    fun update(t: TeamTask, expectedStatus: String? = null): Boolean {
        val updated = c.db.transaction {
            val current = c.db.task(t.id) ?: return@transaction null
            // A late worker/reviewer snapshot must never overwrite a reassignment or a newer revision.
            if (current.owner != t.owner || current.assignmentUpdatedAt != t.assignmentUpdatedAt ||
                (expectedStatus != null && current.status != expectedStatus)
            ) return@transaction null
            val next = t.copy(updatedAt = now())
            c.db.putTask(next)
            next
        } ?: return false
        refreshCards(updated)
        updated.projectRunId?.let { ai.antigem.data.teams.project.ProjectRunCoordinator.refreshProgress(it) }
        return true
    }

    /** The card of this task, or of the nearest task above it that has one (children fold into their parent's card). */
    fun refreshCards(t: TeamTask) {
        var cur: TeamTask? = c.db.task(t.id) ?: t
        var guard = 0
        while (cur != null && guard++ < 6) {
            if (cur.cardChat != null && cur.cardSeq != null) c.db.updateLineText(cur.cardSeq!!, cardText(cur))
            cur = cur.parent?.let { c.db.task(it) }
        }
        c.bump()
    }

    fun cardText(t: TeamTask): String = buildString {
        append("📋 #${t.num} ${t.title} · ${nameOf(t.owner)} · ${statusWord(t.status)}")
        if (t.note.isNotBlank() && t.status !in TaskStatus.SETTLED) append(" · ${t.note.take(80)}")
        val kids = c.db.tasks("parent = ?", arrayOf(t.id)).sortedBy { it.num }
        kids.forEach { k -> append("\n   ↳ #${k.num} ${k.title.take(40)} · ${nameOf(k.owner)} · ${statusWord(k.status)}") }
    }

    fun statusWord(s: String) = when (s) {
        TaskStatus.TODO -> "to do"
        TaskStatus.DOING -> "doing"
        TaskStatus.WAITING -> "waiting"
        TaskStatus.NEEDS_YOU -> "needs you"
        TaskStatus.REVIEW -> "in review"
        TaskStatus.DONE -> "done ✓"
        TaskStatus.FAILED -> "failed"
        else -> "cancelled"
    }

    fun nameOf(id: String?) = when (id) {
        null -> "nobody"
        "user" -> "the user"
        "core" -> "AntiGem"
        else -> c.member(id)?.name ?: "a former member"
    }

    /** A title from a brief: its first sentence, at most 60 characters. */
    fun titleOf(brief: String): String {
        val first = brief.trim().split(Regex("(?<=[.!?])\\s|\\n")).firstOrNull().orEmpty().trim().trimEnd('.')
        return if (first.length <= 60) first else first.take(57).trimEnd() + "…"
    }

    /** Turns spent on a request's whole tree (the per-request budget). */
    fun turnsInRoot(rootId: String) = c.db.tasks("rootId = ?", arrayOf(rootId)).sumOf { it.attempts }

    private fun now() = System.currentTimeMillis()

    /** One more question or answer on a task (the newest 4,000 characters are kept). */
    fun qaLine(cur: String, line: String): String = ((if (cur.isBlank()) "" else cur.trimEnd() + "\n") + line.replace('\n', ' ')).takeLast(4_000)
}
