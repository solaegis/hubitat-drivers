import groovy.transform.Field

/**
 *  SmartWings Day/Night Cellular Shade (Z-Wave)
 *
 *  A parent/child driver for the SmartWings Levitate top-down/bottom-up ("Day/Night")
 *  cellular shade. The shade carries two independent motors, exposed as Z-Wave
 *  multi-channel endpoints: EP1 is the Top rail (fabric band's upper edge), EP2 is the
 *  Bottom rail (fabric band's lower edge). Both report height above the sill (0 = sill,
 *  100 = header). The parent device owns all Z-Wave traffic, the battery, and the
 *  aggregate shade state; one child device per rail behaves as an ordinary
 *  WindowShade.
 *
 *  Fingerprint: mfr 045A, prod 0004, deviceId 0509.
 *
 *  ---------------------------------------------------------------------------
 *  Development note
 *
 *  This driver was written with AI assistance (Claude). It is an independent
 *  implementation, not a fork, but it would not exist without two pieces of prior
 *  work that mapped out how this hardware behaves:
 *
 *    - DanW (djw1191), "SmartWings Levitate Top Down Bottom Up Shade" driver, which
 *      established the endpoint layout, the Window Covering parameter 13 control
 *      path, and the travel-limit failure signature.
 *    - Jeff Page (jtp10181), zwaveDriverLibrary, whose Supervision encapsulation and
 *      log-level handling are the de-facto community pattern and are followed here.
 *
 *  Neither author has endorsed this driver. Please do not send them its bugs.
 *  ---------------------------------------------------------------------------
 *
 *  Changelog
 *
 *  ## [1.0.2] - 2026-12-28
 *    - No more false "no stored travel limits" alarms. The motors report their starting
 *      position until they stop, 40-50 s later, so the diagnostic now needs the same
 *      stuck reading twice, at least a minute apart, and is logged once.
 *    - The follow-up refresh waits 60 s instead of 12, and a rail still travelling no
 *      longer overwrites "opening"/"closing" with its old state or, when a second command
 *      interrupts it, with "partially open".
 *    - A rail without travel limits shows windowShade "unknown", as does the parent,
 *      instead of a made-up "open".
 *    - Start Position Change sends the frame the Z-Wave specification defines; it had an
 *      extra byte and a reserved bit set.
 *    - Raw position reporting turns itself off after 2 hours, and no longer makes the
 *      parent read 1% when the shade is closed.
 *    - Create Child Devices also corrects a child label that names the wrong rail.
 *    - The Preferences window diagram is right when the position scale is inverted.
 *    - Runs single threaded and combines the rails from state, so two rails reporting
 *      together cannot produce a wrong overall position. Saving preferences refreshes.
 *
 *  ## [1.0.1] - 2026-12-28
 *    - The "no stored travel limits" diagnostic now clears by itself once that rail
 *      reports reaching a position above the sill, instead of outliving the repair.
 *      Each rail is tracked separately, so fixing one still shows the other.
 *    - Root-endpoint reports no longer raise it, as they describe no particular rail.
 *
 *  ## [1.0.0] - 2026-08-29
 *    - Initial release under the solaegis namespace.
 *    - Endpoint mapping: EP1 = Top rail (band upper edge), EP2 = Bottom rail (band
 *      lower edge); both report height above the sill. Uncovered glass is
 *      (100 - topHeight) + bottomHeight. Parent open parks the top edge at the header
 *      and drives the bottom edge to the target.
 *    - open/close/setPosition share one code path so the parent behaves as an ordinary
 *      bottom-up shade.
 *    - swapRailEndpoints preference for differently wired shades; invertPosition flips
 *      the 0/100 UI scale for both rails and the parent while aggregation and parent
 *      motor commands stay in height-above-sill space.
 *    - Capability commands take no arguments; endpoint routing is private.
 *    - Health ladder driven by report liveness, with once-only offline logging.
 *    - Routine reports log at debug; only actionable conditions log at warn.
 *    - Parent attributes bottomPosition / topPosition and an HTML windowView diagram
 *      (Preferences paragraph + string attribute). Preference helpers null-guard device.
 *
 *  Compatible with Hubitat Elevation C-5 and newer (platform 2.2.4+).
 *
 *  Copyright 2026
 *
 *  Licensed under the Apache License, Version 2.0 (the "License");
 *  you may not use this file except in compliance with the License.
 *  You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 *  Unless required by applicable law or agreed to in writing, software
 *  distributed under the License is distributed on an "AS IS" BASIS,
 *  WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *  See the License for the specific language governing permissions and
 *  limitations under the License.
 */

/** Driver version. Must match the "version" field in packageManifest.json. */
String version() { return "1.0.2" }

/*
 * Command class versions. Pinned to versions available from C-5 (Z-Wave ZIP) through
 * C-8 (Z-Wave JS); newer device command classes still parse via the older class.
 * Every entry below is advertised by this device — an entry the device does not
 * support only makes zwave.parse() fail in confusing ways.
 */
@Field static final Map COMMAND_CLASS_VERSIONS = [
	0x20: 1, // Basic
	0x22: 1, // Application Status
	0x26: 3, // Switch Multilevel (V3 Set carries dimmingDuration)
	0x55: 1, // Transport Service
	0x59: 1, // Association Group Info
	0x5A: 1, // Device Reset Locally
	0x5E: 2, // Z-Wave Plus Info
	0x60: 3, // Multi Channel
	0x6A: 1, // Window Covering
	0x6C: 1, // Supervision
	0x70: 1, // Configuration
	0x71: 3, // Notification - battery low and motor jam arrive here
	0x72: 2, // Manufacturer Specific
	0x73: 1, // Powerlevel
	0x7A: 2, // Firmware Update Md
	0x80: 1, // Battery
	0x85: 2, // Association
	0x86: 2, // Version
	0x87: 1, // Indicator
	0x8E: 3, // Multi Channel Association
]

@Field static final Integer EP_TOP = 1     // fabric band's upper edge
@Field static final Integer EP_BOTTOM = 2  // fabric band's lower edge

/** Window Covering parameter advertised by this motor for position (mask byte1 bit5). */
@Field static final Integer WC_POSITION_PARAM = 13

/** Z-Wave multilevel tops out at 99; the UI scale is 0-100. */
@Field static final Integer DEVICE_MAX = 99
@Field static final Integer UI_MAX = 100

/** Duration byte 0xFE means "unknown" and is the travel-limit tell. */
@Field static final Integer WC_DURATION_UNKNOWN = 0xFE
@Field static final Map WC_DURATION_NOTES = [0: "already at target", 254: "unknown", 255: "factory default"]

@Field static final Integer ENDPOINT_PROBE_RETRY_SEC = 20
/** Full travel takes 40-50 s, and the motor reports its starting position until it stops. */
@Field static final Integer TRAVEL_SETTLE_SEC = 60
/** A stuck reading must repeat after this long before it means missing travel limits. */
@Field static final Integer LIMITS_CONFIRM_SEC = 60
/** Shorter than the settle time, so the settle refresh always reports the real state. */
@Field static final Integer TRAVEL_WINDOW_SEC = 55
@Field static final Integer RAW_MODE_MAX_SEC = 7200
@Field static final Integer REFRESH_WATCHDOG_SEC = 25

@Field static final Map CONTROL_CC_OPTIONS = [
	"windowCovering": "Window Covering, parameter 13 (default)",
	"multilevel"    : "Switch Multilevel V3 Set",
	"basic"         : "Basic Set (diagnostic only, no partial positions)",
]
@Field static final Map WC_DURATION_OPTIONS = ["0xFF": "Factory default (255)", "0x00": "Instant (0)"]
@Field static final Map LOG_LEVELS = [0: "Error", 1: "Warn", 2: "Info", 3: "Debug", 4: "Trace"]
@Field static final Map LOG_TIMES = [0: "Indefinitely", 30: "30 Minutes", 60: "1 Hour", 120: "2 Hours", 180: "3 Hours", 360: "6 Hours", 720: "12 Hours", 1440: "24 Hours"]

metadata {
	definition(name: "SmartWings Day/Night Cellular Shade (Z-Wave)",
	           namespace: "solaegis",
	           author: "solaegis",
	           singleThreaded: true,
	           importUrl: "https://raw.githubusercontent.com/solaegis/hubitat-drivers/main/drivers/smartwings-daynight-shade/smartwings-daynight-shade.groovy") {

		capability "Actuator"
		capability "Battery"
		capability "Configuration"
		capability "Refresh"
		capability "WindowShade"

		// Whether the hub can reach the shade. This is the hub's link to the motor,
		// not anything the motor reports about itself.
		attribute "commStatus", "enum", ["online", "offline"]
		// Human-readable last significant event. Written on transitions and failures
		// only - a per-command attribute would churn events on a memory-limited hub.
		attribute "diagnostic", "string"
		// Per-rail UI positions on the parent so both motors are visible without opening children.
		attribute "bottomPosition", "number"
		attribute "topPosition", "number"
		// Compact HTML/SVG of the pane: top fabric from the header, bottom from the sill.
		// Best viewed on a Dashboard Attribute tile; Current States may render or show markup.
		attribute "windowView", "string"

		command "createChildDevices"
		command "deviceDiagnostics"
		command "probeEndpoints"
		command "probeWindowCovering"

		fingerprint mfr: "045A", prod: "0004", deviceId: "0509",
			inClusters: "0x5E,0x55,0x9F,0x6C,0x26,0x70,0x85,0x59,0x8E,0x86,0x72,0x5A,0x7A,0x60,0x73,0x80,0x71,0x6A,0x87,0x22",
			deviceJoinName: "SmartWings Day/Night Shade"
	}

	preferences {
		// Evaluated when Preferences is opened; Hubitat Easy Dashboard has no Attribute tile.
		input name: "windowViewPref", type: "paragraph",
			title: fmtTitle("Window view"),
			description: windowViewPreferenceHtml()

		input name: "controlCC", type: "enum",
			title: fmtTitle("Motor control command class"),
			description: fmtDesc("Which command class drives the motors. Leave on Window Covering unless the rails do not move; see the readme's calibration section."),
			defaultValue: "windowCovering", options: CONTROL_CC_OPTIONS

		input name: "wcDuration", type: "enum",
			title: fmtTitle("Window Covering set duration"),
			description: fmtDesc("Duration byte sent with a Window Covering Set."),
			defaultValue: "0xFF", options: WC_DURATION_OPTIONS

		input name: "swapRailEndpoints", type: "bool",
			title: fmtTitle("Swap rail endpoints"),
			description: fmtDesc("Default mapping is EP1 = Top (upper edge), EP2 = Bottom (lower edge). Turn on only if your shade is wired the other way round."),
			defaultValue: false

		input name: "invertPosition", type: "bool",
			title: fmtTitle("Invert position scale"),
			description: fmtDesc("Report and accept 0 as open and 100 as closed, reversing the usual convention. Applies to both rails and to the parent."),
			defaultValue: false

		input name: "delayBetweenCommands", type: "number",
			title: fmtTitle("Delay between motor commands (ms)"),
			description: fmtDesc("Gap between the two rails' commands. Too short and the second command collides with the first."),
			defaultValue: 2000, range: "200..10000"

		input name: "enableSupervision", type: "bool",
			title: fmtTitle("Supervised commands"),
			description: fmtDesc("Wrap motor commands in Z-Wave Supervision and retry unacknowledged ones. Improves reliability on a securely paired shade; a few firmware revisions do not answer Supervision at all."),
			defaultValue: false

		input name: "rawPositionReporting", type: "bool",
			title: fmtTitle("Raw position reporting (calibration only)"),
			description: fmtDesc("Pass the device's raw 0-99 through untouched, bypassing all inversion. Use this to work out which way each rail runs, it turns itself off after 2 hours."),
			defaultValue: false

		input name: "failureThreshold", type: "number",
			title: fmtTitle("Silent refreshes before marking the shade offline"),
			description: fmtDesc("How many consecutive refreshes may go unanswered before commStatus becomes offline."),
			defaultValue: 3, range: "1..20"

		input name: "logLevel", type: "enum",
			title: fmtTitle("Logging level"),
			description: fmtDesc("Logs the selected level and everything above it."),
			defaultValue: 2, options: LOG_LEVELS

		input name: "logLevelTime", type: "enum",
			title: fmtTitle("Debug logging duration"),
			description: fmtDesc("How long Debug or Trace logging stays on before dropping back."),
			defaultValue: 30, options: LOG_TIMES
	}
}


/*
 *******************************************************************************
 * Lifecycle
 *******************************************************************************
 */

void installed() {
	logInfo "Installed - running Configure once the radio settles"
	state.deviceSync = true
	checkLogLevel()
	runIn(1, "configure")
}

void updated() {
	logDebug "Preferences saved"
	checkLogLevel()
	armSchedules()
	armRawModeTimeout()
	// The scale preferences change what every stored position means.
	runIn(3, "executeRefreshCmds")

	// A lifeline association that was never confirmed means remote-driven movement
	// never reaches the hub, and no amount of polling will paper over it.
	if (state.group1Assoc != true) {
		logWarn "Lifeline association not confirmed - running Configure to repair reporting"
		runIn(2, "configure")
	}
}

void uninstalled() {
	logInfo "Uninstalled - clearing schedules"
	disarmSchedules()
}

void configure() {
	logInfo "Configure - probing endpoints and refreshing"

	state.deviceSync = true
	unschedule("retryEndpointProbe")
	unschedule("warnEndpointsMissing")

	sendEndpointProbe(false)
	// When endpoints are already known the probe returns early, so association repair
	// must run here too — otherwise a wrong lifeline can never be fixed by Configure.
	configureAssociations()
	runIn(2, "executeRefreshCmds")
	runIn(ENDPOINT_PROBE_RETRY_SEC, "retryEndpointProbe")
	armSchedules()
}

void parse(String description) {
	zwaveParse(description)
}

/*
 *******************************************************************************
 * Scheduling
 *
 * Every schedule/unschedule in the driver lives in this section. Refresh does not
 * poll on its own - declaring the capability only gets you a button - so without
 * the cron below, battery would go stale and a rail moved by the physical remote
 * would never be noticed if the lifeline association is imperfect.
 *******************************************************************************
 */

/**
 * Arm the recurring reconcile, and nothing else.
 *
 * This deliberately does not clear the one-shot timers. Configure arms the endpoint
 * probe retry and then calls this; a blanket unschedule here would cancel the retry
 * it had just set, and the shade would be given one chance to answer instead of two.
 */
private void armSchedules() {
	unschedule("scheduledRefresh")
	// Deliberately coarse. These are battery motors; a tight poll buys nothing and
	// costs mesh traffic and battery.
	schedule("0 7 */3 * * ?", "scheduledRefresh")
	logDebug "Scheduled reconcile every 3 hours"
}

/** Cancel everything. Uninstall only. */
private void disarmSchedules() {
	unschedule("scheduledRefresh")
	unschedule("retryEndpointProbe")
	unschedule("warnEndpointsMissing")
	unschedule("refreshWatchdog")
	unschedule("settleAfterTravel")
	unschedule("recheckTravelLimits")
	unschedule("rawModeOff")
	unschedule("executeRefreshCmds")
	unschedule("configure")
	unschedule("logsOff")
}

void scheduledRefresh() {
	// Also catches calibration left on by a version that had no timeout.
	if (rawPositionMode() && now() >= safeToLong(state.rawModeOffAt, 0L)) {
		rawModeOff()
		return
	}
	logDebug "Scheduled reconcile"
	executeRefreshCmds()
}

private void armRawModeTimeout() {
	unschedule("rawModeOff")
	if (!rawPositionMode()) {
		state.remove("rawModeOffAt")
		return
	}
	state.rawModeOffAt = now() + (RAW_MODE_MAX_SEC * 1000L)
	runIn(RAW_MODE_MAX_SEC, "rawModeOff")
}

/** Calibration mode is easy to forget, and while it is on no rail ever reads 100. */
void rawModeOff() {
	state.remove("rawModeOffAt")
	if (!rawPositionMode()) return
	logWarn "Raw position reporting turned off - it is for calibration only"
	device.updateSetting("rawPositionReporting", [value: "false", type: "bool"])
	runIn(3, "executeRefreshCmds")
}

/** Second look at a rail that seemed stuck. */
void recheckTravelLimits() {
	executeRefreshCmds()
}

/** Re-read both rails once the motors have had time to finish travelling. */
void settleAfterTravel() {
	executeRefreshCmds()
}

private void scheduleSettle() {
	runIn(TRAVEL_SETTLE_SEC, "settleAfterTravel")
}

/*
 *******************************************************************************
 * Refresh
 *******************************************************************************
 */

void refresh() {
	logDebug "Refresh requested"
	executeRefreshCmds()
}

void executeRefreshCmds() {
	List<String> cmds = []

	if (state.deviceSync || !device.getDataValue("firmwareVersion")) {
		cmds << mfgSpecificGetCmd()
		cmds << versionGetCmd()
		state.remove("deviceSync")
	}

	cmds << batteryGetCmd()

	List eps = endPointList()
	if (!eps) {
		logWarn "No endpoints known yet, so refresh can read no rail positions. Run Configure while the shade is awake."
	}
	eps.each { Integer ep -> cmds << railGetCmd(ep) }

	// Liveness check: remember how many reports we had heard when the gets went out,
	// and see whether that number moved by the time the watchdog fires.
	Long mark = safeToLong(state.reportCount, 0L)
	runIn(REFRESH_WATCHDOG_SEC, "refreshWatchdog", [data: [mark: mark]])

	sendCommands(cmds, 300)
}

/**
 * Fires after a refresh. If not a single report arrived in the meantime, the shade
 * is not answering and the health ladder advances.
 */
void refreshWatchdog(Map data) {
	Long mark = safeToLong(data?.mark, 0L)
	Long now = safeToLong(state.reportCount, 0L)

	if (now > mark) {
		recordSuccess()
	} else {
		recordFailure("refresh", "no report within ${REFRESH_WATCHDOG_SEC}s")
	}
}


/*
 *******************************************************************************
 * Position codec
 *
 * Three separate scales meet here, and keeping them apart is most of the job:
 *
 *   raw     what the motor reports and accepts, 0..99 — height above the sill.
 *   rail UI what a rail's child device shows, 0..100, same height scale
 *           (100 = at the header, 0 = at the sill).
 *   parent  how much of the window is uncovered glass, 0..100.
 *
 * EP1 is the Top rail (band upper edge) and EP2 is the Bottom rail (band lower edge).
 * Both report height above the sill; there is no per-rail invert. swapRailEndpoints
 * remaps which physical endpoint plays which role. invertPosition is a separate,
 * user-facing flip applied on top of height-above-sill for UI values only — aggregation
 * and parent motor commands always work in height space so the uncovered-glass math stays
 * valid when the scale is inverted.
 *
 * Raw 99 and rail UI 100 both mean the header stop: the device scale has no 100, so
 * the two values are deliberately conflated. Setting 99 lands on the same physical
 * stop as setting 100.
 *******************************************************************************
 */

/** Rail UI (0..100, may be inverted) to height above the sill (100 = header). */
private Integer uiToHeight(def uiPosition) {
	Integer ui = validateRange(uiPosition, 0, 0, UI_MAX)
	return invertPositionEnabled() ? (UI_MAX - ui) : ui
}

/** Height above the sill to rail/parent UI (applies invertPosition when set). */
private Integer heightToUi(def height) {
	Integer h = validateRange(height, 0, 0, UI_MAX)
	return invertPositionEnabled() ? (UI_MAX - h) : h
}

/** Height above the sill (0..100) to the raw value on the wire (0..99). */
private Integer heightToRaw(def height) {
	return Math.min(validateRange(height, 0, 0, UI_MAX), DEVICE_MAX)
}

/** Raw motor value (0..99) to height above the sill (0..100). */
private Integer rawToHeight(def rawValue) {
	Integer raw = validateRange(rawValue, 0, 0, DEVICE_MAX)
	return (raw >= DEVICE_MAX) ? UI_MAX : raw
}

/** Rail UI position (0..100) to the raw value to put on the wire (0..99). */
private Integer uiToRaw(Integer ep, def uiPosition) {
	Integer ui = validateRange(uiPosition, 0, 0, UI_MAX)

	if (rawPositionMode()) {
		return Math.min(ui, DEVICE_MAX)
	}

	return heightToRaw(uiToHeight(ui))
}

/** Raw value from the motor (0..99) to a rail UI position (0..100). */
private Integer rawToUi(Integer ep, def rawValue) {
	Integer raw = validateRange(rawValue, 0, 0, DEVICE_MAX)

	// Calibration returns before the 99-to-100 promotion below: the whole point of the
	// mode is to show exactly what the motor said, promotions included.
	if (rawPositionMode()) {
		return raw
	}

	return heightToUi(rawToHeight(raw))
}

/** A rail position as shown on a device page, back to height above the sill. */
private Integer railUiToHeight(def uiPosition) {
	return rawPositionMode() ? rawToHeight(uiPosition) : uiToHeight(uiPosition)
}

/**
 * Map logical Top/Bottom role to the physical multi-channel endpoint (and back —
 * the swap is an involution). Default: EP_TOP=1, EP_BOTTOM=2.
 */
private Integer wireEp(Integer ep) {
	Integer endpoint = safeToInt(ep, 0)
	if (!boolPref("swapRailEndpoints", false)) return endpoint
	if (endpoint == EP_TOP) return EP_BOTTOM
	if (endpoint == EP_BOTTOM) return EP_TOP
	return endpoint
}

private boolean invertPositionEnabled() {
	return boolPref("invertPosition", false)
}

private boolean rawPositionMode() {
	return boolPref("rawPositionReporting", false)
}

/**
 * UI position to a windowShade value. openAmount is always "more open = higher" in the
 * caller's space: for a rail that is height above sill; for the parent that is uncovered
 * glass. When invertPosition is on, UI values are flipped first so 0 still means open.
 */
private String uiToShadeState(Integer uiPosition) {
	return openAmountToShadeState(uiToHeight(uiPosition))
}

/** The same for a value already in "higher is more open" space. */
private String openAmountToShadeState(Integer openAmount) {
	if (openAmount <= 0) return "closed"
	if (openAmount >= UI_MAX) return "open"
	return "partially open"
}

/**
 * Uncovered glass given both rails' heights above the sill.
 *
 * Open above the top edge = (100 - topHeight); open below the bottom edge = bottomHeight.
 * Example: topHeight 76 / bottomHeight 40 → 24% + 40% = 64% uncovered.
 * Both at 100 (header) → clear pane; top at 100 and bottom at 0 → full cover.
 */
private Integer aggregateParentPosition(Integer bottomHeight, Integer topHeight) {
	Integer bottom = validateRange(bottomHeight, 0, 0, UI_MAX)
	Integer top = validateRange(topHeight, 0, 0, UI_MAX)
	return validateRange((UI_MAX - top) + bottom, 0, 0, UI_MAX)
}

/**
 * Compact HTML/SVG of the fabric band between the two rails.
 *
 * Heights are above the sill. Fabric spans from (100 - topHeight) down to
 * (100 - bottomHeight); light glass is above and below. Example: top 70 / bottom 0
 * → 30% light, 70% shade to the sill.
 *
 * Kept short for Dashboard attribute tiles (~1 KB limit). Pure: no device I/O.
 */
private String buildWindowView(Integer bottomHeight, Integer topHeight) {
	Integer bottom = validateRange(bottomHeight, 0, 0, UI_MAX)
	Integer top = validateRange(topHeight, 0, 0, UI_MAX)
	Integer uncovered = aggregateParentPosition(bottom, top)

	Integer width = 72
	Integer height = 110
	Integer pad = 4
	Integer innerH = height - (2 * pad)
	Integer innerW = width - (2 * pad)

	// Percent down from the header to each band edge.
	Integer fabricTopPct = UI_MAX - top
	Integer fabricBotPct = UI_MAX - bottom
	Integer openTopPct = fabricTopPct
	Integer openBottomPct = bottom
	Integer shadePct = top - bottom
	boolean crossed = (bottom > top)

	StringBuilder svg = new StringBuilder(512)
	svg.append("<svg xmlns=\"http://www.w3.org/2000/svg\" width=\"${width}\" height=\"${height}\" ")
	svg.append("viewBox=\"0 0 ${width} ${height}\">")
	svg.append("<rect x=\"1\" y=\"1\" width=\"${width - 2}\" height=\"${height - 2}\" ")
	svg.append("fill=\"#eef2f6\" stroke=\"#2c3e50\" stroke-width=\"2\" rx=\"2\"/>")

	if (!crossed && shadePct > 0) {
		Integer fabricY = pad + (int) Math.round(innerH * (fabricTopPct / 100.0d))
		Integer fabricH = (int) Math.round(innerH * (shadePct / 100.0d))
		if (fabricH > 0) {
			svg.append("<rect x=\"${pad}\" y=\"${fabricY}\" width=\"${innerW}\" height=\"${fabricH}\" fill=\"#2c3e50\"/>")
		}
	} else if (crossed) {
		openTopPct = uncovered
		openBottomPct = 0
		shadePct = 0
	} else if (top <= 0 && bottom <= 0) {
		// Both at the sill — band collapsed there; pane is clear (light background only).
		openTopPct = 0
		openBottomPct = UI_MAX
		shadePct = 0
	}

	svg.append("</svg>")

	String crossedNote = crossed ? " · crossed rails" : ""
	return "<div style=\"display:inline-block;text-align:center;font-size:11px;line-height:1.3\">" +
		svg.toString() +
		"<div>Top ${openTopPct}% · Shade ${shadePct}% · Bottom ${openBottomPct}%${crossedNote}</div>" +
		"<div style=\"opacity:0.7\">Bottom ${bottom} · Top ${top} · Uncovered ${uncovered}%</div></div>"
}

/*
 *******************************************************************************
 * WindowShade commands (parent)
 *
 * The parent parks the Top edge at the header and positions the Bottom edge, so it
 * behaves as an ordinary bottom-up shade and open/close/setPosition are one code path.
 * Address the Top rail directly through its child device when you want it.
 *******************************************************************************
 */

void open() {
	setPosition(UI_MAX)
}

void close() {
	setPosition(0)
}

void setPosition(position) {
	Integer target = validateRange(position, 0, 0, UI_MAX)
	Integer current = safeToInt(device.currentValue("position"), -1)

	logInfo "Setting shade to ${target}%"
	Integer currentOpen = (current >= 0) ? uiToHeight(current) : -1
	Integer targetOpen = uiToHeight(target)
	sendShadeEvent(0, (currentOpen >= 0 && targetOpen < currentOpen) ? "closing" : "opening")

	// Parent UI is uncovered glass (or inverted). Motor commands always use height above
	// sill so invertPosition cannot park the top rail at the sill.
	Integer uncovered = targetOpen
	List<String> cmds = []
	cmds << railSetCmd(heightToRaw(UI_MAX), wireEp(EP_TOP))
	cmds << railSetCmd(heightToRaw(uncovered), wireEp(EP_BOTTOM))

	scheduleSettle()
	sendCommands(cmds, commandDelayMs())
}

void startPositionChange(String direction) {
	if (direction != "open" && direction != "close") {
		logWarn "startPositionChange: expected 'open' or 'close', got '${direction}'"
		return
	}
	logDebug "startPositionChange ${direction} on the Bottom rail"
	sendShadeEvent(0, direction == "open" ? "opening" : "closing")
	sendCommands(railStartLevelChangeCmd(direction == "open", wireEp(EP_BOTTOM)))
}

void stopPositionChange() {
	logDebug "stopPositionChange on the Bottom rail"
	sendCommands(railStopLevelChangeCmd(wireEp(EP_BOTTOM)))
	scheduleSettle()
}

/*
 *******************************************************************************
 * Component commands (children)
 *
 * One child per rail. Endpoint routing lives here so the capability commands above
 * can keep the no-argument signatures the platform calls them with.
 *******************************************************************************
 */

void componentOpen(childDev) {
	componentSetPosition(childDev, UI_MAX)
}

void componentClose(childDev) {
	componentSetPosition(childDev, 0)
}

void componentSetPosition(childDev, position) {
	Integer ep = getChildEndPoint(childDev)
	if (ep == null) return

	Integer target = validateRange(position, 0, 0, UI_MAX)
	Integer current = safeToInt(childDev.currentValue("position"), -1)

	logInfo "${railLabel(ep)} rail to ${target}%"
	Integer currentOpen = (current >= 0) ? uiToHeight(current) : -1
	Integer targetOpen = uiToHeight(target)
	sendShadeEvent(ep, (currentOpen >= 0 && targetOpen < currentOpen) ? "closing" : "opening")

	scheduleSettle()
	sendCommands(railSetCmd(uiToRaw(ep, target), ep))
}

void componentRefresh(childDev) {
	Integer ep = getChildEndPoint(childDev)
	if (ep == null) return
	logDebug "Refresh ${railLabel(ep)} rail"
	sendCommands(railGetCmd(ep))
}

void componentStartPositionChange(childDev, String direction) {
	Integer ep = getChildEndPoint(childDev)
	if (ep == null) return
	if (direction != "open" && direction != "close") {
		logWarn "componentStartPositionChange: expected 'open' or 'close', got '${direction}'"
		return
	}
	sendShadeEvent(ep, direction == "open" ? "opening" : "closing")
	sendCommands(railStartLevelChangeCmd(direction == "open", ep))
}

void componentStopPositionChange(childDev) {
	Integer ep = getChildEndPoint(childDev)
	if (ep == null) return
	sendCommands(railStopLevelChangeCmd(ep))
	scheduleSettle()
}


/*
 *******************************************************************************
 * Child devices
 *******************************************************************************
 */

void createChildDevices() {
	Integer endPoints = safeToInt(state.endPoints, 0)
	if (endPoints <= 0) {
		logWarn "Endpoints are not known yet, so children cannot be created. Probing now; creation continues when the report arrives."
		sendEndpointProbe(true)
		return
	}

	Integer created = 0
	Integer repaired = 0
	Integer unchanged = 0

	endPointList().each { Integer ep ->
		def childDev = getChildByEndPoint(ep)
		if (!childDev) {
			if (addChild(ep)) created++
		} else if (repairChild(childDev, ep)) {
			repaired++
		} else {
			unchanged++
		}
	}

	logInfo "Child devices: ${created} created, ${repaired} repaired, ${unchanged} already correct"
	runIn(2, "executeRefreshCmds")
}

private boolean addChild(Integer ep) {
	String dni = getChildDNI(ep)
	logDebug "Creating ${railLabel(ep)} child device (DNI ${dni})"

	try {
		def childDev = addChildDevice("hubitat", "Generic Component Window Shade", dni,
			[name: "${device.name} - ${railLabel(ep)}", isComponent: true])
		childDev.updateDataValue("endPoint", "${ep}")
		return true
	} catch (Exception e) {
		logError "Could not create the ${railLabel(ep)} child device: ${e.message}"
		return false
	}
}

/**
 * Repair endPoint data value and align the child name with the current rail label.
 * Renaming can be unreliable on some hubs; failures are logged and ignored.
 */
private boolean repairChild(childDev, Integer physicalEp) {
	boolean changed = false
	if (childDev.getDataValue("endPoint") != "${physicalEp}") {
		childDev.updateDataValue("endPoint", "${physicalEp}")
		changed = true
	}
	String wantName = "${device.name} - ${railLabel(physicalEp)}"
	if (childDev.name != wantName) {
		try {
			childDev.name = wantName
			changed = true
		} catch (Exception e) {
			logDebug "Could not rename ${childDev.displayName} to ${wantName}: ${e.message}"
		}
	}
	// The label is the user's own, so only a rail word naming the opposite rail is changed.
	String rail = railLabel(physicalEp)
	String label = childDev.label
	String fixed = correctedRailLabel(label, rail)
	if (fixed != label) {
		try {
			childDev.label = fixed
			logInfo "Relabelled '${label}' to '${fixed}': it controls the ${rail} rail"
			changed = true
		} catch (Exception e) {
			logWarn "Could not relabel '${label}', which controls the ${rail} rail: ${e.message}"
		}
	}
	if (changed) {
		logDebug "Repaired ${childDev.displayName}: endPoint = ${physicalEp}, name = ${wantName}"
	}
	return changed
}

/** "Den - Top" becomes "Den - Bottom" when the child drives the Bottom rail. Anything else is kept. */
private String correctedRailLabel(String label, String rail) {
	String opposite = (rail == "Top") ? "Bottom" : (rail == "Bottom") ? "Top" : null
	if (!label || !opposite || !label.endsWith(" - " + opposite)) return label
	return label.substring(0, label.length() - opposite.length()) + rail
}

private def getChildByEndPoint(Integer physicalEp) {
	def childDev = getChildDevice(getChildDNI(physicalEp))
	if (childDev) {
		if (childDev.getDataValue("endPoint") != "${physicalEp}") {
			childDev.updateDataValue("endPoint", "${physicalEp}")
		}
		return childDev
	}
	// Fall back to the data value so a child created under an older DNI scheme is
	// still found rather than silently duplicated.
	return childDevices?.find { it.getDataValue("endPoint") == "${physicalEp}" }
}

/**
 * Endpoint for a child. Returns null rather than guessing - a component command that
 * cannot resolve its endpoint must abort, not address the wrong rail.
 */
private Integer getChildEndPoint(childDev) {
	if (!childDev) {
		logWarn "A component command arrived with no child device attached. Run Create Child Devices."
		return null
	}

	Integer ep = safeToInt(childDev.getDataValue("endPoint"), 0)
	if (ep > 0) return ep

	// Backfill from the DNI suffix for children that predate the data value.
	List<String> parts = childDev.deviceNetworkId?.tokenize("-")
	if (parts && parts.size() > 1) {
		ep = safeToInt(parts[-1], 0)
		if (ep > 0) {
			childDev.updateDataValue("endPoint", "${ep}")
			logDebug "Backfilled endPoint ${ep} for ${childDev.displayName} from its DNI"
			return ep
		}
	}

	logWarn "Cannot work out which rail ${childDev.displayName} controls. Run Create Child Devices."
	return null
}

private String getChildDNI(Integer ep) {
	return "${device.deviceNetworkId}-${ep}"
}

private String railLabel(Integer physicalEp) {
	Integer logical = wireEp(safeToInt(physicalEp, 0))
	switch (logical) {
		case EP_BOTTOM: return "Bottom"
		case EP_TOP:    return "Top"
		default:        return "Endpoint ${physicalEp}"
	}
}

private List endPointList() {
	Integer endPoints = safeToInt(state.endPoints, 0)
	return endPoints > 0 ? (1..endPoints).collect { it as Integer } : []
}

/*
 *******************************************************************************
 * Events
 *******************************************************************************
 */

/**
 * Emit an attribute on the parent, skipping the send when nothing changed.
 *
 * Numeric attributes come back from currentValue() as BigDecimal, so "100" and
 * "100.0" describe the same state and must not be treated as a change.
 */
private void updateAttr(String name, def value, String unit = null) {
	def current = device.currentValue(name)
	String newValue = value?.toString()
	String oldValue = current?.toString()

	if (oldValue != null && newValue != null && oldValue.isNumber() && newValue.isNumber()) {
		if ((oldValue as BigDecimal).compareTo(newValue as BigDecimal) == 0) return
	} else if (oldValue == newValue) {
		return
	}

	Map evt = [name: name, value: value, descriptionText: "${device.displayName} ${name} is ${value}${unit ?: ''}"]
	if (unit) evt.unit = unit
	logInfo evt.descriptionText
	sendEvent(evt)
}

/** Emit an attribute on a rail's child device. */
private void updateChildAttr(Integer ep, String name, def value, String unit = null) {
	def childDev = getChildByEndPoint(ep)
	if (!childDev) {
		if (state.deviceSync) {
			logDebug "No child device for endpoint ${ep} yet"
		} else {
			logWarn "No child device for endpoint ${ep}. Run Create Child Devices."
		}
		return
	}

	def current = childDev.currentValue(name)
	if (current?.toString() == value?.toString()) {
		logDebug "${railLabel(ep)} ${name} unchanged at ${value}"
		return
	}

	Map evt = [name: name, value: value, descriptionText: "${childDev.displayName} ${name} is ${value}${unit ?: ''}"]
	if (unit) evt.unit = unit
	logInfo evt.descriptionText
	childDev.parse([evt])
}

/** windowShade for a rail (ep > 0) or for the shade as a whole (ep == 0). */
private void sendShadeEvent(Integer ep, String value) {
	if (ep > 0) {
		updateChildAttr(ep, "windowShade", value)
	} else {
		updateAttr("windowShade", value)
	}
}

private void sendPositionEvent(Integer ep, Integer uiPosition) {
	if (ep > 0) {
		updateChildAttr(ep, "position", uiPosition, "%")
	} else {
		updateAttr("position", uiPosition, "%")
	}
}

/**
 * Battery. Z-Wave reports 0..100 directly - there is no halving or doubling to undo
 * here, unlike the Zigbee variant of this shade whose 0..200 half-percent scale is
 * the source of the well-known "battery reads double" reports.
 *
 * 0xFF is not a percentage. It is the low-battery warning, and conflating it with 255
 * or with 1% loses that distinction.
 */
private void sendBatteryEvent(def rawLevel) {
	Integer level = safeToInt(rawLevel, -1)

	if (level == 0xFF) {
		logWarn "Shade reports a low battery warning"
		updateAttr("diagnostic", "Low battery warning reported")
		updateAttr("battery", 1, "%")
		return
	}

	if (level < 0 || level > 100) {
		logWarn "Ignoring an out-of-range battery report (${rawLevel})"
		return
	}

	updateAttr("battery", level, "%")
}

/**
 * Recompute the parent from both rails. Called after either rail reports, because
 * how open the window is depends on both.
 *
 * Heights come from state, not from the children: an event sent through parse() is not
 * guaranteed to be visible to currentValue() yet, and the two rails often report within
 * milliseconds of each other.
 */
private void refreshParentAggregate() {
	// A rail without travel limits reports 0 wherever it really is, so any figure
	// calculated from it would be invented.
	if (limitsMissing(EP_TOP) || limitsMissing(EP_BOTTOM)) {
		sendShadeEvent(0, "unknown")
		return
	}

	Integer bottomHeight = railHeight(wireEp(EP_BOTTOM))
	Integer topHeight = railHeight(wireEp(EP_TOP))
	if (bottomHeight == null || topHeight == null) {
		logDebug "Skipping parent aggregation until both rails have reported a position"
		return
	}

	if (bottomHeight > topHeight) {
		logWarn "Rails report a crossed band (Top height ${topHeight}, Bottom height ${bottomHeight}). " +
			"Check travel limits and Swap rail endpoints if the labels are wrong."
	}

	Integer uncovered = aggregateParentPosition(bottomHeight, topHeight)
	sendPositionEvent(0, heightToUi(uncovered))
	Integer bottomTarget = travelTarget(wireEp(EP_BOTTOM))
	Integer topTarget = travelTarget(wireEp(EP_TOP))
	Integer uncoveredTarget = aggregateParentPosition(
		bottomTarget != null ? bottomTarget : bottomHeight, topTarget != null ? topTarget : topHeight)
	sendShadeEvent(0, travelShadeState(uncovered, uncoveredTarget))
	updateWindowView(bottomHeight, topHeight)
}

/** Last reported height of a rail, or null. The child is the fallback after an upgrade. */
private Integer railHeight(Integer physicalEp) {
	def stored = state["heightEp${physicalEp}".toString()]
	if (stored != null) return safeToInt(stored, 0)
	def shown = getChildByEndPoint(physicalEp)?.currentValue("position")
	return shown == null ? null : railUiToHeight(shown)
}

/**
 * Publish the pane diagram without logging the full HTML (it would drown the log).
 */
private void updateWindowView(Integer bottomUi, Integer topUi) {
	String html = buildWindowView(bottomUi, topUi)
	def current = device.currentValue("windowView")
	if (current?.toString() == html) return
	sendEvent(name: "windowView", value: html,
		descriptionText: "${device.displayName} window view is Bottom ${bottomUi}, Top ${topUi}")
	logDebug "windowView updated: Bottom ${bottomUi}, Top ${topUi}"
}

/**
 * Preferences-tab diagram. Easy Dashboard has no Attribute tile; this is the reliable
 * place to see the SVG. Reopen Preferences (or Refresh then reopen) after the rails move.
 *
 * Must tolerate a null device: Hubitat evaluates preference descriptions when the driver
 * is saved, before any device instance exists.
 */
private String windowViewPreferenceHtml() {
	if (device == null) {
		return fmtDesc("Open Preferences on the device after Refresh to see the window diagram.")
	}
	Integer bottom = safeToInt(device.currentValue("bottomPosition"), -1)
	Integer top = safeToInt(device.currentValue("topPosition"), -1)
	if (bottom < 0 || top < 0) {
		String cached = device.currentValue("windowView")?.toString()
		if (cached) return cached
		return fmtDesc("No rail positions yet. Run Refresh, then reopen Preferences.")
	}
	return buildWindowView(railUiToHeight(bottom), railUiToHeight(top))
}

/*
 *******************************************************************************
 * Health ladder
 *
 * commStatus describes the hub's link to the shade. It is driven by whether refreshes
 * are answered, and it logs the offline transition once rather than on every failure,
 * so a shade taken down for a week does not fill the log.
 *******************************************************************************
 */

private void recordSuccess() {
	if (safeToInt(state.commFailures, 0) > 0) {
		logInfo "Shade is answering again"
		updateAttr("diagnostic", "Responding normally")
	}
	state.commFailures = 0
	updateAttr("commStatus", "online")
}

private void recordFailure(String what, String reason) {
	Integer failures = safeToInt(state.commFailures, 0) + 1
	state.commFailures = failures
	Integer threshold = validateRange(settings.failureThreshold, 3, 1, 20)

	if (failures >= threshold) {
		if (device.currentValue("commStatus")?.toString() != "offline") {
			logError "Shade marked OFFLINE after ${failures} unanswered ${failures == 1 ? 'attempt' : 'attempts'} (last: ${what} - ${reason})"
			updateAttr("commStatus", "offline")
			updateAttr("diagnostic", "Offline: ${what} - ${reason}")
		} else {
			logDebug "${what} unanswered (${reason}) - still offline after ${failures}"
		}
	} else {
		logWarn "${what} unanswered (${reason}) - ${failures} of ${threshold}"
	}
}


/*
 *******************************************************************************
 * Z-Wave parsing
 *******************************************************************************
 */

private void zwaveParse(String description) {
	hubitat.zwave.Command cmd = zwave.parse(description, COMMAND_CLASS_VERSIONS)

	if (!cmd) {
		logWarn "Could not parse: ${description}"
		return
	}

	// Any report at all proves the link is alive; the refresh watchdog reads this.
	state.reportCount = safeToLong(state.reportCount, 0L) + 1L
	state.lastReport = "${cmd}"

	logTrace "Parsed: ${cmd}"
	zwaveEvent(cmd)
}

void zwaveEvent(hubitat.zwave.commands.multichannelv3.MultiChannelCmdEncap cmd) {
	hubitat.zwave.Command encapsulated = cmd.encapsulatedCommand(COMMAND_CLASS_VERSIONS)
	if (!encapsulated) {
		logWarn "Could not unwrap a multi-channel command: ${cmd}"
		return
	}
	logTrace "Multi-channel ep ${cmd.sourceEndPoint}: ${encapsulated}"
	zwaveEvent(encapsulated, safeToInt(cmd.sourceEndPoint, 0))
}

void zwaveEvent(hubitat.zwave.commands.supervisionv1.SupervisionGet cmd, ep = 0) {
	hubitat.zwave.Command encapsulated = cmd.encapsulatedCommand(COMMAND_CLASS_VERSIONS)
	if (encapsulated) {
		zwaveEvent(encapsulated, safeToInt(ep, 0))
	} else {
		logWarn "Could not unwrap a supervised command: ${cmd}"
	}
	sendCommands(secureCmd(zwave.supervisionV1.supervisionReport(
		sessionID: cmd.sessionID, reserved: 0, moreStatusUpdates: false, status: 0xFF, duration: 0), safeToInt(ep, 0)))
}

/*
 *******************************************************************************
 * Z-Wave event handlers
 *******************************************************************************
 */

void zwaveEvent(hubitat.zwave.commands.multichannelv3.MultiChannelEndPointReport cmd, ep = 0) {
	Integer endPoints = safeToInt(cmd.endPoints, 0)
	if (endPoints <= 0) {
		logWarn "Shade reported no endpoints, which should not happen on a dual-motor unit"
		return
	}

	logInfo "Shade reports ${endPoints} endpoints"
	state.endPoints = endPoints
	unschedule("retryEndpointProbe")
	unschedule("warnEndpointsMissing")

	createChildDevices()
	configureAssociations()
	runIn(2, "executeRefreshCmds")
}

void zwaveEvent(hubitat.zwave.commands.batteryv1.BatteryReport cmd, ep = 0) {
	logDebug "Battery report: ${cmd}"
	sendBatteryEvent(cmd.batteryLevel)
}

void zwaveEvent(hubitat.zwave.commands.switchmultilevelv1.SwitchMultilevelReport cmd, ep = 0) {
	handleRailReport(safeToInt(ep, 0), safeToInt(cmd.value, 0))
}

void zwaveEvent(hubitat.zwave.commands.switchmultilevelv3.SwitchMultilevelReport cmd, ep = 0) {
	handleRailReport(safeToInt(ep, 0), safeToInt(cmd.value, 0))
}

void zwaveEvent(hubitat.zwave.commands.windowcoveringv1.WindowCoveringReport cmd, ep = 0) {
	Integer endPoint = safeToInt(ep, 0)
	Integer current = safeToInt(cmd.currentValue, -1)
	Integer target = safeToInt(cmd.targetValue, -1)
	Integer duration = safeToInt(cmd.duration, -1)

	logDebug "Window Covering report ep ${endPoint}: parameter ${cmd.parameterId}, current ${current}, " +
		"target ${target}, duration ${duration}${WC_DURATION_NOTES[duration] ? " (${WC_DURATION_NOTES[duration]})" : ''}"

	// Root-endpoint reports describe no particular rail, so they stay diagnostic.
	if (endPoint > 0) handleWindowCovering(endPoint, current, target, duration)
}

/**
 * Travelling and stuck look the same in one report: a target the rail has not reached,
 * with an unknown duration. Time tells them apart, so the first such reading only arms a
 * second look.
 */
private void handleWindowCovering(Integer endPoint, Integer current, Integer target, Integer duration) {
	String suspectKey = "limitsSuspectEp${endPoint}".toString()

	if (!limitsLookMissing(current, target, duration)) {
		state.remove(suspectKey)
		if (limitsProven(current, target, duration)) clearLimitsMissing(endPoint)
	} else if (!limitsMissing(endPoint)) {
		Map suspect = state[suspectKey] as Map
		boolean same = suspect && suspect.current == current && suspect.target == target
		if (!same) {
			state[suspectKey] = [current: current, target: target, at: now()]
			runIn(LIMITS_CONFIRM_SEC + 5, "recheckTravelLimits")
		}
		if (!same || (now() - safeToLong(suspect.at, 0L)) < (LIMITS_CONFIRM_SEC * 1000L)) {
			logDebug "${railLabel(endPoint)} rail is travelling from ${current} to ${target}, or stuck - checking again"
			recordSuccess()
			return
		}
		state.remove(suspectKey)
		logWarn "${railLabel(endPoint)} rail accepted a target of ${target} but is still at ${current}. " +
			"This rail has no travel limits stored, so it cannot position itself. Set them at the SmartWings " +
			"remote before the hub can drive it - see the readme's calibration section."
		state["limitsMissingEp${endPoint}".toString()] = true
		updateAttr("diagnostic", limitsMissingText(endPoint))
	}

	if (current >= 0) handleRailReport(endPoint, current)
}

/** Remember where a rail was sent. */
private void noteTravel(Integer physicalEp, Integer rawTarget) {
	state["travelEp${physicalEp}".toString()] = [target: rawToHeight(rawTarget), at: now()]
}

/**
 * Height a rail is still travelling to, or null when it has arrived or run out of time.
 *
 * The driver's own record is used because the motor's is no help: a second command makes
 * it stop, report the point it stopped at as if that were its target, and move on.
 */
private Integer travelTarget(Integer physicalEp) {
	String key = "travelEp${physicalEp}".toString()
	Map travel = state[key] as Map
	if (!travel) return null
	boolean expired = (now() - safeToLong(travel.at, 0L)) >= (TRAVEL_WINDOW_SEC * 1000L)
	if (expired || limitsMissing(physicalEp) || railHeight(physicalEp) == travel.target) {
		state.remove(key)
		return null
	}
	return safeToInt(travel.target, 0)
}

/** windowShade for something now at one open amount and heading for another (null = at rest). */
private String travelShadeState(Integer openAmount, Integer targetAmount) {
	if (targetAmount == null || targetAmount == openAmount) return openAmountToShadeState(openAmount)
	return targetAmount > openAmount ? "opening" : "closing"
}

private boolean limitsMissing(Integer physicalEp) {
	return state["limitsMissingEp${physicalEp}".toString()] == true
}

private boolean limitsLookMissing(Integer current, Integer target, Integer duration) {
	return duration == WC_DURATION_UNKNOWN && target >= 0 && target != current
}

/**
 * True when a report shows the rail at rest where it was sent. A motor without limits
 * sits at 0, so a report of 0 proves nothing either way.
 */
private boolean limitsProven(Integer current, Integer target, Integer duration) {
	return current > 0 && current <= DEVICE_MAX && (target == current || duration == 0)
}

private String limitsMissingText(Integer physicalEp) {
	return "${railLabel(physicalEp)} rail has no stored travel limits".toString()
}

/**
 * Retire the travel-limit diagnostic for a rail that has proved it can position itself.
 * Only that message is replaced: any other condition on show is still current. Matching
 * on the text also clears a message left behind by a version that kept no per-rail flag.
 */
private void clearLimitsMissing(Integer physicalEp) {
	state.remove("limitsMissingEp${physicalEp}".toString())
	if (device.currentValue("diagnostic")?.toString() != limitsMissingText(physicalEp)) return

	Integer other = physicalEp == EP_TOP ? EP_BOTTOM : EP_TOP
	boolean otherMissing = state["limitsMissingEp${other}".toString()] == true
	logInfo "${railLabel(physicalEp)} rail is positioning itself, so its travel limits are stored"
	updateAttr("diagnostic", otherMissing ? limitsMissingText(other) : "Responding normally")
}

void zwaveEvent(hubitat.zwave.commands.windowcoveringv1.WindowCoveringSupportedReport cmd, ep = 0) {
	logInfo "Window Covering parameters supported at ep ${ep}: ${cmd}"
}

void zwaveEvent(hubitat.zwave.commands.multichannelv3.MultiChannelCapabilityReport cmd, ep = 0) {
	logInfo "Endpoint ${cmd.endPoint ?: ep} capabilities: generic ${cmd.genericDeviceClass}, " +
		"specific ${cmd.specificDeviceClass}, command classes ${cmd.commandClass}"
}

/**
 * Notification is how this shade reports battery and motor trouble out of band. The
 * mapping is deliberately shallow: report what arrived, and only escalate the two
 * conditions worth waking someone for.
 */
void zwaveEvent(hubitat.zwave.commands.notificationv3.NotificationReport cmd, ep = 0) {
	Integer type = safeToInt(cmd.notificationType, -1)
	Integer event = safeToInt(cmd.event, -1)
	logDebug "Notification ep ${ep}: type ${type}, event ${event}"

	if (type == 0x08) { // Power Management
		if (event == 0x0A || event == 0x0B) {
			logWarn "Shade reports its battery needs replacing"
			updateAttr("diagnostic", "Battery needs replacing")
			sendCommands(batteryGetCmd())
		}
		return
	}

	if (type == 0x09) { // System
		logWarn "Shade reports a system fault (event ${event}) - a jammed or obstructed rail is the usual cause"
		updateAttr("diagnostic", "System fault reported (event ${event})")
		return
	}

	logDebug "Unhandled notification type ${type}, event ${event}"
}

void zwaveEvent(hubitat.zwave.commands.configurationv1.ConfigurationReport cmd, ep = 0) {
	logInfo "Configuration parameter ${cmd.parameterNumber} (size ${cmd.size}) is ${cmd.scaledConfigurationValue}"
}

void zwaveEvent(hubitat.zwave.commands.basicv1.BasicReport cmd, ep = 0) {
	logDebug "Basic report ep ${ep}: ${cmd}"
}

void zwaveEvent(hubitat.zwave.commands.versionv2.VersionReport cmd, ep = 0) {
	String firmware = String.format("%d.%02d", cmd.firmware0Version, cmd.firmware0SubVersion)
	String protocol = String.format("%d.%02d", cmd.zWaveProtocolVersion, cmd.zWaveProtocolSubVersion)
	device.updateDataValue("firmwareVersion", firmware)
	device.updateDataValue("protocolVersion", protocol)
	device.updateDataValue("hardwareVersion", "${cmd.hardwareVersion}")
	logInfo "Firmware ${firmware}, Z-Wave protocol ${protocol}"
}

void zwaveEvent(hubitat.zwave.commands.manufacturerspecificv2.ManufacturerSpecificReport cmd, ep = 0) {
	device.updateDataValue("manufacturer", "${cmd.manufacturerId}")
	device.updateDataValue("deviceType", "${cmd.productTypeId}")
	device.updateDataValue("deviceId", "${cmd.productId}")
	logDebug "Manufacturer ${hubitat.helper.HexUtils.integerToHexString(cmd.manufacturerId, 2)}, " +
		"product type ${hubitat.helper.HexUtils.integerToHexString(cmd.productTypeId, 2)}, " +
		"product ${hubitat.helper.HexUtils.integerToHexString(cmd.productId, 2)}"
}

void zwaveEvent(hubitat.zwave.commands.multichannelassociationv3.MultiChannelAssociationReport cmd, ep = 0) {
	if (safeToInt(cmd.groupingIdentifier, 0) != 1) {
		logDebug "Association group ${cmd.groupingIdentifier}: ${cmd}"
		return
	}

	List members = []
	cmd.multiChannelNodeIds.each { members << "${it.nodeId}:${it.endPointId}" }
	boolean correct = (members == ["${zwaveHubNodeId}:0"])
	state.group1Assoc = correct

	if (correct) {
		logInfo "Lifeline association is correct"
	} else {
		logWarn "Lifeline association is wrong (${members}, expected ${zwaveHubNodeId}:0). " +
			"Movement at the physical remote will not reach the hub until Configure repairs it."
		updateAttr("diagnostic", "Lifeline association incorrect")
	}
}

void zwaveEvent(hubitat.zwave.commands.associationv2.AssociationReport cmd, ep = 0) {
	if (safeToInt(cmd.groupingIdentifier, 0) != 1) {
		logDebug "Association group ${cmd.groupingIdentifier}: ${cmd}"
		return
	}
	// Only trust the plain association report when the device has no endpoints; a
	// multi-channel device's lifeline is settled by the multi-channel report above.
	if (safeToInt(state.endPoints, 0) <= 0) {
		state.group1Assoc = (cmd.nodeId == [zwaveHubNodeId])
		logDebug "Lifeline association: ${cmd.nodeId}"
	}
}

/** Anything with no handler of its own. */
void zwaveEvent(hubitat.zwave.Command cmd, ep = 0) {
	String className = getObjectClassName(cmd)
	if (className?.contains("ApplicationStatus")) {
		logWarn "Shade rejected or deferred the last command: ${cmd} (ep ${ep})"
		updateAttr("diagnostic", "Shade rejected the last command")
	} else {
		logDebug "Unhandled ${className} (ep ${ep}): ${cmd}"
	}
}

/**
 * A rail reported its raw position. Update that rail, then recompute the parent,
 * since how open the window is depends on both rails.
 */
private void handleRailReport(Integer physicalEp, Integer rawValue) {
	if (physicalEp <= 0) {
		logDebug "Ignoring a position report that names no endpoint (raw ${rawValue})"
		return
	}

	Integer ep = wireEp(physicalEp)

	if (rawPositionMode()) {
		logInfo "Calibration: ${railLabel(physicalEp)} rail raw value is ${rawValue}"
	}

	Integer uiPosition = rawToUi(ep, rawValue)
	Integer height = rawToHeight(rawValue)
	state["heightEp${physicalEp}".toString()] = height
	sendPositionEvent(physicalEp, uiPosition)
	sendShadeEvent(physicalEp, limitsMissing(physicalEp) ? "unknown" : travelShadeState(height, travelTarget(physicalEp)))
	if (ep == EP_BOTTOM) {
		updateAttr("bottomPosition", uiPosition, "%")
	} else if (ep == EP_TOP) {
		updateAttr("topPosition", uiPosition, "%")
	}
	refreshParentAggregate()
	recordSuccess()
}


/*
 *******************************************************************************
 * Probes, associations and diagnostics
 *******************************************************************************
 */

void probeEndpoints() {
	logInfo "Probing endpoints and capabilities"
	sendEndpointProbe(true)
	List<String> cmds = []
	cmds << secureCmd(zwave.multiChannelV3.multiChannelCapabilityGet(endPoint: wireEp(EP_TOP)))
	cmds << secureCmd(zwave.multiChannelV3.multiChannelCapabilityGet(endPoint: wireEp(EP_BOTTOM)))
	cmds << secureCmd(zwave.windowCoveringV1.windowCoveringSupportedGet(), wireEp(EP_TOP))
	cmds << secureCmd(zwave.windowCoveringV1.windowCoveringSupportedGet(), wireEp(EP_BOTTOM))
	sendCommands(cmds, 800)
}

private void sendEndpointProbe(boolean force) {
	if (!force && safeToInt(state.endPoints, 0) > 0) {
		logTrace "Endpoints already known (${state.endPoints}); not re-probing"
		return
	}
	logDebug "Asking the shade how many endpoints it has"
	// Do not clear state.endPoints here: losing it while waiting for the reply would
	// leave refresh reading nothing if the reply never comes.
	sendCommands(secureCmd(zwave.multiChannelV3.multiChannelEndPointGet()))
}

void retryEndpointProbe() {
	if (safeToInt(state.endPoints, 0) > 0) return
	logWarn "Endpoints still unknown after ${ENDPOINT_PROBE_RETRY_SEC}s - asking again"
	sendEndpointProbe(true)
	runIn(ENDPOINT_PROBE_RETRY_SEC, "warnEndpointsMissing")
}

void warnEndpointsMissing() {
	if (safeToInt(state.endPoints, 0) > 0) return
	logError "The shade never reported its endpoints. Rail positions cannot be read and children cannot be created. " +
		"Check the device is in range and powered, then run Configure."
	updateAttr("diagnostic", "Endpoints unknown - run Configure")
}

/** Read the position parameter on both rails and on the root, for comparison. */
void probeWindowCovering() {
	logInfo "Reading Window Covering parameter ${WC_POSITION_PARAM} on the root and both rails"
	List<String> cmds = []
	cmds << windowCoveringGetCmd(WC_POSITION_PARAM, 0)
	cmds << windowCoveringGetCmd(WC_POSITION_PARAM, wireEp(EP_TOP))
	cmds << windowCoveringGetCmd(WC_POSITION_PARAM, wireEp(EP_BOTTOM))
	sendCommands(cmds, 800)
}

/**
 * Point the lifeline at the hub. Without this the shade never volunteers a report,
 * so movement at the physical remote is invisible and every position the hub shows
 * is only as fresh as the last poll.
 */
private void configureAssociations() {
	Integer endPoints = safeToInt(state.endPoints, 0)
	if (endPoints <= 0) {
		logDebug "Deferring association setup until endpoints are known"
		return
	}
	if (state.group1Assoc == true) {
		logDebug "Lifeline association already correct"
		return
	}

	logDebug "Setting the multi-channel lifeline association to the hub"
	List<String> cmds = []
	cmds << associationRemoveCmd(1)
	cmds << secureCmd(zwave.multiChannelAssociationV3.multiChannelAssociationSet(
		groupingIdentifier: 1, multiChannelNodeIds: [[nodeId: zwaveHubNodeId, bitAddress: 0, endPointId: 0]]))
	cmds << mcAssociationGetCmd(1)
	sendCommands(cmds, 300)
}

void deviceDiagnostics() {
	List<String> lines = []
	lines << "driver version: ${version()}"
	lines << "endpoints: ${state.endPoints ?: 'UNKNOWN'}"
	lines << "lifeline association correct: ${state.group1Assoc}"
	lines << "firmware: ${device.getDataValue('firmwareVersion')}"
	lines << "secure pairing complete: ${device.getDataValue('zwaveSecurePairingComplete')}"
	lines << "inClusters: ${device.getDataValue('inClusters')}"
	lines << "secureInClusters: ${device.getDataValue('secureInClusters')}"
	lines << "commStatus: ${device.currentValue('commStatus')} (${safeToInt(state.commFailures, 0)} consecutive failures)"
	lines << "reports received: ${safeToInt(state.reportCount, 0)}"
	lines << "last report: ${state.lastReport ?: 'none'}"
	lines << "parent position: ${device.currentValue('position')} bottomPosition=${device.currentValue('bottomPosition')} topPosition=${device.currentValue('topPosition')}"
	lines << "control command class: ${controlCommandClass()}"
	lines << "swapRailEndpoints: ${boolPref('swapRailEndpoints', false)}, invertPosition: ${invertPositionEnabled()}, rawPositionReporting: ${rawPositionMode()}"
	lines << "supervision: ${supervisionEnabled()}, command delay: ${commandDelayMs()}ms"

	List children = getChildDevices() ?: []
	lines << "child devices: ${children.size()}"
	children.each { child ->
		lines << "  ${child.displayName} (${child.deviceNetworkId}) endPoint=${child.getDataValue('endPoint')} " +
			"position=${child.currentValue('position')} windowShade=${child.currentValue('windowShade')}"
	}

	// Deliberately at warn: diagnostics are run when something is wrong, and the user
	// may well have logging turned down at that moment.
	log.warn "${device.displayName} diagnostics:\n  ${lines.join('\n  ')}"

	if (safeToInt(state.endPoints, 0) <= 0) {
		log.warn "${device.displayName}: endpoints are unknown, so refresh reads no positions and Configure skips association. Run Configure while the shade is awake."
	}
}

/*
 *******************************************************************************
 * Z-Wave command builders
 *
 * railSetCmd is the single dispatch point for motor movement. Everything that moves
 * a rail goes through it, so the control command class is chosen in exactly one place.
 *******************************************************************************
 */

private String controlCommandClass() {
	return (settings.controlCC ?: "windowCovering") as String
}

private String railSetCmd(Integer rawValue, Integer ep) {
	Integer value = validateRange(rawValue, 0, 0, DEVICE_MAX)
	String cc = controlCommandClass()
	// A new command restarts the clock on "is this rail stuck?".
	state.remove("limitsSuspectEp${ep}".toString())
	noteTravel(ep, value)
	logDebug "Setting ${railLabel(ep)} rail to raw ${value} using ${cc}"

	switch (cc) {
		case "basic":       return basicSetCmd(value, ep)
		case "multilevel":  return switchMultilevelSetCmd(value, ep)
		default:            return windowCoveringSetCmd(value, ep)
	}
}

private String railGetCmd(Integer ep) {
	switch (controlCommandClass()) {
		case "basic":       return basicGetCmd(ep)
		case "multilevel":  return switchMultilevelGetCmd(ep)
		default:            return windowCoveringGetCmd(WC_POSITION_PARAM, ep)
	}
}

private String railStartLevelChangeCmd(boolean opening, Integer ep) {
	noteTravel(ep, opening ? DEVICE_MAX : 0)
	switch (controlCommandClass()) {
		case "basic":
		case "multilevel":
			// Basic has no Start Level Change; multilevel is the diagnostic fallback.
			return switchMultilevelStartLevelChangeCmd(!opening, ep)
		default:
			return windowCoveringStartLevelChangeCmd(opening, ep)
	}
}

private String railStopLevelChangeCmd(Integer ep) {
	state.remove("travelEp${ep}".toString())
	switch (controlCommandClass()) {
		case "basic":
		case "multilevel":
			return switchMultilevelStopLevelChangeCmd(ep)
		default:
			return windowCoveringStopLevelChangeCmd(ep)
	}
}

private Integer wcDurationByte() {
	return (settings.wcDuration == "0x00") ? 0x00 : 0xFF
}

/**
 * WINDOW_COVERING_SET (0x6A 0x05): parameter count, parameter id, value, duration.
 *
 * Built as raw hex on purpose. Hubitat's values-map builder for this command emits no
 * duration byte, and the motor needs one - a set without it is silently ignored.
 */
private String windowCoveringSetCmd(Integer value, Integer ep) {
	Integer v = validateRange(value, 0, 0, DEVICE_MAX)
	String inner = String.format("6A05%02X%02X%02X%02X", 1, WC_POSITION_PARAM, v, wcDurationByte())
	logTrace "Window Covering set ep ${ep}: ${inner}"
	return motorRawCmd(inner, ep)
}

/** WINDOW_COVERING_GET (0x6A 0x03) takes one parameter id. 0x01 is SUPPORTED_GET, not GET. */
private String windowCoveringGetCmd(Integer param, Integer ep) {
	String inner = String.format("6A03%02X", validateRange(param, WC_POSITION_PARAM, 0, 255))
	return zwaveSecureEncap(ep > 0 ? multiChannelRawCmd(inner, ep) : inner)
}

/**
 * WINDOW_COVERING_START_LEVEL_CHANGE (0x6A 0x06): properties, parameter id, duration.
 * Bit 6 of the properties byte is direction (1 = down); the other bits are reserved.
 */
private String windowCoveringStartLevelChangeCmd(boolean opening, Integer ep) {
	Integer properties = opening ? 0x00 : 0x40
	String inner = String.format("6A06%02X%02X%02X", properties, WC_POSITION_PARAM, wcDurationByte())
	return motorRawCmd(inner, ep)
}

/** WINDOW_COVERING_STOP_LEVEL_CHANGE (0x6A 0x07). */
private String windowCoveringStopLevelChangeCmd(Integer ep) {
	return motorRawCmd(String.format("6A07%02X", WC_POSITION_PARAM), ep)
}

private String switchMultilevelSetCmd(Integer value, Integer ep) {
	Integer v = validateRange(value, 0, 0, DEVICE_MAX)
	return motorSecureCmd(zwave.switchMultilevelV3.switchMultilevelSet(dimmingDuration: 0, value: v), ep)
}

private String switchMultilevelGetCmd(Integer ep) {
	return secureCmd(zwave.switchMultilevelV1.switchMultilevelGet(), ep)
}

private String switchMultilevelStartLevelChangeCmd(boolean down, Integer ep) {
	return motorSecureCmd(zwave.switchMultilevelV1.switchMultilevelStartLevelChange(
		upDown: down, ignoreStartLevel: 1, startLevel: 0), ep)
}

private String switchMultilevelStopLevelChangeCmd(Integer ep) {
	return motorSecureCmd(zwave.switchMultilevelV1.switchMultilevelStopLevelChange(), ep)
}

/** Diagnostic only: Basic Set collapses the whole range onto fully open or fully closed. */
private String basicSetCmd(Integer value, Integer ep) {
	Integer v = validateRange(value, 0, 0, DEVICE_MAX)
	return motorSecureCmd(zwave.basicV1.basicSet(value: (v >= 50) ? 0xFF : 0x00), ep)
}

private String basicGetCmd(Integer ep) {
	return secureCmd(zwave.basicV1.basicGet(), ep)
}

private String batteryGetCmd()      { return secureCmd(zwave.batteryV1.batteryGet()) }
private String versionGetCmd()      { return secureCmd(zwave.versionV2.versionGet()) }
private String mfgSpecificGetCmd()  { return secureCmd(zwave.manufacturerSpecificV2.manufacturerSpecificGet()) }
private String mcAssociationGetCmd(Integer group) {
	return secureCmd(zwave.multiChannelAssociationV3.multiChannelAssociationGet(groupingIdentifier: group))
}
private String associationRemoveCmd(Integer group) {
	return secureCmd(zwave.associationV2.associationRemove(groupingIdentifier: group, nodeId: []))
}


/*
 *******************************************************************************
 * Sending and encapsulation
 *******************************************************************************
 */

private Integer commandDelayMs() {
	return validateRange(settings.delayBetweenCommands, 2000, 200, 10000)
}

private void sendCommands(String cmd) {
	if (!cmd) return
	sendHubCommand(new hubitat.device.HubAction(cmd, hubitat.device.Protocol.ZWAVE))
}

private void sendCommands(List<String> cmds, Integer delay = 300) {
	List<String> actions = []
	List<String> valid = cmds?.findAll { it } ?: []
	if (!valid) return

	valid.eachWithIndex { String cmd, int i ->
		actions << cmd
		if (i < valid.size() - 1) actions << "delay ${delay}"
	}

	logTrace "Sending ${valid.size()} commands with a ${delay}ms gap"
	sendHubCommand(new hubitat.device.HubMultiAction(actions, hubitat.device.Protocol.ZWAVE))
}

private String secureCmd(String cmd) {
	return zwaveSecureEncap(cmd)
}

private String secureCmd(hubitat.zwave.Command cmd, Integer ep = 0) {
	return zwaveSecureEncap(multiChannelCmd(cmd, ep))
}

private String multiChannelCmd(hubitat.zwave.Command cmd, Integer ep) {
	if (ep > 0) {
		return zwave.multiChannelV3.multiChannelCmdEncap(sourceEndPoint: 0, destinationEndPoint: ep)
			.encapsulate(cmd).format()
	}
	return cmd.format()
}

/** Wrap a raw inner payload (command class, command, parameters) for an endpoint. */
private String multiChannelRawCmd(String innerHex, Integer ep) {
	if (!innerHex || innerHex.length() < 4) return innerHex

	Integer commandClass = Integer.parseInt(innerHex.substring(0, 2), 16)
	Integer command = Integer.parseInt(innerHex.substring(2, 4), 16)
	List<Integer> parameter = []
	for (int i = 4; i < innerHex.length(); i += 2) {
		parameter << Integer.parseInt(innerHex.substring(i, i + 2), 16)
	}

	return zwave.multiChannelV3.multiChannelCmdEncap(
		sourceEndPoint: 0, destinationEndPoint: ep,
		commandClass: commandClass, command: command, parameter: parameter).format()
}

/** Motor movement built from a Hubitat command object. Honours the supervision preference. */
private String motorSecureCmd(hubitat.zwave.Command cmd, Integer ep) {
	return superviseCmd(cmd, ep)
}

/** Motor movement built from raw hex. Honours the supervision preference. */
private String motorRawCmd(String innerHex, Integer ep) {
	if (supervisionEnabled()) return superviseRawCmd(innerHex, ep)
	return zwaveSecureEncap(ep > 0 ? multiChannelRawCmd(innerHex, ep) : innerHex)
}

/*
 *******************************************************************************
 * Supervision
 *
 * Follows the pattern established by jtp10181's zwaveDriverLibrary. Tracked packets
 * live in a static map keyed by device id, so two devices sharing this driver cannot
 * collide over a session id.
 *******************************************************************************
 */

@Field static Map<String, Map<Short, Map>> supervisedPackets = new java.util.concurrent.ConcurrentHashMap()
@Field static Map<String, Short> sessionIDs = new java.util.concurrent.ConcurrentHashMap()
@Field static final Map SUPERVISED_STATUS = [0x00: "not supported", 0x01: "working", 0x02: "failed", 0xFF: "succeeded"]
@Field static final Integer SUPERVISED_RETRIES = 3
@Field static final Integer SUPERVISED_DELAY_MS = 5000

private boolean supervisionEnabled() {
	return boolPref("enableSupervision", false)
}

private String superviseCmd(hubitat.zwave.Command cmd, Integer ep) {
	if (!supervisionEnabled()) return secureCmd(cmd, ep)
	Short sessionId = nextSessionId()
	def encapsulated = zwave.supervisionV1.supervisionGet(sessionID: sessionId, statusUpdates: false).encapsulate(cmd)
	return trackSupervisedPacket(multiChannelCmd(encapsulated, ep), sessionId)
}

/** Supervision-wrap raw hex: 0x6C 0x01, session id, payload length, payload. */
private String superviseRawCmd(String innerHex, Integer ep) {
	Short sessionId = nextSessionId()
	Integer length = (innerHex.length() / 2) as Integer
	String encapsulated = String.format("6C01%02X%02X", (sessionId as Integer) & 0x3F, length) + innerHex
	return trackSupervisedPacket(ep > 0 ? multiChannelRawCmd(encapsulated, ep) : encapsulated, sessionId)
}

private String trackSupervisedPacket(String formatted, Short sessionId) {
	if (supervisedPackets[device.id] == null) supervisedPackets[device.id] = [:]
	supervisedPackets[device.id][sessionId] = [cmd: formatted]

	Integer outstanding = supervisedPackets[device.id]?.size() ?: 1
	runInMillis((SUPERVISED_DELAY_MS * outstanding) + 1000, "supervisionCheck",
		[data: [sessionId: sessionId as Integer, attempt: 1], overwrite: false])

	return zwaveSecureEncap(formatted)
}

private Short nextSessionId() {
	Short sessionId = sessionIDs[device.id] ?: safeToInt(state.supervisionId, 0) as Short
	sessionId = ((sessionId + 1) % 64) as Short
	state.supervisionId = sessionId
	sessionIDs[device.id] = sessionId
	return sessionId
}

void supervisionCheck(Map data) {
	Short sessionId = safeToInt(data?.sessionId, 0) as Short
	Integer attempt = safeToInt(data?.attempt, 1)
	Map tracked = supervisedPackets[device.id]?.get(sessionId)

	if (!tracked) {
		logTrace "Supervision session ${sessionId} already settled"
		return
	}

	if (tracked.working) {
		logDebug "Supervision session ${sessionId} is still working; not retrying"
		supervisedPackets[device.id].remove(sessionId)
		return
	}

	if (attempt > SUPERVISED_RETRIES) {
		logWarn "Shade never acknowledged supervised session ${sessionId} after ${SUPERVISED_RETRIES} retries"
		supervisedPackets[device.id].remove(sessionId)
		recordFailure("supervised command", "no acknowledgement")
		return
	}

	logWarn "Resending supervised session ${sessionId} (retry ${attempt} of ${SUPERVISED_RETRIES})"
	runInMillis(SUPERVISED_DELAY_MS, "supervisionCheck",
		[data: [sessionId: sessionId as Integer, attempt: attempt + 1], overwrite: false])
	sendCommands(secureCmd(tracked.cmd as String))
}

void zwaveEvent(hubitat.zwave.commands.supervisionv1.SupervisionReport cmd, ep = 0) {
	if (supervisedPackets[device.id] == null) supervisedPackets[device.id] = [:]
	Short sessionId = safeToInt(cmd.sessionID, 0) as Short
	Integer status = safeToInt(cmd.status, -1)

	switch (status) {
		case 0x01:
			logDebug "Supervised command working (session ${sessionId})"
			if (supervisedPackets[device.id].containsKey(sessionId)) {
				supervisedPackets[device.id][sessionId].working = true
			}
			break
		case 0xFF:
			logDebug "Supervised command succeeded (session ${sessionId})"
			supervisedPackets[device.id].remove(sessionId)
			break
		default:
			logWarn "Supervised command ${SUPERVISED_STATUS[status] ?: status} (session ${sessionId})"
			supervisedPackets[device.id].remove(sessionId)
			break
	}
}

/*
 *******************************************************************************
 * Logging
 *******************************************************************************
 */

private Map logLevelInfo() {
	return [level: safeToInt(settings.logLevel, 2), time: safeToInt(settings.logLevelTime, 30)]
}

void checkLogLevel(Map levelInfo = [level: null, time: null]) {
	unschedule("logsOff")

	if (settings.logLevel == null) {
		device.updateSetting("logLevel", [value: "2", type: "enum"])
		levelInfo.level = 2
	}
	if (settings.logLevelTime == null) {
		device.updateSetting("logLevelTime", [value: "30", type: "enum"])
		levelInfo.time = 30
	}
	if (levelInfo.level == null) levelInfo = logLevelInfo()

	String message = "Logging level is ${LOG_LEVELS[levelInfo.level]}"
	if (levelInfo.level >= 3 && levelInfo.time > 0) {
		message += " for ${LOG_TIMES[levelInfo.time]}"
		runIn(60 * safeToInt(levelInfo.time, 30), "logsOff")
	}
	logInfo message

	if (levelInfo.level <= 2) state.lastLogLevel = levelInfo.level
}

void setLogLevel(String levelName, String timeName = null) {
	def levelEntry = LOG_LEVELS.find { levelName.equalsIgnoreCase(it.value as String) }
	if (levelEntry == null) {
		logWarn "Unknown logging level '${levelName}'"
		return
	}
	def timeEntry = timeName ? LOG_TIMES.find { timeName.equalsIgnoreCase(it.value as String) } : null

	device.updateSetting("logLevel", [value: "${levelEntry.key}", type: "enum"])
	if (timeEntry != null) {
		device.updateSetting("logLevelTime", [value: "${timeEntry.key}", type: "enum"])
	}
	checkLogLevel([level: levelEntry.key as Integer,
	               time: (timeEntry != null ? timeEntry.key as Integer : logLevelInfo().time)])
}

void logsOff() {
	if (logLevelInfo().level < 3) return
	Integer restore = safeToInt(state.lastLogLevel, 2)
	device.updateSetting("logLevel", [value: "${restore}", type: "enum"])
	log.warn "${device.displayName}: debug logging disabled, back to ${LOG_LEVELS[restore]}"
}

// Errors are never suppressed: a driver whose failures are invisible at the log level
// the readme tells people to run at is a driver with no failures anyone can see.
private void logError(String msg) { log.error "${device.displayName}: ${msg}" }
private void logWarn(String msg)  { if (logLevelInfo().level >= 1) log.warn  "${device.displayName}: ${msg}" }
private void logInfo(String msg)  { if (logLevelInfo().level >= 2) log.info  "${device.displayName}: ${msg}" }
private void logDebug(String msg) { if (logLevelInfo().level >= 3) log.debug "${device.displayName}: ${msg}" }
private void logTrace(String msg) { if (logLevelInfo().level >= 4) log.trace "${device.displayName}: ${msg}" }

/*
 *******************************************************************************
 * Utilities
 *******************************************************************************
 */

String fmtTitle(String str) {
	return "<strong>${str}</strong>"
}

String fmtDesc(String str) {
	return "<div style='font-size: 85%; font-style: italic; padding: 1px 0px 4px 2px;'>${str}</div>"
}

/**
 * Read a boolean preference. Groovy's truthiness treats the string "false" as true,
 * which is exactly how a preference that looks off behaves as if it were on.
 */
private boolean boolPref(String name, boolean defaultValue) {
	def value = settings[name]
	if (value == null) return defaultValue
	if (value instanceof Boolean) return value
	return "${value}".equalsIgnoreCase("true")
}

private Integer safeToInt(def value, Integer defaultValue = 0) {
	if (value == null) return defaultValue
	if (value instanceof Number) return value.intValue()
	String str = "${value}"
	if (str.isInteger()) return str.toInteger()
	if (str.isNumber()) return Math.round(str.toDouble()) as Integer
	return defaultValue
}

private Long safeToLong(def value, Long defaultValue = 0L) {
	if (value == null) return defaultValue
	if (value instanceof Number) return value.longValue()
	String str = "${value}"
	if (str.isLong()) return str.toLong()
	if (str.isNumber()) return Math.round(str.toDouble()) as Long
	return defaultValue
}

private Integer validateRange(def value, Integer defaultValue, Integer low, Integer high) {
	Integer intValue = safeToInt(value, defaultValue)
	if (intValue < low) return low
	if (intValue > high) return high
	return intValue
}
