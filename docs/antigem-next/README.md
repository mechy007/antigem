# AntiGem Next

AntiGem Next is the long-term evolution of AntiGem into a universal, Android-first creation environment that can also run on desktop Linux, Windows, macOS and remote computers.

It combines three complementary ideas:

1. **AntiGem as the existing engineering foundation:** Android IDE, terminals, provider integrations, execution environments, editor, browser, teams, memory and automation.
2. **GitHub as the development backbone:** repositories, branches, issues, pull requests, reviews, Actions, releases and portable Git workflows.
3. **Morphy as a workspace reference:** file-based projects, canvases, side-by-side agents, cards, plugins and visual workflows.

This is an independent implementation. Morphy's official security page says its source code is not public. We will use documented interoperability formats and original code, not copy proprietary code, assets, branding or internal protocols.

## Product principles

- Android-first, not Android-only.
- Universal creation: software, websites, games, media, data, research, automation and other digital work.
- Local-first, portable project data with optional remote execution.
- Rust for portable domain logic and policy; Kotlin for Android lifecycle, native APIs and the current Compose UI.
- Real multi-agent collaboration: independent analysis, evidence exchange, peer review, debate, accountable decisions, execution and verification.
- Token efficiency through transparent accounting, bounded budgets, relevance-based context selection and safe resumable work.
- Free-first operation. No hidden paid fallback, quota bypass, surprise purchase or mandatory hosted service.
- Maximum autonomy within explicit, inspectable permissions and approval policies.
- Existing AntiGem features remain supported during migration. No removal without an equivalent, tested replacement and a migration path.

## Current implementation status

This branch starts from the verified AntiGem baseline and adds an isolated Rust workspace with three crates:

- antigem-core
- agent-protocol
- token-intelligence

The first tests cover identifier validation, task-state transitions, dependency graph integrity, measured usage aggregation, budget decisions and preservation of mandatory context.

**The Rust crates are not yet wired into the installed Android app.** The existing Kotlin and Go runtime remains authoritative until each replacement is integrated and tested. The branch-specific CI workflow validates the new Rust workspace.

See:

- architecture.md
- morphy-and-github.md
- migration-and-compatibility.md
- security-and-governance.md
- audit-status.md
