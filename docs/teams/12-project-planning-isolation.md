# Project Planning Model isolation

The Planning Model is the single boss for a project run. It proposes and evaluates plans; it does not execute worker tasks. Worker task creation and execution are owned by AntiGem's project coordinator, not by unrestricted provider tools.

## Provider allowlist

Only providers with a verified per-session no-execution-tools control are currently accepted as the Planning Model:

- **Claude**: the Planning Model session is started with an local read/search tool allowlist, an empty MCP server map, strict MCP configuration, and only the local `Read`, `Grep`, and `Glob` tools, and Claude's `plan` permission mode. The bridge translates this into `--tools "Read,Grep,Glob"` and `--strict-mcp-config`. No `team` MCP endpoint or token is attached.
- **OpenCode**: the Planning Model gets a dedicated hidden `crew-plan-…` agent with a wildcard deny-all permission rule followed only by `read`, `glob`, and `grep` allow rules. The planning agent does not register AntiGem's shared MCP server.

The following providers are intentionally rejected for the boss role until an equivalent per-session boundary is verified:

- **Codex**: its current team thread setup does not prove native execution tools can be removed for a single session.
- **Antigravity** and **DeepSeek Harness**: their existing AntiGem team MCP integration is shared/global rather than session-isolated.
- **On-device**: it is not currently a supported Teams member backend.

These providers remain available as Working Models where the normal worker execution path supports them.

## Safety invariants

1. A Planning Model session is created only through `EngineRunner.startPlanning` or reattached through `attachPlanning`.
2. Both entry points validate the provider allowlist and require a captured model ID.
3. Planning setup clears the team token, uses `Access.READ`, advertises no team tools in its persona, and sets a read-only Planning Model charter; no worker task/message/note/later tools, shell, write, or edit tools are connected.
4. Unsupported providers fail closed. They are not redirected to a normal member session.
5. The OpenCode planning agent ID must remain in the bridge's `crew-[A-Za-z0-9_-]{1,64}` namespace.
6. A prompt instruction is not considered a security boundary. The provider's actual session/tool configuration is the boundary.

## Deliberate scope limit

This work establishes the provider session boundary and provider eligibility. It does **not** start autonomous planning, dispatch workers, approve execution, or mark a project run complete. Those actions require the separate project coordinator, validated plan format, evidence ingestion, and user approval gates.
