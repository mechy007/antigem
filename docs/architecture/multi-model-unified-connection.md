# Multi-model unified connection plan

Status: design plan. This document does not claim that the unified gateway is implemented.

## Goal

Give AntiGem one consistent way to discover, connect to, route requests across, and collaborate with multiple AI models while preserving each provider's official authentication, session, quota, and policy boundaries.

"One connection" means one AntiGem orchestration surface and one normalized request/event contract. It does **not** mean one credential, one provider account, one endpoint that all vendors support, or a way to reuse consumer-app subscriptions as API access.

## Existing implementation to preserve

The current app already has separate provider integrations and session lifecycles:

- Claude Code: `ClaudeChatBackend`, `ClaudeBridgeClient`, account/config/status support.
- Codex: `CodexChatBackend`, `CodexBridgeClient`, app-server protocol and provider selection.
- OpenCode: `OpenCodeChatBackend`, `OpenCodeBridgeClient`, shared server/session lifecycle and auth support.
- DeepSeek Harness: `DshChatBackend`, `DshBridgeClient`, settings and transcript support.
- Antigravity: `AgyChatBackend` and the Go bridge/hub.
- Teams already has `EngineRunner`, `EngineSession`, `TurnRunner`, `TeamTurns`, member/session persistence and usage records.

The normal chat backends are screen-oriented; Teams uses a separate session adapter path. The unified layer must converge their contracts without forcing every provider into the same native session protocol or breaking the existing user-facing chats.

## Target architecture

```
User / Project / Workflow
          |
Unified AI Gateway (single AntiGem API)
          |
Task & Model Router ---- Capability / Model Registry
          |
Connection Manager ---- Provider Auth Vault references
          |
Normalized Provider Adapter contract
   |       |       |       |       |
 Claude   Codex  OpenCode  DSH  Antigravity
          |
Streaming event normalizer + cancellation
          |
Shared context / token intelligence / usage ledger
          |
Teams collaboration, review, evidence and decision engine
```

### 1. Unified gateway

Expose one internal interface to app features and agent teams:

- `listConnections()`, `connectionStatus(provider)`, `listModels(connection)`
- `capabilities(model)`, `health(connection)`, `quotaSnapshot(connection)`
- `startSession(request)`, `sendTurn(session, request)`, `cancel(requestId)`
- `getUsage(requestId)`, `closeSession(session)`

The gateway owns routing, budgets, context assembly, correlation IDs, cancellation, telemetry and error normalization. It does not own provider passwords or invent provider endpoints.

### 2. Provider adapter contract

Each adapter declares:

- Provider and connection identity; authentication mechanism type (never the secret).
- Supported model IDs and verified capability metadata.
- Whether it supports native sessions, stateless requests, streaming, tool calls, structured output, usage reporting and cancellation.
- Request translation and response/event translation.
- Provider-reported usage and quota observations, with provenance and observation time.
- Retry classification, idempotency support, concurrency limits and known unsupported features.

Adapters keep native session IDs and protocol details private. The gateway stores opaque handles and never assumes session IDs are interchangeable across providers.

### 3. Connection and authentication model

A connection is a reference to a provider-specific, user-authorized account or local process:

- Keep existing CLI login, OAuth, API-key and local bridge flows where each provider officially supports them.
- Secrets stay in the existing secure storage path; the registry stores only a secret reference and non-sensitive metadata.
- Never scrape, automate, or extract tokens from consumer AI apps.
- Never infer API access from a paid consumer plan.
- No provider fallback may create paid usage unless the user explicitly configured and authorized it.
- Connection health, sign-in state, quota state and model availability are separate states.

### 4. Model registry and routing

Use a capability-based registry rather than hardcoded provider preferences. Each model entry records provider/model IDs, context-window limits and their source, input/output modalities, tool support, streaming, structured output, latency observations, and whether a field is verified, estimated or unknown.

The router considers task requirements, user policy, provider availability, quota snapshots, context-window capacity, token budgets, estimated latency and cost. It must explain why a model was selected and must not silently route to a paid or unapproved connection.

### 5. One normalized event stream

Normalize provider output into events such as:

- `RequestAccepted`, `Queued`, `Started`
- `TextDelta`, `ReasoningStatus` (only when provider exposes it and policy permits), `ToolCallProposed`, `ToolCallResult`
- `UsageObserved`, `QuotaObserved`
- `Completed`, `Failed`, `Cancelled`, `NeedsUserAction`

Every event carries request ID, connection ID, provider/model, session/task/agent IDs, timestamp and provenance. Do not fabricate missing usage or reasoning events. Keep raw provider payloads only where needed and redact credentials and sensitive headers.

### 6. Shared context and token intelligence

Before each provider request:

1. Build a task-specific context package from project files, selected history, task dependencies and relevant agent notes.
2. Deduplicate shared material and preserve source references.
3. Keep exact instructions, security policy, user constraints and required source text intact; summaries cannot replace them.
4. Estimate input/output use and reserve all applicable hierarchical budgets atomically.
5. Apply model context-window and observed provider-limit checks independently.
6. Pause safely when the request exceeds a known limit or when a configured unknown-limit policy requires pausing.

After the request, settle reservations with provider-reported usage where available; otherwise record a clearly labelled local estimate or unknown usage. Never label estimates as provider measurements.

### 7. Multi-model collaboration

Teams remains the collaboration surface. The gateway supplies model-independent task execution:

1. Assign independent first-pass analysis to distinct available models where useful.
2. Keep initial analysis independent until the first-pass stage is complete.
3. Exchange compact, source-linked artifacts rather than copying entire transcripts.
4. Assign peer review based on capability and independence.
5. Run bounded debate only for material disagreements; require evidence or a reproducible test for claims.
6. Record decisions, dissent, confidence and unresolved questions.
7. Execute approved work and request independent verification.
8. If only one connection is available, continue as a single-agent task and clearly disclose that independent multi-model review did not occur.

No agent may approve its own high-risk execution solely by asserting confidence.

## Proposed module boundaries

Kotlin application boundary (initial integration):
- `UnifiedAiGateway`
- `ProviderConnectionRegistry`
- `ProviderAdapter`
- `ProviderSessionHandle`
- `NormalizedAiEvent`
- `ModelCapabilityRegistry`
- `RequestPolicyMiddleware`

Rust portable core:
- model capability and routing policy
- task/context package metadata and deduplication
- token reservations, usage accounting and quota evaluation
- collaboration protocol, evidence records and decision ledger

Provider-specific adapters remain in the existing Kotlin/Go integrations initially. Migrate individual adapters only after parity tests prove the replacement preserves their current features.

## Persistence additions (migration design)

Add normalized tables rather than overloading the current member/session rows:

- `provider_connections`: stable connection ID, provider, auth kind, secret reference, status, created/updated timestamps.
- `provider_models`: provider/model identity, capability JSON, context-window metadata and provenance.
- `provider_requests`: request ID, connection/model, task/agent/session IDs, state, timestamps, idempotency key.
- `provider_usage_events`: input/output/cache/reasoning tokens, source, raw-versus-estimated marker, cost only when supplied or safely calculated.
- `provider_quota_snapshots`: metric, time window, remaining/limit/reset, source and observed timestamp.
- `agent_artifacts` and `decision_records`: cross-agent artifacts, citations, review outcomes, disagreement and final decision rationale.

Use additive migrations, preserve existing `usage` records, and provide a compatibility reader during rollout. Do not duplicate provider secrets in SQLite.

## Delivery sequence and acceptance criteria

### Phase A — Inventory and contract
- Map every existing provider start/send/stream/cancel/usage/auth path.
- Record parity tests for current user-facing chat and Teams sessions.
- Define normalized request, event, error and capability schemas.

Exit: no existing provider feature is removed or silently routed through a new protocol.

### Phase B — Gateway and connection registry
- Introduce the gateway facade and typed provider adapter contract.
- Wrap existing provider integrations without rewriting their internals.
- Expose unified connection status and model availability.

Exit: all currently supported providers can be selected through the same internal gateway, with their native authentication intact.

### Phase C — Middleware and accounting
- Add request IDs, cancellation, timeout handling, budget reservation/settlement and usage provenance.
- Connect the existing Rust token budget engine through the Android bridge.
- Persist requests and usage in additive SQLite migrations.

Exit: every AI request is accounted for or explicitly marked unknown; budget exhaustion prevents new work safely.

### Phase D — Teams collaboration
- Route Teams member turns through the gateway.
- Add independent analysis, artifact exchange, peer review, bounded debate and decision records.
- Preserve per-member locks, native session continuity, task dependencies and recovery.

Exit: two distinct provider/model connections can collaborate on one task and the system can prove which models actually participated.

### Phase E — Resilience and portability
- Test provider disconnects, auth expiry, quota exhaustion, model removal, partial streams, cancellation, app process death and network loss.
- Keep local projects and non-GitHub workflows working.
- Add desktop/remote gateway transports only after the local Android contract stabilizes.

Exit: failures are visible, resumable where safe, and never produce a false completion claim.

## Non-negotiable safeguards

- No consumer-app UI scraping or token extraction.
- No hidden paid fallback, auto-upgrade, or unapproved API spend.
- No assumption that provider quotas or context windows are interchangeable.
- No fabricated model identity, usage, citations or multi-agent independence.
- No loss of existing provider features during migration.
- No merge to `standalone`; changes go through reviewed PRs to `antigem-next`.
