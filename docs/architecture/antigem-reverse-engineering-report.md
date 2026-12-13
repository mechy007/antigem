# AntiGem repository reverse-engineering report

**Audit target:** `mechy007/antigem`  
**Development baseline:** `antigem-next` at `2396ace79b7d28f339db0abb691e15bad2f90197`  
**Stable/default branch:** `standalone` at `c6a7a932d21064ffc3ccd582c8323ee9b3c91ca0`  
**Audit date:** 2026-12-13  
**Scope:** architecture, branch history, Android/Kotlin, provider runtimes, Go bridge, Rust workspace, persistence, workspace, local/remote execution, CI/release safety and the target boss-led orchestration design.

## 1. Executive result

AntiGem is already a substantial Android-native development environment. It contains a Compose application, five provider-backed AI families, a Go bridge, a Termux/Linux environment, a Rust domain workspace, a network-inspection system, GitHub integration, PC/SSH connectivity, MCP tools, plugins, mini-apps, Jarvis, voice and persistent Teams.

The main problem is not a lack of features. It is that these capabilities are spread across several mature but partly independent execution surfaces. AntiGem has not yet connected them behind one durable project/run/task/evidence contract.

The intended evolution is therefore a **strangler integration**, not a rewrite:

1. Keep Kotlin/Compose and the existing Teams runtime as the Android application host.
2. Make one project-scoped Planning Model the boss, with a roster of 2–4 Working Models.
3. Extend the existing task/mailbox/scheduler path for assignment and execution rather than creating another agent runtime.
4. Wire the Rust domain crates into Android gradually through typed, versioned JNI contracts.
5. Keep existing provider adapters, Go bridge, Termux, Android-local tools and connected PC workers as execution backends.
6. Make project artifacts, tool results, tests, approvals and verification evidence durable and reviewable.
7. Preserve free-first operation, provider account boundaries, application identity, signing compatibility and the existing stable branch.

This report records verified source paths and architectural conclusions. **It does not claim the complete file-by-file reverse-engineering exercise is finished.** The repository-wide inventory is complete enough to map the system and identify its principal boundaries; statement-level review of every source file, every call site, all generated assets, submodule source and all device-dependent behavior remains a tracked audit task.

## 2. Repository and branch archaeology

### 2.1 Branch topology

- Default branch is `standalone`.
- `antigem-next` is 50 commits ahead of `standalone` and 0 behind it at the audited heads.
- `antigem-next` contains 1,441 file blobs in its recursive tree (plus directories and Git submodule entries).
- The audit identified 23 live branches. All comparisons below use `antigem-next` as the development reference unless otherwise stated.
- The branches are not protected at the time of inspection. Review gates are therefore currently procedural, not enforced by branch protection.

Never merge the old branches wholesale. Several are based on substantially older package names, Gradle/proto generations and provider protocols.

### 2.2 Historical branches and their disposition

| Branch | Relation to `antigem-next` | Reverse-engineering finding | Disposition |
|---|---:|---|---|
| `standalone` | 0 ahead / 50 behind | Default/stable AntiGem line. Retain as the compatibility baseline. | Preserve unchanged. |
| `master` | 5 ahead / 428 behind | Old `com.example.gemini` migration/service/notice/bootstrap changes. Includes a large moved-to-AntiGem notice and Termux/update changes. It is 5 commits ahead of `standalone`, but deeply diverged from the current package tree. | Inspect individual migration ideas; do not merge. |
| `antigem_server_mode` | 0 ahead / 542 behind | Historical remote/server-mode implementation. Current source contains more recent Go and Android remote/local bridge components. | Historical reference only. |
| `chroot` | 0 ahead / 395 behind | Historical chroot implementation. Current app has chroot managers and ABI assets. | Current implementation is the source of truth. |
| `x86_64_support` | 0 ahead / 409 behind | Historical ABI work. Current Gradle/build scripts already contain ARM64 and x86_64 selection/packaging. | No wholesale merge. |
| `deepseek` | 1 ahead / 440 behind | Original DSH source in old package paths. Current tree contains DSH Kotlin backend, preferences, transcript, UI and Go manager. | Compare individual fixes only. |
| `agy_beta` | 1 ahead / 239 behind | Contains banked quota-reset claim support in its one newer commit. Current proto already contains banked-reset response data, but the claim RPC/service/UI action is not in the current baseline. | Candidate feature to port after protocol and user-confirmation review. |
| `context_meter` | 1 ahead / 446 behind | Older usage attribution/visual-inspector implementation in old package paths. Current tree has Rust token-intelligence and persisted source-aware usage, but not all historical inspector visualizations. | Port useful analytics concepts, not the old branch. |
| `chat_fix` | 11 ahead / 76 behind | Contains measured chat performance/history improvements. Several Go preview helper files have identical blob SHAs in current `antigem-next`; handler/backend files have since diverged. | No wholesale merge; compare only missing useful hunks. |
| `network_interceptor` | 0 ahead / 270 behind | Ancestor history for network tooling. Current `netcap/` and Android Network UI/service contain the later implementation. | Current source is authoritative. |
| `ondevice_llm` | 0 ahead / 250 behind | Historical local inference work. Current tree has local LLM Android and Go bridge packages. | Current source is authoritative. |
| `feat/execution-policy` | feature branch history | Rust actor/capability/risk/resource grants and request-bound approval proofs are present in current Rust crate. | Already represented in current source. |
| `feat/workspace-path-safety` | feature branch history | Workspace root path and symlink containment tests are present in current Rust workspace schema. | Already represented in current source. |
| `feat/workspace-final-symlink-guard` | feature branch history | Final-component and dangling-symlink protection is represented in current workspace schema. | Already represented in current source. |
| `feat/hierarchical-token-budgets` | feature branch history | Hierarchical reservation/settlement and snapshots are present in current token-intelligence crate. | Already represented in current source. |
| `feat/rust-android-runtime-bridge` | feature branch history | JNI and native build integration are present. | Already merged. |
| `feat/morphy-primary-workspace` | feature branch history | Compose primary workspace, WorkspaceStore and bounded collaboration UI/code are present. | Already merged. |
| `feat/morphy-native-workspace-coderabbit` | feature branch history | CodeRabbit YAML and workspace integration documentation are present. | Already merged. |
| `feat/github-repository-activity` | feature branch history | Initial repository activity UI was superseded. | Closed/superseded by PR #5. |
| `feat/github-repository-activity-refresh` | feature branch history | Read-only GitHub repository activity refresh. | Already merged. |
| `feat/hierarchical-agent-assignment` | 2 commits ahead / 0 behind | Product specification for boss-led project runs and assignment modes. | Open draft PR #10; docs only. |
| `docs/agent-orchestration-runtime-audit` | audit branch | Existing Teams runtime/source audit. | Open draft PR #11; documentation only. |
| `security/rust-ci-readonly` | new feature branch | Removes write access and automatic push behavior from Rust validation workflow. | Open draft PR #12. |
| `security/release-branch-guard` | new feature branch | Prevents manual release workflow dispatch from a non-stable ref. | Open draft PR #13. |

### 2.3 Relevant pull-request history

- PR #1 was closed unmerged; its initial GitHub activity work was superseded by #5.
- PRs #2–#9 were merged into `antigem-next`. They cover execution policy, workspace path safety, final symlink guard, GitHub repository activity refresh, hierarchical token budgets, Rust/JNI integration, CodeRabbit/workspace planning and native workspace.
- PR #10 is an open draft specification. It has no runtime implementation.
- PR #11 is an open draft audit. It is documentation-only.
- PR #12 is an open draft CI security change. Its Rust workflow run was queued at the time of this audit update; no pass is claimed.
- PR #13 is an open draft release branch-guard change. It does not execute a release.

## 3. System map

### 3.1 Android application

The Android app is Kotlin/Compose with namespace and release application ID `ai.antigem`. The debug variant is separately identified as `ai.antidev`. The app supports API 24 and above in the current Gradle configuration and selects ARM64 or x86_64 build targets. The manifest also declares a shared-user relationship for included Termux integrations; changing identity or signing lineage casually can prevent upgrades or break those integrations.

Major Android responsibilities include:

- `MainActivity`, application lifecycle and navigation.
- Chat and five provider-specific backends.
- Teams, task cards, member sessions and MCP endpoints.
- Primary workspace, project canvas, notes and attachments.
- IDE/editor, terminal, file browser and local tool execution.
- Browser and extension/mini-app surfaces.
- GitHub and local Git.
- SSH/ADB and connected-PC discovery/pairing.
- Termux/Linux/chroot installation and lifecycle.
- Jarvis, voice, local inference, memory, plugins and automation.
- Network capture/interception UI and service.
- Settings, localization and accessibility support.

The app is not one generic view over the Go bridge. Some features use native Android facilities directly; others use local Go processes, Termux/Linux, provider-specific subprocesses or Antigravity hub APIs. The execution target must remain explicit.

### 3.2 Provider backends and session boundaries

The provider integrations are distinct implementations with different protocols, permissions, history models, model selection, quota reporting and cancellation behavior:

- `ClaudeChatBackend` and Claude bridge client.
- `CodexChatBackend` and Codex app-server bridge client.
- `OpenCodeChatBackend` and OpenCode server/client.
- `DshChatBackend` and DeepSeek Harness bridge.
- `AgyChatBackend` and `AgyHubClient`.

The public chat backend interface is deliberately UI-oriented and minimal. It is not a normalized provider-neutral execution contract. A unified gateway should be an adapter layer around the current backends, not an attempt to force all providers into one native session protocol.

### 3.3 Teams runtime: the current orchestration host

The live code path is:

```
Android Teams/workspace UI
  -> TeamCore (app-process state and lifecycle)
  -> TeamTaskTool / TaskEngine (task graph and lifecycle)
  -> SQLite teams.db (tasks, sessions, letters, evidence and usage)
  -> mailbox Scheduler (health, concurrency, dependencies and recovery)
  -> TaskTurns / TeamTurns
  -> EngineRunner / EngineSession
  -> existing Claude, Codex, OpenCode, DSH or Agy backend
  -> tool calls / MCP / real execution
  -> collected evidence and usage
  -> task result/review/settlement
```

Key files:

- `app/src/main/java/ai/antigem/data/teams/TeamCore.kt`
- `TeamModels.kt`
- `TeamTurns.kt`
- `teams/engine/EngineRunner.kt` and `EngineSessions.kt`
- `teams/mail/Scheduler.kt`
- `teams/tasks/TaskEngine.kt` and `TaskTurns.kt`
- `teams/run/TurnRunner.kt`
- `teams/store/TeamsDb.kt`
- `teams/safety/Broker.kt`, `Policy.kt`, `Needs.kt`
- `teams/mcp/TeamTaskTool.kt`
- `teams/collaboration/WorkspaceCollaboration.kt`
- `ui/teams/TasksUi.kt`, `TeamPage.kt`, `TeamsScreen.kt`.

What already works in the design: persistent tasks/letters, dependency gating, member health, per-member active-turn locks, quota and budget pause behavior, task review/rework, cancellation, process-death held work, evidence from tool activity, and real provider-backed sessions.

Important distinctions:

- Scheduler concurrency (company setting 1–4, default 2; reduced by battery/thermal policy) is not a configured project worker roster.
- `WorkspaceCollaboration` runs independent analysis, peer review and arbitration, but its current contract is review/analysis only. It does not implement the one-boss project planner or autonomous engineering execution.
- `TaskEngine.NewTask.to` currently requires a concrete member/team; it does not provide Automatic/Manual/Hybrid routing.
- `CompanySettings.chiefId` is not a project-run boss authority model.
- Existing task completion/review is member-task lifecycle, not project-level final acceptance across a whole run.

### 3.4 Persistence and data integrity

Teams uses Android SQLite through `TeamsDb`, currently schema version 7. It persists chats, lines, letters, sessions, turns, tasks, life lines, signals, growth, needs, routines, activity, usage, allow-rules and seen state.

Task read/write mapping is explicit in `putTask` and `taskOf`. Every task extension must update both mappings. The safe approach is a forward-only migration (next schema version), new nullable/defaulted columns and compatible readers. No table rebuild or old task rewrite is needed for the planned additive fields.

The primary workspace's current `WorkspaceStore` persists notes and canvas-card positions through app-private `AtomicFile` storage. It validates schemas and fields, and preserves unreadable/corrupt data while disabling unsafe overwrites. The new Rust workspace schema is not yet the active source of truth for this Compose store.

### 3.5 Go bridge and local tools

`agy_ide_bridge/main.go` is the composition root for the Go HTTP/WebSocket bridge. It mounts routes for:

- Claude, Codex, OpenCode and DSH managers.
- Antigravity hub, accounts, models, quotas and conversation operations.
- Projects, filesystem, uploads, tree/read/save/patch/create/delete/rename/copy.
- Terminal WebSocket and process control.
- Git status/init/clone/branches/checkout/stage/commit/push/pull/diff/log.
- MCP config, checkpoints, memory, custom plugins and skills.
- Browser/agent routes and diagnostic/shutdown/auth support.

Provider managers own process/session lifecycle and protocol details; they are not interchangeable. Keep their current protocol adapters until a normalized contract has parity coverage.

The Android local MCP/REST server is implemented in `AndroidLocalBridgeServer.kt`; it binds to `127.0.0.1`, requires `X-Device-Id` for non-OPTIONS requests and rate-limits repeated authentication failures. `LocalServerAuth` stores a random 32-byte key for a fresh install and preserves the legacy Android ID key for existing installations.

The Go bridge defaults to loopback, but its CLI supports an explicit bind address for network access. Its HTTP authentication uses a high-entropy token-derived header name; the token is not accepted in URL query strings. The bridge has an auth failure limiter and response-header secret scrubber. Any network exposure must remain opt-in, use the real configured secret, and be reviewed for proxy/header trust and WebSocket origin handling.

### 3.6 Local and remote execution environments

- `LocalEnvironmentManager.kt` manages app-private Termux-like Linux rootfs, package/bootstrap, local home and project directories.
- `LocalServerManager.kt` supervises the local Go bridge and chroot-server paths.
- `GitHubManager.kt` integrates local Git/gh CLI, repository operations, login and activity.
- `PcConnect.kt` performs local network service discovery, SSH pairing, host-key checks and remote worker selection.
- `AndroidLocalBridgeServer.kt` exposes Android-local MCP endpoints for terminal/browser/notes/Teams and other app tools.
- The Go bridge supports Linux and Android-specific process/runtime paths.
- `netcap/` is the current network capture/interception engine; `network_interceptor` is historical branch ancestry, not an unmerged standalone replacement.

The router must make capability claims against the selected target (phone, Termux, paired PC or optional cloud). The mere existence of a tool in the app does not mean every worker/target can use it.

### 3.7 Rust workspace and present Android wiring

The current Rust workspace contains nine crates:

| Crate | Domain responsibility | Android status |
|---|---|---|
| `antigem-core` | stable identifiers and shared primitives | Portable crate |
| `agent-protocol` | agents, task states, dependencies, evidence and decision types | Portable crate |
| `agent-registry` | capability/health/resource-aware worker ranking | Portable crate |
| `collaboration-runtime` | independent analysis, review, bounded debate, decisions, execution/verification lifecycle | Portable crate |
| `execution-policy` | capability grants, risk classification and request-bound approval proofs | Portable crate |
| `token-intelligence` | context windows, provider limits, provenance usage ledger, context selection, budgets and reservations | **One domain function is called through JNI** |
| `workspace-schema` | project manifests, canvas/cards/flows and safe workspace path handling | Portable crate |
| `github-integration` | typed GitHub operations and approval policy | Portable crate |
| `antigem-android-bridge` | JNI boundary | Loaded by Android app |

`NativeRuntimeBridge.kt` exposes runtime info and `evaluateContextWindow`. `TeamCore.attach` probes runtime info. The JNI crate currently delegates the context-window evaluator to `token-intelligence`. The other Rust crates are not yet exposed as live Android runtime APIs. Do not claim Rust policy, collaboration, project schema or GitHub policy is already enforcing app actions until those call sites are wired and tested.

### 3.8 Network inspection

The current network-interceptor system is `netcap/` plus Android `data/netcap` and `ui/netcap`. It includes capture/proxying, query/storage, DNS/TLS interception, scripting/rules and privacy-related functionality. It is a sensitive permission and data-provenance boundary. Network data should not be attached to model context unless the relevant collection/access policy authorizes it and the user can see the scope.

## 4. Branch-specific features worth recovering

### 4.1 Banked Antigravity quota resets

`agy_beta` contains a banked quota-reset feature: parsing reset inventory from quota summaries, a dedicated claim RPC, a user-confirmation UI card and the result refresh. Current `antigem-next` has some proto response fields for banked resets, but it lacks the claim RPC/service/UI action. This is a discrete candidate to port after confirming generated protobuf compatibility and keeping the claim user-initiated; do not merge the stale branch.

### 4.2 Context-meter analytics

`context_meter` contains an older `UsageAnalyzer`, `UsageLimitTracker` and large `UsageInspector` UI. It provides useful concepts such as attributing context growth to prompts/tools/compaction/cache misses and plotting limit history. The current code has more trustworthy persisted usage provenance in Teams and a richer Rust token ledger, but the old inspector's full attribution UI is not present as-is. Port only validated concepts onto the current domain data, not the old `com.example.gemini` files.

### 4.3 Chat performance and history

`chat_fix` is 11 commits ahead but 76 behind. Several helper files for Claude/Codex/DSH/OpenCode history preview are already present in `antigem-next` with identical blob SHAs. Other provider handler and UI files differ. `docs/chat_fixes/PROGRESS.md` contains measurement-driven work and remaining limitations; use it as the guide for a current-source performance pass rather than cherry-picking the historical branch.

## 5. Security, reliability and release findings

### 5.1 Rust CI write permissions

The existing `.github/workflows/antigem-next-rust.yml` had `contents: write` while running Rust validation on pull requests. It also contained a format-and-push step that could directly commit formatter output to `antigem-next`. Formatting and tests do not need repository write permission. PR #12 changes this workflow to `contents: read`, disables persisted checkout credentials and makes formatting a check rather than an automatic push. The PR is open; this correction is **not yet active on the base branch**.

### 5.2 Release workflow ref guard

The release workflow's automatic push trigger was restricted to `standalone`, but `workflow_dispatch` did not have a job-level stable-branch guard. GitHub's manual dispatch can choose a different ref. PR #13 adds a job condition requiring `refs/heads/standalone` for every release run. It does not start or publish a release and is not yet merged.

### 5.3 CodeRabbit

The repository has `.coderabbit.yaml` configured for assertive reviews and draft/incremental review on configured branches. The CodeRabbit bot actually commented on PR #10, confirming that the integration is present. Its comment says automatic reviews are disabled because the repository has fewer than 10 stars and asks for a manual trigger. The product must model real states (pending, complete, failed/unavailable, stale) and never invent a review result.

### 5.4 Android local server and Go bridge

The Android local server binds to loopback and checks `X-Device-Id` on non-OPTIONS calls. The Go server has a configurable bind address and derives its authentication header name from its stored token. CORS policy and WebSocket origin checks are relevant because the Go bridge can be deliberately exposed beyond loopback. Do not weaken auth, accept secrets in URLs, or turn remote binding on implicitly.

### 5.5 Compatibility and privacy gates

- Preserve release application ID, signing lineage and Termux shared-user integration.
- Existing manifest cleartext traffic, broad permission declarations and target-SDK level require a separate permission/transport compatibility review before changing them.
- Treat project files, provider output, GitHub issues/PR text, remote worker output and network captures as untrusted input.
- Redact secrets before logs, context construction and persistent artifacts.
- A user-approved task is not blanket approval for every shell command, push, merge, release, deployment or destructive action.
- Retry only idempotent/safe operations; preserve checkpoints and evidence before long-running or high-risk actions.

## 6. Target architecture: boss-led project runs

The top-level model:

```
User
  |
Project Run
  |-- Planning Model (exactly one boss)
  |     owns objective, task graph, assignment, dependencies,
  |     re-planning, evidence review, integration and acceptance
  |
  |-- 2–4 Working Models (boss excluded from this count)
        bounded research/design/coding/testing/review tasks
        using real existing provider and execution sessions
```

The user is always above the boss and retains final approval authority. A worker can submit results/evidence and request help; it cannot rewrite the project plan or declare the entire project complete.

### Assignment modes

- **Automatic:** boss chooses from the configured roster based on validated capability, category, provider/model availability, health, quota/budget, workload, dependencies, permissions and execution-target support.
- **Manual:** every task requires a user-selected worker before dispatch. The boss still plans and reviews.
- **Hybrid:** locked assignments are honored; unlocked tasks route automatically. A locked unavailable worker blocks the task unless the user explicitly allowed fallback.

Worker count is 2, 3 or 4. The boss is not counted. Keep the manual controls compact: mode, worker count, task owner/lock, priority (balanced/speed/quality) and per-task fallback.

### Task categories

Use stable IDs: `designing`, `coding`, `research`, `architecture`, `testing`, `debugging`, `code_review`, `security`, `optimization`, `documentation`, `integration`, `deployment_release`, `custom`. A category is a task's routing metadata/capability requirement, not a rigid worker identity.

### Durable contracts

Project-run state must snapshot the objective, acceptance criteria, Planning Model identity, worker roster and selected policy. A task must retain its existing concrete `owner` for mailbox compatibility while adding project-run ID, categories, assignment provenance, optional lock and fallback permission. No task can be queued with an unresolved owner.

### Reuse policy

- Kotlin/Teams continues to own Android lifecycle, provider process handles and UI integration.
- Existing SQLite `teams.db` remains the durable mailbox/task/evidence store; add forward-only migrations.
- Existing `EngineRunner`/provider sessions remain the execution transport.
- Rust agent-registry and collaboration-runtime become portable policy/state-machine engines once JNI contracts and parity tests are present.
- Rust execution-policy must be called at real tool/action boundaries before it is treated as authoritative.
- Existing approval broker remains the user-facing approval flow until a tested integration unifies policy decisions.
- The Go bridge continues to own provider/Linux process protocols where it is already the mature adapter.

## 7. Implementation sequence

### Phase 0 — inventory and behavior map

- Preserve the exact stable and development heads.
- Complete file-by-file source mapping in each subsystem, including callers/callees and tests.
- Map provider request/stream/cancel/approval/usage lifecycles.
- Map local/remote execution capability, identity, auth and output provenance.
- Inventory databases, file formats, migrations, backup/restore and Android shared-user/signing requirements.
- Review external/submodule licenses, asset provenance and pinned revisions.

### Phase 1 — project-run persistence and pure policy

- Add project-run and roster models with exactly one boss and 2–4 distinct workers.
- Add stable task categories and assignment metadata.
- Add forward-only SQLite migration and explicit read/write mappings.
- Add deterministic Automatic/Manual/Hybrid policy with strict roster membership, lock, fallback and unavailable-worker behavior.
- Add tests for validation, routing, budget/health/capability exclusion, task metadata persistence and old-row defaults.

### Phase 2 — real Planning Model orchestration

- Implement one boss coordinator using existing provider sessions and structured-output validation.
- Convert its plan into ordinary Teams task trees and dependency links.
- Keep the boss outside worker concurrency.
- Track replans and worker reassignment with immutable audit events.
- Use bounded debate/review and source-linked evidence; no unbounded autonomous loops.

### Phase 3 — tool broker and execution evidence

- Normalize tool calls/results across Android, Termux/Linux, Go and connected PC execution.
- Bind every operation to project/task, executor identity, execution target, capability and approval proof.
- Record command exit status, changed files, test output, remote acknowledgement and failure diagnostics.
- Never equate a local request being queued with a remote action being completed.

### Phase 4 — unified provider gateway

- Add a typed Kotlin provider-adapter contract for connection health, model capability, session start/send/cancel, normalized events and usage provenance.
- Retain native provider session IDs and features.
- Wire Rust token accounting/context selection and hierarchical reservations through JNI only with compatibility tests.
- Route by verified capabilities/quota/cost policy; no consumer app scraping or account-token extraction.

### Phase 5 — native project/workflow workspace

- Durable projects/manifests, typed artifacts, canvas/cards/flows and activity.
- Make workspace UI reflect the same persistent project-run/task state, not a shadow client-side workflow.
- Sandbox untrusted card/plugin code and restrict network/filesystem capabilities.
- Import/export and migration paths before converting existing workspace files.

### Phase 6 — verification, release and remote workers

- Cross-provider and cross-execution-target integration tests.
- Android ABI builds and upgrade/restore tests.
- Device validation and performance/memory/battery measurements.
- Security review of permissions, secrets, process boundaries, local server, network capture and remote pairing.
- Protect stable release and require explicit approval for merge, signing, release and deployment.

## 8. Verification and audit coverage

### Established in source

- Current branch tree and all 23 live branch heads inventoried.
- The principal branch relationships and merged PRs #1–#13 reviewed.
- Android application identity/build/manifest path reviewed at a high level.
- Provider backends, Teams/EngineRunner/task/mailbox path and SQLite mapping inspected.
- WorkspaceStore and WorkspaceScreen inspected.
- Rust crate public APIs and JNI entry points inspected.
- Go bridge route composition, security middleware, provider managers and Android loopback MCP boundary inspected.
- Release workflow and Rust CI reviewed.
- Historical Agy beta and context-meter features compared against the current source.

### Not yet verified

- Full statement-level review of every one of the 1,441 file blobs.
- Every Go handler and every Kotlin file/call site.
- Generated protobuf semantics and provider-side behavior for all model/usage features.
- Every native binary, ABI-specific asset, Termux build subproject and submodule source file/license.
- Complete permission-to-tool reachability and all cross-process authentication paths.
- Fresh Android debug/release APK builds, clean install/upgrade, physical device behavior and real-world remote PC behavior.
- End-to-end project-run execution; the boss-led project orchestrator is not implemented yet.

### Test/build claims

No local Gradle, Go or Cargo test has been run in this audit session. PR #12's Rust workflow was observed queued; no pass is claimed. PR #13 is a YAML-only guard and has no release execution. No device test, APK installation, stable merge or public release has occurred.

The audit is complete only when each remaining item above has a source reference, caller/callee path, test coverage and an explicit verified/unverified status.
