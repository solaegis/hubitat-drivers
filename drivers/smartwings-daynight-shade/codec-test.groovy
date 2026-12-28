/**
 *  Codec tests for the SmartWings Day/Night Cellular Shade driver.
 *
 *  The position codec and the Window Covering frame builder are the two parts of this
 *  driver that cannot be exercised cheaply on a hub: getting them wrong moves a rail to
 *  the wrong place, or silently sends decimal digits into a hexadecimal field. Both are
 *  pure functions, so they can be tested off-hub.
 *
 *  These tests read the methods and constants out of the driver source rather than
 *  restating them, so the test cannot drift from the shipped code.
 *
 *  Run (from this directory):
 *    groovy codec-test.groovy smartwings-daynight-shade.groovy
 *  Or from the repo root:
 *    groovy drivers/smartwings-daynight-shade/codec-test.groovy \
 *         drivers/smartwings-daynight-shade/smartwings-daynight-shade.groovy
 *
 *  Requires Groovy on the path. Nothing here talks to a hub or to the shade.
 */

String src = new File(args[0]).text

def parseIntConst = { String name ->
    def m = src =~ /(?m)^\s*(?:@Field\s+)?static\s+final\s+Integer\s+${name}\s*=\s*(\d+)/
    if (!m.find()) { throw new IllegalStateException("constant not found: ${name}") }
    return m.group(1) as Integer
}

Integer EP_TOP = parseIntConst("EP_TOP")
Integer EP_BOTTOM = parseIntConst("EP_BOTTOM")
Integer DEVICE_MAX = parseIntConst("DEVICE_MAX")
Integer UI_MAX = parseIntConst("UI_MAX")
Integer LIMITS_CONFIRM_SEC = parseIntConst("LIMITS_CONFIRM_SEC")
Integer TRAVEL_WINDOW_SEC = parseIntConst("TRAVEL_WINDOW_SEC")
Integer WC_POSITION_PARAM = parseIntConst("WC_POSITION_PARAM")
def durationMatch = src =~ /(?m)WC_DURATION_UNKNOWN\s*=\s*0x([0-9A-Fa-f]+)/
if (!durationMatch.find()) { throw new IllegalStateException("constant not found: WC_DURATION_UNKNOWN") }
Integer WC_DURATION_UNKNOWN = Integer.parseInt(durationMatch.group(1), 16)

List<String> wanted = ["uiToRaw","rawToUi","uiToHeight","heightToUi","heightToRaw","rawToHeight",
                       "wireEp","invertPositionEnabled","rawPositionMode",
                       "uiToShadeState","aggregateParentPosition","buildWindowView",
                       "validateRange","safeToInt","boolPref",
                       "railLabel","limitsLookMissing","limitsProven","limitsMissingText","clearLimitsMissing",
                       "noteTravel","travelTarget","travelShadeState","limitsMissing","handleWindowCovering","handleRailReport","refreshParentAggregate","railHeight","railUiToHeight",
                       "openAmountToShadeState","correctedRailLabel","windowViewPreferenceHtml","safeToLong",
                       "wcDurationByte","windowCoveringSetCmd","windowCoveringStartLevelChangeCmd"]

StringBuilder methods = new StringBuilder()
wanted.each { name ->
    def m = src =~ /(?m)^\s*private\s+\S+\s+${name}\s*\([^)]*\)\s*\{/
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
    static final Integer EP_TOP = ${EP_TOP}
    static final Integer EP_BOTTOM = ${EP_BOTTOM}
    static final Integer DEVICE_MAX = ${DEVICE_MAX}
    static final Integer UI_MAX = ${UI_MAX}
    static final Integer WC_POSITION_PARAM = ${WC_POSITION_PARAM}
    static final Integer TRAVEL_WINDOW_SEC = ${TRAVEL_WINDOW_SEC}
    static final Integer LIMITS_CONFIRM_SEC = ${LIMITS_CONFIRM_SEC}
    static final Integer WC_DURATION_UNKNOWN = ${WC_DURATION_UNKNOWN}
    Map settings = [:]
    Map state = [:]
    Map attrs = [:]
    Map getDevice() { return [currentValue: { String n -> attrs[n] }] }
    void updateAttr(String n, def v) { attrs[n] = v }
    void logInfo(def msg) { }
    void logDebug(def msg) { }
    List warnings = []
    void logWarn(def msg) { warnings << msg.toString() }

    // Hub stand-ins: a settable clock, a job list, and children that never show a new
    // value, which is the worst case of the asynchronous event read-back.
    long clock = 1000000L
    Long now() { return clock }
    Map jobs = [:]
    void runIn(Integer sec, String handler) { jobs[handler] = sec }
    void recordSuccess() { }
    Map rail = [1: [:], 2: [:]]
    def getChildByEndPoint(Integer ep) { return null }
    void sendPositionEvent(Integer ep, Integer v) { if (ep > 0) rail[ep].position = v else attrs.position = v }
    void sendShadeEvent(Integer ep, String v) { if (ep > 0) rail[ep].shade = v else attrs.windowShade = v }
    void updateAttr(String n, def v, String unit) { attrs[n] = v }
    void updateWindowView(Integer b, Integer t) { attrs.view = [b, t] }
    String fmtDesc(String str) { return str }

    // Stubs so the extracted frame builders return the inner hex without Z-Wave wrapping.
    String motorRawCmd(String inner, Integer ep) { return inner }
    void logTrace(def msg) { }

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
def check = { String what, def got, def want ->
    if (got != want) { println "  FAIL ${what}: got ${got}, want ${want}"; failures++ }
    else println "  ok   ${what} = ${got}"
}

/** Parent UI from rail UI values — same composition refreshParentAggregate uses. */
def parentUiFromRails = { def c, Integer bottomUi, Integer topUi ->
    c.heightToUi(c.aggregateParentPosition(c.uiToHeight(bottomUi), c.uiToHeight(topUi)))
}

println "Height-above-sill codec (no invert)"
run([swapRailEndpoints: false, invertPosition: false, rawPositionReporting: false]) { c ->
    check("uiToRaw top 0",      c.uiToRaw(1, 0),   0)
    check("uiToRaw top 50",     c.uiToRaw(1, 50),  50)
    check("uiToRaw top 100",    c.uiToRaw(1, 100), 99)
    check("uiToRaw bottom 100", c.uiToRaw(2, 100), 99)
    check("rawToUi top 0",      c.rawToUi(1, 0),   0)
    check("rawToUi top 99",     c.rawToUi(1, 99),  100)
    check("rawToUi bottom 40",  c.rawToUi(2, 40),  40)
    check("uiToRaw null",       c.uiToRaw(1, null), 0)
    check("wireEp identity",    c.wireEp(1), 1)
    check("wireEp identity 2",  c.wireEp(2), 2)
}

println "User inversion on (0 open, 100 closed)"
run([swapRailEndpoints: false, invertPosition: true, rawPositionReporting: false]) { c ->
    check("uiToRaw top 0",   c.uiToRaw(1, 0),  99)
    check("uiToRaw top 100", c.uiToRaw(1, 100), 0)
    check("rawToUi top 99",  c.rawToUi(1, 99), 0)
    check("rawToUi bottom 0", c.rawToUi(2, 0), 100)
    check("shade open at UI 0", c.uiToShadeState(0), "open")
    check("shade closed at UI 100", c.uiToShadeState(100), "closed")
}

println "Calibration mode passes raw through untouched"
run([swapRailEndpoints: false, invertPosition: true, rawPositionReporting: true]) { c ->
    check("uiToRaw top 40", c.uiToRaw(1, 40), 40)
    check("rawToUi top 40", c.rawToUi(1, 40), 40)
    check("rawToUi top 99", c.rawToUi(1, 99), 99)
}

println "swapRailEndpoints remaps physical endpoints"
run([swapRailEndpoints: true, invertPosition: false, rawPositionReporting: false]) { c ->
    check("wireEp top->2",    c.wireEp(1), 2)
    check("wireEp bottom->1", c.wireEp(2), 1)
}

println "A preference stored as the string 'false' must read as false"
run([swapRailEndpoints: "false", invertPosition: "false", rawPositionReporting: "false"]) { c ->
    check("wireEp no swap", c.wireEp(1), 1)
    check("uiToRaw top 100", c.uiToRaw(1, 100), 99)
}

println "Parent aggregation: uncovered = (100 - topHeight) + bottomHeight"
run([swapRailEndpoints: false, invertPosition: false, rawPositionReporting: false]) { c ->
    check("both at header",          c.aggregateParentPosition(100, 100), 100)
    check("full span shade",         c.aggregateParentPosition(0, 100),   0)
    check("both at sill",            c.aggregateParentPosition(0, 0),     100)
    check("IMG_6699 Bottom76 Top40", c.aggregateParentPosition(40, 76),   64)
    check("IMG_6700 Bottom80 Top20", c.aggregateParentPosition(20, 80),   40)
    check("open top Bottom70 Top0",  c.aggregateParentPosition(0, 70),    30)
    check("shade state open",        c.uiToShadeState(100), "open")
    check("shade state closed",      c.uiToShadeState(0),   "closed")
    check("shade state partial",     c.uiToShadeState(1),   "partially open")
}

println "Parent aggregation under invertPosition (rail UI is flipped; parent must not pin to 100)"
run([swapRailEndpoints: false, invertPosition: true, rawPositionReporting: false]) { c ->
    // Physical closed: bottom sill / top header → rail UI 100 / 0 → parent UI 100 (closed)
    check("invert full cover", parentUiFromRails(c, 100, 0), 100)
    // Physical open: both at header → rail UI 0 / 0 → parent UI 0 (open)
    check("invert clear pane", parentUiFromRails(c, 0, 0), 0)
    // Physical floating bottomH=40 topH=76 → rail UI 60 / 24 → uncovered 64 → parent UI 36
    check("invert floating 64 uncovered", parentUiFromRails(c, 60, 24), 36)
    // Parent open target 0 must map to uncovered height 100 for motor commands
    check("invert open → height 100", c.uiToHeight(0), 100)
    check("invert close → height 0", c.uiToHeight(100), 0)
    check("park top at header raw", c.heightToRaw(UI_MAX), 99)
}

println "windowView diagram: fabric between rail heights"
run([swapRailEndpoints: false, invertPosition: false, rawPositionReporting: false]) { c ->
    String openTop = c.buildWindowView(0, 70)
    check("open-top caption", openTop.contains("Top 30% · Shade 70% · Bottom 0%"), true)
    check("open-top uncovered", openTop.contains("Bottom 0 · Top 70 · Uncovered 30%"), true)
    check("open-top has svg", openTop.contains("<svg"), true)
    check("open-top fabric", openTop.contains("fill=\"#2c3e50\""), true)

    String mid = c.buildWindowView(40, 76)
    check("mid caption", mid.contains("Top 24% · Shade 36% · Bottom 40%"), true)
    check("mid uncovered 64", mid.contains("Uncovered 64%"), true)

    String sym = c.buildWindowView(20, 80)
    check("sym caption", sym.contains("Top 20% · Shade 60% · Bottom 20%"), true)
    check("sym uncovered 40", sym.contains("Uncovered 40%"), true)

    String open = c.buildWindowView(100, 100)
    check("clear caption", open.contains("Top 0% · Shade 0% · Bottom 100%"), true)
    check("clear fabric absent", !(open =~ /<rect x="4"[^>]*fill="#2c3e50"/), true)

    String closed = c.buildWindowView(0, 100)
    check("closed caption", closed.contains("Top 0% · Shade 100% · Bottom 0%"), true)
    check("closed fabric", closed.contains("fill=\"#2c3e50\""), true)
}

println "Window Covering frame encoding via driver builders"
run([wcDuration: "0xFF"]) { c ->
    // 6A 05 | parameterCount=1 | parameterId=0x0D | value | duration
    [[0,"6A05010D00FF"],[1,"6A05010D01FF"],[15,"6A05010D0FFF"],[16,"6A05010D10FF"],
     [50,"6A05010D32FF"],[98,"6A05010D62FF"],[99,"6A05010D63FF"]].each { pair ->
        String got = c.windowCoveringSetCmd(pair[0], 1)
        check("set value ${pair[0]}", got, pair[1])
        if (got.length() != 12) { println "  FAIL frame for ${pair[0]} is ${got.length()} chars, want 12"; failures++ }
    }
}
run([wcDuration: "0x00"]) { c ->
    check("instant duration byte", c.windowCoveringSetCmd(50, 1), "6A05010D3200")
}
run([wcDuration: "0xFF"]) { c ->
    check("default duration byte", c.windowCoveringSetCmd(50, 1), "6A05010D32FF")
    String openJog = c.windowCoveringStartLevelChangeCmd(true, 1)
    String closeJog = c.windowCoveringStartLevelChangeCmd(false, 1)
    // 6A 06 | properties (bit 6 = down) | parameterId=0x0D | duration
    check("start opening frame", openJog, "6A06000DFF")
    check("start closing frame", closeJog, "6A06400DFF")
}

println "Travel-limit diagnostic: raised and retired per rail"
run([swapRailEndpoints: false]) { c ->
    check("latched target is missing limits", c.limitsLookMissing(0, 50, 254), true)
    check("duration 0 is not missing limits", c.limitsLookMissing(0, 50, 0), false)
    check("at target proves limits",          c.limitsProven(50, 50, 254), true)
    check("at rest proves limits",            c.limitsProven(50, 0, 0), true)
    check("sitting at 0 proves nothing",      c.limitsProven(0, 0, 0), false)
    check("mid-travel proves nothing",        c.limitsProven(30, 50, 254), false)
    check("unknown position proves nothing",  c.limitsProven(254, 254, 0), false)

    // Message left by 1.0.0, which stored no flag
    c.attrs.diagnostic = "Top rail has no stored travel limits"
    c.clearLimitsMissing(2)
    check("other rail does not clear it", c.attrs.diagnostic, "Top rail has no stored travel limits")
    c.clearLimitsMissing(1)
    check("own rail clears it", c.attrs.diagnostic, "Responding normally")

    c.state = [limitsMissingEp1: true, limitsMissingEp2: true]
    c.attrs.diagnostic = c.limitsMissingText(1)
    c.clearLimitsMissing(1)
    check("falls back to the other rail", c.attrs.diagnostic, "Bottom rail has no stored travel limits")
    c.clearLimitsMissing(2)
    check("both fixed", c.attrs.diagnostic, "Responding normally")
    check("flags gone", c.state, [:])

    c.attrs.diagnostic = "Battery needs replacing"
    c.clearLimitsMissing(1)
    check("unrelated message kept", c.attrs.diagnostic, "Battery needs replacing")
}

println "Slow travel is not a missing limit; a rail that stays stuck is"
run([:]) { c ->
    c.attrs.windowShade = "opening"
    c.handleWindowCovering(1, 99, 99, 0)
    c.attrs.windowShade = "opening"
    c.handleWindowCovering(2, 0, 99, 254)          // 12 s into a 50 s move
    check("no warning mid-travel", c.warnings, [])
    check("still opening", c.attrs.windowShade, "opening")
    check("second look armed", c.jobs.containsKey("recheckTravelLimits"), true)
    c.clock += 38000
    c.handleWindowCovering(2, 99, 99, 0)
    check("arrived: open", c.attrs.windowShade, "open")
    check("arrived: no warning", c.warnings, [])
    check("arrived: suspicion dropped", c.state.limitsSuspectEp2, null)
}
run([:]) { c ->
    c.handleWindowCovering(1, 0, 99, 254)
    c.clock += 5000
    c.handleWindowCovering(1, 0, 99, 254)
    check("a repeat after 5 s is too soon", c.warnings, [])
    c.clock += 65000
    c.handleWindowCovering(1, 0, 99, 254)
    check("stuck rail is reported", c.warnings.size(), 1)
    check("diagnostic set", c.attrs.diagnostic, "Top rail has no stored travel limits")
    c.handleWindowCovering(2, 0, 0, 0)
    check("rail state unknown", c.rail[1].shade, "unknown")
    check("parent state unknown, not open", c.attrs.windowShade, "unknown")
    check("parent position not invented", c.attrs.position, null)
    c.clock += 10800000
    c.handleWindowCovering(1, 0, 99, 254)
    check("not logged again at the next poll", c.warnings.size(), 1)
    c.handleWindowCovering(1, 99, 99, 0)
    check("repaired: diagnostic clears", c.attrs.diagnostic, "Responding normally")
    check("repaired: parent closed", c.attrs.windowShade, "closed")
}

println "Two rails reporting together, before either child shows its new value"
[[:], [invertPosition: true], [rawPositionReporting: true], [invertPosition: true, rawPositionReporting: true]].each { prefs ->
    run(prefs) { c ->
        c.handleRailReport(1, 99)
        c.handleRailReport(2, 0)
        check("closed ${prefs}", [c.attrs.windowShade, c.attrs.position], ["closed", prefs.invertPosition ? 100 : 0])
        c.handleRailReport(2, 99)
        check("open ${prefs}", [c.attrs.windowShade, c.attrs.position], ["open", prefs.invertPosition ? 0 : 100])
        check("diagram heights ${prefs}", c.attrs.view, [100, 100])
        c.handleRailReport(2, 0)
        check("preferences diagram ${prefs}", c.windowViewPreferenceHtml().contains("Shade 100%"), true)
    }
}
run([swapRailEndpoints: true]) { c ->
    c.handleRailReport(2, 99)
    c.handleRailReport(1, 0)
    check("swapped endpoints: closed", c.attrs.windowShade, "closed")
}

println "A second command mid-travel (seen on hardware: stops at 73, reports it as arrived)"
check("travel window ends before the settle refresh", TRAVEL_WINDOW_SEC < parseIntConst("TRAVEL_SETTLE_SEC"), true)
[[:], [invertPosition: true]].each { prefs ->
    run(prefs) { c ->
        c.handleRailReport(1, 99); c.handleRailReport(2, 99)
        c.noteTravel(1, 99); c.noteTravel(2, 0)
        c.clock += 14000
        c.handleWindowCovering(2, 73, 73, 0)
        check("rail closing ${prefs}", c.rail[2].shade, "closing")
        check("parent closing ${prefs}", c.attrs.windowShade, "closing")
        check("position still updates ${prefs}", c.attrs.position, prefs.invertPosition ? 27 : 73)
        c.clock += 31000
        c.handleWindowCovering(2, 0, 0, 0)
        check("arrived ${prefs}", [c.rail[2].shade, c.attrs.windowShade], ["closed", "closed"])
        c.noteTravel(2, 99)
        c.handleWindowCovering(2, 30, 30, 0)
        check("reopening ${prefs}", c.attrs.windowShade, "opening")
        c.clock += 60000
        c.handleWindowCovering(2, 30, 30, 0)
        check("stopped part-way ${prefs}", c.attrs.windowShade, "partially open")
        c.noteTravel(1, 40)
        c.handleWindowCovering(1, 80, 80, 0)
        check("top rail coming down opens the window ${prefs}", [c.rail[1].shade, c.attrs.windowShade], ["closing", "opening"])
    }
}

println "The parked rail answers first (seen on hardware: opening flipped back to closed)"
run([:]) { c ->
    c.handleRailReport(1, 99); c.handleRailReport(2, 0)
    c.noteTravel(1, 99); c.noteTravel(2, 99)
    c.handleWindowCovering(1, 99, 99, 0)
    check("still opening", c.attrs.windowShade, "opening")
    c.clock += 52000
    c.handleWindowCovering(2, 99, 99, 0)
    check("then open", c.attrs.windowShade, "open")
}

println "Child labels"
run([:]) { c ->
    check("wrong rail fixed", c.correctedRailLabel("Living Room Front - Top", "Bottom"), "Living Room Front - Bottom")
    check("right rail kept", c.correctedRailLabel("Living Room Front - Top", "Top"), "Living Room Front - Top")
    check("custom label kept", c.correctedRailLabel("Big Top", "Bottom"), "Big Top")
    check("no label", c.correctedRailLabel(null, "Bottom"), null)
}

println failures == 0 ? "\nALL CODEC TESTS PASSED" : "\n${failures} FAILURE(S)"
System.exit(failures == 0 ? 0 : 1)
