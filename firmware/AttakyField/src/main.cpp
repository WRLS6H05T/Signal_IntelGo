// Signal IntelGo Field - the handheld end of the Signal_IntelGo app.
//
// A field tool built for the Attaky Core: it sweeps Wi-Fi and BLE, shows what
// it hears on the Core's own screen, and hands the same findings to the phone
// over the USB-C cable the Core already uses for its console.
//
// Hardware this needs:
//
//   Core: ESP32 1.0        required - screen, buttons, radios
//   Power: Standard Cell   optional - battery level; USB runs it without one
//   Control: Gamepad       optional - D-pad/ABXY navigate alongside the Core keys
//   Control: Keyboard      never read; it can stay attached and ignored
//
// Nothing here requires a module beyond the Core. Every module is probed, and
// a missing one removes a line from the status screen, not a way to use the
// tool: the Core's eight buttons and the screen are the whole interface.

#include <Arduino.h>
#include <esp_attr.h>
#include <esp_system.h>

#include "blelink.h"
#include "board.h"
#include "console.h"
#include "hw.h"
#include "radio.h"
#include "ui.h"

namespace {

UiView g_view;

// Survives a reset, so the status page can say whether the board is restarting
// underneath the user. Cold boot leaves garbage here, hence the sanity check.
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
uint32_t g_lastPower = 0;
uint32_t g_lastSweep = 0;
uint32_t g_lastHost = 0;
uint32_t g_boot = 0;

struct Buttons {
    bool up = false, down = false, left = false, right = false;
    bool enter = false, back = false, filter = false, rescan = false;
};

Buttons g_prev;

Buttons readButtons() {
    const hw::Keys k = hw::keys();
    const hw::Gamepad g = hw::gamepad();
    Buttons b;
    b.up = k.up || g.up;
    b.down = k.down || g.down;
    b.left = k.left || g.left;
    b.right = k.right || g.right;
    // ENTER has three independent sources on purpose: the expander keys, the
    // BOOT pin on the MCU itself, and a tap on the panel. One dead path is not
    // an unusable tool.
    b.enter = k.enter || g.a || hw::bootPressed() || hw::touchTapped();
    b.back = k.r2 || g.b;
    b.filter = k.l1 || g.x;
    // A Core has no R1: its top-right shoulder is R2, and R2 is BACK. The
    // short press of POWER is the only free button left for a sweep.
    b.rescan = k.pwr || g.r1 || g.y;
    return b;
}

void clampSelection() {
    const int n = radio::orderCount();
    if (n == 0) {
        g_view.sel = 0;
        g_view.top = 0;
        return;
    }
    if (g_view.sel >= n) g_view.sel = n - 1;
    if (g_view.sel < 0) g_view.sel = 0;
    // Keep the selection on screen: the list scrolls under a fixed window
    // rather than the window following a free cursor.
    if (g_view.sel < g_view.top) g_view.top = g_view.sel;
    if (g_view.sel >= g_view.top + 7) g_view.top = g_view.sel - 6;
}

void moveSelection(int delta) {
    const int n = radio::orderCount();
    if (n == 0) return;
    g_view.sel += delta;
    clampSelection();
    g_dirty = true;
}

void refreshFilter() {
    radio::sortFor(g_view.filter);
    clampSelection();
    g_dirty = true;
}

void sweepNow(bool wifi, bool ble) {
    g_view.scanning = true;
    g_dirty = true;
    hw::led(4);
    if (wifi) radio::wifiSweep();
    if (ble) radio::bleSweep(3000);
    g_view.scanning = false;
    refreshFilter();
    g_lastSweep = millis();
    hw::led(1);
    g_dirty = true;
}

void updatePower() {
    static int lastDuty = -1;
    int pct = -1;
    float volts = 0.0f;
    const bool ok = hw::battery(pct, volts);
    if (ok) {
        if (pct != g_view.batteryPct) g_dirty = true;
        g_view.batteryPct = pct;
        g_view.volts = volts;
        // A low reading is only believable when the voltage agrees with it: a
        // gauge that says 0 % at 4.0 V has not learned the pack yet, and a red
        // LED on a healthy battery reads as a fault.
        const bool low = pct <= 15 && volts < 3.5f;
        hw::led(low ? 3 : 1);
        const int duty = low ? 45 : 100;
        if (duty != lastDuty) {
            lastDuty = duty;
            ui::backlight((uint8_t)duty);
        }
    } else {
        if (g_view.batteryPct != -1) g_dirty = true;
        g_view.batteryPct = -1;
        hw::led(1);
        if (lastDuty != 100) {
            lastDuty = 100;
            ui::backlight(100);
        }
    }
}

void handleEdges(const Buttons& b) {
    const bool up = b.up && !g_prev.up;
    const bool down = b.down && !g_prev.down;
    const bool left = b.left && !g_prev.left;
    const bool right = b.right && !g_prev.right;
    const bool enter = b.enter && !g_prev.enter;
    const bool back = b.back && !g_prev.back;
    const bool filter = b.filter && !g_prev.filter;
    const bool rescan = b.rescan && !g_prev.rescan;
    g_prev = b;

    if (back) {
        if (g_view.screen == UI_DETAIL) {
            g_view.screen = UI_LIST;
            g_dirty = true;
        }
        return;
    }

    if (enter && g_view.screen == UI_LIST) {
        // An empty list is not a dead button: the only useful action there is a
        // sweep, so ENTER starts one instead of doing nothing.
        if (radio::orderCount() == 0) {
            sweepNow(true, true);
        } else {
            g_view.screen = UI_DETAIL;
            g_dirty = true;
        }
        return;
    }

    if (filter) {
        // ALL -> WIFI -> BLE -> ALL. A filter is a view of the same table, so
        // switching it never starts a sweep.
        g_view.filter = (g_view.filter + 1) % 3;
        refreshFilter();
        return;
    }

    if (rescan) {
        sweepNow(true, true);
        return;
    }

    if (up) moveSelection(-1);
    if (down) moveSelection(+1);

    if (left || right) {
        if (g_view.screen == UI_DETAIL) {
            moveSelection(left ? -1 : +1);
        } else {
            g_view.screen = (g_view.screen == UI_STATUS) ? UI_LIST : UI_STATUS;
            g_dirty = true;
        }
    }
}

}  // namespace

void setup() {
    const uint32_t t0 = millis();

    console::begin();
    hw::begin();
    radio::begin();
    blelink::begin();
    ui::begin();

    // The banner is what tells the app which family this board is; printing it
    // before the first sweep means a phone that plugs in mid-cycle still
    // identifies the tool instead of filing it as an unidentified ESP32.
    console::banner();

    g_boot = millis();
    g_boots = (g_boots > 100000UL) ? 1UL : g_boots + 1UL;
    // The first standalone sweep starts about a second after boot rather than
    // a full period later, so the list is not empty while the tool is opened.
    g_lastSweep = g_boot - SWEEP_PERIOD_MS + 1000UL;
    g_view.boot = resetName();
    g_view.boots = g_boots;
    g_view.gamepad = hw::gamepad().present;
    g_view.cell = hw::cellPresent();
    g_view.keyboard = hw::keyboardPresent();
    g_view.heapKb = ESP.getFreeHeap() / 1024;

    refreshFilter();
    updatePower();
    g_view.screen = UI_LIST;
    g_dirty = true;

    // One frame before any radio work: if the panel and its backlight are
    // healthy this is a still picture, which is also the fastest way to tell a
    // display fault from a radio fault when the tool is first powered on.
    ui::render(g_view);

    Serial.printf("[APP] booted in %lu ms, free heap %lu KB\r\n", (unsigned long)(millis() - t0),
                  (unsigned long)g_view.heapKb);
    Serial.flush();
}

void loop() {
    const uint32_t now = millis();

    // The host's verbs come first: a poll that arrives while the UI is drawing
    // would otherwise wait a whole frame for a reply.
    if (console::poll()) {
        g_lastHost = millis();
        g_view.hostSeen = true;
        strncpy(g_view.lastVerb, console::lastVerb(), sizeof g_view.lastVerb - 1);
        g_view.lastVerb[sizeof g_view.lastVerb - 1] = '\0';
        refreshFilter();
        g_dirty = true;
    }

    if (now - g_lastInput >= 30) {
        g_lastInput = now;
        const Buttons b = readButtons();
        // Held state is published for the status page, not for the actions:
        // seeing which key the expander reports is what separates a module that
        // is not answering from one whose action had nothing to act on.
        const uint8_t mask = (uint8_t)((b.up ? 1u : 0u) | (b.down ? 2u : 0u) |
                                       (b.left ? 4u : 0u) | (b.right ? 8u : 0u) |
                                       (b.enter ? 16u : 0u) | (b.filter ? 32u : 0u) |
                                       (b.rescan ? 64u : 0u) | (b.back ? 128u : 0u));
        const uint8_t raw = hw::keysRaw();
        if (mask != g_view.keys || raw != g_view.keysRaw) {
            g_view.keys = mask;
            g_view.keysRaw = raw;
            if (g_view.screen == UI_STATUS) g_dirty = true;
        }
        handleEdges(b);
    }

    if (now - g_lastPower >= 5000) {
        g_lastPower = now;
        updatePower();
    }

    // Standalone sweeps. A host that polled in the last 25 s is already
    // driving the radio with scanap/blescan; sweeping behind its back would
    // spend the same antenna twice and cut its listing short.
    const bool hostActive = console::hostSeen() && (now - g_lastHost < 25000UL);
    if (!hostActive && now - g_lastSweep >= SWEEP_PERIOD_MS) {
        sweepNow(true, true);
    }

    // The wireless carrier sends the same dump a cable poll would have shown.
    blelink::tick();

    // A phone can subscribe while the screen is otherwise still, and APP LINK
    // is the only place the tool says so: sample it outside the redraw gate.
    const bool bleUp = blelink::subscribed();
    if (bleUp != g_view.ble) {
        g_view.ble = bleUp;
        g_dirty = true;
    }

    if (g_dirty && now - g_lastDraw >= 200) {
        g_lastDraw = now;
        g_dirty = false;
        g_view.uptimeS = (now - g_boot) / 1000UL;
        g_view.heapKb = ESP.getFreeHeap() / 1024;
        g_view.lastHostAgoS = (now - g_lastHost) / 1000UL;
        g_view.gamepad = hw::gamepad().present;
        ui::render(g_view);
    }

    delay(4);
}
