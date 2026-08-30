## Learned User Preferences

- For driver/app work in this repo, keep every in-flight change under the single unreleased changelog entry (no new version header per edit) until the next commit.
- Exhaust non-destructive Z-Wave diagnostics (capability/parameter probes, config dumps, association checks) before proposing device exclude/re-include or a Z-Wave network rebuild.
- Published Hubitat packages (drivers and user apps) belong in this repo; `hubitat-dev` is scratch only.

## Learned Workspace Facts

- Custom Hubitat Groovy drivers and user apps live in `solaegis/hubitat-drivers` (`~/git/solaegis/hubitat-drivers`); drivers under `drivers/<slug>/`, apps under `apps/<slug>/` (Groovy source, `packageManifest.json`, README, optional tests). Root `repository.json` is the HPM catalog; HPM/import URLs use `raw.githubusercontent.com/solaegis/hubitat-drivers`. Target Hubitat C-5 and newer.
- Vacation Mode user app lives at `apps/vacation-mode/` (`vacation-mode.groovy`, namespace `solaegis`, singleInstance). One trip at a time: optional `enterViaNight` (Night→wait→Vacation), expiry at end date → Night, End early → Day; optional hub variable `vacationAllowLightRoutines` (must pre-exist; light rules need a one-time RM edit). Easy Mode Manager must ignore time changes while mode is Vacation. Modes and hub variables are not creatable via Maker API on C-5.
- SmartWings Day/Night Cellular Shade lives at `drivers/smartwings-daynight-shade/` (`smartwings-daynight-shade.groovy`, namespace `solaegis`, definition **SmartWings Day/Night Cellular Shade (Z-Wave)**).
- Aqara Dimmer Switch H2 (Zigbee) lives at `drivers/aqara-dimmer-switch-h2/` (`aqara-dimmer-switch-h2.groovy`, namespace `solaegis`, definition **Aqara Dimmer Switch H2 (Zigbee)**). Ships Thread/Matter — must flash Zigbee via Aqara Home app before Hubitat pairing.
- Aqara H2 fingerprints: primary `lumi.switch.agl007` (US WS-K05E; EP1 power / EP2 bright / EP3 dim); EU `lumi.switch.agl011` / `KD-R01D` best-effort / unvalidated on hardware. US path not yet confirmed on-hub in this repo.
- Aqara H2 FCC0 mfr `0x115F`: operation `0x0200`, min/max `0x0515`/`0x0516`, phase `0x030a`, power-on `0x0517`. Multistate presentValue: hold=0, single=1, double=2, release=255 (Z2M lumiAction). Level codec is `round(ui*254/100)` / `round(wire*100/254)` (exact 0–100 round-trip).
- SmartWings Levitate TDBU fingerprint: mfr `045A` (ZVIDAR OEM) / prod `0004` / deviceId `0509`; EP1 = Top rail, EP2 = Bottom rail; both report height above the sill; valid wire positions 0–99 (100 rejected); parent uncovered = (100 − topHeight) + bottomHeight.
- `invertPosition` is one global UI scale flip for both rails and the parent; aggregation and parent motor commands stay in height-above-sill space (use `swapRailEndpoints` if physical EP mapping is reversed).
- Off-hub `codec-test.groovy` (colocated with each driver that has one) parses constants from the driver source and invokes the extracted codec/frame builders (not hardcoded expectations).
- Levitate motors need upper and lower travel limits set per rail with the physical RF remote before any hub can position them; without limits the motor latches `targetValue`, holds `currentValue` at 0, and reports duration `0xFE` while still jogging from the remote.
- SmartWings WR01-15CH has no H/L rail switch: pair and select one motor per channel (never channel 0 / all); the 9-channel Levitate remote uses H = top/middle and L = bottom on one shade channel.
- Window Covering CC `0x6A` exposes only parameter 13; Hubitat's `windowCoveringSet(values: […])` silently omits Duration, so build raw hex for Set; Groovy sandbox blocks `metaClass` (`SecurityException`).
- Hubitat Easy Dashboard has no Attribute tile; HTML diagrams such as `windowView` should also render from a Preferences `paragraph` (and as a string attribute for Current States / classic dashboards). Tile Builder Attribute Monitor also omits `position` / `windowShade` — shade open% needs Multi-Attribute Monitor or Advanced Grid.
- Preference `description:` closures can run with `device == null` on Drivers Code Save; null-guard before any `device.currentValue(...)` in preference helpers.
