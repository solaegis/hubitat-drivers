# solaegis Hubitat drivers

Custom [Hubitat Elevation](https://hubitat.com/) device drivers and user apps by solaegis.

Each package lives under `drivers/<slug>/` or `apps/<slug>/` with its Groovy source, HPM
`packageManifest.json`, README, and optional off-hub tests. Packages are versioned
independently (SemVer per package).

## Install with Hubitat Package Manager

1. In HPM, open **Package Repositories** and add:

   `https://raw.githubusercontent.com/solaegis/hubitat-drivers/main/repository.json`

2. Install the package you want from the list.

You can also install a single package via **Install → From a URL** using that
package's `packageManifest.json` (see the tables below).

## Drivers

| Driver | Platform | Manifest |
|---|---|---|
| [Aqara Dimmer Switch H2 (Zigbee)](drivers/aqara-dimmer-switch-h2/README.md) | Hubitat 2.2.4+ (C-5 and newer) | [packageManifest.json](https://raw.githubusercontent.com/solaegis/hubitat-drivers/main/drivers/aqara-dimmer-switch-h2/packageManifest.json) |
| [SmartWings Day/Night Cellular Shade (Z-Wave)](drivers/smartwings-daynight-shade/README.md) | Hubitat 2.2.4+ (C-5 and newer) | [packageManifest.json](https://raw.githubusercontent.com/solaegis/hubitat-drivers/main/drivers/smartwings-daynight-shade/packageManifest.json) |

## Apps

| App | Platform | Manifest |
|---|---|---|
| [Vacation Mode](apps/vacation-mode/README.md) | Hubitat 2.2.4+ (C-5 and newer) | [packageManifest.json](https://raw.githubusercontent.com/solaegis/hubitat-drivers/main/apps/vacation-mode/packageManifest.json) |

## Manual install

### Drivers

1. Open the driver's folder under [`drivers/`](drivers/).
2. **Drivers Code → New Driver**, paste the `.groovy` file (or import from its
   `raw.githubusercontent.com` URL), **Save**.
3. Assign the driver on the device page and run **Configure** as described in that
   driver's README.

### Apps

1. Open the app's folder under [`apps/`](apps/).
2. **Apps Code → New App**, paste the `.groovy` file (or import from its
   `raw.githubusercontent.com` URL), **Save**.
3. **Apps → Add User App** and complete any one-time hub setup in that app's README
   (modes, hub variables, Easy Mode Manager, etc.).

## Layout

```text
drivers/
  <slug>/
    <slug>.groovy           # driver source
    packageManifest.json    # HPM package for this driver
    README.md               # install, preferences, troubleshooting
    codec-test.groovy       # optional off-hub tests
apps/
  <slug>/
    <slug>.groovy           # app source
    packageManifest.json    # HPM package for this app
    README.md               # install and hub setup
repository.json             # HPM catalog of all packages in this repo
```

## License

[Apache License 2.0](LICENSE)
