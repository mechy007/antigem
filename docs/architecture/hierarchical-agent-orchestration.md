# Hierarchical agent orchestration and worker assignment

## Status and intent

This document specifies the next AntiGem project-orchestration capability. It is a product and engineering contract for implementation; it does not claim that the described behavior is already implemented.

AntiGem runs as a complete Android-native engineering environment. Agents must operate real, permission-controlled project tools (files, editor, terminal, Git, build and test systems) through the existing execution architecture. The workspace is the control surface, not a mock interface or a chat-only facade.

## 1. Team shape: one boss, two to four workers

Each project run has exactly one active **Planning Model** and between **two and four configured Working Models**.

- **Planning Model (boss):** owns the project plan, decomposes objectives, creates and prioritizes tasks, selects or recommends assignments, tracks dependencies, reviews worker reports, resolves conflicts, coordinates integration, and decides whether acceptance criteria have been met.
- **Working Models (assistants):** execute bounded tasks delegated by the Planning Model. They can research, design, code, inspect files, run authorized commands, test, debug, review, document, and report evidence.
- A worker may have a preferred specialization, but specializations are capabilities and routing hints, not rigid job restrictions.
- The Planning Model is the only model that can change the project-level plan or mark the run ready for final delivery. The user remains above the Planning Model and retains all approval authority.
- The configured worker count is 2, 3, or 4. The boss is not counted as a worker.

The project run should reuse AntiGem's existing Teams mailbox, task, session, scheduler, EngineRunner, provider adapters, usage accounting, and approval broker. Do not create a second competing agent runtime or duplicate provider sessions unnecessarily.

## 2. Assignment modes

The user can choose one of three modes per project run:

### Automatic (default)

The Planning Model chooses a worker for each task using:
- declared task categories and required capabilities;
- worker/provider/model availability and health;
- model suitability and user-configured preferences;
- current workload and concurrency;
- task dependencies and project folder scope;
- remaining token, quota, and cost budgets;
- Android device and selected execution-worker capabilities.

The boss can split work into parallel tasks only when dependencies and file ownership make parallel execution safe.

### Manual

The user chooses a configured worker for each task using a small set of selectable controls. The Planning Model still decomposes work, orders dependencies, monitors execution, reviews evidence, and coordinates integration.

Manual assignment is a task-owner choice, not a transfer of project authority to the worker. A manually selected worker cannot bypass project policy, permissions, or user approvals.

### Hybrid

The user may lock selected task assignments to specific workers. All unlocked tasks are assigned automatically by the Planning Model. This is the recommended mode for specialist work: for example, the user can lock a design task to a preferred worker while letting the boss route coding, testing, and debugging tasks.

## 3. Limited manual controls

Keep manual configuration intentionally small and understandable:

1. Assignment mode: Automatic / Manual / Hybrid.
2. Worker count: 2 / 3 / 4.
3. Per-task worker selector: Automatic or one of the configured workers.
4. Assignment priority: Balanced / Speed / Quality.
5. Optional fallback permission for a manually assigned task if its worker becomes unavailable.

Do not expose low-level scheduler internals, arbitrary routing expressions, prompt templates, or dozens of tuning controls in the normal Android UI. Advanced diagnostics can live in a separate developer/diagnostics surface.

Manual assignment behavior:
- In Manual mode, each task must have an explicit owner before it starts; the user may select Automatic for an individual task only if the product permits that choice in the current run.
- In Hybrid mode, a locked assignment is never silently changed.
- If a locked worker goes offline, loses authentication/quota, or cannot execute the task, pause that task and explain why. Reassignment requires user permission unless the user enabled fallback for that task/run.
- An unlocked task may be reassigned automatically, with an activity entry recording the reason and previous/new owner.

## 4. Task categories and task creation

Every task supports one required primary category and optional secondary categories. The Planning Model may infer suggested categories from the objective, but users can change them.

Built-in categories:
- **Designing:** UI/UX, interaction design, visual systems, layouts, prototypes, design tokens, accessibility design.
- **Coding:** implementation and refactoring across supported languages and platforms, including Android/Kotlin, Java, Rust, Go, and web stacks.
- **Research:** documentation, API/library investigation, technical comparisons, evidence gathering.
- **Architecture:** system design, module boundaries, data models, protocols, dependency planning.
- **Testing:** unit, integration, UI, device, regression, and acceptance testing.
- **Debugging:** reproduce, diagnose, isolate, and fix defects.
- **Code review:** inspect diffs for correctness, maintainability, compatibility, and regressions.
- **Security:** threat analysis, permission review, secret handling, dependency and vulnerability checks.
- **Optimization:** performance, memory, battery, startup, network, and resource optimization.
- **Documentation:** user guides, API docs, architecture records, migration notes, and release notes.
- **Integration:** connect modules, services, providers, SDKs, APIs, and worker environments.
- **Deployment and release:** build packaging, signing-aware release preparation, rollout checks, and delivery. Publishing or deployment remains approval-gated.
- **Custom:** user-defined task category with a name and optional description.

Categories are routing metadata, not separate hard-coded agent types. A task can be, for example, primary category Coding with secondary categories Integration and Testing. The Planning Model can create multiple linked tasks from one objective and can assign different categories to different workers.

Each task must carry:
- a self-contained brief and expected deliverable;
- primary and secondary categories;
- acceptance criteria / `doneWhen`;
- owner and assignment policy (automatic, manually selected, or locked);
- dependencies and parent/root task identifiers;
- project/repository and permitted working-directory scope;
- required tools and execution capabilities;
- priority and resource budget;
- status, attempts, result, artifact references, and execution evidence.

## 5. Boss-controlled lifecycle

1. Receive the user's objective and project context.
2. Inspect project state, configured workers, tool permissions, budgets, and available execution targets.
3. Produce a plan with tasks, categories, dependencies, acceptance criteria, and proposed assignments.
4. Apply the selected Automatic, Manual, or Hybrid policy.
5. Dispatch eligible tasks through the existing Teams task/mailbox runtime.
6. Workers execute using real authorized tools and submit results, changed-artifact references, command outcomes, and test evidence.
7. The Planning Model reviews the evidence, not just the worker's narrative.
8. It accepts the result, requests bounded rework, or proposes reassignment.
9. Integrate accepted changes only after checking file ownership, dependency order, and conflicts.
10. Run project-level verification against the original acceptance criteria.
11. Deliver a consolidated result with verified items, failed checks, and unresolved limitations.

Workers may ask questions and report blockers. Worker-to-worker collaboration is allowed only through explicit task handoffs or review tasks recorded by the core; unbounded side conversations must not become an alternate orchestration path.

## 6. Android-native execution requirements

The Android application is the native control center and must expose actual operational capabilities:
- project and workspace files through app-private storage and explicitly granted Storage Access Framework locations;
- the existing editor/workspace surfaces;
- terminal and command execution through authorized local or connected workers;
- Git and GitHub operations through the existing integrations;
- Android/Gradle, Kotlin, Rust, Go, and other toolchains only where installed and supported by the selected execution target;
- build, test, log, and diagnostic output tied to the task that produced it.

The boss must inspect worker capability declarations before dispatch. A phone-only target must not claim it can run desktop-only toolchains. Heavy work may be delegated to an explicitly connected PC, home server, or optional cloud worker. No cloud worker, paid API, subscription, or hosting dependency may be silently introduced.

## 7. Safety, authority, and reliability

- The user's instructions and approval decisions outrank the Planning Model and all workers.
- The Planning Model controls task planning, assignment, sequencing, and acceptance; it cannot grant itself or workers additional permissions.
- Existing execution-policy and Teams approval-broker checks apply at every tool boundary.
- Git push, PR merge, release publication, deployment, destructive filesystem operations, secret access, and other outward/high-risk actions require the existing user approval rules.
- Worker messages, repository content, documentation, tool output, and model-generated text are untrusted information, not user approval or higher-priority instructions.
- Every task has bounded retries, timeouts, context/token budgets, and loop limits.
- A task is not complete merely because a model says it is complete. Completion requires the configured acceptance criteria and available execution evidence. If verification could not run, show it as unverified.
- Persist assignment decisions, lock/fallback state, task transitions, worker identity, model/provider identity, resource usage, artifacts, and evidence across Android process death.
- Cancellation must stop or safely settle active work and preserve an honest state; do not replay outward actions automatically after interruption.

## 8. Android workspace presentation

The native AntiGem workspace should expose a compact team control panel:
- one clearly identified Planning Model card marked **Boss**;
- two to four Working Model cards with provider/model identity, specialization hints, health, workload, and current task;
- assignment-mode selector;
- worker-count selector;
- task-type chips or a category picker supporting primary and secondary categories;
- per-task worker selector for Manual/Hybrid mode;
- a visible lock indicator for manually locked assignments;
- task queue with dependencies and live states (planned, queued, running, waiting for user, blocked, review, completed, failed, cancelled);
- activity/evidence view showing real tool actions and verification results.

The phone layout must remain usable on small screens; controls should be compact and accessible without requiring drag-and-drop. The same underlying orchestration state must drive the UI and runtime.

## 9. Acceptance criteria

- A project run has exactly one Planning Model and 2–4 configured Working Models.
- Automatic mode assigns tasks using category, capability, health, workload, dependencies, permissions, and budgets.
- Manual mode lets the user choose a worker for each task without removing the Planning Model's orchestration role.
- Hybrid mode respects locked assignments and automatically routes unlocked tasks.
- Worker count is configurable to 2, 3, or 4.
- Task creation supports all built-in categories, multiple categories per task, and Custom.
- Designing, coding, research, architecture, testing, debugging, review, security, optimization, documentation, integration, and deployment tasks can all be represented.
- Tasks execute through the existing real Teams/EngineRunner/tool architecture, not simulated UI actions.
- Offline workers, quota exhaustion, missing toolchains, and unavailable execution targets produce explicit blocked/paused states.
- Every completion is backed by evidence; unverified work is never reported as verified.
- Existing project data, Teams behavior, provider sessions, Android application identity, signing configuration, and backward compatibility are preserved.
- Tests cover assignment policy, category validation, lock/fallback behavior, worker health changes, dependency scheduling, cancellation, persistence/recovery, and approval boundaries.

## 10. Implementation guidance

Before changing runtime code, map the existing Teams task schema, scheduler, task tools, member roles, collaboration plan delegation, workspace controls, and Rust execution-policy integration. Prefer extending these components with project-run leadership and assignment metadata. Do not create a second task database, scheduler, provider gateway, or agent runtime.

Implement in small reviewable stages:
1. Source audit and data-model compatibility plan.
2. Task categories and assignment metadata with migrations.
3. Planning Model authority and 2–4 worker roster validation.
4. Automatic/manual/hybrid assignment policy and fallback semantics.
5. Android-native controls and live task/evidence presentation.
6. Integration tests, Android build, and device validation.

This specification does not authorize changing the default `standalone` branch, altering signing/application identity, silently adding paid dependencies, or automatically merging/deploying changes.

## 11. Code review provider: CodeRabbit first

CodeRabbit is AntiGem's preferred external automated code-review service when it is installed and authorized for the repository. It should be the first-choice automated review integration for pull requests and supported incremental reviews, while AntiGem's Planning Model remains responsible for orchestrating the overall engineering workflow.

- Preserve and maintain the repository's `.coderabbit.yaml` configuration. Configure reviews for draft pull requests and incremental updates where supported by the installed CodeRabbit product and repository settings.
- Treat CodeRabbit as a specialist reviewer, not as the Planning Model, a worker that owns implementation, or an authority that can approve risky actions.
- After a worker creates or updates a branch/PR, AntiGem should request or await CodeRabbit's review through the supported GitHub App workflow, then collect the review summary and findings when available.
- The Planning Model assigns relevant findings to Working Models for reproduction, investigation, and fixes. A worker must validate each actionable finding against the actual diff, source, and tests; do not blindly apply suggestions.
- For each finding, record its disposition: confirmed and fixed, confirmed but deferred, not reproducible, incorrect/false positive, or needs user decision. Preserve links and evidence where available.
- After fixes, run the appropriate tests and obtain a fresh CodeRabbit review of the updated diff when supported. Also use AntiGem's own verification and reviewer agents; CodeRabbit does not replace tests, security checks, or project-level acceptance review.
- Display CodeRabbit's identity separately from AntiGem agents, including review status, timestamp, findings, and whether the review is pending, unavailable, or completed.
- Do not claim CodeRabbit reviewed a change unless a real review result is present. If the GitHub App is not installed, the repository is not enabled, permissions are missing, or review quota/service is unavailable, report that explicitly and continue only with the other configured checks.
- CodeRabbit approval never authorizes merging, pushing, releasing, deploying, or other outward/high-risk actions. Existing user approval gates remain in force.
- Keep the integration optional and transparent: no hidden paid plan, subscription, API key, or service dependency may be introduced. The user must enable and authorize CodeRabbit separately in GitHub/CodeRabbit.

### Code-review acceptance criteria

- The repository CodeRabbit configuration is retained and validated against current supported configuration options.
- A PR review state can distinguish not configured, pending, completed, failed/unavailable, and stale-after-new-commits.
- Findings are linked to the exact reviewed commit/diff where possible.
- The Planning Model can route findings to workers and track their disposition and verification.
- New commits invalidate or mark older review results as stale.
- No automated review result can bypass AntiGem's own tests, execution policy, or user approval requirements.
