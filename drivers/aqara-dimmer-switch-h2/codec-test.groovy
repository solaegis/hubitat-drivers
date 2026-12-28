/**
 *  Codec tests for the Aqara Dimmer Switch H2 (Zigbee) driver.
 *
 *  Level mapping, Xiaomi 0x00F7 struct parsing, button/action maps, UINT8 payloads,
 *  and Zigbee frame builders are pure enough to exercise off-hub. These tests pull
 *  methods and constants from the driver source so they cannot drift from shipped code.
 *
 *  Run (from this directory):
 *    groovy codec-test.groovy aqara-dimmer-switch-h2.groovy
 *  Or from the repo root:
 *    groovy drivers/aqara-dimmer-switch-h2/codec-test.groovy \
 *         drivers/aqara-dimmer-switch-h2/aqara-dimmer-switch-h2.groovy
 *
 *  Requires Groovy on the path. Nothing here talks to a hub or to the dimmer.
 */

String src = new File(args[0]).text

def parseIntConst = { String name ->
	def m = src =~ /(?m)^\s*(?:@Field\s+)?static\s+final\s+Integer\s+${name}\s*=\s*(0x[0-9A-Fa-f]+|\d+)/
	if (!m.find()) { throw new IllegalStateException("constant not found: ${name}") }
	String raw = m.group(1)
	return raw.startsWith("0x") || raw.startsWith("0X") ? Integer.parseInt(raw.substring(2), 16) : (raw as Integer)
}

Integer UI_LEVEL_MAX = parseIntConst("UI_LEVEL_MAX")
Integer WIRE_LEVEL_MAX = parseIntConst("WIRE_LEVEL_MAX")
Integer EP_POWER = parseIntConst("EP_POWER")
Integer EP_BRIGHT = parseIntConst("EP_BRIGHT")
Integer EP_DIM = parseIntConst("EP_DIM")
Integer CLUSTER_ON_OFF = parseIntConst("CLUSTER_ON_OFF")
Integer CLUSTER_LEVEL = parseIntConst("CLUSTER_LEVEL")
Integer CLUSTER_AQARA = parseIntConst("CLUSTER_AQARA")
Integer ATTR_MIN_BRIGHTNESS = parseIntConst("ATTR_MIN_BRIGHTNESS")
Integer AQARA_MFR_CODE = parseIntConst("AQARA_MFR_CODE")
Integer TRANSITION_TENTHS_MAX = parseIntConst("TRANSITION_TENTHS_MAX")

def mapMatch = src =~ /(?ms)@Field\s+static\s+final\s+Map\s+XIAOMI_TAGS\s*=\s*\[(.*?)\]/
if (!mapMatch.find()) { throw new IllegalStateException("XIAOMI_TAGS not found") }
String xiaomiTagsBody = mapMatch.group(1)

List<String> wanted = [
	"uiLevelToWire", "wireLevelToUi", "parseXiaomiStruct", "hexStringToBytes",
	"buildUint8Payload", "multistateActionName", "endpointToButton",
	"powerOnBehaviorValue", "powerOnBehaviorName", "validateRange", "safeToInt", "intToHex",
	"boolPref", "transitionTenths",
	"onOffCmd", "moveToLevelCmd", "levelMoveCmd", "levelStopCmd",
	"zdoBindCmd", "wattrUint8Cmd", "rattrCmd", "meterReportingCmd", "meterReadCommands",
	"hexToFloat", "basicText", "emitPower", "parseElectricalMeasurement", "parseAnalogInput",
	"applyXiaomiStruct", "emitTemperature", "parseOnOffCluster", "markSeen", "readMetering", "judgeMetering",
]

StringBuilder methods = new StringBuilder()
wanted.each { name ->
	def m = src =~ /(?m)^(?:private\s+\S+|void)\s+${name}\s*\([^)]*\)\s*\{/
	if (!m.find()) { throw new IllegalStateException("method not found: ${name}") }
	int start = m.start()
	int i = src.indexOf('{', start); int depth = 0; int end = -1
	for (int j = i; j < src.length(); j++) {
		if (src[j] == '{') depth++
		else if (src[j] == '}') { depth--; if (depth == 0) { end = j; break } }
	}
	methods.append(src.substring(start, end + 1).replaceFirst(/private\s+/, '')).append("\n\n")
}

String harness = """
class Codec {
	static final Integer UI_LEVEL_MAX = ${UI_LEVEL_MAX}
	static final Integer WIRE_LEVEL_MAX = ${WIRE_LEVEL_MAX}
	static final Integer EP_POWER = ${EP_POWER}
	static final Integer EP_BRIGHT = ${EP_BRIGHT}
	static final Integer EP_DIM = ${EP_DIM}
	static final Integer CLUSTER_ON_OFF = ${CLUSTER_ON_OFF}
	static final Integer CLUSTER_LEVEL = ${CLUSTER_LEVEL}
	static final Integer CLUSTER_AQARA = ${CLUSTER_AQARA}
	static final Integer ATTR_MIN_BRIGHTNESS = ${ATTR_MIN_BRIGHTNESS}
	static final Integer AQARA_MFR_CODE = ${AQARA_MFR_CODE}
	static final Integer TRANSITION_TENTHS_MAX = ${TRANSITION_TENTHS_MAX}
	static final Map XIAOMI_TAGS = [${xiaomiTagsBody}]
	static final Integer CLUSTER_ANALOG_INPUT = ${parseIntConst("CLUSTER_ANALOG_INPUT")}
	static final Integer CLUSTER_ELECTRICAL = ${parseIntConst("CLUSTER_ELECTRICAL")}
	static final Integer EP_METER = ${parseIntConst("EP_METER")}
	static final Integer METER_READ_SEC = ${parseIntConst("METER_READ_SEC")}
	static final Integer METER_JUDGE_SEC = ${parseIntConst("METER_JUDGE_SEC")}
	static final Integer CHECKIN_EVENT_SEC = ${parseIntConst("CHECKIN_EVENT_SEC")}
	static final Integer POWER_SANE_MAX_W = ${parseIntConst("POWER_SANE_MAX_W")}
	static final BigDecimal AC_POWER_DIVISOR = 10.0
	static final String NO_METERING = "no metering"
	Map settings = [:]
	Map state = [:]
	Map attrs = [:]
	Map location = [temperatureScale: "F"]
	List scheduled = []
	List sent = []
	int checkins = 0
	long clock = 1000000000L
	def getDevice() { [deviceNetworkId: "ABCD", currentValue: { String n -> attrs[n] }] }
	long now() { clock }
	void updateAttr(String n, def v, String unit = null) { attrs[n] = v }
	void sendEvent(Map e) { attrs[e.name] = e.value; if (e.name == "lastCheckin") checkins++ }
	void runIn(def secs, String handler) { scheduled << handler }
	List delayBetween(List cmds, int ms) { cmds }
	void sendZigbeeCommands(List cmds) { sent += cmds }
	void recordSuccess() { }
	String hexToAscii(String hex) { new String(hex.decodeHex() as byte[], "US-ASCII") }

	void logDebug(def msg) { }

${methods.toString()}
}
return Codec
"""

Class codecClass = new GroovyShell().evaluate(harness)

def run = { Map prefs, Closure body ->
	def c = codecClass.newInstance()
	c.settings = prefs
	body(c)
}

int failures = 0
def assertEq = { def expected, def actual, String label ->
	if (expected != actual) {
		println "FAIL ${label}: expected ${expected}, got ${actual}"
		failures++
	} else {
		println "ok   ${label}"
	}
}

def c = codecClass.newInstance()

// Level map boundaries
assertEq(0, c.uiLevelToWire(0), "uiLevelToWire(0)")
assertEq(0, c.wireLevelToUi(0), "wireLevelToUi(0)")
assertEq(WIRE_LEVEL_MAX, c.uiLevelToWire(100), "uiLevelToWire(100)")
assertEq(UI_LEVEL_MAX, c.wireLevelToUi(254), "wireLevelToUi(254)")
assertEq(true, c.uiLevelToWire(1) >= 1, "uiLevelToWire(1) >= 1")
assertEq(true, c.uiLevelToWire(50) > 0 && c.uiLevelToWire(50) < 254, "uiLevelToWire(50) mid-range")
assertEq(UI_LEVEL_MAX, c.wireLevelToUi(255), "wireLevelToUi clamps above max")

// Exact round-trip for every UI level (254/100 codec)
(0..UI_LEVEL_MAX).each { Integer ui ->
	Integer wire = c.uiLevelToWire(ui)
	Integer back = c.wireLevelToUi(wire)
	if (back != ui) {
		println "FAIL round-trip ui=${ui} wire=${wire} back=${back}"
		failures++
	}
}
println "ok   round-trip 0..${UI_LEVEL_MAX} exact"

// intToHex must stay hex (not paste decimal above 15)
assertEq("0A", c.intToHex(10, 1), "intToHex(10,1)")
assertEq("10", c.intToHex(16, 1), "intToHex(16,1)")
assertEq("64", c.intToHex(100, 1), "intToHex(100,1)")
assertEq("00FE", c.intToHex(254, 2), "intToHex(254,2)")

assertEq("01", c.buildUint8Payload(1), "buildUint8Payload(1)")
assertEq("63", c.buildUint8Payload(99), "buildUint8Payload(99)")
assertEq("FF", c.buildUint8Payload(255), "buildUint8Payload(255)")
assertEq("00", c.buildUint8Payload(-1), "buildUint8Payload clamps low")
assertEq("FF", c.buildUint8Payload(300), "buildUint8Payload clamps high")

// Buttons / multistate — Z2M lumiAction: hold=0, single=1, double=2, release=255
assertEq(1, c.endpointToButton("01"), "endpoint 01 → button 1")
assertEq(2, c.endpointToButton("02"), "endpoint 02 → button 2")
assertEq(3, c.endpointToButton("03"), "endpoint 03 → button 3")
assertEq(1, c.endpointToButton("1"), "endpoint 1 → button 1")
assertEq("held", c.multistateActionName(0), "action 0 held")
assertEq("pushed", c.multistateActionName(1), "action 1 pushed")
assertEq("doubleTapped", c.multistateActionName(2), "action 2 doubleTapped")
assertEq("released", c.multistateActionName(255), "action 255 released")
assertEq("pushed", c.multistateActionName(3), "action 3 (triple) falls through to pushed")

assertEq(0, c.powerOnBehaviorValue("on"), "powerOn on")
assertEq(1, c.powerOnBehaviorValue("previous"), "powerOn previous")
assertEq(2, c.powerOnBehaviorValue("off"), "powerOn off")
assertEq(1, c.powerOnBehaviorValue(null), "powerOn default")
assertEq("on", c.powerOnBehaviorName(0), "powerOnName 0")
assertEq("previous", c.powerOnBehaviorName(1), "powerOnName 1")
assertEq("off", c.powerOnBehaviorName(2), "powerOnName 2")

// boolPref: string "false" must read as false
run([decoupledMode: "false"]) { cx ->
	assertEq(false, cx.boolPref("decoupledMode", true), "boolPref string false")
}
run([decoupledMode: "true"]) { cx ->
	assertEq(true, cx.boolPref("decoupledMode", false), "boolPref string true")
}
run([decoupledMode: false]) { cx ->
	assertEq(false, cx.boolPref("decoupledMode", true), "boolPref boolean false")
}
run([:]) { cx ->
	assertEq(false, cx.boolPref("decoupledMode", false), "boolPref default")
}

// transitionTenths: preference capped at 10s; explicit duration not capped to 10
run([transitionTime: 1.5]) { cx ->
	assertEq(15, cx.transitionTenths(null), "transitionTenths default 1.5s")
}
run([transitionTime: 99]) { cx ->
	assertEq(100, cx.transitionTenths(null), "transitionTenths pref clamps to 10s")
}
run([transitionTime: 1.5]) { cx ->
	assertEq(300, cx.transitionTenths(30), "transitionTenths explicit 30s not clamped to 10")
	assertEq(0, cx.transitionTenths(-1), "transitionTenths negative → 0")
	assertEq(TRANSITION_TENTHS_MAX, cx.transitionTenths(100000), "transitionTenths caps at ZCL max")
}

// Frame builders
String dni = "ABCD"
assertEq("he cmd 0xABCD 0x01 0x0006 0x00 {}", c.onOffCmd(dni, false), "onOffCmd off")
assertEq("he cmd 0xABCD 0x01 0x0006 0x01 {}", c.onOffCmd(dni, true), "onOffCmd on")
assertEq("he cmd 0xABCD 0x01 0x0008 0x04 {FE 0F00}", c.moveToLevelCmd(dni, 254, 15), "moveToLevel 254 / 1.5s")
assertEq("he cmd 0xABCD 0x01 0x0008 0x04 {01 0001}", c.moveToLevelCmd(dni, 1, 256), "moveToLevel tenths > 255")
assertEq("he cmd 0xABCD 0x01 0x0008 0x01 {00 32}", c.levelMoveCmd(dni, true), "levelMove up")
assertEq("he cmd 0xABCD 0x01 0x0008 0x01 {01 32}", c.levelMoveCmd(dni, false), "levelMove down")
assertEq("he cmd 0xABCD 0x01 0x0008 0x03 {}", c.levelStopCmd(dni), "levelStop")
assertEq("zdo bind 0xABCD 0x01 0x01 0x0006 {0011223344556677} {}",
	c.zdoBindCmd(dni, "01", CLUSTER_ON_OFF, "0011223344556677"), "zdoBind onOff")
String mfr = c.intToHex(AQARA_MFR_CODE, 2)
assertEq("he wattr 0xABCD 0x01 0xFCC0 0x0515 0x20 {01} {${mfr}}",
	c.wattrUint8Cmd(dni, "01", ATTR_MIN_BRIGHTNESS, 1, mfr), "wattrUint8 min brightness")
assertEq("he rattr 0xABCD 0x01 0x0006 0x0000 {}",
	c.rattrCmd(dni, "01", CLUSTER_ON_OFF, 0x0000, "{}"), "rattr onOff")

// Xiaomi struct: temp uint8 tag 0x03 type 0x20 value 28; power float tag 0x95 type 0x39
float powerF = 12.5f
int bits = Float.floatToIntBits(powerF)
String floatHex = String.format("%02X%02X%02X%02X",
	bits & 0xFF, (bits >> 8) & 0xFF, (bits >> 16) & 0xFF, (bits >> 24) & 0xFF)
String structHex = "03201C98" + "39" + floatHex
Map decoded = c.parseXiaomiStruct(structHex)
assertEq(28, decoded.deviceTemperature, "xiaomi temp tag")
assertEq(true, Math.abs((decoded.power as float) - 12.5f) < 0.01f, "xiaomi power float")

// Boolean type 0x10 tag 0x64 (onOff)
Map boolDecoded = c.parseXiaomiStruct("641001")
assertEq(true, boolDecoded.onOff == true, "xiaomi bool onOff true")

// Uint16 type 0x21 — skip unknown tag, then brightness as uint8
// Int8 type 0x28 with signed negative (temp-like): tag 0x03 type 0x28 value 0xF6 = -10
Map int8Decoded = c.parseXiaomiStruct("0328F6")
assertEq(-10, int8Decoded.deviceTemperature, "xiaomi int8 signed")

// Uint16 LE type 0x21: invent a non-mapped tag then continue — use brightness as uint16 would be wrong;
// instead verify uint16 path via a fabricated unknown tag that we just skip into result only if mapped.
// Tag 0x96 voltage as uint16 LE value 1200 (0x04B0) → 0xB0 0x04
Map u16 = c.parseXiaomiStruct("9621B004")
assertEq(1200, u16.voltage, "xiaomi uint16 voltage")

// Int16 LE type 0x29: tag 0x03 value -5 → 0xFB 0xFF
Map i16 = c.parseXiaomiStruct("0329FBFF")
assertEq(-5, i16.deviceTemperature, "xiaomi int16 signed")

// Unknown type aborts with partial map (temp already parsed)
Map partial = c.parseXiaomiStruct("03201C99FF00")
assertEq(28, partial.deviceTemperature, "xiaomi unknown type keeps prior tags")
assertEq(true, !partial.containsKey("power"), "xiaomi unknown type stops before later tags")

// Truncated payload
Map trunc = c.parseXiaomiStruct("0320")
assertEq([:], trunc, "xiaomi truncated uint8")

// Empty / null safe
assertEq([:], c.parseXiaomiStruct(null), "null struct")
assertEq([:], c.parseXiaomiStruct(""), "empty struct")

// Metering, replaying the frame this dimmer sent on 2026-12-28 with the light off
String liveStruct = "0328170521010009210000" + "0A2100000C200A0D23161100001123010000006420006520FE" +
	"9539000000009B20019C41080000000000000000"
run([:]) { cx ->
	Map live = cx.parseXiaomiStruct(liveStruct)
	assertEq([23, 0, 254, 0.0f], [live.deviceTemperature, live.onOff, live.brightness, live.energy], "live struct decodes")
	assertEq(false, live.containsKey("power"), "live struct carries no power")
	cx.attrs = [switch: "on", level: 40]
	cx.applyXiaomiStruct(live)
	assertEq(true, cx.attrs.energy == 0 && !cx.attrs.containsKey("power"), "0x95 lands in energy, not power")
	assertEq(["on", 40, 73], [cx.attrs.switch, cx.attrs.level, cx.attrs.temperature], "struct cannot turn a lit light off")
	cx.applyXiaomiStruct([energy: 1.234f, voltage: 12034, current: 150])
	assertEq([1.234, 120.3, 0.150], [cx.attrs.energy, cx.attrs.voltage, cx.attrs.amperage], "energy kWh, centivolts, mA")

	// Values another WS-K05E reported: activePower 144 with divisor 10, analog input 17.7385
	cx.parseElectricalMeasurement([attrId: "050B", value: "0090"])
	assertEq(14.4, cx.attrs.power, "active power is tenths of a watt")
	String w = Integer.toHexString(Float.floatToIntBits(17.73854637145996f))
	cx.parseAnalogInput([attrId: "0055", value: w, endpoint: "01"])
	assertEq(14.4, cx.attrs.power, "analog input on another endpoint ignored")
	cx.parseAnalogInput([attrId: "0055", value: "7F7FFFFF", endpoint: "15"])
	cx.parseAnalogInput([attrId: "0055", value: "7FC00000", endpoint: "15"])
	assertEq([14.4, null], [cx.attrs.power, cx.state.meterEndpointSeen], "implausible power ignored")
	cx.parseAnalogInput([attrId: "0055", value: w, endpoint: "15"])
	assertEq(17.7, cx.attrs.power, "analog input float watts")
	cx.parseElectricalMeasurement([attrId: "050B", value: "0090"])
	assertEq(17.7, cx.attrs.power, "coarser reading no longer overrides endpoint 21")
}
run([:]) { cx ->
	cx.state.sawZigbeeCluster = true
	cx.attrs = [switch: "off", power: 0.0, energy: 0.0, diagnostic: "Responding normally"]
	cx.judgeMetering()
	assertEq("Responding normally", cx.attrs.diagnostic, "zero power with the light off is normal")
	cx.parseOnOffCluster([attrId: "0000", value: "01"])
	assertEq(["readMetering"], cx.scheduled, "switching on schedules a power read")
	cx.parseOnOffCluster([attrId: "0000", value: "01"])
	assertEq(1, cx.scheduled.size(), "a repeated report does not")
	cx.readMetering()
	assertEq(["he rattr 0xABCD 0x15 0x000C 0x0055 {}", "he rattr 0xABCD 0x01 0x0B04 0x050B {}"], cx.sent, "power reads")
	cx.judgeMetering()
	assertEq("no metering", cx.attrs.diagnostic, "zeros with the light on flag the neutral wire")
	cx.attrs.power = 12.0
	cx.judgeMetering()
	assertEq("Responding normally", cx.attrs.diagnostic, "hint clears once power is measured")
}
run([:]) { cx ->
	(1..10).each { cx.markSeen(true); cx.clock += 60000 }
	assertEq(2, cx.checkins, "ten minutes of traffic gives two lastCheckin events")
}
assertEq(false, src.contains("onOffConfig") || src.contains("levelConfig"), "no on/off or level reporting setup")
assertEq("he cr 0xABCD 0x15 0x000C 0x0055 0x39 10 600 {0000803F} {}", c.meterReportingCmd(dni), "power reporting")
assertEq(["Aqara", "Aqara", "lumi.switch.agl007"],
	[c.basicText("Aqara"), c.basicText("4171617261"), c.basicText("lumi.switch.agl007")], "basic text")

// version() matches packageManifest when both are available
def verMatch = src =~ /(?m)String version\(\)\s*\{\s*return\s+"([^"]+)"/
if (verMatch.find()) {
	File driverFile = new File(args[0])
	File parentDir = driverFile.absoluteFile.parentFile
	File manifest = new File(parentDir, "packageManifest.json")
	if (manifest.exists()) {
		def manVer = (manifest.text =~ /"version"\s*:\s*"([^"]+)"/)
		if (manVer.find()) {
			assertEq(manVer.group(1), verMatch.group(1), "version() == packageManifest version")
		}
	}
}

if (failures > 0) {
	println "\n${failures} failure(s)"
	System.exit(1)
}
println "\nAll codec tests passed."
