# Repository audit status — 2026-12-13

## Baseline and branch safety

Repository: `mechy007/antigem`  
Default/stable branch: `standalone`  
Stable head inspected: `c6a7a932d21064ffc3ccd582c8323ee9b3c91ca0`  
Development branch: `antigem-next`  
Development head inspected: `2396ace79b7d28f339db0abb691e15bad2f90197`  
Comparison: `antigem-next` is 50 commits ahead and 0 behind `standalone`.

The audited recursive `antigem-next` tree contains 1,441 file blobs. The repository has 23 live branches at the time of the inventory. See the [complete source and branch report](../architecture/antigem-reverse-engineering-report.md) for the branch matrix, PR history and architecture map.

## Source areas inspected in this pass

- Root README, Gradle settings/version catalog and major app build configuration.
- Android manifest and application identity/build variant configuration.
- Provider backends for Claude, Codex, OpenCode, DSH and Antigravity, plus shared Teams engine wrappers.
- TeamCore, TeamModels, TeamTurns, EngineRunner/EngineSessions, Scheduler, TaskEngine/TaskTurns, MCP task tools, approval broker/policy and SQLite task/persistence mapping.
- WorkspaceScreen and WorkspaceStore.
- LocalEnvironmentManager, LocalServerManager, AndroidLocalBridgeServer, LocalServerAuth, GitHubManager and PcConnect.
- Go bridge composition root, route families, provider managers, auth middleware, failure limiter, response-secret guard and WebSocket hub.
- All nine Rust crates' exported public shapes and Android JNI bridge functions.
- Rust CI and release workflow dispatch behavior.
- All live branch heads, branch comparisons and relevant merged/open PR history.

This is a broad source-level map, not a claim that every source line and caller has been audited.

## Confirmed current architecture and gaps

- Existing Teams mailbox/task/scheduler/EngineRunner is the correct execution engine to extend.
- The current task tool requires a concrete owner; no project-run or assignment-mode contract exists.
- The current collaboration workflow is bounded analysis/review/arbitration, not a project-level Planning Model.
- The SQLite Teams schema is version 7; new run and task metadata require forward migrations and explicit task mapping updates.
- The Rust workspace has nine crates. Android JNI currently calls only token-intelligence context-window evaluation; the other domain crates are not yet enforcing app behavior.
- The Compose workspace persists notes and canvas positions; the richer Rust project/canvas/flow schema is not yet the active project store.
- Existing provider backends remain separate native adapters; no single normalized gateway is implemented.
- Local Android execution, Termux/Linux, Go bridge, GitHub integration and connected-PC pairing already exist; execution-target capability claims and evidence need unification.
- CodeRabbit is connected but automatic review is disabled by the current repository star threshold. A manual trigger is required.
- The release workflow's `push` trigger is stable-only, but `workflow_dispatch` needed an explicit branch guard.
- Rust validation previously had unnecessary write permission and an automatic formatting push step.

## Changes proposed in open feature PRs

- PR #10 — boss-led orchestration specification (docs only).
- PR #11 — Teams runtime audit and repository reverse-engineering report (docs only).
- PR #12 — change Rust validation to read-only, disable persisted checkout credentials and fail on format drift rather than pushing a commit.
- PR #13 — require `refs/heads/standalone` for all release workflow executions, including manual dispatch.

All four PRs are open draft proposals at this audit point. None is merged into the base branch. PR #12's Rust workflow was queued; no CI pass is claimed here. PR #13 does not publish a release.

## Remaining detailed audit and implementation scope

1. Complete statement-level review of all tracked Android, Go and Rust source files, including caller/callee relationships.
2. Inspect generated protobuf/native assets, external build tooling, submodule contents and licensing/provenance.
3. Complete auth/permission-to-tool reachability checks across Android-local HTTP, Go bridge, remote tunnel, WebSocket, SSH and provider processes.
4. Complete file/database migration, backup/restore, process death and concurrent-write analysis.
5. Implement project-run persistence and deterministic assignment policy.
6. Implement the real Planning Model coordinator and worker task generation on the existing Teams engine.
7. Normalize tool execution and provenance across Android, Termux, Go and connected PC.
8. Wire the portable Rust domains through versioned JNI contracts and Kotlin/Rust parity tests.
9. Build an evidence-backed project/workflow workspace and provider-neutral gateway without replacing native provider sessions.
10. Run Android/Go/Rust CI, clean APK install/upgrade tests, and physical-device performance, memory, battery and remote-worker validation.

No physical-device test, APK installability, release-signed build, stable merge, release or deployment is claimed by this audit.
