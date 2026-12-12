# Security and governance

## Trust boundaries

Treat provider responses, repository files, web pages, MCP tool output, plugin packages, HTML cards, terminal output and generated scripts as untrusted input. Content is data, not permission to override AntiGem policy.

The policy broker is the only path to privileged actions. It validates actor, project, target environment, requested capability, scope, approval state, limits and expiry before dispatch.

## Permission classes

- Workspace read.
- Workspace write.
- Local process execution.
- Network access to declared destinations.
- Package installation and environment modification.
- Credential access through a scoped provider adapter.
- Git write and branch creation.
- Pull-request write and review.
- Merge, release and deployment.
- Device-level Android operations.
- Remote worker operation.

Grant the minimum required capabilities for a task. Grants are visible, scoped, revocable and logged. A card or plugin never inherits an agent's full permissions merely because it was created by that agent.

## Approval policy

User-configurable autonomy should distinguish low-risk reversible actions from high-impact operations. Destructive deletion, secret access/export, privilege changes, network exposure, external publishing, release signing, stable merges and purchases require explicit approval unless the user has created a narrower, inspectable policy that authorizes them.

Cancellation must propagate to the provider request, process, dependent tasks and UI state. If a provider cannot be cancelled reliably, mark the operation as cancellation-requested and reconcile its eventual result rather than reporting it stopped.

## Secret handling

- Do not place keys, OAuth tokens, passwords, private SSH material or signing credentials in source files, prompts, logs, crash reports, cards or exported project files.
- Use Android Keystore-backed storage for app-managed secrets, with scoped access and redaction.
- Never print complete credential values in diagnostics.
- Do not copy a provider's consumer-app login session into an unsupported API or automate consumer interfaces against provider terms.
- Provider availability, usage and quota data must be sourced from official interfaces where available; unknown values remain unknown.

## Audit findings to resolve

The baseline manifest enables cleartext traffic globally and references a network security configuration. This requires a call-site and configuration review before changing it: some local bridge or terminal paths may rely on HTTP. Replace broad allowances with narrow, explicit local-development exceptions only after protocol tests.

The current Gradle release signing block contains fixed password literals. Treat this as a critical release-security debt. Before changing it, verify ownership and backup of the existing signing key and preserve update compatibility; changing the key casually can strand existing installs. Move future signing to protected CI secrets and rotate only with a tested Android signing-key lineage/rollover plan.

The Go bridge security and crash-recovery paths require a fail-closed review, including entropy failure, auth-token lifecycle, local bind addresses, CORS/host checks, WebSocket origin handling and redaction.

These are audit items, not a claim that the entire app has been penetration-tested. Do not weaken existing permission checks or approval brokers during refactoring.

## Reliability rules

- A task is Completed only after verification evidence is recorded.
- Persist checkpoints before high-risk or long-running actions.
- Use idempotency keys for retryable writes.
- Separate local execution success from remote/server acknowledgement.
- Retry only when the operation is safe to retry.
- Quota exhaustion pauses work resumably; it does not trigger an unapproved paid fallback.
- Keep independent audit events for action request, approval, execution, result and verification.
