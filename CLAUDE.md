# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project

Togger — a Scala full-stack app for logging everyday developer activity, with a lightweight project-management
tool (organizations → projects → tasks → task statuses → log entries) and analytics dashboards. Ships as both a
web app and a Tauri desktop app (same ScalaJS frontend, same http4s backend embedded via GraalVM native image).

## Dev environment

This repo uses `devenv`/`direnv` (`.envrc` → `use devenv`) to provision `sbt`, `nodejs`, GraalVM, and a local
Postgres 13 instance (`services.postgres` in `devenv.nix`). Enter the shell before running anything (`direnv
allow` once, or launch a shell where `.envrc` has been sourced). Useful devenv scripts: `kill-pg`, `reset-pg`
(runs Liquibase drop/update against `liquibase-local.properties`).

Backend tests connect to a real local Postgres database `togger-test` with user `togger_account` /
`togger_password` on port 5432 — hardcoded in `b-05-common/.../db/TgTestTransactor.scala`. Postgres must be
running before running any backend test suite (there is no embedded/mocked DB for most specs, though
`otj-pg-embedded` is a test dependency in some modules). Each spec (`TgDbSpec`/`BusinessTgDbSpec`) truncates its
known tables before and after each test, so specs in `b-auth-app-core` run with `parallelExecution := false`
(shared DB, avoids cross-test interference).

## Common commands

The build runs on sbt 2.x (Scala 3 build definition, project code still Scala 2.13). Things that differ from sbt 1:
`%%` already carries the platform suffix (no `%%%`; JVM-only libraries in a cross project go in `.jvmSettings`),
`test` only re-runs changed/failed tests (use `testFull`), outputs live under `target/out/`. Run scripted commands
through the thin client, `sbt --client "<command>"`, which talks to the sbt server that is already running (delete a
stale `project/target/active.json` if the client reports "server connection closed"). Frontend tests need `node` on
PATH (devenv shell).

There is no root/aggregate sbt project or command aliases in `build.sbt` — target individual projects by their
`lazy val` name (not the `name :=` string), e.g.:

```
sbt backendMain/compile
sbt backendMain/run
sbt "backendAuth/testOnly com.togger.account.AccountServiceTest"
sbt backendDatabase/test
sbt frontendMain/fastLinkJS      # dev ScalaJS build, used by `npm run dev`
sbt frontendMain/fullLinkJS      # prod ScalaJS build, used by `npm run build-*`
sbt scalafmtAll                  # format (see .scalafmt.conf)
```

Project-name → directory map (see `build.sbt`):

| sbt project           | directory              |
|------------------------|-------------------------|
| `frontendCore`         | `f-core`                |
| `frontendMain`         | `f-main`                |
| `backendCore`          | `b-05-core`             |
| `backendCommon`        | `b-05-common`           |
| `backendDatabase`      | `b-05-database`         |
| `backendDiskSync`      | `b-05-disk-sync`        |
| `backendDeliveryHttp4s`| `b-06-delivery-http4s`  |
| `backendMain`          | `b-07-main`             |
| `backendAuth`          | `b-auth-app-core`       |
| `backendAi`            | `b-05-ai`               |
| `backendMcp`           | `b-08-mcp` (Scala 3)    |
| `tgMacros`             | `c-00-tg-macros` (cross)|
| `tgCommon`             | `c-01-common` (cross)   |
| `httpEndpoints`        | `c-03-http-endpoints` (cross) |

Cross-projects (`c-*`) are compiled for both platforms; append `.js`/`.jvm` in `build.sbt` deps, or use e.g.
`sbt tgCommonJS/compile` / `sbt tgCommonJVM/compile` on the CLI.

Frontend (npm/vite):

```
npm run dev            # vite dev server (port 5173, fixed for Tauri); shells out to `sbt print fastLinkOutputDir`
npm run build-web      # production web build
npm run build-desktop  # production build for Tauri (VITE_IS_DESKTOP_MODE=true via .env.desktop)
```

Note: `vite.config.js` runs `sbt` synchronously on startup to resolve the ScalaJS linker output directory
(aliased as `@linkOutputDir`), so `npm run dev`/`build-*` requires a working `sbt` on PATH and will trigger an
sbt run every time vite starts.

Desktop packaging (`justfile`, requires the Tauri CLI and a working sbt/GraalVM setup):

```
just build-tauri-backend <development|prod>  # sbt Universal package -> unpack into src-tauri/java, copy Liquibase changelog, write java/db-mode
just build-tauri-app       # npm run tauri build
just desktop-dev           # full build; the app uses db togger-local-development
just desktop-prod          # full build; the app uses db togger-local
just desktop-dev-clean / desktop-prod-clean   # sbt clean first
```

## Run modes

Besides the web and the desktop app, the same ScalaJS frontend runs as a backend-less **frontend preview**
(`VITE_IS_PREVIEW_MODE=true`, `.env.preview`): no HTTP call is made, all data lives in the browser's localStorage.

```
npm run dev-preview     # vite dev server in preview mode
npm run build-preview   # static preview build
```

- Build id = git short hash (`-dirty` with uncommitted changes); it prefixes every localStorage key
  (`PrefixedLocalStorage`), so a new build starts with fresh demo data and never reads an older build's data.
- Demo login: `admin@email.com` / `A!good_1_password_is_good` (admin, also the login page default) or `demo@togger.preview` / `demo` (`PreviewDemo`).
- Every frontend backend service has a `*FeServicePreview` twin (same trait, full in-memory logic) in the service's
  package; `TgSplitRender` picks the twin when `previewConfig.enabled`, and the real `*Impl` (the only code touching
  `ProtectedBackendClient`/`UnprotectedBackendClient`/`fetch`) otherwise.
- `PreviewModule` (`f-core/.../preview`) owns `PreviewDb` (typed JSON collections, one localStorage key each), the
  per-domain `*PreviewData` holders and `*PreviewSeed` seeders (demo data computed from `TgClock`). A new domain adds a
  data holder, a seeder (registered in `PreviewModule.seeders`, ids from `PreviewSeedIds`) and its twin service.
- The navbar has one sync button (`SyncButton`/`SyncService`) that calls `POST /project/export/sync/all` (`DataSyncService`): for every
  project of the account it imports all import paths, then exports. Two separate features: the *sync check*
  (`SyncPendingStore`) asks the backend every 30 s (fixed) whether something is pending and shows a dot on the button; the
  *sync execute* runs the same sync by itself every `SyncIntervalSettingsStore` interval (settings page, default 60 s) without
  the results modal (only a failure toast). The button spins and is grayed out while any sync runs, also in preview mode.
  A click on the button runs the sync and shows the tabbed results (`SyncResultsComponent`).
- Export/import actions answer "Export/import is not available in frontend preview mode"; their pending checks report
  nothing pending. Settings menu > "Reset preview data" re-seeds everything.

## Git hooks

`.githooks/` holds the git hooks (enable once with `git config core.hooksPath .githooks`). `pre-commit` rejects staged
personal paths. `pre-push` runs what the PR checks run (tpolecat CI mode compile, `scalafmtCheckAll`, `scalafix --check`,
all tests) against the running sbt server; it needs Postgres and a `togger-test` schema that is up to date. Skip it with
`SKIP_PRE_PUSH=1 git push`. Before every push, always ask the user whether the pre-push check should run; do not decide
that yourself.

## Rules for using sbt

- The user always has a manually started `sbt ~frontendMain/fastLinkJS` process running. Do not start another sbt
  JVM (each one is ~1 GB).
- To run tests, compile, or any other sbt command, use the thin client against that running server:
  `sbt --client "<command>"`. To only check that frontend changes compile, you can instead tail the watcher's output.
- Never kill sbt processes (no `pkill -f sbt`): that would also kill the user's watcher. The client needs no cleanup.

## Git worktrees

Never commit to `develop` directly. When the user asks to work on a new branch, always ask whether the branch should
be a git worktree or not; do not decide that yourself. Either way, start the branch from an up-to-date `develop`
(fetch first). A worktree is created with e.g. `git worktree add -b <new-branch> ../togger.worktrees/<name> develop`;
otherwise create the branch in the main checkout.

Always create new git worktrees in `togger.worktrees`, the sibling directory of the main checkout (`../togger.worktrees`
from the repo root; one subdirectory per worktree), not in `.claude/worktrees/` inside the repo.

## Architecture

**Module layering by prefix:**
- `c-*` — cross-platform (`crossProject(JS, JVM)`) shared code, compiled into both frontend and backend.
  `c-00-tg-macros` → `c-01-common` (DTOs, `TgError`, shared auth types, logging) → `c-03-http-endpoints`
  (Tapir endpoint *definitions* only, no server/client logic — one file per domain, e.g. `TaskEndpoints`,
  `OrganizationEndpoints`).
- `b-*` — JVM-only backend. `b-05-core` holds domain models + repo *traits* (interfaces); `b-05-database`,
  `b-05-common`, `b-auth-app-core` hold Doobie repo *implementations* (`*RepoImpl`) and controllers;
  `b-06-delivery-http4s` and `b-auth-app-core` hold `*Controller`/`*Service` classes that implement the shared
  Tapir endpoints as http4s server logic; `b-07-main` is the executable entry point that wires everything
  together and runs Liquibase/DB bootstrap.
- `f-*` — ScalaJS-only frontend. `f-core` has the actual UI (Laminar components under `ui/`, routing, backend
  HTTP clients under `backendcalls/`); `f-main` is the thin entry point (`FrontendApp`).

**Endpoint-first API contract:** a domain's Tapir endpoint is defined once in `c-03-http-endpoints` (shared),
then given a server implementation in the backend (`*Controller` in `b-06-delivery-http4s`/`b-auth-app-core`)
and consumed by the frontend via an sttp client (`f-core/.../backendcalls`). Changing a request/response shape
means touching the shared DTO in `c-01-common`, the shared endpoint in `c-03-http-endpoints`, the backend
controller, and the frontend caller/component.

**No DI framework — manual constructor wiring.** `TgServer.DependenciesModule` (in `b-07-main`) and
`AuthDependenciesModule` (in `b-auth-app-core`) wire the whole object graph by hand with `lazy val`s; new
services/controllers get added there and to the endpoint list passed to `HttpModule.createServer`.

**AI (internal only):** `TgAiClient` (trait, models and `TgAiError` in `b-05-core`, package `com.togger.ai`) is
implemented by `TgOpenAiClient` in `b-05-ai` using sttp-ai (OpenAI) on an fs2 sttp-client4 backend that
`TgServer.instance` acquires as a `Resource`. `TgAiService` resolves the API key per account through
`TgAiApiKeyProvider` (currently `TgNoApiKeyProvider`; DB-backed keys come later). No controller or endpoints.
`TgAiEndpoints` (enum in `c-01-common`, package `com.togger.ai`) lists every AI endpoint; its int `value` is the id of the
`ai_endpoints` table, which `AiEndpointSeedService` syncs on startup (inserts missing rows only). A new AI endpoint
is a new enum entry with the next free `value`.
`TgAiAction` (`b-05-core`/`b-05-database`, package `com.togger.tgaiaction`) is an account-scoped, unversioned action
(name, prompt, optional `TgPromptTemplate` id, model). It is bound to any number of `TgAiEndpoints` through
`tg_ai_action_endpoint`; `tg_ai_action_default` holds one default action per member, project and endpoint (it must be
bound to that endpoint). Not yet consumed by `MilestoneAiSummaryService`.

**MCP server (`backendMcp`, `b-08-mcp`):** a read-only MCP server built with Chimp, in its own **Scala 3.9** module that
depends on no other Togger project (Chimp's tapir/sttp are compiled with Scala 3.9, and the module overrides the
build-wide `dependencyOverrides` for that reason). It is a thin HTTP client of the backend: `McpApp` logs in as the `mcp`
account (retrying while the backend starts), then serves 19 tools (`tools/*Tools.scala`, one class per domain) on
`http://127.0.0.1:8090/mcp` by calling the existing endpoints with the session as bearer token. Tools return the
backend's `body` JSON as text. Config is env only: `TOGGER_BACKEND_URL` (default `http://localhost:8081`),
`TOGGER_MCP_HOST`, `TOGGER_MCP_PORT`, and `TOGGER_MCP_API_KEY` (if set, every MCP call needs it as bearer token).
The `mcp` account (`mcp@email.com`, admin type, member of every organization and project) is ensured on every backend
start by `McpAccountSeedService` in `b-07-main`, so projects created later get it at the next backend restart. `McpApp desktop` (first arg, like the
backend's `AppEnv`) also runs `CheckDesktopAppRunning` and exits when the Togger desktop app is no longer running; without
the arg it runs until stopped. Register
with `claude mcp add --transport http togger http://localhost:8090/mcp`. Run with `sbt --client "backendMcp/run"` (this
blocks the shared sbt server; alternatively run `com.togger.mcp.McpApp` from the exported classpath).

**Backend status page and sidecar control:** the page `/status` (`BackendStatusPage`, a `PublicPage`: no login, also
reachable from the login page) shows the version and state of the backend and the MCP server. Both answer a public
`GET /health` with `{"body": {"app", "version"}}` (backend: `HealthController` in `b-07-main`, shared
`HealthEndpoints`; MCP: `HealthRoute`, which is never behind the api key and answers while the MCP still logs in). The
version is `BuildInfo.version` (sbt-buildinfo, the dynver version / `TOGGER_FIXED_VERSION`). In the Tauri app the
processes belong to Rust (`src-tauri/src/processes.rs`, `ProcessManager`): it starts both sidecars at launch (not in
debug builds unless `TOGGER_SIDECARS=1`), stops them on exit, and a thread checks `/health` every 60 s, starting what is
down and restarting what runs another release than the app (`CARGO_PKG_VERSION`, compared as major.minor.patch;
backs off after 3 failed restarts; never undoes a stop by the user). Stop kills the tracked child and whatever listens on
port 8081/8090 if it is a Togger process (so processes left over from an older app version go too). `main.js` only
exposes `window.tgBackend` (`status`/`start`/`stop`/`restart`, Tauri commands `backend_*`); the frontend wraps it in
`BackendControl` (`ui/backendstatus`) and shows only the backend health when it is absent (web, preview twin
`BackendHealthFeServicePreview`).
The desktop app also lists and reads the log files of `~/togger/logs` on that page, through Rust (`src-tauri/src/logs.rs`,
Tauri commands `logs_list`/`logs_read`, so it works while the backend is down; `main.js` exposes `window.tgLogs`). File names
carry the local start time (`YYYYMMDDHHMMSS-togger-log.txt`, `-togger-mcp-log.txt`; `archived_logs_<date>.zip` are listed,
not readable); `logs_read` accepts only those two kinds and returns the last N lines. The frontend wraps it in `LogsControl`
/ `LogsStore` / `BackendLogsComponent` (`ui/backendstatus`); the page has a Status and a Logs tab (`TgTabs`), and in a browser only the status (no preview twin). The release build must produce the sbt version equal to the Tauri version.

**Tray icon and close-to-tray (desktop):** `src-tauri/src/tray.rs` creates the tray icon (macOS template image
`icons/tray.png`, black on transparent) with the menu Show Togger, one block of rows per sidecar (the state `▶️ Backend`/`⏹️ MCP`, then `⏹️ Stop` or `▶️ Start` and `🔄 Restart`; each acts on that sidecar only
through `ProcessManager`, the labels are refreshed by the tray itself every 5 s (a health check, independent of the sidecar monitor, which does not run in debug builds) and after each tray action), Team daily and Slacker (open their modals, only when logged in), Backend status, Sync now and Quit. Quit exits through `RunEvent::Exit`, which stops the sidecars.
The setting `closeToTray` (default on) lives in Rust (`settings.rs`, `settings.json` in the app config dir, commands
`desktop_settings_get`/`desktop_settings_set`) because the close handler needs it before the webview has loaded; the
window is only hidden when it is on **and** the tray icon was created (`TrayState` is managed only on success), and a click
on the dock icon (macOS `RunEvent::Reopen`) shows it again. "Sync now" shows the window and emits the Tauri event
`tray-sync`; "Backend status" shows the window and emits `tray-open-status`, which `TgSplitRender` (its root element is mounted logged in or
out, and the page is a `PublicPage`) answers with `router.route(BackendStatusPage)`; `main.js` exposes `window.tgDesktop`
(`getSettings`/`setSettings`/`onSync`/`onOpenStatus`/`onOpenTeamDaily`/`onOpenSlacker`), the frontend wraps it in
`DesktopBridge` (`ui/desktop`), `SyncButton` runs the normal button sync on the event, and the page Settings > Desktop
(`DesktopSettingsPage`) has the toggle (web and preview show that it is desktop only).

**Milestone steps and templates:** a milestone has a sequence of stages of `MilestoneStep`s (`milestone_step` +
append-only `milestone_step_version`, package `com.togger.milestone`). The `position` of a step is its **stage**: steps
with the same position run in parallel, stages run in sequence, gaps are allowed, and Shelf is alone in the first one.
The placement rules live in `MilestoneStepStages` (`c-01-common`, shared by the backend services and the frontend
preview): `CreateMilestoneStepReq` inserts a new stage at `position` (later stages move down) or, with `parallel`, joins
the last stage / the stage at `position`; `ReorderMilestoneStepsReq.stages` is `List[List[UUID]]` (outer = sequence, inner
= parallel); `NewMilestoneStepReq.stage` (default: its index) groups the steps of a new milestone. The position is part of
the version, so a reorder writes a new version only for the steps whose stage changes, all with the one change comment, which is
optional (missing or blank becomes "Reordered", `MilestoneStepStages.reorderComment`) and which the UI does not ask for; every other update needs a change comment (like Timebox). `MilestoneStepStatus` is Planned, InProgress, Done, Paused, Abandoned; Done and Abandoned
are the closing ones and need an end date. A step must lie inside the milestone range (`DateRangeValidation.validateWithinRange`),
and moving the milestone dates so that a step falls outside is rejected. A milestone can be Done with open steps (the UI
shows that as closed with unfinished steps); `FindMilestoneResp` carries `stepsTotal`/`stepsClosed`. `CreateMilestoneReq.steps`
creates the milestone with its steps in one transaction (`MilestoneWithStepsService`); `WorkDayCalendar.splitStages`
(on `splitEvenly`) spreads the milestone dates over the stages, the steps of a stage sharing the dates. Project-scoped templates work like task templates (versioned, `*Full` read models):
`MilestoneStepTemplate` (name + description) and `MilestoneTemplate` (name + description + the step templates of
each version by stage in `milestone_template_version_step`, whose `position` is the stage; the API takes `stages: List[List[UUID]]`
and answers a `stage` per step). Every new project gets the defaults, created in
`ProjectService.saveProject`; their text lives in `c-01-common` (`DefaultMilestoneStepTemplates`,
`DefaultMilestoneTemplates`) because the preview uses it too. A step template used by the latest version of a milestone
template cannot be deleted; deleting one drops it from older versions. Export/import: steps are part of
`MilestoneDumpData` (`steps` defaults to `Nil` for old dumps), the templates are the entity types
`milestonesteptemplates` and `milestonetemplates`; an import merges a template into the one of the project with the same
name (the defaults), and `ExportContentKey` matches them by content for the import check. The frontend has the
`MilestoneStep*`, `MilestoneStepTemplate*` and `MilestoneTemplate*` services with preview twins.

**Tasks belong to a milestone step:** `task_version.milestone_step_id` (nullable) is the only link; the milestone of a task
is the milestone of its step. Task DTOs are written with `milestoneStepId` and read with both `milestoneStepId` and a
derived `milestone` (filled from a batch step→milestone lookup in `TaskController`/`TimeboxController`), so frontend code
that only reads `task.milestone` is unchanged. SQL that grouped by the task's milestone joins `milestone_step`
(`TaskVersionRepoImpl.milestoneStepJoin`). Every milestone has a `Shelf` step (the `DefaultMilestoneStep` enum, matched by name), created with the milestone
as its first step (position 0, never reordered; a new or moved step goes below it) and added on startup to older milestones by
`ShelfStepSeedService`, which moves their steps down by one. A default step is read-only: it
cannot be edited or deleted (`DefaultStepCannotBeEdited`, `DefaultStepCannotBeDeleted`), no other step can take its name
(`DefaultStepNameReserved`), and it is not held to the milestone date range. Task badges show the milestone and the step
separately; choosing only a milestone puts the task in its Shelf step. The last step and a step with tasks cannot be deleted (`LastStepOfMilestone`, `StepHasTasks`), nor a
milestone with tasks (`MilestoneHasTasks`); deleting a step clears the link of older task versions (`ON DELETE SET NULL`).
`FindMilestoneStepResp` carries `tasksTotal`/`tasksDone` (done = the latest task version has an end date), which the home
page turns into one progress bar per step (`StepBar`: blue, green when the step is Done and all its tasks are done).

**Import as a new project:** `importNewProject` (`DataImportRepo.createProject`) keeps the project id from `project.json`
(`ProjectRepo.insertWithId`; the normal `insert` leaves the id to the DB) and takes the organization from the request; an
existing id is rejected with `ProjectError.ProjectAlreadyExists`.

**Export/import tombstones:** tasks and log entries are hard-deleted, so `TaskService.deleteTask` (the task and its log
entries) and `LogEntryService.deleteLogEntry` write a `deleted_entity` row (project, entity type = the export folder, id,
`deleted_at`) in the same transaction (`DeletedEntityRepo`). The export writes them into `index.json` as `deleted` (folder -> id -> time, part of the root
hash; a tombstone of an entity that exists again is left out; an index without the section still reads). The import
(`DataImportRepo.applyTombstones`) deletes a task or log entry that the tree deleted unless it changed after the
deletion (`Skipped`), and records the tombstone either way; an entity that the project deleted is not brought back by a
tree that has not changed it since, a newer copy comes back and clears the tombstone. "Changed" is the newest
`createdAt`/`updatedAt` in the entity, as in the index. The checks report `PendingDelete` (disk deleted, database still
has it: pending import) and `Deleted` (database deleted, disk still has it: pending export). The import asks for
confirmation in the UI (`ImportDeletions`) before it deletes. Milestones have tombstones too, and so do their steps, dates and summaries, which have no folder of their own
(they are nested in `milestones/<id>.json`): `DeletedEntityType.MilestoneStep`/`MilestoneDate`/`MilestoneSummary`
(`milestonesteps`, `milestonedates`, `milestonesummaries`) key a tombstone by the id of the child. `MilestoneService.deleteMilestone`
also writes the tombstones of its steps, dates and summaries. The import skips a tombstoned child unless the tree changed it
after the deletion, and never deletes what the services guard (a milestone or step with tasks, the default step, the last step:
`Skipped`). Deleted children are reported under their milestone; they have no `PendingDelete` status of their own, only the
milestone shows as out of sync. Other entity types are deleted from the tree without a tombstone.

**Log entry date:** a `LogEntry` has a `logDate` (the day it is for, `LocalDate`) apart from `createdAt` (the real time it
was written, set by the backend clock; the client sends only `logDate`). A task has at most one entry per `logDate`
(unique index on `(task_id, log_date)`, plus the `LogEntryAlreadyExistsForDay` check in `LogEntryService`), and the date
is editable: `LogEntryService.updateLogEntry` moves the entry and saves the new version in one transaction. Every
"day of an entry" (contributions, milestone history, AI summary, calendar, Gantt) reads `logDate`, never `createdAt`.
`LogEntryFilter` takes inclusive `LocalDate` `from`/`to`. `logDate` stays the last field of `LogEntry`/last column of
`log_entry` (the repo maps by position). Old dumps without `logDate` decode it as the UTC day of `createdAt`
(`LogEntryDumpData`); on import the tree's `logDate` wins for an existing entry only when the tree changed the entry
after the project did, and not when the task already has another entry on that day (reported in the result).

**Bulk log entries:** `POST /log-entry/bulk` (`CreateLogEntriesBulkReq`: task, text, status, `dates`) writes the same
entry on each picked day in one transaction (`LogEntryService.createLogEntriesBulk`; at most `LogEntryDays.MaxDays` = 366
days, errors `NoDatesSelected` / `TooManyDates`). `LogEntryDays.plan` (`c-01-common`, shared by the backend and the
preview twin) decides per day: a skipped day is never an error and carries one `SkipReason` (`OutsideTaskRange` = before
the task start or after its end date, then `AlreadyHasEntry`), reported in `CreateLogEntriesBulkResp.skipped`; existing
entries are never overwritten. The task dates come from the controller (`TaskDates`), so `LogEntryService` keeps its
constructor. On the create form the date badge (and the `@` trigger) opens `MultiCalendarPickerPopup`
(`ui/components`) instead of the single date picker: several days are toggled, work days, taken days and days outside the
task are disabled as before, and the badge shows "+N" for the extra days. `LogEntryComponent.datesSummary` is a note
("This log entry will be added to N days"); more than one day saves through the bulk endpoint, `selectedDatesVar` holds
the days and the form date is the earliest. The popup's "Pick days | Range" switch (`TwoWaySwitch.dayRange`) makes two
clicks add every free day between them (`DaySelection.clickRange`: either order, added to the days already picked, a click on a picked day
with no range started removes it, days
that cannot be picked are skipped and cannot be an end). Editing an entry keeps the single picker. Texts live in `LogEntryMoreDays`.

**Repeating an entry on several days in Slacker and Team Daily:** under the tiny calendar (`LogEntryCalendarComponent`
with a `DaySelectionState`) `DaySelectionPanel` has a "View | Select days" segmented control (back to "View" drops the picked days; the calendar gets an outline while selecting), quick picks (`DaySelectionChips`: rest of the
week, next 5 days, all remaining days, Team Daily adds "Until the due date") and Apply. In select mode a click only picks
or drops a selectable day (`DaySelection`), or with "Range" chosen (`DaySelectionState.rangeVar`) gives one end of a range
as in the create form; Apply copies the draft of the current day onto the picked days as ordinary
per-day drafts (`SlackerPlan.applyTo`, `TeamDailyPlan.applyTo`), which the existing submit saves one request per entry.
Rules: a day that has a draft or a saved entry is never selectable and never overwritten, Apply needs a draft on the
current day. Slacker can copy to its other missing days and to the upcoming work days (`TeamDailyTaskPlan.upcomingDays`,
not in a task-closing `SlackerScope`; the walk asks only for the missing days, `SlackerPlan.daysToSave` adds the drafted
upcoming ones); Team Daily to the upcoming work days (`TeamDailyPlan.upcomingDays`, up to the task's end date, at most
30) and to the missing past work days since the task's start (`TeamDailyPlan.pastDays`, the "Missing past days" quick
pick; the other quick picks are upcoming days only), so its `toSave`/review use `TeamDailyPlan.daysOf` (today plus the
days given a draft) and only a draft for the day of the saved `todayEntry` is an update. The calendar (and so the panel)
only exists when the task already has a log entry.

**Task description drafts:** the description editor text of the create task page, the edit task page and the quick create
modal is saved to localStorage by `TaskDescriptionDraftStore` (`ui/task`, key `tg-task-description-draft-<scope>-<account>[-<id>]`,
scopes create (id = project), edit (id = task), quick (no id, one per account)); only the description, through the shared
(build-id prefixed) `LocalStorage`. The save runs on every description change and on unmount (`WYSIWYGTextEditorSplit.flush`
first, because the editor debounces its output by 300 ms). A restored text is not the applied template body, so label
templates never replace it. Create and quick clear the draft after the task is created; closing the quick modal keeps it. Edit
offers a stored draft that differs from the saved description with a Restore / Discard (confirmed) note and saves nothing
until it is answered; the draft is cleared on a successful update or when the text equals the saved one.

**Log entry drafts:** the "Status for the day" forms of the edit task page (the new entry and each saved entry being
changed) keep their text, status and days in localStorage (`LogEntryDraftStore`, `ui/logentry`, key
`tg-log-entry-draft-<account>-<task>[-<entry>]`). As for the description, a stored draft that differs from the form is
offered with Restore / Discard (`DraftOfferNote`) and nothing is saved until it is answered; it is cleared when the entry
is saved or deleted. Restoring drops days outside the task or already taken. The edit task page reloads itself after
every task update; after Update and Archive / Unarchive it carries the unsaved log entry forms over in memory
(`EditTaskComponent.reloadKeepingLogEntries`) and restores them without asking.

**Task labels in the export/import:** a task file carries `labelsAssignedAt` (newest assignment time; a task update
rewrites all assignments at once) and the import replaces the labels of a task by the set of the newer side, so a swapped
label is not added next to the old one. A tree without the time (old) only adds. Clearing all labels leaves no time, so
it cannot be told from "never had labels".

**Auth:** bearer-token sessions (`AccountSessionRepo`), Tapir endpoints authenticated via `SecuredEndpoint`
(wraps the shared `baseEndpoint` with `securityIn(auth.bearer[String]())` + `SecurityLogic`, which has separate
JVM (`SecurityLogicJvm`) and JS (`SecurityLogicJs`) implementations). Passwords hashed with `scalapass`.

**Repo pattern:** each domain has a `*Repo` trait (interface, in `b-05-core`) plus a `*RepoImpl` (Doobie
`ConnectionIO`, in `b-05-database`/`b-auth-app-core`), each exposing its table name as a constant (e.g.
`AccountRepoImpl.ACCOUNT_TABLE`) that test specs use for cleanup.

**DB schema:** managed by Liquibase, changelog at `b-05-database/src/main/resources/liquibase/changelog.yaml`
(gitignored contents pattern relaxed — see `.gitignore` note in git log). On desktop app startup,
`BackendApp.setupDb` ensures the `togger_account` role, then the database; Liquibase (`LiquibaseOps`, never `dropAll`)
runs only on a database that was just created, and `CreateAdminAccount` seeds the admin account afterwards.

**One database per app version (prod mode):** `DbMode.Prod` uses `togger-local-X.Y.Z` (`DbNames.prodName`, from
`BuildInfo.version` cut to its release part, `0.5.0+3-abcd` -> `0.5.0`; a non-release version such as `ci` keeps the
legacy `togger-local`). Development mode keeps `togger-local-development`. `DbMigrationRunner` (`b-07-main`,
`com.togger.dbmigration`) creates the database if missing, applies the changelog and copies the data of the previous
version into it: the highest older `togger-local-X.Y.Z`, else the legacy `togger-local`, else nothing (fresh install).
The migrations **chain**: a source several releases back gets the rules of every release after it up to the target merged
(`DbMigration.chain`, `CopyRules.andThen`), in one copy. A derived-column function of a later release sees the row with the
source's column names, so it must not read a column an earlier release renamed.
The old database is only read, never changed or dropped. The copy is complete once the version is a row of
`db_migration_log`; a database without that row is dropped and rebuilt on the next start, and a failed migration drops
the new database and aborts startup. `DbMigration<X_Y_Z>` classes (registry `DbMigrations.all`) hold what changed since the previous release
as `rules: CopyRules` for the generic `TableCopier` (copies the columns both schemas have, same table names, FK
checks off, one transaction): renamed tables/columns, derived values for new NOT NULL columns, skipped tables. **Every
release adds its `DbMigration<X_Y_Z>` class, a no-op (`CopyRules.noChanges`) when the schema did not change**;
`DbMigrationsTest` fails when the Tauri version has none. The migration tests build the old schema from the frozen
`b-07-main/src/test/resources/liquibase-v0.5.0/changelog.yaml`.

**Web vs. desktop split**, both at build time and runtime:
- Runtime: `AppEnv` (`web`/`desktop`, first CLI arg to `BackendApp`; third arg is the `DbMode`, `development` → db `togger-local-development` (default) or `prod` → `togger-local`) selects `application-web.conf` /
  `application-desktop.conf` (`AppEnvSelector`), which controls log archiving and whether the backend runs
  a foreground desktop-lifecycle watcher (`CheckDesktopAppRunning`) vs. `IO.never` for web.
  On the frontend, `VITE_IS_DESKTOP_MODE` (set via `.env`/`.env.desktop`/`.env.web`) picks between
  `WebFrontendApp` and `DesktopFrontendApp` in `FrontendApp`, which differ in router origin
  (`http://localhost:5173` vs `tauri://localhost`) and startup delay.
- Packaging: the desktop build packages the http4s backend as a GraalVM native/Universal artifact and bundles
  it as a sidecar inside the Tauri app (`src-tauri/`); see the `justfile` targets above.

**Frontend routing/rendering:** Waypoint router (`TgRoutes`/`TgRouterImpl` in `f-core/routes`) defines pages as
ADT cases (`Pages.scala`); `TgSplitRender` maps the router's signal to the Laminar component for the current
page.

## Code style

Governed by `.scalafmt.conf` (2-space indent, 120 col) and `CONVENTIONS.md`. Key points from `CONVENTIONS.md`
worth following when writing Scala in this repo:
- Favor early returns, small single-purpose functions, and self-explanatory code over comments.
- Functional style: pure functions, immutability, composition (Cats/Cats Effect idioms already used throughout).
- Match existing styling/component patterns in a file rather than introducing new ones (especially in `f-core`
  UI components).

## Pull requests

- **Title:** a plain imperative sentence describing the change, without a conventional-commit prefix (no
  `chore(project):`, `test(backend):`, ...). The kind of change is the label, the area is the label (see below). Commit
  messages keep their conventional prefix.
- **Defaults:** assignee `@me`, project "Togger", milestone "First working version - team", and the PR description ends
  with the Claude Code attribution line.
- **Type label** (what kind of change): `🆕 feature`, `🐞 bug`, `🧱 refactor`, `🧪 test`, `📑 docs`, `🧹 chore`
  (workflows/tooling = chore).
- **Area labels** (where; at least one, and several when they apply):
  - `frontend`: changes to the frontend (`f-*`, the `c-*` code it uses, npm/vite).
  - `backend`: changes to the backend (`b-*`).
  - `frontend` and `backend` together when the PR changes both, e.g. a shared DTO or endpoint with its callers.
  - `infra`: changes to `build.sbt`, the GitHub workflows, `devenv.nix` and other build/CI/environment files. It can
    go together with `frontend` and `backend`.
  - `nocode`: only for a PR with no code and no infra changes: docs (`*.md`, `claude_files/`) or anything else that is
    not code. Never together with `frontend`, `backend` or `infra`.
- `👀 preview` is separate: it asks for a frontend preview deployment of the PR.

## Current branch context

`feature/ids-long-to-uuids` is an in-progress migration of primary key types from `Long` to `UUID` (see
`uuid7` dependency and `b-05-common/.../db/Util.scala`). Expect some domains already on UUID ids and others
still on `Long` mid-migration — check the specific repo/DTO/endpoint before assuming either type.
