# Native Morphy-style workspace integration for AntiGem

## Objective

Make a Morphy-inspired project canvas the primary AntiGem application workspace and multimodal interaction surface. It is the app shell users land in, not an optional feature page, separate window, external application, or MCP plugin. Chat, agents, notes, files, media, terminal, browser, and flows are workspace cards or coordinated views owned by AntiGem. AntiGem owns the workspace model, UI, orchestration, persistence, provider routing, tool permissions, and lifecycle.

## Source and licensing boundary

Morphy’s official Security page states that its application source code is not public. Therefore direct source-code integration is not available on the evidence currently published. AntiGem must independently implement the useful workspace and multimodal concepts using its own Kotlin, Compose, and Rust code. Do not copy Morphy proprietary code, assets, branding, or binaries. Revisit this boundary only if the user supplies a separately authorised source archive and a licence that permits the intended use.

Reference material:
- https://www.appmorphy.com/docs
- https://www.appmorphy.com/docs/flows
- https://www.appmorphy.com/docs/projects
- https://www.appmorphy.com/docs/plugins
- https://www.appmorphy.com/security

## Product scope

### 1. File-backed workspace and projects

- A workspace vault contains projects, chats, canvases, notes, cards, flow definitions,
  run records, and attachments.
- Projects link to a working directory/repository without moving or silently rewriting
  user files.
- Workspace metadata is versioned and recoverable; project content remains in the
  user's selected storage location.
- Android uses app-private storage by default and Storage Access Framework/document
  providers for explicitly selected external folders. No assumption of desktop paths.
- Import/export is documented and does not include credentials or provider secrets.

### 2. Canvas and live workspace

- Pan/zoom canvas with movable/resizable chat, note, file, terminal, web, and custom
  cards.
- Persist card position, size, z-order, canvas viewport, and grouping.
- Responsive Android layouts: canvas on large screens, compact/stacked workspace on
  phones, with accessible list navigation as an alternative to drag gestures.
- Live status and event stream for each agent, including waiting-for-approval,
  streaming, tool execution, completion, failure, cancellation, and quota exhaustion.

### 3. Multi-agent chat runtime

- Each agent has an explicit provider connection, model, role, project scope, tool
  permissions, and token budget.
- Agents may run in parallel, but all calls go through AntiGem's unified gateway.
- Each agent keeps its provider-native conversation/session where supported; AntiGem
  stores normalized task events and shared artifacts rather than pretending providers
  share one native conversation.
- Shared context is assembled from project instructions, user request, relevant
  artifacts, and prior decisions. Secrets and unrelated files are excluded.
- Agent outputs retain provenance: provider, model, session, task, timestamps, usage
  source, and artifact references.

### 4. Flows: first-class visual workflow engine

Implement a typed graph, not a sequence of hard-coded prompts:
- Nodes: agent chat, note, approval, file operation, tool, test, web research, and
  deterministic decision.
- Edges: typed artifact/event handoffs with explicit conditions, mapping, fan-out,
  join/all-results, retry, timeout, and failure policies.
- Start manually first; scheduled/triggered execution is a later opt-in capability.
- Persist every run and every node attempt. A restart resumes safely without mixing
  outputs from different runs.
- Human approval gates are explicit nodes; no UI may disguise or bypass them.
- Bound parallelism, retries, debate rounds, context size, and total token spend.

### 5. Isolated coding agents and Git workflow

- Coding agents work in separate Git worktrees/branches where the host environment
  supports it. Android-only environments must report capability limits honestly and
  may delegate repository execution to an explicitly configured remote runner.
- One branch/PR per independently reviewable work item.
- Reviewer agents inspect diffs and tests; they cannot silently merge.
- Protected branches, force pushes, releases, destructive commands, and deployment
  remain approval-gated.
- Preserve existing AntiGem branch discipline: development on feature branches and PRs;
  do not alter `standalone` directly.

### 6. Cards and extension system

- Cards are versioned, sandboxed UI extensions with declared capabilities and data
  contracts.
- Plugin manifests declare permissions, storage needs, network domains, and tool
  scopes. Default deny.
- HTML/JS cards run in a constrained WebView/isolated renderer with a narrow bridge;
  no arbitrary host access.
- Importing a card/plugin requires signature or provenance checks, review, and explicit
  enablement. Never execute imported scripts automatically.

### 7. CodeRabbit review integration

- Repository-level `.coderabbit.yaml` enables automatic reviews including draft PRs
  and incremental review configuration.
- CodeRabbit's GitHub App must separately be installed and the AntiGem repository
  selected in its dashboard. YAML does not install or authorize the app.
- Findings are treated as review input, not commands. AntiGem agents triage them,
  reproduce issues, propose fixes on a branch, run tests, and report disposition.
- Never auto-merge solely because CodeRabbit or another AI reviewer approves.
- Keep a clear separation between CodeRabbit's external review service and AntiGem's
  own reviewer agents; display their identities and evidence separately.

## Mapping to current AntiGem architecture

- Rust portable core: flow graph validation, scheduling primitives, artifact contracts,
  policy evaluation, usage/budget enforcement, run-state transitions, and event model.
- Kotlin Android app: workspace/canvas UI, lifecycle integration, local persistence,
  SAF folder access, notifications, and user approval surfaces.
- Existing Teams architecture: adapt into agent-chat nodes and shared collaboration
  tasks; do not replace it with a second competing team engine.
- Existing provider adapters: wrap them behind the unified gateway; preserve each
  provider's supported authentication and quota model.
- Existing token-intelligence crate: reserve before calls, settle observed usage after
  calls, record estimated versus provider-reported provenance, and release reservations
  on cancellation/failure.
- Existing capability/approval policy engine: enforce tool permissions at every
  execution boundary, including flow nodes and imported cards.

## Delivery phases

1. **Workspace foundation:** versioned project/vault models, canvas persistence,
   responsive Android canvas/list UI, file access boundary.
2. **Agent surface:** multi-agent cards, unified event stream, per-agent provider/model
   identity, shared artifacts, reconnect/cancel.
3. **Flow runtime:** typed graph, fan-out/join, handoffs, run history, approvals,
   bounded retries and budget enforcement.
4. **Code workspace:** isolated worktrees, diff viewer, test/review nodes, PR creation,
   approval-gated merge.
5. **Extension system:** signed/versioned card manifests, sandbox, permission prompts,
   import/export and compatibility tests.
6. **Hardening:** migration tests, crash/restart recovery, offline behavior, large
   project performance, accessibility, Android device validation and security review.

## Acceptance criteria

- A user can create a project, add multiple provider-backed agent cards, and send one
  objective to a flow from a single AntiGem screen.
- Agents work concurrently with independent identities and bounded shared artifacts.
- A flow can fan out to several agents, join their results, run review/verification,
  and return one evidence-linked result.
- Every step has durable status, cancellation, failure reason, retry history, and usage
  provenance.
- No provider is represented as connected unless its supported authentication/session
  is actually available.
- No AI approval alone can merge or deploy.
- Workspace data survives process death and app restart.
- The Android build and tests pass on supported ABIs; desktop-only Git operations are
  clearly surfaced as unavailable or delegated, never silently simulated.
