# Repository audit status

## Baseline

Repository: mechy007/antigem  
Baseline branch: standalone  
Baseline commit: c6a7a932d21064ffc3ccd582c8323ee9b3c91ca0  
Development branch: antigem-next  
The development branch was created at the exact baseline commit. No baseline files were changed before this first additive architecture commit.

The recursive Git tree contains 1,714 entries: 1,401 tracked file blobs and two Git submodule entries. The tracked blob inventory includes approximately 750 Kotlin, 280 Go, 123 Markdown, 72 XML, 18 Python, 16 JavaScript, 16 shell, 14 JSON, 12 YAML, 8 Java, 5 Protobuf and 3 TypeScript files, plus binary assets, build files and configuration. Submodule contents require their own pinned-commit inventories.

## Inspected in the initial pass

- Root project instructions, README, Gradle settings and root build configuration.
- Android application Gradle configuration, manifest, debug manifest, version file and release workflow.
- Go bridge module metadata and network interceptor module layout.
- MainActivity, AntiGemApplication, Navigation and NavigationKeys.
- Team system entry points and selected task, session, policy, broker, MCP and persistence components.
- Provider integration directory structure and provider backend boundaries.
- Go bridge package layout and selected security code.
- Release and build scripts at a high level.

## Findings established so far

- The app is not a simple Kotlin-only project: it includes Kotlin/Compose, Go bridge processes, Linux/Android bridge builds, network interception, native assets, Termux build subprojects and two Git submodules.
- Existing provider families include Antigravity, Claude Code, Codex, OpenCode, DeepSeek Harness and local model paths.
- Existing teams already provide member sessions, task assignment, dependency handling, review/rework limits, MCP tools and approval policies. The new collaboration engine must extend these.
- MainActivity retains multiple app screens while switching to preserve state. Lifecycle and memory behaviour must be regression-tested.
- version.json controls the app and bridge version metadata; do not make casual version-file edits on a feature branch.
- The existing release workflow is triggered from standalone and builds signed release variants. It is not a development-branch debug-build workflow.
- Release signing now reads the keystore path, store password, key alias and key password from environment variables. The release workflow requires `RELEASE_KEYSTORE_BASE64`, `RELEASE_KEYSTORE_PASSWORD`, `RELEASE_KEY_ALIAS` and `RELEASE_KEY_PASSWORD` repository secrets; no signing passwords remain hardcoded in the Gradle file.
- The main manifest declares cleartext traffic and a network security config; exact permitted hosts and call-site requirements remain to be audited.

## Implementation added on antigem-next

The following additions are committed on the development branch. They are an additive foundation, not a completed replacement of the existing app.

### Portable Rust workspace

The Rust workspace now contains eight crates:

- antigem-core: bounded stable identifiers and shared primitives.
- agent-protocol: provider-neutral agent, task, collaboration message, evidence and decision types.
- agent-registry: capability, availability, quality and resource-aware routing.
- collaboration-runtime: independent-analysis barrier, cross-review, bounded debate rounds, help requests, evidence-backed decisions and verification gating.
- token-intelligence: source-aware provider/model/project/agent/task usage ledger, provenance totals, model context-window checks, separately modelled provider quotas/rate limits/billing limits, required-context-preserving selection, and atomic hierarchical budget reservations with protected reserves, settlement and cancellation (merged from PR #6 after Rust CI passed).
- workspace-schema: project manifests, JSON Canvas parsing/validation with unknown-field preservation, safe workspace paths, card permissions and flow DAG validation.
- github-integration: typed GitHub operations and least-privilege, operation-bound approval policy.
- execution-policy: shared exact-scope capability grants and request-bound approval checks for agents, plugins, cards, workflows and remote workers; merged from PR #2 after Rust CI passed.

A Morphy-inspired sample workspace has been added under templates/morphy-style-workspace. Rust tests deserialize and validate the sample project, canvas and workflow formats.

### Existing Android Teams integration

- Teams member and task turns now aggregate only newly generated assistant-message usage; historical messages are not recounted.
- The Teams usage database was upgraded from version 6 to 7. Provider/model identity, usage provenance, cache creation, reasoning, total tokens and API-call counts are persisted; prior rows remain labelled unknown.
- The Activity screen has a 30-day usage overview that distinguishes provider-reported, estimated, mixed and unknown turns.
- Reviewer failures and empty reviewer outputs no longer become synthetic PASS results. After maximum rework, unresolved findings are escalated for a human decision rather than silently marked done.

### GitHub and Morphy work

- The existing GitHub CLI login/repository/clone integration was inspected; a second authentication stack is not being created.
- A read-only repository activity dashboard for open pull requests, issues and recent Actions runs is under review in refreshed [PR #5](https://github.com/mechy007/antigem/pull/5). The earlier PR #1 was closed without merging because it was based on an older development snapshot.
- Workspace path resolution helpers reject symlink escapes for existing reads and new-file destinations. PR #3 was merged after Rust CI passed. A follow-up final-component symlink guard rejects dangling symlink destinations too; [PR #4](https://github.com/mechy007/antigem/pull/4) was also merged after Rust CI passed. The path helpers are not yet wired into every app file I/O call site, and callers still need no-follow open semantics to close race windows.
- The Morphy-style workspace template is plain JSON, Markdown and JSON Canvas. The Android app does not yet render or import this new canvas format.

## Validation status at this audit update

- Rust CI run 48961854973 passed for workspace path safety, and post-merge Rust CI run 48961959037 passed after PR #3 was integrated.
- Execution-policy PR #2, workspace path-safety PR #3, final-component symlink guard PR #4 and hierarchical token budgets PR #6 are merged into antigem-next. Refreshed GitHub activity PR #5 is open and validating against the latest development base.
- Android validation previously exposed 11 failing tests: eight Codex transcript tests because recorded fixtures are absent, one OpenCode question-answer rendering expectation, and one test that incorrectly required a Bash-array script to parse as POSIX sh. The development branch now skips Codex replay tests when their recordings are absent, renders OpenCode answers as readable bullets, and validates the Termux API dispatcher with Bash. A fresh Android validation run is in progress; no successful APK artifact has yet been verified.
- No release-signed APK, physical-device test, stable-branch merge or public release has been performed.

## Remaining audit scope

The repository-wide audit is not complete. Every file still needs an inventory entry and source files need function/class and caller/callee analysis. At minimum, the remaining detailed audit includes:

- Every Android screen, view model, navigation path, service, receiver, worker and permission flow.
- Every provider adapter, protocol parser, CLI lifecycle, quota/usage parser and authentication flow.
- Every Go bridge package and its Android/Linux process integration.
- Every database, DataStore, file format, cache, backup and migration.
- Terminal, chroot, editor, browser, Git, SSH, ADB, PC connection and network interception.
- Jarvis, voice, local inference, memory, plugins, mini-apps, MCP, automation and extensions.
- Tests, workflows, scripts, binaries, native libraries, generated resources and submodule source.
- License and provenance review for every external dependency and copied asset.

## Audit discipline

For each source file record its purpose, public types/functions, inputs and outputs, events, imports, callers/callees, storage, concurrency/lifecycle, failure handling, security boundary and tests. For configuration and documentation record the feature or build behaviour they govern. Binary files are catalogued by format, ABI, provenance and references.

Do not label the audit complete based on directory counts or sampled files. Findings must distinguish confirmed facts, hypotheses and untested assumptions.
