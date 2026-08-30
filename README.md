# solaegis Hubitat drivers

Custom [Hubitat Elevation](https://hubitat.com/) device drivers by solaegis.

Each driver lives under `drivers/<slug>/` with its own Groovy source, HPM
`packageManifest.json`, README, and optional off-hub tests. Packages are versioned
independently (SemVer per driver).

## Install with Hubitat Package Manager

1. In HPM, open **Package Repositories** and add:

   `https://raw.githubusercontent.com/solaegis/hubitat-drivers/main/repository.json`

2. Install the package you want from the list.

You can also install a single package via **Install → From a URL** using that
driver's `packageManifest.json` (see the table below).

## Drivers

| Driver | Platform | Manifest |
|---|---|---|
| [Aqara Dimmer Switch H2 (Zigbee)](drivers/aqara-dimmer-switch-h2/README.md) | Hubitat 2.2.4+ (C-5 and newer) | [packageManifest.json](https://raw.githubusercontent.com/solaegis/hubitat-drivers/main/drivers/aqara-dimmer-switch-h2/packageManifest.json) |
| [SmartWings Day/Night Cellular Shade (Z-Wave)](drivers/smartwings-daynight-shade/README.md) | Hubitat 2.2.4+ (C-5 and newer) | [packageManifest.json](https://raw.githubusercontent.com/solaegis/hubitat-drivers/main/drivers/smartwings-daynight-shade/packageManifest.json) |

## Manual install

1. Open the driver's folder under [`drivers/`](drivers/).
2. **Drivers Code → New Driver**, paste the `.groovy` file (or import from its
   `raw.githubusercontent.com` URL), **Save**.
3. Assign the driver on the device page and run **Configure** as described in that
   driver's README.

## Layout

```text
drivers/
  <slug>/
    <slug>.groovy           # driver source
    packageManifest.json    # HPM package for this driver
    README.md               # install, preferences, troubleshooting
    codec-test.groovy       # optional off-hub tests
repository.json             # HPM catalog of all packages in this repo
```

## License

[Apache License 2.0](LICENSE)
