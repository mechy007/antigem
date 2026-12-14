package ai.antigem.ui.workspace

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Divider
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import ai.antigem.data.teams.Member
import ai.antigem.data.teams.TaskStatus
import ai.antigem.data.teams.TeamCore
import ai.antigem.data.teams.project.AssignmentMode
import ai.antigem.data.teams.project.AssignmentPriority
import ai.antigem.data.teams.project.ProjectRun
import ai.antigem.data.teams.project.ProjectRunRepository
import ai.antigem.data.teams.project.ProjectRunCoordinator
import ai.antigem.data.teams.project.ProjectRunStatus
import ai.antigem.data.teams.project.ProjectPlanPolicy
import ai.antigem.data.teams.project.PlanningProviderPolicy
import ai.antigem.domain.model.AgentKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun ProjectRunsSection(
    workspaceRef: String?,
    initialObjective: String,
    onError: (String) -> Unit
) {
    val version by TeamCore.version.collectAsState()
    val members by TeamCore.members.collectAsState()
    val runs = remember(version, workspaceRef) {
        if (!TeamCore.attached) emptyList()
        else TeamCore.db.projectRuns().filter { workspaceRef.isNullOrBlank() || it.workspaceRef == workspaceRef }
    }
    var createOpen by rememberSaveable { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Project runs", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(
                    "One Planning Model boss with 2–4 Working Models",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            OutlinedButton(
                onClick = { createOpen = true },
                enabled = members.count { it.agentKind != AgentKind.LOCAL } >= 3 &&
                    members.any { PlanningProviderPolicy.supports(it.agentKind) }
            ) {
                Text("New run")
            }
        }
        if (runs.isEmpty()) {
            Text(
                "No saved project runs for this workspace yet.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            runs.forEach { run -> ProjectRunCard(run = run, members = members) }
        }
    }

    if (createOpen) {
        ProjectRunCreateDialog(
            members = members,
            workspaceRef = workspaceRef,
            initialObjective = initialObjective,
            onDismiss = { createOpen = false },
            onError = onError,
            onCreated = { createOpen = false }
        )
    }
}

@Composable
private fun ProjectRunCard(run: ProjectRun, members: List<Member>) {
    val byId = remember(members) { members.associateBy { it.id } }
    val boss = byId[run.planningMemberId]
    val workers = run.workers.map { snapshot -> byId[snapshot.memberId] }
    val teamVersion by TeamCore.version.collectAsState()
    val usage = remember(run.id, teamVersion) {
        if (TeamCore.attached) TeamCore.projectRunUsageOverview(run.id)
        else ai.antigem.data.teams.store.TeamsDb.UsageOverview()
    }
    val projectTasks = remember(run.id, run.updatedAt) {
        if (TeamCore.attached) {
            TeamCore.db.tasks(
                "projectRunId = ?",
                arrayOf(run.id),
                limit = ProjectPlanPolicy.MAX_TASKS * ai.antigem.data.teams.tasks.TaskEngine.MAX_TASKS_PER_ROOT + 1
            )
        } else emptyList()
    }
    val allProjectTasksDone = projectTasks.isNotEmpty() && projectTasks.all { it.status == TaskStatus.DONE }
    val scope = TeamCore.scope
    val runningRunIds by ProjectRunCoordinator.runningRuns.collectAsState()
    val busy = run.id in runningRunIds
    var reviewOpen by remember(run.id) { mutableStateOf(false) }
    var acceptanceIssuesExpanded by remember(run.id) { mutableStateOf(false) }
    var error by remember(run.id, run.updatedAt) { mutableStateOf<String?>(run.planningError) }

    Card {
        Column(
            Modifier.fillMaxWidth().padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(run.objective, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text(
                "Boss · " + (boss?.name ?: "Unavailable member") + " · " + run.planningModel.agentId +
                    " · " + run.planningModel.modelId,
                style = MaterialTheme.typography.bodySmall
            )
            Text(
                "Workers · " + workers.joinToString { it?.name ?: "Unavailable member" },
                style = MaterialTheme.typography.bodySmall
            )
            if (usage.turns > 0) {
                Text(
                    "Token usage · ${usage.totalTokens} known · ${usage.inputTokens} input · ${usage.outputTokens} output · " +
                        "${usage.turns} turns" +
                        (if (usage.unknownTurns > 0) " · ${usage.unknownTurns} unmeasured" else ""),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text(
                run.assignmentMode.replaceFirstChar { it.uppercase() } + " · " +
                    run.priority.replaceFirstChar { it.uppercase() } + " · " + run.status.replace('_', ' '),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (run.acceptanceCriteria.isNotEmpty()) {
                Divider(color = MaterialTheme.colorScheme.outlineVariant)
                Text("Acceptance criteria", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                run.acceptanceCriteria.forEach { criterion ->
                    Text("• " + criterion, style = MaterialTheme.typography.bodySmall)
                }
            }
            error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            when {
                run.planAcceptedAt != null -> {
                    Text(
                        "Approved plan · ${run.plan?.tasks?.size ?: 0} tasks · execution is handled by the Teams scheduler",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    run.finalAcceptanceSummary?.let {
                        Text("Planning Model acceptance · $it", style = MaterialTheme.typography.bodySmall)
                    }
                    if (run.finalAcceptanceIssues.isNotEmpty()) {
                        OutlinedButton(onClick = { acceptanceIssuesExpanded = !acceptanceIssuesExpanded }) {
                            Text(if (acceptanceIssuesExpanded) "Hide acceptance issues" else "Show ${run.finalAcceptanceIssues.size} acceptance issues")
                        }
                        if (acceptanceIssuesExpanded) {
                            run.finalAcceptanceIssues.forEachIndexed { index, issue ->
                                Text("${index + 1}. $issue", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                    if (allProjectTasksDone && run.status != ProjectRunStatus.COMPLETED) {
                        Text(
                            "All worker tasks are DONE. The project is not complete until the Planning Model accepts the result.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Button(
                            enabled = !busy,
                            onClick = {
                                error = null
                                scope.launch {
                                    val result = withContext(Dispatchers.IO) {
                                        ProjectRunCoordinator.finalAcceptance(run.id)
                                    }
                                    result.onFailure { error = it.message ?: "Final acceptance could not be completed." }
                                    TeamCore.bump()
                                }
                            }
                        ) { Text(if (busy) "Checking acceptance…" else "Planning Model · final acceptance") }
                    } else if (run.status !in setOf(ProjectRunStatus.COMPLETED, ProjectRunStatus.FAILED, ProjectRunStatus.CANCELLED)) {
                        OutlinedButton(
                            enabled = !busy,
                            onClick = {
                                error = null
                                scope.launch {
                                    val result = withContext(Dispatchers.IO) {
                                        ProjectRunCoordinator.approvePlan(run.id)
                                    }
                                    result.onFailure { error = it.message ?: "Could not resume worker dispatch." }
                                    TeamCore.bump()
                                }
                            }
                        ) { Text(if (busy) "Resuming…" else "Resume pending dispatch") }
                    }
                }
                run.plan != null -> {
                    Text(
                        "Proposed plan · ${run.plan.tasks.size} tasks · waiting for your approval",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Button(onClick = { reviewOpen = true }, enabled = !busy) { Text("Review and approve plan") }
                }
                else -> {
                    Button(
                        enabled = !busy && (run.status == ProjectRunStatus.PLANNING || run.status == ProjectRunStatus.BLOCKED),
                        onClick = {
                            error = null
                            scope.launch {
                                val result = withContext(Dispatchers.IO) { ProjectRunCoordinator.generatePlan(run.id) }
                                result.onFailure { error = it.message ?: "Planning failed." }
                                TeamCore.bump()
                            }
                        }
                    ) { Text(if (busy) "Planning…" else "Ask Planning Model to create plan") }
                }
            }
        }
    }

    if (reviewOpen && run.plan != null) {
        ProjectPlanReviewDialog(
            run = run,
            members = members,
            busy = busy,
            error = error,
            onDismiss = { reviewOpen = false },
            onApprove = { assignments, fallbackTaskIds, reviewTaskIds ->
                error = null
                scope.launch {
                    val result = withContext(Dispatchers.IO) {
                        ProjectRunCoordinator.approvePlan(run.id, assignments, fallbackTaskIds, reviewTaskIds)
                    }
                    result.onSuccess { reviewOpen = false }.onFailure {
                        error = it.message ?: "The handoff was interrupted. The saved plan and task IDs are retained; retry will resume the handoff."
                    }
                    TeamCore.bump()
                }
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProjectPlanReviewDialog(
    run: ProjectRun,
    members: List<Member>,
    busy: Boolean,
    error: String?,
    onDismiss: () -> Unit,
    onApprove: (Map<String, String?>, Set<String>, Set<String>) -> Unit
) {
    val plan = run.plan ?: return
    val workers = remember(members, run.workers) {
        run.workers.mapNotNull { snapshot -> members.firstOrNull { it.id == snapshot.memberId } }
    }
    var assignments by remember(run.id, run.planGeneratedAt) {
        mutableStateOf(plan.tasks.associate { it.id to it.selectedWorkerId })
    }
    var fallbackTaskIds by remember(run.id, run.planGeneratedAt) {
        mutableStateOf(plan.tasks.filter { it.fallbackAllowed }.map { it.id }.toSet())
    }
    var reviewTaskIds by remember(run.id, run.planGeneratedAt) {
        mutableStateOf(plan.tasks.filter { it.requiresReview }.map { it.id }.toSet())
    }
    val manualMissing = run.assignmentMode == AssignmentMode.MANUAL &&
        plan.tasks.any { assignments[it.id].isNullOrBlank() }
    val validSelections = plan.tasks.all { task ->
        val selected = assignments[task.id]
        selected == null || workers.any { it.id == selected }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Review Planning Model proposal") },
        text = {
            Column(
                Modifier.fillMaxWidth().heightIn(max = 560.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(plan.summary, style = MaterialTheme.typography.bodyMedium)
                if (plan.risks.isNotEmpty()) {
                    Text("Risks to consider", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                    plan.risks.forEach { Text("• " + it, style = MaterialTheme.typography.bodySmall) }
                }
                Divider(color = MaterialTheme.colorScheme.outlineVariant)
                Text("Proposed tasks", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                plan.tasks.forEachIndexed { index, task ->
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("${index + 1}. ${task.title}", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                        Text(task.brief, style = MaterialTheme.typography.bodySmall)
                        Text("Category · " + task.primaryCategory.replace('_', ' '), style = MaterialTheme.typography.labelSmall)
                        Text("Done when · " + task.doneWhen, style = MaterialTheme.typography.bodySmall)
                        if (task.dependencies.isNotEmpty()) {
                            Text("Depends on · " + task.dependencies.joinToString(), style = MaterialTheme.typography.labelSmall)
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(
                                checked = task.id in reviewTaskIds,
                                enabled = !busy,
                                onCheckedChange = { checked ->
                                    reviewTaskIds = if (checked) reviewTaskIds + task.id else reviewTaskIds - task.id
                                }
                            )
                            Text("Require independent peer review", style = MaterialTheme.typography.bodySmall)
                        }
                        if (run.assignmentMode != AssignmentMode.AUTOMATIC) {
                            Text(
                                if (run.assignmentMode == AssignmentMode.MANUAL) "Choose a worker" else "Optional worker lock",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                if (run.assignmentMode == AssignmentMode.HYBRID) {
                                    FilterChip(
                                        selected = assignments[task.id] == null,
                                        onClick = {
                                            assignments = assignments + (task.id to null)
                                            fallbackTaskIds = fallbackTaskIds - task.id
                                        },
                                        enabled = !busy,
                                        label = { Text("Automatic") }
                                    )
                                }
                                workers.forEach { worker ->
                                    FilterChip(
                                        selected = assignments[task.id] == worker.id,
                                        onClick = { assignments = assignments + (task.id to worker.id) },
                                        enabled = !busy,
                                        label = { Text(worker.name) }
                                    )
                                }
                            }
                            if (!assignments[task.id].isNullOrBlank()) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(
                                        checked = task.id in fallbackTaskIds,
                                        enabled = !busy,
                                        onCheckedChange = { checked ->
                                            fallbackTaskIds = if (checked) fallbackTaskIds + task.id else fallbackTaskIds - task.id
                                        }
                                    )
                                    Text("Allow another eligible worker if this selection is unavailable when you approve the plan", style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                    if (index != plan.tasks.lastIndex) Divider(color = MaterialTheme.colorScheme.outlineVariant)
                }
                error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                Text(
                    "Approval creates the tasks in AntiGem, attaches dependencies, then queues ready workers. It does not approve deployments, publishing, payments, or other outward actions.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            Button(
                enabled = !busy && !manualMissing && validSelections,
                onClick = { onApprove(assignments, fallbackTaskIds.intersect(assignments.filterValues { !it.isNullOrBlank() }.keys), reviewTaskIds) }
            ) { Text(if (busy) "Creating tasks…" else "Approve plan and start workers") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text("Not now") } }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProjectRunCreateDialog(
    members: List<Member>,
    workspaceRef: String?,
    initialObjective: String,
    onDismiss: () -> Unit,
    onError: (String) -> Unit,
    onCreated: (ProjectRun) -> Unit
) {
    val scope = rememberCoroutineScope()
    val eligible = remember(members) { members.filter { it.agentKind != AgentKind.LOCAL } }
    val planners = remember(members) { members.filter { PlanningProviderPolicy.supports(it.agentKind) } }
    var planningId by rememberSaveable { mutableStateOf(planners.firstOrNull()?.id.orEmpty()) }
    var workerCount by rememberSaveable { mutableStateOf("2") }
    var workerIds by remember {
        mutableStateOf(eligible.filter { it.id != planners.firstOrNull()?.id }.take(2).map { it.id }.toSet())
    }
    var objective by rememberSaveable { mutableStateOf(initialObjective.take(8_000)) }
    var criteriaText by rememberSaveable { mutableStateOf("Build succeeds\nTests pass\nNo regressions in existing features") }
    var mode by rememberSaveable { mutableStateOf(AssignmentMode.AUTOMATIC) }
    var priority by rememberSaveable { mutableStateOf(AssignmentPriority.BALANCED) }
    var saving by remember { mutableStateOf(false) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    val requiredCount = workerCount.toIntOrNull() ?: 2

    val selectionValid = workerIds.size == requiredCount &&
        workerIds.all { id -> eligible.any { it.id == id && it.id != planningId } } &&
        planningId.isNotBlank() && planners.any { it.id == planningId }
    val canSave = !saving && objective.isNotBlank() && objective.length <= 8_000 &&
        selectionValid && eligible.size >= requiredCount + 1

    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text("Create project run") },
        text = {
            Column(
                Modifier.fillMaxWidth().heightIn(max = 540.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    "This saves the boss, worker roster and project policy. It does not start agent execution yet.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                Text("Objective", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                OutlinedTextField(
                    value = objective,
                    onValueChange = { objective = it.take(8_000) },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("What should the team build or accomplish?") },
                    minLines = 3,
                    maxLines = 6
                )
                Text("Planning Model · Boss", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                Text(
                    "The boss owns planning, assignment and final acceptance. The boss is not counted as a worker.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    planners.forEach { member ->
                        FilterChip(
                            selected = planningId == member.id,
                            onClick = {
                                planningId = member.id
                                val remaining = workerIds - member.id
                                val replacement = eligible.firstOrNull { it.id != member.id && it.id !in remaining }?.id
                                workerIds = if (remaining.size < requiredCount && replacement != null) remaining + replacement else remaining
                            },
                            label = { Text(member.name + " · " + member.agentKind.name) }
                        )
                    }
                }
                if (planners.isEmpty()) {
                    Text(
                        "No eligible Planning Model provider is available. Enable or configure Claude or OpenCode in Teams first.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                Text("Working Model count", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(2, 3, 4).forEach { count ->
                        FilterChip(
                            selected = requiredCount == count,
                            onClick = {
                                workerCount = count.toString()
                                val valid = workerIds.filter { it != planningId }.toSet()
                                workerIds = if (valid.size >= count) valid.take(count).toSet()
                                else valid + eligible.filter { it.id != planningId && it.id !in valid }.take(count - valid.size).map { it.id }
                            },
                            enabled = eligible.size >= count + 1,
                            label = { Text(count.toString()) }
                        )
                    }
                }
                Text("Working Models", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                eligible.filter { it.id != planningId }.forEach { member ->
                    val checked = member.id in workerIds
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = checked,
                            enabled = !saving && (checked || workerIds.size < requiredCount),
                            onCheckedChange = { next ->
                                workerIds = if (next) workerIds + member.id else workerIds - member.id
                            }
                        )
                        Column(Modifier.weight(1f)) {
                            Text(member.name, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                            Text(
                                member.agentKind.name + " · " + member.workChoice.model.ifBlank { "default model" } +
                                    " · generalist capability profile",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                if (!selectionValid) {
                    Text(
                        "Select exactly " + requiredCount + " different Working Models in addition to the boss.",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.labelSmall
                    )
                }
                Text("Assignment mode", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(
                        AssignmentMode.AUTOMATIC to "Automatic",
                        AssignmentMode.MANUAL to "Manual",
                        AssignmentMode.HYBRID to "Hybrid"
                    ).forEach { (value, label) ->
                        FilterChip(selected = mode == value, onClick = { mode = value }, label = { Text(label) })
                    }
                }
                Text("Assignment priority", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(
                        AssignmentPriority.BALANCED to "Balanced",
                        AssignmentPriority.SPEED to "Speed",
                        AssignmentPriority.QUALITY to "Quality"
                    ).forEach { (value, label) ->
                        FilterChip(selected = priority == value, onClick = { priority = value }, label = { Text(label) })
                    }
                }
                Text("Acceptance criteria · one per line", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                OutlinedTextField(
                    value = criteriaText,
                    onValueChange = { criteriaText = it.take(8_000) },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 3,
                    maxLines = 6
                )
                Text(
                    "Project: " + (workspaceRef?.takeIf { it.isNotBlank() } ?: "No active project selected"),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            Button(
                enabled = canSave,
                onClick = {
                    saving = true
                    error = null
                    scope.launch {
                        val result = withContext(Dispatchers.IO) {
                            ProjectRunRepository.create(
                                planningMemberId = planningId,
                                workerMemberIds = workerIds.toList(),
                                objective = objective,
                                acceptanceCriteria = criteriaText,
                                assignmentMode = mode,
                                priority = priority,
                                workspaceRef = workspaceRef
                            )
                        }
                        saving = false
                        result.onSuccess(onCreated).onFailure {
                            error = it.message ?: "Could not save the project run."
                            onError(error ?: "Could not save the project run.")
                        }
                    }
                }
            ) { Text(if (saving) "Saving…" else "Save project run") }
        },
        dismissButton = {
            TextButton(enabled = !saving, onClick = onDismiss) { Text("Cancel") }
        }
    )
}
