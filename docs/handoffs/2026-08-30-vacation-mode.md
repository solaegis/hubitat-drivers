---
ce-handoff: v1
created_at: 2026-08-30T17:40:00-07:00
source_workspace: ~/git/solaegis/hubitat-dev
target_workspace: ~/git/solaegis/hubitat-drivers
resume_focus: Finish Vacation Mode hub install (mode, hub var, EMM hold, paste app, smoke test)
plan: ~/.cursor/plans/vacation_mode_app_6be6f990.plan.md
---

# Handoff: Vacation Mode → hubitat-drivers

## Why this handoff

Work started in `hubitat-dev` (scratch). User redirected the package and this session’s learnings to **`solaegis/hubitat-drivers`**. Open that folder as the Cursor workspace to continue.

## Canonical artifacts (in hubitat-drivers)

| Path | Role |
|------|------|
| [`apps/vacation-mode/vacation-mode.groovy`](../../apps/vacation-mode/vacation-mode.groovy) | User app source |
| [`apps/vacation-mode/packageManifest.json`](../../apps/vacation-mode/packageManifest.json) | HPM package (v1.0.0) |
| [`apps/vacation-mode/README.md`](../../apps/vacation-mode/README.md) | Install + hub setup |
| [`repository.json`](../../repository.json) | HPM catalog entry for Vacation Mode |
| [`README.md`](../../README.md) | Apps table + layout |
| Plan (Cursor) | `~/.cursor/plans/vacation_mode_app_6be6f990.plan.md` — do not edit unless iterating the plan |

Removed from hubitat-dev: `vacation-mode-app.groovy` (no leftover vacation files there).

## Locked product decisions

- **Location Mode** named exactly `Vacation` (not Away overlay).
- **One trip at a time** — no multi-period queue; reuse app with a new end date.
- **`enterViaNight` (bool, default true):** Night → wait (default 120s) → Vacation; false = straight to Vacation.
- **Scheduled expiry:** local midnight (or `expireTime`) on end date → **Night**.
- **End early** → **Day**; cancel pending `runIn`/`runOnce` so late callbacks cannot re-enter Vacation.
- **`allowLightRoutines` (bool, default false):** while active, set hub variable `vacationAllowLightRoutines`; light rules need a one-time RM edit to honor it. Do **not** unstick Vacation / re-enable EMM to fake light schedules.
- Namespace `solaegis`, `singleInstance: true`.

## Remaining hub work (C-5 @ 10.1.1.100)

Not automatable via Maker API / admin JSON (modes + hub variables 404 on this firmware):

1. Settings → Modes → add **Vacation**.
2. Hub Variables → boolean **`vacationAllowLightRoutines`** (default false).
3. Apps Code → paste `vacation-mode.groovy` → Save → Apps → Add User App.
4. Easy Mode Manager (app id 4): add Vacation to modes that **ignore time changes** (same idea as Away).
5. Light rules: none currently require edits; document pattern when enabling `allowLightRoutines`.
6. Smoke: Start (Night→Vacation or direct), End early → Day; optional near-term expire → Night.

Browser automation of Hubitat Vue UI (`currentVueUIPage` = `hubModes` / `hubVariables` / `appsCode`) was blocked by home overlay / SPA routing — prefer manual UI or HPM after push to `main`.

## Hubitat platform notes learned this session

- VRB2 has no calendar-date trigger — custom app + `runOnce`/`runIn` is the right tool.
- Sticky Vacation means Day/Evening/Night mode triggers do not fire; EMM must hold while Vacation.
- Hub Variable API in apps: `getGlobalVar` / `setGlobalVar` / `addInUseGlobalVar` (variable must pre-exist).
- Hub UI 2.5 is Vue (`vue-hub2.min.js`); page keys include `hubModes`, `hubVariables`, `appsCode`.

## Resume

Open workspace `~/git/solaegis/hubitat-drivers`, then continue from this file and the plan above.
