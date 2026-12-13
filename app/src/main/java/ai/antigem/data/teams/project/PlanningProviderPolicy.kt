package ai.antigem.data.teams.project

import ai.antigem.domain.model.AgentKind

/**
 * Providers that AntiGem can place in a genuinely execution-isolated Planning Model session.
 * Read-only file/search and web inspection are allowed; write, shell, task-dispatch, and team MCP tools are not.
 *
 * Keep this allowlist conservative. A provider may be added only when EngineRunner can
 * enforce the no-execution-tools boundary per session, without relying on prompt instructions.
 */
object PlanningProviderPolicy {
    const val READ_ONLY_PERSONA_MARKER = "## Planning Model read-only capabilities"

    private val isolatedProviders = setOf(
        AgentKind.CLAUDE,
        AgentKind.OPENCODE
    )

    fun supports(agent: AgentKind): Boolean = agent in isolatedProviders

    /** Null means the captured provider can be used as a Planning Model. */
    fun validate(agentId: String): String? {
        val agent = runCatching { AgentKind.valueOf(agentId) }.getOrNull()
            ?: return "The Planning Model provider '$agentId' is unknown; choose Claude or OpenCode."

        if (supports(agent)) return null

        return when (agent) {
            AgentKind.CODEX ->
                "Codex is not yet enabled as a Planning Model because AntiGem cannot currently enforce a per-session no-execution-tools boundary for it. Choose Claude or OpenCode."
            AgentKind.AGY ->
                "Antigravity uses a shared/global MCP integration that AntiGem cannot isolate for a Planning Model session yet. Choose Claude or OpenCode."
            AgentKind.DSH ->
                "DeepSeek Harness uses a shared/global MCP integration that AntiGem cannot isolate for a Planning Model session yet. Choose Claude or OpenCode."
            AgentKind.LOCAL ->
                "On-device models are not supported as Teams Planning Models. Choose Claude or OpenCode."
            AgentKind.CLAUDE, AgentKind.OPENCODE -> null
        }
    }
}
