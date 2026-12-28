# SmartWings Day/Night Cellular Shade — Hubitat driver

A Hubitat Elevation driver for the **SmartWings Levitate top-down/bottom-up ("Day/Night")
cellular shade**, Z-Wave variant.

The shade has two independent motors. The driver presents them as a parent device that
owns the Z-Wave link, the battery and the shade as a whole, plus one child device per
rail that behaves as an ordinary `WindowShade`.

| | |
|---|---|
| Fingerprint | `mfr: 045A`, `prod: 0004`, `deviceId: 0509` |
| Endpoints | EP1 = Top rail (band upper edge), EP2 = Bottom rail (band lower edge) |
| Namespace | `solaegis` |
| Minimum platform | Hubitat 2.2.4 (C-5 and newer) |

> **Zigbee shades are not supported.** SmartWings sells Zigbee motors too (`WM25/L-Z`
> and friends). This driver is Z-Wave only and will not pair with them.

---

## Installation

### Via Hubitat Package Manager

- **This package:** HPM **Install → From a URL** with
  [`packageManifest.json`](https://raw.githubusercontent.com/solaegis/hubitat-drivers/main/drivers/smartwings-daynight-shade/packageManifest.json).
- **All solaegis packages:** add the repo catalog
  [`repository.json`](https://raw.githubusercontent.com/solaegis/hubitat-drivers/main/repository.json)
  under HPM **Package Repositories**, then install from the list.

### Manually

1. **Drivers Code → New Driver**, paste
   [`smartwings-daynight-shade.groovy`](https://raw.githubusercontent.com/solaegis/hubitat-drivers/main/drivers/smartwings-daynight-shade/smartwings-daynight-shade.groovy),
   **Save**.
2. Open the shade's device page, set **Type** to *SmartWings Day/Night Cellular Shade
   (Z-Wave)*, and **Save Device**.
3. Click **Configure** and watch the logs.
4. Confirm two child devices appeared, one Bottom and one Top.

### If you are moving from another SmartWings driver

Hubitat identifies a driver by its namespace *and* name together, so this driver is a
different driver as far as the hub is concerned — not an upgrade of one you already
have. Switching to it means:

- re-selecting **Type** on the device and saving,
- running **Configure**,
- running **Create Child Devices** if the children did not appear on their own.

Preferences do not carry across. Children created by the previous driver are not reused;
delete them once the new ones exist.

---

## Calibration — read this if the rails do not move

**The single most common reason a rail accepts a command and then sits still is that the
motor has no travel limits stored.** It is not a hub problem and no driver can work
around it.

The tell is in the logs, at Debug or above:

```
Top rail accepted a target of 50 but is still at 0. This rail has no travel
limits stored, so it cannot position itself.
```

The motors report their starting position until they stop, 40-50 seconds later, so the
driver only says this after seeing the same stuck reading twice, at least a minute
apart. Until the limits are set, that rail and the parent show `windowShade` as
`unknown`.

Set the limits at the SmartWings remote, **per rail**:

1. Select the rail on the remote. The 9-channel Levitate remote switches rails with its
   **H/L** button (H = top, L = bottom). The WR08-08CH has a button row for each: left =
   top, right = bottom. On both, move both rails, then save once. The WR01-15CH has no
   rail switch, so pair each motor to its own channel and save each one. Never use
   channel 0, which moves every motor.
2. **Only if limits are already stored:** hold **UP + STOP** for 5 seconds, until the
   motor jogs once. A motor with no limits skips this step.
3. Move the rail to its upper limit, then hold **UP + STOP** for 2 seconds, until the
   motor jogs **twice**. Two jogs mean it saved.
4. Do the same for the lower limit with **DOWN + STOP**.

Then run **Configure**, and set the rail's child device to 50.

The `diagnostic` message clears by itself once the rail reports reaching a position above
0. A report of exactly 0 does not clear it, because a motor with no limits also reports 0.

*Consult your remote's own instructions — SmartWings has shipped several remotes and the
button combinations differ between them.*

### Working out which way a rail runs

If a rail moves but ends up at the opposite end from what you asked for:

1. Turn on **Raw position reporting (calibration only)**. Positions now pass through
   exactly as the motor reports them, and each report is logged at Info.
2. Drive each rail with the physical remote and note which child device updates
   (`…-1` is physical EP1, `…-2` is EP2) and whether the value rises toward the header.
3. If EP1 is clearly the **lower** edge of the fabric band, turn on **Swap rail
   endpoints**.
4. Turn raw position reporting back off. If you forget, it turns itself off after 2 hours.

### If a rail still does not move

Change **Motor control command class**. The default, Window Covering parameter 13, is
what this hardware advertises, but firmware revisions differ. Try *Switch Multilevel V3*
next. *Basic Set* is a diagnostic only — it can tell you the motor is reachable, but it
cannot do partial positions.

---

## How positions work

Three scales meet in this driver, and it is worth knowing which one you are looking at.

**Each rail's `position`** is **height above the sill**, 0–100: **100 = at the header**,
**0 = at the sill**. EP1 is the Top rail (upper edge of the fabric band); EP2 is the
Bottom rail (lower edge). The fabric hangs between them.

**The parent's `position` is how much of the window is uncovered glass**:

`(100 − topHeight) + bottomHeight`

Open glass above the top edge plus open glass below the bottom edge. Examples:

| Bottom height | Top height | Parent | |
|---|---|---|---|
| 100 | 100 | **100** | both rails at the header — clear pane |
| 0 | 100 | **0** | top at header, bottom at sill — full cover |
| 0 | 70 | **30** | open top 30%, shade covering the rest |
| 40 | 76 | **64** | floating band (~24% / 36% / 40%) |
| 20 | 80 | **40** | floating band (20% / 60% / 20%) |
| 0 | 0 | **100** | both at the sill — band collapsed, clear |

**The parent's commands park the Top edge at the header and drive the Bottom edge to
the target.** `open()`, `close()` and `setPosition()` are one code path, so the parent
behaves like an ordinary shade where 100 is a clear window. Address the Top rail
through its child when you want the upper edge.

### 99 and 100

Z-Wave's position scale stops at 99; Hubitat's runs to 100. The driver treats raw 99 and
position 100 as the same header stop. Setting 99 and setting 100 therefore land in the
same place. This is deliberate, and it is why a rail you set to 99 reports back 100.

---

## Preferences

| Preference | Default | What it does |
|---|---|---|
| Motor control command class | Window Covering | Which command class drives the motors. Change only if the rails do not move. |
| Window Covering set duration | Factory default | Duration byte sent with a Window Covering Set. |
| Swap rail endpoints | Off | EP1 = Top, EP2 = Bottom by default. Turn on if your shade is wired the other way. |
| Invert position scale | Off | Report and accept 0 as open, 100 as closed. Applies to both rails and the parent. |
| Delay between motor commands | 2000 ms | Gap between the two rails' commands, so the second does not collide with the first. |
| Supervised commands | Off | Wraps motor commands in Z-Wave Supervision and retries unacknowledged ones. |
| Raw position reporting | Off | Calibration only. Passes raw values through untouched. Turns itself off after 2 hours. |
| Silent refreshes before offline | 3 | How many unanswered refreshes before `commStatus` becomes `offline`. |
| Logging level | Info | Error, Warn, Info, Debug or Trace. |
| Debug logging duration | 30 minutes | How long Debug or Trace stays on before dropping back. |

## Attributes

| Attribute | Where | Notes |
|---|---|---|
| `position` | parent + children | 0–100. Parent is the uncovered fraction of the window. |
| `bottomPosition` | parent | Bottom rail height above the sill (same scale as the Bottom child). |
| `topPosition` | parent | Top rail height above the sill (same scale as the Top child). |
| `windowView` | parent | Compact HTML/SVG of the fabric band. Shown at the top of **Preferences** on the device page (reopen that tab after Refresh). Hubitat **Easy Dashboard** has no Attribute tile; use legacy **Hubitat Dashboard** → Attribute → `windowView` if you want it on a dashboard. |
| `windowShade` | parent + children | `open`, `closed`, `partially open`, `opening`, `closing`, or `unknown` when a rail has no travel limits. |
| `battery` | parent | 0–100. |
| `commStatus` | parent | `online` / `offline`. The hub's link to the shade. |
| `diagnostic` | parent | Last significant condition, in plain words. |

`commStatus` is driven by whether refreshes are answered, and the offline transition is
logged **once** rather than on every failure — a shade taken down for a fortnight should
not fill your log.

## Commands

Beyond the standard `WindowShade` and `Refresh` commands:

| Command | Use |
|---|---|
| `configure` | Probe endpoints, repair the lifeline association, create children, refresh. Safe to re-run. |
| `createChildDevices` | Create or repair the two rail children, including a label ending in the wrong rail name (" - Top" / " - Bottom"). |
| `deviceDiagnostics` | Dump driver and device state to the log at Warn, so it is visible whatever your log level. |
| `probeEndpoints` | Ask the shade what endpoints and capabilities it has. |
| `probeWindowCovering` | Read the position parameter on the root and both rails. |

---

## Troubleshooting

**Nothing happens and the log says endpoints are unknown.**
Rail positions cannot be read and children cannot be created until the shade answers a
`MultiChannelEndPointGet`. Run **Configure** with the shade powered and in range. The
driver retries once by itself after 20 seconds and then says so.

**Moving a rail with the physical remote does not update the hub.**
That is the lifeline association. Run **Configure** and look for `Lifeline association
is correct`. Without it the hub only learns positions when it polls.

**Positions are backwards.**
See *Working out which way a rail runs* above. Use **Swap rail endpoints** if EP1 is
the lower edge of the band, and **Invert position scale** if you simply want 0 to mean
open.

**The parent says `partially open` when both rails look open.**
Check both children have reported a position. The parent aggregate waits for both — a
rail that has never reported leaves the parent unchanged rather than guessing.

**Nothing at all in the logs.**
Set **Logging level** to Debug. Errors are never suppressed, but routine reports sit at
Debug on purpose so normal operation is quiet.

**This shade does not sleep.** It advertises no Wake Up command class, so commands do not
need to wait for a wake-up window. If it is not answering, it is out of range, out of
battery, or not associated — not asleep.

---

## Testing

The position codec and the Window Covering frame builder are pure functions, and they are
where a mistake is both easy to make and expensive: a wrong conversion parks a rail at the
wrong end of the window, and a frame that mixes decimal into a hexadecimal field is the
classic Z-Wave defect that only shows up at values of 16 and above.

```bash
groovy codec-test.groovy smartwings-daynight-shade.groovy
# or from the repo root:
# groovy drivers/smartwings-daynight-shade/codec-test.groovy drivers/smartwings-daynight-shade/smartwings-daynight-shade.groovy
```

The tests read the methods and the frame format string out of the driver source rather
than restating them, so they cannot drift from the shipped code. Requires Groovy; nothing
in them touches a hub.

---

## Credits

Written with AI assistance (Claude). It is an independent implementation rather than a
fork, but it stands on two pieces of prior work that mapped out how this hardware behaves:

- **DanW (djw1191)** — *SmartWings Levitate Top Down Bottom Up Shade* driver, which
  established the endpoint layout, the Window Covering parameter 13 control path, and the
  travel-limit failure signature.
- **Jeff Page (jtp10181)** — *zwaveDriverLibrary*, whose Supervision encapsulation and
  log-level handling are the community pattern and are followed here.

Neither author has endorsed this driver. Please do not send them its bugs.

## Licence

Apache License 2.0.
