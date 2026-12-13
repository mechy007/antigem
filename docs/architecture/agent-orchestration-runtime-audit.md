# Agent orchestration runtime audit

## Audit baseline

- Repository: `mechy007/antigem`
- Audited branch: `antigem-next`
- Audited head: `2396ace79b7d28f339db0abb691e15bad2f90197`
- Default/stable branch: `standalone` (not modified)
- Scope: compare the approved boss-led orchestration specification with the existing Kotlin Teams runtime, SQLite persistence, scheduler, collaboration workflow, and Android task UI.

This is a source-level audit and implementation gate. It does not claim that hierarchical project orchestration is already implemented.

## Existing runtime that should be reused

| Concern | Existing source | Current responsibility |
|---|---|---|
| Team/member state and lifecycle | `data/teams/TeamCore.kt`, `TeamModels.kt` | Member/team/company state, app lifecycle, EngineRunner ownership |
| Provider/session execution | `data/teams/engine/EngineRunner.kt`, `TeamTurns.kt` | Reuses native provider backends and focused sessions |
| Task persistence | `data/teams/store/TeamsDb.kt` | SQLite task, session, letter, activity and usage records |
| Task lifecycle | `data/teams/tasks/TaskEngine.kt`, `TaskTurns.kt` | Task creation, dependency gating, dispatch, review, rework, settlement |
| Scheduling | `data/teams/mail/Scheduler.kt` | Mailbox-driven dispatch, health checks, concurrency and recovery |
| Permission enforcement | `data/teams/safety/Broker.kt`, `Policy.kt`, Rust execution-policy | Existing approval and tool-boundary policy |
| Workspace collaboration | `data/teams/collaboration/WorkspaceCollaboration.kt` | Bounded analysis → peer review → arbitration using existing member sessions |
| Android task UI | `ui/teams/TasksUi.kt`, `TeamPage.kt`, `WorkspaceScreen.kt` | Task list/detail and workspace surfaces |
| Existing tests | `app/src/test/java/ai/antigem/data/teams/TeamsPhase*.kt` | Regression coverage for Teams phases |

The existing mailbox/scheduler/session runtime is the correct execution substrate. A second scheduler, task database, provider gateway, or session manager would create conflicting sources of truth and must not be added.

## Important gaps against the approved specification

### 1. There is no project-run entity

The current durable entities are members, teams, letters, sessions, and tasks. There is no persisted project run with a stable objective, one planning-model identity, a configured worker roster, assignment mode, assignment priority, run lifecycle, or project-level acceptance record.

`CompanySettings.chiefId` is a company-level chief reference; it is not a project-scoped Planning Model contract and does not enforce one boss per run.

### 2. Task ownership is currently direct and mandatory

`TaskEngine.NewTask.to` is mandatory. `TaskEngine.create` resolves it directly to a member or a team's lead and immediately dispatches once dependencies settle. There is no task category, automatic candidate selection, manual lock, hybrid policy, or explicit fallback permission.

### 3. Current collaboration is not the boss-led engineering workflow

`WorkspaceCollaboration` accepts 2–4 selected participants and performs independent analysis, peer review, and arbitration. Its own contract says it performs no implementation and no automatic code execution. It is useful as a bounded analysis/review primitive, but it is not the project orchestrator and must not be relabelled as one.

### 4. Existing scheduler concurrency is not a worker roster

`Scheduler` limits concurrently running members to the company setting (1–4, default 2), with power/thermal constraints. That is a runtime concurrency limit, not a configured roster of 2–4 Working Models. The boss must not consume a worker slot or be counted as a worker.

### 5. Task persistence needs a forward-only migration

`TeamsDb.VERSION` is 7. `TeamTask` is mapped explicitly in `putTask` and `taskOf`; new fields therefore require both a forward SQLite migration and complete read/write mapping. Existing records must decode to safe defaults. No destructive table recreation or changes to the existing application identity/signing configuration are needed.

### 6. Android task creation/detail UI has no orchestration controls yet

The current task dialog selects a member/team directly. Task detail exposes the current owner and lifecycle actions. It does not display category metadata, assignment provenance, lock/fallback state, project boss, worker roster, or assignment rationale.

### 7. CodeRabbit is connected but automatic review is not guaranteed

The PR #10 CodeRabbit bot comment confirms that the repository does not receive automatic reviews because it has fewer than 10 stars, and explicitly asks for a manual review trigger. The repository YAML is therefore not proof that every PR is automatically reviewed. AntiGem must show the actual review state and never synthesize a successful review.

## Required implementation model

Implement project orchestration as an extension of Teams, not a new agent runtime.

### Persisted project run

A project run needs:
- stable ID, project/workspace reference, objective and acceptance criteria;
- exactly one Planning Model member/provider/model identity;
- 2–4 configured Working Model member/provider/model identities;
- assignment mode: automatic, manual, or hybrid;
- priority: balanced, speed, or quality;
- run state, timestamps, cancellation/recovery state, and final evidence summary.

A run must snapshot its roster and routing configuration. Editing a member's general profile later must not silently rewrite an in-progress run.

### Task metadata

Extend tasks with:
- project-run ID;
- primary category and validated secondary categories;
- assignment mode/provenance;
- selected/locked worker identity;
- explicit fallback permission;
- assignment rationale and decision timestamp.

The current `owner` remains the concrete executor so the existing scheduler and task tools continue to work. A task must never enter the mailbox with an unresolved owner.

### Assignment rules

- Automatic: Planning Model selects only eligible workers in the run's configured roster, considering category capability, provider/model health, quota/budget, workload, dependencies, permissions, and execution target.
- Manual: user-selected owner is required before dispatch; Planning Model still controls plan, dependencies, monitoring, evidence review, and integration.
- Hybrid: locked assignments remain immutable; unlocked tasks use automatic selection.
- Locked worker unavailable: pause/block and surface the reason unless fallback was explicitly enabled.
- Every reassignment records previous owner, new owner, actor, reason, and whether it used an allowed fallback.
- The Planning Model is the only model allowed to revise the project plan or recommend project completion. The user remains the final authority.

### Categories

Use stable IDs rather than free-form display labels for built-ins:
`designing`, `coding`, `research`, `architecture`, `testing`, `debugging`, `code_review`, `security`, `optimization`, `documentation`, `integration`, `deployment_release`, plus `custom`.

Custom categories need a bounded name/description. Categories are task metadata and capability-routing hints, not hard-coded worker identities.

## Implementation sequence and gates

### Phase 1 — durable contracts and pure policy

1. Add project-run and roster models with strict validation (one boss, 2–4 distinct workers, boss excluded from worker count).
2. Add assignment/category value types and a pure deterministic policy layer.
3. Add SQLite tables/migrations and complete task field mappings with safe defaults.
4. Add tests for validation, category normalization, manual locks, hybrid routing, fallback denial, unavailable workers, and backward-compatible persistence.
5. Do not dispatch a task unless its owner is resolved and its run/permission state is valid.

### Phase 2 — boss planning and delegation

1. Add a project-run coordinator that invokes the configured Planning Model through existing provider/session abstractions.
2. Convert its structured plan into ordinary Teams tasks and dependency edges.
3. Require bounded structured output validation; reject malformed/duplicate/cyclic task graphs.
4. Keep all worker work inside existing mailbox, task, EngineRunner, approval, budget, and evidence systems.
5. Add cancellation and process-death recovery without replaying outward actions.

### Phase 3 — Android controls

Add a compact run setup and status surface for boss, 2–4 workers, assignment mode, worker count, priority, categories, per-task assignment/lock, fallback permission, and evidence. The UI must observe the persisted runtime state; it must not maintain a second shadow orchestration state.

### Phase 4 — review and verification

1. Integrate CodeRabbit as a review source only when a real result exists.
2. Record the exact reviewed commit and mark findings stale after new commits.
3. Route validated findings through Teams tasks.
4. Run unit/integration tests and Android build; record CI results and device validation separately.
5. Preserve user approval for pushes, merges, releases, deployments, and destructive operations.

## Non-negotiable regression checks

- Existing task rows and all existing Teams flows remain readable after migration.
- Existing task creation, dependency dispatch, review/rework, cancellation, retry, and process-death hold behavior remain intact.
- Existing provider sessions and EngineRunner are reused.
- No project run can have zero or multiple bosses, fewer than two or more than four workers, or count the boss as a worker.
- Manual locks cannot be silently reassigned.
- Automatic routing cannot select a worker outside the run roster.
- Quota/health/toolchain failures block or pause work explicitly; no fake success.
- No paid service, cloud worker, API, or hosting is introduced silently.
- `standalone` remains untouched.

## Verification status

This audit was performed against source files fetched from `antigem-next` at the baseline SHA above. No code, database, UI, or build behavior is changed by this document. Runtime implementation and test/build execution remain pending subsequent implementation PRs.


## Repository-wide reverse-engineering report

The current repository inventory, branch archaeology, Android/Go/Rust execution map, security findings and phased product integration plan are documented in [AntiGem repository reverse-engineering report](antigem-reverse-engineering-report.md). The report distinguishes source inspection from unverified runtime/device behavior and records the open CI/release safety proposals.


## Category-to-capability routing contract

Built-in primary and secondary task categories are mandatory capability requirements during assignment, not display-only metadata. A candidate must advertise every built-in category on the task, in addition to any extra technical capabilities and required execution targets. A custom primary category maps to a normalized `custom:<slug>` capability (for example, `Game Tools` → `custom:game-tools`). The capability registry that supplies candidate declarations must be wired to real provider/model and execution-target data before these scores can drive production dispatch.
