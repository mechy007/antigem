# AntiGem Rust foundation

This workspace is an additive foundation for migrating shared domain logic out of the Android/Kotlin and Go components over time.

It is intentionally separate from the existing Gradle and Go workspaces. The current APK does not link these crates yet. No existing provider, database, screen, terminal, bridge or automation path is replaced by this initial Rust layer.

## Crates

- antigem-core: validated identifiers and shared time primitives.
- agent-protocol: provider-neutral agent descriptors, collaboration messages, task lifecycle and dependency graph validation.
- agent-registry: capability-driven routing, availability and transparent resource-aware team selection.
- collaboration-runtime: independent-analysis barrier, peer review, bounded debate, evidence-linked decisions, help requests and verified completion.
- token-intelligence: provider/model/project/agent/task usage records with provenance, context-window and provider-quota checks, deterministic context selection, and atomic hierarchical budget reservations with settlement/cancellation.
- workspace-schema: portable project manifests, JSON Canvas interchange, card capability declarations and safe flow graphs.
- github-integration: typed repository operations, least-privilege scopes and exact-operation approval checks.
- execution-policy: one exact-scope capability and user-approval policy for agents, plugins, cards, workflows and remote workers.

## Local checks

From the repository root:

    cargo fmt --manifest-path rust/Cargo.toml --all -- --check
    cargo clippy --manifest-path rust/Cargo.toml --workspace --all-targets -- -D warnings
    cargo test --manifest-path rust/Cargo.toml --workspace --all-targets

The Rust CI workflow runs these checks on changes to this workspace.

## Integration rule

Kotlin remains responsible for Android lifecycle, permissions, Compose UI and platform services. Rust owns portable domain and policy logic where it provides a clear benefit. The boundary will be introduced behind tested Kotlin interfaces; a wholesale UI rewrite is not a migration strategy.
