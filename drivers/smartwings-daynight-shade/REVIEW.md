# Design review — SmartWings Day/Night Cellular Shade driver

Written alongside v1.0.0. It records what this driver inherited from prior work, the
decisions that differ from it and why, and — most importantly — an honest account of what
has and has not been proven on hardware.

---

## What was inherited

This is an independent implementation, but it did not start from nothing. Two pieces of
prior work established facts about this hardware that would have cost weeks to rediscover:

- **DanW (djw1191)'s Levitate TDBU driver** established the endpoint layout (EP1 Bottom,
  EP2 Top), that position is driven through **Window Covering parameter 13** rather than
  Switch Multilevel, that the Hubitat values-map builder for `WINDOW_COVERING_SET` emits
  no duration byte so the frame must be built as raw hex, and — the single most useful
  finding — that a rail latching a target it never reaches, with duration `0xFE`, means
  the motor has no stored travel limits.
- **jtp10181's `zwaveDriverLibrary`** supplied the Supervision encapsulation pattern and
  the log-level handling, both followed closely here.

The driver was written with AI assistance (Claude).

---

## Decisions that differ from the reference driver

### 1. The parent aggregate is physical, not statistical

The reference derived the parent's state from a nest of conditionals over each rail's raw
value, and drove the parent's position from a partly-inverted mixture of the two.

The window is uncovered by whatever the two rails leave between them. The Bottom rail
covers `100 - bottom` from the bottom; the Top rail covers `100 - top` from the top. What
is left is:

```groovy
Integer uncovered = bottomUi + topUi - UI_MAX   // floored at zero
```

The case that proves it matters is **both rails at 50**. The rails meet in the middle and
the window is fully covered — but the mean of the two positions, which is the intuitive
aggregate, reports 50% open. One expression replaces roughly forty lines of branching, and
gets the case the branching got wrong.

### 2. Capability commands take no arguments

The reference declared `def open(Integer ep = 0)` and `def close(Integer ep = 0)`, using
the default parameter to serve both the capability and internal endpoint routing.

Overloading a platform-invoked command with an extra parameter is the arity-mismatch
failure mode: the platform calls `open()`, and any change to the signature — or any call
site that passes the wrong thing — fails *after* dispatch, leaving the shade and the hub
disagreeing about what happened. Here `open()`, `close()` and `setPosition()` take exactly
what the capability defines, and endpoint routing lives in the private `railSetCmd` path
and in the `component*` methods.

### 3. Position inversion is a preference, not an assumption

The reference hardcoded the Top rail as inverted. That is very likely right for some
units, but it was an inference from one shade, and correcting it required editing code.

Here both rails report height above the sill with no per-rail invert. `invertPosition`
is the user-facing flip for people who want 0 to mean open, applied to UI values only —
aggregation and parent motor commands stay in height-above-sill space so the uncovered
glass math stays valid when the scale is flipped.

The original specification also asked for a `travelDirection` enum. It was dropped: it
does the same job as `invertPosition`, and shipping two preferences that fight over one
behaviour is a support burden, not a feature.

### 4. Log levels inverted back

The reference logged routine `WindowCoveringReport` lines, probe output and raw positions
at **warn**, and the calibration mode that produces the noisiest of those defaulted to
**on**. The effect is a driver that is loud in normal operation, which trains people to
turn logging down — and then real failures are invisible too.

Here routine reports are at debug, calibration defaults off, and warn is reserved for
conditions someone can act on: no stored travel limits, a wrong lifeline association, a
rejected command, a low battery. `logError` is never gated at all.

`deviceDiagnostics` is the deliberate exception — it logs at warn, because it is run
precisely when something is wrong and the user's log level may be turned down.

### 5. Health is measured by report liveness

The reference had no health signal. There is no HTTP transport here to wrap in a
try/catch, so the ladder is built on what can actually be observed: every parsed report
increments a counter, and a watchdog armed at each refresh checks whether that counter
moved. `commStatus` goes offline once, at the threshold, with the transition logged once
and subsequent failures dropping to debug.

`commStatus` describes **the hub's link to the shade**, and nothing else is allowed to
drive it.

---

## Defects fixed, with the reasoning

**Parent aggregation raced the child event.** The first draft of this driver recomputed
the parent by reading both children back with `currentValue()` immediately after sending
one of them an event through `parse()`. That read is not guaranteed to see the event just
sent, so the aggregate would intermittently combine the new value of one rail with the
stale value of the rail that had just moved. The reporting rail's value is now passed in
directly, and only the *other* rail is read back.
*(1.0.2: the other rail can be just as stale, because both often report within
milliseconds. Both heights now come from `state`, in a single-threaded driver.)*

**Calibration mode was not raw.** Caught by the codec tests. `rawToUi` promoted raw 99 to
100 *before* the calibration early-return, so the mode advertised as showing exactly what
the motor said was quietly showing 100 where the motor said 99 — precisely the value a
user is trying to observe when calibrating. The early return now precedes the promotion.

**Command classes the device does not have, and two it does.** The reference's version map
declared `0x50` (Basic Window Covering), which this device does not advertise, and omitted
`0x71` (Notification) and `0x9F` (Security S2), which it does. Notification is how the
shade volunteers battery-replacement and fault events out of band; without a handler those
reports fell through to the unhandled-command branch and were logged and discarded. There
is now a `NotificationReport` handler covering Power Management and System.

**Inconsistent child event delivery.** The reference called `childDev.parse([evt])` when a
value had changed but `childDev.sendEvent(evt)` when it had not — two different paths into
a component device for the same event. Now uniformly `parse()`, and the unchanged case is
simply not sent.

**Preferences that read as true when set to false.** A Hubitat preference can come back as
the *string* `"false"`, which is truthy in Groovy. Every boolean preference goes through
`boolPref()`, which is tested for exactly that case.

**Magic delays.** Four different hardcoded inter-command gaps (2000, 4000, 800, 300 ms)
became the `delayBetweenCommands` preference for the motor path, with the probe and
refresh paths keeping their own deliberate values.

---

## Verification status

**Read this section before trusting anything above.**

### Verified off-hub

- **Syntax.** The driver parses cleanly through the Groovy compiler's conversion phase.
- **Position codec.** Codec assertions in `codec-test.groovy`, extracted from the shipped
  source rather than restated, covering both rails at 0, 50, 99 and 100; the round trip
  in both directions; user inversion (including parent aggregation under invert); shade
  state under invert; calibration mode; the `"false"` string preference; and null input.
  Constants (`EP_TOP`, `DEVICE_MAX`, …) are parsed from the driver so the harness cannot
  drift.
- **Frame encoding.** `WINDOW_COVERING_SET` is exercised through the driver's own
  `windowCoveringSetCmd` builder at 0, 1, 15, 16, 50, 98 and 99, checking every field
  goes through `%02X` and the frame is always six bytes. The values on either side of
  16 are the ones that matter: a formatter that pastes decimal digits into a hexadecimal
  field is correct below 16 and wrong above it, which is how such a bug survives casual
  testing. `WINDOW_COVERING_START_LEVEL_CHANGE` is checked only for a stable command
  prefix and distinct open/close direction bytes — the direction bit itself still needs
  hardware confirmation.
- **Static checks.** Every method named in a `runIn`, `schedule` or `unschedule` string
  exists and is non-private; no platform-invoked method is private; no assignment creates a
  binding-scoped variable.

### Not verified

Nothing in this driver has been run on a hub or against a shade. In particular:

- **It has never been pasted into Hubitat.** The Groovy parses, but `zwave.windowCoveringV1`
  and `hubitat.zwave.commands.windowcoveringv1.*` resolve only on a hub. If those classes
  are absent on the target platform the driver will not save, and much of it would need
  rebuilding on raw hex.
- **No rail has been moved.** Whether the motors respond to Window Covering parameter 13 at
  all is exactly the open question the reference driver's three-way `controlCC` preference
  existed to answer, and it is still open. The preference is retained for that reason.
- **Endpoint mapping is measured in code (EP1=Top) but not yet confirmed on hardware.**
  Treat a crossed band after pairing as a cue to try Swap rail endpoints before assuming
  a codec bug.
- **Battery, notifications and the health ladder are untested against the device.** The
  `0xFF` low-battery encoding and the Notification type/event mapping are from the Z-Wave
  specification, not from observed traffic.
- **The parent aggregate is untested end to end**, though its arithmetic is.

The on-hub procedure that would close these gaps is in the project plan and in the README's
calibration section. Until it has been run, this driver should be treated as a careful
first draft that compiles and whose arithmetic is proven — not as a driver known to work.
