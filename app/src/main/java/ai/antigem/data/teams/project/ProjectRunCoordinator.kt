package ai.antigem.data.teams.project

import ai.antigem.data.teams.Access
import ai.antigem.data.teams.ModelChoice
import ai.antigem.data.teams.Place
import ai.antigem.data.teams.TaskStatus
import ai.antigem.data.teams.TeamSession
import ai.antigem.data.teams.TeamCore
import ai.antigem.data.teams.TeamTurns
import ai.antigem.data.teams.run.TurnRunner
import ai.antigem.data.teams.tasks.TaskEngine
import ai.antigem.domain.model.AgentKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import java.util.concurrent.ConcurrentHashMap

/**
 * Owns the trusted boundary between a read-only Planning Model and worker execution.
 *
 * The boss can only return a proposal. This coordinator validates it, waits for the user's
 * approval, creates durable tasks with dispatch deferred, attaches dependency IDs, saves the
 * accepted snapshot, and only then enqueues workers through the existing Teams scheduler.
 */
object ProjectRunCoordinator {
    private val locks = ConcurrentHashMap<String, Mutex>()
    private val progressLocks = ConcurrentHashMap<String, Any>()
    private val runningRunIds = MutableStateFlow<Set<String>>(emptySet())
    val runningRuns: StateFlow<Set<String>> = runningRunIds.asStateFlow()
    private val planJson = Json { ignoreUnknownKeys = true; isLenient = true }

    /** True while a run operation is owned by the coordinator, independent of card composition. */
    fun isRunning(runId: String): Boolean = runId in runningRunIds.value

    private suspend fun <T> withRunLock(runId: String, block: suspend () -> T): T =
        locks.getOrPut(runId) { Mutex() }.withLock {
            runningRunIds.update { it + runId }
            try {
                block()
            } finally {
                runningRunIds.update { it - runId }
            }
        }

    suspend fun generatePlan(runId: String): Result<ProjectRun> {
        var planningAttemptStarted = false
        return try {
            Result.success(withRunLock(runId) {
                check(TeamCore.attached) { "Teams storage is not ready yet." }
                var run = TeamCore.db.projectRun(runId) ?: error("Project run not found.")
                check(run.planAcceptedAt == null) { "This project plan has already been approved and is immutable." }
                check(run.plan == null) { "A plan already exists. Review it or discard this run and create a new one." }
                check(run.status in setOf(ProjectRunStatus.PLANNING, ProjectRunStatus.BLOCKED)) {
                    "This project run cannot start planning from its current state."
                }

                val sessionId = run.planningSessionId ?: ("plan_" + run.id.removePrefix("run_"))
                run = run.copy(
                    planningSessionId = sessionId,
                    status = ProjectRunStatus.PLANNING,
                    planningError = null,
                    updatedAt = now()
                )
                TeamCore.db.putProjectRun(run)
                planningAttemptStarted = true
                TeamCore.bump()

                val snapshot = run.planningModel
                val agent = runCatching { AgentKind.valueOf(snapshot.agentId) }.getOrNull()
                    ?: error("The captured Planning Model provider is not supported.")
                PlanningProviderPolicy.validate(agent.name)?.let { error(it) }
                val currentBoss = TeamCore.member(snapshot.memberId) ?: error("The Planning Model member is no longer available.")
                check(!TeamCore.isPaused(currentBoss)) { "The Planning Model is paused in Teams." }
                val boss = currentBoss.copy(
                    agent = agent.name,
                    talk = ModelChoice(snapshot.modelId, snapshot.effort),
                    backupModels = emptyList(),
                    access = Access.READ
                )
                val health = TeamTurns.healthy(boss)
                check(health.ok) { "Planning Model unavailable: ${health.reason}" }
                check(health.model.isBlank() || health.model == snapshot.modelId) {
                    "The captured Planning Model '${snapshot.modelId}' is unavailable; the provider offered '${health.model}'. No substitution was made."
                }
                check(health.effort == snapshot.effort) {
                    "The captured Planning Model thinking level '${snapshot.effort}' is unavailable. No substitution was made."
                }

                val workspaceFolder = run.workspaceRef?.removePrefix("file://")?.takeIf { it.startsWith("/") }
                val setup = TeamCore.planningSetupFor(boss, sessionId, health).let { base ->
                    if (workspaceFolder != null) base.copy(folder = workspaceFolder) else base
                }
                val savedRow = TeamCore.db.session(sessionId)
                val session = if (savedRow != null) {
                    check(savedRow.place == Place.HELPER && savedRow.memberId == boss.id && savedRow.agent == agent) {
                        "The saved Planning Model session metadata does not match this project run."
                    }
                    val needsSecureReattach = savedRow.readOnlyRole != "planning"
                    if (needsSecureReattach) {
                        TeamCore.db.putSession(savedRow.copy(readOnlyRole = "planning", setupHash = setup.key))
                        TeamCore.live.remove(sessionId)?.let { previous ->
                            try {
                                previous.stop()
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                // The old session is never reused after its isolation policy changes.
                            } finally {
                                previous.release()
                            }
                        }
                    }
                    if (!needsSecureReattach) {
                        TeamCore.live[sessionId] ?: TeamCore.engine.attachPlanning(agent, savedRow.nativeChatId, setup)
                    } else {
                        TeamCore.engine.attachPlanning(agent, savedRow.nativeChatId, setup)
                    }
                } else {
                    TeamCore.engine.startPlanning(agent, setup).also { created ->
                        TeamCore.db.putSession(
                            TeamSession(
                                id = sessionId,
                                memberId = boss.id,
                                agent = agent,
                                nativeChatId = created.nativeId,
                                place = Place.HELPER,
                                title = "Project planner · ${boss.name}",
                                setupHash = setup.key,
                                lastLifeSeq = TeamCore.db.lastLifeSeq(boss.id),
                                readOnlyRole = "planning"
                            )
                        )
                        TeamCore.refreshHidden()
                    }
                }
                val storedSession = TeamCore.db.session(sessionId)
                    ?: error("Could not persist the Planning Model session.")
                val row = if (storedSession.nativeChatId != session.nativeId) {
                    // OpenCode can persist a local conversation before the first native prompt creates a session.
                    // EngineRunner recreates that unsent chat after restart; store the replacement native ID.
                    storedSession.copy(nativeChatId = session.nativeId, setupHash = setup.key).also {
                        TeamCore.db.putSession(it)
                        TeamCore.refreshHidden()
                    }
                } else storedSession
                TeamCore.live[sessionId] = session
                val outcome = TeamCore.memberLocks.getOrPut(boss.id) { Mutex() }.withLock {
                    check(!TeamCore.isPaused(boss)) { "The Planning Model was paused before its planning turn could start." }
                    TeamCore.turnState[sessionId] = 0L
                    TeamCore.setWorking(boss.id, "planning project · ${run.objective.take(48)}")
                    try {
                        TurnRunner.run(session, planningPrompt(run))
                    } finally {
                        TeamCore.turnState[sessionId] = now()
                        TeamCore.setWorking(boss.id, null)
                    }
                }
                val updatedRow = row.copy(lastTurnAt = outcome.endedAt, setupHash = setup.key)
                TeamCore.db.putSession(updatedRow)
                TeamCore.countTurn(
                    memberId = boss.id,
                    userWork = true,
                    usage = outcome.usage,
                    providerId = agent.name,
                    projectRunId = run.id
                )
                TeamCore.db.addLife(
                    boss.id,
                    "project planning",
                    "Planning turn ${outcome.status}: ${outcome.error.orEmpty().take(160)}",
                    sessionId = sessionId,
                    at = outcome.endedAt
                )
                check(outcome.status == "done" && outcome.text.isNotBlank()) {
                    outcome.error ?: "The Planning Model did not return a completed plan."
                }

                check(outcome.text.length <= 128_000) { "The Planning Model response exceeded the 128,000-character plan limit." }
                val json = extractJsonObject(outcome.text)
                    ?: error("The Planning Model did not return a JSON plan object.")
                val proposed = decodePlannerProposal(json)
                // Routing and materialization fields belong to AntiGem, never to model output.
                // Strip them before validation so even forged/empty app-owned values cannot reject a valid proposal.
                val cleanPlan = proposed.copy(tasks = proposed.tasks.map { task ->
                    task.copy(
                        title = task.title.trim(),
                        brief = task.brief.trim(),
                        doneWhen = task.doneWhen.trim(),
                        selectedWorkerId = null,
                        fallbackAllowed = false,
                        assignedWorkerId = null,
                        assignedReviewerId = null,
                        assignmentSource = null,
                        assignmentReason = null,
                        taskId = null
                    )
                })
                ProjectPlanPolicy.validate(cleanPlan)?.let { error(it) }
                val updated = run.copy(
                    plan = cleanPlan,
                    planGeneratedAt = now(),
                    planningError = null,
                    status = ProjectRunStatus.WAITING_FOR_USER,
                    updatedAt = now()
                )
                TeamCore.db.putProjectRun(updated)
                TeamCore.db.addActivity(
                    "project_plan",
                    "Planning Model proposed ${cleanPlan.tasks.size} tasks for project run ${run.id}; waiting for user approval.",
                    memberId = boss.id
                )
                TeamCore.bump()
                updated
            })
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (planningAttemptStarted) recordPlanningFailure(runId, failure.message ?: "Planning failed.")
            Result.failure(failure)
        }
    }

    /**
     * Approves a plan and materializes all tasks without dispatching any of them. Dependencies
     * are attached after every task exists. The accepted run snapshot is committed before the
     * first worker letter is posted, so retries can resume through stable task IDs.
     */
    suspend fun approvePlan(
        runId: String,
        userAssignments: Map<String, String?> = emptyMap(),
        fallbackTaskIds: Set<String>? = null,
        reviewTaskIds: Set<String>? = null
    ): Result<ProjectRun> {
        return try {
            Result.success(withRunLock(runId) {
                check(TeamCore.attached) { "Teams storage is not ready yet." }
                var run = TeamCore.db.projectRun(runId) ?: error("Project run not found.")
                val initialPlan = run.plan ?: error("Generate a plan before approving it.")
                if (run.planAcceptedAt != null) {
                    TeamCore.db.tasks("projectRunId = ?", arrayOf(runId)).forEach { TaskEngine.dispatchIfReady(it) }
                    refreshProgress(runId)
                    return@withRunLock (TeamCore.db.projectRun(runId) ?: run)
                }
                ProjectPlanPolicy.validate(initialPlan)?.let { error(it) }
                check(run.status == ProjectRunStatus.WAITING_FOR_USER || initialPlan.tasks.any { it.assignedWorkerId != null }) {
                    "The plan is not ready for approval."
                }
                val planTaskIds = initialPlan.tasks.map { it.id }.toSet()
                require(userAssignments.keys.all { it in planTaskIds }) { "A worker selection references an unknown plan task." }
                require(fallbackTaskIds == null || fallbackTaskIds.all { it in planTaskIds }) { "A fallback permission references an unknown plan task." }
                require(reviewTaskIds == null || reviewTaskIds.all { it in planTaskIds }) {
                    "A peer-review choice references an unknown plan task."
                }

                val assignedPlan = initialPlan.copy(tasks = initialPlan.tasks.map { task ->
                    val selected = userAssignments[task.id]?.takeIf { it.isNotBlank() } ?: task.selectedWorkerId
                    val fallbackAllowed = fallbackTaskIds?.let { task.id in it } ?: task.fallbackAllowed
                    val requiresReview = reviewTaskIds?.let { task.id in it } ?: task.requiresReview
                    if (task.assignedWorkerId != null && (
                            selected != task.selectedWorkerId ||
                                fallbackAllowed != task.fallbackAllowed ||
                                requiresReview != task.requiresReview
                        )
                    ) {
                        error("Task '${task.title}' already has a persisted routing decision; worker, fallback and review choices cannot be changed during recovery.")
                    }
                    task.copy(
                        selectedWorkerId = selected,
                        fallbackAllowed = fallbackAllowed,
                        requiresReview = requiresReview
                    )
                })
                val planRun = run.copy(plan = assignedPlan, status = ProjectRunStatus.READY, updatedAt = now())
                val candidates = workerCandidates(planRun)
                val decisions = assignedPlan.tasks.associate { task ->
                    val savedWorkerId = task.assignedWorkerId
                    if (savedWorkerId != null) {
                        check(savedWorkerId in planRun.workerMemberIds) { "A persisted assignment points outside the worker roster." }
                        val savedDecision = AssignmentDecision.Assigned(
                            workerId = savedWorkerId,
                            source = task.assignmentSource ?: "persisted",
                            reason = task.assignmentReason ?: "Resumed the previously saved worker assignment."
                        )
                        task.id to Pair(savedDecision, savedWorkerId)
                    } else {
                        val request = AssignmentRequest(
                            primaryCategory = task.primaryCategory,
                            secondaryCategories = task.secondaryCategories,
                            customCategoryName = task.customCategoryName,
                            requiredCapabilities = task.requiredCapabilities.toSet(),
                            mode = planRun.assignmentMode,
                            priority = planRun.priority,
                            selectedWorkerId = if (planRun.assignmentMode == AssignmentMode.MANUAL) task.selectedWorkerId else null,
                            lockedWorkerId = if (planRun.assignmentMode == AssignmentMode.HYBRID) task.selectedWorkerId else null,
                            fallbackAllowed = task.fallbackAllowed
                        )
                        val decision = ProjectRunPolicy.assign(planRun, request, candidates)
                        val assigned = when (decision) {
                            is AssignmentDecision.Assigned -> decision
                            is AssignmentDecision.Blocked -> error("Task '${task.title}': ${decision.reason}")
                            is AssignmentDecision.Invalid -> error("Task '${task.title}': ${decision.reason}")
                        }
                        task.id to Pair(assigned, assigned.workerId)
                    }
                }
                val routedPlan = assignedPlan.copy(tasks = assignedPlan.tasks.map { task ->
                    val (decision, workerId) = decisions.getValue(task.id)
                    task.copy(
                        assignedWorkerId = workerId,
                        // Preserve an already committed reviewer choice across crash recovery.
                        assignedReviewerId = task.assignedReviewerId,
                        assignmentSource = decision.source,
                        assignmentReason = decision.reason
                    )
                })
                val stableIds = routedPlan.tasks.associate { it.id to ProjectPlanPolicy.stableTaskId(run.id, it.id) }
                // Resolve every independent reviewer before persisting any routing choice. The
                // reviewer is app-owned and stored with the plan so crash recovery cannot change it.
                val reviewerIds = routedPlan.tasks.associate { task ->
                    val existing = TeamCore.db.task(stableIds.getValue(task.id))
                    val reviewer = if (task.requiresReview) {
                        val persistedReviewer = task.assignedReviewerId
                        if (persistedReviewer != null && existing?.reviewer != null) {
                            check(existing.reviewer == persistedReviewer) {
                                "The staged task reviewer does not match the persisted project-plan routing decision."
                            }
                        }
                        persistedReviewer ?: existing?.reviewer
                            ?: chooseReviewer(run = run.copy(plan = routedPlan), ownerId = task.assignedWorkerId!!, candidates = candidates, required = true)
                    } else null
                    task.id to reviewer
                }
                val persistedRoutingPlan = routedPlan.copy(tasks = routedPlan.tasks.map { task ->
                    task.copy(assignedReviewerId = reviewerIds.getValue(task.id))
                })
                val routedRun = run.copy(plan = persistedRoutingPlan, status = ProjectRunStatus.READY, updatedAt = now())
                ProjectRunPolicy.validateRun(routedRun)?.let { error("Invalid approved plan routing: $it") }

                // Persist worker and reviewer decisions before materialization; retries never reroute.
                run = run.copy(plan = persistedRoutingPlan, planningError = null, updatedAt = now())
                TeamCore.db.putProjectRun(run)

                val materializedIds = persistedRoutingPlan.tasks.map { stableIds.getValue(it.id) }
                val accepted = TeamCore.db.transaction {
                    for (task in persistedRoutingPlan.tasks) {
                        val ownerId = task.assignedWorkerId ?: error("A project task has no persisted worker assignment.")
                        val created = TaskEngine.create(
                            TaskEngine.NewTask(
                                requester = "user",
                                requesterSession = null,
                                to = ownerId,
                                title = task.title,
                                brief = task.brief,
                                doneWhen = task.doneWhen,
                                reviewer = task.assignedReviewerId,
                                userWords = run.objective,
                                projectRunId = run.id,
                                primaryCategory = task.primaryCategory,
                                secondaryCategories = task.secondaryCategories,
                                customCategoryName = task.customCategoryName,
                                assignmentMode = run.assignmentMode,
                                assignmentLocked = run.assignmentMode == AssignmentMode.HYBRID && task.assignmentSource == "hybrid_locked",
                                fallbackAllowed = task.fallbackAllowed,
                                assignmentSource = task.assignmentSource,
                                assignmentReason = task.assignmentReason,
                                stableId = stableIds.getValue(task.id),
                                projectPlanTaskId = task.id,
                                deferDispatch = true
                            )
                        ).getOrElse { throw it }
                        check(created.status == TaskStatus.TODO) { "A staged project task is not in the expected undispatched state." }
                    }

                    for (task in persistedRoutingPlan.tasks) {
                        val actual = TeamCore.db.task(stableIds.getValue(task.id)) ?: error("A created project task disappeared.")
                        val dependencies = task.dependencies.map { dependency -> stableIds[dependency] ?: error("Unknown dependency '$dependency'.") }
                        TaskEngine.update(actual.copy(needs = dependencies))
                    }

                    val persistedPlan = persistedRoutingPlan.copy(tasks = persistedRoutingPlan.tasks.map { task ->
                        task.copy(taskId = stableIds.getValue(task.id))
                    })
                    val committed = run.copy(
                        plan = persistedPlan,
                        planAcceptedAt = now(),
                        executionStartedAt = now(),
                        status = ProjectRunStatus.RUNNING,
                        startedAt = run.startedAt ?: now(),
                        updatedAt = now(),
                        planningError = null
                    )
                    TeamCore.db.putProjectRun(committed)
                    TeamCore.db.addActivity(
                        "project_execution",
                        "User approved the plan for project run ${run.id}; ${materializedIds.size} worker tasks were created.",
                        memberId = run.planningMemberId
                    )
                    committed
                }
                TeamCore.bump()
                // Dispatch only after the entire staged batch and accepted snapshot commit atomically.
                materializedIds.forEach { id -> TeamCore.db.task(id)?.let { TaskEngine.dispatchIfReady(it) } }
                    refreshProgress(run.id)
                    TeamCore.db.projectRun(run.id) ?: accepted
            })
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Result.failure(failure)
        }
    }

    /**
     * The boss performs a read-only final acceptance pass after every worker-owned task and
     * peer review has settled. Only a validated PASS can move a run to COMPLETED.
     */
    suspend fun finalAcceptance(runId: String): Result<ProjectRun> {
        var acceptanceStarted = false
        return try {
            Result.success(withRunLock(runId) {
                check(TeamCore.attached) { "Teams storage is not ready yet." }
                var run = TeamCore.db.projectRun(runId) ?: error("Project run not found.")
                check(run.planAcceptedAt != null && run.plan != null) { "Approve a plan before final acceptance." }
                check(run.status in setOf(ProjectRunStatus.VERIFYING, ProjectRunStatus.WAITING_FOR_USER)) {
                    "The project is not ready for final acceptance."
                }
                val maxTasks = ProjectPlanPolicy.MAX_TASKS * TaskEngine.MAX_TASKS_PER_ROOT + 1
                val tasks = TeamCore.db.tasks("projectRunId = ?", arrayOf(runId), limit = maxTasks)
                val expectedTaskIds = run.plan?.tasks.orEmpty().mapNotNull { it.taskId }.toSet()
                check(expectedTaskIds.size == run.plan?.tasks?.size && tasks.map { it.id }.toSet().containsAll(expectedTaskIds)) {
                    "One or more app-generated plan task rows are missing; final acceptance is blocked."
                }
                check(tasks.isNotEmpty() && tasks.all { it.status == TaskStatus.DONE }) {
                    "Every planned task, child task and required peer review must be DONE before final acceptance."
                }

                val snapshot = run.planningModel
                val agent = runCatching { AgentKind.valueOf(snapshot.agentId) }.getOrNull()
                    ?: error("The captured Planning Model provider is not supported.")
                PlanningProviderPolicy.validate(agent.name)?.let { error(it) }
                val currentBoss = TeamCore.member(snapshot.memberId)
                    ?: error("The Planning Model member is no longer available.")
                check(!TeamCore.isPaused(currentBoss)) { "The Planning Model is paused in Teams." }
                val boss = currentBoss.copy(
                    agent = agent.name,
                    talk = ModelChoice(snapshot.modelId, snapshot.effort),
                    backupModels = emptyList(),
                    access = Access.READ
                )
                val health = TeamTurns.healthy(boss)
                check(health.ok) { "Planning Model unavailable for final acceptance: ${health.reason}" }
                check(health.model.isBlank() || health.model == snapshot.modelId) {
                    "The captured Planning Model '${snapshot.modelId}' is unavailable; the provider offered '${health.model}'. No substitution was made."
                }
                check(health.effort == snapshot.effort) {
                    "The captured Planning Model thinking level '${snapshot.effort}' is unavailable. No substitution was made."
                }

                val sessionId = run.planningSessionId ?: error("The project has no persisted Planning Model session.")
                val workspaceFolder = run.workspaceRef?.removePrefix("file://")?.takeIf { it.startsWith("/") }
                val setup = TeamCore.planningSetupFor(boss, sessionId, health).let { base ->
                    if (workspaceFolder != null) base.copy(folder = workspaceFolder) else base
                }
                var savedRow = TeamCore.db.session(sessionId) ?: error("The Planning Model session record is missing.")
                check(savedRow.place == Place.HELPER && savedRow.memberId == boss.id && savedRow.agent == agent) {
                    "The saved Planning Model session metadata does not match this project run."
                }
                val needsSecureReattach = savedRow.readOnlyRole != "planning"
                if (needsSecureReattach) {
                    savedRow = savedRow.copy(readOnlyRole = "planning", setupHash = setup.key)
                    TeamCore.db.putSession(savedRow)
                    TeamCore.refreshHidden()
                    TeamCore.live.remove(sessionId)?.let { previous ->
                        try {
                            previous.stop()
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            // The old session is never reused after its isolation policy changes.
                        } finally {
                            previous.release()
                        }
                    }
                }
                val session = if (!needsSecureReattach) {
                    TeamCore.live[sessionId] ?: TeamCore.engine.attachPlanning(agent, savedRow.nativeChatId, setup)
                } else {
                    TeamCore.engine.attachPlanning(agent, savedRow.nativeChatId, setup)
                }
                if (savedRow.nativeChatId != session.nativeId) {
                    // OpenCode may recreate a local-only unsent chat after restart. Persist the new
                    // native ID before any turn so subsequent acceptance attempts reattach to it.
                    savedRow = savedRow.copy(nativeChatId = session.nativeId, setupHash = setup.key)
                    TeamCore.db.putSession(savedRow)
                    TeamCore.refreshHidden()
                }
                TeamCore.live[sessionId] = session

                run = run.copy(
                    status = ProjectRunStatus.VERIFYING,
                    planningError = null,
                    finalAcceptanceSummary = null,
                    finalAcceptanceIssues = emptyList(),
                    finalAcceptanceVerdict = null,
                    completedAt = null,
                    updatedAt = now()
                )
                TeamCore.db.putProjectRun(run)
                acceptanceStarted = true
                TeamCore.bump()

                val outcome = TeamCore.memberLocks.getOrPut(boss.id) { Mutex() }.withLock {
                    check(!TeamCore.isPaused(boss)) { "The Planning Model was paused before final acceptance could start." }
                    TeamCore.turnState[sessionId] = 0L
                    TeamCore.setWorking(boss.id, "final acceptance · ${run.objective.take(44)}")
                    try {
                        TurnRunner.run(session, acceptancePrompt(run, tasks))
                    } finally {
                        TeamCore.turnState[sessionId] = now()
                        TeamCore.setWorking(boss.id, null)
                    }
                }
                TeamCore.db.putSession(savedRow.copy(lastTurnAt = outcome.endedAt, setupHash = setup.key))
                TeamCore.countTurn(
                    memberId = boss.id,
                    userWork = true,
                    usage = outcome.usage,
                    providerId = agent.name,
                    projectRunId = run.id
                )
                TeamCore.db.addLife(
                    boss.id,
                    "project final acceptance",
                    "Final acceptance turn ${outcome.status}: ${outcome.error.orEmpty().take(160)}",
                    sessionId = sessionId,
                    at = outcome.endedAt
                )
                check(outcome.status == "done" && outcome.text.isNotBlank()) {
                    outcome.error ?: "The Planning Model did not return a final acceptance decision."
                }
                check(outcome.text.length <= 32_000) { "The final acceptance response exceeded the 32,000-character limit." }
                val json = extractJsonObject(outcome.text)
                    ?: error("The Planning Model did not return a JSON acceptance decision.")
                val decision = planJson.decodeFromString<ProjectAcceptance>(json)
                check(decision.version == 1 && decision.summary.isNotBlank() && decision.summary.length <= 4_000) {
                    "The final acceptance decision has an invalid version or summary."
                }
                check(decision.issues.size <= 30 && decision.issues.all { it.isNotBlank() && it.length <= 1_000 }) {
                    "The final acceptance decision contains invalid issues."
                }
                val updated = when (decision.verdict.uppercase()) {
                    "PASS" -> {
                        check(decision.issues.isEmpty()) { "A PASS decision cannot also contain unresolved issues." }
                        run.copy(
                            status = ProjectRunStatus.COMPLETED,
                            completedAt = now(),
                            planningError = null,
                            finalAcceptanceSummary = decision.summary,
                            finalAcceptanceIssues = emptyList(),
                            finalAcceptanceVerdict = "PASS",
                            updatedAt = now()
                        )
                    }
                    "ISSUES" -> {
                        check(decision.issues.isNotEmpty()) { "An ISSUES decision must list at least one actionable issue." }
                        run.copy(
                            status = ProjectRunStatus.WAITING_FOR_USER,
                            completedAt = null,
                            planningError = decision.issues.joinToString("\n") { "• $it" }.take(2_000),
                            finalAcceptanceSummary = decision.summary,
                            finalAcceptanceIssues = decision.issues,
                            finalAcceptanceVerdict = "ISSUES",
                            updatedAt = now()
                        )
                    }
                    else -> error("The final acceptance verdict must be PASS or ISSUES.")
                }
                TeamCore.db.putProjectRun(updated)
                // Activity is secondary audit presentation. A logging failure must not undo or
                // misreport a final acceptance decision that is already committed to the run row.
                runCatching {
                    TeamCore.db.addActivity(
                        "project_final_acceptance",
                        "Planning Model final acceptance: ${decision.verdict.uppercase()} — ${decision.summary.take(240)}",
                        memberId = boss.id
                    )
                }
                TeamCore.bump()
                updated
            })
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            val run = TeamCore.db.projectRun(runId)
            if (acceptanceStarted && run != null && run.planAcceptedAt != null && run.status == ProjectRunStatus.VERIFYING) {
                val updated = run.copy(
                    status = ProjectRunStatus.VERIFYING,
                    planningError = failure.message?.take(2_000) ?: "Final acceptance could not be completed.",
                    updatedAt = now()
                )
                runCatching { TeamCore.db.putProjectRun(updated); TeamCore.bump() }
            }
            Result.failure(failure)
        }
    }

    private fun acceptancePrompt(run: ProjectRun, tasks: List<ai.antigem.data.teams.TeamTask>): String = buildString {
        appendLine("Perform final acceptance for this completed project as the read-only Planning Model boss.")
        appendLine("You must inspect the project workspace using read-only file/search tools only. Do not edit, write, run commands, dispatch tasks or claim a test ran unless app-supplied evidence records it.")
        appendLine("The user approved this plan; workers have finished. Independently compare the delivered workspace and app-recorded task evidence against each task's doneWhen and the user's acceptance criteria.")
        appendLine()
        appendLine("OBJECTIVE")
        appendLine(run.objective)
        appendLine()
        appendLine("USER ACCEPTANCE CRITERIA")
        run.acceptanceCriteria.forEach { appendLine("- $it") }
        appendLine()
        appendLine("APPROVED PLAN")
        run.plan?.tasks?.forEach { task ->
            appendLine("- ${task.id}: ${task.title}")
            appendLine("  Done when: ${task.doneWhen.take(500)}")
            appendLine("  Dependencies: ${task.dependencies.joinToString().ifBlank { "none" }}")
        }
        appendLine()
        appendLine("APP-RECORDED TASK RESULTS AND EVIDENCE")
        tasks.forEach { task ->
            appendLine("- #${task.num} ${task.title} — status=${task.status}; owner=${TaskEngine.nameOf(task.owner)}")
            appendLine("  Brief: ${task.brief.take(500)}")
            appendLine("  Done when: ${task.doneWhen.orEmpty()}")
            appendLine("  Evidence observed by AntiGem: ${task.evidence.ifBlank { "none" }.take(500)}")
            appendLine("  Worker report (unverified until checked against workspace): ${task.result.take(500)}")
        }
        appendLine()
        appendLine("Return one JSON object and no Markdown fences:")
        appendLine("""{"version":1,"verdict":"PASS or ISSUES","summary":"...","issues":["..."]}""")
        appendLine("Use PASS only when every acceptance criterion is supported by the workspace and app evidence. Otherwise use ISSUES and list each specific unmet criterion. Do not dispatch remediation or claim completion yourself.")
    }

    /** Recompute project state from persisted worker tasks; called by TaskEngine on every task transition. */
    fun refreshProgress(runId: String) {
        if (!TeamCore.attached) return
        val changed = synchronized(progressLocks.getOrPut(runId) { Any() }) {
            TeamCore.db.transaction {
                val run = TeamCore.db.projectRun(runId) ?: return@transaction false
                if (run.planAcceptedAt == null || run.status in setOf(
                        ProjectRunStatus.COMPLETED, ProjectRunStatus.FAILED, ProjectRunStatus.CANCELLED
                    )
                ) return@transaction false
                val maxTasks = ProjectPlanPolicy.MAX_TASKS * TaskEngine.MAX_TASKS_PER_ROOT + 1
                val tasks = TeamCore.db.tasks("projectRunId = ?", arrayOf(runId), limit = maxTasks)
                val expectedRoots = run.plan?.tasks.orEmpty().mapNotNull { it.taskId }.toSet()
                val presentRoots = tasks.map { it.id }.toSet()
                if (expectedRoots.size != run.plan?.tasks?.size || !presentRoots.containsAll(expectedRoots)) {
                    TeamCore.db.putProjectRun(run.copy(
                        status = ProjectRunStatus.BLOCKED,
                        planningError = "One or more app-generated plan task rows are missing. Worker progress cannot be verified safely.",
                        updatedAt = now()
                    ))
                    return@transaction true
                }
                if (tasks.isEmpty()) return@transaction false
                val allSettled = tasks.all { it.status in TaskStatus.SETTLED }
                val nextStatus = when {
                    allSettled && tasks.all { it.status == TaskStatus.DONE } && run.finalAcceptanceVerdict == "ISSUES" ->
                        ProjectRunStatus.WAITING_FOR_USER
                    allSettled && tasks.all { it.status == TaskStatus.DONE } -> ProjectRunStatus.VERIFYING
                    allSettled && tasks.all { it.status == TaskStatus.CANCELLED } -> ProjectRunStatus.CANCELLED
                    allSettled -> ProjectRunStatus.FAILED
                    tasks.any { it.status == TaskStatus.NEEDS_YOU } -> ProjectRunStatus.WAITING_FOR_USER
                    tasks.any { it.status == TaskStatus.REVIEW } -> ProjectRunStatus.REVIEW
                    else -> ProjectRunStatus.RUNNING
                }
                if (run.status == nextStatus) return@transaction false
                TeamCore.db.putProjectRun(run.copy(
                    status = nextStatus,
                    completedAt = if (nextStatus in setOf(ProjectRunStatus.COMPLETED, ProjectRunStatus.FAILED, ProjectRunStatus.CANCELLED)) now() else null,
                    updatedAt = now()
                ))
                true
            }
        }
        if (changed) TeamCore.bump()
    }

    private suspend fun workerCandidates(run: ProjectRun): List<WorkerCandidate> = run.workers.map { snapshot ->
        val current = TeamCore.member(snapshot.memberId)
            ?: return@map WorkerCandidate(memberId = snapshot.memberId, healthy = false, available = false)
        val agent = runCatching { AgentKind.valueOf(snapshot.agentId) }.getOrNull()
        if (agent == null) return@map WorkerCandidate(memberId = snapshot.memberId, healthy = false, available = false)
        val worker = current.copy(
            agent = agent.name,
            work = ModelChoice(snapshot.modelId, snapshot.effort),
            backupModels = emptyList()
        )
        val health = TeamTurns.healthy(worker, work = true)
        val modelMatches = health.model.isBlank() || health.model == snapshot.modelId
        val effortMatches = health.effort == snapshot.effort
        val previousTasks = TeamCore.db.tasks().filter { it.owner == snapshot.memberId }
        val reviewed = previousTasks.filter { it.note.contains("reviewed by", ignoreCase = true) }
        val quality = if (reviewed.isEmpty()) 50 else
            (reviewed.count { it.note.contains(": pass", ignoreCase = true) } * 100 / reviewed.size).coerceIn(0, 100)
        val durations = previousTasks.mapNotNull { task ->
            val start = task.startedAt ?: task.createdAt
            task.doneAt?.takeIf { it >= start }?.let { it - start }
        }.sorted()
        val medianDurationMs = durations.getOrNull(durations.size / 2)
        val speed = medianDurationMs?.let { (100 - (it / 60_000L / 2).toInt()).coerceIn(0, 100) } ?: 50
        val workload = previousTasks.count { it.status !in TaskStatus.SETTLED }
        WorkerCandidate(
            memberId = snapshot.memberId,
            capabilities = snapshot.capabilities.toSet(),
            executionTargets = emptySet(),
            healthy = health.ok && modelMatches && effortMatches,
            // Busy members are queued by the existing Scheduler; a held lock is not a lack of capability.
            available = true,
            paused = TeamCore.isPaused(current),
            quotaAvailable = true, // provider availability/quota failures are surfaced through MemberHealth's blocked status; user work is daily-budget exempt
            permissionAllowed = Access.rank(current.access) >= Access.rank(Access.EDIT),
            workload = workload,
            speedScore = speed,
            qualityScore = quality
        )
    }

    private fun chooseReviewer(
        run: ProjectRun,
        ownerId: String,
        candidates: List<WorkerCandidate>,
        required: Boolean
    ): String? {
        if (!required) return null
        val eligible = run.workers.filter { worker ->
            val reviewer = TeamCore.member(worker.memberId)
            worker.memberId != ownerId &&
                PlanningProviderPolicy.supports(AgentKind.valueOf(worker.agentId)) &&
                reviewer != null &&
                Access.rank(reviewer.access) >= Access.rank(Access.READ) &&
                candidates.any { it.memberId == worker.memberId && it.healthy && it.available && !it.paused }
        }.sortedWith(compareBy<ai.antigem.data.teams.project.ProjectModelSnapshot> {
            candidates.first { candidate -> candidate.memberId == it.memberId }.workload
        }.thenBy { it.memberId })
        return eligible.firstOrNull()?.memberId
            ?: error("This plan requires independent review, but no available Claude/OpenCode Working Model can review read-only. Add one to the worker roster or regenerate the plan without review requirements.")
    }

    private fun planningPrompt(run: ProjectRun): String = buildString {
        appendLine("Create an implementation plan for this project. You are the read-only Planning Model boss.")
        appendLine("Do not execute, write, edit, run commands, create tasks, select owners, or claim anything is complete. AntiGem will validate your proposal and the user must approve it before workers start.")
        appendLine()
        appendLine("OBJECTIVE")
        appendLine(run.objective)
        appendLine()
        appendLine("WORKSPACE")
        appendLine(run.workspaceRef ?: "No workspace path is attached.")
        appendLine()
        appendLine("USER ACCEPTANCE CRITERIA")
        run.acceptanceCriteria.forEach { appendLine("- $it") }
        appendLine()
        appendLine("AVAILABLE WORKERS (names are informational; do not assign them)")
        run.workers.forEach { worker ->
            val member = TeamCore.member(worker.memberId)
            appendLine("- ${member?.name ?: worker.memberId}: ${worker.agentId} / ${worker.modelId}; categories: ${worker.capabilities.joinToString()}")
        }
        appendLine()
        appendLine("Return ONE JSON object and no Markdown fences, with this exact shape:")
        appendLine("""{"version":1,"summary":"...","risks":["..."],"tasks":[{"id":"task-1","title":"...","brief":"...","doneWhen":"...","primaryCategory":"coding","secondaryCategories":[],"customCategoryName":null,"dependencies":[],"requiredCapabilities":[],"requiresReview":true}]}""")
        appendLine("Rules:")
        appendLine("- Create 1–${ProjectPlanPolicy.MAX_TASKS} bounded tasks. Use stable IDs such as task-1.")
        appendLine("- Use categories: ${(TaskCategory.BUILT_IN + TaskCategory.CUSTOM).sorted().joinToString()}.")
        appendLine("- Every task needs a measurable doneWhen check and a detailed, independently executable brief.")
        appendLine("- dependencies must contain only IDs of other tasks in this response; no cycles.")
        appendLine("- requiredCapabilities must be short capability identifiers. Category itself is also required.")
        appendLine("- requiresReview should be true for code, security, integration, and other high-impact work; use false only when independent review adds no value.")
        appendLine("- Do not propose deployment/release tasks; those require a separate user-approved workflow.")
        appendLine("- Split by dependency and specialization, not arbitrary equal-sized pieces. Include integration and verification work.")
    }

    private fun extractJsonObject(text: String): String? {
        val start = text.indexOf('{')
        if (start < 0) return null
        var depth = 0
        var inString = false
        var escaped = false
        for (index in start until text.length) {
            val ch = text[index]
            if (inString) {
                when {
                    escaped -> escaped = false
                    ch == '\\' -> escaped = true
                    ch == '"' -> inString = false
                }
            } else {
                when (ch) {
                    '"' -> inString = true
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) return text.substring(start, index + 1)
                    }
                }
            }
        }
        return null
    }

    private fun recordPlanningFailure(runId: String, message: String) {
        if (!TeamCore.attached) return
        val run = TeamCore.db.projectRun(runId) ?: return
        // A proposal already committed to storage remains approvable even if activity logging failed.
        if (run.planAcceptedAt != null || run.plan != null) return
        val updated = run.copy(
            planningError = message.take(2_000),
            status = ProjectRunStatus.BLOCKED,
            updatedAt = now()
        )
        runCatching { TeamCore.db.putProjectRun(updated); TeamCore.bump() }
    }

    private fun now() = System.currentTimeMillis()
}
