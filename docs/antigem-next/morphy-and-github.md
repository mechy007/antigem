# Morphy and GitHub integration strategy

## Morphy-inspired workspace

Morphy's published documentation describes a workspace where project folders contain chats, notes and canvas files; projects can link to working code folders; canvases arrange chats, notes and cards; cards are small apps; and flows connect work steps. The published canvas documentation identifies JSON Canvas as the canvas file format.

Morphy's official security page, dated 8 December 2026, states that its source code is not public. AntiGem therefore implements its own workspace and runtime. Do not copy Morphy source, private APIs, assets, branding or undocumented file behaviour.

### Features to implement independently

- **Project folders:** a project links a workspace folder to an optional Git repository and an execution environment. Unlinking a project never deletes its code.
- **Canvases:** infinite touch-friendly boards with pan, zoom, multi-select, groups, minimap, keyboard navigation and saved focus views.
- **Agent panels:** several independent agent sessions visible together, with status, current task, cost/usage evidence, permission requests and output artifacts.
- **Cards:** isolated, small web apps or native panels for dashboards, previews, calculators, media players, trackers and project controls.
- **Flows:** typed task pipelines that connect chats, notes, cards, tools and deterministic steps. Each edge has an inspectable condition and output contract.
- **Plugins:** discoverable extensions with explicit manifests, versioning, signatures or trusted provenance, capability declarations and uninstall/rollback support.
- **Assistant coordinator:** a first-party assistant that can create projects, arrange canvases and coordinate agents only through the same policy broker as other agents.

### Interoperability and file model

Use open, documented formats where practical:

- JSON Canvas for canvas interchange.
- Markdown for human-readable notes and project instructions.
- JSON for versioned project, card and flow manifests.
- Standard Git repositories for source history.
- Ordinary files for generated artifacts.

A proposed AntiGem workspace layout (not yet a migration of existing app data):

    workspace/
      projects/
        project-id/
          project.json
          notes/
          canvases/
          cards/
          flows/
          artifacts/
          evidence/
      global/
        templates/
        plugins/
      .antigem/
        workspace.json

The application may store large or sensitive records in SQLite while exposing portable exports. A stable ID links a database record to a file artifact. Do not assume every existing AntiGem chat or note already uses this new layout; migration must be explicit and reversible.

Canvas import/export should preserve unknown JSON properties where possible. AntiGem-specific extensions belong in a namespaced property, not by changing standard JSON Canvas fields. Workspace file references are lexically validated and must be resolved through canonical-root checks at the filesystem boundary; checking for `..` alone does not prevent a symlink inside a project from escaping the project root.

### Card and plugin safety

A card is untrusted code. Render it in a restricted WebView/origin or isolated runtime with a restrictive Content Security Policy. It must not inherit provider credentials, raw filesystem access, Android permissions or unrestricted app bridges. It requests narrowly scoped capabilities from a broker. External links open through a controlled handler. Network access is denied unless declared and approved.

Plugins use a manifest with ID, version, publisher, license, entry point, declared capabilities, data access, network destinations, compatibility range and integrity metadata. Installation, update and removal are auditable. A plugin must not gain new permissions silently on update.

WASM/WASI is a candidate plugin runtime, not a locked decision. Validate Android support, sandbox limits, memory overhead, syscall surface and maintenance before adoption.

## GitHub as a first-class development service

GitHub is more than a source-code download button. It is an integrated engineering surface:

- Repository discovery, clone/import and working-folder linking.
- Branch creation, status, diffs, commits, tags and remotes.
- Issue and task linkage.
- Pull-request creation, review comments, checks and merge readiness.
- GitHub Actions workflow runs, logs, artifacts and release assets.
- Code review evidence and required acceptance checks.
- Templates for Android, Rust, websites, games and other project types.

Local Git must continue to work when network access or GitHub is unavailable. The project data model must not require a GitHub account; GitHub is an adapter over the Git and issue/PR domain.

### Authentication and permission boundaries

Use official GitHub OAuth or GitHub App flows and minimum necessary repository permissions. Keep access tokens in the Android Keystore-backed secret store or the platform's secure credential facility, never in a workspace file, canvas card, prompt, log or repository commit. Show the granted repository scope and provide revocation.

An agent's GitHub capability is distinct from its general file-edit permission. Read, branch write, PR write, Actions operation, merge and release permissions are separate. Stable-branch merges and releases require an explicit approval policy. Actions usage and quotas must be visible; do not assume they are unlimited or free.

### Repo dashboard card

A built-in GitHub card should show repository, current branch, working-tree state, open PRs, checks, recent workflow runs and latest release. It should work read-only by default. Each write action is separately permission checked and auditable.
