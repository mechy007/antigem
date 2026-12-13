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
