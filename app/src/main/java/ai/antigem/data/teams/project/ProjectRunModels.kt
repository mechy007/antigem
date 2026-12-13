package ai.antigem.data.teams.project

import ai.antigem.domain.model.AgentKind
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import java.security.MessageDigest

/** User-visible routing modes for a project run. */
object AssignmentMode {
    const val AUTOMATIC = "automatic"
    const val MANUAL = "manual"
    const val HYBRID = "hybrid"
    val ALL = setOf(AUTOMATIC, MANUAL, HYBRID)
}

/** Deterministic tie-breaking preference; never implies a paid model or worker. */
object AssignmentPriority {
    const val BALANCED = "balanced"
    const val SPEED = "speed"
    const val QUALITY = "quality"
    val ALL = setOf(BALANCED, SPEED, QUALITY)
}

object ProjectRunStatus {
    const val PLANNING = "planning"
    const val READY = "ready"
    const val RUNNING = "running"
    const val REVIEW = "review"
    const val VERIFYING = "verifying"
    const val WAITING_FOR_USER = "waiting_for_user"
    const val BLOCKED = "blocked"
    const val COMPLETED = "completed"
    const val FAILED = "failed"
    const val CANCELLED = "cancelled"
    val ACTIVE = setOf(PLANNING, READY, RUNNING, REVIEW, VERIFYING, WAITING_FOR_USER, BLOCKED)
    /** Only these states may enqueue fresh worker tasks. */
    val ACCEPTS_TASKS = setOf(PLANNING, READY, RUNNING)
}

/** Stable task-routing identifiers. Display strings belong in the Android localization catalogue. */
object TaskCategory {
    const val DESIGNING = "designing"
    const val CODING = "coding"
    const val RESEARCH = "research"
    const val ARCHITECTURE = "architecture"
    const val TESTING = "testing"
    const val DEBUGGING = "debugging"
    const val CODE_REVIEW = "code_review"
    const val SECURITY = "security"
    const val OPTIMIZATION = "optimization"
    const val DOCUMENTATION = "documentation"
    const val INTEGRATION = "integration"
    const val DEPLOYMENT_RELEASE = "deployment_release"
    const val CUSTOM = "custom"

    val BUILT_IN = setOf(
        DESIGNING, CODING, RESEARCH, ARCHITECTURE, TESTING, DEBUGGING,
        CODE_REVIEW, SECURITY, OPTIMIZATION, DOCUMENTATION, INTEGRATION,
        DEPLOYMENT_RELEASE
    )
}

/** Immutable provider/model identity captured when a run is created. */
@Serializable
data class ProjectModelSnapshot(
    val memberId: String,
    val agentId: String,
    val modelId: String = "",
    val effort: String = "",
    /** Work categories this captured worker is declared able to handle. */
    val capabilities: List<String> = TaskCategory.BUILT_IN.sorted() + "custom:*"
)

/** A bounded task proposed by the Planning Model. User assignment and task IDs are app-owned fields. */
@Serializable
data class ProjectPlanTask(
    val id: String,
    val title: String,
    val brief: String,
    val doneWhen: String,
    val primaryCategory: String,
    val secondaryCategories: List<String> = emptyList(),
    val customCategoryName: String? = null,
    val dependencies: List<String> = emptyList(),
    val requiredCapabilities: List<String> = emptyList(),
    val requiresReview: Boolean = false,
    /** Set only by the user in the plan-review UI; never trusted from model output. */
    val selectedWorkerId: String? = null,
    /** User-authorized fallback for a selected/locked worker only. */
    val fallbackAllowed: Boolean = false,
    /** Coordinator-owned routing result persisted before task creation for crash-safe retries. */
    val assignedWorkerId: String? = null,
    /** Coordinator-owned independent reviewer, persisted before approval materialization. */
    val assignedReviewerId: String? = null,
    val assignmentSource: String? = null,
    val assignmentReason: String? = null,
    /** Stable AntiGem task ID, assigned by the coordinator after an accepted plan is materialized. */
    val taskId: String? = null
)

/** Final acceptance decision from the same read-only Planning Model; never accepted as a worker/tool action. */
@Serializable
data class ProjectAcceptance(
    val version: Int = 1,
    val verdict: String,
    val summary: String,
    val issues: List<String> = emptyList()
)

/** Strip app-owned routing values before decoding untrusted Planning Model proposal JSON. */
internal fun decodePlannerProposal(rawJson: String): ProjectPlan {
    val json = Json { ignoreUnknownKeys = true; isLenient = true }
    val root = json.parseToJsonElement(rawJson) as? JsonObject
        ?: error("The Planning Model proposal must be a JSON object.")
    val rawTasks = root["tasks"] as? JsonArray
        ?: error("The Planning Model proposal must contain a tasks array.")
    val appOwnedFields = setOf(
        "selectedWorkerId", "fallbackAllowed", "assignedWorkerId", "assignedReviewerId",
        "assignmentSource", "assignmentReason", "taskId"
    )
    val cleanTasks = JsonArray(rawTasks.map { item ->
        val task = item as? JsonObject ?: return@map item
        JsonObject(task.filterKeys { it !in appOwnedFields })
    })
    val cleanRoot = JsonObject(root.toMutableMap().apply { put("tasks", cleanTasks) })
    return json.decodeFromJsonElement(ProjectPlan.serializer(), cleanRoot)
}

/** Model output and app-side approval metadata persisted together for reliable resume. */
@Serializable
data class ProjectPlan(
    val version: Int = 1,
    val summary: String,
    val risks: List<String> = emptyList(),
    val tasks: List<ProjectPlanTask>
)

/**
 * Durable project-run contract. The worker list excludes the planning model by construction and validation.
 * Provider/model values are a snapshot: editing a member profile must not silently change an active run.
 */
@Serializable
data class ProjectRun(
    val id: String,
    val workspaceRef: String? = null,
    val objective: String,
    val acceptanceCriteria: List<String> = emptyList(),
    val planningModel: ProjectModelSnapshot,
    val workers: List<ProjectModelSnapshot>,
    val assignmentMode: String = AssignmentMode.AUTOMATIC,
    val priority: String = AssignmentPriority.BALANCED,
    val status: String = ProjectRunStatus.PLANNING,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val startedAt: Long? = null,
    val completedAt: Long? = null,
    /** Stable Teams session used by the isolated Planning Model. */
    val planningSessionId: String? = null,
    /** Validated proposal. It remains editable until the user explicitly approves it. */
    val plan: ProjectPlan? = null,
    val planGeneratedAt: Long? = null,
    val planAcceptedAt: Long? = null,
    val planningError: String? = null,
    val finalAcceptanceSummary: String? = null,
    /** Full validated issue list from the last Planning Model final-acceptance pass. */
    val finalAcceptanceIssues: List<String> = emptyList(),
    val finalAcceptanceVerdict: String? = null,
    val executionStartedAt: Long? = null
) {
    val planningMemberId: String get() = planningModel.memberId
    val workerMemberIds: List<String> get() = workers.map { it.memberId }
}

/**
 * A current, observed candidate snapshot for one assignment decision.
 * Capability and target declarations must come from the actual worker/target registry, not inferred from model names.
 */
data class WorkerCandidate(
    val memberId: String,
    val capabilities: Set<String> = emptySet(),
    val executionTargets: Set<String> = emptySet(),
    val healthy: Boolean = true,
    val available: Boolean = true,
    val paused: Boolean = false,
    val quotaAvailable: Boolean = true,
    val permissionAllowed: Boolean = true,
    val workload: Int = 0,
    val speedScore: Int = 50,
    val qualityScore: Int = 50
)

data class AssignmentRequest(
    val primaryCategory: String,
    val secondaryCategories: List<String> = emptyList(),
    val customCategoryName: String? = null,
    val requiredCapabilities: Set<String> = emptySet(),
    val requiredTargets: Set<String> = emptySet(),
    val mode: String? = null,
    val priority: String? = null,
    /** Required in Manual mode. */
    val selectedWorkerId: String? = null,
    /** A Hybrid-mode task assignment that must not silently move. */
    val lockedWorkerId: String? = null,
    val fallbackAllowed: Boolean = false
)

sealed interface AssignmentDecision {
    data class Assigned(
        val workerId: String,
        val source: String,
        val reason: String,
        val fallbackUsed: Boolean = false
    ) : AssignmentDecision

    data class Blocked(val code: String, val reason: String) : AssignmentDecision
    data class Invalid(val reason: String) : AssignmentDecision
}

/** Pure validation and deterministic routing logic. No provider calls, IO, or state mutations. */
object ProjectRunPolicy {
    fun validateRun(run: ProjectRun): String? {
        if (run.id.isBlank()) return "A project run needs a stable ID."
        if (run.objective.isBlank() || run.objective.length > 8_000) return "The objective must contain 1–8,000 characters."
        if (run.planningMemberId.isBlank()) return "A project run needs exactly one Planning Model."
        PlanningProviderPolicy.validate(run.planningModel.agentId)?.let { return it }
        if (run.planningModel.modelId.isBlank()) return "Choose an explicit Planning Model model so the run can preserve its exact provider/model identity."
        if (run.workers.size !in 2..4) return "A project run must have between two and four Working Models."
        if (run.workers.any { it.memberId.isBlank() || !isSupportedWorkerAgent(it.agentId) || it.modelId.isBlank() }) {
            return "Every Working Model needs a member, supported remote coding-agent identity, and an explicit model."
        }
        val ids = run.workerMemberIds
        if (ids.distinct().size != ids.size) return "A Working Model may appear only once in the roster."
        if (run.planningMemberId in ids) return "The Planning Model is the boss and cannot also be counted as a worker."
        if (run.assignmentMode !in AssignmentMode.ALL) return "Unknown assignment mode: " + run.assignmentMode
        if (run.priority !in AssignmentPriority.ALL) return "Unknown assignment priority: " + run.priority
        if (run.status !in ProjectRunStatus.ACTIVE && run.status !in setOf(ProjectRunStatus.COMPLETED, ProjectRunStatus.FAILED, ProjectRunStatus.CANCELLED)) {
            return "Unknown project-run status: " + run.status
        }
        if (run.acceptanceCriteria.size > 50 || run.acceptanceCriteria.any { it.isBlank() || it.length > 1_000 }) {
            return "Acceptance criteria must contain at most 50 non-empty entries of at most 1,000 characters."
        }
        run.plan?.let { plan ->
            ProjectPlanPolicy.validate(plan)?.let { return "Invalid project plan: $it" }
            if (plan.tasks.any { it.assignedWorkerId != null && it.assignedWorkerId !in run.workerMemberIds }) {
                return "An assigned plan task points outside the project's immutable worker roster."
            }
            if (plan.tasks.any { it.assignedWorkerId != null && (it.assignmentSource.isNullOrBlank() || it.assignmentReason.isNullOrBlank()) }) {
                return "Every routed plan task must retain its assignment source and reason."
            }
            if (plan.tasks.any { it.assignedReviewerId != null && (
                    it.assignedWorkerId == null || it.assignedReviewerId !in run.workerMemberIds ||
                        it.assignedReviewerId == it.assignedWorkerId || !it.requiresReview
                ) }) {
                return "A project task reviewer must be a distinct member of the immutable worker roster and must be required by the plan."
            }
            if (run.planAcceptedAt != null && plan.tasks.any { it.requiresReview && it.assignedReviewerId.isNullOrBlank() }) {
                return "Every approved task requiring peer review must retain an independent reviewer."
            }
            if (plan.tasks.any { it.assignedWorkerId == null && (it.assignmentSource != null || it.assignmentReason != null || it.taskId != null || it.assignedReviewerId != null) }) {
                return "A plan task cannot carry materialization metadata before the coordinator has assigned a worker."
            }
            if (plan.tasks.any { it.taskId != null && it.taskId != ProjectPlanPolicy.stableTaskId(run.id, it.id) }) {
                return "A materialized plan task must retain its app-generated stable task ID."
            }
            if (run.planAcceptedAt != null && plan.tasks.any {
                    it.assignedWorkerId == null || it.taskId == null || it.assignmentSource.isNullOrBlank() || it.assignmentReason.isNullOrBlank()
                }
            ) {
                return "An approved plan must have a complete worker routing and materialization snapshot."
            }
            if (plan.tasks.any { it.selectedWorkerId != null && it.selectedWorkerId !in run.workerMemberIds }) {
                return "A user-selected plan worker points outside the project's immutable worker roster."
            }
            if (plan.tasks.any { it.fallbackAllowed && (it.selectedWorkerId == null || run.assignmentMode == AssignmentMode.AUTOMATIC) }) {
                return "Fallback permission requires an explicitly selected Manual or Hybrid worker."
            }
        }
        if (run.planAcceptedAt != null && run.plan == null) return "An approved project run must retain its validated plan."
        if (run.status == ProjectRunStatus.COMPLETED &&
            (run.planAcceptedAt == null || run.finalAcceptanceVerdict != "PASS" || run.finalAcceptanceSummary.isNullOrBlank())
        ) {
            return "A project run can be completed only after the Planning Model records a final PASS decision."
        }
        return null
    }

    /** A run's boss, roster and provider/model snapshots cannot be silently edited in place. */
    fun validateUpdate(existing: ProjectRun, updated: ProjectRun): String? {
        validateRun(updated)?.let { return it }
        if (existing.id != updated.id) return "A project run cannot change its stable ID."
        if (existing.planningModel != updated.planningModel) return "The Planning Model snapshot is immutable; create a new run to change it."
        if (existing.workers != updated.workers) return "The Working Model roster is immutable; create a new run to change it."
        if (existing.workspaceRef != updated.workspaceRef) return "A project run cannot silently change its workspace."
        if (existing.createdAt != updated.createdAt) return "A project run cannot change its creation timestamp."
        if (existing.planningSessionId != null && existing.planningSessionId != updated.planningSessionId) {
            return "A project run cannot replace its Planning Model session."
        }
        if (existing.planAcceptedAt != null && updated.plan != existing.plan) {
            return "An approved project plan is immutable; create a new run to change it."
        }
        if (existing.planAcceptedAt != null && updated.planAcceptedAt != existing.planAcceptedAt) {
            return "An approved project plan cannot be unapproved or re-dated."
        }
        if (existing.status in setOf(ProjectRunStatus.COMPLETED, ProjectRunStatus.FAILED, ProjectRunStatus.CANCELLED)) {
            if (updated.status != existing.status) return "A terminal project run cannot be reopened; create a new run instead."
            if (updated.copy(updatedAt = existing.updatedAt) != existing) return "A terminal project run is immutable."
        }
        if (updated.updatedAt < existing.updatedAt) return "A stale project-run snapshot cannot overwrite newer state."
        return null
    }

    private fun isSupportedWorkerAgent(agentId: String): Boolean =
        runCatching { AgentKind.valueOf(agentId) }.getOrNull()?.let { it != AgentKind.LOCAL } == true

    private fun customCategoryCapability(name: String): String =
        "custom:" + name.trim().lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')

    fun validateCategories(
        primaryCategory: String?,
        secondaryCategories: List<String>,
        customCategoryName: String? = null
    ): String? {
        if (primaryCategory == null) {
            return if (secondaryCategories.isEmpty() && customCategoryName == null) null
            else "Secondary/custom category data requires a primary category."
        }
        if (primaryCategory !in TaskCategory.BUILT_IN && primaryCategory != TaskCategory.CUSTOM) {
            return "Unknown primary task category: " + primaryCategory
        }
        if (primaryCategory == TaskCategory.CUSTOM) {
            if (customCategoryName.isNullOrBlank() || customCategoryName.trim().length > 60 || customCategoryCapability(customCategoryName) == "custom:") {
                return "A custom primary category needs a name with at least one letter or number, up to 60 characters."
            }
        } else if (!customCategoryName.isNullOrBlank()) {
            return "A custom category name is only valid when the primary category is custom."
        }
        if (secondaryCategories.size > TaskCategory.BUILT_IN.size) return "Too many secondary task categories."
        if (secondaryCategories.any { it !in TaskCategory.BUILT_IN }) return "Secondary categories must use known built-in identifiers."
        if (secondaryCategories.distinct().size != secondaryCategories.size) return "Secondary task categories must be unique."
        if (primaryCategory in secondaryCategories) return "The primary category cannot also be a secondary category."
        return null
    }

    fun assign(
        run: ProjectRun,
        request: AssignmentRequest,
        candidates: List<WorkerCandidate>
    ): AssignmentDecision {
        validateRun(run)?.let { return AssignmentDecision.Invalid(it) }
        if (run.status !in ProjectRunStatus.ACCEPTS_TASKS) {
            return AssignmentDecision.Blocked("run_not_accepting_tasks", "This project run is paused, blocked, verifying, waiting for the user, or already finished.")
        }
        if (candidates.map { it.memberId }.distinct().size != candidates.size) {
            return AssignmentDecision.Invalid("The worker candidate snapshot contains duplicate member IDs.")
        }
        validateCategories(request.primaryCategory, request.secondaryCategories, request.customCategoryName)
            ?.let { return AssignmentDecision.Invalid(it) }

        val mode = request.mode ?: run.assignmentMode
        val priority = request.priority ?: run.priority
        if (mode !in AssignmentMode.ALL) return AssignmentDecision.Invalid("Unknown assignment mode: " + mode)
        if (priority !in AssignmentPriority.ALL) return AssignmentDecision.Invalid("Unknown assignment priority: " + priority)

        if (mode == AssignmentMode.AUTOMATIC && (request.selectedWorkerId != null || request.lockedWorkerId != null)) {
            return AssignmentDecision.Invalid("Automatic mode cannot contain a manual or locked owner.")
        }
        if (mode == AssignmentMode.MANUAL && request.lockedWorkerId != null) {
            return AssignmentDecision.Invalid("Manual mode uses an explicit selected worker; hybrid locks are not used.")
        }
        if (mode == AssignmentMode.HYBRID && request.selectedWorkerId != null) {
            return AssignmentDecision.Invalid("Hybrid mode uses a locked owner or automatic routing, not an unlocked manual selection.")
        }
        if (request.fallbackAllowed && mode == AssignmentMode.AUTOMATIC) {
            return AssignmentDecision.Invalid("Fallback permission only applies to Manual or locked Hybrid assignments.")
        }

        val roster = run.workerMemberIds.toSet()
        val byId = candidates.filter { it.memberId in roster }.associateBy { it.memberId }
        // Categories are required capabilities, not decorative labels. Custom categories use a stable custom:<slug> capability.
        val requiredCapabilities = buildSet {
            addAll(request.requiredCapabilities)
            if (request.primaryCategory == TaskCategory.CUSTOM) {
                add(customCategoryCapability(request.customCategoryName.orEmpty()))
            } else {
                add(request.primaryCategory)
            }
            addAll(request.secondaryCategories)
        }
        val eligible = run.workers.mapNotNull { byId[it.memberId] }.filter { candidate ->
            candidate.healthy &&
                candidate.available &&
                !candidate.paused &&
                candidate.quotaAvailable &&
                candidate.permissionAllowed &&
                requiredCapabilities.all { required ->
                    required in candidate.capabilities || (required.startsWith("custom:") && "custom:*" in candidate.capabilities)
                } &&
                candidate.executionTargets.containsAll(request.requiredTargets)
        }
        val eligibleIds = eligible.map { it.memberId }.toSet()

        fun best(excluding: String? = null): WorkerCandidate? =
            eligible.asSequence().filter { it.memberId != excluding }.sortedWith(
                compareByDescending<WorkerCandidate> { score(it, priority) }
                    .thenBy { it.workload.coerceAtLeast(0) }
                    .thenBy { it.memberId }
            ).firstOrNull()

        fun chooseFallback(excluding: String, source: String): AssignmentDecision =
            best(excluding)?.let {
                AssignmentDecision.Assigned(
                    workerId = it.memberId,
                    source = "fallback",
                    reason = source + " worker was unavailable; fallback was explicitly allowed.",
                    fallbackUsed = true
                )
            } ?: AssignmentDecision.Blocked(
                "no_fallback_worker",
                "The selected worker is unavailable and no other eligible worker exists in this run's roster."
            )

        return when (mode) {
            AssignmentMode.AUTOMATIC -> {
                val winner = best()
                if (winner == null) AssignmentDecision.Blocked(
                    "no_eligible_worker",
                    "No worker in this run's roster currently satisfies health, quota, permission, capability and execution-target requirements."
                ) else AssignmentDecision.Assigned(
                    winner.memberId, "automatic", "Selected by " + priority + " priority from eligible workers."
                )
            }

            AssignmentMode.MANUAL -> {
                val selected = request.selectedWorkerId
                    ?: return AssignmentDecision.Blocked("manual_owner_required", "Choose a Working Model before this task can start.")
                if (selected !in roster) return AssignmentDecision.Blocked(
                    "worker_outside_roster", "The selected member is not part of this project's configured worker roster."
                )
                if (selected in eligibleIds) AssignmentDecision.Assigned(
                    selected, "manual", "Selected explicitly by the user."
                ) else if (request.fallbackAllowed) chooseFallback(selected, "Manually selected")
                else AssignmentDecision.Blocked(
                    "manual_worker_unavailable",
                    "The manually selected worker is unavailable or lacks a required capability. The task remains blocked because fallback was not allowed."
                )
            }

            AssignmentMode.HYBRID -> {
                val locked = request.lockedWorkerId
                if (locked == null) {
                    val winner = best()
                    if (winner == null) AssignmentDecision.Blocked(
                        "no_eligible_worker",
                        "No unlocked task candidate in this run's roster is currently eligible."
                    ) else AssignmentDecision.Assigned(
                        winner.memberId, "automatic", "Hybrid mode automatically assigned an unlocked task using " + priority + " priority."
                    )
                } else if (locked !in roster) {
                    if (request.fallbackAllowed) chooseFallback(locked, "Locked")
                    else AssignmentDecision.Blocked(
                        "locked_worker_outside_roster", "The locked worker is not part of this project's roster; the assignment was not changed."
                    )
                } else if (locked in eligibleIds) {
                    AssignmentDecision.Assigned(locked, "hybrid_locked", "Preserved the user's locked worker assignment.")
                } else if (request.fallbackAllowed) {
                    chooseFallback(locked, "Locked")
                } else AssignmentDecision.Blocked(
                    "locked_worker_unavailable",
                    "The locked worker is unavailable or lacks a required capability. The task remains blocked; it will not be silently reassigned."
                )
            }

            else -> AssignmentDecision.Invalid("Unsupported assignment mode.")
        }
    }

    private fun score(candidate: WorkerCandidate, priority: String): Long {
        val speed = candidate.speedScore.coerceIn(0, 100).toLong()
        val quality = candidate.qualityScore.coerceIn(0, 100).toLong()
        val loadPenalty = candidate.workload.coerceAtLeast(0).toLong().coerceAtMost(10_000)
        return when (priority) {
            AssignmentPriority.SPEED -> speed * 4 + quality - loadPenalty * 2
            AssignmentPriority.QUALITY -> quality * 4 + speed - loadPenalty
            else -> speed * 2 + quality * 2 - loadPenalty * 2
        }
    }
}


/** Validation for untrusted Planning Model output before any worker task is created. */
object ProjectPlanPolicy {
    const val MAX_TASKS = 11

    /** App-owned deterministic row ID for one proposal task; used to verify deferred creation. */
    fun stableTaskId(runId: String, taskId: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("$runId:$taskId".toByteArray())
            .take(12)
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        return "k_project_$digest"
    }

    fun validate(plan: ProjectPlan): String? {
        if (plan.version != 1) return "Unsupported plan version."
        if (plan.summary.isBlank() || plan.summary.length > 4_000) return "The plan summary must contain 1–4,000 characters."
        if (plan.risks.size > 30 || plan.risks.any { it.isBlank() || it.length > 1_000 }) {
            return "A plan may contain at most 30 non-empty risks, each up to 1,000 characters."
        }
        if (plan.tasks.isEmpty() || plan.tasks.size > MAX_TASKS) {
            return "A plan must contain between 1 and $MAX_TASKS tasks so it fits the task-tree limit."
        }
        val ids = plan.tasks.map { it.id }
        if (ids.any { !it.matches(Regex("^[A-Za-z0-9_-]{1,40}$")) }) return "Plan task IDs must be 1–40 letters, numbers, hyphens, or underscores."
        if (ids.distinct().size != ids.size) return "Plan task IDs must be unique."
        val byId = plan.tasks.associateBy { it.id }
        for (task in plan.tasks) {
            if (task.title.isBlank() || task.title.length > 60) return "Task '${task.id}' needs a title of 1–60 characters."
            if (task.brief.isBlank() || task.brief.length > 8_000) return "Task '${task.id}' needs a brief of 1–8,000 characters."
            if (task.doneWhen.isBlank() || task.doneWhen.length > 1_000) return "Task '${task.id}' needs an acceptance check of 1–1,000 characters."
            ProjectRunPolicy.validateCategories(task.primaryCategory, task.secondaryCategories, task.customCategoryName)
                ?.let { return "Task '${task.id}': $it" }
            if (task.primaryCategory == TaskCategory.DEPLOYMENT_RELEASE ||
                TaskCategory.DEPLOYMENT_RELEASE in task.secondaryCategories
            ) {
                return "Deployment/release tasks require a separate explicit release workflow and cannot be dispatched by a project plan."
            }
            if (task.dependencies.size > MAX_TASKS || task.dependencies.distinct().size != task.dependencies.size) {
                return "Task '${task.id}' has an invalid dependency list."
            }
            if (task.id in task.dependencies) return "Task '${task.id}' cannot depend on itself."
            if (task.dependencies.any { it !in byId }) return "Task '${task.id}' depends on an unknown plan task."
            if (task.requiredCapabilities.size > 20 || task.requiredCapabilities.any { it.isBlank() || it.length > 80 }) {
                return "Task '${task.id}' has invalid required capabilities."
            }
            if (task.taskId != null && !task.taskId.startsWith("k_")) return "Task '${task.id}' has an invalid AntiGem task reference."
            if (task.selectedWorkerId != null && task.selectedWorkerId.isBlank()) return "Task '${task.id}' has an empty worker selection."
        }
        val visiting = mutableSetOf<String>()
        val visited = mutableSetOf<String>()
        fun visit(id: String): Boolean {
            if (id in visiting) return false
            if (id in visited) return true
            visiting += id
            for (dependency in byId.getValue(id).dependencies) {
                if (!visit(dependency)) return false
            }
            visiting -= id
            visited += id
            return true
        }
        if (ids.any { !visit(it) }) return "The plan contains a dependency cycle."
        return null
    }
}
