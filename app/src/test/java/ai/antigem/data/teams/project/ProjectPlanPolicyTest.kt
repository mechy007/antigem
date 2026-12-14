package ai.antigem.data.teams.project

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProjectPlanPolicyTest {
    private fun task(
        id: String = "task-1",
        dependencies: List<String> = emptyList(),
        category: String = TaskCategory.CODING,
        customName: String? = null
    ) = ProjectPlanTask(
        id = id,
        title = "Implement bounded feature",
        brief = "Implement the feature in the existing Android workspace. Preserve current behaviour and add focused regression tests.",
        doneWhen = "The implementation builds and the targeted tests pass.",
        primaryCategory = category,
        dependencies = dependencies,
        customCategoryName = customName
    )

    private fun plan(vararg tasks: ProjectPlanTask) = ProjectPlan(
        summary = "Implement the feature, validate it, and integrate the result.",
        risks = listOf("Provider or workspace availability may block execution."),
        tasks = tasks.toList()
    )

    @Test fun malformedAppOwnedPlannerFieldsAreDiscardedBeforeDecoding() {
        val raw = """
            {
              "version": 1,
              "summary": "A valid proposed plan",
              "tasks": [{
                "id": "task-1",
                "title": "Implement bounded feature",
                "brief": "Implement the requested feature in the workspace.",
                "doneWhen": "The feature is implemented and tested.",
                "primaryCategory": "coding",
                "fallbackAllowed": {},
                "selectedWorkerId": {"forged": true},
                "assignedWorkerId": [],
                "assignedReviewerId": {"id": "attacker"},
                "assignmentSource": 42,
                "assignmentReason": {"not": "trusted"},
                "taskId": ["not-an-app-id"]
              }]
            }
        """.trimIndent()
        val decoded = decodePlannerProposal(raw)
        assertEquals(1, decoded.tasks.size)
        assertEquals(null, decoded.tasks.single().selectedWorkerId)
        assertEquals(false, decoded.tasks.single().fallbackAllowed)
        assertEquals(null, decoded.tasks.single().assignedWorkerId)
        assertEquals(null, decoded.tasks.single().assignedReviewerId)
        assertEquals(null, decoded.tasks.single().taskId)
    }

    @Test fun acceptsAValidPlanWithDependencies() {
        assertNull(ProjectPlanPolicy.validate(
            plan(task("design"), task("build", listOf("design")), task("verify", listOf("build"), TaskCategory.TESTING))
        ))
    }

    @Test fun rejectsEmptyOrOversizedPlans() {
        assertTrue(ProjectPlanPolicy.validate(plan())!!.contains("between 1"))
        val tooMany = (1..(ProjectPlanPolicy.MAX_TASKS + 1)).map { task("task-$it") }
        assertTrue(ProjectPlanPolicy.validate(ProjectPlan(
            summary = "Too many tasks",
            tasks = tooMany
        ))!!.contains("between 1"))
    }

    @Test fun rejectsDuplicateTaskIdsAndInvalidDependencies() {
        assertTrue(ProjectPlanPolicy.validate(plan(task("same"), task("same")))!!.contains("unique"))
        assertTrue(ProjectPlanPolicy.validate(plan(task("a", listOf("missing"))))!!.contains("unknown"))
        assertTrue(ProjectPlanPolicy.validate(plan(task("a", listOf("a"))))!!.contains("itself"))
    }

    @Test fun rejectsDependencyCycles() {
        assertTrue(
            ProjectPlanPolicy.validate(
                plan(task("a", listOf("b")), task("b", listOf("a")))
            )!!.contains("cycle")
        )
    }

    @Test fun rejectsInvalidCategoriesAndReleaseTasks() {
        assertTrue(ProjectPlanPolicy.validate(plan(task(category = "unknown")))!!.contains("Unknown primary"))
        assertTrue(ProjectPlanPolicy.validate(plan(task(category = TaskCategory.DEPLOYMENT_RELEASE)))!!.contains("Deployment/release"))
    }

    @Test fun rejectsBadLimitsAndBlankAcceptanceChecks() {
        assertTrue(ProjectPlanPolicy.validate(plan(task().copy(title = " ")))!!.contains("title"))
        assertTrue(ProjectPlanPolicy.validate(plan(task().copy(brief = "")))!!.contains("brief"))
        assertTrue(ProjectPlanPolicy.validate(plan(task().copy(doneWhen = "")))!!.contains("acceptance check"))
        assertTrue(ProjectPlanPolicy.validate(plan(task().copy(requiredCapabilities = List(21) { "cap-$it" })))!!.contains("required capabilities"))
    }

    @Test fun anApprovedPlanCannotBeEdited() {
        val acceptedPlan = plan(
            task("one").copy(
                assignedWorkerId = "worker-a",
                assignmentSource = "automatic",
                assignmentReason = "Selected from the eligible project roster.",
                taskId = ProjectPlanPolicy.stableTaskId("run-accepted", "one")
            )
        )
        val existing = ProjectRun(
            id = "run-accepted",
            objective = "Build feature",
            planningModel = ProjectModelSnapshot("boss", "CLAUDE", "claude-model"),
            workers = listOf(
                ProjectModelSnapshot("worker-a", "CODEX", "codex-model"),
                ProjectModelSnapshot("worker-b", "DSH", "dsh-model")
            ),
            status = ProjectRunStatus.RUNNING,
            plan = acceptedPlan,
            planAcceptedAt = 10L
        )
        val edited = existing.copy(
            plan = acceptedPlan.copy(summary = "A different plan"),
            updatedAt = existing.updatedAt + 1
        )
        assertTrue(ProjectRunPolicy.validateUpdate(existing, edited)!!.contains("approved project plan is immutable"))
    }

    @Test fun projectCannotBeCompletedWithoutFinalPlanningModelAcceptance() {
        val acceptedTask = task("one").copy(
            assignedWorkerId = "worker-a",
            assignmentSource = "automatic",
            assignmentReason = "Selected from the eligible project roster.",
            taskId = ProjectPlanPolicy.stableTaskId("run-no-final-pass", "one")
        )
        val run = ProjectRun(
            id = "run-no-final-pass",
            objective = "Build feature",
            planningModel = ProjectModelSnapshot("boss", "CLAUDE", "claude-model"),
            workers = listOf(
                ProjectModelSnapshot("worker-a", "CODEX", "codex-model"),
                ProjectModelSnapshot("worker-b", "DSH", "dsh-model")
            ),
            status = ProjectRunStatus.COMPLETED,
            plan = plan(acceptedTask),
            planAcceptedAt = 10L,
            finalAcceptanceSummary = "Everything looks ready.",
            finalAcceptanceVerdict = "ISSUES"
        )
        assertTrue(ProjectRunPolicy.validateRun(run)!!.contains("final PASS decision"))
    }

    @Test fun approvedPlanAssignmentsMustStayInsideTheCapturedWorkerRoster() {
        val invalidPlan = plan(task("one").copy(assignedWorkerId = "someone-else"))
        val run = ProjectRun(
            id = "run-assignment",
            objective = "Build feature",
            planningModel = ProjectModelSnapshot("boss", "CLAUDE", "claude-model"),
            workers = listOf(
                ProjectModelSnapshot("worker-a", "CODEX", "codex-model"),
                ProjectModelSnapshot("worker-b", "DSH", "dsh-model")
            ),
            plan = invalidPlan
        )
        assertTrue(ProjectRunPolicy.validateRun(run)!!.contains("outside the project's immutable worker roster"))
    }

    @Test fun acceptedPlanRequiresAppGeneratedTaskIdsAndRecordedAssignments() {
        val incomplete = ProjectRun(
            id = "run-incomplete",
            objective = "Build feature",
            planningModel = ProjectModelSnapshot("boss", "CLAUDE", "claude-model"),
            workers = listOf(
                ProjectModelSnapshot("worker-a", "CODEX", "codex-model"),
                ProjectModelSnapshot("worker-b", "DSH", "dsh-model")
            ),
            status = ProjectRunStatus.RUNNING,
            plan = plan(task("one").copy(
                assignedWorkerId = "worker-a",
                assignmentSource = "automatic",
                assignmentReason = "Selected from the eligible project roster."
            )),
            planAcceptedAt = 10L
        )
        assertTrue(ProjectRunPolicy.validateRun(incomplete)!!.contains("complete worker routing and materialization snapshot"))
    }

    @Test fun acceptedReviewTasksRequireAnIndependentPersistedReviewer() {
        val routed = task("review").copy(
            requiresReview = true,
            assignedWorkerId = "worker-a",
            assignedReviewerId = "worker-b",
            assignmentSource = "automatic",
            assignmentReason = "Selected from the eligible project roster.",
            taskId = ProjectPlanPolicy.stableTaskId("run-review", "review")
        )
        val run = ProjectRun(
            id = "run-review",
            objective = "Build feature",
            planningModel = ProjectModelSnapshot("boss", "CLAUDE", "claude-model"),
            workers = listOf(
                ProjectModelSnapshot("worker-a", "CODEX", "codex-model"),
                ProjectModelSnapshot("worker-b", "DSH", "dsh-model")
            ),
            status = ProjectRunStatus.RUNNING,
            plan = plan(routed),
            planAcceptedAt = 10L
        )
        assertNull(ProjectRunPolicy.validateRun(run))
        assertTrue(
            ProjectRunPolicy.validateRun(run.copy(plan = plan(routed.copy(assignedReviewerId = null))))
                .orEmpty().contains("independent reviewer")
        )
        assertTrue(
            ProjectRunPolicy.validateRun(run.copy(plan = plan(routed.copy(assignedReviewerId = "worker-a"))))
                .orEmpty().contains("distinct member")
        )
    }

    @Test fun stableTaskIdsAreDeterministicAndRunScoped() {
        val first = ProjectPlanPolicy.stableTaskId("run-a", "task-1")
        assertEquals(first, ProjectPlanPolicy.stableTaskId("run-a", "task-1"))
        assertTrue(first != ProjectPlanPolicy.stableTaskId("run-b", "task-1"))
    }

    @Test fun generalistWorkerCanTakeADeclaredCustomCategory() {
        val decision = ProjectRunPolicy.assign(
            ProjectRun(
                id = "run-custom",
                objective = "Do a custom task",
                planningModel = ProjectModelSnapshot("boss", "CLAUDE", "claude-model"),
                workers = listOf(
                    ProjectModelSnapshot("worker-a", "CODEX", "codex-model", capabilities = listOf("custom:*")),
                    ProjectModelSnapshot("worker-b", "DSH", "dsh-model", capabilities = emptyList())
                )
            ),
            AssignmentRequest(
                primaryCategory = TaskCategory.CUSTOM,
                customCategoryName = "Special Tooling"
            ),
            listOf(
                WorkerCandidate("worker-a", capabilities = setOf("custom:*")),
                WorkerCandidate("worker-b", capabilities = emptySet())
            )
        ) as AssignmentDecision.Assigned
        assertEquals("worker-a", decision.workerId)
    }
}
