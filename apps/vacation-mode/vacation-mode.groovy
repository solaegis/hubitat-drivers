/**
 *  Vacation Mode
 *
 *  One-trip-at-a-time location mode helper for Hubitat Elevation:
 *  - Optional Night prelude (enterViaNight) then Vacation
 *  - Expires at local midnight (or configured time) on end date → Night
 *  - End early → Day
 *  - Optional hub variable vacationAllowLightRoutines for Rule Machine
 *
 *  Package: apps/vacation-mode in solaegis/hubitat-drivers
 *
 *  Hub setup (manual; not creatable via Maker API):
 *  1. Settings → Modes → Add mode named exactly "Vacation"
 *  2. Settings → Hub Variables → create boolean vacationAllowLightRoutines (default false)
 *  3. Apps Code → New App → paste this file → Save
 *  4. Apps → Add User App → Vacation Mode → configure → Done
 *  5. Easy Mode Manager → add Vacation to modes that ignore time changes (same idea as Away)
 *  6. Light rules (optional): condition on vacationAllowLightRoutines OR mode ≠ Vacation
 *
 *  Copyright 2026 solaegis / Lewis Vavasour
 *  Licensed under the Apache License, Version 2.0
 */

import groovy.transform.Field

@Field static final String MODE_VACATION = "Vacation"
@Field static final String MODE_NIGHT = "Night"
@Field static final String MODE_DAY = "Day"
@Field static final String HUB_VAR_LIGHTS = "vacationAllowLightRoutines"
@Field static final String PHASE_IDLE = "idle"
@Field static final String PHASE_ENTERING = "entering"
@Field static final String PHASE_ACTIVE = "active"

definition(
    name: "Vacation Mode",
    namespace: "solaegis",
    author: "solaegis",
    description: "Reusable one-trip Vacation location mode with optional Night prelude and expiry date",
    category: "Convenience",
    iconUrl: "",
    iconX2Url: "",
    singleInstance: true
)

preferences {
    page(name: "mainPage")
}

def mainPage() {
    String phase = state.phase ?: PHASE_IDLE
    Boolean active = state.active == true
    String endLabel = state.endDate ?: "(none)"
    Boolean modesOk = modeExists(MODE_VACATION) && modeExists(MODE_NIGHT) && modeExists(MODE_DAY)
    Boolean hubVarOk = getGlobalVar(HUB_VAR_LIGHTS) != null
    String currentModeName = location.currentMode?.name ?: "(unknown)"

    dynamicPage(name: "mainPage", title: "Vacation Mode", install: true, uninstall: true) {
        section("Status") {
            paragraph "Phase: <b>${phase}</b>  |  Active: <b>${active}</b><br/>" +
                "Stored end date: <b>${endLabel}</b><br/>" +
                "Current hub mode: <b>${currentModeName}</b><br/>" +
                "Modes Day/Night/Vacation present: <b>${modesOk}</b><br/>" +
                "Hub variable ${HUB_VAR_LIGHTS}: <b>${hubVarOk ? 'exists' : 'MISSING — create boolean hub variable'}</b>"
        }
        section("This trip") {
            input name: "endDate", type: "date", title: "End date (local)", required: true
            input name: "expireTime", type: "time", title: "Expire at (local time on end date)", required: false,
                description: "Default: midnight (00:00) on the end date"
        }
        section("Start options") {
            input name: "enterViaNight", type: "bool", title: "Start via Night mode", defaultValue: true
            input name: "enterWaitSeconds", type: "number", title: "Seconds to wait after Night before Vacation",
                defaultValue: 120, required: false, range: "5..86400", description: "Only used when Start via Night is on"
            input name: "allowLightRoutines", type: "bool", title: "Allow light routines during Vacation",
                defaultValue: false, description: "Sets hub variable ${HUB_VAR_LIGHTS} while active; light rules must check it"
        }
        section("Actions") {
            input name: "btnStart", type: "button", title: "Start vacation"
            input name: "btnEnd", type: "button", title: "End early"
        }
        section("Logging") {
            input name: "logEnable", type: "bool", title: "Enable debug logging", defaultValue: false
        }
    }
}

def installed() {
    logInfo "installed"
    initialize()
}

def updated() {
    logInfo "updated"
    initialize()
    if (logEnable) {
        runIn(1800, logsOff)
    }
}

def uninstalled() {
    try {
        cancelAllVacationSchedules()
        clearActiveState()
        setLightRoutinesHubVar(false)
        removeAllInUseGlobalVar()
    } catch (Exception e) {
        log.warn "uninstalled cleanup: ${e.message}"
    }
}

def initialize() {
    try {
        removeAllInUseGlobalVar()
        addInUseGlobalVar(HUB_VAR_LIGHTS)
    } catch (Exception e) {
        log.warn "hub variable in-use registration: ${e.message}"
    }

    if (state.active == true) {
        syncLightRoutinesHubVar()
        rearmFromState()
    } else {
        setLightRoutinesHubVar(false)
        if (!state.phase) {
            state.phase = PHASE_IDLE
        }
    }
}

def appButtonHandler(String btn) {
    try {
        if (btn == "btnStart") {
            startVacation()
        } else if (btn == "btnEnd") {
            endVacationEarly()
        }
    } catch (Exception e) {
        log.error "appButtonHandler(${btn}): ${e.message}"
    }
}

def renameVariable(String oldName, String newName) {
    // Hub Variables rename callback — we use a fixed name; nothing to migrate in settings.
    logInfo "hub variable renamed ${oldName} → ${newName} (app still expects ${HUB_VAR_LIGHTS})"
}

// ---------------------------------------------------------------------------
// Commands
// ---------------------------------------------------------------------------

def startVacation() {
    try {
        if (!modeExists(MODE_VACATION)) {
            log.error "Mode '${MODE_VACATION}' does not exist. Create it under Settings → Modes."
            return
        }
        if (!modeExists(MODE_DAY) || !modeExists(MODE_NIGHT)) {
            log.error "Modes '${MODE_DAY}' and '${MODE_NIGHT}' must exist."
            return
        }

        String dateStr = settings.endDate as String
        if (!dateStr) {
            log.error "End date is required."
            return
        }

        Date expireAt = buildExpireDateTime(dateStr, settings.expireTime as String)
        if (expireAt == null) {
            log.error "Could not parse end date / expire time."
            return
        }
        Date now = new Date()
        if (expireAt.before(now)) {
            log.error "End date/time ${expireAt} is in the past."
            return
        }

        cancelAllVacationSchedules()

        state.active = true
        state.endDate = dateStr
        state.expireAtMillis = expireAt.time

        Boolean viaNight = settings.enterViaNight != false
        syncLightRoutinesHubVar()

        runOnce(expireAt, "expireVacation")
        logInfo "armed expiry at ${expireAt}"

        if (viaNight) {
            Integer waitSec = parseWaitSeconds()
            state.phase = PHASE_ENTERING
            if (!setModeSafe(MODE_NIGHT)) {
                clearActiveState()
                setLightRoutinesHubVar(false)
                return
            }
            runIn(waitSec, "enterVacation")
            logInfo "Start via Night; Vacation in ${waitSec}s"
        } else {
            state.phase = PHASE_ACTIVE
            if (!setModeSafe(MODE_VACATION)) {
                clearActiveState()
                setLightRoutinesHubVar(false)
                return
            }
            logInfo "Started Vacation immediately"
        }
    } catch (Exception e) {
        log.error "startVacation: ${e.message}"
    }
}

def enterVacation() {
    try {
        if (state.active != true || state.phase != PHASE_ENTERING) {
            logDebug "enterVacation skipped (active=${state.active} phase=${state.phase})"
            return
        }
        if (!setModeSafe(MODE_VACATION)) {
            return
        }
        state.phase = PHASE_ACTIVE
        logInfo "Entered Vacation after Night prelude"
    } catch (Exception e) {
        log.error "enterVacation: ${e.message}"
    }
}

def expireVacation() {
    try {
        if (state.active != true && location.currentMode?.name != MODE_VACATION) {
            logDebug "expireVacation skipped (not active)"
            return
        }
        cancelAllVacationSchedules()
        setModeSafe(MODE_NIGHT)
        clearActiveState()
        setLightRoutinesHubVar(false)
        logInfo "Vacation expired → Night"
    } catch (Exception e) {
        log.error "expireVacation: ${e.message}"
    }
}

def endVacationEarly() {
    try {
        cancelAllVacationSchedules()
        String current = location.currentMode?.name
        if (state.active == true || current == MODE_VACATION || current == MODE_NIGHT) {
            setModeSafe(MODE_DAY)
        }
        clearActiveState()
        setLightRoutinesHubVar(false)
        logInfo "Vacation ended early → Day"
    } catch (Exception e) {
        log.error "endVacationEarly: ${e.message}"
    }
}

// ---------------------------------------------------------------------------
// Re-arm after reboot / Done
// ---------------------------------------------------------------------------

private void rearmFromState() {
    try {
        Long expireMs = state.expireAtMillis as Long
        if (expireMs == null && state.endDate) {
            Date rebuilt = buildExpireDateTime(state.endDate as String, settings.expireTime as String)
            if (rebuilt != null) {
                expireMs = rebuilt.time
                state.expireAtMillis = expireMs
            }
        }
        if (expireMs == null) {
            log.warn "active vacation but no expire time; clearing"
            clearActiveState()
            setLightRoutinesHubVar(false)
            return
        }

        Date expireAt = new Date(expireMs)
        Date now = new Date()
        if (!expireAt.after(now)) {
            logInfo "end date already passed while active — expiring now"
            expireVacation()
            return
        }

        cancelHandler("expireVacation")
        runOnce(expireAt, "expireVacation")
        logDebug "re-armed expiry at ${expireAt}"

        if (state.phase == PHASE_ENTERING) {
            Integer waitSec = parseWaitSeconds()
            cancelHandler("enterVacation")
            runIn(waitSec, "enterVacation")
            logDebug "re-armed Night→Vacation wait ${waitSec}s"
        }
    } catch (Exception e) {
        log.error "rearmFromState: ${e.message}"
    }
}

// ---------------------------------------------------------------------------
// Helpers
// ---------------------------------------------------------------------------

private void clearActiveState() {
    state.active = false
    state.phase = PHASE_IDLE
    state.endDate = null
    state.expireAtMillis = null
}

private void cancelAllVacationSchedules() {
    cancelHandler("enterVacation")
    cancelHandler("expireVacation")
}

private void cancelHandler(String methodName) {
    try {
        unschedule(methodName)
    } catch (Exception e) {
        logDebug "unschedule(${methodName}): ${e.message}"
    }
}

private Integer parseWaitSeconds() {
    Integer waitSec = 120
    try {
        if (settings.enterWaitSeconds != null) {
            waitSec = settings.enterWaitSeconds as Integer
        }
    } catch (Exception ignored) {
        waitSec = 120
    }
    if (waitSec == null || waitSec < 5) {
        waitSec = 5
    }
    return waitSec
}

private Boolean modeExists(String modeName) {
    def found = location.modes?.find { it.name == modeName }
    return found != null
}

private Boolean setModeSafe(String modeName) {
    try {
        if (!modeExists(modeName)) {
            log.error "Cannot set mode '${modeName}' — mode missing"
            return false
        }
        if (location.currentMode?.name == modeName) {
            logDebug "already in mode ${modeName}"
            return true
        }
        setLocationMode(modeName)
        logInfo "set mode → ${modeName}"
        return true
    } catch (Exception e) {
        log.error "setModeSafe(${modeName}): ${e.message}"
        return false
    }
}

private void syncLightRoutinesHubVar() {
    Boolean allow = settings.allowLightRoutines == true && state.active == true
    setLightRoutinesHubVar(allow)
}

private void setLightRoutinesHubVar(Boolean value) {
    try {
        def gv = getGlobalVar(HUB_VAR_LIGHTS)
        if (gv == null) {
            log.warn "Hub variable '${HUB_VAR_LIGHTS}' not found — create a boolean hub variable with that name"
            return
        }
        Boolean ok = setGlobalVar(HUB_VAR_LIGHTS, value == true)
        if (!ok) {
            log.warn "setGlobalVar(${HUB_VAR_LIGHTS}, ${value}) returned false"
        } else {
            logDebug "hub var ${HUB_VAR_LIGHTS} = ${value}"
        }
    } catch (Exception e) {
        log.warn "setLightRoutinesHubVar: ${e.message}"
    }
}

/**
 * Build a Date for expiry from a date preference and optional time preference.
 * Default time is local midnight on the end date.
 */
private Date buildExpireDateTime(String dateStr, String timeStr) {
    try {
        TimeZone tz = location.timeZone ?: TimeZone.getDefault()
        Calendar cal = Calendar.getInstance(tz)

        // date input is typically yyyy-MM-dd; may also be ISO datetime
        String dayPart = dateStr?.trim()
        if (!dayPart) {
            return null
        }
        if (dayPart.contains("T")) {
            dayPart = dayPart.substring(0, dayPart.indexOf("T"))
        }
        String[] ymd = dayPart.split("-")
        if (ymd.length < 3) {
            return null
        }
        int year = Integer.parseInt(ymd[0])
        int month = Integer.parseInt(ymd[1]) - 1
        int day = Integer.parseInt(ymd[2])

        int hour = 0
        int minute = 0
        int second = 0

        if (timeStr) {
            // Hubitat time preference: yyyy-MM-dd'T'HH:mm:ss.SSSZ (date portion often placeholder)
            Date timeOnly = toDateTime(timeStr)
            if (timeOnly != null) {
                Calendar tc = Calendar.getInstance(tz)
                tc.setTime(timeOnly)
                hour = tc.get(Calendar.HOUR_OF_DAY)
                minute = tc.get(Calendar.MINUTE)
                second = tc.get(Calendar.SECOND)
            }
        }

        cal.clear()
        cal.set(Calendar.YEAR, year)
        cal.set(Calendar.MONTH, month)
        cal.set(Calendar.DAY_OF_MONTH, day)
        cal.set(Calendar.HOUR_OF_DAY, hour)
        cal.set(Calendar.MINUTE, minute)
        cal.set(Calendar.SECOND, second)
        cal.set(Calendar.MILLISECOND, 0)
        return cal.getTime()
    } catch (Exception e) {
        log.error "buildExpireDateTime: ${e.message}"
        return null
    }
}

def logsOff() {
    log.warn "debug logging disabled"
    try {
        app.updateSetting("logEnable", [type: "bool", value: "false"])
    } catch (Exception e) {
        log.warn "logsOff updateSetting: ${e.message}"
    }
}

private void logDebug(String msg) {
    if (logEnable) {
        log.debug "Vacation Mode: ${msg}"
    }
}

private void logInfo(String msg) {
    log.info "Vacation Mode: ${msg}"
}
