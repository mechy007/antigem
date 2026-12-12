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
- The release signing configuration contains fixed password literals. See the security plan before modifying signing.
- The main manifest declares cleartext traffic and a network security config; exact permitted hosts and call-site requirements remain to be audited.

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
