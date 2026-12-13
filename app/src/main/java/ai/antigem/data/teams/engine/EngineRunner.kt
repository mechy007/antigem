package ai.antigem.data.teams.engine

import android.app.Application
import android.util.Log
import ai.antigem.data.agent.ChatSessionStore
import ai.antigem.data.agent.claude.ClaudeBridgeClient
import ai.antigem.data.agent.claude.ClaudeChatBackend
import ai.antigem.data.agent.claude.CrewSpawnFrame
import ai.antigem.data.agent.codex.CodexBridgeClient
import ai.antigem.data.agent.codex.CodexChatBackend
import ai.antigem.data.agent.codex.CodexState
import ai.antigem.data.agent.codex.codexProviderOf
import ai.antigem.data.agent.dsh.DshBridgeClient
import ai.antigem.data.agent.dsh.DshChatBackend
import ai.antigem.data.agent.dsh.DshMcpServer
import ai.antigem.data.agent.opencode.OpenCodeBridgeClient
import ai.antigem.data.agent.opencode.OpenCodeChatBackend
import ai.antigem.data.agent.opencode.OpenCodeState
import ai.antigem.data.remote.AgyHubClient
import ai.antigem.data.remote.AndroidLocalBridgeServer
import ai.antigem.data.remote.LocalServerAuth
import ai.antigem.data.teams.Access
import ai.antigem.domain.model.AgentKind
import ai.antigem.ui.chat.ChatViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Starts and re-attaches member sessions on every agent, each with the member's setup (docs/teams/02-runtime.md § Engine
 * adapters): persona, its own `team_mcp` identity, tool limits. Uses the agents' own chat backends without a screen, like
 * Jarvis' task chats, but never touches the user's defaults (choices are not remembered).
 */
class EngineRunner(private val app: Application, private val scope: CoroutineScope, private val vm: ChatViewModel) {

    /** Everything an agent needs to run a member's session. */
    data class Setup(
        /** Changes whenever anything below changes (the agent then gets the new persona). */
        val key: String,
        /** Our session id (`team_mcp` identity and OpenCode's agent name). */
        val sessionId: String,
        val persona: String,
        /** `<sessionId>.<mac>` for `/team/s/<token>` or the `me` argument. */
        val token: String,
        val access: String,
        val folder: String?,
        val model: String,
        val effort: String,
        val title: String,
        /** Explicit provider tool-policy role; never inferred from persona text. */
        val readOnlyRole: String? = null
    )

    private val hub by lazy { AgyHubClient() }

    private val baseUrl get() = "http://127.0.0.1:${AndroidLocalBridgeServer.DEFAULT_PORT}"
    private val deviceHeaders: Map<String, String>
        get() = LocalServerAuth.key(app).takeIf { it.isNotBlank() }?.let { mapOf("X-Device-Id" to it) }.orEmpty()

    // ------------------------------------------------------------------ start a new native chat

    /** Creates the member's native chat with [s] and returns it (nothing sent yet, except on AGY where the chat exists at once). */
    suspend fun start(agent: AgentKind, s: Setup, allowGlobal: Boolean): EngineSession = when (agent) {
        AgentKind.CLAUDE -> {
            val b = newClaude()
            b.startNewChat()
            delay(150)
            val id = b.currentConversation.value?.id ?: error("Could not create the Claude chat")
            s.folder?.let { b.setWorkspaceOfNewChat(it) }
            s.model.takeIf { it.isNotBlank() }?.let { b.selectModel(it) }
            s.effort.takeIf { it.isNotBlank() }?.let { b.setEffort(it) }
            // edits run, everything else asks and the team's broker decides by the member's level (09-safety.md)
            if (s.access != Access.TALK && s.access != Access.READ) b.setPermissionMode("acceptEdits")
            b.teamSetup = claudeSetup(s)
            ClaudeSession(b, id)
        }
        AgentKind.CODEX -> {
            val b = newCodex()
            if (b.state.value.isBlocking) b.refreshStatus()
            // signed out of ChatGPT: a custom provider's model ("@provider/model") still works, as in Codex chats
            val custom = codexProviderOf(s.model.ifBlank { vm.codexPrefs.model.value }).isNotEmpty()
            if (b.state.value.isBlocking && !(b.state.value == CodexState.SIGNED_OUT && custom)) { b.stop(); error("Codex is not available: ${b.state.value.label}") }
            b.teamSetup = codexSetup(s)
            val id = runCatching { b.createChatNow(s.folder, s.model.ifBlank { null }) }.getOrElse { b.stop(); throw it }
            s.effort.takeIf { it.isNotBlank() }?.let { b.selectEffort(it) }
            CodexSession(b, id)
        }
        AgentKind.OPENCODE -> {
            val b = newOpenCode()
            if (b.state.value.isBlocking) b.refreshStatus()
            if (b.state.value.isBlocking) { b.stop(); error("OpenCode is not available: ${b.state.value.label}") }
            applyOpenCodeAgent(s)
            b.teamAgent = openCodeAgentId(s.sessionId)
            b.startNewChat()
            delay(150)
            val id = b.currentConversation.value?.id ?: run { b.stop(); error("Could not create the OpenCode chat") }
            s.folder?.let { b.setWorkspaceOfNewChat(it) }
            s.model.takeIf { it.isNotBlank() }?.let { b.selectModel(it) }
            OpenCodeSession(b, id)
        }
        AgentKind.DSH -> {
            if (allowGlobal) ensureDshTools()
            val b = newDsh()
            if (b.state.value.isBlocking) b.refreshStatus()
            if (b.state.value.isBlocking) { b.stop(); error("DeepSeek Harness is not available: ${b.state.value.label}") }
            val id = runCatching { b.createChatNow(s.folder, s.model.ifBlank { null }) }.getOrElse { b.stop(); throw it }
            s.effort.takeIf { it.isNotBlank() }?.let { b.selectEffort(it) }
            DshSession(b, id)
        }
        AgentKind.AGY -> {
            if (allowGlobal) ensureAgyTools()
            val id = java.util.UUID.randomUUID().toString()
            val chosen = s.model.ifBlank { vm.agyBackend.selectedModelId.value }
            val enum = AgyHubClient.resolveModelEnum(chosen)
            val ws = s.folder ?: ai.antigem.data.local.LocalEnvironmentManager.getHomeDir(app).absolutePath
            hub.startCascade(id, enum, if (ws.startsWith("file://")) ws else "file://$ws").getOrThrow()
            vm.agyBackend.rememberChatModel(id, chosen)
            AgySession(vm, hub, id, enum)
        }
        AgentKind.LOCAL -> error("On-device chats can't be team members")
    }

    /** Listens to an existing member chat again (after an app restart) with the current [s]. */
    fun attach(agent: AgentKind, nativeId: String, s: Setup): EngineSession = when (agent) {
        AgentKind.CLAUDE -> newClaude().also { it.teamSetup = claudeSetup(s); it.selectConversation(nativeId) }.let { ClaudeSession(it, nativeId) }
        AgentKind.CODEX -> newCodex().also { it.teamSetup = codexSetup(s); it.selectConversation(nativeId) }.let { CodexSession(it, nativeId) }
        AgentKind.OPENCODE -> newOpenCode().also { it.teamAgent = openCodeAgentId(s.sessionId); it.selectConversation(nativeId) }.let { OpenCodeSession(it, nativeId) }
        AgentKind.DSH -> newDsh().also { it.selectConversation(nativeId) }.let { DshSession(it, nativeId) }
        AgentKind.AGY -> AgySession(vm, hub, nativeId, AgyHubClient.resolveModelEnum(s.model.ifBlank { vm.agyBackend.selectedModelId.value }))
        AgentKind.LOCAL -> error("On-device chats can't be team members")
    }

    /**
     * Starts a Planning Model session with a provider-enforced no-execution boundary.
     *
     * This intentionally does not call the normal member-session starter: the boss receives
     * neither a team MCP token nor worker tools. Unsupported providers fail closed.
     */
    suspend fun startPlanning(agent: AgentKind, setup: Setup): EngineSession {
        ai.antigem.data.teams.project.PlanningProviderPolicy.validate(agent.name)?.let { error(it) }
        require(setup.persona.contains(ai.antigem.data.teams.project.PlanningProviderPolicy.READ_ONLY_PERSONA_MARKER)) {
            "Build the Planning Model setup with TeamCore.planningSetupFor so it has no team tools and an explicit read-only persona."
        }
        require(setup.sessionId.isNotBlank()) { "A Planning Model session needs a stable session ID." }
        require(setup.model.isNotBlank()) { "A Planning Model session needs an explicit captured model ID." }
        val isolated = planningOnlySetup(setup)

        return when (agent) {
            AgentKind.CLAUDE -> {
                val backend = newClaude()
                try {
                    backend.teamSetup = claudePlanningSetup(isolated)
                    backend.startNewChat()
                    val id = backend.currentConversation.value?.id
                        ?: error("Could not create the isolated Claude Planning Model chat.")
                    isolated.folder?.let { backend.setWorkspaceOfNewChat(it) }
                    backend.selectModel(isolated.model)
                    backend.setEffort(isolated.effort.takeIf { it.isNotBlank() })
                    // startNewChat applies defaults and resets modeTouched; set plan mode afterwards.
                    backend.setPermissionMode("plan")
                    ClaudeSession(backend, id)
                } catch (failure: Throwable) {
                    runCatching { backend.stop() }
                    throw failure
                }
            }
            AgentKind.OPENCODE -> {
                val backend = newOpenCode()
                try {
                    awaitOpenCodeReady(backend)
                    applyOpenCodePlanningAgent(isolated)
                    backend.teamAgent = openCodePlanningAgentId(isolated.sessionId)
                    backend.startNewChat()
                    val id = backend.currentConversation.value?.id
                        ?: error("Could not create the isolated OpenCode Planning Model chat.")
                    isolated.folder?.let { backend.setWorkspaceOfNewChat(it) }
                    backend.selectModel(isolated.model)
                    backend.setVariant(isolated.effort.takeIf { it.isNotBlank() })
                    OpenCodeSession(backend, id)
                } catch (failure: Throwable) {
                    runCatching { backend.stop() }
                    throw failure
                }
            }
            else -> error("The selected provider does not have a verified Planning Model isolation adapter.")
        }
    }

    /** Start any provider-enforced, read-only project session (Planning Model or peer reviewer). */
    suspend fun startReadOnly(agent: AgentKind, setup: Setup): EngineSession = startPlanning(agent, setup)

    /** Reattach any provider-enforced, read-only project session. */
    suspend fun attachReadOnly(agent: AgentKind, nativeId: String, setup: Setup): EngineSession =
        attachPlanning(agent, nativeId, setup)

    /** Reattaches a persisted Planning Model chat while reapplying its read-only policy before any new turn. */
    suspend fun attachPlanning(agent: AgentKind, nativeId: String, setup: Setup): EngineSession {
        ai.antigem.data.teams.project.PlanningProviderPolicy.validate(agent.name)?.let { error(it) }
        require(setup.persona.contains(ai.antigem.data.teams.project.PlanningProviderPolicy.READ_ONLY_PERSONA_MARKER)) {
            "Build the Planning Model setup with TeamCore.planningSetupFor so it has no team tools and an explicit read-only persona."
        }
        require(nativeId.isNotBlank()) { "A persisted Planning Model chat ID is required." }
        require(setup.sessionId.isNotBlank()) { "A Planning Model session needs a stable session ID." }
        require(setup.model.isNotBlank()) { "A Planning Model session needs an explicit captured model ID." }
        val isolated = planningOnlySetup(setup)

        return when (agent) {
            AgentKind.CLAUDE -> {
                val backend = newClaude()
                try {
                    backend.teamSetup = claudePlanningSetup(isolated)
                    backend.selectConversation(nativeId)
                    val saved = withTimeoutOrNull(30_000L) {
                        backend.currentConversation.first { it != null && it.id == nativeId && it.modelId.isNotBlank() }
                    } ?: error("Saved Claude Planning Model metadata did not load within 30 seconds.")
                    check(saved.modelId == isolated.model) {
                        "Saved Claude Planning Model session is using '${saved.modelId}', not the captured model '${isolated.model}'. No substitution was made."
                    }
                    // Reapply after selectConversation: it resets permission mode and control-touch state.
                    backend.setEffort(isolated.effort.takeIf { it.isNotBlank() })
                    backend.setPermissionMode("plan")
                    ClaudeSession(backend, nativeId)
                } catch (failure: Throwable) {
                    runCatching { backend.stop() }
                    throw failure
                }
            }
            AgentKind.OPENCODE -> {
                val backend = newOpenCode()
                try {
                    awaitOpenCodeReady(backend)
                    applyOpenCodePlanningAgent(isolated)
                    backend.teamAgent = openCodePlanningAgentId(isolated.sessionId)
                    backend.selectConversation(nativeId)
                    val lookup = withTimeoutOrNull(30_000L) {
                        true to backend.nativeSessionMetadata(nativeId)
                    } ?: error("Timed out while verifying the saved OpenCode Planning Model session.")
                    val saved = lookup.second
                    if (saved == null) {
                        // The stored ID represented a local-only chat; no native session was ever created.
                        backend.startNewChat()
                        val replacementId = backend.currentConversation.value?.id
                            ?: error("Could not recreate the unsent OpenCode Planning Model chat.")
                        isolated.folder?.let { backend.setWorkspaceOfNewChat(it) }
                        backend.selectModel(isolated.model)
                        backend.setVariant(isolated.effort.takeIf { it.isNotBlank() })
                        OpenCodeSession(backend, replacementId)
                    } else {
                        check(saved.modelId == isolated.model) {
                            "Saved OpenCode Planning Model session is using '${saved.modelId}', not the captured model '${isolated.model}'. No substitution was made."
                        }
                        backend.selectModel(isolated.model)
                        backend.setVariant(isolated.effort.takeIf { it.isNotBlank() })
                        OpenCodeSession(backend, nativeId)
                    }
                } catch (failure: Throwable) {
                    runCatching { backend.stop() }
                    throw failure
                }
            }
            else -> error("The selected provider does not have a verified Planning Model isolation adapter.")
        }
    }

    private suspend fun awaitOpenCodeReady(backend: OpenCodeChatBackend) {
        if (backend.state.value == OpenCodeState.CHECKING) {
            withTimeoutOrNull(45_000L) { backend.state.first { it != OpenCodeState.CHECKING } }
                ?: error("OpenCode did not finish its readiness check within 45 seconds.")
        } else {
            backend.refreshStatus()
        }
        check(backend.state.value == OpenCodeState.READY) {
            "OpenCode is not ready for the isolated project session: ${backend.state.value.label}"
        }
    }

    /** Claude: read/search tools only, no MCP servers, strict MCP configuration, and no execution tools. */
    fun claudePlanningSetup(setup: Setup) = CrewSpawnFrame(
        key = setup.key + ":planning-only",
        append_system_prompt = setup.persona,
        mcp_servers = JsonObject(emptyMap()),
        strict_mcp = true,
        tools = listOf("Read", "Grep", "Glob"),
        allowed_tools = emptyList(),
        ask_tools = emptyList()
    )

    /** OpenCode: an independent hidden agent with read/search access only and no AntiGem MCP registration. */
    private suspend fun applyOpenCodePlanningAgent(setup: Setup) {
        val planningPermissions = buildJsonArray {
            add(rule("*", "deny"))
            listOf("read", "glob", "grep").forEach { add(rule(it, "allow")) }
        }
        val change = buildJsonObject {
            put("agents", buildJsonObject {
                put(openCodePlanningAgentId(setup.sessionId), buildJsonObject {
                    put("system", setup.persona)
                    put("mode", "primary")
                    put("hidden", true)
                    put("permissions", planningPermissions)
                })
            })
        }
        OpenCodeBridgeClient().crew(change).getOrThrow()
        delay(1500)
    }

    private fun planningOnlySetup(setup: Setup) = setup.copy(
        key = setup.key + ":planning-read-only",
        token = "",
        access = Access.READ,
        title = "Read-only · " + setup.title
    )

    /** Removes the isolated OpenCode agent when its project run is explicitly deleted. */
    suspend fun removePlanningOpenCodeAgent(sessionId: String) {
        OpenCodeBridgeClient().crew(buildJsonObject {
            put("agents", buildJsonObject { put(openCodePlanningAgentId(sessionId), JsonNull) })
        }).onFailure { Log.w(TAG, "remove OpenCode Planning Model agent: ${it.message}") }
    }

    // OpenCode's bridge accepts only agent IDs matching ^crew-[A-Za-z0-9_-]{1,64}$.
    private fun openCodePlanningAgentId(sessionId: String) = openCodeAgentId("plan-" + sessionId)

    /** Agents that only get the persona as a hidden block in the message (no system prompt of their own). */
    fun personaInMessage(agent: AgentKind) = agent == AgentKind.AGY || agent == AgentKind.DSH

    /** Agents whose `team_mcp` is one shared entry: calls carry `me`. */
    fun sharedTools(agent: AgentKind) = agent == AgentKind.AGY || agent == AgentKind.DSH

    // ------------------------------------------------------------------ per agent setup

    private fun newClaude() = ClaudeChatBackend(app, scope, ChatSessionStore(), vm.claudePrefs, ClaudeBridgeClient())

    private fun newCodex() = CodexChatBackend(app, scope, ChatSessionStore(), vm.codexPrefs, CodexBridgeClient(),
        rememberChoices = false, skipQuestions = true).also { it.start() }

    private fun newOpenCode() = OpenCodeChatBackend(app, scope, ChatSessionStore(), vm.openCodePrefs, OpenCodeBridgeClient(),
        rememberChoices = false,
        extraRules = listOf(buildJsonObject { put("action", "question"); put("resource", "*"); put("effect", "deny") })
    ).also { it.start() }

    private fun newDsh() = DshChatBackend(app, scope, ChatSessionStore(), vm.dshPrefs, DshBridgeClient(),
        rememberChoices = false, skipQuestions = true).also { it.start() }

    private fun headersJson() = JsonObject(deviceHeaders.mapValues { JsonPrimitive(it.value) })

    /** Claude: the bridge's CrewSpawn. Team tools never ask; Talk = no built-in tools; Read = read tools only. */
    fun claudeSetup(s: Setup) = CrewSpawnFrame(
        key = s.key,
        append_system_prompt = s.persona,
        mcp_servers = buildJsonObject {
            put(MCP_NAME, buildJsonObject {
                put("type", "http")
                put("url", "$baseUrl/team/s/${s.token}")
                put("headers", headersJson())
            })
        },
        strict_mcp = if (s.access == Access.TALK) true else null,
        tools = when (s.access) {
            Access.TALK -> emptyList()
            Access.READ -> listOf("Read", "Grep", "Glob", "WebSearch", "WebFetch", "TodoWrite")
            else -> null
        },
        allowed_tools = listOf("mcp__$MCP_NAME"),
        // outward commands ask even in auto modes: the broker sends them to Needs you
        ask_tools = ai.antigem.data.teams.safety.Policy.CLAUDE_ASK_RULES
    )

    /** Codex: developer instructions + its own MCP server whose tools are approved without asking. */
    fun codexSetup(s: Setup) = CodexChatBackend.TeamThreadSetup(
        instructions = s.persona,
        config = buildJsonObject {
            put("mcp_servers", buildJsonObject {
                put(MCP_NAME, buildJsonObject {
                    put("url", "$baseUrl/team/s/${s.token}")
                    if (deviceHeaders.isNotEmpty()) put("http_headers", headersJson())
                    put("default_tools_approval_mode", "approve")
                })
            })
        }
    )

    /** OpenCode: a hidden agent per session (persona + rules); one shared `antigem_team` server denied to other chats. */
    private suspend fun applyOpenCodeAgent(s: Setup) {
        val rules = buildJsonArray {
            if (s.access == Access.TALK) add(rule("*", "deny"))
            if (s.access == Access.READ) {
                add(rule("*", "deny"))
                listOf("read", "glob", "grep", "webfetch", "websearch", "skill").forEach { add(rule(it, "allow")) }
            }
            add(rule("${OPENCODE_SERVER}_*", "allow"))
            // outward commands ask (last match wins): the broker sends them to Needs you
            ai.antigem.data.teams.safety.Policy.OPENCODE_ASK_PREFIXES.forEach { p ->
                add(buildJsonObject { put("action", "shell"); put("resource", "$p*"); put("effect", "ask") })
            }
        }
        val change = buildJsonObject {
            put("agents", buildJsonObject {
                put(openCodeAgentId(s.sessionId), buildJsonObject {
                    put("system", s.persona)
                    put("mode", "primary")
                    put("hidden", true)
                    put("permissions", rules)
                })
            })
            put("servers", buildJsonObject {
                put(OPENCODE_SERVER, buildJsonObject {
                    put("type", "remote")
                    put("url", "$baseUrl/team")
                    put("headers", headersJson())
                })
            })
            put("deny", JsonArray(listOf(JsonPrimitive("${OPENCODE_SERVER}_*"))))
        }
        OpenCodeBridgeClient().crew(change).getOrThrow()
        // the config reload reconnects the MCP servers: give OpenCode a moment before the first prompt
        delay(1500)
    }

    /** Removes a session's hidden OpenCode agent (the session was deleted). */
    suspend fun removeOpenCodeAgent(sessionId: String) {
        // Do not let TeamCore delete the member record until the bridge has durably removed
        // the hidden agent and confirmed that the running OpenCode server accepted the reload.
        OpenCodeBridgeClient().crew(
            buildJsonObject { put("agents", buildJsonObject { put(openCodeAgentId(sessionId), JsonNull) }) }
        ).getOrThrow()
    }

    private fun rule(action: String, effect: String) = buildJsonObject { put("action", action); put("resource", "*"); put("effect", effect) }

    /** Antigravity's global `antigem_team` MCP entry (only after the user allowed it). */
    private fun ensureAgyTools() {
        val spec = ai.antigem.domain.model.McpServerSpec(serverName = GLOBAL_NAME, serverUrl = "$baseUrl/team", headers = deviceHeaders)
        runCatching { vm.saveMcpServer(spec) }.onFailure { Log.w(TAG, "AGY team tools: ${it.message}") }
    }

    /** DeepSeek Harness' global `antigem_team` MCP entry (only after the user allowed it). */
    private suspend fun ensureDshTools() {
        val settings = vm.dshBackend.settings
        val cfg = settings.load() ?: return
        val wanted = DshMcpServer(name = GLOBAL_NAME, transport = "streamable-http", url = "$baseUrl/team", headers = deviceHeaders)
        if (cfg.mcp.any { it.name == GLOBAL_NAME && it.url == wanted.url && it.headers == wanted.headers && !it.disabled }) return
        settings.saveMcp(cfg.mcp.filter { it.name != GLOBAL_NAME } + wanted)
        delay(500)
    }

    companion object {
        private const val TAG = "TeamsEngine"
        /** Server name in a member's own MCP config (Claude, Codex): tools show as mcp__team__team_info etc. */
        const val MCP_NAME = "team"
        /** OpenCode's shared server: tool ids antigem_team_team_info etc. */
        const val OPENCODE_SERVER = "antigem_team"
        /** Antigravity's and DeepSeek Harness' global entry. */
        const val GLOBAL_NAME = "antigem_team"

        fun openCodeAgentId(sessionId: String) = "crew-" + sessionId.filter { it.isLetterOrDigit() || it == '-' || it == '_' }.take(60)
    }
}
