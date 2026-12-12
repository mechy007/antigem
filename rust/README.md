# AntiGem Rust foundation

This workspace is an additive foundation for migrating shared domain logic out of the Android/Kotlin and Go components over time.

It is intentionally separate from the existing Gradle and Go workspaces. The current APK does not link these crates yet. No existing provider, database, screen, terminal, bridge or automation path is replaced by this initial commit.

## Crates

- antigem-core: validated identifiers and shared time primitives.
- agent-protocol: provider-neutral agent descriptors, collaboration messages, task lifecycle and dependency graph validation.
- token-intelligence: auditable usage records, budget decisions and deterministic relevance-aware context selection.

## Local checks

From the repository root:

    cargo fmt --manifest-path rust/Cargo.toml --all -- --check
    cargo clippy --manifest-path rust/Cargo.toml --workspace --all-targets -- -D warnings
    cargo test --manifest-path rust/Cargo.toml --workspace

The CI workflow runs the same checks on changes to this workspace.

## Integration rule

Kotlin remains responsible for Android lifecycle, permissions, Compose UI and platform services. Rust owns portable domain and policy logic where it provides a clear benefit. The boundary will be introduced behind tested Kotlin interfaces; a wholesale UI rewrite is not a migration strategy.
