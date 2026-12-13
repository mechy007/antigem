package ai.antigem.data.teams.project

import ai.antigem.domain.model.AgentKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlanningProviderPolicyTest {
    @Test fun onlyProvidersWithPerSessionExecutionIsolationAreAllowed() {
        assertTrue(PlanningProviderPolicy.supports(AgentKind.CLAUDE))
        assertTrue(PlanningProviderPolicy.supports(AgentKind.OPENCODE))
        assertTrue(!PlanningProviderPolicy.supports(AgentKind.CODEX))
        assertTrue(!PlanningProviderPolicy.supports(AgentKind.AGY))
        assertTrue(!PlanningProviderPolicy.supports(AgentKind.DSH))
        assertTrue(!PlanningProviderPolicy.supports(AgentKind.LOCAL))
    }

    @Test fun unsupportedProvidersReturnActionableReasons() {
        assertNull(PlanningProviderPolicy.validate(AgentKind.CLAUDE.name))
        assertNull(PlanningProviderPolicy.validate(AgentKind.OPENCODE.name))
        assertTrue(PlanningProviderPolicy.validate(AgentKind.CODEX.name)!!.contains("no-execution-tools"))
        assertTrue(PlanningProviderPolicy.validate(AgentKind.AGY.name)!!.contains("shared/global"))
        assertTrue(PlanningProviderPolicy.validate(AgentKind.DSH.name)!!.contains("shared/global"))
        assertTrue(PlanningProviderPolicy.validate(AgentKind.LOCAL.name)!!.contains("On-device"))
        assertTrue(PlanningProviderPolicy.validate("NOT_A_PROVIDER")!!.contains("unknown"))
    }

    @Test fun projectRunRejectsAProviderWithoutAnIsolatedPlanningSession() {
        val run = ProjectRun(
            id = "run-policy",
            objective = "Plan a tested project",
            planningModel = ProjectModelSnapshot("boss", AgentKind.CODEX.name, "codex-model"),
            workers = listOf(
                ProjectModelSnapshot("worker-a", AgentKind.DSH.name, "dsh-model"),
                ProjectModelSnapshot("worker-b", AgentKind.AGY.name, "agy-model")
            )
        )
        val reason = ProjectRunPolicy.validateRun(run)
        assertTrue(reason?.contains("Codex") == true)
    }
}
