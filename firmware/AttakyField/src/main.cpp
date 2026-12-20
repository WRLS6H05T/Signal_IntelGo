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
#include "blespam.h"
#include "console.h"
#include "hw.h"
#include "phantom.h"
#include "radio.h"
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

void moveSelection(int delta) {
    const int n = radio::orderCount();
    if (n == 0) return;
    const int before = g_view.sel;
    g_view.sel += delta;
    clampSelection();
    if (g_view.sel != before) g_dirty = true;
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
        g_scanEstMs = 800UL;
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
    g_view.enumBusy = true;
    snprintf(g_view.enumText, sizeof g_view.enumText,
             "Waiting for the current sweep to finish...\nGATT enumeration starts next.");
    g_enumPending = true;
    g_dirty = true;
}

void sweepNow(bool wifi, bool ble) {
    if (g_scanPhase != SCAN_IDLE || (!wifi && !ble)) return;
    if (radio::packetMonActive()) radio::packetMonStop();
    if (phantom::active()) phantom::stop();
    if (blespam::isRunning()) blespam::stop();
    if (radio::streamMode() != 0) radio::streamSet(0);
    g_view.scanning = true;
    g_view.scanProgress = 0;
    g_scanStartMs = millis();
    g_scanEstMs = (wifi ? 2600UL : 0UL) + (ble ? 5000UL : 0UL);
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

void tapFilter(int index) {
    if (index < 0 || index >= ui::CHIP_COUNT) return;
    g_view.filter = index;
    g_view.screen = UI_LIST;
    refreshFilter();
}

int auxItemCount(int screen) {
    if (screen == UI_TOOLS) return 10;
    if (screen == UI_ALERTS) return radio::alertCount();
    int n = 0;
    for (int i = 0; i < radio::tableCount(); i++) {
        const FieldSignal* s = radio::tableAt(i);
        if (s == nullptr) continue;
        if (screen == UI_PROBES && s->type == SIG_WIFI_CLIENT && s->probes > 0) n++;
        else if (screen == UI_WPS && s->type == SIG_WIFI && (s->wps & 1)) n++;
        else if (screen == UI_SECURITY && s->type == SIG_WIFI) n++;
    }
    return n;
}

void clampToolTop() {
    if (g_view.screen == UI_CHANNELS || g_view.screen == UI_PHANTOM) return;
    const int count = auxItemCount(g_view.screen);
    const int rows = ui::visibleRows();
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

void startPacketMon() {
    if (g_scanPhase != SCAN_IDLE) {
        g_pmWant = true;
        return;
    }
    if (phantom::active()) phantom::stop();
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
    if (radio::streamMode() != 0) radio::streamSet(0);
    if (radio::packetMonActive()) radio::packetMonStop();
    blespam::start(m);
    g_view.notice[0] = '\0';
    g_dirty = true;
}

void tapFooter(int slot) {
    if (slot < 0 || slot >= ui::footerCount()) return;

    if (g_view.screen == UI_ENUM) {
        if (slot == 0) {
            g_enumPending = false;
            g_view.enumBusy = false;
            syncSelectionTo(g_view.enumType, g_view.enumMac);
            g_view.screen = UI_DETAIL;
            hw::led(1);
            g_dirty = true;
        } else if (slot == 1) {
            if (!g_view.enumBusy && g_view.enumPage > 0) {
                g_view.enumPage--;
                g_dirty = true;
            }
        } else if (slot == 2) {
            if (!g_view.enumBusy && g_view.enumPage + 1 < ui::enumPages(g_view.enumText)) {
                g_view.enumPage++;
                g_dirty = true;
            }
        } else {
            g_enumPending = false;
            g_view.enumBusy = false;
            syncSelectionTo(g_view.enumType, g_view.enumMac);
            g_view.screen = UI_LIST;
            hw::led(1);
            g_dirty = true;
        }
        return;
    }

    if (g_view.screen == UI_HUNT) {
        if (slot == 0) {
            syncSelectionToHunt();
            g_view.screen = UI_DETAIL;
            hw::led(1);
            g_dirty = true;
        } else if (slot == 1) {
            syncSelectionToHunt();
            g_view.screen = UI_LIST;
            hw::led(1);
            g_dirty = true;
        } else if (slot == 2) {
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
            moveSelection(-1);
        } else if (slot == 1) {
            moveSelection(+1);
        } else if (slot == 2) {
            g_view.screen = UI_LIST;
            refreshFilter();
        } else if (slot == 3) {
            startHunt();
        } else if (slot == 4) {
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
        return;
    }

    if (g_view.screen == UI_STATUS) {
        if (slot == 0) {
            sweepNow(true, true);
        } else if (slot == 1) {
            g_view.screen = UI_SETTINGS;
            g_dirty = true;
        } else if (slot == 2) {
            g_view.notice[0] = '\0';
            g_toolsReturn = UI_STATUS;
            openToolScreen(UI_TOOLS);
        } else {
            g_view.screen = UI_LIST;
            refreshFilter();
        }
        return;
    }

    if (g_view.screen == UI_TOOLS) {
        if (slot == 0) {
            g_view.screen = g_toolsReturn;
            g_dirty = true;
        } else if (slot == 1) {
            g_view.toolTop -= ui::visibleRows();
            clampToolTop();
            g_dirty = true;
        } else if (slot == 2) {
            g_view.toolTop += ui::visibleRows();
            clampToolTop();
            g_dirty = true;
        } else {
            g_view.screen = UI_LIST;
            refreshFilter();
        }
        return;
    }

    if (g_view.screen == UI_PACKETMON) {
        if (slot == 0) {
            g_pmWant = false;
            radio::packetMonStop();
            if (g_pmReturn == UI_DETAIL) {
                syncSelectionTo(g_pmType, g_pmMac);
                g_view.screen = UI_DETAIL;
            } else {
                g_view.screen = UI_TOOLS;
                g_view.toolTop = 0;
            }
            g_dirty = true;
        } else if (slot == 1) {
            if (radio::packetMonActive()) {
                g_pmWant = false;
                radio::packetMonStop();
            } else {
                startPacketMon();
            }
            g_dirty = true;
        } else if (slot == 2) {
            radio::packetMonReset();
            g_dirty = true;
        } else {
            g_pmWant = false;
            radio::packetMonStop();
            g_view.screen = UI_LIST;
            refreshFilter();
        }
        return;
    }

    if (g_view.screen == UI_CHANNELS) {
        if (slot == 0) {
            g_view.screen = UI_TOOLS;
            g_view.toolTop = 0;
            g_dirty = true;
        } else if (slot == 1) {
            sweepNow(true, true);
        } else if (slot == 2) {
            g_view.screen = UI_STATUS;
            g_dirty = true;
        } else {
            g_view.screen = UI_LIST;
            refreshFilter();
        }
        return;
    }

    if (g_view.screen == UI_PROBES || g_view.screen == UI_WPS ||
        g_view.screen == UI_SECURITY || g_view.screen == UI_ALERTS) {
        if (slot == 0) {
            g_view.screen = UI_TOOLS;
            g_view.toolTop = 0;
            g_dirty = true;
        } else if (slot == 1) {
            g_view.toolTop -= ui::visibleRows();
            clampToolTop();
            g_dirty = true;
        } else if (slot == 2) {
            g_view.toolTop += ui::visibleRows();
            clampToolTop();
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
        } else if (slot == 1) {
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
        } else if (slot == 2) {
            storage::saveAllCsv(g_view.notice, sizeof g_view.notice);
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
        } else if (slot == 1) {
            blespam::stop();
            g_dirty = true;
        } else if (slot == 2) {
            startSpam(blespam::RANDOM);
        } else {
            g_view.screen = UI_LIST;
            refreshFilter();
        }
        return;
    }

    if (g_view.screen == UI_SETTINGS) {
        if (slot == 0) {
            sweepNow(true, true);
        } else if (slot == 1) {
            g_view.screen = UI_LIST;
            refreshFilter();
        } else if (slot == 2) {
            g_view.screen = UI_STATUS;
            g_dirty = true;
        } else {
            setPortraitMode(!ui::portrait());
        }
        return;
    }

    if (slot == 0) {
        sweepNow(true, true);
    } else if (slot == 1) {
        scrollPage(-1);
    } else if (slot == 2) {
        scrollPage(+1);
    } else {
        g_view.screen = UI_SETTINGS;
        g_dirty = true;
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
    const int rows = ui::visibleRows();
    if (g_view.toolSel < g_view.toolTop) g_view.toolTop = g_view.toolSel;
    if (g_view.toolSel >= g_view.toolTop + rows) g_view.toolTop = g_view.toolSel - rows + 1;
    clampToolTop();
    g_dirty = true;
}

void pageToolSelection(int direction) {
    const int rows = ui::visibleRows();
    const int count = auxItemCount(UI_TOOLS);
    g_view.toolTop += direction * rows;
    clampToolTop();
    if (g_view.toolSel < g_view.toolTop) g_view.toolSel = g_view.toolTop;
    if (g_view.toolSel >= g_view.toolTop + rows) g_view.toolSel = g_view.toolTop + rows - 1;
    if (g_view.toolSel >= count) g_view.toolSel = count - 1;
    if (g_view.toolSel < 0) g_view.toolSel = 0;
    g_dirty = true;
}

void activateTool(int idx) {
    switch (idx) {
        case 0: openToolScreen(UI_CHANNELS); break;
        case 1: openToolScreen(UI_PROBES); break;
        case 2: openToolScreen(UI_WPS); break;
        case 3: openToolScreen(UI_SECURITY); break;
        case 4: openToolScreen(UI_ALERTS); break;
        case 5: openToolScreen(UI_PHANTOM); break;
        case 6:
            storage::saveAllCsv(g_view.notice, sizeof g_view.notice);
            g_dirty = true;
            break;
        case 7:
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
        case 8:
            g_pmFiltered = false;
            g_pmReturn = UI_TOOLS;
            openToolScreen(UI_PACKETMON);
            startPacketMon();
            break;
        case 9:
            openToolScreen(UI_SPAM);
            break;
        default: break;
    }
}

void pressBack() {
    switch (g_view.screen) {
        case UI_LIST:
            g_view.screen = UI_SETTINGS;
            g_dirty = true;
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
            g_view.screen = UI_LIST;
            refreshFilter();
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

// Core keys, the Gamepad and BOOT all navigate without a screen tap:
//   D-pad          move / change filter
//   A / SELECT / BOOT   open or confirm the primary action
//   X / Core L1    context action (filter, ENUM/MON, tools, spam stop)
//   B / Core R2    back (LIST -> SETTINGS, other pages -> previous)
//   Y / R1 / POWER sweep both radios now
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
    const bool prevB = b.prev && !prev.prev;
    const bool nextB = b.next && !prev.next;
    prev = b;
    if (!(up || down || left || right || ok || back || act || scan || prevB || nextB)) return;
    if (g_view.enumBusy) return;
    if (scan) {
        sweepNow(true, true);
        return;
    }
    if (back) {
        pressBack();
        return;
    }

    switch (g_view.screen) {
        case UI_LIST:
            if (up) moveSelection(-1);
            else if (down) moveSelection(+1);
            else if (left) cycleFilter(-1);
            else if (right) cycleFilter(+1);
            else if (prevB) scrollPage(-1);
            else if (nextB) scrollPage(+1);
            else if (ok) {
                if (radio::orderCount() == 0) sweepNow(true, true);
                else {
                    g_view.screen = UI_DETAIL;
                    g_dirty = true;
                }
            } else if (act) {
                cycleFilter(+1);
            }
            break;
        case UI_DETAIL:
            if (up || left || prevB) moveSelection(-1);
            else if (down || right || nextB) moveSelection(+1);
            else if (ok) tapFooter(3);
            else if (act) tapFooter(4);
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
            if (left || up) {
                ui::setTheme((ui::theme() + ui::THEME_COUNT - 1) % ui::THEME_COUNT);
                g_dirty = true;
            } else if (right || down) {
                ui::setTheme((ui::theme() + 1) % ui::THEME_COUNT);
                g_dirty = true;
            } else if (ok) {
                setPortraitMode(!ui::portrait());
            } else if (act) {
                g_view.notice[0] = '\0';
                g_toolsReturn = UI_SETTINGS;
                openToolScreen(UI_TOOLS);
            }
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
            } else if (ok || act) {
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
            } else if (ok) {
                startSpam((blespam::Mode)(g_view.spamSel + 1));
            } else if (act) {
                blespam::stop();
                g_dirty = true;
            }
            break;
        case UI_PHANTOM:
            if (ok) tapFooter(1);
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
            if (ok) tapFooter(1);
            else if (act) tapFooter(2);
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
            else if (act) tapFooter(3);
            break;
        }
        case UI_HUNT:
            if (ok) tapFooter(0);
            else if (act) tapFooter(2);
            break;
        case UI_CHANNELS:
            if (ok || act) tapFooter(1);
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
                g_view.toolTop -= ui::visibleRows();
                clampToolTop();
                g_dirty = true;
            } else if (right || nextB) {
                g_view.toolTop += ui::visibleRows();
                clampToolTop();
                g_dirty = true;
            }
            break;
    }
}

void handleTouch(const hw::Touch& t) {
    if (!t.tapped) return;
    const int foot = ui::footerAt(t.x, t.y);
    if (foot >= 0) {
        tapFooter(foot);
        return;
    }
    if (g_view.screen == UI_SETTINGS) {
        const int theme = ui::themeAt(t.x, t.y);
        if (theme >= 0) {
            ui::setTheme(theme);
            g_dirty = true;
            return;
        }
        const int orient = ui::orientAt(t.x, t.y);
        if (orient >= 0) {
            setPortraitMode(orient == 1);
            return;
        }
        if (ui::toolsAt(t.x, t.y)) {
            g_view.notice[0] = '\0';
            g_toolsReturn = UI_SETTINGS;
            openToolScreen(UI_TOOLS);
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
        const int row = ui::rowAt(t.x, t.y);
        if (row >= 0) {
            const int idx = g_view.toolTop + row;
            if (idx >= 0 && idx < auxItemCount(UI_TOOLS)) {
                g_view.toolSel = idx;
                activateTool(idx);
            }
        }
    }
}

}  // namespace

void setup() {
    const uint32_t t0 = millis();

    console::begin();
    hw::begin();
    radio::begin();
    phantom::begin();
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
    g_view.screen = UI_LIST;
    g_dirty = true;

    // One frame before radio work: a still picture shows the screen and
    // touch calibration are alive.
    ui::render(g_view);

    Serial.printf("[APP] Attaky firmware booted in %lu ms, free heap %lu KB\r\n",
                  (unsigned long)(millis() - t0), (unsigned long)(ESP.getFreeHeap() / 1024));
    Serial.flush();
}

void loop() {
    uint32_t now = millis();
    pollScan();
    phantom::poll();
    radio::monitorPoll();
    blespam::poll();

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

    if (g_enumPending && g_scanPhase == SCAN_IDLE) doEnum();

    if (g_scanPhase == SCAN_IDLE && !g_enumPending && console::poll()) {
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
        handleButtons();
    }

    // Standalone sweeps. A USB host poll drives its own sweeps, so the tool
    // does not spend the antenna twice behind its back. On the fox hunt page
    // the sweep repeats for the selected signal only.
    const bool hostActive = console::hostSeen() && (now - g_lastHost < 25000UL);
    if (g_view.screen != UI_PACKETMON && g_pmWant) g_pmWant = false;
    if (g_view.screen == UI_PACKETMON && g_pmWant && g_scanPhase == SCAN_IDLE) {
        startPacketMon();
    }
    if (g_scanPhase == SCAN_IDLE && !hostActive && !g_enumPending &&
        g_view.screen != UI_ENUM && !phantom::active() && !blespam::isRunning() &&
        radio::streamMode() == 0 && !radio::packetMonActive() && !g_pmWant) {
        if (g_view.screen == UI_HUNT) {
            if (now - g_lastSweep >= 250UL) startHuntSweep();
        } else if (now - g_lastSweep >= SWEEP_PERIOD_MS) {
            sweepNow(true, true);
        }
    }

    if (g_dirty && now - g_lastDraw >= 50) {
        g_lastDraw = now;
        g_dirty = false;
        g_view.uptimeS = (now - g_boot) / 1000UL;
        g_view.heapKb = ESP.getFreeHeap() / 1024;
        g_view.lastHostAgoS = (now - g_lastHost) / 1000UL;
        ui::render(g_view);
    }

    delay(4);
}
