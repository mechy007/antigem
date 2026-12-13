package ai.antigem.data.teams.project

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class ProjectRunPolicyTest {
    private fun run(
        workers: List<String> = listOf("worker-a", "worker-b"),
        mode: String = AssignmentMode.AUTOMATIC,
        priority: String = AssignmentPriority.BALANCED
    ) = ProjectRun(
        id = "run-1",
        objective = "Build a tested Android feature",
        acceptanceCriteria = listOf("Unit tests pass", "Build succeeds"),
        planningModel = ProjectModelSnapshot("boss", "CLAUDE", "claude-opus"),
        workers = workers.map { ProjectModelSnapshot(it, "CODEX", "gpt-codex") },
        assignmentMode = mode,
        priority = priority
    )

    private fun candidate(
        id: String,
        speed: Int = 50,
        quality: Int = 50,
        workload: Int = 0,
        healthy: Boolean = true,
        available: Boolean = true,
        quota: Boolean = true,
        paused: Boolean = false,
        allowed: Boolean = true,
        capabilities: Set<String> = setOf(TaskCategory.CODING),
        targets: Set<String> = setOf("android")
    ) = WorkerCandidate(
        memberId = id,
        capabilities = capabilities,
        executionTargets = targets,
        healthy = healthy,
        available = available,
        paused = paused,
        quotaAvailable = quota,
        permissionAllowed = allowed,
        workload = workload,
        speedScore = speed,
        qualityScore = quality
    )

    private fun completedRun(): ProjectRun {
        val planTask = ProjectPlanTask(
            id = "task-1",
            title = "Implement bounded feature",
            brief = "Implement and validate the feature.",
            doneWhen = "The targeted tests pass.",
            primaryCategory = TaskCategory.CODING,
            assignedWorkerId = "worker-a",
            assignmentSource = "automatic",
            assignmentReason = "Selected from the eligible project roster.",
            taskId = ProjectPlanPolicy.stableTaskId("run-1", "task-1")
        )
        return run().copy(
            status = ProjectRunStatus.COMPLETED,
            plan = ProjectPlan(summary = "Complete the feature.", tasks = listOf(planTask)),
            planAcceptedAt = 1L,
            completedAt = 2L,
            finalAcceptanceSummary = "All acceptance criteria passed.",
            finalAcceptanceVerdict = "PASS"
        )
    }

    @Test fun projectRunRejectsLocalOrUnknownPlanningAndWorkerAgents() {
        assertTrue(ProjectRunPolicy.validateRun(
            run().copy(planningModel = ProjectModelSnapshot("boss", "LOCAL"))
        ) != null)
        assertTrue(ProjectRunPolicy.validateRun(
            run().copy(workers = listOf(ProjectModelSnapshot("worker-a", "UNKNOWN"), ProjectModelSnapshot("worker-b", "CODEX")))
        ) != null)
    }

    @Test fun completedProjectRunIsImmutable() {
        val completed = completedRun()
        assertTrue(ProjectRunPolicy.validateUpdate(
            completed,
            completed.copy(objective = "A different objective", updatedAt = completed.updatedAt + 1)
        ) != null)
    }

    @Test fun terminalProjectRunsCannotBeReopened() {
        val completed = run().copy(status = ProjectRunStatus.COMPLETED)
        assertTrue(ProjectRunPolicy.validateUpdate(completed, completed.copy(status = ProjectRunStatus.RUNNING, updatedAt = completed.updatedAt + 1)) != null)
    }

    @Test fun projectRunUpdateCannotSilentlyChangeBossOrWorkers() {
        val original = run()
        assertEquals(null, ProjectRunPolicy.validateUpdate(original, original.copy(updatedAt = original.updatedAt + 1)))
        assertTrue(ProjectRunPolicy.validateUpdate(
            original,
            original.copy(workers = original.workers.reversed(), updatedAt = original.updatedAt + 1)
        ) != null)
        assertTrue(ProjectRunPolicy.validateUpdate(
            original,
            original.copy(planningModel = original.planningModel.copy(modelId = "another-model"), updatedAt = original.updatedAt + 1)
        ) != null)
        assertTrue(ProjectRunPolicy.validateUpdate(
            original,
            original.copy(updatedAt = original.updatedAt - 1)
        ) != null)
    }

    @Test fun terminalProjectRunsCannotReceiveAssignments() {
        val decision = ProjectRunPolicy.assign(
            completedRun(),
            AssignmentRequest(primaryCategory = TaskCategory.CODING),
            listOf(candidate("worker-a"), candidate("worker-b"))
        ) as AssignmentDecision.Blocked
        assertEquals("run_not_accepting_tasks", decision.code)
    }

    @Test fun duplicateCandidateSnapshotsAreRejected() {
        val decision = ProjectRunPolicy.assign(
            run(),
            AssignmentRequest(primaryCategory = TaskCategory.CODING),
            listOf(candidate("worker-a"), candidate("worker-a"))
        ) as AssignmentDecision.Invalid
        assertTrue(decision.reason.contains("duplicate"))
    }

    @Test fun taskCategoriesAreRequiredWorkerCapabilitiesEvenWithoutExtraCapabilityFilters() {
        val decision = ProjectRunPolicy.assign(
            run(),
            AssignmentRequest(primaryCategory = TaskCategory.CODING, secondaryCategories = listOf(TaskCategory.TESTING)),
            listOf(
                candidate("worker-a", capabilities = setOf(TaskCategory.CODING)),
                candidate("worker-b", capabilities = setOf(TaskCategory.CODING, TaskCategory.TESTING))
            )
        ) as AssignmentDecision.Assigned
        assertEquals("worker-b", decision.workerId)
    }

    @Test fun customTaskCategoryMapsToStableCustomCapabilitySlug() {
        val decision = ProjectRunPolicy.assign(
            run(),
            AssignmentRequest(primaryCategory = TaskCategory.CUSTOM, customCategoryName = "Game Tools"),
            listOf(
                candidate("worker-a", capabilities = setOf("custom:game-tools")),
                candidate("worker-b", capabilities = setOf("custom:art"))
            )
        ) as AssignmentDecision.Assigned
        assertEquals("worker-a", decision.workerId)
    }

    @Test fun projectRunSnapshotRoundTripsWithoutChangingTheRoster() {
        val original = run(mode = AssignmentMode.HYBRID, priority = AssignmentPriority.QUALITY)
        val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }
        val decoded = json.decodeFromString<ProjectRun>(json.encodeToString(ProjectRun.serializer(), original))
        assertEquals(original, decoded)
        assertEquals("boss", decoded.planningMemberId)
        assertEquals(listOf("worker-a", "worker-b"), decoded.workerMemberIds)
    }
    @Test fun runRequiresOneBossAndTwoToFourDistinctWorkers() {
        assertEquals(null, ProjectRunPolicy.validateRun(run()))
        assertTrue(ProjectRunPolicy.validateRun(run(workers = listOf("worker-a"))) != null)
        assertTrue(ProjectRunPolicy.validateRun(run(workers = listOf("worker-a", "worker-a"))) != null)
        assertTrue(ProjectRunPolicy.validateRun(run(workers = listOf("boss", "worker-a"))) != null)
        assertTrue(ProjectRunPolicy.validateRun(run(workers = listOf("a", "b", "c", "d", "e"))) != null)
    }

    @Test fun categoriesUseStableIdsAndValidateCustomNames() {
        assertEquals(null, ProjectRunPolicy.validateCategories(TaskCategory.CODING, listOf(TaskCategory.TESTING)))
        assertTrue(ProjectRunPolicy.validateCategories(TaskCategory.CODING, listOf(TaskCategory.CODING)) != null)
        assertTrue(ProjectRunPolicy.validateCategories("Code Writing", emptyList()) != null)
        assertTrue(ProjectRunPolicy.validateCategories(TaskCategory.CUSTOM, emptyList()) != null)
        assertEquals(null, ProjectRunPolicy.validateCategories(TaskCategory.CUSTOM, emptyList(), "Game tooling"))
        assertTrue(ProjectRunPolicy.validateCategories(TaskCategory.CUSTOM, emptyList(), "!!!") != null)
    }

    @Test fun automaticAssignmentNeverSelectsOutsideRunRoster() {
        val decision = ProjectRunPolicy.assign(
            run(),
            AssignmentRequest(primaryCategory = TaskCategory.CODING),
            listOf(candidate("worker-outside", speed = 100), candidate("worker-a", speed = 80))
        ) as AssignmentDecision.Assigned
        assertEquals("worker-a", decision.workerId)
        assertEquals("automatic", decision.source)
    }

    @Test fun automaticAssignmentUsesRequestedPriorityAndStableTieBreak() {
        val speedRun = run(priority = AssignmentPriority.SPEED)
        val speed = ProjectRunPolicy.assign(
            speedRun,
            AssignmentRequest(primaryCategory = TaskCategory.CODING),
            listOf(candidate("worker-a", speed = 95, quality = 40), candidate("worker-b", speed = 60, quality = 100))
        ) as AssignmentDecision.Assigned
        assertEquals("worker-a", speed.workerId)

        val quality = ProjectRunPolicy.assign(
            run(priority = AssignmentPriority.QUALITY),
            AssignmentRequest(primaryCategory = TaskCategory.CODING),
            listOf(candidate("worker-a", speed = 95, quality = 40), candidate("worker-b", speed = 60, quality = 100))
        ) as AssignmentDecision.Assigned
        assertEquals("worker-b", quality.workerId)
    }

    @Test fun manualModeRequiresAnExplicitRosterWorker() {
        val missing = ProjectRunPolicy.assign(
            run(mode = AssignmentMode.MANUAL),
            AssignmentRequest(primaryCategory = TaskCategory.CODING),
            listOf(candidate("worker-a"))
        ) as AssignmentDecision.Blocked
        assertEquals("manual_owner_required", missing.code)

        val outside = ProjectRunPolicy.assign(
            run(mode = AssignmentMode.MANUAL),
            AssignmentRequest(primaryCategory = TaskCategory.CODING, selectedWorkerId = "worker-outside"),
            listOf(candidate("worker-a"))
        ) as AssignmentDecision.Blocked
        assertEquals("worker_outside_roster", outside.code)
    }

    @Test fun manualWorkerDoesNotSilentlyFallback() {
        val blocked = ProjectRunPolicy.assign(
            run(mode = AssignmentMode.MANUAL),
            AssignmentRequest(primaryCategory = TaskCategory.CODING, selectedWorkerId = "worker-a"),
            listOf(candidate("worker-a", healthy = false), candidate("worker-b"))
        ) as AssignmentDecision.Blocked
        assertEquals("manual_worker_unavailable", blocked.code)
    }

    @Test fun manualFallbackRequiresExplicitPermission() {
        val blocked = ProjectRunPolicy.assign(
            run(mode = AssignmentMode.MANUAL),
            AssignmentRequest(primaryCategory = TaskCategory.CODING, selectedWorkerId = "worker-a"),
            listOf(candidate("worker-a", healthy = false), candidate("worker-b"))
        ) as AssignmentDecision.Blocked
        assertEquals("manual_worker_unavailable", blocked.code)

        val fallback = ProjectRunPolicy.assign(
            run(mode = AssignmentMode.MANUAL),
            AssignmentRequest(primaryCategory = TaskCategory.CODING, selectedWorkerId = "worker-a", fallbackAllowed = true),
            listOf(candidate("worker-a", healthy = false), candidate("worker-b"))
        ) as AssignmentDecision.Assigned
        assertEquals("worker-b", fallback.workerId)
        assertTrue(fallback.fallbackUsed)
        assertEquals("fallback", fallback.source)
    }

    @Test fun hybridLockIsPreservedWhenWorkerIsEligible() {
        val decision = ProjectRunPolicy.assign(
            run(mode = AssignmentMode.HYBRID),
            AssignmentRequest(primaryCategory = TaskCategory.CODING, lockedWorkerId = "worker-b"),
            listOf(candidate("worker-a", speed = 100), candidate("worker-b", speed = 10))
        ) as AssignmentDecision.Assigned
        assertEquals("worker-b", decision.workerId)
        assertEquals("hybrid_locked", decision.source)
    }

    @Test fun hybridLockBlocksWhenUnavailableUnlessFallbackIsAllowed() {
        val candidates = listOf(candidate("worker-a", healthy = false), candidate("worker-b"))
        val blocked = ProjectRunPolicy.assign(
            run(mode = AssignmentMode.HYBRID),
            AssignmentRequest(primaryCategory = TaskCategory.CODING, lockedWorkerId = "worker-a"),
            candidates
        ) as AssignmentDecision.Blocked
        assertEquals("locked_worker_unavailable", blocked.code)

        val fallback = ProjectRunPolicy.assign(
            run(mode = AssignmentMode.HYBRID),
            AssignmentRequest(primaryCategory = TaskCategory.CODING, lockedWorkerId = "worker-a", fallbackAllowed = true),
            candidates
        ) as AssignmentDecision.Assigned
        assertEquals("worker-b", fallback.workerId)
        assertTrue(fallback.fallbackUsed)
    }

    @Test fun automaticAssignmentChecksHealthQuotaPermissionsCapabilitiesAndTarget() {
        val candidates = listOf(
            candidate("worker-a", healthy = false),
            candidate("worker-b", quota = false),
            candidate("worker-c", allowed = false),
            candidate("worker-d", capabilities = emptySet())
        )
        val decision = ProjectRunPolicy.assign(
            run(workers = listOf("worker-a", "worker-b", "worker-c", "worker-d")),
            AssignmentRequest(primaryCategory = TaskCategory.CODING),
            candidates
        ) as AssignmentDecision.Blocked
        assertEquals("no_eligible_worker", decision.code)

        val targetBlocked = ProjectRunPolicy.assign(
            run(),
            AssignmentRequest(primaryCategory = TaskCategory.CODING, requiredTargets = setOf("android")),
            listOf(candidate("worker-a", targets = setOf("linux")), candidate("worker-b", targets = setOf("linux")))
        ) as AssignmentDecision.Blocked
        assertEquals("no_eligible_worker", targetBlocked.code)
    }

    @Test fun manualAndHybridFallbackFlagsAreNotAcceptedForAutomaticMode() {
        val decision = ProjectRunPolicy.assign(
            run(),
            AssignmentRequest(primaryCategory = TaskCategory.CODING, fallbackAllowed = true),
            listOf(candidate("worker-a"))
        ) as AssignmentDecision.Invalid
        assertTrue(decision.reason.contains("Fallback"))
    }
}
