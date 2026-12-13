# AntiGem GitHub Actions runner policy

## Goals

- Use GitHub-hosted standard Linux runners only.
- Keep routine CI at zero additional infrastructure cost.
- Keep pull-request validation read-only.
- Never let a validation runner push formatting changes or modify branches.
- Keep Android and portable Rust validation independently observable.
- Cancel superseded active and pending validation when a newer commit is pushed.

## Runner selection

Routine Android, Go bridge, and Rust validation use `ubuntu-latest`.

The repository is public, so standard GitHub-hosted runners are currently covered by GitHub's public-repository policy. Re-check GitHub's current Actions billing policy before changing repository visibility or selecting larger/specialized runners. Do not enable paid larger runners or external CI providers under this policy.

## Workflow responsibilities

| Workflow | Responsibility | Permissions |
| --- | --- | --- |
| `antigem-next-android.yml` | Go bridge tests, Android unit tests, unsigned ARM64 debug APK | `contents: read` |
| `antigem-next-rust.yml` | Rust formatting check, Clippy, workspace tests | `contents: read` |
| `release.yml` | Signed release builds and publishing from `standalone` | Release-only write access and release secrets |

## Queue and concurrency policy

- Each validation workflow has its own concurrency group.
- Pull requests are grouped by PR number; branch pushes are grouped by ref.
- `cancel-in-progress: true` cancels an active run when a newer commit arrives in the same workflow/PR group; the newest pending run is retained.
- Android and Rust use separate concurrency groups, so they do not cancel each other.
- This deliberately prioritizes validating the latest source over finishing superseded commits; inspect the newest run before treating a commit as validated.
- Use explicit job timeouts to prevent hung builds.

## Security rules

- Pull-request validation uses read-only repository permissions.
- Pull-request checkout steps must disable persisted Git credentials; validation code does not need the repository token after checkout.
- CI must not push commits, update branches, merge pull requests, publish releases, or access signing secrets.
- Formatting is checked with `cargo fmt --check`; CI must not auto-format and commit changes.
- Release publishing remains isolated in the release workflow and must only run through its intended protected release path.
- Never expose secrets to untrusted pull-request code.

## Operating procedure

1. Inspect the latest run and its job state before making additional commits.
2. If a job is queued, inspect its run and job metadata. A queued job has not executed tests yet.
3. If a job is in progress, avoid pushing repeated commits that supersede its pending validation.
4. After a workflow edit, verify the workflow YAML and confirm the new run reaches a terminal result.
5. Treat a green workflow as evidence only for the checks it actually ran; it is not a substitute for physical-device testing.

## Cost boundary

This policy assumes the repository remains public and uses standard GitHub-hosted runners. Private-repository usage, specialized/larger runners, artifact storage beyond applicable allowances, or future GitHub policy changes may introduce limits or charges. No paid service or self-hosted machine is part of this design.
