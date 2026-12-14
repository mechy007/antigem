# 10 · Storage, tools, code layout

## Files

On the phone, home is `filesDir/home`, so this is `filesDir/home/.antigem/teams/`. Members on the same phone can read it
(useful for "read your team notes"); the core owns writes.

```
~/.antigem/teams/
  company.json                 schema, settings (working at once, notifications, budgets, growth defaults, fresh-chat
                               rules per agent / model), chiefId
  YOU.md                       what every member knows about the user (lines carry who added them)
  teams.db                     SQLite (below)
  members/<memberId>/
    member.json                profile (01-concepts.md § Member profile)
    SOUL.md  SELF.md  PEOPLE.md  MEMORY.md
    notes/<topic>.md
  teams/<teamId>/
    team.json                  name, purpose, lead, members, folder, reach
    TEAM.md                    team rules and decisions
  faces/<memberId>-<lookHash>.png   cached still faces
  export/                      written packages
```

Plain Markdown for everything a person might read or edit; SQLite for everything that changes often or must survive a
killed process in one piece. SQLite is built into Android (`android.database.sqlite`), no new dependency. Writes to
Markdown go through one helper (temp file + rename) and are journaled in `growth` when Undo matters.

## `teams.db` tables

| Table | Key columns |
|---|---|
| `chats` | id, kind (dm/group/team/side), title, memberIds, hostId, teamId, mutedUntil, notifyMode, createdAt |
| `lines` | seq, chatId, speaker, text, replyTo, mentions, digest, taskRef, reactions, level, createdAt |
| `letters` | id, to, kind, chatId, taskId, from, text, refs, priority, rootId, createdAt, deliveredAt, settledAt |
| `sessions` | id, memberId, agent, nativeChatId, place, chatId, taskId, lastLineSeq, lastLifeSeq, setupHash, contextTokens, freshFrom, freshCount, archived, createdAt, lastTurnAt |
| `turns` | id, sessionId, memberId, startedAt, endedAt, outcome, finalText, evidence (json), usage (json) |
| `tasks` | 04-tasks.md § Task fields |
| `life` | seq, memberId, at, place, text |
| `signals` | id, kind, memberId, otherId, taskId, lineSeq, data, at |
| `growth` | id, memberId, file, op, before, after, because, at, undoneAt |
| `needs` | id, kind (approval/question/cant_work/proposal/budget/failure), memberId, taskId, chatId, payload, level, createdAt, resolvedAt |
| `routines` | id, memberId, schedule, instructions, postTo, notify, alsoAtNight, paused, lastRunAt, nextRunAt, stats |
| `activity` | seq, at, kind, memberId, teamId, chatId, taskId, text (the level-0 feed) |
| `usage` | turnId, memberId, place, providerId, modelId, tokensIn, tokensOut, tokensCached, usageSource, cost, projectRunId, taskId, at |
| `allow` | memberId, key (command prefix / tool), createdAt |

SQLite schema is versioned by `TeamsDb.VERSION`; JSON files carry their own schema markers. Migrations are forward code changes and must be tested offline.

## `team_mcp`: the 7 tools

Served by the app's local MCP server (`AndroidLocalBridgeServer`) as `McpEndpoint.TEAM`, name `team_mcp`, path
`/team/s/<sessionId>.<mac>` (02-runtime.md § Engine adapters). For global entries (Antigravity, dsh) the path is `/team`
and every call carries `me: "<sessionId>.<mac>"`, which the persona block gives the member. A call from a session that
has no turn running (+15 s grace) is refused: "Not a team member's turn."

Every tool name starts with `team_` (one allow / deny pattern covers them on every agent: Claude `mcp__team`, OpenCode
`antigem_team_*`). The other docs say `message`, `task`, `note`… for short. Descriptions are short and exact; inputs are lenient (names or ids, "tomorrow 9", stringified JSON); wrong inputs get
corrective errors listing valid shapes. The tool list is identical for every member (byte-for-byte), so prompt caches
stay warm; refusals come at call time.

| Tool | Params | Does |
|---|---|---|
| `team_info` | `about?` (member, team, "me", "tasks") | Roster (name, role, about, state, your People note, stats), teams, your open tasks; or details of one member/team/task |
| `team_message` | `to` (member, team, "you", chat id), `text`, `chat?` | Writes to a colleague (side chat), a team (its lead), the user (rules in 03 § Members writing to the user), or posts in a chat you are in. Replies come back as your next turn in the place you asked from |
| `team_task` | `action`: create / update / finish / ask / answer / block / reassign / cancel / list; `to`, `title`, `brief`, `done_when`, `needs`, `reviewer`, `id`, `summary`, `artifacts`, `question`, `options` | Everything about tasks (04-tasks.md) |
| `team_ask` | `question`, `options?`, `why` | A question card for the user (Needs you). Leads, members the user asked directly, and DMs only; others are told to ask their lead |
| `team_note` | `about` ("me", "lesson", "you", "team", a member name, a topic), `text`, `action?` (add / forget / search) | Memory, Self lessons, People notes, YOU.md lines, a lead's team rule suggestion (the user accepts); every write journaled with Undo; search returns matching notes |
| `team_later` | `when` ("in 2h", "friday 9:00", "every weekday 9:00"), `title?`, `instructions`, `post_to?`, `notify_me?` | **Suggests** a routine: a quiet Needs-you item; nothing is scheduled unless the user accepts (04-tasks.md § Recurring) |
| `team_manage` | `action`: add_member / update_member / create_team / move_member / set_lead / pause_member; fields | Leads (their team) and the Chief (company) only; others get "only leads can". Every change is an Undo card in the chat |

## Code layout (app)

```
ai.antigem.data.teams/
  TeamCore.kt              start/stop, state flows, actions (the only entry for UI)
  store/                   TeamsDb (SQLite), MemberFiles, TeamFiles, migrations, redaction
  mail/                    Letters, Scheduler, priorities, coalescing
  run/                     TurnRunner, ContextBuilder (fixed / changing parts), FinalText, Evidence
  engine/                  EngineRunner (moved out of JarvisTasks), per-agent adapters (persona, MCP, access)
  chats/                   routing, chains, queue, holds, transcripts, summaries
  tasks/                   task state machine, reports, review, splitting
  growth/                  signals, feedback for the next turn, journal + Undo, stats line, Agent Memory import
  health/                  MemberHealth (agent states, models, efforts, quota), backups
  attention/               levels, batching, TeamNotifier (channels, MessagingStyle, actions), TeamPetSignals
  timers/                  routines, WorkManager / AlarmManager glue
  mcp/TeamMcp.kt           the 7 tools
  safety/                  broker, outward rules, guards, budgets
ai.antigem.ui.teams/       TeamsPage, TeamPage, MemberPage, TeamChatScreen, NeedsYouSheet, TaskPage, editors, OfficeStrip
```

Rule: no file above ~600 lines; every module has JVM unit tests with a fake engine (`app/src/test`, junit +
kotlinx-coroutines-test are already set up).

## Shared pieces touched outside Teams

| Place | Change |
|---|---|
| `JarvisTasks` | its per-agent "start a hidden chat / reply / stop / watch" code moves into `EngineRunner`; Jarvis calls it (behaviour unchanged) |
| `ChatViewModel.conversations`, `AgentNotifier.eligible`, `ChatCompletionMonitor.onFinished`, `PackSignals` | ask `HiddenChats.isHidden(id)` (06-notifications.md § Step 1) |
| `AndroidLocalBridgeServer` | `McpEndpoint.TEAM`, route `/team` and `/team/s/*` |
| `AntiGemService` | appends the Teams status to its ongoing line |
| `PetAttentionEffects`, `PetGlancePanel`, pet menu | Teams signals and entries (07-pets.md) |
| `HomeLinks` / `HomeRouter` | Teams targets |
| `MainActivity`, `FloatingSwitcherWidget`, `PageOverview`, `AuthPreferences.floatingSwitcherItems` | the Teams page |
| New chat screen, chat ⋮ menu | Members, "Continue with a member…", "Give as task…" |
| Codex / Claude / OpenCode / dsh / AGY backends | accept a `TeamSetup` (persona file / instructions, MCP config, access) when started by `EngineRunner` |

## Bridge (Go) changes

- `pkg/claude`: port `CrewSpawn` from `antigem-vscode/bridge/pkg/claude/crew.go` as `TeamSpawn`
  (append_system_prompt_file, mcp_servers, strict_mcp, tools, allowed / disallowed tools, add_dirs, ask_tools →
  `--settings`), plus `--system-prompt-snapshot off`. Restart-for-new-setup keeps the session (resume).
- `pkg/opencode`: port the fork's `/crew` handler as `/api/opencode/team` (hidden agent per session with `system` and
  permission rules; reload).
- Nothing for Codex (per-thread config and `developerInstructions` go through `/api/codex/rpc`), dsh and AGY (global MCP
  entry + hidden block).
- `go vet` + `go test` for the new handlers.

## Export / import

- **Export** (Teams ⋮ → Export everyone, team ⋮ → Export team): one Markdown file `<name>.antigem-team.md` saved where
  the user picks: front matter `antigem-team: 1` / `name` / `exported`, a readable body (teams, members with role and
  soul, routines), and the data in one ```` ```json antigem-team ```` block (`TeamPlan`: teams with lead, members and
  TEAM.md notes; members with role, about, soul, look, agent + model as suggestions, access; routines). Never chats,
  letters, life log or secrets (keys and passwords are redacted); Self / People / Memory only with "Include memory and
  lessons".
- **Import** (Teams ⋮ → Import a team): the file is only read; the same review screen as templates (agents kept when
  on here, else the user's new-chat agent with a red note; models kept only with their agent), access capped at Edit,
  routines arrive **paused**, memory only with "Bring their memory and lessons too". Nothing is made until Create.
- Later: read the VS Code Crew package (`antigem-crew: 1`) and OpenMausBot / BotMRR packages, mapping their fields.


## Project-run persistence and usage attribution (Teams DB schema v10)

The v8 migration adds a `project_runs` table containing JSON snapshots of the objective, acceptance criteria, one Planning Model identity, 2–4 Working Model identities, assignment mode, priority and run state. The snapshot preserves each member provider/model selection so profile edits do not silently change an active run. Task rows add nullable project-run, category, assignment source, lock, fallback and reason fields; legacy tasks remain outside any project run. Task read/write mappings must remain symmetrical when these fields evolve.

The v9 migration persists provider-enforced read-only planner/reviewer roles on sessions. The v10 migration adds nullable `projectRunId` and `taskId` attribution to usage rows and an index for project-run rollups. Existing usage rows remain unassigned; they are not retroactively attributed or counted as project usage.

Every project Planning Model planning/final-acceptance turn is tagged with its run ID. Worker and peer-review turns are tagged with their task ID; the run ID is resolved from the task (or its root task). The existing source-aware usage ledger remains authoritative: provider-reported and estimated tokens are included with their source classification, while unknown usage is counted as an unmeasured turn and never presented as zero-token work. Cached input is a subset of input tokens, not an additional total.

The Project Runs card displays the run's known token total, input/output split, total recorded turns, and unmeasured turns. This is accounting/visibility, not quota enforcement: it does not claim to predict provider billing or prevent provider limits from being reached.
