#include "ui.h"

#include <Arduino.h>
#include <TFT_eSPI.h>
#include <stdio.h>
#include <string.h>

#include "board.h"
#include "radio.h"

namespace {

TFT_eSPI tft;

constexpr uint16_t BG = 0x0000;
constexpr uint16_t FG = 0xFFFF;
constexpr uint16_t DIM = 0x8C71;
constexpr uint16_t CYAN = 0x07FF;
constexpr uint16_t AMBER = 0xFD20;
constexpr uint16_t RED = 0xF800;
constexpr uint16_t GREEN = 0x3E68;
constexpr uint16_t HEAD = 0x10A2;
constexpr uint16_t SELBG = 0x02E8;

constexpr int W = 320;
constexpr int H = 240;
constexpr int HEAD_H = 22;
constexpr int CHIP_Y = 24;
constexpr int CHIP_H = 18;
constexpr int LIST_Y = 46;
constexpr int ROW_H = 24;
constexpr int ROWS = 7;

void text(int font, int x, int y, uint16_t fg, uint16_t bg, const char* s) {
    tft.setTextFont(font);
    tft.setTextColor(fg, bg);
    tft.setTextDatum(TL_DATUM);
    tft.drawString(s, x, y);
}

void textRight(int font, int x, int y, uint16_t fg, uint16_t bg, const char* s) {
    tft.setTextFont(font);
    tft.setTextColor(fg, bg);
    tft.setTextDatum(TR_DATUM);
    tft.drawString(s, x, y);
    tft.setTextDatum(TL_DATUM);
}

/** Copies at most [maxChars] characters, so a long SSID cannot run into the RSSI. */
void clip(char* dst, size_t cap, const char* src, size_t maxChars) {
    if (src == nullptr) src = "";
    size_t n = strlen(src);
    if (n > maxChars) n = maxChars;
    if (n >= cap) n = cap - 1;
    memcpy(dst, src, n);
    dst[n] = '\0';
}

void header(const UiView& v) {
    tft.fillRect(0, 0, W, HEAD_H, HEAD);
    text(2, 6, 3, FG, HEAD, "SIGNAL INTELGO");
    char b[16];
    if (v.batteryPct >= 0) {
        snprintf(b, sizeof b, "%d%%", v.batteryPct);
        textRight(2, W - 6, 3, v.batteryPct <= 15 ? RED : GREEN, HEAD, b);
    } else {
        textRight(2, W - 6, 3, DIM, HEAD, "USB");
    }
}

void chips(const UiView& v) {
    const char* names[3] = {"ALL", "WIFI", "BLE"};
    const int counts[3] = {radio::wifiCount() + radio::bleCount(), radio::wifiCount(),
                           radio::bleCount()};
    for (int i = 0; i < 3; i++) {
        const int x = 4 + i * 104;
        const bool on = (v.filter == i);
        tft.fillRect(x, CHIP_Y, 100, CHIP_H, on ? CYAN : HEAD);
        char s[20];
        snprintf(s, sizeof s, "%s %d", names[i], counts[i]);
        tft.setTextFont(1);
        tft.setTextColor(on ? BG : DIM, on ? CYAN : HEAD);
        tft.setTextDatum(TC_DATUM);
        tft.drawString(s, x + 50, CHIP_Y + 5);
        tft.setTextDatum(TL_DATUM);
    }
}

void footer(const UiView& v) {
    tft.fillRect(0, H - 24, W, 24, HEAD);
    if (v.scanning) {
        text(1, 6, H - 21, AMBER, HEAD, "SWEEPING...");
        text(1, 6, H - 11, DIM, HEAD, "the list keeps the last complete sweep");
        return;
    }
    text(1, 6, H - 21, 0xBDF7, HEAD, "UP/DOWN move   ENTER detail   L1 filter");
    text(1, 6, H - 11, 0xBDF7, HEAD, "LEFT/RIGHT screen   R1 rescan   R2 back");
}

int rssiBarWidth(int8_t rssi) {
    // -100 dBm empty, -30 dBm full. Anything outside is clamped.
    int dbm = rssi;
    if (dbm < -100) dbm = -100;
    if (dbm > -30) dbm = -30;
    return (dbm + 100) * 308 / 70;
}

void drawList(const UiView& v) {
    tft.fillRect(0, LIST_Y, W, H - 24 - LIST_Y, BG);
    const int n = radio::orderCount();
    if (n == 0) {
        text(2, 8, LIST_Y + 30, DIM, BG, v.scanning ? "first sweep running" : "no signals yet");
        text(1, 8, LIST_Y + 56, DIM, BG, "R1 sweeps now; the tool also sweeps every 15 s");
        return;
    }

    for (int row = 0; row < ROWS; row++) {
        const int index = v.top + row;
        if (index >= n) break;
        const FieldSignal* s = radio::at(index);
        if (s == nullptr) break;

        const int y = LIST_Y + row * ROW_H;
        const bool on = (index == v.sel);
        const uint16_t bg = on ? SELBG : BG;
        if (on) tft.fillRect(0, y, W, ROW_H, SELBG);

        // Type tag, one character, so the row keeps its width for the name.
        text(1, 3, y + 3, s->type == SIG_WIFI ? CYAN : AMBER, bg, s->type == SIG_WIFI ? "W" : "B");

        char name[25];
        const char* shown = s->name[0] != '\0' ? s->name : "(no name)";
        clip(name, sizeof name, shown, 23);
        text(2, 14, y + 1, on ? FG : (s->name[0] ? FG : DIM), bg, name);

        char rssi[10];
        snprintf(rssi, sizeof rssi, "%d", (int)s->rssi);
        textRight(2, W - 6, y + 1, on ? FG : (s->rssi > -70 ? FG : DIM), bg, rssi);

        char sub[72];
        if (s->type == SIG_WIFI) {
            snprintf(sub, sizeof sub, "ch %u  %s  %s  %ux", (unsigned)s->channel,
                     radio::bandLabel(s->channel), radio::authLabel(s->auth), (unsigned)s->seen);
        } else if (s->vendor[0] != '\0' || s->kind[0] != '\0') {
            snprintf(sub, sizeof sub, "%s%s%s  %s  %ux", s->vendor,
                     (s->vendor[0] && s->kind[0]) ? " / " : "", s->kind,
                     s->addrType == 0 ? "public" : "random", (unsigned)s->seen);
        } else {
            char mac[18];
            radio::formatMac(s->mac, mac);
            snprintf(sub, sizeof sub, "%s  %s  %ux", mac, s->addrType == 0 ? "public" : "random",
                     (unsigned)s->seen);
        }
        clip(name, sizeof name, sub, 50);
        text(1, 14, y + 16, on ? FG : DIM, bg, name);
    }
}

void drawDetail(const UiView& v) {
    const FieldSignal* s = radio::at(v.sel);
    tft.fillRect(0, HEAD_H, W, H - 24 - HEAD_H, BG);
    if (s == nullptr) {
        text(2, 8, 40, DIM, BG, "nothing selected");
        return;
    }

    char buf[80];
    char line[48];
    const char* shown = s->name[0] != '\0' ? s->name : "(no name)";
    clip(buf, sizeof buf, shown, 17);
    text(4, 6, LIST_Y + 4, FG, BG, buf);

    char mac[18];
    radio::formatMac(s->mac, mac);

    // Everything below the name starts under the chip row (LIST_Y), so the
    // detail page never draws through the filter chips.
    int y = 82;
    snprintf(buf, sizeof buf, "%s / %s", s->type == SIG_WIFI ? "WIFI" : "BLE",
             s->type == SIG_WIFI ? radio::bandLabel(s->channel)
                                 : (s->addrType == 0 ? "public" : "random"));
    text(2, 6, y, CYAN, BG, buf);

    y += 20;
    text(2, 6, y, FG, BG, mac);

    y += 20;
    snprintf(buf, sizeof buf, "RSSI %d dBm   peak %d", (int)s->rssi, (int)s->peak);
    text(2, 6, y, FG, BG, buf);

    y += 20;
    if (s->type == SIG_WIFI) {
        snprintf(buf, sizeof buf, "channel %u   %s", (unsigned)s->channel,
                 radio::authLabel(s->auth));
    } else if (s->vendor[0] != '\0' || s->kind[0] != '\0') {
        snprintf(buf, sizeof buf, "%s%s%s", s->vendor, (s->vendor[0] && s->kind[0]) ? " / " : "",
                 s->kind);
    } else {
        snprintf(buf, sizeof buf, "unknown maker, unknown kind");
    }
    clip(line, sizeof line, buf, 36);
    text(2, 6, y, DIM, BG, line);

    y += 20;
    snprintf(buf, sizeof buf, "heard in %u sweeps   %lus ago", (unsigned)s->seen,
             (unsigned long)((millis() - s->lastMs) / 1000UL));
    text(1, 6, y, DIM, BG, buf);

    // Level bar: the same scale the list implies, drawn once so the number and
    // the bar cannot disagree.
    const int barW = rssiBarWidth(s->rssi);
    tft.drawRect(6, 196, 308, 10, HEAD);
    if (barW > 0) tft.fillRect(7, 197, barW, 8, s->rssi > -70 ? GREEN : AMBER);
}

void drawStatus(const UiView& v) {
    tft.fillRect(0, HEAD_H, W, H - 24 - HEAD_H, BG);

    struct Row {
        const char* label;
        char value[36];
    };
    Row rows[8];
    int n = 0;

    rows[n].label = "FIRMWARE";
    snprintf(rows[n++].value, 36, "field 1.1.0");

    // Why it restarted: a brownout or panic loop and a still screen look the
    // same from outside, and only the board can say which one it is.
    rows[n].label = "BOOT";
    snprintf(rows[n++].value, 36, "%s  x%lu", v.boot, (unsigned long)v.boots);

    rows[n].label = "MODULES";
    snprintf(rows[n++].value, 36, "gp %s / cell %s / kb %s", v.gamepad ? "ok" : "-",
             v.cell ? "ok" : "-", v.keyboard ? "seen" : "-");

    rows[n].label = "SWEEP";
    snprintf(rows[n++].value, 36, "%d wifi / %d ble", radio::wifiCount(), radio::bleCount());

    rows[n].label = "APP LINK";
    if (v.hostSeen) {
        snprintf(rows[n++].value, 36, "%lus ago / %s", (unsigned long)v.lastHostAgoS,
                 v.lastVerb[0] ? v.lastVerb : "poll");
    } else if (v.ble) {
        snprintf(rows[n++].value, 36, "BLE subscribed");
    } else {
        snprintf(rows[n++].value, 36, "standalone");
    }

    rows[n].label = "POWER";
    if (v.batteryPct >= 0) {
        snprintf(rows[n++].value, 36, "%d%% / %.2f V", v.batteryPct, v.volts);
    } else {
        snprintf(rows[n++].value, 36, "USB only");
    }

    // Live key state: a press that never reaches an action still shows here,
    // which is how a dead expander is told apart from a quiet list.
    rows[n].label = "KEYS";
    {
        static const char* const names[8] = {"up", "down", "left", "right",
                                             "enter", "L1", "R1", "R2"};
        char held[36] = {0};
        for (int i = 0; i < 8; i++) {
            if (!(v.keys & (1u << i))) continue;
            if (held[0] != '\0') strncat(held, " ", sizeof held - strlen(held) - 1);
            strncat(held, names[i], sizeof held - strlen(held) - 1);
        }
        // The raw byte as well as the names: 0xFF is an idle expander, 0x00 is
        // one that is not wired or not configured as an input.
        snprintf(rows[n++].value, 36, "%s %02x", held[0] ? held : "none", (unsigned)v.keysRaw);
    }

    rows[n].label = "UPTIME";
    snprintf(rows[n++].value, 36, "%02lu:%02lu:%02lu  %luK", (unsigned long)(v.uptimeS / 3600),
             (unsigned long)((v.uptimeS / 60) % 60), (unsigned long)(v.uptimeS % 60),
             (unsigned long)v.heapKb);

    int y = LIST_Y + 1;
    for (int i = 0; i < n; i++) {
        text(1, 6, y + 5, DIM, BG, rows[i].label);
        text(2, 76, y, FG, BG, rows[i].value);
        y += 20;
    }

    text(1, 6, y + 1, DIM, BG, "app: plug USB-C into the phone, open the sensor panel");
}

}  // namespace

namespace ui {

void begin() {
    tft.init();
    // The panel is mounted 180 degrees from the chip's default; 3 is the
    // validated landscape value on this Core (1 shows the screen upside down).
    tft.setRotation(3);
    tft.fillScreen(BG);
    tft.setTextPadding(0);
    tft.setTextWrap(false);

    // The backlight is a PWM pin and must be driven by the firmware. Leaving it
    // only to TFT_eSPI is not enough on this Core: the library drives a plain
    // HIGH at best, and with the pin undriven the panel flickers. LEDC at
    // 20 kHz keeps the PWM out of the audible band.
    ledcAttach(PIN_TFT_BL, BACKLIGHT_PWM_HZ, 8);
    backlight(100);
}

void backlight(uint8_t pct) {
    if (pct > 100) pct = 100;
    ledcWrite(PIN_TFT_BL, (uint32_t)pct * 255u / 100u);
}

void render(const UiView& v) {
    header(v);
    if (v.screen == UI_STATUS) {
        chips(v);
        drawStatus(v);
    } else if (v.screen == UI_DETAIL) {
        chips(v);
        drawDetail(v);
    } else {
        chips(v);
        drawList(v);
    }
    footer(v);
}

}  // namespace ui
