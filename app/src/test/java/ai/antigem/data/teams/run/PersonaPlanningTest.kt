package ai.antigem.data.teams.run

import ai.antigem.data.teams.Member
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PersonaPlanningTest {
    @Test fun planningPersonaExposesReadOnlyToolsButNeverTeamTools() {
        val member = Member(id = "planner", name = "Planner", agent = "CLAUDE")
        val persona = Persona.build(
            Persona.Input(
                member = member,
                soul = "",
                self = "",
                people = "",
                memory = "",
                you = "",
                teams = emptyList(),
                teamNotes = emptyMap(),
                roster = listOf(member),
                hasTools = false,
                hasReadOnlyTools = true,
                meToken = null
            )
        )

        assertTrue(persona.contains(PlanningMarker))
        assertTrue(persona.contains("read-only"))
        assertTrue(persona.contains("do not edit or write files"))
        assertFalse(persona.contains("Your team tools (MCP server"))
        assertFalse(persona.contains("team_task"))
        assertFalse(persona.contains("team_message"))
        assertFalse(persona.contains("Pass me="))
    }

    @Test fun projectPeerReviewerGetsReadOnlyReviewRoleWithoutTeamTools() {
        val member = Member(id = "reviewer", name = "Reviewer", agent = "CLAUDE")
        val persona = Persona.build(
            Persona.Input(
                member = member,
                soul = "",
                self = "",
                people = "",
                memory = "",
                you = "",
                teams = emptyList(),
                teamNotes = emptyMap(),
                roster = listOf(member),
                hasTools = false,
                hasReadOnlyTools = true,
                readOnlyRole = "review",
                meToken = null
            )
        )

        assertTrue(persona.contains(PlanningMarker))
        assertTrue(persona.contains("Independent peer-review role"))
        assertTrue(persona.contains("Return PASS only when the criteria are met"))
        assertFalse(persona.contains("You are the single Planning Model boss"))
        assertFalse(persona.contains("Your team tools (MCP server"))
        assertFalse(persona.contains("team_task"))
        assertFalse(persona.contains("team_message"))
        assertFalse(persona.contains("Pass me="))
    }

    @Test fun normalMemberPersonaDoesNotAccidentallyGetPlanningCharter() {
        val member = Member(id = "worker", name = "Worker", agent = "CLAUDE")
        val persona = Persona.build(
            Persona.Input(
                member = member,
                soul = "",
                self = "",
                people = "",
                memory = "",
                you = "",
                teams = emptyList(),
                teamNotes = emptyMap(),
                roster = listOf(member),
                hasTools = true
            )
        )
        assertFalse(persona.contains(PlanningMarker))
        assertTrue(persona.contains("Your team tools (MCP server"))
    }

    private companion object {
        const val PlanningMarker = "## Read-only capabilities"
    }
}
