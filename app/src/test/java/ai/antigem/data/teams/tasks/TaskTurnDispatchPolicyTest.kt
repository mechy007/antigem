package ai.antigem.data.teams.tasks

import ai.antigem.data.teams.TaskStatus
import ai.antigem.data.teams.project.AssignmentMode
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskTurnDispatchPolicyTest {
    @Test
    fun staleOwnerTurnRequestsRedispatchOnlyForAnUnsettledTodoTask() {
        assertTrue(TaskTurns.shouldRedispatch(TaskStatus.TODO, settled = false))
        assertFalse(TaskTurns.shouldRedispatch(TaskStatus.DOING, settled = false))
        assertFalse(TaskTurns.shouldRedispatch(TaskStatus.REVIEW, settled = false))
        assertFalse(TaskTurns.shouldRedispatch(TaskStatus.DONE, settled = false))
        assertFalse(TaskTurns.shouldRedispatch(TaskStatus.TODO, settled = true))
    }

    @Test
    fun assignmentRevisionRejectsStaleOwnersIncludingAtoBtoA() {
        assertTrue(TaskTurns.ownsCurrentClaim("worker-a", 1L, "worker-a", 1L, settled = false))
        assertFalse(TaskTurns.ownsCurrentClaim("worker-a", 1L, "worker-b", 2L, settled = false))
        // The owner is A again, but the revision changed twice; the old A turn is stale.
        assertFalse(TaskTurns.ownsCurrentClaim("worker-a", 1L, "worker-a", 3L, settled = false))
        assertFalse(TaskTurns.ownsCurrentClaim("worker-a", 1L, "worker-a", 1L, settled = true))
    }

    @Test
    fun assignmentRevisionAlwaysAdvancesEvenWithinTheSameMillisecond() {
        assertTrue(TaskEngine.nextAssignmentRevision(null, 100L) == 100L)
        assertTrue(TaskEngine.nextAssignmentRevision(100L, 100L) == 101L)
        assertTrue(TaskEngine.nextAssignmentRevision(101L, 99L) == 102L)
    }

    @Test
    fun manualPendingPlaceholderCanOnlyBeConfirmedByUserForSameOwner() {
        assertTrue(
            TaskEngine.isManualPlaceholderConfirmation(
                AssignmentMode.MANUAL, "manual_pending_user", "user", "worker-a", "worker-a"
            )
        )
        assertFalse(
            TaskEngine.isManualPlaceholderConfirmation(
                AssignmentMode.MANUAL, "manual_pending_user", "worker-a", "worker-a", "worker-a"
            )
        )
        assertFalse(
            TaskEngine.isManualPlaceholderConfirmation(
                AssignmentMode.MANUAL, "manual_pending_user", "user", "worker-a", "worker-b"
            )
        )
        assertFalse(
            TaskEngine.isManualPlaceholderConfirmation(
                AssignmentMode.HYBRID, "manual_pending_user", "user", "worker-a", "worker-a"
            )
        )
    }
}
