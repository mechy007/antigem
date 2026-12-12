# AntiGem Next architecture

## High-level layers

1. **Experience layer:** touch-first Android workspace, editor, terminal, browser, project explorer, canvas, agent panels, cards, workflows and accessibility.
2. **Workspace layer:** projects, files, notes, canvas documents, artifacts, checkpoints, import/export and offline state.
3. **Collaboration layer:** agent registry, capability matching, task graph, messaging, independent analysis, peer review, debate, evidence registry and decision ledger.
4. **Token intelligence layer:** provider/model usage accounting, quota observations, task budgets, estimates, context selection, compression, routing and cache policy.
5. **Execution layer:** permission broker, action scheduler, process/runtime adapters, sandboxing, builds, tests, recovery and verification.
6. **Integration layer:** GitHub, AI providers, MCP, plugins, databases, remote computers and supported device services.
7. **Platform layer:** Android/Kotlin adapter, portable Rust core, Linux/desktop adapters and optional remote worker.
8. **Storage and observability layer:** SQLite/local files, structured events, audit log, usage ledger, encrypted secrets and diagnostics.

The layers communicate through versioned interfaces and domain events. UI code must not call providers or privileged execution paths directly.

## Multi-agent collaboration contract

An orchestrator decomposes the objective into a dependency graph and dynamically assigns agents by declared capabilities, provider availability, user policy and budget. A provider or model name is never treated as proof of a capability.

The normal workflow is:

1. Capture the objective, constraints, expected artifacts and success criteria.
2. Decompose work into tasks with explicit dependencies and acceptance tests.
3. Ask assigned agents for independent initial analyses before exposing peer conclusions where that reduces group bias.
4. Exchange concise, structured messages and references to shared artifacts.
5. Request peer reviews and help from any available agent when a task is blocked.
6. Run bounded, evidence-seeking debate for material disagreements.
7. Record a decision with rationale, evidence, uncertainty and unresolved dissent.
8. Execute through a policy-checked action broker.
9. Verify with independent tests, deterministic tools or a separate reviewer.
10. Deliver only what has evidence of completion; preserve resumable state on failures.

Agents can request help at any point. A single connected model is one agent, not a simulated multi-model council. A model may fill more than one temporary role, and multiple models may fill the same role.

### Roles are dynamic

Examples include coordinator, researcher, architect, developer, designer, reviewer, tester, security analyst, optimizer and release manager. The registry matches capability declarations to task needs. Roles are assignments, not hard-coded provider identities.

### Shared context without duplicated transcripts

The shared project record contains objectives, constraints, decisions, task status, artifact references and evidence. Each agent receives a task-scoped context package. Initial analyses can remain private until the independent-analysis phase is complete. Large code, logs and documents are stored once and referenced by ID or path.

### Evidence-based decisions

A vote is not proof. Decisions should weigh reproducible tests, source references, constraints, risk, confidence and reviewer findings. Critical unresolved security or data-loss issues block release even when agents agree.

## Token intelligence

Every provider adapter must report usage where the provider officially exposes it. Each record distinguishes provider-reported values, local estimates and unknown values. Context-window size, account quota, rate limits and billing budget are different measurements and must not be combined.

Before each model call:

1. Estimate input and output requirements.
2. Check configured project, task, agent and provider budgets.
3. Preserve mandatory instructions, security policy and exact source snippets needed for the task.
4. Select a context package by relevance and freshness.
5. Route to a capable, available model within user policy.
6. Execute only if the budget and provider state allow it.
7. Record actual usage or a clearly labelled estimate.
8. Update forecasts and resumable task state.

If the budget is exhausted, pause safely or use another provider only when it is already configured and explicitly permitted. Never purchase, bypass a quota, or silently switch to paid compute. Debate limits must not suppress essential security review. Caching is used only when permitted by the provider and the data classification.

## Execution and autonomy

All tool and system actions pass through a policy broker. Each operation records its project, task, execution ID, target environment, requested capabilities, approval decision, timeout, cancellation token, inputs, outputs and verification evidence.

Read-only actions can have a lower friction policy. File modifications, package installation, remote writes, network exposure, credentials, publishing and destructive actions use explicit capability grants and configurable approval rules. GitHub merges and releases are protected operations; no automatic merge to the stable branch.

Task status is explicit: Pending, Ready, Running, AwaitingApproval, Verifying, Blocked, Completed, Failed or Cancelled. Completed is reachable only after verification. Failure preserves diagnostics and checkpointed state.

## Runtime boundaries

- **Android:** Kotlin/Compose owns UI, lifecycle, permissions, services, intents, notifications, WebView and platform APIs.
- **Rust:** portable domain logic, task graph validation, provider-neutral protocol, budget controller, context selection, policy decisions and other measured hotspots.
- **Go:** existing bridge and process/network services remain until a Rust replacement has parity tests and a safe rollout.
- **Remote workers:** optional execution capacity for tasks unsuitable for a phone; no cloud service is mandatory.

A JNI or UniFFI bridge may be selected after a measured Android integration spike. The choice must account for binary size, ARM64 support, lifecycle safety, exception handling and maintainability.

## Universal creation model

A project is not limited to source code. Its artifacts can include code, documents, websites, images, video, audio, datasets, research notes, automation definitions, tests and deployment packages. Each artifact has a type, provenance, permissions, producing task and verification status.

The execution environment is chosen by capability and resource needs: Android local, Termux/Linux, desktop, user-owned server or an explicitly approved cloud runner. The scheduler must explain when a device cannot perform a task due to RAM, storage, CPU, GPU, network or platform restrictions.
