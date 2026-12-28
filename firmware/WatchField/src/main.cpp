// Signal IntelGo Field - Attaky Cyber Deck Plus (Core: ESP32 1.0).
//
// Sweeps Wi-Fi 2.4 GHz and BLE, shows the findings on the ST7789 screen, and
// hands the same transcript to the Android app and the desktop app over USB.
// Touch, Core keys, BOOT and the Gamepad navigate. Sweeps run without blocking
// the input loop, with progress in the header.

#include <Arduino.h>
#include <esp_attr.h>
#include <esp_system.h>
#include <math.h>
#include <stdio.h>
#include <string.h>

#include "board.h"
#include "blelink.h"
#include "blephantom.h"
#include "blespam.h"
#include "console.h"
#include "hw.h"
#include "phantom.h"
#include "radio.h"
#include "sdr.h"
#include "speaker.h"
#include "storage.h"
#include "ui.h"

namespace {

UiView g_view;

RTC_NOINIT_ATTR uint32_t g_boots;

const char* resetName() {
    switch (esp_reset_reason()) {
        case ESP_RST_POWERON: return "poweron";
        case ESP_RST_EXT: return "ext";
        case ESP_RST_SW: return "sw";
        case ESP_RST_PANIC: return "panic";
        case ESP_RST_INT_WDT: return "int_wdt";
        case ESP_RST_TASK_WDT: return "task_wdt";
        case ESP_RST_WDT: return "wdt";
        case ESP_RST_BROWNOUT: return "brownout";
        default: return "other";
    }
}

bool g_dirty = true;
uint32_t g_lastDraw = 0;
uint32_t g_lastInput = 0;
uint32_t g_lastSweep = 0;
uint32_t g_lastHost = 0;
uint32_t g_lastBatt = 0;
uint32_t g_boot = 0;
uint32_t g_lastPhantomRefresh = 0;
uint32_t g_lastPmRefresh = 0;
uint32_t g_lastSpamRefresh = 0;
uint32_t g_lastBlePhantomRefresh = 0;
uint32_t g_lastSdrRefresh = 0;
uint32_t g_lastAlertSerial = 0;
uint32_t g_lastAlertBeep = 0;
uint32_t g_vibUntil = 0;
bool g_lastSpotted = false;
int g_gameDragDir = 0;  // live drag direction while steering GHOAZE
uint32_t g_lastActivity = 0;
uint32_t g_lastClock = 0;
bool g_lowPower = false;
int g_lowPowerReturn = UI_HUD;
bool g_sdrUiActive = false;

enum ScanPhase : uint8_t { SCAN_IDLE, SCAN_WIFI, SCAN_CLIENTS, SCAN_BLE };
ScanPhase g_scanPhase = SCAN_IDLE;
bool g_scanBleAfter = false;
bool g_scanClientsAfter = false;
uint32_t g_scanStartMs = 0;
uint32_t g_scanEstMs = 0;
bool g_enumPending = false;
int g_toolsReturn = UI_STATUS;
int g_pmReturn = UI_TOOLS;
bool g_pmFiltered = false;
bool g_pmWant = false;
uint8_t g_pmType = 0;
uint8_t g_pmMac[6] = {0};
uint8_t g_pmChan = 1;

void clampToolSelection();

void clampSelection() {
    const int n = radio::orderCount();
    if (n == 0) {
        g_view.sel = 0;
        g_view.top = 0;
        return;
    }
    if (g_view.sel >= n) g_view.sel = n - 1;
    if (g_view.sel < 0) g_view.sel = 0;
    const int rows = ui::visibleRows();
    if (g_view.sel < g_view.top) g_view.top = g_view.sel;
    if (g_view.sel >= g_view.top + rows) g_view.top = g_view.sel - rows + 1;
    const int maxTop = n > rows ? n - rows : 0;
    if (g_view.top > maxTop) g_view.top = maxTop;
    if (g_view.top < 0) g_view.top = 0;
}

void refreshFilter() {
    // Keep the selected signal by type and MAC, not by row number: RSSI
    // sorting changes row order on every sweep.
    uint8_t keepType = 0xFF;
    uint8_t keepMac[6] = {0};
    const FieldSignal* cur = radio::at(g_view.sel);
    if (cur != nullptr) {
        keepType = cur->type;
        memcpy(keepMac, cur->mac, 6);
    }
    radio::sortFor(g_view.filter);
    if (keepType != 0xFF) {
        for (int i = 0; i < radio::orderCount(); i++) {
            const FieldSignal* s = radio::at(i);
            if (s != nullptr && s->type == keepType && memcmp(s->mac, keepMac, 6) == 0) {
                g_view.sel = i;
                break;
            }
        }
    }
    clampSelection();
    g_dirty = true;
}

// Copies the counters the phone wrote over BLE into the view. The Watch only
// displays this data; its own radio sweeps are separate tools.
void syncHudView() {
    const int w = blelink::hudWifi();
    const int b = blelink::hudBle();
    const int c = blelink::hudCell();
    const bool linked = blelink::connected();
    if (g_view.hudWifi == w && g_view.hudBle == b && g_view.hudCell == c &&
        g_view.hudLinked == linked) return;
    g_view.hudWifi = w;
    g_view.hudBle = b;
    g_view.hudCell = c;
    g_view.hudLinked = linked;
    g_dirty = true;
}

void moveSelection(int delta) {
    const int n = radio::orderCount();
    if (n == 0) return;
    const int before = g_view.sel;
    g_view.sel += delta;
    clampSelection();
    if (g_view.sel != before) {
        g_view.detailPage = 0;
        g_dirty = true;
    }
}

void scrollPage(int direction) {
    const int n = radio::orderCount();
    if (n == 0) return;
    const int rows = ui::visibleRows();
    const int maxTop = n > rows ? n - rows : 0;
    g_view.top += direction * rows;
    if (g_view.top < 0) g_view.top = 0;
    if (g_view.top > maxTop) g_view.top = maxTop;
    if (g_view.sel < g_view.top) g_view.sel = g_view.top;
    if (g_view.sel >= g_view.top + rows) g_view.sel = g_view.top + rows - 1;
    if (g_view.sel >= n) g_view.sel = n - 1;
    g_dirty = true;
}

void setPortraitMode(bool on) {
    if (ui::portrait() == on) return;
    ui::setPortrait(on);
    hw::setPortrait(on);
    clampSelection();
    g_dirty = true;
}

void updateHunt() {
    const FieldSignal* s = radio::findSignal(g_view.huntType, g_view.huntMac);
    if (s == nullptr) {
        g_view.huntTrend = 0;
        hw::led(3);
        return;
    }
    const int rssi = s->rssi;
    if (g_view.huntPrev > -127) {
        const int d = rssi - g_view.huntPrev;
        g_view.huntTrend = d >= 3 ? 1 : (d <= -3 ? -1 : 0);
    }
    g_view.huntPrev = rssi;
    if (rssi > g_view.huntPeak) g_view.huntPeak = rssi;
    hw::led(rssi > -60 ? 1 : (rssi > -75 ? 2 : 3));
}

void updateLed(uint32_t now) {
    // Fox hunt owns the LED for signal strength.
    if (g_view.screen == UI_HUNT) return;
    if (g_view.scanning || g_scanPhase != SCAN_IDLE) {
        // Smooth crossfade blue -> green -> blue, one cycle each 1.6 s.
        const uint32_t period = 1600UL;
        const float phase = (float)(now % period) / (float)period;
        const float t = 0.5f - 0.5f * cosf(phase * 6.2831853f);
        const uint8_t green = (uint8_t)(t * 255.0f);
        hw::ledRgb(0, green, (uint8_t)(255 - green));
        return;
    }
    if (g_view.screen == UI_ENUM) {
        hw::led(4);
        return;
    }
    // Viewing the WIFI chip: green. Viewing the BLE chip: blue.
    if (g_view.filter == 2) {
        hw::ledRgb(0, 0, 255);
        return;
    }
    hw::ledRgb(0, 255, 0);
}

void finishSweep() {
    g_scanPhase = SCAN_IDLE;
    g_scanBleAfter = false;
    g_scanClientsAfter = false;
    g_view.scanning = false;
    g_view.scanProgress = 0;
    refreshFilter();
    g_lastSweep = millis();
    if (g_view.screen == UI_HUNT) {
        updateHunt();
    } else {
        hw::led(1);
    }
    g_dirty = true;
}

void cancelSweep() {
    if (g_scanPhase != SCAN_IDLE) radio::abortScan();
    g_scanPhase = SCAN_IDLE;
    g_scanBleAfter = false;
    g_scanClientsAfter = false;
    g_view.scanning = false;
    g_view.scanProgress = 0;
    g_lastSweep = millis();
    g_dirty = true;
}

void startHuntSweep() {
    if (g_scanPhase != SCAN_IDLE) return;
    g_view.scanning = true;
    g_view.scanProgress = 0;
    g_scanStartMs = millis();
    g_scanBleAfter = false;
    g_scanClientsAfter = false;
    g_dirty = true;
    if (g_view.huntType == SIG_WIFI) {
        g_scanEstMs = 1800UL;
        if (radio::wifiScanStart()) {
            g_scanPhase = SCAN_WIFI;
            return;
        }
    } else if (g_view.huntType == SIG_WIFI_CLIENT) {
        g_scanEstMs = 2100UL;
        if (radio::clientScanStart()) {
            g_scanPhase = SCAN_CLIENTS;
            return;
        }
    } else {
        g_scanEstMs = 3000UL;
        if (radio::bleScanStart(3000)) {
            g_scanPhase = SCAN_BLE;
            return;
        }
    }
    g_view.scanning = false;
    g_view.scanProgress = 0;
}

void startHunt() {
    const FieldSignal* s = radio::at(g_view.sel);
    if (s == nullptr) return;
    // A full sweep must not run while the fox hunt follows one signal.
    cancelSweep();
    g_view.huntType = s->type;
    memcpy(g_view.huntMac, s->mac, 6);
    g_view.huntPeak = s->rssi;
    g_view.huntPrev = s->rssi;
    g_view.huntTrend = 0;
    g_view.screen = UI_HUNT;
    g_lastSweep = millis() - 1000UL;
    g_dirty = true;
}

void syncSelectionTo(uint8_t type, const uint8_t mac[6]) {
    g_view.detailPage = 0;
    radio::sortFor(g_view.filter);
    for (int i = 0; i < radio::orderCount(); i++) {
        const FieldSignal* s = radio::at(i);
        if (s != nullptr && s->type == type && memcmp(s->mac, mac, 6) == 0) {
            g_view.sel = i;
            break;
        }
    }
    clampSelection();
}

void syncSelectionToHunt() { syncSelectionTo(g_view.huntType, g_view.huntMac); }

void doEnum() {
    if (!g_enumPending) return;
    g_enumPending = false;
    g_view.enumBusy = true;
    g_view.enumPage = 0;
    snprintf(g_view.enumText, sizeof g_view.enumText,
             "Connecting to BLE device...\nReading GATT services, characteristics and descriptors.");
    g_dirty = true;
    ui::render(g_view);
    hw::led(4);
    radio::gattEnumerate(g_view.enumAddrType, g_view.enumMac, g_view.enumText,
                         sizeof g_view.enumText);
    hw::led(1);
    g_view.enumBusy = false;
    g_view.enumPage = 0;
    g_dirty = true;
}

void requestEnum() {
    const FieldSignal* s = radio::at(g_view.sel);
    if (s == nullptr || s->type != SIG_BLE) return;
    g_view.enumType = s->type;
    g_view.enumAddrType = s->addrType;
    memcpy(g_view.enumMac, s->mac, 6);
    g_view.enumPage = 0;
    g_view.screen = UI_ENUM;
    if (s->connectable == 0) {
        // A non-connectable advertiser cannot accept a GATT link.
        g_enumPending = false;
        g_view.enumBusy = false;
        snprintf(g_view.enumText, sizeof g_view.enumText,
                 "Device is advertising only.\nIt does not accept GATT connections.");
        g_dirty = true;
        return;
    }
    // Stop the scan for BLE GATT so the radio is free for the connection.
    cancelSweep();
    g_view.enumBusy = true;
    snprintf(g_view.enumText, sizeof g_view.enumText,
             "Scan stopped for BLE GATT.\nGATT enumeration starts next.");
    g_enumPending = true;
    g_dirty = true;
}

void sweepNow(bool wifi, bool ble) {
    if (g_scanPhase != SCAN_IDLE || (!wifi && !ble)) return;
    if (radio::packetMonActive()) radio::packetMonStop();
    if (phantom::active()) phantom::stop();
    if (blespam::isRunning()) blespam::stop();
    if (blephantom::isRunning()) blephantom::stop();
    if (radio::streamMode() != 0) radio::streamSet(0);
    g_view.scanning = true;
    g_view.scanProgress = 0;
    g_scanStartMs = millis();
    g_scanEstMs = (wifi ? 3700UL : 0UL) + (ble ? 5000UL : 0UL);
    hw::led(4);
    g_dirty = true;
    g_scanClientsAfter = wifi;
    g_scanBleAfter = ble;

    if (wifi) {
        if (radio::wifiScanStart()) {
            g_scanPhase = SCAN_WIFI;
            return;
        }
    }
    g_scanClientsAfter = false;
    g_scanBleAfter = false;
    if (ble && radio::bleScanStart(5000)) {
        g_scanPhase = SCAN_BLE;
        return;
    }
    finishSweep();
}

void continueAfterClients() {
    if (g_scanBleAfter && radio::bleScanStart(5000)) {
        g_scanBleAfter = false;
        g_scanPhase = SCAN_BLE;
    } else {
        finishSweep();
    }
}

void pollScan() {
    if (g_scanPhase == SCAN_WIFI) {
        if (radio::wifiScanPoll()) {
            if (g_scanClientsAfter && radio::clientScanStart()) {
                g_scanPhase = SCAN_CLIENTS;
            } else {
                continueAfterClients();
            }
        }
    } else if (g_scanPhase == SCAN_CLIENTS) {
        if (radio::clientScanPoll()) continueAfterClients();
    } else if (g_scanPhase == SCAN_BLE) {
        if (radio::bleScanPoll()) finishSweep();
    }
    if (g_scanPhase != SCAN_IDLE) {
        const uint32_t elapsed = millis() - g_scanStartMs;
        int pct = g_scanEstMs ? (int)(elapsed * 100UL / g_scanEstMs) : 0;
        if (pct > 98) pct = 98;
        if (pct != g_view.scanProgress) {
            g_view.scanProgress = pct;
            g_dirty = true;
        }
    }
}

void stopRadioUsers() {
    cancelSweep();
    if (radio::packetMonActive()) radio::packetMonStop();
    if (phantom::active()) phantom::stop();
    if (blespam::isRunning()) blespam::stop();
    if (blephantom::isRunning()) blephantom::stop();
    if (radio::streamMode() != 0) radio::streamSet(0);
    g_pmWant = false;
    g_enumPending = false;
}

// Low-power watch face: stop the radio, dim the AMOLED and show the clock.
// The PCF85063 RTC supplies date/time when it has valid data; otherwise the
// face shows time since boot with no date line. Only the watch face turns
// black automatically after the idle time; normal screens and scans stay on.
constexpr uint32_t LOW_POWER_IDLE_MS = 90000UL;

void updateWatchClock() {
    int h = 0, m = 0, s = 0, d = 1, mo = 1, y = 2026;
    if (hw::watchTime(h, m, s, d, mo, y)) {
        g_view.clockH = h;
        g_view.clockM = m;
        g_view.clockS = s;
        g_view.clockDay = d;
        g_view.clockMon = mo;
        g_view.clockYear = y;
        g_view.clockRtc = true;
    } else {
        const uint32_t sec = (millis() - g_boot) / 1000UL;
        g_view.clockH = (int)((sec / 3600UL) % 24UL);
        g_view.clockM = (int)((sec / 60UL) % 60UL);
        g_view.clockS = (int)(sec % 60UL);
        g_view.clockRtc = false;
    }
}

void adjustWatchTime(int btn) {
    int h = 0, m = 0, s = 0, d = 1, mo = 1, y = 2026;
    if (!hw::watchTime(h, m, s, d, mo, y)) {
        h = g_view.clockH;
        m = g_view.clockM;
        s = 0;
        d = 1;
        mo = 1;
        y = 2026;
    }
    if (btn == 0) h = (h + 23) % 24;
    else if (btn == 1) h = (h + 1) % 24;
    else if (btn == 2) m = (m + 59) % 60;
    else if (btn == 3) m = (m + 1) % 60;
    else return;
    if (!hw::setWatchTime(h, m, 0, d, mo, y)) return;
    g_view.clockH = h;
    g_view.clockM = m;
    g_view.clockS = 0;
    g_view.clockDay = d;
    g_view.clockMon = mo;
    g_view.clockYear = y;
    g_view.clockRtc = true;
    g_lastClock = millis();
    g_dirty = true;
}

void enterSettings() {
    updateWatchClock();
    g_lastClock = millis();
    g_view.screen = UI_SETTINGS;
    g_dirty = true;
}

void powerDownForSleep() {
    g_view.scanOn = false;
    stopRadioUsers();
    sdr::stopMonitor();
    radio::suspendForSdr();  // deinit BLE and park Wi-Fi
    speaker::powerDown();  // amplifier, codec and I2S clocks off
    storage::powerOff();   // release and power down the microSD card
    hw::led(0);
    hw::vibrate(false);      // stop the motor and its rail before sleep
    g_vibUntil = 0;
    hw::touchPower(false);  // touch stays off while the watch face sleeps
}

void enterLowPower() {
    if (g_view.screen == UI_WATCHFACE) return;
    g_lowPowerReturn = g_view.screen;
    powerDownForSleep();
    g_lowPower = true;
    g_lastActivity = millis();
    g_view.screen = UI_WATCHFACE;
    updateWatchClock();
    g_lastClock = millis();
    g_dirty = true;
    Serial.println("[PWR] low power watch face");
    Serial.flush();
}

// Black sleep screen: the AMOLED panel is off and the radio, touch, audio and
// SD card are off. The CPU stays in a short delay loop so the native USB
// serial block stays alive: esptool can reset and flash at any time without
// holding BOOT or replugging USB, serial data wakes the screen, and BOOT or
// PWR also wake it. (Light sleep stopped USB serial from answering.)
void enterBlackSleep() {
    if (!g_lowPower) {
        g_lowPowerReturn = g_view.screen;
        powerDownForSleep();
    }
    ui::panelPower(false);
    g_lastActivity = millis();
    Serial.println("[PWR] deep sleep screen off");
    Serial.flush();

    for (;;) {
        if (Serial.available() > 0) break;
        if (hw::bootPressed() || hw::pwrPressed()) break;
        delay(20);
    }

    // Wait for the key release so the wake press is not the next action.
    uint32_t t0 = millis();
    while ((hw::bootPressed() || hw::pwrPressed()) && millis() - t0 < 2000UL) delay(5);
    (void)hw::buttons();  // clear any latched PWR edge
    if (!g_lowPower) {
        radio::begin();
        hw::touchPower(true);
        refreshFilter();
        g_lastSweep = millis();
        hw::led(1);
    }
    ui::panelPower(true);
    g_lastActivity = millis();
    g_lastClock = millis();
    g_dirty = true;
    Serial.println("[PWR] wake from deep sleep");
    Serial.flush();
}

void exitLowPower() {
    if (!g_lowPower) return;
    g_lowPower = false;
    radio::begin();
    hw::touchPower(true);
    g_view.screen = g_lowPowerReturn;
    if (g_view.screen == UI_WATCHFACE) g_view.screen = UI_HUD;
    refreshFilter();
    g_lastSweep = millis();
    g_lastActivity = millis();
    g_dirty = true;
    hw::led(1);
    Serial.println("[PWR] wake");
    Serial.flush();
}

void serviceSdr() {
    if (!sdr::requested()) return;
    const bool onSdrPage = (g_view.screen == UI_SDR && g_sdrUiActive);
    // Free every radio user before the raw receiver takes the PHY and SRAM.
    stopRadioUsers();
    sdr::stopMonitor();
    if (!onSdrPage) radio::suspendForSdr();
    hw::led(4);
    sdr::run();
    console::resetInput();
    g_lastSweep = millis();
    if (g_view.screen == UI_SDR) {
        // Stay on the local SDR page with BLE off and no sensor scans; the
        // next capture reopens Wi-Fi only as an idle PHY carrier.
        g_sdrUiActive = true;
        sdr::stopMonitor();
        g_view.sdrListen = false;
        g_view.sdrAudioBad = false;
        hw::led(4);
    } else {
        // The SDR host is gone: bring the sensor radio and console back.
        radio::begin();
        g_sdrUiActive = false;
        hw::led(1);
    }
    g_dirty = true;
}

void toggleScan() {
    if (g_view.scanOn) {
        g_view.scanOn = false;
        cancelSweep();
        // Restart the idle timer so the watch face does not show right away.
        g_lastActivity = millis();
        g_dirty = true;
        return;
    }
    g_view.scanOn = true;
    g_lastSweep = millis() - SWEEP_PERIOD_MS;
    if (g_scanPhase == SCAN_IDLE && g_view.screen != UI_ENUM && g_view.screen != UI_HUNT) {
        sweepNow(true, true);
    }
    g_dirty = true;
}

void startClientScan() {
    // Stop every radio user first so the client scan always gets the PHY.
    if (g_scanPhase != SCAN_IDLE) cancelSweep();
    radio::abortScan();
    g_scanPhase = SCAN_IDLE;
    if (radio::packetMonActive()) radio::packetMonStop();
    if (phantom::active()) phantom::stop();
    if (blespam::isRunning()) blespam::stop();
    if (blephantom::isRunning()) blephantom::stop();
    if (radio::streamMode() != 0) radio::streamSet(0);
    g_view.scanProgress = 0;
    g_scanStartMs = millis();
    g_scanEstMs = 2100UL;
    g_scanBleAfter = false;
    g_scanClientsAfter = false;
    g_view.scanning = true;
    hw::led(4);
    g_dirty = true;
    if (radio::clientScanStart()) {
        g_scanPhase = SCAN_CLIENTS;
    } else {
        g_view.scanning = false;
        g_view.scanProgress = 0;
        strncpy(g_view.notice, "client scan busy", sizeof g_view.notice - 1);
    }
}

void tapFilter(int index) {
    if (index < 0 || index >= ui::CHIP_COUNT) return;
    g_view.filter = index;
    g_view.screen = UI_LIST;
    refreshFilter();
}

bool openWeakAp(const FieldSignal* s) {
    if (s == nullptr || s->type != SIG_WIFI) return false;
    return s->auth == 0 || s->auth == 1 || s->akm == 5;
}

bool twinAp(const FieldSignal* s) {
    if (s == nullptr || s->type != SIG_WIFI || s->name[0] == '\0') return false;
    for (int i = 0; i < radio::tableCount(); i++) {
        const FieldSignal* o = radio::tableAt(i);
        if (o == nullptr || o == s || o->type != SIG_WIFI || o->name[0] == '\0') continue;
        if (memcmp(o->mac, s->mac, 6) != 0 && strcmp(o->name, s->name) == 0) return true;
    }
    return false;
}

int auxItemCount(int screen) {
    if (screen == UI_TOOLS) return 20;
    if (screen == UI_ALERTS) return radio::alertCount();
    int n = 0;
    for (int i = 0; i < radio::tableCount(); i++) {
        const FieldSignal* s = radio::tableAt(i);
        if (s == nullptr) continue;
        if (screen == UI_PROBES && s->type == SIG_WIFI_CLIENT && s->probes > 0) n++;
        else if (screen == UI_WPS && s->type == SIG_WIFI && (s->wps & 1)) n++;
        else if (screen == UI_SECURITY && s->type == SIG_WIFI) n++;
        else if (screen == UI_BLEWATCH && s->type == SIG_BLE) n++;
        else if (screen == UI_HIDDEN && s->type == SIG_WIFI && s->name[0] == '\0') n++;
        else if (screen == UI_CLIENTS && s->type == SIG_WIFI_CLIENT) n++;
        else if (screen == UI_OPENAPS && s->type == SIG_WIFI && openWeakAp(s)) n++;
        else if (screen == UI_TWINS && s->type == SIG_WIFI && twinAp(s)) n++;
    }
    return n;
}

void clampToolTop() {
    if (g_view.screen == UI_CHANNELS || g_view.screen == UI_PHANTOM) return;
    const int count = auxItemCount(g_view.screen);
    const int rows = (g_view.screen == UI_TOOLS) ? ui::toolsVisibleRows()
                     : (g_view.screen == UI_ALERTS ? ui::alertRows() : ui::visibleRows());
    const int maxTop = count > rows ? count - rows : 0;
    if (g_view.toolTop > maxTop) g_view.toolTop = maxTop;
    if (g_view.toolTop < 0) g_view.toolTop = 0;
}

void openToolScreen(UiScreen screen) {
    g_view.screen = screen;
    g_view.toolTop = 0;
    if (screen == UI_TOOLS) g_view.toolSel = 0;
    if (screen == UI_SPAM) g_view.spamSel = 0;
    clampToolTop();
    g_dirty = true;
}

void leaveSdrUi() {
    sdr::stopMonitor();
    if (g_sdrUiActive || g_view.screen == UI_SDR) radio::begin();
    console::resetInput();
    g_sdrUiActive = false;
    g_view.sdrListen = false;
    g_view.sdrAudioBad = false;
    g_lastSweep = millis();
    hw::led(1);
    g_dirty = true;
}

void enterSdrTool() {
    stopRadioUsers();
    sdr::stopMonitor();
    radio::suspendForSdr();  // deinit BLE and stop Wi-Fi before raw capture
    g_sdrUiActive = true;
    g_view.sdrListen = false;
    g_view.sdrAudioBad = false;
    g_view.sdrHold = false;
    hw::led(4);
    openToolScreen(UI_SDR);
    g_lastSdrRefresh = 0;
}

void setSdrFreq(int mhz) {
    if (mhz < ui::SDR_FREQ_MIN) mhz = ui::SDR_FREQ_MIN;
    if (mhz > ui::SDR_FREQ_MAX) mhz = ui::SDR_FREQ_MAX;
    if ((uint16_t)mhz == g_view.sdrFreqMhz) return;
    g_view.sdrFreqMhz = (uint16_t)mhz;
    g_lastSdrRefresh = 0;
    g_dirty = true;
}

void setSdrFreqDelta(int delta) { setSdrFreq((int)g_view.sdrFreqMhz + delta); }

void toggleSdrHold() {
    g_view.sdrHold = !g_view.sdrHold;
    if (!g_view.sdrHold) g_lastSdrRefresh = 0;
    g_dirty = true;
}

void cycleSdrZoom() {
    g_view.sdrZoom = (uint8_t)((g_view.sdrZoom + 1) % ui::SDR_ZOOM_COUNT);
    g_dirty = true;
}

void toggleSdrListen() {
    if (g_view.sdrListen) {
        g_view.sdrListen = false;
        g_view.sdrAudioBad = false;
        sdr::audioEnable(false);
    } else {
        // PWR is the SDR audio key: if sound was set to 0, turn it back on.
        if (ui::soundPct() == 0) ui::setSoundPct(70);
        if (sdr::audioEnable(true)) {
            g_view.sdrListen = true;
            g_view.sdrAudioBad = false;
        } else {
            g_view.sdrListen = false;
            g_view.sdrAudioBad = true;
        }
    }
    g_dirty = true;
}

void startPacketMon() {
    if (g_scanPhase != SCAN_IDLE) {
        g_pmWant = true;
        return;
    }
    if (phantom::active()) phantom::stop();
    if (blephantom::isRunning()) blephantom::stop();
    if (radio::streamMode() != 0) radio::streamSet(0);
    g_pmWant = false;
    if (g_pmFiltered) radio::packetMonStartFiltered(g_pmMac, g_pmChan);
    else radio::packetMonStart();
    g_dirty = true;
}

void startSpam(blespam::Mode m) {
    if (m == blespam::OFF) return;
    if (g_scanPhase != SCAN_IDLE) {
        strncpy(g_view.notice, "wait for scan", sizeof g_view.notice - 1);
        g_dirty = true;
        return;
    }
    if (phantom::active()) phantom::stop();
    if (blephantom::isRunning()) blephantom::stop();
    if (radio::streamMode() != 0) radio::streamSet(0);
    if (radio::packetMonActive()) radio::packetMonStop();
    blespam::start(m);
    g_view.notice[0] = '\0';
    g_dirty = true;
}

void startBlePhantom() {
    if (g_scanPhase != SCAN_IDLE) {
        strncpy(g_view.notice, "wait for scan", sizeof g_view.notice - 1);
        g_dirty = true;
        return;
    }
    stopRadioUsers();
    if (!blephantom::start()) {
        strncpy(g_view.notice, "ble phantom failed", sizeof g_view.notice - 1);
    } else {
        g_view.notice[0] = '\0';
    }
    g_dirty = true;
}

void detailHunt() { startHunt(); }

void detailMonOrEnum() {
    const FieldSignal* s = radio::at(g_view.sel);
    if (s != nullptr && s->type != SIG_BLE) {
        g_pmFiltered = true;
        g_pmType = s->type;
        memcpy(g_pmMac, s->mac, 6);
        g_pmChan = (s->channel >= 1 && s->channel <= 13) ? s->channel : 1;
        g_pmReturn = UI_DETAIL;
        openToolScreen(UI_PACKETMON);
        startPacketMon();
    } else {
        requestEnum();
    }
}

void detailScanClients() {
    startClientScan();
    openToolScreen(UI_CLIENTS);
}

void togglePhantom() {
    if (phantom::active()) {
        phantom::stop();
    } else if (g_scanPhase == SCAN_IDLE) {
        if (blespam::isRunning()) blespam::stop();
        if (radio::streamMode() != 0) radio::streamSet(0);
        if (!phantom::start()) {
            strncpy(g_view.notice, "phantom start failed", sizeof g_view.notice - 1);
        }
    } else {
        strncpy(g_view.notice, "wait for scan", sizeof g_view.notice - 1);
    }
    g_dirty = true;
}

void togglePacketMon() {
    if (radio::packetMonActive()) {
        g_pmWant = false;
        radio::packetMonStop();
    } else {
        startPacketMon();
    }
    g_dirty = true;
}

void toggleBlePhantom() {
    if (blephantom::isRunning()) blephantom::stop();
    else startBlePhantom();
    g_dirty = true;
}

void startGhostMaze();
void startGalaxy();
void startSelectedGame();

void tapFooter(int slot) {
    if (slot < 0 || slot >= ui::footerCount()) return;

    if (g_view.screen == UI_ENUM) {
        if (slot == 0) {
            g_enumPending = false;
            g_view.enumBusy = false;
            syncSelectionTo(g_view.enumType, g_view.enumMac);
            g_view.screen = UI_DETAIL;
        } else {
            g_enumPending = false;
            g_view.enumBusy = false;
            syncSelectionTo(g_view.enumType, g_view.enumMac);
            g_view.screen = UI_LIST;
            refreshFilter();
        }
        hw::led(1);
        g_dirty = true;
        return;
    }

    if (g_view.screen == UI_HUNT) {
        if (slot == 0) {
            syncSelectionToHunt();
            g_view.screen = UI_DETAIL;
            hw::led(1);
            g_dirty = true;
        } else if (slot == 1) {
            const FieldSignal* s = radio::findSignal(g_view.huntType, g_view.huntMac);
            g_view.huntPeak = s != nullptr ? s->rssi : -127;
            g_view.huntPrev = g_view.huntPeak;
            g_view.huntTrend = 0;
            g_dirty = true;
        } else {
            startHuntSweep();
        }
        return;
    }

    if (g_view.screen == UI_DETAIL) {
        if (slot == 0) {
            g_view.screen = UI_LIST;
            refreshFilter();
        } else {
            g_view.notice[0] = '\0';
            g_toolsReturn = UI_DETAIL;
            openToolScreen(UI_TOOLS);
        }
        return;
    }

    if (g_view.screen == UI_HUD) {
        if (slot == 0) {
            g_view.notice[0] = '\0';
            g_toolsReturn = UI_HUD;
            openToolScreen(UI_TOOLS);
        } else {
            enterSettings();
        }
        return;
    }

    if (g_view.screen == UI_STATUS) {
        if (slot == 0) {
            enterSettings();
        } else {
            g_view.notice[0] = '\0';
            g_toolsReturn = UI_STATUS;
            openToolScreen(UI_TOOLS);
        }
        return;
    }

    if (g_view.screen == UI_TOOLS) {
        if (slot == 0) {
            g_view.screen = g_toolsReturn;
            g_dirty = true;
        } else {
            g_view.screen = UI_LIST;
            refreshFilter();
        }
        return;
    }

    if (g_view.screen == UI_CALC) {
        if (slot == 0) {
            g_view.screen = UI_TOOLS;
            g_dirty = true;
        } else {
            g_view.screen = UI_LIST;
            refreshFilter();
        }
        return;
    }

    if (g_view.screen == UI_GHOSTMAZE || g_view.screen == UI_GALAXY) {
        if (slot == 0) {
            g_view.screen = UI_TOOLS;
            g_view.toolSel = 19;
            g_view.toolTop = 20;
            clampToolTop();
            g_dirty = true;
        } else {
            g_view.screen = UI_LIST;
            refreshFilter();
        }
        return;
    }

    if (g_view.screen == UI_PACKETMON) {
        g_pmWant = false;
        radio::packetMonStop();
        if (slot == 0) {
            if (g_pmReturn == UI_DETAIL) {
                syncSelectionTo(g_pmType, g_pmMac);
                g_view.screen = UI_DETAIL;
            } else {
                g_view.screen = UI_TOOLS;
                g_view.toolTop = 0;
            }
        } else {
            g_view.screen = UI_LIST;
            refreshFilter();
        }
        g_dirty = true;
        return;
    }

    if (g_view.screen == UI_CHANNELS) {
        if (slot == 0) {
            g_view.screen = UI_TOOLS;
            g_view.toolTop = 0;
            g_dirty = true;
        } else {
            g_view.screen = UI_LIST;
            refreshFilter();
        }
        return;
    }

    if (g_view.screen == UI_TERMEDIT) {
        ui::termEditSave();
        if (slot == 0) {
            g_view.screen = UI_SETTINGS;
        } else {
            g_view.screen = UI_LIST;
            refreshFilter();
        }
        g_dirty = true;
        return;
    }

    if (g_view.screen == UI_PROBES || g_view.screen == UI_WPS ||
        g_view.screen == UI_SECURITY || g_view.screen == UI_ALERTS ||
        g_view.screen == UI_BLEWATCH || g_view.screen == UI_HIDDEN ||
        g_view.screen == UI_CLIENTS || g_view.screen == UI_OPENAPS ||
        g_view.screen == UI_TWINS) {
        if (slot == 0) {
            g_view.screen = UI_TOOLS;
            g_view.toolTop = 0;
            g_dirty = true;
        } else {
            g_view.screen = UI_LIST;
            refreshFilter();
        }
        return;
    }

    if (g_view.screen == UI_PHANTOM) {
        if (slot == 0) {
            g_view.screen = UI_TOOLS;
            g_view.toolTop = 0;
            g_dirty = true;
        } else {
            g_view.screen = UI_LIST;
            refreshFilter();
        }
        return;
    }

    if (g_view.screen == UI_SPAM) {
        if (slot == 0) {
            g_view.screen = UI_TOOLS;
            g_view.toolTop = 0;
            g_dirty = true;
        } else {
            g_view.screen = UI_LIST;
            refreshFilter();
        }
        return;
    }

    if (g_view.screen == UI_BLEPHANTOM) {
        if (slot == 0) {
            g_view.screen = UI_TOOLS;
            g_view.toolTop = g_view.toolSel;
            clampToolTop();
            g_dirty = true;
        } else {
            g_view.screen = UI_LIST;
            refreshFilter();
        }
        return;
    }

    if (g_view.screen == UI_SDR) {
        if (slot == 0) {
            g_view.screen = UI_LIST;
            leaveSdrUi();
            refreshFilter();
        } else {
            cycleSdrZoom();
        }
        return;
    }

    if (g_view.screen == UI_SETTINGS) {
        if (slot == 0) {
            toggleScan();
        } else {
            g_view.screen = UI_LIST;
            refreshFilter();
        }
        return;
    }

    if (g_view.screen == UI_CLOCKSET) {
        if (slot == 0) {
            g_view.screen = UI_SETTINGS;
            g_dirty = true;
        } else {
            g_view.screen = UI_LIST;
            refreshFilter();
        }
        return;
    }

    if (g_view.screen == UI_PREFS) {
        if (slot == 0) {
            g_view.screen = UI_SETTINGS;
            g_dirty = true;
        } else {
            g_view.screen = UI_LIST;
            refreshFilter();
        }
        return;
    }

    if (g_view.screen == UI_GAMES) {
        if (slot == 0) {
            startSelectedGame();
        } else {
            g_view.screen = UI_TOOLS;
            g_dirty = true;
        }
        return;
    }

    if (slot == 0) {
        toggleScan();
    } else {
        enterSettings();
    }
}

void cycleFilter(int delta) {
    int next = (g_view.filter + delta) % ui::CHIP_COUNT;
    if (next < 0) next += ui::CHIP_COUNT;
    g_view.filter = next;
    refreshFilter();
}

void clampToolSelection() {
    const int count = auxItemCount(UI_TOOLS);
    if (g_view.toolSel < 0) g_view.toolSel = 0;
    if (g_view.toolSel >= count) g_view.toolSel = count - 1;
    const int rows = ui::toolsVisibleRows();
    if (g_view.toolSel < g_view.toolTop) g_view.toolTop = g_view.toolSel;
    if (g_view.toolSel >= g_view.toolTop + rows) g_view.toolTop = g_view.toolSel - rows + 1;
    clampToolTop();
    g_dirty = true;
}

void pageToolSelection(int direction) {
    const int rows = ui::toolsVisibleRows();
    const int count = auxItemCount(UI_TOOLS);
    g_view.toolTop += direction * rows;
    clampToolTop();
    if (g_view.toolSel < g_view.toolTop) g_view.toolSel = g_view.toolTop;
    if (g_view.toolSel >= g_view.toolTop + rows) g_view.toolSel = g_view.toolTop + rows - 1;
    if (g_view.toolSel >= count) g_view.toolSel = count - 1;
    if (g_view.toolSel < 0) g_view.toolSel = 0;
    g_dirty = true;
}

void startGhostMaze() {
    // Free the radio so the maze runs with low power use.
    stopRadioUsers();
    g_view.scanOn = false;
    openToolScreen(UI_GHOSTMAZE);
    ui::gameStart();
    g_gameDragDir = 0;
    g_dirty = true;
}

void startGalaxy() {
    stopRadioUsers();
    g_view.scanOn = false;
    openToolScreen(UI_GALAXY);
    g_view.toolSel = 1;
    ui::galaxyStart();
    g_gameDragDir = 0;
    g_dirty = true;
}

void startSelectedGame() {
    if (g_view.toolSel == 1) startGalaxy();
    else startGhostMaze();
}

void activateTool(int idx) {
    switch (idx) {
        case 0:
            // HUD mode: return to the signal counter display.
            g_view.screen = UI_HUD;
            g_view.toolTop = 0;
            g_dirty = true;
            break;
        case 1: enterSdrTool(); break;
        case 2: openToolScreen(UI_PHANTOM); break;
        case 3: openToolScreen(UI_CALC); break;
        case 4: openToolScreen(UI_CHANNELS); break;
        case 5: openToolScreen(UI_PROBES); break;
        case 6: openToolScreen(UI_WPS); break;
        case 7: openToolScreen(UI_SECURITY); break;
        case 8: openToolScreen(UI_ALERTS); break;
        case 9:
            storage::saveAllCsv(g_view.notice, sizeof g_view.notice);
            g_dirty = true;
            break;
        case 10:
            if (radio::streamMode() == 0) {
                if (phantom::active()) phantom::stop();
                radio::streamSet(1);
                strncpy(g_view.notice, "PCAP ON USB", sizeof g_view.notice - 1);
            } else {
                radio::streamSet(0);
                g_view.notice[0] = '\0';
            }
            g_dirty = true;
            break;
        case 11:
            g_pmFiltered = false;
            g_pmReturn = UI_TOOLS;
            openToolScreen(UI_PACKETMON);
            startPacketMon();
            break;
        case 12:
            openToolScreen(UI_SPAM);
            break;
        case 13:
            openToolScreen(UI_BLEWATCH);
            break;
        case 14:
            openToolScreen(UI_HIDDEN);
            break;
        case 15:
            openToolScreen(UI_CLIENTS);
            startClientScan();
            break;
        case 16:
            openToolScreen(UI_OPENAPS);
            break;
        case 17:
            openToolScreen(UI_TWINS);
            break;
        case 18:
            openToolScreen(UI_BLEPHANTOM);
            startBlePhantom();
            break;
        case 19:
            openToolScreen(UI_GAMES);
            break;
        default: break;
    }
}

void pressBack() {
    switch (g_view.screen) {
        case UI_HUD:
            enterSettings();
            break;
        case UI_LIST:
            enterSettings();
            break;
        case UI_DETAIL:
            g_view.screen = UI_LIST;
            refreshFilter();
            break;
        case UI_STATUS:
            g_view.screen = UI_LIST;
            refreshFilter();
            break;
        case UI_SETTINGS:
            g_view.screen = UI_HUD;
            g_dirty = true;
            break;
        case UI_PREFS:
            g_view.screen = UI_SETTINGS;
            g_dirty = true;
            break;
        case UI_CLOCKSET:
            g_view.screen = UI_SETTINGS;
            g_dirty = true;
            break;
        case UI_GAMES:
            g_view.screen = UI_TOOLS;
            g_dirty = true;
            break;
        case UI_GALAXY:
            g_view.screen = UI_TOOLS;
            g_view.toolSel = 19;
            g_view.toolTop = 20;
            clampToolTop();
            g_dirty = true;
            break;
        case UI_CALC:
            g_view.screen = UI_TOOLS;
            g_dirty = true;
            break;
        case UI_ENUM:
            if (!g_view.enumBusy && g_view.enumPage > 0) {
                g_view.enumPage--;
                g_dirty = true;
            } else {
                syncSelectionTo(g_view.enumType, g_view.enumMac);
                g_view.screen = UI_DETAIL;
                hw::led(1);
                g_dirty = true;
            }
            break;
        case UI_HUNT:
            syncSelectionToHunt();
            g_view.screen = UI_LIST;
            refreshFilter();
            hw::led(1);
            break;
        default:
            tapFooter(0);
            break;
    }
}

// Core keys, the Gamepad and the watch buttons navigate without a screen tap:
//   D-pad          move / change filter
//   A / SELECT     open or confirm the primary action
//   X / Core L1    context action (filter, ENUM/MON, tools, spam stop)
//   B / Core R2    back (LIST -> SETTINGS, other pages -> previous)
//   BOOT           sleep on the normal UI, wake on the watch face
//   PWR            toggle scan on/off (also wakes and starts a scan)
//   Gamepad L1/L2  previous page    Gamepad R1/R2  next page (R1 also sweeps)
void handleButtons() {
    const hw::Buttons b = hw::buttons();
    static hw::Buttons prev;
    const bool up = b.up && !prev.up;
    const bool down = b.down && !prev.down;
    const bool left = b.left && !prev.left;
    const bool right = b.right && !prev.right;
    const bool ok = b.ok && !prev.ok;
    const bool back = b.back && !prev.back;
    const bool act = b.act && !prev.act;
    const bool scan = b.scan && !prev.scan;
    const bool sleepBtn = b.sleep && !prev.sleep;
    const bool prevB = b.prev && !prev.prev;
    const bool nextB = b.next && !prev.next;
    prev = b;
    const bool any = up || down || left || right || ok || back || act || scan || sleepBtn || prevB || nextB;
    if (any || b.held) g_lastActivity = millis();
    if (g_view.screen == UI_WATCHFACE) {
        if (any) {
            exitLowPower();
            if (scan) toggleScan();
        }
        return;
    }
    if (!any) return;
    if (g_view.enumBusy) return;
    if (sleepBtn) {
        if (g_view.screen == UI_GHOSTMAZE || g_view.screen == UI_GALAXY) {
            // BOOT leaves the game to the tools list; it does not sleep.
            g_view.screen = UI_TOOLS;
            g_view.toolSel = 19;
            g_view.toolTop = 20;
            clampToolTop();
            g_dirty = true;
            return;
        }
        enterLowPower();
        return;
    }
    if (scan) {
        if (g_view.screen == UI_GALAXY) {
            ui::galaxyFire();
            g_dirty = true;
            return;
        }
        if (g_view.screen == UI_SDR) toggleSdrHold();
        else if (g_view.screen != UI_GHOSTMAZE) toggleScan();
        return;
    }
    if (back) {
        pressBack();
        return;
    }

    switch (g_view.screen) {
        case UI_HUD:
            if (ok) {
                g_toolsReturn = UI_HUD;
                openToolScreen(UI_TOOLS);
            } else if (act) {
                enterSettings();
            }
            break;
        case UI_LIST:
            if (up) moveSelection(-1);
            else if (down) moveSelection(+1);
            else if (left) cycleFilter(-1);
            else if (right) cycleFilter(+1);
            else if (prevB) scrollPage(-1);
            else if (nextB) scrollPage(+1);
            else if (act) {
                cycleFilter(+1);
            }
            break;
        case UI_DETAIL:
            if (up || left || prevB) moveSelection(-1);
            else if (down || right || nextB) moveSelection(+1);
            else if (ok) detailHunt();
            else if (act) detailMonOrEnum();
            break;
        case UI_STATUS:
            if (left) cycleFilter(-1);
            else if (right) cycleFilter(+1);
            else if (ok) sweepNow(true, true);
            else if (act) {
                g_view.notice[0] = '\0';
                g_toolsReturn = UI_STATUS;
                openToolScreen(UI_TOOLS);
            }
            break;
        case UI_SETTINGS:
            if (ok || act) {
                g_view.screen = UI_PREFS;
                g_dirty = true;
            }
            break;
        case UI_PREFS:
            if (left || up) {
                ui::setTheme((ui::theme() + ui::THEME_COUNT - 1) % ui::THEME_COUNT);
                g_dirty = true;
            } else if (right || down) {
                ui::setTheme((ui::theme() + 1) % ui::THEME_COUNT);
                g_dirty = true;
            } else if (ok || act) {
                g_view.screen = UI_SETTINGS;
                g_dirty = true;
            }
            break;
        case UI_GAMES:
            if (up) {
                g_view.toolSel = 0;
                g_dirty = true;
            } else if (down) {
                g_view.toolSel = 1;
                g_dirty = true;
            } else if (ok || act) {
                startSelectedGame();
            }
            break;
        case UI_CLOCKSET:
            if (ok || act) {
                g_view.screen = UI_SETTINGS;
                g_dirty = true;
            }
            break;
        case UI_CALC:
            if (ok) {
                ui::calcPress("=");
                g_dirty = true;
            } else if (act) {
                ui::calcPress("C");
                g_dirty = true;
            }
            break;
        case UI_GHOSTMAZE:
            if (up) ui::gameInput(0, -1);
            else if (down) ui::gameInput(0, 1);
            else if (left) ui::gameInput(-1, 0);
            else if (right) ui::gameInput(1, 0);
            g_dirty = true;
            break;
        case UI_GALAXY:
            if (left) ui::galaxyInput(-1, 0);
            else if (right) ui::galaxyInput(1, 0);
            else if (ok || act) ui::galaxyFire();
            else if (up) ui::galaxyFire();
            g_dirty = true;
            break;
        case UI_TOOLS:
            if (up) {
                g_view.toolSel--;
                clampToolSelection();
            } else if (down) {
                g_view.toolSel++;
                clampToolSelection();
            } else if (left || prevB) {
                pageToolSelection(-1);
            } else if (right || nextB) {
                pageToolSelection(+1);
            } else if (act) {
                activateTool(g_view.toolSel);
            }
            break;
        case UI_SPAM:
            if (up) {
                if (g_view.spamSel > 0) {
                    g_view.spamSel--;
                    g_dirty = true;
                }
            } else if (down) {
                if (g_view.spamSel < 4) {
                    g_view.spamSel++;
                    g_dirty = true;
                }
            } else if (act) {
                blespam::stop();
                g_dirty = true;
            }
            break;
        case UI_BLEPHANTOM:
            if (ok) toggleBlePhantom();
            else if (act) {
                blephantom::runScript();
                g_dirty = true;
            }
            break;
        case UI_PHANTOM:
            if (ok) togglePhantom();
            else if (act || left) {
                phantom::cycleSsid();
                g_dirty = true;
            } else if (right) {
                phantom::cycleBssid();
                g_dirty = true;
            } else if (up || down) {
                phantom::cycleTitle();
                g_dirty = true;
            } else if (prevB || nextB) {
                phantom::cycleBssid();
                g_dirty = true;
            }
            break;
        case UI_PACKETMON:
            if (ok) togglePacketMon();
            else if (act) {
                radio::packetMonReset();
                g_dirty = true;
            }
            break;
        case UI_SDR:
            // Core SELECT/ENTER toggles HOLD (the on-screen row is removed).
            // Up/down and left/right both step the tuned frequency by 1 MHz.
            if (ok) toggleSdrHold();
            else if (up) setSdrFreqDelta(+1);
            else if (down) setSdrFreqDelta(-1);
            else if (left) setSdrFreqDelta(-1);
            else if (right) setSdrFreqDelta(+1);
            else if (act) toggleSdrHold();
            break;
        case UI_ENUM: {
            const int pages = ui::enumPages(g_view.enumText);
            if (up || left || prevB) {
                if (!g_view.enumBusy && g_view.enumPage > 0) {
                    g_view.enumPage--;
                    g_dirty = true;
                }
            } else if (down || right || nextB) {
                if (!g_view.enumBusy && g_view.enumPage + 1 < pages) {
                    g_view.enumPage++;
                    g_dirty = true;
                }
            } else if (ok) tapFooter(0);
            else if (act) tapFooter(1);
            break;
        }
        case UI_HUNT:
            if (ok) tapFooter(0);
            else if (act) tapFooter(1);
            break;
        case UI_CHANNELS:
            if (ok || act) toggleScan();
            break;
        case UI_TERMEDIT:
            if (left || up) {
                if (g_view.termPos > 0) g_view.termPos--;
                g_dirty = true;
            } else if (right || down) {
                if (g_view.termPos + 1 < ui::TERM_TEXT_MAX) g_view.termPos++;
                g_dirty = true;
            } else if (ok) {
                tapFooter(0);
            } else if (act) {
                ui::termEditCycle(g_view.termPos, +1);
                g_dirty = true;
            }
            break;
        default:
            if (up) {
                g_view.toolTop--;
                clampToolTop();
                g_dirty = true;
            } else if (down) {
                g_view.toolTop++;
                clampToolTop();
                g_dirty = true;
            } else if (left || prevB) {
                g_view.toolTop -= (g_view.screen == UI_ALERTS ? ui::alertRows() : ui::visibleRows());
                clampToolTop();
                g_dirty = true;
            } else if (right || nextB) {
                g_view.toolTop += (g_view.screen == UI_ALERTS ? ui::alertRows() : ui::visibleRows());
                clampToolTop();
                g_dirty = true;
            }
            break;
    }
}

bool isAuxListScreen(int screen) {
    return screen == UI_PROBES || screen == UI_WPS || screen == UI_SECURITY ||
           screen == UI_ALERTS || screen == UI_BLEWATCH || screen == UI_HIDDEN ||
           screen == UI_CLIENTS || screen == UI_OPENAPS || screen == UI_TWINS;
}

void swipePage(int dir) {
    if (g_view.screen == UI_LIST) {
        scrollPage(dir);
        return;
    }
    if (g_view.screen == UI_DETAIL) {
        g_view.detailPage = g_view.detailPage ? 0 : 1;
        g_dirty = true;
        return;
    }
    if (g_view.screen == UI_ENUM) {
        if (!g_view.enumBusy) {
            const int np = g_view.enumPage + dir;
            if (np >= 0 && np < ui::enumPages(g_view.enumText)) {
                g_view.enumPage = np;
                g_dirty = true;
            }
        }
        return;
    }
    if (g_view.screen == UI_TOOLS) {
        g_view.toolTop += dir * ui::toolsVisibleRows();
        clampToolTop();
        g_dirty = true;
    } else if (isAuxListScreen(g_view.screen)) {
        g_view.toolTop += dir * (g_view.screen == UI_ALERTS ? ui::alertRows() : ui::visibleRows());
        clampToolTop();
        g_dirty = true;
    }
}

void handleTouch(const hw::Touch& t) {
    if (!t.tapped && !t.swiped) return;
    g_lastActivity = millis();
    if (g_view.screen == UI_WATCHFACE) {
        exitLowPower();
        return;
    }
    if (g_view.screen == UI_GHOSTMAZE) {
        const int adx = t.dx < 0 ? -t.dx : t.dx;
        const int ady = t.dy < 0 ? -t.dy : t.dy;
        // A short drag also steers, so the player does not need a long swipe.
        if (t.swiped || adx >= 10 || ady >= 10) ui::gameInput(t.dx, t.dy);
        else ui::gameTap(t.x, t.y);
        g_dirty = true;
        return;
    }
    if (g_view.screen == UI_GALAXY) {
        const int adx = t.dx < 0 ? -t.dx : t.dx;
        // Touch starts a run or retries; playing is tilt + PWR. A drag is a fallback.
        if (t.swiped || adx >= 10) {
            ui::galaxyInput(t.dx < 0 ? -1 : 1, 0);
        } else {
            ui::galaxyTap(t.x, t.y);
        }
        g_dirty = true;
        return;
    }
    if (g_view.screen == UI_PREFS && t.swiped && ui::themeBoxAt(t.startX, t.startY)) {
        const int delta = t.dx < 0 ? 1 : -1;
        ui::setTheme((ui::theme() + delta + ui::THEME_COUNT) % ui::THEME_COUNT);
        g_dirty = true;
        return;
    }
    if (t.swiped && g_view.screen == UI_SDR) {
        // Swipe left/right tunes 1 MHz per swipe; zoom is only the footer button.
        const int adx = t.dx < 0 ? -t.dx : t.dx;
        const int ady = t.dy < 0 ? -t.dy : t.dy;
        if (adx >= ady && adx > 0) {
            setSdrFreqDelta(t.dx > 0 ? -1 : +1);
        }
        return;
    }
    if (t.swiped && g_view.screen == UI_CALC) {
        // A thumb roll on a key: use the point where the finger went down.
        const char* key = ui::calcKeyAt(t.startX, t.startY);
        if (key != nullptr) {
            ui::calcPress(key);
            g_dirty = true;
        }
        return;
    }
    if (t.swiped) {
        // Swipe up = next page, swipe down = previous page.
        if (t.dy <= -24) swipePage(+1);
        else if (t.dy >= 24) swipePage(-1);
        return;
    }
    if (!t.tapped) return;
    const int foot = ui::footerAt(t.x, t.y);
    if (foot >= 0) {
        tapFooter(foot);
        return;
    }
    if (g_view.screen == UI_DETAIL) {
        const FieldSignal* s = radio::at(g_view.sel);
        if (s != nullptr) {
            const int b = ui::detailBtnAt(t.x, t.y, ui::detailBtnCount(s->type == SIG_WIFI));
            if (b == 0) {
                detailHunt();
                return;
            }
            if (b == 1) {
                detailMonOrEnum();
                return;
            }
            if (b == 2) {
                detailScanClients();
                return;
            }
        }
        // A tap inside the signal panel switches summary and more-info pages.
        if (t.y >= ui::DETAIL_PANEL_Y && t.y < ui::DETAIL_PANEL_Y + ui::detailPanelH()) {
            g_view.detailPage = g_view.detailPage ? 0 : 1;
            g_dirty = true;
        }
        return;
    }
    // Action buttons inside tool panels (same rects as drawHudRow).
    switch (g_view.screen) {
        case UI_CHANNELS: {
            const int b = ui::hudBtnAt(t.x, t.y, ui::chanBtnY(), ui::HUD_BTN_H, 2);
            if (b == 0) toggleScan();
            else if (b == 1) {
                g_view.screen = UI_STATUS;
                g_dirty = true;
            }
            if (b >= 0) return;
            break;
        }
        case UI_PHANTOM: {
            const int b = ui::hudBtnAt(t.x, t.y, ui::phantomBtnY(), ui::HUD_BTN_H, 2);
            if (b == 0) togglePhantom();
            else if (b == 1) {
                storage::saveAllCsv(g_view.notice, sizeof g_view.notice);
                g_dirty = true;
            }
            if (b >= 0) return;
            break;
        }
        case UI_PACKETMON: {
            const int b = ui::hudBtnAt(t.x, t.y, ui::pmBtnY(), ui::HUD_BTN_H, 2);
            if (b == 0) togglePacketMon();
            else if (b == 1) {
                radio::packetMonReset();
                g_dirty = true;
            }
            if (b >= 0) return;
            break;
        }
        case UI_SPAM: {
            const int b = ui::hudBtnAt(t.x, t.y, ui::spamBtnY(), ui::spamBtnH(), 2);
            if (b == 0) {
                blespam::stop();
                g_dirty = true;
            } else if (b == 1) {
                startSpam(blespam::RANDOM);
            }
            if (b >= 0) return;
            break;
        }
        case UI_BLEPHANTOM: {
            const int b = ui::hudBtnAt(t.x, t.y, ui::blephBtnY(), ui::HUD_BTN_H, 2);
            if (b == 0) toggleBlePhantom();
            else if (b == 1) {
                blephantom::runScript();
                g_dirty = true;
            }
            if (b >= 0) return;
            break;
        }
        case UI_ALERTS: {
            const int b = ui::hudBtnAt(t.x, t.y, ui::alertBtnY(), ui::HUD_BTN_H, 1);
            if (b == 0) {
                ui::toggleAlertMode();
                g_dirty = true;
            }
            if (b >= 0) return;
            break;
        }
        case UI_TERMEDIT: {
            const int b = ui::hudBtnAt(t.x, t.y, ui::termBtnY(), ui::HUD_BTN_H, 3);
            if (b == 0) {
                if (g_view.termPos > 0) g_view.termPos--;
                g_dirty = true;
            } else if (b == 1) {
                if (g_view.termPos + 1 < ui::TERM_TEXT_MAX) g_view.termPos++;
                g_dirty = true;
            } else if (b == 2) {
                ui::termEditCycle(g_view.termPos, +1);
                g_dirty = true;
            }
            if (b >= 0) return;
            break;
        }
        default: break;
    }
    if (g_view.screen == UI_SDR) {
        // Bottom row is the footer (MAIN gold, Z 16M). Sound is the PWR button.
        if (ui::sdrTapZone(t.x, t.y) != 0) {
            setSdrFreq(ui::sdrTapFreq(t.x, g_view.sdrFreqMhz, g_view.sdrZoom));
            return;
        }
    }
    if (g_view.screen == UI_CALC) {
        const char* key = ui::calcKeyAt(t.x, t.y);
        if (key != nullptr) {
            ui::calcPress(key);
            g_dirty = true;
        }
        return;
    }
    if (g_view.screen == UI_CLOCKSET) {
        const int timeBtn = ui::timeBtnAt(t.x, t.y);
        if (timeBtn >= 0) {
            adjustWatchTime(timeBtn);
            return;
        }
        const int wb = ui::watchBrightAt(t.x, t.y);
        if (wb >= 0) {
            ui::setSleepBright((int)ui::sleepBright() + (wb == 0 ? -5 : 5));
            g_dirty = true;
            return;
        }
        const int face = ui::faceAt(t.x, t.y);
        if (face >= 0) {
            ui::setSleepFace(face);
            g_dirty = true;
            return;
        }
        const int fs = ui::fullSleepAt(t.x, t.y);
        if (fs >= 0) {
            ui::setFullSleep(fs == 1);
            g_dirty = true;
            return;
        }
        return;
    }
    if (g_view.screen == UI_SETTINGS) {
        if (ui::setupBleAt(t.x, t.y)) {
            blelink::setEnabled(!blelink::enabled());
            g_dirty = true;
            return;
        }
        if (ui::setupOpenAt(t.x, t.y)) {
            g_view.screen = UI_PREFS;
            g_dirty = true;
            return;
        }
        if (ui::setupClockAt(t.x, t.y)) {
            g_view.screen = UI_CLOCKSET;
            g_dirty = true;
            return;
        }
        if (ui::setupToolsAt(t.x, t.y)) {
            g_view.notice[0] = '\0';
            g_toolsReturn = UI_SETTINGS;
            openToolScreen(UI_TOOLS);
            return;
        }
        if (ui::setupStatusAt(t.x, t.y)) {
            g_view.screen = UI_STATUS;
            g_dirty = true;
            return;
        }
        if (ui::setupGamesAt(t.x, t.y)) {
            openToolScreen(UI_GAMES);
            return;
        }
        return;
    }
    if (g_view.screen == UI_PREFS) {
        const int orient = ui::orientAt(t.x, t.y);
        if (orient >= 0) {
            setPortraitMode(orient == 1);
            return;
        }
        if (ui::soundAt(t.x, t.y)) {
            ui::setSoundPct((ui::soundPct() >= 100) ? 0 : (uint8_t)(ui::soundPct() + 10));
            g_dirty = true;
            return;
        }
        if (ui::flipAt(t.x, t.y)) {
            ui::setFlip(!ui::flip());
            g_dirty = true;
            return;
        }
        const int br = ui::brightAt(t.x, t.y);
        if (br >= 0) {
            ui::setUiBright((int)ui::uiBright() + (br == 0 ? -5 : 5));
            g_dirty = true;
            return;
        }
        return;
    }
    if (g_view.screen == UI_LIST || g_view.screen == UI_STATUS) {
        const int chip = ui::chipAt(t.x, t.y);
        if (chip >= 0) {
            tapFilter(chip);
            return;
        }
    }
    if (g_view.screen == UI_LIST) {
        const int row = ui::rowAt(t.x, t.y);
        if (row >= 0) {
            const int index = g_view.top + row;
            if (index < radio::orderCount()) {
                g_view.sel = index;
                g_view.detailPage = 0;
                g_view.screen = UI_DETAIL;
                g_dirty = true;
            }
        }
    }
    if (g_view.screen == UI_PHANTOM) {
        const int field = ui::phantomFieldAt(t.x, t.y);
        if (field == 1) {
            phantom::cycleSsid();
            g_dirty = true;
        } else if (field == 2) {
            phantom::cycleBssid();
            g_dirty = true;
        } else if (field == 3) {
            phantom::cycleTitle();
            g_dirty = true;
        }
    }
    if (g_view.screen == UI_SPAM) {
        const int row = ui::rowAt(t.x, t.y);
        if (row >= 0 && row < 5) {
            g_view.spamSel = row;
            startSpam((blespam::Mode)(row + 1));
            return;
        }
    }
    if (g_view.screen == UI_TOOLS) {
        const int row = ui::toolsRowAt(t.x, t.y);
        if (row >= 0) {
            const int idx = g_view.toolTop + row;
            if (idx >= 0 && idx < auxItemCount(UI_TOOLS)) {
                g_view.toolSel = idx;
                activateTool(idx);
            }
        }
    }
    if (g_view.screen == UI_GAMES) {
        const int row = ui::toolsRowAt(t.x, t.y);
        if (row == 0) {
            g_view.toolSel = 0;
            startGhostMaze();
        } else if (row == 1) {
            g_view.toolSel = 1;
            startGalaxy();
        }
    }
}

}  // namespace

void setup() {
    const uint32_t t0 = millis();

    console::begin();
    sdr::begin();
    hw::begin();
    speaker::powerDown();  // amplifier stays off until a sound is played
    blelink::loadSetting();
    radio::begin();
    phantom::begin();
    Serial.printf("[SD] card %s\r\n", storage::sdReady() ? "mounted" : "absent");
    ui::begin();
    hw::setPortrait(ui::portrait());

    console::banner();

    g_boot = millis();
    g_boots = (g_boots > 100000UL) ? 1UL : g_boots + 1UL;
    // Leave the first seconds free for a host that is plugged in and polling.
    // A standalone board starts its own sweep after 8 s.
    g_lastSweep = g_boot - SWEEP_PERIOD_MS + 8000UL;
    g_view.boot = resetName();
    g_view.boots = g_boots;
    g_view.touchOk = hw::touchReady();
    g_view.batteryPct = hw::batteryPercent();

    refreshFilter();
    g_view.screen = UI_HUD;
    updateWatchClock();
    g_lastActivity = millis();
    g_lastClock = millis();
    g_dirty = true;

    // One frame before radio work: a still picture shows the screen and
    // touch calibration are alive.
    ui::render(g_view);

    Serial.printf("[APP] Watch firmware booted in %lu ms, free heap %lu KB\r\n",
                  (unsigned long)(millis() - t0), (unsigned long)(ESP.getFreeHeap() / 1024));
    Serial.flush();
}

void loop() {
    uint32_t now = millis();
    if (g_view.screen == UI_WATCHFACE) {
        // Low-power loop: only the clock, touch/keys and the AMOLED refresh
        // run here. Any serial host data wakes the normal console path.
        if (Serial.available() > 0) {
            exitLowPower();
        } else {
            if (ui::fullSleep() && now - g_lastActivity >= LOW_POWER_IDLE_MS) {
                enterBlackSleep();
                updateWatchClock();
                g_lastClock = millis();
                g_dirty = true;
                return;
            }
            if (now - g_lastClock >= 1000UL) {
                g_lastClock = now;
                updateWatchClock();
                g_dirty = true;
            }
            // Battery gauge reads wake the PMU over I2C, so poll slowly here.
            if (g_lastBatt == 0 || now - g_lastBatt >= 10000UL) {
                g_lastBatt = now ? now : 1;
                const int pct = hw::batteryPercent();
                if (pct != g_view.batteryPct) {
                    g_view.batteryPct = pct;
                    g_dirty = true;
                }
            }
            if (now - g_lastInput >= 50UL) {
                g_lastInput = now;
                // Touch is powered down in watch mode: only BOOT/PWR wake it.
                handleButtons();
            }
            // Redraw only when the clock second or the battery changes.
            // The AMOLED flush is the largest power cost in sleep mode.
            if (g_dirty && now - g_lastDraw >= 50UL) {
                g_lastDraw = now;
                g_dirty = false;
                ui::render(g_view);
            }
            syncHudView();
            blelink::tick();
            delay(20);
            return;
        }
    }
    serviceSdr();
    if (g_sdrUiActive && g_view.screen != UI_SDR) leaveSdrUi();
    pollScan();
    phantom::poll();
    radio::monitorPoll();
    blespam::poll();
    blephantom::poll();

    // Alert hits use the selected feedback: speaker beep or motor pulse.
    const uint32_t alertSerial = radio::alertSerial();
    if (g_lastAlertSerial == 0) {
        g_lastAlertSerial = alertSerial;
    } else if (alertSerial != g_lastAlertSerial) {
        g_lastAlertSerial = alertSerial;
        if (now - g_lastAlertBeep >= 400UL) {
            if (ui::alertMode() == 0) {
                if (ui::soundPct() > 0) {
                    g_lastAlertBeep = now;
                    speaker::beepAlert();
                }
            } else {
                g_lastAlertBeep = now;
                hw::vibrate(true);
                g_vibUntil = now + 180UL;
            }
        }
    }
    if (g_vibUntil != 0 && (int32_t)(now - g_vibUntil) >= 0) {
        g_vibUntil = 0;
        hw::vibrate(false);
    }

    // GHOAZE scanner spotted the player: use the same sound or vibration choice.
    const bool spotted = ui::gameSpotted();
    if (spotted && !g_lastSpotted) {
        if (ui::alertMode() == 0) {
            if (ui::soundPct() > 0) speaker::beepAlert();
        } else {
            hw::vibrate(true);
            g_vibUntil = now + 180UL;
        }
    }
    g_lastSpotted = spotted;

    updateLed(now);
    if (g_view.screen != UI_PACKETMON && radio::packetMonActive()) radio::packetMonStop();
    if (g_view.screen == UI_PACKETMON && radio::packetMonActive() &&
        now - g_lastPmRefresh >= 200UL) {
        g_lastPmRefresh = now;
        g_dirty = true;
    }
    if (phantom::active() && now - g_lastPhantomRefresh >= 500UL) {
        g_lastPhantomRefresh = now;
        g_dirty = true;
    }
    if (g_view.screen == UI_SPAM && now - g_lastSpamRefresh >= 500UL) {
        g_lastSpamRefresh = now;
        g_dirty = true;
    }
    if (g_view.screen == UI_BLEPHANTOM && now - g_lastBlePhantomRefresh >= 250UL) {
        g_lastBlePhantomRefresh = now;
        g_dirty = true;
    }
    // Keep the waterfall moving. While NFM listen runs the updates are slower
    // so the audio capture gets most of the radio time.
    if (g_view.screen == UI_SDR && !g_view.sdrHold &&
        now - g_lastSdrRefresh >= (g_view.sdrListen ? 300UL : 120UL)) {
        g_lastSdrRefresh = now;
        g_dirty = true;
    }
    // GHOST MAZE: move the player and phantoms, redraw only on a step.
    if (g_view.screen == UI_GHOSTMAZE && ui::gameTick(now)) g_dirty = true;
    if (g_view.screen == UI_GALAXY && ui::galaxyTick(now)) g_dirty = true;

    if (g_view.screen != UI_SDR && g_enumPending && g_scanPhase == SCAN_IDLE) doEnum();

    if (g_scanPhase == SCAN_IDLE && g_view.screen != UI_SDR && !g_enumPending && console::poll()) {
        // Use the loop's own timestamp: assigning a later millis() here made
        // now - g_lastHost underflow and look like a 49-day-old poll.
        g_lastHost = now;
        // A console sweep just used the radio; do not start a standalone sweep
        // behind the host right away.
        g_lastSweep = now;
        g_view.hostSeen = true;
        strncpy(g_view.lastVerb, console::lastVerb(), sizeof g_view.lastVerb - 1);
        g_view.lastVerb[sizeof g_view.lastVerb - 1] = '\0';
        refreshFilter();
        g_dirty = true;
    }

    // Phone HUD updates: counters written over BLE refresh the main screen.
    syncHudView();
    blelink::tick();

    if (g_lastBatt == 0 || now - g_lastBatt >= 2000UL) {
        g_lastBatt = now ? now : 1;
        const int pct = hw::batteryPercent();
        if (pct != g_view.batteryPct) {
            g_view.batteryPct = pct;
            g_dirty = true;
        }
    }

    if (now - g_lastInput >= 30) {
        g_lastInput = now;
        handleTouch(hw::touch());
        if (g_view.screen == UI_GHOSTMAZE) {
            // Live drag steering: while a finger is down, steer as soon as it
            // moves 12 px. Only a direction change triggers a new input.
            int16_t hdx = 0, hdy = 0;
            int dir = 0;
            if (hw::touchHeld(hdx, hdy)) {
                const int adx = hdx < 0 ? -hdx : hdx;
                const int ady = hdy < 0 ? -hdy : hdy;
                if (adx >= 12 || ady >= 12) {
                    if (adx > ady) dir = hdx < 0 ? -1 : 1;
                    else dir = hdy < 0 ? -2 : 2;
                }
            }
            if (dir != g_gameDragDir) {
                g_gameDragDir = dir;
                if (dir == -1) ui::gameInput(-1, 0);
                else if (dir == 1) ui::gameInput(1, 0);
                else if (dir == -2) ui::gameInput(0, -1);
                else if (dir == 2) ui::gameInput(0, 1);
                if (dir != 0) g_dirty = true;
            }
        } else if (g_view.screen == UI_GALAXY) {
            // PWR fires packets; holding it repeats at the shot cooldown rate.
            if (hw::pwrPressed()) {
                ui::galaxyFire();
                g_dirty = true;
            }
        }
        handleButtons();
    }

    // Keep the header clock and settings clock in step with the RTC.
    if (now - g_lastClock >= 1000UL) {
        g_lastClock = now;
        const int oldH = g_view.clockH;
        const int oldM = g_view.clockM;
        updateWatchClock();
        if (oldH != g_view.clockH || oldM != g_view.clockM) g_dirty = true;
    }

    // Standalone sweeps. A USB host poll drives its own sweeps, so the tool
    // does not spend the antenna twice behind its back. On the fox hunt page
    // the sweep repeats for the selected signal only.
    const bool hostActive = console::hostSeen() && (now - g_lastHost < 25000UL);
    // No automatic sleep on normal screens: a scan keeps running. BOOT puts
    // the watch into the watch face; only the watch face turns black by itself.
    if (g_view.screen != UI_PACKETMON && g_pmWant) g_pmWant = false;
    if (g_view.screen == UI_PACKETMON && g_pmWant && g_scanPhase == SCAN_IDLE) {
        startPacketMon();
    }
    if (g_view.scanOn && g_scanPhase == SCAN_IDLE && !hostActive && !g_enumPending &&
        g_view.screen != UI_ENUM && g_view.screen != UI_SDR && !g_sdrUiActive &&
        !phantom::active() && !blespam::isRunning() && !blephantom::isRunning() &&
        radio::streamMode() == 0 && !radio::packetMonActive() && !g_pmWant) {
        if (g_view.screen == UI_HUNT) {
            if (now - g_lastSweep >= 250UL) startHuntSweep();
        } else if (now - g_lastSweep >= SWEEP_PERIOD_MS) {
            sweepNow(true, true);
        }
    }

    const uint32_t drawGap = (g_view.screen == UI_GALAXY) ? 33UL : 50UL;
    if (g_dirty && now - g_lastDraw >= drawGap) {
        g_lastDraw = now;
        g_dirty = false;
        g_view.uptimeS = (now - g_boot) / 1000UL;
        g_view.heapKb = ESP.getFreeHeap() / 1024;
        g_view.lastHostAgoS = (now - g_lastHost) / 1000UL;
        ui::render(g_view);
    }

    if (g_view.screen == UI_SDR && g_sdrUiActive && g_view.sdrListen) {
        // Keep the NFM capture loop tight so the I2S DMA queue stays fed.
        yield();
    } else {
        delay(4);
    }
}
