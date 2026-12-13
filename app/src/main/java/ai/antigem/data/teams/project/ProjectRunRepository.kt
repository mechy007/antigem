package ai.antigem.data.teams.project

import ai.antigem.data.teams.TeamCore
import ai.antigem.data.teams.health.MemberHealth
import java.util.UUID

/** Creates and persists a project-run snapshot. This does not start provider sessions or dispatch work. */
object ProjectRunRepository {
    fun create(
        planningMemberId: String,
        workerMemberIds: List<String>,
        objective: String,
        acceptanceCriteria: List<String>,
        assignmentMode: String,
        priority: String,
        workspaceRef: String?
    ): Result<ProjectRun> = runCatching {
        check(TeamCore.attached) { "Teams storage is not ready yet." }
        val boss = TeamCore.member(planningMemberId) ?: error("Select an available Planning Model.")
        val workers = workerMemberIds.map { id ->
            TeamCore.member(id) ?: error("A selected Working Model is no longer available.")
        }
        require(workers.size in 2..4) { "Choose between two and four Working Models." }
        require(workers.none { it.id == boss.id }) { "The Planning Model cannot also be a Working Model." }

        val bossHealth = MemberHealth.check(TeamCore.vm, boss)
        check(bossHealth.ok) { "Planning Model is unavailable: ${bossHealth.reason}" }
        val bossModel = bossHealth.model.ifBlank { boss.talk.model.trim() }
        check(bossModel.isNotBlank()) { "Select an explicit model for the Planning Model before saving this run." }
        val workerSnapshots = workers.map { member ->
            val health = MemberHealth.check(TeamCore.vm, member, work = true)
            check(health.ok) { "${member.name} is unavailable: ${health.reason}" }
            val model = health.model.ifBlank { member.workChoice.model.trim() }
            check(model.isNotBlank()) { "Select an explicit work model for ${member.name} before saving this run." }
            ProjectModelSnapshot(
                memberId = member.id,
                agentId = member.agentKind.name,
                modelId = model,
                effort = health.effort.ifBlank { member.workChoice.effort.trim() }
            )
        }

        val criteria = acceptanceCriteria.lineSequence()
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .toList()
        val run = ProjectRun(
            id = "run_" + UUID.randomUUID().toString().replace("-", "").take(20),
            workspaceRef = workspaceRef?.trim()?.takeIf { it.isNotBlank() },
            objective = objective.trim(),
            acceptanceCriteria = criteria,
            planningModel = ProjectModelSnapshot(
                memberId = boss.id,
                agentId = boss.agentKind.name,
                modelId = bossModel,
                effort = bossHealth.effort.ifBlank { boss.talk.effort.trim() }
            ),
            workers = workerSnapshots,
            assignmentMode = assignmentMode,
            priority = priority
        )
        ProjectRunPolicy.validateRun(run)?.let { error(it) }
        TeamCore.db.putProjectRun(run)
        TeamCore.db.addActivity(
            "project_run",
            "Saved project run for " + boss.name + " with " + workers.size + " Working Models (" + assignmentMode + " assignment).",
            memberId = boss.id
        )
        TeamCore.bump()
        run
    }
}
