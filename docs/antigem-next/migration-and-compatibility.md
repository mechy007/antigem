# Migration and APK compatibility

## Strangler migration, not a rewrite

The current app is a working Kotlin/Compose Android application with a Go bridge, Termux-derived components, native assets and provider-specific execution paths. Rust is being added as a portable core beside them. It must not replace a component until the new path passes parity and regression tests.

### Migration order

1. **Baseline and inventory:** freeze a reproducible commit, inventory every tracked path and external submodule, map callers, data stores, build paths and tests.
2. **Provider-neutral domain contracts:** stabilise IDs, task lifecycle, collaboration messages, artifacts, evidence and usage records in Rust.
3. **Token policy:** integrate accounting and budget decisions behind the existing provider adapter boundaries; provider-reported usage remains distinct from estimates.
4. **Agent collaboration:** augment the current Teams/task system with independent analysis, help requests, peer review, evidence-linked debate and decisions. Do not remove current teams, sessions, MCP tools or approval flows.
5. **Workspace and canvas:** introduce project folders, canvas documents, cards and flow manifests as an additive workspace feature. Import/export before any existing-data migration.
6. **Execution and GitHub:** unify tool execution through a broker, then deepen GitHub issue/PR/Actions integration while preserving local Git.
7. **Rust platform bridge:** integrate only the Rust modules that demonstrate a measurable benefit and have Kotlin/Rust contract tests.
8. **Selective Go migration:** move bridge services one at a time, preserving wire formats and process behaviour. Remove Go only after cross-platform parity and rollout verification.
9. **Universal creation environments:** add desktop and remote workers behind the same project, task, capability and evidence contracts.

## Compatibility requirements

- Preserve the release application ID, signing identity and shared-user relationship required by existing AntiGem/Termux integrations. Never substitute a new release key casually: that can prevent Android from installing an update over the existing app.
- Keep the existing debug application ID distinct from release so development builds can be installed side by side.
- Do not lower Android versionCode for an installed release. Android downgrade behaviour and database migrations must be considered separately; a newer test build is not automatically reversible to an older stable APK.
- Preserve existing preferences, provider authentication, SSH/ADB pairing, chat history, notes, project files, terminal state, plugins and private data.
- Use expand/migrate/contract database changes: add compatible columns/tables, migrate transactionally, verify, then remove old storage only in a later release after evidence and backup.
- Keep old readers able to ignore new optional fields where practical. Version every cross-process protocol and serialized schema.
- Provide export and backup before schema changes. Test upgrade from the latest stable and beta builds, interrupted migrations, low-storage failures and recovery.
- Keep the current updater's version.json contract intact until the release pipeline is deliberately redesigned.

## APK channels

- **Stable:** existing public release line; changed only through a reviewed and approved release.
- **Development:** debug APK with the existing separate debug application ID; safe for side-by-side experimentation but uses separate app data.
- **Beta:** only when the existing release signing identity is available and the version code is greater than the installed build. A beta using the release application ID may share app data, so database compatibility gates apply.

The current release workflow is scoped to the standalone branch and release version file. The new Rust CI checks the isolated Rust workspace only; it does not claim to build an Android APK. Add an Android debug-build workflow after the submodule, NDK, Go and Gradle requirements are reproducibly established.

## Release gates

A feature is eligible for rollout only when:

- Existing feature regression tests pass.
- Provider protocol parity is verified.
- Data migration and rollback/export tests pass.
- Security review approves new permission surfaces.
- Android install/upgrade tests pass on supported API levels and ABIs.
- Performance and memory are measured on a real Android device.
- The new path has observable errors, cancellation and recovery.
- A release artifact is built and linked to its exact commit and CI run.

Never describe a GitHub Actions build as a real-device test. Never claim APK installability until the artifact has actually been produced and inspected.
