# Project plan coordinator and worker handoff

## Responsibility boundary

The Planning Model is a single read-only boss. It receives the objective, acceptance criteria, workspace, and an informational view of the configured workers. It may inspect/search the repository and return a proposal. It cannot execute commands, edit files, invoke Team MCP tools, message workers, or create tasks.

AntiGem's `ProjectRunCoordinator` owns validation, assignment, materialization, dependency wiring, dispatch, progress, and final acceptance. The user approves the proposal before any worker task is created.

## Plan generation and validation

The Planning Model returns JSON using version 1 of `ProjectPlan`. Every task has an app-independent proposal ID, title, detailed brief, measurable `doneWhen`, primary/secondary category, optional custom category, dependencies, additional required capabilities, and an optional peer-review requirement.

Before the plan is persisted, `ProjectPlanPolicy` checks:
- 1–11 tasks, bounded text fields, and unique safe task IDs.
- Known task categories; deployment/release is excluded and uses a separate approval workflow.
- Dependencies refer only to tasks in the same proposal and form an acyclic graph.
- No self-dependencies, duplicate dependencies, excessive required capabilities, or malformed IDs.

Worker IDs, assignment decisions, AntiGem task IDs, fallback permissions, and user approvals are app-owned fields. Values a model returns for those fields are discarded.

## User approval and routing

The review screen shows the plan summary, risks, every task, its acceptance check, and dependencies. In Manual mode the user selects a worker for each task. In Hybrid mode the user may lock a worker or leave the task automatic. Automatic mode routes all tasks using the run's priority.

Fallback is disabled unless the user explicitly enables it for a selected/locked task. That fallback is evaluated during plan approval if the selected worker is already unavailable; after the plan is accepted, worker ownership is stable. A later provider outage pauses/requeues the assigned work and does not silently reroute it. Independent peer review is a per-task user choice; when required, AntiGem needs a different eligible Claude/OpenCode worker with at least read access.

Worker provider/model/effort identity comes from the immutable project snapshot. The current implementation uses a generalist capability profile by default (built-in categories plus custom categories); it does not infer skill from a model name. This default is visible in the worker picker. A future capability-profile editor can narrow it per worker.

## Crash-safe materialization and dispatch

The coordinator first persists routing decisions and reasons. It then creates every root task with dispatch deferred and deterministic app-generated IDs, attaches task dependencies, and persists the accepted plan with every materialized task ID. Only after that durable snapshot exists does it enqueue ready tasks through the existing Teams scheduler.

If the app stops during materialization, a retry uses the same stored worker decisions and stable IDs. If the app stops during dispatch, pending-letter checks and the accepted snapshot allow the coordinator to resume without duplicating task creation or dispatch letters.

Only the exact deferred rows that match an unaccepted plan task, its stable app-generated ID, assigned roster member, objective, category, brief, acceptance check, and stored routing fields are accepted by the TaskEngine materialization guard. Ordinary task creation remains gated on plan approval.

Worker subtasks remain within the existing TaskEngine ownership, depth, per-root task, provider-health, and scheduler rules. A project run accepts at most 11 planned root tasks; the progress tracker accounts for the existing per-root task limit when reading descendant task rows.

## Peer review and final acceptance

Project peer reviewers use a separate read-only session, not the normal worker MCP session. The reviewer receives repository read/search tools only; it has no Team MCP token, task/message/note tools, shell, or write/edit capability. Its verdict is checked by AntiGem against the task result and app-captured evidence.

When all tasks and required peer reviews are DONE, the project moves to VERIFYING. The same read-only Planning Model then compares the workspace and app-recorded task evidence against the user's acceptance criteria. Only a validated `PASS` marks the project COMPLETED. An `ISSUES` decision is stored for the user's review; the system does not automatically dispatch remediation.

## Explicit limits

- The boss and peer reviewers cannot execute tests or commands; they inspect files and the evidence captured by worker sessions.
- A final ISSUES result pauses for the user. This stage does not automatically alter an accepted plan or launch remediation work.
- Deployment, publishing, payment, merge, release, and other outward/destructive actions remain separate approval-gated workflows.
- Provider availability, quota/billing blocks, and exact model/effort availability are checked through the existing Teams health mechanisms. No silent model fallback is used for project snapshots.
