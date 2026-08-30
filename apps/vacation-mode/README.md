# Vacation Mode — Hubitat app

Reusable **one-trip-at-a-time** helper that puts the hub in a Location Mode named
`Vacation` until a provided end date, then returns to `Night` (Easy Mode Manager
can advance to Day in the morning). Optional Night prelude reuses existing
Night-triggered rules before locking into Vacation.

| | |
|---|---|
| Namespace | `solaegis` |
| Definition | **Vacation Mode** |
| Minimum platform | Hubitat 2.2.4 (C-5 and newer) |
| Type | User app (Apps Code), not a device driver |

---

## Installation

### Via Hubitat Package Manager

- **This package:** HPM **Install → From a URL** with
  [`packageManifest.json`](https://raw.githubusercontent.com/solaegis/hubitat-drivers/main/apps/vacation-mode/packageManifest.json).
- **All solaegis packages:** add
  [`repository.json`](https://raw.githubusercontent.com/solaegis/hubitat-drivers/main/repository.json)
  under HPM **Package Repositories**, then install from the list.

### Manually

1. **Apps Code → New App**, paste
   [`vacation-mode.groovy`](https://raw.githubusercontent.com/solaegis/hubitat-drivers/main/apps/vacation-mode/vacation-mode.groovy),
   **Save**.
2. **Apps → Add User App → Vacation Mode**.

---

## One-time hub setup

These cannot be created by the app or Maker API:

1. **Settings → Modes → Add** a mode named exactly `Vacation`.
2. **Settings → Hub Variables →** create boolean `vacationAllowLightRoutines`
   (default `false`).
3. **Easy Mode Manager** — add `Vacation` to the modes that **ignore time changes**
   (same idea as Away), so Day/Evening/Night setters do not leave Vacation mid-trip.
4. **Light rules** (optional) — if you enable **Allow light routines during Vacation**,
   edit each light rule once so it can run when hub variable
   `vacationAllowLightRoutines` is true (e.g. time trigger + condition
   `vacationAllowLightRoutines` **or** mode ≠ Vacation). Mode-only triggers will not
   see Day/Evening/Night while Vacation is sticky.

---

## Preferences

| Preference | Default | Meaning |
|---|---|---|
| End date | (required) | Local calendar date when vacation ends |
| Expire at | midnight | Local time on the end date |
| Start via Night mode | on | Night → wait → Vacation |
| Seconds to wait after Night | 120 | Only when Start via Night is on |
| Allow light routines during Vacation | off | Sets `vacationAllowLightRoutines` while active |
| Enable debug logging | off | Auto-disables after 30 minutes |

## Actions

| Button | Behavior |
|---|---|
| **Start vacation** | Arms expiry; optional Night prelude then Vacation; sets hub var from preference |
| **End early** | Cancels schedules; mode → Day; clears hub var |

Scheduled expiry (if still active): mode → **Night**, clear hub var.

Only one trip at a time — pick a new end date and Start again for the next trip.

---

## License

[Apache License 2.0](../../LICENSE)
