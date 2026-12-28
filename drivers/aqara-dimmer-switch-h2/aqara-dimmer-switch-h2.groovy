import groovy.transform.Field

/**
 *  Aqara Dimmer Switch H2 (Zigbee)
 *
 *  Zigbee driver for the Aqara Smart Dimmer Switch H2 (2-in-1 Neutral). Primary target
 *  is the US model (WS-K05E / lumi.switch.agl007) with three buttons: power (EP1),
 *  brightness up (EP2), and brightness down (EP3). EU rotary fingerprints
 *  (lumi.switch.agl011 / KD-R01D) are included from Zigbee2MQTT maps and are best-effort.
 *
 *  IMPORTANT: The device ships in Thread/Matter mode. You MUST switch it to Zigbee mode
 *  with the Aqara Home app (Bluetooth, free, no Aqara hub) before pairing with Hubitat.
 *  Zigbee pairing shows a purple indicator ring; Thread shows blue.
 *
 *  ---------------------------------------------------------------------------
 *  Development note
 *
 *  Independent solaegis implementation. Wire-level attribute IDs and exposes follow
 *  Zigbee2MQTT / zigbee-herdsman-converters (Aqara KD-R01D / WS-K05E). Prior Hubitat
 *  community work (prestonbrown/AqaraZigbeeDimmer) mapped US button endpoints and the
 *  Xiaomi 0x00F7 struct path; this driver is not a fork of that code.
 *
 *  Neither project has endorsed this driver.
 *  ---------------------------------------------------------------------------
 *
 *  Changelog
 *
 *  ## [1.0.1] - 2026-12-28
 *    - Fix energy being shown as power: Aqara struct tag 0x95 is energy (kWh) and 0x98 is
 *      power (W). They were swapped, and energy was also divided by 1000.
 *    - Fix power reading 10x too high from Electrical Measurement (the unit is 0.1 W), and
 *      voltage 10x too high from the Aqara struct (0.01 V on this dimmer).
 *    - Read live power from Analog Input on endpoint 21 and ask for reports of it. Stop
 *      reading RMS voltage and current, which the dimmer rejects as unsupported.
 *    - Read power shortly after the light switches. If the light is on but power and energy
 *      are both zero, diagnostic says the neutral wire is probably not connected. The old
 *      check could not fire, because the dimmer reports zeros without a neutral.
 *    - Stop taking switch and level from the Aqara struct. On hardware it says "off" while
 *      the light is on, so the hub showed a lit light as off.
 *    - Drop on/off and level reporting setup. It went to endpoint 21, which rejected it, and
 *      the dimmer reports both without it.
 *    - Wait 40 s, not 20 s, before suggesting Thread mode: Configure alone takes about 20 s.
 *    - lastCheckin updates at most every 5 minutes and logs at debug, not info every minute.
 *    - Accept manufacturer and model values that the hub has already decoded to text.
 *
 *  ## [1.0.0] - 2026-08-29
 *    - Initial release under the solaegis namespace.
 *    - On/Off (0x0006) and Level Control (0x0008) with transition time and defaultLevel.
 *    - US Multistate Input buttons on EP1–3; EU fingerprints for best-effort pairing.
 *    - Aqara FCC0 preferences: decoupled mode, min/max brightness, dimming phase,
 *      power-on behaviour.
 *    - Power / energy / voltage / current via Electrical Measurement and Xiaomi struct.
 *    - Report-liveness health ladder; debug logging auto-disables after 30 minutes.
 *    - Review fixes: capability contract (button commands, numberOfButtons on configure,
 *      checkInterval, CurrentMeter), invertible 0–100 ↔ 0–254 level codec, extracted
 *      Zigbee frame builders, held/released per Z2M lumi lookup, probe-then-judge health,
 *      diagnostic + confirmed FCC0 attributes, metering bind/read, hub temperature scale.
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
String version() { return "1.0.1" }

@Field static final Integer CLUSTER_BASIC = 0x0000
@Field static final Integer CLUSTER_ON_OFF = 0x0006
@Field static final Integer CLUSTER_LEVEL = 0x0008
@Field static final Integer CLUSTER_MULTISTATE = 0x0012
@Field static final Integer CLUSTER_ANALOG_INPUT = 0x000C
@Field static final Integer CLUSTER_ELECTRICAL = 0x0B04
@Field static final Integer CLUSTER_AQARA = 0xFCC0
@Field static final Integer AQARA_MFR_CODE = 0x115F

@Field static final Integer ATTR_XIAOMI_STRUCT = 0x00F7
@Field static final Integer ATTR_OPERATION_MODE = 0x0200
@Field static final Integer ATTR_SENSITIVITY = 0x0234
@Field static final Integer ATTR_PHASE = 0x030A
@Field static final Integer ATTR_MIN_BRIGHTNESS = 0x0515
@Field static final Integer ATTR_MAX_BRIGHTNESS = 0x0516
@Field static final Integer ATTR_POWER_ON_BEHAVIOR = 0x0517

@Field static final Integer EP_POWER = 1
@Field static final Integer EP_BRIGHT = 2
@Field static final Integer EP_DIM = 3
/** Endpoint whose Analog Input presentValue is live power in watts (float). */
@Field static final Integer EP_METER = 21

@Field static final Integer UI_LEVEL_MAX = 100
@Field static final Integer WIRE_LEVEL_MAX = 254

@Field static final Integer LOGS_OFF_SEC = 1800
@Field static final Integer THREAD_MODE_WARN_SEC = 40
@Field static final Integer POWER_HINT_SEC = 60
/** Let the fade finish before reading power. */
@Field static final Integer METER_READ_SEC = 15
@Field static final Integer METER_JUDGE_SEC = 5
@Field static final Integer CHECKIN_EVENT_SEC = 300
/** Electrical Measurement ActivePower is in 0.1 W (acPowerDivisor 10 on WS-K05E). */
@Field static final BigDecimal AC_POWER_DIVISOR = 10.0
/** Anything above this is a decoding error, not a dimmer load. */
@Field static final Integer POWER_SANE_MAX_W = 5000
/** ZCL transition time is uint16 tenths of a second (max 6553.5 s). */
@Field static final Integer TRANSITION_TENTHS_MAX = 0xFFFF

@Field static final String NO_METERING = "Zigbee OK; no power or energy measured with the light on (neutral wire probably not connected)"

/** Xiaomi / Aqara 0x00F7 struct tags used by this driver. */
@Field static final Map XIAOMI_TAGS = [
	0x03: "deviceTemperature",
	0x64: "onOff",      // decoded but not used: reads 0 even when the light is on
	0x65: "brightness", // decoded but not used: the Level cluster is authoritative
	0x95: "energy",
	0x96: "voltage",
	0x97: "current",
	0x98: "power",
]

metadata {
	definition(
		name: "Aqara Dimmer Switch H2 (Zigbee)",
		namespace: "solaegis",
		author: "solaegis",
		importUrl: "https://raw.githubusercontent.com/solaegis/hubitat-drivers/main/drivers/aqara-dimmer-switch-h2/aqara-dimmer-switch-h2.groovy",
		singleThreaded: true
	) {
		capability "Actuator"
		capability "Switch"
		capability "SwitchLevel"
		capability "ChangeLevel"
		capability "Light"
		capability "PowerMeter"
		capability "EnergyMeter"
		capability "VoltageMeasurement"
		capability "CurrentMeter"
		capability "TemperatureMeasurement"
		capability "PushableButton"
		capability "HoldableButton"
		capability "DoubleTapableButton"
		capability "ReleasableButton"
		capability "Configuration"
		capability "Refresh"
		capability "HealthCheck"

		attribute "healthStatus", "enum", ["online", "offline", "unknown"]
		attribute "lastCheckin", "string"
		attribute "driverVersion", "string"
		attribute "diagnostic", "string"
		attribute "operationMode", "string"
		attribute "deviceMinLevel", "number"
		attribute "deviceMaxLevel", "number"
		attribute "dimmingPhase", "string"
		attribute "powerOnBehavior", "string"

		// US Dimmer Switch H2 (WS-K05E)
		fingerprint profileId: "0104", inClusters: "0000,0003,0004,0005,0006,0008,0012,0B04,FCC0",
			outClusters: "0019", manufacturer: "Aqara", model: "lumi.switch.agl007",
			deviceJoinName: "Aqara Dimmer Switch H2 US"
		fingerprint profileId: "0104", endpointId: "01", manufacturer: "Aqara",
			model: "lumi.switch.agl007", deviceJoinName: "Aqara Dimmer Switch H2 US"
		// EU Dimmer Switch H2 (KD-R01D) — best-effort
		fingerprint profileId: "0104", manufacturer: "Aqara", model: "lumi.switch.agl011",
			deviceJoinName: "Aqara Dimmer Switch H2 EU"
		fingerprint profileId: "0104", manufacturer: "Aqara", model: "KD-R01D",
			deviceJoinName: "Aqara Dimmer Switch H2 EU"
	}

	preferences {
		input name: "defaultLevel", type: "number", title: "Default brightness",
			description: "Level used by on() when no previous level is known (1–100).",
			defaultValue: 100, range: "1..100", required: false
		input name: "minBrightness", type: "number", title: "Minimum brightness",
			description: "Device minimum dimming level (0–99). Written to Aqara FCC0.",
			defaultValue: 1, range: "0..99", required: false
		input name: "maxBrightness", type: "number", title: "Maximum brightness",
			description: "Device maximum dimming level (1–100). Written to Aqara FCC0.",
			defaultValue: 100, range: "1..100", required: false
		input name: "transitionTime", type: "decimal", title: "Transition time (seconds)",
			description: "Default fade for setLevel / on when no duration is passed (0–10 s).",
			defaultValue: 1.5, range: "0..10", required: false
		input name: "decoupledMode", type: "bool", title: "Decoupled mode",
			description: "Detach physical controls from the relay (button events still fire).",
			defaultValue: false, required: false
		input name: "powerOnState", type: "enum", title: "Power-on behaviour",
			description: "Load state after a power outage.",
			options: ["on": "On", "off": "Off", "previous": "Previous (memory)"],
			defaultValue: "previous", required: false
		input name: "dimmingMode", type: "enum", title: "Dimming phase",
			description: "Leading edge (forward) or trailing edge (reverse). Default trailing.",
			options: ["leadingEdge": "Leading edge (forward)", "trailingEdge": "Trailing edge (reverse)"],
			defaultValue: "trailingEdge", required: false
		input name: "healthCheckInterval", type: "enum", title: "Health check interval",
			options: ["10": "10 minutes", "15": "15 minutes", "30": "30 minutes",
				"60": "1 hour", "180": "3 hours"],
			defaultValue: "60", required: false
		input name: "failureThreshold", type: "number", title: "Offline after N missed checks",
			description: "Consecutive unanswered health intervals before healthStatus = offline.",
			defaultValue: 2, range: "1..10", required: false
		input name: "logEnable", type: "bool", title: "Enable debug logging",
			description: "Auto-disables after 30 minutes.",
			defaultValue: false, required: false
		input name: "txtEnable", type: "bool", title: "Enable description / info logging",
			defaultValue: true, required: false
	}
}

/*
 *******************************************************************************
 * Lifecycle
 *******************************************************************************
 */

void installed() {
	logInfo "Installed ${driverLabel()}"
	updateDataValue("manufacturer", "Aqara")
	sendEvent(name: "numberOfButtons", value: 3, isStateChange: true)
	sendEvent(name: "driverVersion", value: version(), isStateChange: true)
	sendEvent(name: "healthStatus", value: "unknown", isStateChange: true)
	sendEvent(name: "diagnostic", value: "Awaiting first Zigbee response", isStateChange: true)
	emitCheckInterval()
	initialize()
}

void updated() {
	logInfo "Preferences updated"
	sendEvent(name: "driverVersion", value: version())
	sendEvent(name: "numberOfButtons", value: 3)
	emitCheckInterval()
	initialize()
	if (boolPref("logEnable", false)) {
		logInfo "Debug logging will auto-disable in 30 minutes"
		runIn(LOGS_OFF_SEC, "logsOff")
	} else {
		unschedule("logsOff")
	}
}

void initialize() {
	unschedule("healthCheck")
	unschedule("warnIfNoZigbeeResponse")
	unschedule("warnIfNoPowerReport")
	unschedule("readMetering")
	unschedule("judgeMetering")
	state.remove("powerReported")
	state.remove("powerWarnLogged")
	scheduleHealthCheck()
	runIn(2, "configureNow")
}

/** runIn entry point — Hubitat discards List returns from scheduled methods. */
void configureNow() {
	sendZigbeeCommands(configure())
}

void uninstalled() {
	unschedule()
}

List configure() {
	logInfo "Configuring bindings and reporting"
	updateDataValue("manufacturer", "Aqara")
	sendEvent(name: "driverVersion", value: version())
	sendEvent(name: "numberOfButtons", value: 3)
	emitCheckInterval()
	state.awaitingZigbeeResponse = true
	state.sawZigbeeCluster = false
	runIn(THREAD_MODE_WARN_SEC, "warnIfNoZigbeeResponse")
	runIn(POWER_HINT_SEC, "readMetering")

	String dni = device.deviceNetworkId
	String zid = device.zigbeeId
	List cmds = []
	[EP_POWER, EP_BRIGHT, EP_DIM].each { Integer ep ->
		String epHex = intToHex(ep, 1)
		cmds << zdoBindCmd(dni, epHex, CLUSTER_ON_OFF, zid)
		cmds << zdoBindCmd(dni, epHex, CLUSTER_LEVEL, zid)
		cmds << zdoBindCmd(dni, epHex, CLUSTER_MULTISTATE, zid)
	}
	cmds << zdoBindCmd(dni, intToHex(EP_POWER, 1), CLUSTER_AQARA, zid)
	cmds << zdoBindCmd(dni, intToHex(EP_POWER, 1), CLUSTER_ELECTRICAL, zid)
	cmds << zdoBindCmd(dni, intToHex(EP_METER, 1), CLUSTER_ANALOG_INPUT, zid)
	cmds << meterReportingCmd(dni)
	// No reporting setup for On/Off or Level: the dimmer reports both unprompted, and it
	// restarted when setup was sent to endpoint 1 (seen once, 2026-12-28).
	cmds += preferenceWriteCommands()
	cmds += refreshCommands()
	updateAttr("diagnostic", "Configure sent — waiting for Zigbee response")
	return delayBetween(cmds, 300)
}

List refresh() {
	logInfo "Refreshing"
	state.awaitingZigbeeResponse = true
	runIn(THREAD_MODE_WARN_SEC, "warnIfNoZigbeeResponse")
	return delayBetween(refreshCommands(), 400)
}

void ping() {
	sendZigbeeCommands(refresh())
}

/*
 *******************************************************************************
 * Commands
 *******************************************************************************
 */

List on() {
	Integer level = resolveOnLevel()
	logInfo "Turning on at ${level}%"
	return setLevel(level)
}

List off() {
	logInfo "Turning off"
	return [onOffCmd(device.deviceNetworkId, false)]
}

List setLevel(level) {
	return setLevel(level, null)
}

List setLevel(level, duration) {
	Integer ui = validateRange(level, 0, 0, UI_LEVEL_MAX)
	if (ui == 0) {
		logInfo "setLevel 0 → off"
		return off()
	}

	Integer wire = uiLevelToWire(ui)
	Integer tenths = transitionTenths(duration)
	logInfo "Setting level to ${ui}% (wire ${wire}, transition ${tenths / 10.0}s)"
	return [moveToLevelCmd(device.deviceNetworkId, wire, tenths)]
}

List startLevelChange(String direction) {
	logInfo "startLevelChange ${direction}"
	boolean up = direction?.toLowerCase() == "up"
	return [levelMoveCmd(device.deviceNetworkId, up)]
}

List stopLevelChange() {
	logInfo "stopLevelChange"
	return [levelStopCmd(device.deviceNetworkId)]
}

/** Capability-mandated synthetic button commands (apps / dashboards). */
void push(buttonNumber) {
	emitButtonEvent("pushed", buttonNumber, "digital")
}

void hold(buttonNumber) {
	emitButtonEvent("held", buttonNumber, "digital")
}

void doubleTap(buttonNumber) {
	emitButtonEvent("doubleTapped", buttonNumber, "digital")
}

void release(buttonNumber) {
	emitButtonEvent("released", buttonNumber, "digital")
}

private void emitButtonEvent(String action, def buttonNumber, String type) {
	Integer buttonNum = validateRange(buttonNumber, 1, 1, 3)
	logInfo "Button ${buttonNum} ${action} (${type})"
	sendEvent([
		name           : action,
		value          : buttonNum,
		isStateChange  : true,
		type           : type,
		descriptionText: "${device.displayName} button ${buttonNum} was ${action}",
	])
}

/*
 *******************************************************************************
 * Parse
 *******************************************************************************
 */

void parse(String description) {
	Map descMap
	try {
		descMap = zigbee.parseDescriptionAsMap(description)
	} catch (Exception e) {
		logWarn "Failed to parse: ${description} (${e.message})"
		return
	}
	if (!descMap) return

	Integer clusterInt = descMap.clusterInt
	if (clusterInt == null && descMap.cluster) {
		clusterInt = Integer.parseInt(descMap.cluster as String, 16)
	}
	if (clusterInt == null) {
		logDebug "No cluster in: ${description}"
		return
	}

	boolean functional = (clusterInt == CLUSTER_ON_OFF || clusterInt == CLUSTER_LEVEL ||
		clusterInt == CLUSTER_MULTISTATE || clusterInt == CLUSTER_ELECTRICAL ||
		clusterInt == CLUSTER_ANALOG_INPUT ||
		clusterInt == CLUSTER_AQARA)
	markSeen(functional)

	if (clusterInt == CLUSTER_ON_OFF || clusterInt == CLUSTER_LEVEL) {
		state.sawZigbeeCluster = true
		state.awaitingZigbeeResponse = false
		unschedule("warnIfNoZigbeeResponse")
		if (device.currentValue("diagnostic")?.toString()?.contains("Thread") ||
			device.currentValue("diagnostic")?.toString()?.contains("waiting") ||
			device.currentValue("diagnostic")?.toString()?.contains("Configure")) {
			updateAttr("diagnostic", "Responding normally")
		}
	}

	logDebug "cluster 0x${intToHex(clusterInt, 2)} ep ${descMap.sourceEndpoint ?: descMap.endpoint} attr ${descMap.attrId} value ${descMap.value}"

	switch (clusterInt) {
		case CLUSTER_BASIC:
			parseBasicCluster(descMap)
			break
		case CLUSTER_ON_OFF:
			parseOnOffCluster(descMap)
			break
		case CLUSTER_LEVEL:
			parseLevelCluster(descMap)
			break
		case CLUSTER_MULTISTATE:
			parseMultistateInput(descMap)
			break
		case CLUSTER_ANALOG_INPUT:
			parseAnalogInput(descMap)
			break
		case CLUSTER_ELECTRICAL:
			parseElectricalMeasurement(descMap)
			break
		case CLUSTER_AQARA:
			parseAqaraCluster(descMap)
			break
		case 0x8021:
			logDebug "Bind response"
			break
		default:
			logDebug "Unhandled cluster 0x${intToHex(clusterInt, 2)}"
	}
}

private void parseBasicCluster(Map descMap) {
	if (descMap.attrId == null || descMap.value == null) return
	Integer attrInt = Integer.parseInt(descMap.attrId as String, 16)
	switch (attrInt) {
		case 0x0004:
			String manufacturer = basicText(descMap.value as String)
			if (manufacturer) {
				updateDataValue("manufacturer", manufacturer)
				logInfo "Manufacturer: ${manufacturer}"
			}
			break
		case 0x0005:
			String model = basicText(descMap.value as String)
			if (model) {
				updateDataValue("model", model)
				logInfo "Model: ${model}"
			}
			break
		case 0x0001:
			updateDataValue("application", descMap.value as String)
			break
	}
}

private void parseOnOffCluster(Map descMap) {
	if (descMap.attrId != "0000" || descMap.value == null) return
	String value = (descMap.value == "01" || descMap.value == "1") ? "on" : "off"
	boolean changed = device.currentValue("switch")?.toString() != value
	updateAttr("switch", value)
	if (changed) runIn(METER_READ_SEC, "readMetering")
}

private void parseLevelCluster(Map descMap) {
	if (descMap.attrId != "0000" || descMap.value == null) return
	Integer wire = Integer.parseInt(descMap.value as String, 16)
	Integer ui = wireLevelToUi(wire)
	logDebug "Raw level wire=${wire} → ui=${ui}"
	updateAttr("level", ui, "%")
	// CurrentLevel and OnOff are independent — do not infer switch from level.
}

private void parseMultistateInput(Map descMap) {
	if (descMap.attrId != "0055" || descMap.value == null) return

	String endpoint = (descMap.sourceEndpoint ?: descMap.endpoint ?: "01") as String
	Integer buttonNum = endpointToButton(endpoint)
	Integer actionValue = Integer.parseInt(descMap.value as String, 16)
	String action = multistateActionName(actionValue)

	logInfo "Button ${buttonNum} ${action} (ep ${endpoint}, raw ${actionValue})"
	sendEvent([
		name           : action,
		value          : buttonNum,
		isStateChange  : true,
		type           : "physical",
		descriptionText: "${device.displayName} button ${buttonNum} was ${action}",
	])
}

/** Active power in 0.1 W. Used only until endpoint 21 has given its more precise value. */
private void parseElectricalMeasurement(Map descMap) {
	if (descMap.attrId == null || descMap.value == null) return
	Integer attrInt = Integer.parseInt(descMap.attrId as String, 16)
	if (attrInt != 0x050B) {
		logDebug "Electrical attr 0x${intToHex(attrInt, 2)} = ${descMap.value}"
		return
	}
	if (state.meterEndpointSeen) return
	Integer raw = Integer.parseInt(descMap.value as String, 16)
	emitPower((int) ((short) (raw & 0xFFFF)) / AC_POWER_DIVISOR)
}

/** Live power: Analog Input presentValue on endpoint 21, a float in watts. */
private void parseAnalogInput(Map descMap) {
	if (descMap.attrId != "0055" || descMap.value == null) return
	String endpoint = (descMap.sourceEndpoint ?: descMap.endpoint ?: "") as String
	if (!endpoint || Integer.parseInt(endpoint, 16) != EP_METER) return
	Float watts = hexToFloat(descMap.value as String)
	if (watts == null || watts.isNaN() || watts.isInfinite()) return
	if (emitPower(watts as BigDecimal)) state.meterEndpointSeen = true
}

/** Returns false, and changes nothing, when the value cannot be a real load. */
private boolean emitPower(BigDecimal watts) {
	if (watts < -1 || watts > POWER_SANE_MAX_W) {
		logDebug "Ignoring implausible power ${watts} W"
		return false
	}
	updateAttr("power", watts.max(0.0).setScale(1, BigDecimal.ROUND_HALF_UP), "W")
	return true
}

private void parseAqaraCluster(Map descMap) {
	if (descMap.attrId == null) return
	Integer attrInt = Integer.parseInt(descMap.attrId as String, 16)

	if (attrInt == ATTR_XIAOMI_STRUCT && descMap.value) {
		Map decoded = parseXiaomiStruct(descMap.value as String)
		applyXiaomiStruct(decoded)
		return
	}

	if (descMap.value == null) return

	switch (attrInt) {
		case ATTR_OPERATION_MODE:
			Integer raw = Integer.parseInt(descMap.value as String, 16)
			String mode = (raw == 0) ? "decoupled" : "control_relay"
			updateAttr("operationMode", mode)
			logDebug "operation_mode raw=${raw} (${mode})"
			break
		case ATTR_MIN_BRIGHTNESS:
			Integer raw = Integer.parseInt(descMap.value as String, 16)
			updateAttr("deviceMinLevel", raw)
			logDebug "device min_brightness=${raw}"
			break
		case ATTR_MAX_BRIGHTNESS:
			Integer raw = Integer.parseInt(descMap.value as String, 16)
			updateAttr("deviceMaxLevel", raw)
			logDebug "device max_brightness=${raw}"
			break
		case ATTR_PHASE:
			Integer raw = Integer.parseInt(descMap.value as String, 16)
			String phase = (raw == 0) ? "leadingEdge" : "trailingEdge"
			updateAttr("dimmingPhase", phase)
			logDebug "device phase=${phase}"
			break
		case ATTR_POWER_ON_BEHAVIOR:
			Integer raw = Integer.parseInt(descMap.value as String, 16)
			String pob = powerOnBehaviorName(raw)
			updateAttr("powerOnBehavior", pob)
			logDebug "device power_on_behavior=${raw} (${pob})"
			break
		default:
			logDebug "Aqara attr 0x${intToHex(attrInt, 2)} = ${descMap.value}"
	}
}

private void applyXiaomiStruct(Map decoded) {
	if (!decoded) return

	if (decoded.containsKey("deviceTemperature")) {
		emitTemperature(decoded.deviceTemperature as Integer)
	}
	// Never take switch or level from here: the struct reports "off" while the load is on.
	if (decoded.containsKey("power")) {
		emitPower(decoded.power as BigDecimal)
	}
	if (decoded.containsKey("voltage")) {
		BigDecimal voltage = ((decoded.voltage as BigDecimal) / 100).setScale(1, BigDecimal.ROUND_HALF_UP)
		updateAttr("voltage", voltage, "V")
	}
	if (decoded.containsKey("current")) {
		BigDecimal current = ((decoded.current as BigDecimal) / 1000).setScale(3, BigDecimal.ROUND_HALF_UP)
		updateAttr("amperage", current, "A")
	}
	if (decoded.containsKey("energy")) {
		BigDecimal energy = (decoded.energy as BigDecimal).setScale(3, BigDecimal.ROUND_HALF_UP)
		updateAttr("energy", energy, "kWh")
	}
}

private void emitTemperature(Integer celsius) {
	String scale = location?.temperatureScale?.toString()
	if (scale == "F") {
		Integer f = Math.round(celsius * 9.0d / 5.0d + 32.0d).intValue()
		updateAttr("temperature", f, "°F")
	} else {
		updateAttr("temperature", celsius, "°C")
	}
}

/*
 *******************************************************************************
 * Codec (pure helpers — exercised by codec-test.groovy)
 *******************************************************************************
 */

/**
 * Map Hubitat UI level 0–100 to Zigbee wire level 0–254.
 * Uses 254/100 so encode/decode are inverses (exact round-trip for all 0..100).
 */
private Integer uiLevelToWire(Integer ui) {
	Integer clamped = validateRange(ui, 0, 0, UI_LEVEL_MAX)
	if (clamped <= 0) return 0
	Integer wire = Math.round(clamped * WIRE_LEVEL_MAX / (UI_LEVEL_MAX as double)).intValue()
	return Math.min(WIRE_LEVEL_MAX, Math.max(1, wire))
}

/**
 * Map Zigbee wire level 0–254 to Hubitat UI level 0–100.
 * Inverse of uiLevelToWire.
 */
private Integer wireLevelToUi(Integer wire) {
	Integer clamped = validateRange(wire, 0, 0, WIRE_LEVEL_MAX)
	if (clamped <= 0) return 0
	Integer ui = Math.round(clamped * UI_LEVEL_MAX / (WIRE_LEVEL_MAX as double)).intValue()
	return Math.min(UI_LEVEL_MAX, Math.max(1, ui))
}

/**
 * Parse Aqara/Xiaomi manufacturer struct (FCC0 attr 0x00F7).
 * Returns a map of decoded tag names to values. Malformed input yields a partial map.
 */
private Map parseXiaomiStruct(String hexValue) {
	Map result = [:]
	if (!hexValue) return result

	try {
		byte[] bytes = hexStringToBytes(hexValue)
		int pos = 0
		while (pos < bytes.length - 2) {
			int tag = bytes[pos++] & 0xFF
			int dataType = bytes[pos++] & 0xFF
			def value = null
			int length = 0

			switch (dataType) {
				case 0x10: // Boolean
					if (pos >= bytes.length) {
						logDebug "Xiaomi struct truncated at bool tag 0x${Integer.toHexString(tag)}"
						return result
					}
					value = (bytes[pos++] & 0xFF) != 0
					break
				case 0x18: // Bitmap8
				case 0x20: // Uint8
					if (pos >= bytes.length) {
						logDebug "Xiaomi struct truncated at uint8 tag 0x${Integer.toHexString(tag)}"
						return result
					}
					value = bytes[pos++] & 0xFF
					break
				case 0x21: // Uint16 LE
					if (pos + 1 >= bytes.length) {
						logDebug "Xiaomi struct truncated at uint16 tag 0x${Integer.toHexString(tag)}"
						return result
					}
					value = (bytes[pos++] & 0xFF) | ((bytes[pos++] & 0xFF) << 8)
					break
				case 0x23: // Uint32 LE
					if (pos + 3 >= bytes.length) {
						logDebug "Xiaomi struct truncated at uint32 tag 0x${Integer.toHexString(tag)}"
						return result
					}
					value = ((bytes[pos++] & 0xFF) |
						((bytes[pos++] & 0xFF) << 8) |
						((bytes[pos++] & 0xFF) << 16) |
						((bytes[pos++] & 0xFF) << 24)) & 0xFFFFFFFFL
					break
				case 0x28: // Int8
					if (pos >= bytes.length) {
						logDebug "Xiaomi struct truncated at int8 tag 0x${Integer.toHexString(tag)}"
						return result
					}
					value = (int) ((byte) (bytes[pos++] & 0xFF))
					break
				case 0x29: // Int16 LE
					if (pos + 1 >= bytes.length) {
						logDebug "Xiaomi struct truncated at int16 tag 0x${Integer.toHexString(tag)}"
						return result
					}
					value = (int) ((short) ((bytes[pos++] & 0xFF) | ((bytes[pos++] & 0xFF) << 8)))
					break
				case 0x39: // Float32 LE
					if (pos + 3 >= bytes.length) {
						logDebug "Xiaomi struct truncated at float tag 0x${Integer.toHexString(tag)}"
						return result
					}
					int bits = (bytes[pos++] & 0xFF) |
						((bytes[pos++] & 0xFF) << 8) |
						((bytes[pos++] & 0xFF) << 16) |
						((bytes[pos++] & 0xFF) << 24)
					value = Float.intBitsToFloat(bits)
					break
				case 0x41: // Octet string
				case 0x42: // Char string
					if (pos >= bytes.length) return result
					length = bytes[pos++] & 0xFF
					if (pos + length > bytes.length) {
						logDebug "Xiaomi struct truncated string tag 0x${Integer.toHexString(tag)}"
						return result
					}
					pos += length
					continue
				default:
					logDebug "Xiaomi struct unknown type 0x${Integer.toHexString(dataType)} at tag 0x${Integer.toHexString(tag)}; stopping with partial map"
					return result
			}

			String tagName = XIAOMI_TAGS[tag]
			if (tagName) {
				result[tagName] = value
			}
		}
	} catch (Exception e) {
		logDebug "Xiaomi struct parse error: ${e.message}"
	}
	return result
}

/** IEEE-754 float from the big-endian hex the hub hands over, or null if malformed. */
private Float hexToFloat(String hex) {
	if (!(hex ==~ /[0-9A-Fa-f]{8}/)) return null
	return Float.intBitsToFloat(Long.parseLong(hex, 16).intValue())
}

/** The hub usually decodes Basic strings itself; decode only what is still hex. */
private String basicText(String value) {
	boolean stillHex = value.length() % 2 == 0 && value ==~ /(?:[2-7][0-9A-Fa-f])+/ && value.length() >= 8
	return stillHex ? hexToAscii(value) : value
}

/** Convert a hex string to bytes without relying on Hubitat HexUtils (off-hub testable). */
private byte[] hexStringToBytes(String hex) {
	String clean = hex.replaceAll("\\s", "")
	int len = clean.length()
	byte[] out = new byte[len.intdiv(2)]
	for (int i = 0; i < len; i += 2) {
		out[i.intdiv(2)] = (byte) Integer.parseInt(clean.substring(i, i + 2), 16)
	}
	return out
}

/** Build hex payload for a UINT8 FCC0 write (value only; caller wraps he wattr). */
private String buildUint8Payload(Integer value) {
	return intToHex(validateRange(value, 0, 0, 255), 1)
}

/**
 * Aqara genMultistateInput presentValue → Hubitat button event name.
 * Matches zigbee-herdsman-converters lumiAction: hold=0, single=1, double=2, release=255.
 */
private String multistateActionName(Integer actionValue) {
	switch (actionValue) {
		case 0: return "held"
		case 1: return "pushed"
		case 2: return "doubleTapped"
		case 255: return "released"
		default: return "pushed"
	}
}

private Integer endpointToButton(String endpoint) {
	switch (endpoint?.toLowerCase()) {
		case "01": case "1": return EP_POWER
		case "02": case "2": return EP_BRIGHT
		case "03": case "3": return EP_DIM
		default: return EP_POWER
	}
}

private Integer powerOnBehaviorValue(String pref) {
	switch (pref) {
		case "on": return 0
		case "previous": return 1
		case "off": return 2
		default: return 1
	}
}

private String powerOnBehaviorName(Integer raw) {
	switch (raw) {
		case 0: return "on"
		case 1: return "previous"
		case 2: return "off"
		default: return "previous"
	}
}

/*
 *******************************************************************************
 * Zigbee frame builders (pure — exercised by codec-test.groovy)
 *******************************************************************************
 */

private String onOffCmd(String dni, boolean on) {
	String cmd = on ? "01" : "00"
	return "he cmd 0x${dni} 0x${intToHex(EP_POWER, 1)} 0x${intToHex(CLUSTER_ON_OFF, 2)} 0x${cmd} {}"
}

/** Move to Level with On/Off (0x04): level + transition tenths (LE uint16). */
private String moveToLevelCmd(String dni, Integer wire, Integer tenths) {
	Integer w = validateRange(wire, 1, 1, WIRE_LEVEL_MAX)
	Integer t = validateRange(tenths, 0, 0, TRANSITION_TENTHS_MAX)
	String levelHex = intToHex(w, 1)
	String transLo = intToHex(t & 0xFF, 1)
	String transHi = intToHex((t >> 8) & 0xFF, 1)
	return "he cmd 0x${dni} 0x${intToHex(EP_POWER, 1)} 0x${intToHex(CLUSTER_LEVEL, 2)} 0x04 {${levelHex} ${transLo}${transHi}}"
}

/** Move (0x01): mode + rate (0x32 ≈ moderate). */
private String levelMoveCmd(String dni, boolean up) {
	Integer mode = up ? 0x00 : 0x01
	return "he cmd 0x${dni} 0x${intToHex(EP_POWER, 1)} 0x${intToHex(CLUSTER_LEVEL, 2)} 0x01 {${intToHex(mode, 1)} 32}"
}

private String levelStopCmd(String dni) {
	return "he cmd 0x${dni} 0x${intToHex(EP_POWER, 1)} 0x${intToHex(CLUSTER_LEVEL, 2)} 0x03 {}"
}

private String zdoBindCmd(String dni, String epHex, Integer cluster, String zigbeeId) {
	return "zdo bind 0x${dni} 0x${epHex} 0x01 0x${intToHex(cluster, 2)} {${zigbeeId}} {}"
}

private String wattrUint8Cmd(String dni, String epHex, Integer attr, Integer value, String mfrHex) {
	return "he wattr 0x${dni} 0x${epHex} 0x${intToHex(CLUSTER_AQARA, 2)} 0x${intToHex(attr, 2)} " +
		"0x20 {${buildUint8Payload(value)}} {${mfrHex}}"
}

private String rattrCmd(String dni, String epHex, Integer cluster, Integer attr, String mfrSuffix) {
	return "he rattr 0x${dni} 0x${epHex} 0x${intToHex(cluster, 2)} 0x${intToHex(attr, 2)} ${mfrSuffix}"
}

/** Report power every 10 s to 10 min, on a change of 1 W (float 1.0, little-endian). */
private String meterReportingCmd(String dni) {
	return "he cr 0x${dni} 0x${intToHex(EP_METER, 1)} 0x${intToHex(CLUSTER_ANALOG_INPUT, 2)} 0x0055 0x39 10 600 {0000803F} {}"
}

private List meterReadCommands(String dni) {
	return [
		rattrCmd(dni, intToHex(EP_METER, 1), CLUSTER_ANALOG_INPUT, 0x0055, "{}"),
		rattrCmd(dni, intToHex(EP_POWER, 1), CLUSTER_ELECTRICAL, 0x050B, "{}"),
	]
}

/*
 *******************************************************************************
 * Preference → Zigbee writes
 *******************************************************************************
 */

private List preferenceWriteCommands() {
	List cmds = []
	String dni = device.deviceNetworkId
	String mfr = intToHex(AQARA_MFR_CODE, 2)
	String ep1 = intToHex(EP_POWER, 1)

	Integer opMode = boolPref("decoupledMode", false) ? 0 : 1 // 0=decoupled, 1=control_relay
	[EP_POWER, EP_BRIGHT, EP_DIM].each { Integer ep ->
		cmds << wattrUint8Cmd(dni, intToHex(ep, 1), ATTR_OPERATION_MODE, opMode, mfr)
	}

	Integer minB = validateRange(settings.minBrightness, 1, 0, 99)
	Integer maxB = validateRange(settings.maxBrightness, 100, 1, 100)
	if (maxB <= minB) {
		logWarn "maxBrightness (${maxB}) must be greater than minBrightness (${minB}); clamping max"
		maxB = Math.min(100, minB + 1)
	}
	cmds << wattrUint8Cmd(dni, ep1, ATTR_MIN_BRIGHTNESS, minB, mfr)
	cmds << wattrUint8Cmd(dni, ep1, ATTR_MAX_BRIGHTNESS, maxB, mfr)

	Integer phase = (settings.dimmingMode?.toString() == "leadingEdge") ? 0 : 1
	cmds << wattrUint8Cmd(dni, ep1, ATTR_PHASE, phase, mfr)

	Integer powerOn = powerOnBehaviorValue(settings.powerOnState?.toString())
	cmds << wattrUint8Cmd(dni, ep1, ATTR_POWER_ON_BEHAVIOR, powerOn, mfr)

	logDebug "Preference writes: decoupled=${boolPref('decoupledMode', false)} min=${minB} max=${maxB} " +
		"phase=${phase} powerOn=${powerOn}"
	return cmds
}

private List refreshCommands() {
	String dni = device.deviceNetworkId
	String mfr = intToHex(AQARA_MFR_CODE, 2)
	String ep1 = intToHex(EP_POWER, 1)
	String mfrSuffix = "{${mfr}}"
	List cmds = []
	cmds << rattrCmd(dni, ep1, CLUSTER_ON_OFF, 0x0000, "{}")
	cmds << rattrCmd(dni, ep1, CLUSTER_LEVEL, 0x0000, "{}")
	cmds += meterReadCommands(dni)
	cmds << rattrCmd(dni, ep1, CLUSTER_AQARA, ATTR_XIAOMI_STRUCT, mfrSuffix)
	cmds << rattrCmd(dni, ep1, CLUSTER_AQARA, ATTR_OPERATION_MODE, mfrSuffix)
	cmds << rattrCmd(dni, ep1, CLUSTER_AQARA, ATTR_MIN_BRIGHTNESS, mfrSuffix)
	cmds << rattrCmd(dni, ep1, CLUSTER_AQARA, ATTR_MAX_BRIGHTNESS, mfrSuffix)
	cmds << rattrCmd(dni, ep1, CLUSTER_AQARA, ATTR_PHASE, mfrSuffix)
	cmds << rattrCmd(dni, ep1, CLUSTER_AQARA, ATTR_POWER_ON_BEHAVIOR, mfrSuffix)
	return cmds
}

/*
 *******************************************************************************
 * Health
 *******************************************************************************
 */

private void scheduleHealthCheck() {
	Integer interval = safeToInt(settings.healthCheckInterval, 60)
	switch (interval) {
		case 10: runEvery10Minutes("healthCheck"); break
		case 15: runEvery15Minutes("healthCheck"); break
		case 30: runEvery30Minutes("healthCheck"); break
		case 60: runEvery1Hour("healthCheck"); break
		case 180: runEvery3Hours("healthCheck"); break
		default: runEvery1Hour("healthCheck")
	}
}

private void emitCheckInterval() {
	Integer intervalMin = safeToInt(settings.healthCheckInterval, 60)
	Integer threshold = validateRange(settings.failureThreshold, 2, 1, 10)
	Integer seconds = intervalMin * 60 * threshold
	sendEvent(name: "checkInterval", value: seconds, displayed: false,
		data: [protocol: "zigbee", hubHardwareId: device.hub?.hardwareID])
}

/**
 * Probe-then-judge: if silent longer than one health interval, count a miss and probe.
 * Offline after failureThreshold consecutive misses (matches preference text).
 */
void healthCheck() {
	Long lastMs = state.lastSeenMs as Long
	Integer intervalMin = safeToInt(settings.healthCheckInterval, 60)
	Integer intervalSec = intervalMin * 60

	if (lastMs == null) {
		recordFailure("healthCheck", "no check-in yet")
		sendZigbeeCommands(refresh())
		return
	}

	Integer elapsed = ((now() - lastMs) / 1000).intValue()
	if (elapsed > intervalSec) {
		recordFailure("healthCheck", "silent for ${elapsed}s")
		sendZigbeeCommands(refresh())
	}
}

/**
 * @param functional true when a cluster that proves Zigbee control path answered
 *        (On/Off, Level, Multistate, Electrical, Aqara). Chatter-only frames update
 *        last-seen for diagnostics but do not clear the offline ladder.
 */
private void markSeen(boolean functional) {
	Long nowMs = now()
	state.lastSeenMs = nowMs
	if (nowMs - ((state.lastCheckinMs ?: 0L) as Long) >= CHECKIN_EVENT_SEC * 1000L) {
		state.lastCheckinMs = nowMs
		String timestamp = new Date().format("yyyy-MM-dd HH:mm")
		sendEvent(name: "lastCheckin", value: timestamp)
		logDebug "lastCheckin is ${timestamp}"
	}
	if (functional) {
		recordSuccess()
	}
}

private void recordSuccess() {
	if (safeToInt(state.commFailures, 0) > 0) {
		logInfo "Device is answering again"
		updateAttr("diagnostic", "Responding normally")
	}
	state.commFailures = 0
	updateAttr("healthStatus", "online")
}

private void recordFailure(String what, String reason) {
	Integer failures = safeToInt(state.commFailures, 0) + 1
	state.commFailures = failures
	Integer threshold = validateRange(settings.failureThreshold, 2, 1, 10)

	if (failures >= threshold) {
		if (device.currentValue("healthStatus")?.toString() != "offline") {
			logWarn "Device marked offline after ${failures} unanswered attempts (last: ${what} — ${reason})"
			updateAttr("healthStatus", "offline")
			updateAttr("diagnostic", "Offline: ${what} — ${reason}")
		} else {
			logDebug "${what} unanswered (${reason}) — still offline after ${failures}"
		}
	} else {
		logWarn "${what} unanswered (${reason}) — ${failures} of ${threshold}"
	}
}

void warnIfNoZigbeeResponse() {
	if (state.sawZigbeeCluster) return
	if (!state.awaitingZigbeeResponse) return
	String msg = "No Zigbee response on On/Off or Level — device may still be in Thread mode. " +
		"Switch to Zigbee with the Aqara Home app (Bluetooth; purple pairing ring), then re-pair."
	logWarn msg
	updateAttr("diagnostic", msg)
}

/** Read power once the light has settled, then judge whether metering works at all. */
void readMetering() {
	sendZigbeeCommands(delayBetween(meterReadCommands(device.deviceNetworkId), 400))
	runIn(METER_JUDGE_SEC, "judgeMetering")
}

/**
 * Without a neutral wire the dimmer still answers, but with zeros. Zero is only
 * suspicious while the light is on and no energy has ever been counted.
 */
void judgeMetering() {
	if (device.currentValue("switch")?.toString() != "on") return
	BigDecimal power = (device.currentValue("power") ?: 0) as BigDecimal
	BigDecimal energy = (device.currentValue("energy") ?: 0) as BigDecimal
	boolean hinted = device.currentValue("diagnostic")?.toString() == NO_METERING
	if (power == 0 && energy == 0) {
		if (state.sawZigbeeCluster) updateAttr("diagnostic", NO_METERING)
	} else if (hinted) {
		updateAttr("diagnostic", "Responding normally")
	}
}

void logsOff() {
	logInfo "Debug logging disabled"
	device.updateSetting("logEnable", [value: "false", type: "bool"])
}

/*
 *******************************************************************************
 * Utilities
 *******************************************************************************
 */

private void sendZigbeeCommands(List cmds) {
	if (!cmds) return
	hubitat.device.HubMultiAction multiAction = new hubitat.device.HubMultiAction(cmds, hubitat.device.Protocol.ZIGBEE)
	sendHubCommand(multiAction)
}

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

private Integer resolveOnLevel() {
	Integer current = safeToInt(device.currentValue("level"), 0)
	if (current > 0) return current
	return validateRange(settings.defaultLevel, 100, 1, UI_LEVEL_MAX)
}

/**
 * Transition duration in tenths of a second.
 * Preference default is capped at 10 s (preference range). An explicit caller
 * duration is allowed up to the ZCL uint16 maximum and is not silently clamped to 10.
 */
private Integer transitionTenths(def duration) {
	BigDecimal seconds
	if (duration != null) {
		seconds = duration as BigDecimal
		if (seconds < 0) seconds = 0G
		Integer tenths = Math.round(seconds * 10).intValue()
		return Math.min(TRANSITION_TENTHS_MAX, tenths)
	}
	seconds = (settings.transitionTime != null) ? (settings.transitionTime as BigDecimal) : 1.5G
	if (seconds < 0) seconds = 0G
	if (seconds > 10) seconds = 10G
	return Math.round(seconds * 10).intValue()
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

private Integer validateRange(def value, Integer defaultValue, Integer min, Integer max) {
	Integer n = safeToInt(value, defaultValue)
	if (n < min) return min
	if (n > max) return max
	return n
}

private Integer safeToInt(def value, Integer defaultValue = 0) {
	try {
		if (value == null) return defaultValue
		return value as Integer
	} catch (Exception ignored) {
		return defaultValue
	}
}

/** Width-aware hex without Hubitat HexUtils so codec tests can exercise it off-hub. */
private String intToHex(Integer value, Integer width) {
	int v = (value == null) ? 0 : (value as int)
	String hex = Integer.toHexString(v).toUpperCase()
	int target = Math.max(1, width as int) * 2
	if (hex.length() > target) {
		hex = hex.substring(hex.length() - target)
	}
	while (hex.length() < target) {
		hex = "0" + hex
	}
	return hex
}

String hexToAscii(String hex) {
	if (!hex) return ""
	StringBuilder sb = new StringBuilder()
	for (int i = 0; i + 1 < hex.length(); i += 2) {
		int charCode = Integer.parseInt(hex.substring(i, i + 2), 16)
		if (charCode > 0) sb.append((char) charCode)
	}
	return sb.toString()
}

private String driverLabel() {
	return "Aqara Dimmer Switch H2 (Zigbee) ${version()}"
}

private void logDebug(String msg) {
	if (boolPref("logEnable", false)) log.debug "${device.displayName}: ${msg}"
}

private void logInfo(String msg) {
	if (settings.txtEnable != false) log.info "${device.displayName}: ${msg}"
}

private void logWarn(String msg) {
	log.warn "${device.displayName}: ${msg}"
}

private void logError(String msg) {
	log.error "${device.displayName}: ${msg}"
}
