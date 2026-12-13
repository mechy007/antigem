# AntiGem Next

AntiGem Next is AntiGem's Android-first engineering and creation environment. It retains the existing Kotlin/Compose application, provider integrations, Go bridge, Termux/Linux execution, GitHub and PC connectivity while adding portable Rust domain systems and a native project workspace.

## Product principles

- Android-first, not Android-only.
- Real execution, not simulated tools or chat-only task completion.
- One project-scoped Planning Model and 2–4 Working Models, with user authority above the boss.
- Existing Teams/mailbox/task/EngineRunner infrastructure is the execution substrate; do not create a competing agent runtime.
- Local-first and portable project data with optional connected execution targets.
- Rust for portable domain logic and policy; Kotlin for Android lifecycle, UI and native APIs; Go remains the mature process/provider bridge where needed.
- Evidence-backed completion, explicit approvals, bounded retries and safe recovery.
- Free-first operation: no hidden paid fallback, quota bypass or mandatory hosted service.
- Preserve existing AntiGem behavior, release application identity/signing compatibility and the `standalone` stable branch.

## Current implementation status (2026-12-13)

The repository contains a nine-crate Rust workspace:

- `antigem-core`
- `agent-protocol`
- `agent-registry`
- `collaboration-runtime`
- `execution-policy`
- `token-intelligence`
- `workspace-schema`
- `github-integration`
- `antigem-android-bridge`

The Android app loads the JNI library when present. The current JNI API exposes runtime information and calls the Rust `token-intelligence` context-window evaluator. The portable registry, collaboration, execution-policy, workspace-schema and GitHub-policy crates are not yet wired to live Android call sites; their presence in the Cargo workspace is not proof that they enforce app behavior.

The app already has five provider backend families, a persistent Teams task/mailbox runtime, a native Compose workspace, local Go/Termux execution, GitHub integration, and optional connected-PC execution. However, the project-scoped boss/worker orchestration described in the product plan is not yet implemented: there is no durable project-run entity, no one-boss/2–4-worker roster enforcement, and no Automatic/Manual/Hybrid task-routing runtime.

The current workspace persists notes and canvas positions; the Rust workspace schema defines richer project/canvas/flow formats but is not yet the single active project store. The current multi-model collaboration surface provides bounded analysis, peer review and arbitration; it is not the autonomous project boss.

## Engineering status

- `antigem-next` is the development branch. `standalone` remains the default stable branch.
- PRs #10 and #11 are documentation-only specifications/audits.
- PR #12 proposes read-only, non-mutating Rust CI.
- PR #13 proposes a stable-branch guard for manual releases.
- CodeRabbit is connected and has commented on PR #10, but its bot message says automatic reviews are disabled for repositories below 10 stars; a manual review trigger is required.

See [the repository reverse-engineering report](../architecture/antigem-reverse-engineering-report.md), [the orchestration runtime audit](../architecture/agent-orchestration-runtime-audit.md), [the architecture plan](architecture.md), [migration and compatibility requirements](migration-and-compatibility.md), and [security and governance](security-and-governance.md).

These are source-level observations. No physical-device validation, release-signed APK build, stable merge or public release is claimed by this status page.
