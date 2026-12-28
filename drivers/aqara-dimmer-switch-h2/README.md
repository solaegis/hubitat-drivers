# Aqara Dimmer Switch H2 (Zigbee) — Hubitat driver

A Hubitat Elevation driver for the **Aqara Smart Dimmer Switch H2** (2-in-1 Neutral),
**Zigbee mode only**.

Primary target is the **US** model (WS-K05E / `lumi.switch.agl007`) with three buttons:
power, brightness up, and brightness down. EU rotary fingerprints
(`lumi.switch.agl011` / KD-R01D) are included as best-effort.

| | |
|---|---|
| Fingerprints | `lumi.switch.agl007` (US), `lumi.switch.agl011` / `KD-R01D` (EU) |
| Namespace | `solaegis` |
| Minimum platform | Hubitat 2.2.4 (C-5 and newer) |

> **Thread / Matter is not supported by this driver.** The H2 ships in Thread mode.
> You must switch it to Zigbee mode with the Aqara Home app before pairing with Hubitat.
> For Matter-over-Thread, use Hubitat’s stock Matter dimmer path instead — you will not
> get decoupled mode, custom min/max brightness, or the full Aqara preference set.

---

## Critical: switch to Zigbee before pairing

1. Download the **Aqara Home** app (free; Bluetooth only — no Aqara hub required).
2. Hard-reset if needed (US: press any button ~10 times; EU rotary: double-click then
   long-press ~5s — see the product manual).
3. Add the device in Aqara Home over Bluetooth and choose **Zigbee** mode.
4. Confirm the indicator: **purple** flash = Zigbee pairing; **blue** = still Thread.
5. In Hubitat: **Devices → Add Device → Zigbee → Start Zigbee Pairing**.
6. Put the dimmer into pairing mode per Aqara’s instructions.
7. Set **Type** to *Aqara Dimmer Switch H2 (Zigbee)*, **Save Device**, then **Configure**.

If the device pairs but never answers On/Off or Level, it is almost certainly still on
Thread firmware — re-run the Zigbee switch in Aqara Home and re-pair.

---

## Installation

### Via Hubitat Package Manager

- **This package:** HPM **Install → From a URL** with
  [`packageManifest.json`](https://raw.githubusercontent.com/solaegis/hubitat-drivers/main/drivers/aqara-dimmer-switch-h2/packageManifest.json).
- **All solaegis packages:** add the repo catalog
  [`repository.json`](https://raw.githubusercontent.com/solaegis/hubitat-drivers/main/repository.json)
  under HPM **Package Repositories**, then install from the list.

### Manually

1. **Drivers Code → New Driver**, paste
   [`aqara-dimmer-switch-h2.groovy`](https://raw.githubusercontent.com/solaegis/hubitat-drivers/main/drivers/aqara-dimmer-switch-h2/aqara-dimmer-switch-h2.groovy),
   **Save**.
2. Open the device page, set **Type** to *Aqara Dimmer Switch H2 (Zigbee)*, **Save Device**.
3. Click **Configure** and watch the logs.

---

## Capabilities

| Capability / attribute | Notes |
|---|---|
| `Switch` / `SwitchLevel` / `ChangeLevel` / `Light` | On/off and 1–100% dimming |
| `PushableButton` / `HoldableButton` / `DoubleTapableButton` / `ReleasableButton` | US: button 1 = power, 2 = bright, 3 = dim (`push`/`hold`/`doubleTap`/`release` commands included) |
| `PowerMeter` / `EnergyMeter` / `VoltageMeasurement` / `CurrentMeter` | Requires a neutral wire. Without one the dimmer reports zeros and `diagnostic` says so. Voltage and current appear only if the dimmer includes them in its periodic status |
| `TemperatureMeasurement` | Device temperature; respects hub °C/°F scale |
| `Refresh` / `Configuration` / `HealthCheck` | Configure after install or preference changes; emits `checkInterval` |
| `healthStatus` / `lastCheckin` / `diagnostic` | Report-liveness health ladder; Thread-mode and metering hints on `diagnostic` |
| `operationMode` / `deviceMinLevel` / `deviceMaxLevel` / `dimmingPhase` / `powerOnBehavior` | Confirmed values read back from the device after Configure/Refresh |

---

## Preferences

| Preference | Purpose |
|---|---|
| Default brightness | Level used by `on()` when no previous level is known |
| Minimum / Maximum brightness | Written to Aqara FCC0 (`0x0515` / `0x0516`) |
| Transition time | Fade duration for `setLevel` / `on` (seconds) |
| Decoupled mode | Detach physical controls from the relay; button events still fire |
| Power-on behaviour | On / Off / Previous after power loss |
| Dimming phase | Leading edge (forward) or trailing edge (reverse, default) |
| Health check interval | How often silence is treated as a missed check |
| Debug / info logging | Debug auto-disables after 30 minutes |

---

## Troubleshooting

| Symptom | Check |
|---|---|
| Pairs but never updates switch/level | `diagnostic` mentions Thread mode — purple ring required |
| Power / energy stay at 0 with the light on | Metering needs a neutral wire; `diagnostic` says when it looks disconnected |
| Physical buttons do nothing in Hubitat | Run **Configure**; confirm Multistate binds on EP1–3 |
| Load does not follow the knob/buttons | `operationMode` is `decoupled` — expected; use automations or turn decoupled off |
| Flicker at low levels | Raise **Minimum brightness** (confirm via `deviceMinLevel`) |
| `healthStatus` offline | `lastCheckin` (updated at most every 5 minutes) stale past `checkInterval`; run **Refresh** |

Enable **debug logging**, run **Configure**, reproduce once. Prefer quoting `diagnostic` /
Current States over raw log lines when asking for help.

---

## Off-hub codec tests

```bash
groovy drivers/aqara-dimmer-switch-h2/codec-test.groovy \
  drivers/aqara-dimmer-switch-h2/aqara-dimmer-switch-h2.groovy
```

---

## References

- [Aqara Dimmer Switch H2 US](https://us.aqara.com/products/aqara-dimmer-switch-h2-us)
- [Aqara Dimmer Switch H2 EU](https://eu.aqara.com/en-eu/products/aqara-dimmer-switch-h2-eu)
- [Zigbee2MQTT KD-R01D](https://www.zigbee2mqtt.io/devices/KD-R01D.html)
- [Hubitat community thread](https://community.hubitat.com/t/driver-zigbee-aqara-h2-dimmer-rotary-knob-maybe-others/160260)
