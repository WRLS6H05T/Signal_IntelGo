#include "ui.h"

#include <Arduino.h>
#include <Preferences.h>
#include <TFT_eSPI.h>
#include <stdio.h>
#include <string.h>

#include <math.h>

#include "board.h"
#include "blespam.h"
#include "oui.h"
#include "phantom.h"
#include "radio.h"

namespace ui {
bool g_portrait = false;
int g_footCount = 4;
}

namespace {

TFT_eSPI tft;

using namespace ui;

struct Palette {
    uint16_t bg;
    uint16_t fg;
    uint16_t dim;
    uint16_t accent;
    uint16_t head;
    uint16_t panel;
    uint16_t edge;
};

constexpr uint16_t rgb565(uint8_t r, uint8_t g, uint8_t b) {
    return (uint16_t)(((r & 0xF8) << 8) | ((g & 0xFC) << 3) | (b >> 3));
}

// Theme colours. Green and blue stay fixed on the Wi-Fi/BLE icons.
const Palette kThemes[THEME_COUNT] = {
    {0x0000, 0xFFFF, 0x9CF3, 0x07FF, 0x10A2, 0x0841, 0x3A8B},  // CLASSIC
    {0x0000, 0xFFE0, 0xC618, 0xFD20, 0x3180, 0x18A2, 0x7B40},  // AMBER
    {0x0000, 0xFFFF, 0x9E66, 0x07E0, 0x0240, 0x0180, 0x0441},  // GREEN
    {0x0801, 0xFFFF, 0xB5BC, 0xB81F, 0x2946, 0x10A4, 0x5AAB},  // VIOLET
    // Extra two-tone themes in the WirelessGhost palette family.
    {rgb565(8, 24, 16), rgb565(255, 255, 255), rgb565(180, 220, 190), rgb565(255, 72, 104),
     rgb565(24, 64, 44), rgb565(14, 40, 28), rgb565(80, 150, 110)},  // WATERMELON
    {rgb565(28, 10, 32), rgb565(255, 255, 255), rgb565(235, 180, 225), rgb565(255, 105, 180),
     rgb565(72, 28, 72), rgb565(44, 18, 48), rgb565(180, 80, 140)},  // BUBBLEGUM
    {rgb565(4, 12, 28), rgb565(240, 252, 255), rgb565(150, 200, 225), rgb565(96, 220, 255),
     rgb565(20, 52, 80), rgb565(10, 26, 44), rgb565(64, 140, 180)},  // ICE
    {rgb565(20, 6, 2), rgb565(255, 240, 220), rgb565(220, 170, 140), rgb565(255, 120, 0),
     rgb565(72, 20, 8), rgb565(40, 12, 6), rgb565(180, 64, 20)},  // FIRE
};

uint16_t BG = 0x0000;
uint16_t FG = 0xFFFF;
uint16_t DIM = 0x9CF3;
uint16_t ACCENT = 0x07FF;
uint16_t HEAD = 0x10A2;
uint16_t PANEL = 0x0841;
uint16_t EDGE = 0x3A8B;
constexpr uint16_t GREEN = 0x3E68;
constexpr uint16_t BLUE = 0x033F;
constexpr uint16_t PURPLE = 0xB81F;  // Wi-Fi client rows
constexpr uint16_t AMBER = 0xFD20;
constexpr uint16_t RED = 0xF800;

int g_theme = 0;

void applyTheme(int index) {
    if (index < 0 || index >= THEME_COUNT) index = 0;
    g_theme = index;
    const Palette& p = kThemes[index];
    BG = p.bg;
    FG = p.fg;
    DIM = p.dim;
    ACCENT = p.accent;
    HEAD = p.head;
    PANEL = p.panel;
    EDGE = p.edge;
}

void saveSetting(const char* key, uint8_t value) {
    Preferences prefs;
    if (!prefs.begin("cyd", false)) return;
    prefs.putUChar(key, value);
    prefs.end();
}

constexpr uint8_t BTN_PRIMARY = 0;
constexpr uint8_t BTN_NORMAL = 1;
constexpr uint8_t BTN_DIM = 2;

constexpr uint32_t HASH_SEED = 2166136261u;
constexpr uint32_t HASH_PRIME = 16777619u;
constexpr int MAX_ROWS = 8;

struct ToolRow {
    const char* title;
    const char* sub;
};
constexpr int TOOL_COUNT = 10;
constexpr int AUX_SORT_MAX = 48;
const ToolRow kTools[TOOL_COUNT] = {
    {"CHANNELS", "2.4 GHz frame rate, noise and BLE ads"},
    {"PROBE WATCH", "probe requests by address and maker"},
    {"WPS SURVEY", "APs answering WPS, locked or configured"},
    {"SECURITY SURVEY", "auth suite, PMF and WPS per AP"},
    {"ALERTS", "passive anomaly monitors and log"},
    {"HONEYPOT AP", "open bait SSID, portal, hits and clients"},
    {"SAVE CSV", "write AP, client and BLE CSV to microSD"},
    {"PCAP STREAM", "USB radiotap capture on/off"},
    {"PACKET MONITOR", "live 802.11 frames: rate, type, channel, MAC"},
    {"BLE SPAM", "fake Apple, Microsoft, Samsung, Google adverts"},
};

void text(int font, int x, int y, uint16_t fg, uint16_t bg, const char* s) {
    tft.setTextFont(font);
    tft.setTextColor(fg, bg);
    tft.setTextDatum(TL_DATUM);
    tft.drawString(s, x, y);
}

void textCenter(int font, int cx, int cy, uint16_t fg, uint16_t bg, const char* s) {
    tft.setTextFont(font);
    tft.setTextColor(fg, bg);
    tft.setTextDatum(MC_DATUM);
    tft.drawString(s, cx, cy);
    tft.setTextDatum(TL_DATUM);
}

void textRight(int font, int x, int y, uint16_t fg, uint16_t bg, const char* s) {
    tft.setTextFont(font);
    tft.setTextColor(fg, bg);
    tft.setTextDatum(TR_DATUM);
    tft.drawString(s, x, y);
    tft.setTextDatum(TL_DATUM);
}

void copyClip(char* dst, size_t cap, const char* src, size_t maxChars) {
    if (src == nullptr) src = "";
    size_t n = strlen(src);
    if (n > maxChars) n = maxChars;
    if (n >= cap) n = cap - 1;
    memcpy(dst, src, n);
    dst[n] = '\0';
}

void hashByte(uint32_t& h, uint8_t b) {
    h ^= b;
    h *= HASH_PRIME;
}

void hashU32(uint32_t& h, uint32_t v) {
    for (int i = 0; i < 4; i++) hashByte(h, (uint8_t)(v >> (i * 8)));
}

void hashStr(uint32_t& h, const char* s) {
    if (s == nullptr) s = "";
    while (*s != '\0') hashByte(h, (uint8_t)*s++);
    hashByte(h, 0);
}

void hashBytes(uint32_t& h, const uint8_t* p, size_t n) {
    for (size_t i = 0; i < n; i++) hashByte(h, p[i]);
}

uint32_t hashDone(uint32_t h) { return h != 0 ? h : 1u; }

void rawToHex(const uint8_t* raw, uint8_t rawLen, char* out, size_t cap) {
    static const char* kHex = "0123456789abcdef";
    if (out == nullptr || cap == 0) return;
    size_t pos = 0;
    out[0] = '\0';
    if (raw == nullptr) return;
    for (int i = 0; i < rawLen && pos + 2 < cap; i++) {
        out[pos++] = kHex[raw[i] >> 4];
        out[pos++] = kHex[raw[i] & 0x0F];
    }
    out[pos] = '\0';
}

int headerState(const UiView& v) {
    return (v.hostSeen ? 1 : 0) | ((v.batteryPct + 1) << 1) |
           ((phantom::active() ? 1 : 0) << 10) | ((int)(phantom::hits() & 0x3FF) << 11);
}

void drawHeader(const UiView& v) {
    tft.fillRect(0, 0, screenW(), BODY_Y, BG);
    tft.fillRoundRect(HEAD_X, HEAD_Y, headW(), HEAD_H, 8, HEAD);
    text(2, HEAD_X + 10, HEAD_Y + 4, FG, HEAD, "SIGNAL INTELGO");

    // Battery level at the top right: percent plus a small battery icon.
    const int rEdge = HEAD_X + headW() - 8;
    const int pct = v.batteryPct;
    const uint16_t battCol = pct < 0 ? DIM : (pct > 30 ? GREEN : (pct > 15 ? AMBER : RED));
    char pctText[8];
    if (pct < 0) snprintf(pctText, sizeof pctText, "--");
    else snprintf(pctText, sizeof pctText, "%d%%", pct);
    const int iconW = 24;
    const int iconH = 13;
    const int iconX = rEdge - 34 - 4 - iconW;
    const int iconY = HEAD_Y + (HEAD_H - iconH) / 2;
    textRight(2, rEdge, HEAD_Y + 4, battCol, HEAD, pctText);
    tft.drawRoundRect(iconX, iconY, iconW, iconH, 2, battCol);
    tft.fillRect(iconX + iconW, iconY + 4, 2, iconH - 8, battCol);
    if (pct >= 0) {
        const int fillW = (iconW - 4) * pct / 100;
        if (fillW > 0) tft.fillRect(iconX + 2, iconY + 2, fillW, iconH - 4, battCol);
    }

    // Honeypot hit counter in the top bar while the Phantom AP is up.
    if (phantom::active()) {
        char hits[16];
        snprintf(hits, sizeof hits, "HIT %lu", (unsigned long)phantom::hits());
        if (g_portrait) {
            textRight(1, iconX - 6, HEAD_Y + 8, AMBER, HEAD, hits);
        } else {
            textRight(2, iconX - 40, HEAD_Y + 4, AMBER, HEAD, hits);
        }
    }

    const char* tag = v.hostSeen ? "USB" : "CYD 2.8";
    const uint16_t col = v.hostSeen ? GREEN : DIM;
    if (g_portrait) {
        if (!phantom::active()) {
            textRight(1, iconX - 6, HEAD_Y + 8, col, HEAD, v.hostSeen ? "USB" : "CYD");
        }
    } else {
        textRight(2, iconX - 8, HEAD_Y + 4, col, HEAD, tag);
    }
    tft.drawRoundRect(HEAD_X, HEAD_Y, headW(), HEAD_H, 8, EDGE);
}

void drawChip(int i, int filter) {
    const char* names[CHIP_COUNT] = {"ALL", "AP", "BLE"};
    const int wifiAll = radio::wifiCount() + radio::clientCount();
    const int counts[CHIP_COUNT] = {wifiAll + radio::bleCount(), wifiAll, radio::bleCount()};
    const int x = CHIP_X0 + i * chipPitch();
    const bool on = (filter == i);
    tft.fillRect(x - 1, CHIP_Y - 1, chipW() + 2, CHIP_H + 2, BG);
    const uint16_t fill = on ? ACCENT : PANEL;
    tft.fillRoundRect(x, CHIP_Y, chipW(), CHIP_H, 8, fill);
    char s[20];
    snprintf(s, sizeof s, "%s %d", names[i], counts[i]);
    textCenter(2, x + chipW() / 2, CHIP_Y + CHIP_H / 2, on ? BG : FG, fill, s);
    tft.drawRoundRect(x, CHIP_Y, chipW(), CHIP_H, 8, on ? ACCENT : EDGE);
}

void drawPanel(int y, int h) {
    tft.fillRoundRect(PANEL_X, y, panelW(), h, PANEL_R, PANEL);
    tft.drawRoundRect(PANEL_X, y, panelW(), h, PANEL_R, EDGE);
}

struct FooterButton {
    const char* label;
    uint8_t state;
    FooterButton(const char* l = nullptr, uint8_t s = 255) : label(l), state(s) {}
};

bool sameButton(const FooterButton& a, const FooterButton& b) {
    return a.state == b.state && a.label != nullptr && b.label != nullptr &&
           strcmp(a.label, b.label) == 0;
}

void drawFooterButton(int slot, const FooterButton& btn) {
    const int x = FOOT_MARGIN + slot * footPitch();
    // Clear only this button cell, including the gap to the next button.
    tft.fillRect(x, footY() - 1, footW() + FOOT_GAP, FOOT_H + 2, BG);
    const uint16_t fill =
        (btn.state == BTN_PRIMARY) ? ACCENT : ((btn.state == BTN_NORMAL) ? HEAD : PANEL);
    const uint16_t border =
        (btn.state == BTN_PRIMARY) ? ACCENT : ((btn.state == BTN_NORMAL) ? EDGE : HEAD);
    const uint16_t fg = (btn.state == BTN_DIM) ? DIM : ((btn.state == BTN_PRIMARY) ? BG : FG);
    tft.fillRoundRect(x, footY(), footW(), FOOT_H, 8, fill);
    textCenter(2, x + footW() / 2, footY() + FOOT_H / 2, fg, fill, btn.label);
    tft.drawRoundRect(x, footY(), footW(), FOOT_H, 8, border);
}

int auxItemTotal(int screen) {
    if (screen == UI_TOOLS) return TOOL_COUNT;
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

FooterButton scanToggle(const UiView& v, uint8_t offState) {
    if (v.scanOn) return FooterButton("STOP", BTN_NORMAL);
    return FooterButton("SCAN", offState);
}

FooterButton footerSpec(const UiView& v, int slot) {
    const int n = radio::orderCount();
    if (v.screen == UI_DETAIL) {
        if (slot == 0) return FooterButton("PREV", v.sel > 0 ? BTN_NORMAL : BTN_DIM);
        if (slot == 1) return FooterButton("NEXT", v.sel + 1 < n ? BTN_NORMAL : BTN_DIM);
        if (slot == 2) return FooterButton("LIST", BTN_NORMAL);
        if (slot == 4) {
            const FieldSignal* s = radio::at(v.sel);
            if (s != nullptr && s->type != SIG_BLE) return FooterButton("MON", BTN_NORMAL);
            return FooterButton("ENUM", BTN_NORMAL);
        }
        return FooterButton("HUNT", BTN_PRIMARY);
    }

    if (v.screen == UI_ENUM) {
        if (slot == 0) return FooterButton("BACK", BTN_PRIMARY);
        if (slot == 1) return FooterButton("PREV", (!v.enumBusy && v.enumPage > 0) ? BTN_NORMAL : BTN_DIM);
        if (slot == 2) {
            return FooterButton("NEXT", (!v.enumBusy && v.enumPage + 1 < enumPages(v.enumText))
                                            ? BTN_NORMAL
                                            : BTN_DIM);
        }
        return FooterButton("LIST", BTN_NORMAL);
    }

    if (v.screen == UI_HUNT) {
        if (slot == 0) return FooterButton("BACK", BTN_PRIMARY);
        if (slot == 1) return FooterButton("LIST", BTN_NORMAL);
        if (slot == 2) return FooterButton("RESET", BTN_NORMAL);
        return FooterButton("SCAN", BTN_NORMAL);
    }

    if (v.screen == UI_STATUS) {
        if (slot == 0) return scanToggle(v, BTN_PRIMARY);
        if (slot == 1) return FooterButton("SETUP", BTN_NORMAL);
        if (slot == 2) return FooterButton("TOOLS", BTN_NORMAL);
        return FooterButton("LIST", BTN_NORMAL);
    }

    if (v.screen == UI_TOOLS) {
        if (slot == 0) return FooterButton("BACK", BTN_PRIMARY);
        if (slot == 1) return FooterButton("PREV", v.toolTop > 0 ? BTN_NORMAL : BTN_DIM);
        if (slot == 2) return FooterButton("NEXT", v.toolTop + visibleRows() < TOOL_COUNT ? BTN_NORMAL : BTN_DIM);
        return FooterButton("LIST", BTN_NORMAL);
    }

    if (v.screen == UI_CHANNELS) {
        if (slot == 0) return FooterButton("BACK", BTN_PRIMARY);
        if (slot == 1) return scanToggle(v, BTN_NORMAL);
        if (slot == 2) return FooterButton("STATUS", BTN_NORMAL);
        return FooterButton("LIST", BTN_NORMAL);
    }

    if (v.screen == UI_PROBES || v.screen == UI_WPS || v.screen == UI_SECURITY ||
        v.screen == UI_ALERTS) {
        if (slot == 0) return FooterButton("BACK", BTN_PRIMARY);
        if (slot == 1) return FooterButton("PREV", v.toolTop > 0 ? BTN_NORMAL : BTN_DIM);
        if (slot == 2) {
            return FooterButton("NEXT", v.toolTop + visibleRows() < auxItemTotal(v.screen) ? BTN_NORMAL : BTN_DIM);
        }
        return FooterButton("LIST", BTN_NORMAL);
    }

    if (v.screen == UI_PHANTOM) {
        if (slot == 0) return FooterButton("BACK", BTN_PRIMARY);
        if (slot == 1) return FooterButton(phantom::active() ? "OFF" : "ON", BTN_NORMAL);
        if (slot == 2) return FooterButton("SAVE", BTN_NORMAL);
        return FooterButton("LIST", BTN_NORMAL);
    }

    if (v.screen == UI_PACKETMON) {
        if (slot == 0) return FooterButton("BACK", BTN_PRIMARY);
        if (slot == 1) return FooterButton(radio::packetMonActive() ? "STOP" : "START", BTN_NORMAL);
        if (slot == 2) return FooterButton("RESET", BTN_NORMAL);
        return FooterButton("LIST", BTN_NORMAL);
    }

    if (v.screen == UI_SPAM) {
        if (slot == 0) return FooterButton("BACK", BTN_PRIMARY);
        if (slot == 1) {
            return FooterButton("STOP", blespam::isRunning() ? BTN_NORMAL : BTN_DIM);
        }
        if (slot == 2) return FooterButton("RANDOM", BTN_NORMAL);
        return FooterButton("LIST", BTN_NORMAL);
    }

    if (v.screen == UI_SETTINGS) {
        if (slot == 0) return scanToggle(v, BTN_PRIMARY);
        if (slot == 1) return FooterButton("LIST", BTN_NORMAL);
        if (slot == 2) return FooterButton("STATUS", BTN_NORMAL);
        return FooterButton("ROTATE", BTN_NORMAL);
    }

    if (slot == 0) return scanToggle(v, BTN_PRIMARY);
    if (slot == 1) return FooterButton("PREV", v.top > 0 ? BTN_NORMAL : BTN_DIM);
    if (slot == 2) {
        return FooterButton("NEXT",
                            (v.top + visibleRows() < n) ? BTN_NORMAL : BTN_DIM);
    }
    return FooterButton("SETUP", BTN_NORMAL);
}

int rssiBarWidth(int8_t rssi) {
    int dbm = rssi;
    if (dbm < -100) dbm = -100;
    if (dbm > -30) dbm = -30;
    return (dbm + 100) * 282 / 70;
}

void drawEmpty(const UiView& v) {
    text(2, ROW_X + 4, LIST_Y + 26, DIM, PANEL,
         v.scanning ? "first sweep running" : (v.scanOn ? "no signals yet" : "scan is off"));
    text(1, ROW_X + 4, LIST_Y + 58, DIM, PANEL, "Tap SCAN, or connect USB to the app");
    text(1, ROW_X + 4, LIST_Y + 74, DIM, PANEL, "Plug in USB for the desktop app");
}

const char* macMaker(const uint8_t mac[6]) {
    const char* v = oui::vendor(mac);
    if (v != nullptr && v[0] != '\0') return v;
    if ((mac[0] & 0x02) != 0) return "random MAC";
    return "unknown maker";
}

const char* wifiMaker(const FieldSignal* s) {
    if (s->vendor[0] != '\0') return s->vendor;
    return macMaker(s->mac);
}

void fmtBytes(uint32_t v, char* out, size_t cap) {
    if (out == nullptr || cap == 0) return;
    if (v < 1024UL) snprintf(out, cap, "%luB", (unsigned long)v);
    else if (v < 1024UL * 1024UL)
        snprintf(out, cap, "%lu.%luK", (unsigned long)(v / 1024UL),
                 (unsigned long)((v % 1024UL) * 10UL / 1024UL));
    else snprintf(out, cap, "%lu.%luM", (unsigned long)(v / 1048576UL),
                  (unsigned long)((v % 1048576UL) * 10UL / 1048576UL));
}

uint32_t rowHash(const FieldSignal* s) {
    uint32_t h = HASH_SEED;
    hashU32(h, (uint32_t)s->type);
    hashU32(h, (uint32_t)(int32_t)s->rssi);
    hashU32(h, (uint32_t)(int32_t)s->channel);
    hashU32(h, (uint32_t)s->auth);
    hashU32(h, (uint32_t)s->seen);
    hashU32(h, (uint32_t)s->addrType);
    hashU32(h, (uint32_t)s->connectable);
    hashStr(h, s->name[0] != '\0' ? s->name : "(no name)");
    hashStr(h, s->vendor);
    hashStr(h, s->kind);
    const ClientInfo* ci = radio::clientInfo(s);
    hashU32(h, ci != nullptr ? 1u : 0u);
    if (ci != nullptr) {
        hashStr(h, ci->hostname);
        hashU32(h, ci->dhcpType);
    }
    hashBytes(h, s->mac, sizeof s->mac);
    return hashDone(h);
}

struct RowState {
    bool valid = false;
    uint32_t baseKey = 0;
    uint32_t subKey = 0;
    uint32_t rssiKey = 0;
};
RowState g_rowState[MAX_ROWS];

void resetRowState() {
    for (int i = 0; i < MAX_ROWS; i++) g_rowState[i] = RowState();
}

void drawRow(int row, const FieldSignal* s) {
    const int y = LIST_Y + row * rowH();
    if (s == nullptr) {
        tft.fillRect(ROW_X, y, rowW(), rowH(), PANEL);
        g_rowState[row].valid = false;
        return;
    }

    const bool isClient = s->type == SIG_WIFI_CLIENT;
    const int indent = isClient ? 12 : 0;
    const int x0 = ROW_X + indent;
    const ClientInfo* ci = isClient ? radio::clientInfo(s) : nullptr;
    const char* shown = s->name[0] != '\0' ? s->name : "(no name)";
    if (isClient) {
        if (ci != nullptr && ci->hostname[0] != '\0') shown = ci->hostname;
        else if (s->name[0] == '\0' && ci != nullptr && ci->dhcpSeen)
            shown = radio::clientTypeName(ci->dhcpType);
    }

    char nameLine[48];
    int maxName = (rowW() - indent - 74) / 8;
    if (maxName > 20) maxName = 20;
    if (maxName < 1) maxName = 1;
    copyClip(nameLine, sizeof nameLine, shown, (size_t)maxName);

    char rssi[10];
    snprintf(rssi, sizeof rssi, "%d", (int)s->rssi);

    char sub[80];
    if (s->type == SIG_WIFI) {
        snprintf(sub, sizeof sub, "ch %u  %s  %s  %ux", (unsigned)s->channel,
                 radio::authLabel(s->auth), wifiMaker(s), (unsigned)s->seen);
    } else if (isClient) {
        const char* kind = (ci != nullptr && ci->dhcpSeen) ? radio::clientTypeName(ci->dhcpType)
                                                          : wifiMaker(s);
        snprintf(sub, sizeof sub, "ch %u  %s  %ux", (unsigned)s->channel, kind, (unsigned)s->seen);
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
    const int maxSub = (rowW() - indent - 32) / 6;
    char subLine[80];
    copyClip(subLine, sizeof subLine, sub, (size_t)maxSub);

    uint32_t baseKey = HASH_SEED;
    hashU32(baseKey, (uint32_t)s->type);
    hashU32(baseKey, (uint32_t)indent);
    hashBytes(baseKey, s->mac, sizeof s->mac);
    hashStr(baseKey, nameLine);
    baseKey = hashDone(baseKey);
    uint32_t subKey = HASH_SEED;
    hashStr(subKey, subLine);
    hashU32(subKey, isClient ? 1u : 0u);
    subKey = hashDone(subKey);
    uint32_t rssiKey = HASH_SEED;
    hashU32(rssiKey, (uint32_t)(int32_t)s->rssi);
    hashU32(rssiKey, s->rssi > -70 ? 1u : 0u);
    rssiKey = hashDone(rssiKey);

    RowState& st = g_rowState[row];
    const uint16_t tagCol = isClient ? PURPLE : (s->type == SIG_WIFI ? GREEN : BLUE);
    const uint16_t nameCol = isClient ? PURPLE : (s->name[0] ? FG : DIM);
    const int subX = x0 + 26;
    const int subW = ROW_X + rowW() - subX - 2;

    auto drawSub = [&]() {
        tft.fillRect(subX, y + 16, subW, 8, PANEL);
        text(1, subX, y + 16, isClient ? PURPLE : DIM, PANEL, subLine);
    };
    auto drawRssi = [&]() {
        tft.fillRect(ROW_X + rowW() - 46, y + 1, 40, 15, PANEL);
        textRight(2, ROW_X + rowW() - 6, y + 1, s->rssi > -70 ? FG : DIM, PANEL, rssi);
    };

    if (!st.valid || st.baseKey != baseKey) {
        tft.fillRect(ROW_X, y, rowW(), rowH(), PANEL);
        tft.fillRoundRect(x0 + 5, y + 5, 16, 15, 4, tagCol);
        char tag[2] = {isClient ? 'C' : (s->type == SIG_WIFI ? 'A' : 'B'), '\0'};
        textCenter(1, x0 + 5 + 8, y + 12, BG, tagCol, tag);
        text(2, x0 + 26, y + 1, nameCol, PANEL, nameLine);
        drawRssi();
        drawSub();
        st.valid = true;
        st.baseKey = baseKey;
        st.subKey = subKey;
        st.rssiKey = rssiKey;
        return;
    }

    if (st.rssiKey != rssiKey) {
        drawRssi();
        st.rssiKey = rssiKey;
        // RSSI glyphs can touch the sub line row; repaint that small strip.
        if (st.subKey == subKey) drawSub();
    }
    if (st.subKey != subKey) {
        drawSub();
        st.subKey = subKey;
    }
}

uint32_t detailHash(const UiView& v) {
    uint32_t h = HASH_SEED;
    hashU32(h, (uint32_t)v.sel);
    const FieldSignal* s = radio::at(v.sel);
    hashU32(h, s != nullptr ? 1u : 0u);
    if (s == nullptr) return hashDone(h);
    const FieldSignal* ap = radio::apForClient(s);
    hashU32(h, ap != nullptr ? 1u : 0u);
    if (ap != nullptr) {
        hashBytes(h, ap->mac, sizeof ap->mac);
        hashStr(h, ap->name);
    }

    hashU32(h, (uint32_t)s->type);
    hashU32(h, (uint32_t)(int32_t)s->rssi);
    hashU32(h, (uint32_t)(int32_t)s->peak);
    hashU32(h, (uint32_t)(int32_t)s->channel);
    hashU32(h, (uint32_t)s->auth);
    hashU32(h, (uint32_t)s->addrType);
    hashU32(h, (uint32_t)s->connectable);
    hashU32(h, (uint32_t)s->akm);
    hashU32(h, (uint32_t)s->pmf);
    hashU32(h, (uint32_t)s->wps);
    hashU32(h, s->probes);
    hashU32(h, s->frames);
    hashU32(h, (uint32_t)s->seen);
    const ClientInfo* ci = radio::clientInfo(s);
    hashU32(h, ci != nullptr ? 1u : 0u);
    if (ci != nullptr) {
        hashU32(h, ci->dhcpSeen ? 1u : 0u);
        hashU32(h, ci->dhcpType);
        hashU32(h, ci->dhcpPrlLen);
        hashBytes(h, ci->dhcpPrl, ci->dhcpPrlLen);
        hashStr(h, ci->hostname);
        hashStr(h, ci->dhcpVendor);
        hashU32(h, ci->dhcpFpHash);
        hashU32(h, ci->hasIp ? 1u : 0u);
        hashBytes(h, ci->ip, sizeof ci->ip);
        hashU32(h, ci->txFrames);
        hashU32(h, ci->rxFrames);
        hashU32(h, ci->txBytes);
        hashU32(h, ci->rxBytes);
    }
    hashStr(h, s->name[0] != '\0' ? s->name : "(no name)");
    hashStr(h, s->vendor);
    hashStr(h, s->kind);
    hashBytes(h, s->raw, s->rawLen);
    hashU32(h, s->advEncrypted ? 1u : 0u);
    hashBytes(h, s->mac, sizeof s->mac);
    hashU32(h, (uint32_t)((millis() - s->firstMs) / 1000UL));
    hashU32(h, (uint32_t)((millis() - s->lastMs) / 1000UL));
    return hashDone(h);
}

const char* wifiSecurityLevel(uint8_t auth) {
    switch (auth) {
        case 0: return "OPEN";   // open
        case 1: return "LOW";    // WEP
        case 5:                  // enterprise
        case 6:                  // WPA3
        case 7: return "HIGH";   // WPA2/WPA3
        default: return "MEDIUM";
    }
}

void drawDetail(const UiView& v) {
    tft.fillRect(ROW_X, DETAIL_PANEL_Y + 2, rowW(), detailPanelH() - 4, PANEL);
    const int x = ROW_X + 8;
    const int avail = rowW() - 16;
    const FieldSignal* s = radio::at(v.sel);
    if (s == nullptr) {
        text(2, x, DETAIL_PANEL_Y + 42, DIM, PANEL, "nothing selected");
        return;
    }
    const FieldSignal* ap = radio::apForClient(s);
    const bool isClient = s->type == SIG_WIFI_CLIENT;
    const ClientInfo* ci = radio::clientInfo(s);

    // The same block sits centered vertically in the taller portrait panel.
    const int top = DETAIL_PANEL_Y + (detailPanelH() - 160) / 2;
    int max2 = avail / 8;
    if (max2 > 34) max2 = 34;
    int max1 = avail / 6;
    if (max1 > 44) max1 = 44;
    int maxName = avail / 16;
    if (maxName > 17) maxName = 17;
    if (s->type == SIG_WIFI && !g_portrait) {
        maxName = (avail - AP_SCAN_BTN_W - 10) / 16;
        if (maxName < 1) maxName = 1;
    }

    char buf[180];
    char line[64];
    char mac[18];
    const char* shown = s->name[0] != '\0' ? s->name : "(no name)";
    if (isClient) {
        if (ci != nullptr && ci->hostname[0] != '\0') shown = ci->hostname;
        else if (s->name[0] == '\0' && ci != nullptr && ci->dhcpSeen)
            shown = radio::clientTypeName(ci->dhcpType);
    }
    copyClip(buf, sizeof buf, shown, (size_t)maxName);
    text(4, x, top + (isClient ? 0 : 4), FG, PANEL, buf);

    radio::formatMac(s->mac, mac);
    const bool wifiFam = (s->type == SIG_WIFI || isClient);
    const char* typeLabel = s->type == SIG_WIFI ? "AP" : (isClient ? "AP CLIENT" : "BLE");
    snprintf(buf, sizeof buf, "%s / %s", typeLabel,
             wifiFam ? wifiMaker(s) : (s->connectable ? "connectable" : "adv only"));
    copyClip(line, sizeof line, buf, (size_t)max2);
    text(2, x, top + (isClient ? 19 : 32), isClient ? PURPLE : ACCENT, PANEL, line);
    text(2, x, top + (isClient ? 36 : 49), FG, PANEL, mac);

    snprintf(buf, sizeof buf, "RSSI %d dBm   peak %d", (int)s->rssi, (int)s->peak);
    copyClip(line, sizeof line, buf, (size_t)max2);
    text(2, x, top + (isClient ? 53 : 65), FG, PANEL, line);

    if (isClient) {
        const int opX = x - 2;
        const int opY = top + 72;
        const int opW = avail + 4;
        const int opH = 27;
        const bool known = ci != nullptr && ci->dhcpSeen;
        const bool hasType = known && ci->dhcpType != CLIENT_DHCP_UNKNOWN;
        const uint16_t boxCol = known ? (hasType ? GREEN : AMBER) : DIM;
        tft.drawRoundRect(opX, opY, opW, opH, 5, boxCol);
        text(1, x + 4, opY + 1, DIM, PANEL, "DHCP FP");
        const char* dt = known ? radio::clientTypeName(ci->dhcpType) : "no DHCP seen";
        copyClip(line, sizeof line, dt, (size_t)max2);
        text(2, x + 4, opY + 9, boxCol, PANEL, line);

        char ipText[16] = {0};
        char fpText[48] = {0};
        if (ci != nullptr) {
            radio::formatClientIp(ci, ipText, sizeof ipText);
            radio::formatClientFp(ci, fpText, sizeof fpText);
        }
        int ly = top + 101;
        char apName[34];
        if (ap != nullptr) {
            if (ap->name[0] != '\0') copyClip(apName, sizeof apName, ap->name, sizeof apName - 1);
            else radio::formatMac(ap->mac, apName);
            if (ipText[0] != '\0') snprintf(buf, sizeof buf, "via %s  ch %u  ip %s", apName,
                                            (unsigned)s->channel, ipText);
            else snprintf(buf, sizeof buf, "via %s  ch %u", apName, (unsigned)s->channel);
        } else if (ipText[0] != '\0') {
            snprintf(buf, sizeof buf, "no AP seen  ch %u  ip %s", (unsigned)s->channel, ipText);
        } else {
            snprintf(buf, sizeof buf, "no AP seen  ch %u", (unsigned)s->channel);
        }
        copyClip(line, sizeof line, buf, (size_t)max1);
        text(1, x, ly, DIM, PANEL, line);
        ly += 10;

        if (ci != nullptr && ci->hostname[0] != '\0') snprintf(buf, sizeof buf, "hostname %s", ci->hostname);
        else snprintf(buf, sizeof buf, "hostname (none)");
        copyClip(line, sizeof line, buf, (size_t)max1);
        text(1, x, ly, ci != nullptr && ci->hostname[0] != '\0' ? FG : DIM, PANEL, line);
        ly += 10;

        if (fpText[0] != '\0') snprintf(buf, sizeof buf, "fp %s", fpText);
        else if (ci != nullptr && ci->dhcpVendor[0] != '\0') snprintf(buf, sizeof buf, "vendor %s", ci->dhcpVendor);
        else snprintf(buf, sizeof buf, "fp (none)");
        copyClip(line, sizeof line, buf, (size_t)max1);
        text(1, x, ly, DIM, PANEL, line);
        ly += 10;

        const bool randomMac = (s->mac[0] & 0x02) != 0;
        snprintf(buf, sizeof buf, "MAC %s  seen %lux",
                 randomMac ? "random (per-network)" : "public", (unsigned long)s->seen);
        copyClip(line, sizeof line, buf, (size_t)max1);
        text(1, x, ly, randomMac ? ACCENT : FG, PANEL, line);
        ly += 10;

        const uint32_t ageS = (millis() - s->firstMs) / 1000UL;
        const uint32_t lastAgoS = (millis() - s->lastMs) / 1000UL;
        snprintf(buf, sizeof buf, "conn %lus  last %lus  probes %lu", (unsigned long)ageS,
                 (unsigned long)lastAgoS, (unsigned long)s->probes);
        copyClip(line, sizeof line, buf, (size_t)max1);
        text(1, x, ly, DIM, PANEL, line);
        ly += 10;

        char up[12];
        char down[12];
        const uint32_t txFrames = ci != nullptr ? ci->txFrames : 0;
        const uint32_t rxFrames = ci != nullptr ? ci->rxFrames : 0;
        fmtBytes(ci != nullptr ? ci->txBytes : 0, up, sizeof up);
        fmtBytes(ci != nullptr ? ci->rxBytes : 0, down, sizeof down);
        snprintf(buf, sizeof buf, "tx %luf %s  rx %luf %s", (unsigned long)txFrames, up,
                 (unsigned long)rxFrames, down);
        copyClip(line, sizeof line, buf, (size_t)max1);
        text(1, x, ly, FG, PANEL, line);
        return;
    }

    const char* secLevel;
    const char* secNote;
    if (s->type == SIG_WIFI) {
        secLevel = wifiSecurityLevel(s->auth);
        secNote = radio::authSuiteLabel(s);
    } else if (s->advEncrypted) {
        secLevel = "HIGH";
        secNote = "encrypted adv";
    } else {
        secLevel = "OPEN";
        secNote = "plain adv";
    }
    uint16_t secCol = FG;
    if (strcmp(secLevel, "OPEN") == 0 || strcmp(secLevel, "LOW") == 0) secCol = AMBER;
    else if (strcmp(secLevel, "HIGH") == 0) secCol = GREEN;

    // Security level in a rounded box labeled OPSEC.
    const int opX = x - 2;
    const int opY = top + 83;
    const int opW = avail + 4;
    const int opH = 28;
    tft.drawRoundRect(opX, opY, opW, opH, 5, secCol);
    text(1, x + 4, opY + 1, DIM, PANEL, "OPSEC");
    snprintf(buf, sizeof buf, "%s  %s", secLevel, secNote);
    copyClip(line, sizeof line, buf, (size_t)max2);
    text(2, x + 4, opY + 10, secCol, PANEL, line);

    if (s->type == SIG_WIFI) {
        const char* pmf = (s->pmf & 2) ? "req" : ((s->pmf & 1) ? "cap" : "off");
        const char* wps = !(s->wps & 1) ? "off" : ((s->wps & 2) ? "locked" : "on");
        snprintf(buf, sizeof buf, "ch %u  PMF %s  WPS %s", (unsigned)s->channel, pmf, wps);
    } else if (s->vendor[0] != '\0' || s->kind[0] != '\0') {
        snprintf(buf, sizeof buf, "%s%s%s", s->vendor,
                 (s->vendor[0] && s->kind[0]) ? " / " : "", s->kind);
    } else {
        snprintf(buf, sizeof buf, "unknown maker, unknown kind");
    }
    copyClip(line, sizeof line, buf, (size_t)max2);
    text(2, x, top + 113, DIM, PANEL, line);

    snprintf(buf, sizeof buf, "heard in %lu sweeps   %lus ago", (unsigned long)s->seen,
             (unsigned long)((millis() - s->lastMs) / 1000UL));
    copyClip(line, sizeof line, buf, (size_t)max1);
    text(1, x, top + 131, DIM, PANEL, line);

    const int barMax = 282;
    const int barW = rssiBarWidth(s->rssi) * avail / barMax;
    tft.fillRoundRect(x, top + 140, avail, 11, 5, HEAD);
    if (barW > 0) tft.fillRoundRect(x + 1, top + 141, barW, 9, 4, s->rssi > -70 ? GREEN : AMBER);
    tft.drawRoundRect(x, top + 140, avail, 11, 5, EDGE);

    if (s->type == SIG_BLE) {
        char hex[125];
        rawToHex(s->raw, s->rawLen, hex, sizeof hex);
        snprintf(buf, sizeof buf, "HEX %s", hex[0] != '\0' ? hex : "(none)");
        copyClip(line, sizeof line, buf, (size_t)max1);
        text(1, x, top + 153, DIM, PANEL, line);
    } else {
        text(1, x, top + 153, DIM, PANEL, "Tap LIST to go back");
    }

    if (s->type == SIG_WIFI) {
        const int bx = ROW_X + 8 + avail - AP_SCAN_BTN_W;
        const int by = g_portrait ? detailTop() - 28 : detailTop() + 2;
        tft.fillRoundRect(bx, by, AP_SCAN_BTN_W, AP_SCAN_BTN_H, 5, HEAD);
        tft.drawRoundRect(bx, by, AP_SCAN_BTN_W, AP_SCAN_BTN_H, 5, ACCENT);
        textCenter(1, bx + AP_SCAN_BTN_W / 2, by + AP_SCAN_BTN_H / 2, FG, HEAD, "SCAN CLIENTS");
    }
}

struct StatusRow {
    const char* label;
    char value[44];
};

void buildStatus(const UiView& v, StatusRow rows[7]) {
    int n = 0;
    rows[n].label = "FIRMWARE";
    snprintf(rows[n++].value, 44, "field %s", FW_VERSION);
    rows[n].label = "BOARD";
    snprintf(rows[n++].value, 44, "CYD 2.8 FNK0103 / ESP32");
    rows[n].label = "RADIOS";
    snprintf(rows[n++].value, 44, "%d AP / %d BLE", radio::wifiCount(), radio::bleCount());
    rows[n].label = "TOUCH";
    snprintf(rows[n++].value, 44, "XPT2046 %s", v.touchOk ? "ok" : "absent");
    rows[n].label = "APP LINK";
    if (v.hostSeen) {
        snprintf(rows[n++].value, 44, "USB %lus / %s", (unsigned long)v.lastHostAgoS,
                 v.lastVerb[0] ? v.lastVerb : "poll");
    } else {
        snprintf(rows[n++].value, 44, "standalone (USB)");
    }
    rows[n].label = "BOOT";
    snprintf(rows[n++].value, 44, "%s x%lu", v.boot, (unsigned long)v.boots);
    rows[n].label = "UPTIME";
    snprintf(rows[n++].value, 44, "%02lu:%02lu:%02lu  %luK",
             (unsigned long)(v.uptimeS / 3600), (unsigned long)((v.uptimeS / 60) % 60),
             (unsigned long)(v.uptimeS % 60), (unsigned long)v.heapKb);
}

uint32_t statusHash(int i, const char* value) {
    uint32_t h = HASH_SEED;
    hashU32(h, (uint32_t)i);
    hashStr(h, value);
    return hashDone(h);
}

void drawStatusRow(int i, const StatusRow& row) {
    const int pitch = statusPitch();
    const int ry = STATUS_PANEL_Y + 3 + i * pitch;
    const int labelH = 8;
    const int valueH = g_portrait ? 8 : 16;
    const int labelY = ry + (pitch - labelH) / 2;
    const int valueY = ry + (pitch - valueH) / 2;
    tft.fillRect(ROW_X, ry, rowW(), pitch, PANEL);
    text(1, ROW_X + 5, labelY, DIM, PANEL, row.label);
    text(g_portrait ? 1 : 2, g_portrait ? ROW_X + 62 : ROW_X + 84, valueY, FG, PANEL, row.value);
}

struct Prev {
    int screen;
    int headerState;
    int chipState[CHIP_COUNT];
    uint32_t rowHash[MAX_ROWS];
    uint32_t detailHash;
    uint32_t huntHash;
    uint32_t statusHash[7];
    int settingsState;
    int scanBar;
    uint32_t enumHash;
    uint32_t auxHash;
    int footCount;
    int8_t emptyState;
    FooterButton foot[FOOT_MAX];

    Prev() : screen(-1), headerState(-1), detailHash(0), huntHash(0), settingsState(-1),
             scanBar(-2), enumHash(0), auxHash(0), footCount(0), emptyState(-1) {
        for (int i = 0; i < CHIP_COUNT; i++) chipState[i] = -1;
        for (int i = 0; i < MAX_ROWS; i++) rowHash[i] = 0;
        for (int i = 0; i < 7; i++) statusHash[i] = 0;
    }
};

Prev g_prev;

void resetBodyPrev() {
    for (int i = 0; i < CHIP_COUNT; i++) g_prev.chipState[i] = -1;
    for (int i = 0; i < MAX_ROWS; i++) g_prev.rowHash[i] = 0;
    g_prev.detailHash = 0;
    g_prev.huntHash = 0;
    g_prev.enumHash = 0;
    g_prev.auxHash = 0;
    for (int i = 0; i < 7; i++) g_prev.statusHash[i] = 0;
    g_prev.settingsState = -1;
    g_prev.emptyState = -1;
    resetRowState();
}

void renderChips(const UiView& v) {
    const int wifiAll = radio::wifiCount() + radio::clientCount();
    const int counts[CHIP_COUNT] = {wifiAll + radio::bleCount(), wifiAll, radio::bleCount()};
    for (int i = 0; i < CHIP_COUNT; i++) {
        const int state = counts[i] * 2 + (v.filter == i ? 1 : 0);
        if (state != g_prev.chipState[i]) {
            drawChip(i, v.filter);
            g_prev.chipState[i] = state;
        }
    }
}

void renderList(const UiView& v) {
    const int n = radio::orderCount();
    if (n == 0) {
        const int8_t emptyState = v.scanning ? 1 : 0;
        if (g_prev.emptyState != emptyState) {
            tft.fillRect(ROW_X, LIST_Y, rowW(), visibleRows() * rowH(), PANEL);
            drawEmpty(v);
            for (int row = 0; row < MAX_ROWS; row++) g_prev.rowHash[row] = 0;
            resetRowState();
            g_prev.emptyState = emptyState;
        }
        return;
    }

    if (g_prev.emptyState >= 0) {
        tft.fillRect(ROW_X, LIST_Y, rowW(), visibleRows() * rowH(), PANEL);
        for (int row = 0; row < MAX_ROWS; row++) g_prev.rowHash[row] = 0;
        resetRowState();
        g_prev.emptyState = -1;
    }

    for (int row = 0; row < visibleRows(); row++) {
        const int index = v.top + row;
        const FieldSignal* s = (index >= 0 && index < n) ? radio::at(index) : nullptr;
        const uint32_t h = s != nullptr ? rowHash(s) : 0u;
        if (h != g_prev.rowHash[row]) {
            drawRow(row, s);
            g_prev.rowHash[row] = h;
        }
    }
}

void renderDetail(const UiView& v) {
    const uint32_t h = detailHash(v);
    if (h != g_prev.detailHash) {
        drawDetail(v);
        g_prev.detailHash = h;
    }
}

void renderStatus(const UiView& v) {
    StatusRow rows[7];
    buildStatus(v, rows);
    for (int i = 0; i < 7; i++) {
        const uint32_t h = statusHash(i, rows[i].value);
        if (h != g_prev.statusHash[i]) {
            drawStatusRow(i, rows[i]);
            g_prev.statusHash[i] = h;
        }
    }
}

void drawSettings() {
    tft.fillRoundRect(PANEL_X, SETTINGS_PANEL_Y, panelW(), settingsPanelH(), PANEL_R, PANEL);
    tft.drawRoundRect(PANEL_X, SETTINGS_PANEL_Y, panelW(), settingsPanelH(), PANEL_R, EDGE);

    const int top = settingsTop();
    const char* names[THEME_COUNT] = {"CLASSIC", "AMBER",    "GREEN",      "VIOLET",
                                     "WATERMELON", "BUBBLEGUM", "ICE", "FIRE"};
    text(2, PANEL_X + 10, top, FG, PANEL, "COLOR");
    for (int i = 0; i < THEME_COUNT; i++) {
        const int bx = settingThemeX(i);
        const int by = settingThemeY(i);
        const bool on = (i == g_theme);
        const uint16_t fill = on ? ACCENT : HEAD;
        const uint16_t fg = on ? BG : FG;
        tft.fillRoundRect(bx, by, setBtnW(), SETTING_THEME_H, 6, fill);
        textCenter(2, bx + setBtnW() / 2, by + SETTING_THEME_H / 2, fg, fill, names[i]);
        tft.drawRoundRect(bx, by, setBtnW(), SETTING_THEME_H, 6,
                          on ? ACCENT : kThemes[i].accent);
    }

    text(2, PANEL_X + 10, top + 99, FG, PANEL, "ORIENTATION");
    const char* onames[2] = {"LANDSCAPE", "PORTRAIT"};
    for (int i = 0; i < 2; i++) {
        const int bx = settingOrientX(i);
        const int by = settingOrientY();
        const bool on = ((g_portrait ? 1 : 0) == i);
        const uint16_t fill = on ? ACCENT : HEAD;
        const uint16_t fg = on ? BG : FG;
        tft.fillRoundRect(bx, by, setBtnW(), SETTING_ORIENT_H, 6, fill);
        textCenter(2, bx + setBtnW() / 2, by + SETTING_ORIENT_H / 2, fg, fill, onames[i]);
        tft.drawRoundRect(bx, by, setBtnW(), SETTING_ORIENT_H, 6, on ? ACCENT : EDGE);
    }

    const int tx = settingToolsX();
    const int ty = settingToolsY();
    tft.fillRoundRect(tx, ty, settingToolsW(), SETTING_TOOLS_H, 6, HEAD);
    textCenter(2, tx + settingToolsW() / 2, ty + SETTING_TOOLS_H / 2, FG, HEAD, "TOOLS >");
    tft.drawRoundRect(tx, ty, settingToolsW(), SETTING_TOOLS_H, 6, EDGE);
}

void renderSettings(const UiView& v) {
    (void)v;
    const int state = g_theme * 2 + (g_portrait ? 1 : 0);
    if (state != g_prev.settingsState) {
        drawSettings();
        g_prev.settingsState = state;
    }
}

constexpr int HUNT_HIST_MAX = 96;
int8_t g_huntHist[HUNT_HIST_MAX];
int g_huntHistCount = 0;
uint32_t g_huntHistGen = 1;
bool g_huntHaveTarget = false;
uint8_t g_huntLastType = 0;
uint8_t g_huntLastMac[6] = {0};
bool g_huntHaveSample = false;
uint32_t g_huntLastSeen = 0;
uint32_t g_huntLastStamp = 0;

uint16_t heatColor(int dbm) {
    if (dbm < -100) dbm = -100;
    if (dbm > -30) dbm = -30;
    // Blue (weak) -> cyan -> green -> yellow -> red (strong).
    static const uint8_t stops[5][3] = {
        {4, 8, 31}, {0, 31, 31}, {0, 31, 0}, {31, 31, 0}, {31, 4, 0},
    };
    const int pos = (dbm + 100) * 4;  // 0..280 over the 70 dB range
    int seg = pos / 70;
    if (seg > 3) seg = 3;
    const int frac = pos - seg * 70;
    const int r = stops[seg][0] + (stops[seg + 1][0] - stops[seg][0]) * frac / 70;
    const int g = stops[seg][1] + (stops[seg + 1][1] - stops[seg][1]) * frac / 70;
    const int b = stops[seg][2] + (stops[seg + 1][2] - stops[seg][2]) * frac / 70;
    return (uint16_t)((r << 11) | (g << 5) | b);
}

void huntTrack(const UiView& v) {
    const bool changed = !g_huntHaveTarget || g_huntLastType != v.huntType ||
                         memcmp(g_huntLastMac, v.huntMac, 6) != 0;
    if (changed) {
        g_huntHaveTarget = true;
        g_huntLastType = v.huntType;
        memcpy(g_huntLastMac, v.huntMac, 6);
        g_huntHistCount = 0;
        g_huntHaveSample = false;
        g_huntHistGen++;
    }
    const FieldSignal* s = radio::findSignal(v.huntType, v.huntMac);
    if (s == nullptr) return;
    if (g_huntHaveSample && s->seen == g_huntLastSeen && s->sweepStamp == g_huntLastStamp) return;
    g_huntHaveSample = true;
    g_huntLastSeen = s->seen;
    g_huntLastStamp = s->sweepStamp;
    if (g_huntHistCount >= HUNT_HIST_MAX) {
        memmove(g_huntHist, g_huntHist + 1, HUNT_HIST_MAX - 1);
        g_huntHistCount = HUNT_HIST_MAX - 1;
    }
    g_huntHist[g_huntHistCount++] = (int8_t)s->rssi;
    g_huntHistGen++;
}

uint32_t huntHash(const UiView& v) {
    uint32_t h = HASH_SEED;
    hashU32(h, g_huntHistGen);
    hashU32(h, (uint32_t)v.huntType);
    hashBytes(h, v.huntMac, 6);
    hashU32(h, (uint32_t)(int32_t)v.huntPeak);
    const FieldSignal* s = radio::findSignal(v.huntType, v.huntMac);
    hashU32(h, s != nullptr ? 1u : 0u);
    if (s != nullptr) hashU32(h, (uint32_t)(int32_t)s->rssi);
    return hashDone(h);
}

void drawHunt(const UiView& v) {
    const int px = PANEL_X + 6;
    const int py = HUNT_PANEL_Y + 6;
    const int pw = panelW() - 12;
    const int ph = huntPanelH() - 12;
    tft.fillRect(PANEL_X + 2, HUNT_PANEL_Y + 2, panelW() - 4, huntPanelH() - 4, PANEL);

    const FieldSignal* s = radio::findSignal(v.huntType, v.huntMac);
    const bool heard = s != nullptr;
    const bool hasPeak = v.huntPeak > -127;
    char buf[32];
    if (heard) snprintf(buf, sizeof buf, "RSSI %d", (int)s->rssi);
    else snprintf(buf, sizeof buf, "RSSI --");
    text(2, px + 2, py, heard ? FG : DIM, PANEL, buf);
    if (hasPeak) snprintf(buf, sizeof buf, "MAX %d", v.huntPeak);
    else snprintf(buf, sizeof buf, "MAX --");
    textRight(2, px + pw - 2, py, AMBER, PANEL, buf);

    const int wy = py + 22;
    const int wh = ph - 22;
    if (wh < 8) return;
    tft.fillRect(px, wy, pw, wh, BG);

    // Faint level grid at -90, -75, -60 and -45 dBm.
    static const int gridDbm[4] = {-90, -75, -60, -45};
    for (int i = 0; i < 4; i++) {
        const int gy = wy + wh - (gridDbm[i] + 100) * wh / 70;
        if (gy > wy && gy < wy + wh) tft.fillRect(px, gy, pw, 1, HEAD);
    }

    // Waterfall: one colored bar per RSSI sample, oldest left, newest right.
    const int pitch = 4;
    const int barW = 3;
    const int cols = pw / pitch;
    const int n = g_huntHistCount < cols ? g_huntHistCount : cols;
    const int x0 = px + (pw - cols * pitch) / 2 + (cols - n) * pitch;
    for (int i = 0; i < n; i++) {
        int dbm = g_huntHist[g_huntHistCount - n + i];
        if (dbm < -100) dbm = -100;
        if (dbm > -30) dbm = -30;
        int h = (dbm + 100) * wh / 70;
        if (h < 2) h = 2;
        if (h > wh) h = wh;
        tft.fillRect(x0 + i * pitch, wy + wh - h, barW, h, heatColor(dbm));
    }

    // Dotted line at the max RSSI level.
    if (hasPeak) {
        int dbm = v.huntPeak;
        if (dbm < -100) dbm = -100;
        if (dbm > -30) dbm = -30;
        int pyy = wy + wh - (dbm + 100) * wh / 70;
        if (pyy < wy) pyy = wy;
        if (pyy > wy + wh - 1) pyy = wy + wh - 1;
        for (int gx = px; gx < px + pw; gx += 6) {
            const int w = (gx + 3 <= px + pw) ? 3 : (px + pw - gx);
            tft.fillRect(gx, pyy, w, 1, FG);
        }
    }
}

void renderHunt(const UiView& v) {
    huntTrack(v);
    const uint32_t h = huntHash(v);
    if (h != g_prev.huntHash) {
        drawHunt(v);
        g_prev.huntHash = h;
    }
}

uint32_t enumHash(const UiView& v) {
    uint32_t h = HASH_SEED;
    hashStr(h, v.enumText);
    hashU32(h, v.enumBusy ? 1u : 0u);
    hashU32(h, (uint32_t)v.enumPage);
    return hashDone(h);
}

void drawEnum(const UiView& v) {
    tft.fillRect(PANEL_X + 2, ENUM_PANEL_Y + 2, panelW() - 4, enumPanelH() - 4, PANEL);
    const int x = PANEL_X + 10;
    const int top = ENUM_PANEL_Y + 6;
    text(2, x, top, ACCENT, PANEL, "GATT ENUM");
    const int pages = enumPages(v.enumText);
    int page = v.enumPage;
    if (page >= pages) page = pages - 1;
    if (page < 0) page = 0;
    char pg[24];
    snprintf(pg, sizeof pg, "%d/%d", page + 1, pages);
    textRight(1, PANEL_X + panelW() - 10, top + 4, DIM, PANEL, pg);

    const int per = enumLinesPerPage();
    int maxChars = (panelW() - 20) / 6;
    if (maxChars < 8) maxChars = 8;
    const char* p = v.enumText;
    int lineIdx = 0;
    int drawn = 0;
    while (*p != '\0' && drawn < per) {
        const char* end = p;
        while (*end != '\0' && *end != '\n') end++;
        size_t n = (size_t)(end - p);
        if (lineIdx >= page * per) {
            char line[96];
            if ((int)n > maxChars) n = (size_t)maxChars;
            if (n >= sizeof line) n = sizeof line - 1;
            memcpy(line, p, n);
            line[n] = '\0';
            text(1, x, top + 26 + drawn * 12, DIM, PANEL, line);
            drawn++;
        }
        lineIdx++;
        if (*end == '\0') break;
        p = end + 1;
    }
    if (drawn == 0) text(1, x, top + 26, DIM, PANEL, "(empty)");
}

void renderEnum(const UiView& v) {
    const uint32_t h = enumHash(v);
    if (h != g_prev.enumHash) {
        drawEnum(v);
        g_prev.enumHash = h;
    }
}

bool isAuxScreen(int screen) {
    return screen == UI_TOOLS || screen == UI_CHANNELS || screen == UI_PROBES ||
           screen == UI_WPS || screen == UI_SECURITY || screen == UI_ALERTS ||
           screen == UI_PHANTOM || screen == UI_PACKETMON || screen == UI_SPAM;
}

const char* auxTitle(int screen) {
    switch (screen) {
        case UI_TOOLS: return "RECON TOOLS";
        case UI_CHANNELS: return "CHANNELS";
        case UI_PROBES: return "PROBE WATCH";
        case UI_WPS: return "WPS SURVEY";
        case UI_SECURITY: return "SECURITY SURVEY";
        case UI_ALERTS: return "ALERTS";
        case UI_PHANTOM: return "PHANTOM HONEYPOT";
        case UI_PACKETMON: return "PACKET MONITOR";
        case UI_SPAM: return "BLE SPAM";
        default: return "";
    }
}

void auxRightText(const char* s) {
    tft.fillRect(screenW() / 2, BODY_Y, screenW() / 2, LIST_PANEL_Y - BODY_Y, BG);
    textRight(1, PANEL_X + panelW() - 8, CHIP_Y + 9, DIM, BG, s);
}

void drawAuxRow(int row, const char* tag, uint16_t tagCol, const char* title, uint16_t titleCol,
                const char* sub, uint16_t subCol, const char* right, uint16_t rightCol) {
    const int y = LIST_Y + row * rowH();
    tft.fillRect(ROW_X, y, rowW(), rowH(), PANEL);
    int tx = ROW_X + 4;
    if (tag != nullptr && tag[0] != '\0') {
        tft.fillRoundRect(ROW_X + 5, y + 5, 16, 15, 4, tagCol);
        textCenter(1, ROW_X + 13, y + 12, BG, tagCol, tag);
        tx = ROW_X + 28;
    }
    char line[80];
    const int titleChars = (rowW() - (tx - ROW_X) - 46) / 8;
    copyClip(line, sizeof line, title, (size_t)(titleChars > 1 ? titleChars : 1));
    text(2, tx, y + 1, titleCol, PANEL, line);
    if (sub != nullptr) {
        const int subChars = (rowW() - (tx - ROW_X) - 6) / 6;
        copyClip(line, sizeof line, sub, (size_t)(subChars > 1 ? subChars : 1));
        text(1, tx, y + 16, subCol, PANEL, line);
    }
    if (right != nullptr && right[0] != '\0') {
        textRight(2, ROW_X + rowW() - 4, y + 1, rightCol, PANEL, right);
    }
}

uint32_t auxHash(const UiView& v) {
    uint32_t h = HASH_SEED;
    hashU32(h, (uint32_t)v.screen);
    hashU32(h, (uint32_t)v.toolTop);
    if (v.screen == UI_TOOLS) {
        hashStr(h, v.notice);
        hashU32(h, radio::streamMode());
        hashU32(h, phantom::active() ? 1u : 0u);
    } else if (v.screen == UI_CHANNELS) {
        for (int ch = 1; ch <= 13; ch++) {
            hashU32(h, (uint32_t)radio::channelFrameRate((uint8_t)ch));
            hashU32(h, (uint32_t)radio::channelApCount((uint8_t)ch));
        }
        hashU32(h, radio::bleAdvCount());
    } else if (v.screen == UI_PROBES) {
        for (int i = 0; i < radio::tableCount(); i++) {
            const FieldSignal* s = radio::tableAt(i);
            if (s == nullptr || s->type != SIG_WIFI_CLIENT || s->probes == 0) continue;
            hashBytes(h, s->mac, 6);
            hashStr(h, s->name);
            const ClientInfo* ci = radio::clientInfo(s);
            if (ci != nullptr) {
                hashStr(h, ci->hostname);
                hashU32(h, ci->dhcpType);
            }
            hashStr(h, s->vendor);
            hashU32(h, s->probes);
            hashU32(h, s->frames);
            hashU32(h, (uint32_t)(int32_t)s->rssi);
            hashU32(h, (uint32_t)s->channel);
        }
    } else if (v.screen == UI_WPS || v.screen == UI_SECURITY) {
        for (int i = 0; i < radio::tableCount(); i++) {
            const FieldSignal* s = radio::tableAt(i);
            if (s == nullptr || s->type != SIG_WIFI) continue;
            if (v.screen == UI_WPS && !(s->wps & 1)) continue;
            hashBytes(h, s->mac, 6);
            hashStr(h, s->name);
            hashStr(h, s->vendor);
            hashU32(h, (uint32_t)(int32_t)s->rssi);
            hashU32(h, s->channel);
            hashU32(h, s->auth);
            hashU32(h, s->akm);
            hashU32(h, s->pmf);
            hashU32(h, s->wps);
        }
    } else if (v.screen == UI_ALERTS) {
        for (int i = 0; i < radio::alertCount(); i++) {
            radio::AlertInfo a;
            if (!radio::alertAt(i, a)) continue;
            hashU32(h, a.hits);
            hashU32(h, a.lastMs);
            hashStr(h, a.detail);
        }
    } else if (v.screen == UI_PACKETMON) {
        hashU32(h, radio::packetMonActive() ? 1u : 0u);
        hashU32(h, radio::packetMonFiltered() ? 1u : 0u);
        uint8_t fm[6] = {0};
        radio::packetMonFilterMac(fm);
        hashBytes(h, fm, 6);
        hashU32(h, radio::packetMonRate());
        hashU32(h, radio::packetMonTotal());
        hashU32(h, radio::packetMonMgmt());
        hashU32(h, radio::packetMonCtrl());
        hashU32(h, radio::packetMonData());
        hashU32(h, radio::packetMonChannel());
        hashU32(h, (uint32_t)radio::packetMonCount());
        for (int i = 0; i < 4; i++) {
            radio::PacketInfo pk;
            if (!radio::packetMonPacket(i, pk)) break;
            hashU32(h, pk.len);
            hashU32(h, (uint32_t)(int32_t)pk.rssi);
            hashU32(h, pk.channel);
            hashU32(h, pk.type);
            hashBytes(h, pk.tx, 6);
            hashBytes(h, pk.rx, 6);
        }
    } else if (v.screen == UI_SPAM) {
        hashU32(h, blespam::isRunning() ? 1u : 0u);
        hashU32(h, (uint32_t)blespam::mode());
        hashU32(h, blespam::packets());
    } else if (v.screen == UI_PHANTOM) {
        hashU32(h, phantom::active() ? 1u : 0u);
        hashStr(h, phantom::ssid());
        hashBytes(h, phantom::bssid(), 6);
        hashStr(h, phantom::portalTitle());
        hashU32(h, phantom::hits());
        hashU32(h, (uint32_t)phantom::clientCount());
        for (int i = 0; i < phantom::clientCount(); i++) {
            const phantom::Client* c = phantom::clientAt(i);
            if (c == nullptr) continue;
            hashBytes(h, c->mac, 6);
            hashU32(h, (uint32_t)(int32_t)c->rssi);
            hashU32(h, c->dwellMs / 1000UL);
        }
    }
    return hashDone(h);
}

void drawTools(const UiView& v) {
    const int rows = visibleRows();
    for (int row = 0; row < rows; row++) {
        const int idx = v.toolTop + row;
        if (idx < 0 || idx >= TOOL_COUNT) continue;
        char num[4];
        snprintf(num, sizeof num, "%d", idx + 1);
        char sub[64];
        if (idx == 5) {
            snprintf(sub, sizeof sub, "test AP + portal: %s", phantom::active() ? "ON" : "OFF");
        } else if (idx == 7) {
            const uint8_t mode = radio::streamMode();
            snprintf(sub, sizeof sub, "USB capture: %s", mode == 1 ? "PCAP ON" : (mode == 2 ? "HEX ON" : "OFF"));
        } else if (idx == 9) {
            snprintf(sub, sizeof sub, "test adverts: %s",
                     blespam::isRunning() ? blespam::modeName(blespam::mode()) : "OFF");
        } else {
            copyClip(sub, sizeof sub, kTools[idx].sub, sizeof sub - 1);
        }
        drawAuxRow(row, num, HEAD, kTools[idx].title, FG, sub, DIM, nullptr, DIM);
    }
    char pg[24];
    const int pages = (TOOL_COUNT + rows - 1) / rows;
    const int page = (v.toolTop / rows) + 1;
    if (v.notice[0] != '\0') {
        char nb[26];
        copyClip(nb, sizeof nb, v.notice, 22);
        auxRightText(nb);
    } else {
        snprintf(pg, sizeof pg, "%d/%d", page, pages > 0 ? pages : 1);
        auxRightText(pg);
    }
}

void drawProbes(const UiView& v) {
    const FieldSignal* items[AUX_SORT_MAX];
    int n = 0;
    for (int i = 0; i < radio::tableCount() && n < AUX_SORT_MAX; i++) {
        const FieldSignal* s = radio::tableAt(i);
        if (s != nullptr && s->type == SIG_WIFI_CLIENT && s->probes > 0) items[n++] = s;
    }
    for (int i = 1; i < n; i++) {
        const FieldSignal* key = items[i];
        int j = i - 1;
        while (j >= 0 && (items[j]->probes < key->probes ||
                          (items[j]->probes == key->probes && items[j]->rssi < key->rssi))) {
            items[j + 1] = items[j];
            j--;
        }
        items[j + 1] = key;
    }
    if (n == 0) {
        text(2, ROW_X + 8, LIST_Y + 18, DIM, PANEL, "no probe requests yet");
        text(1, ROW_X + 8, LIST_Y + 44, DIM, PANEL, "Run a scan to listen for probes.");
    }
    char buf[64];
    for (int row = 0; row < visibleRows(); row++) {
        const int idx = v.toolTop + row;
        if (idx < 0 || idx >= n) continue;
        const FieldSignal* s = items[idx];
        char title[64];
        copyClip(title, sizeof title, s->name[0] ? s->name : "(no SSID)", 32);
        snprintf(buf, sizeof buf, "probes %lu  frames %lu  %s", (unsigned long)s->probes,
                 (unsigned long)s->frames, wifiMaker(s));
        char rs[8];
        snprintf(rs, sizeof rs, "%d", (int)s->rssi);
        drawAuxRow(row, "P", PURPLE, title, PURPLE, buf, DIM, rs, s->rssi > -70 ? FG : DIM);
    }
    snprintf(buf, sizeof buf, "%d probes", n);
    auxRightText(buf);
}

void drawWps(const UiView& v) {
    const FieldSignal* items[AUX_SORT_MAX];
    int n = 0;
    for (int i = 0; i < radio::tableCount() && n < AUX_SORT_MAX; i++) {
        const FieldSignal* s = radio::tableAt(i);
        if (s != nullptr && s->type == SIG_WIFI && (s->wps & 1)) items[n++] = s;
    }
    for (int i = 1; i < n; i++) {
        const FieldSignal* key = items[i];
        int j = i - 1;
        while (j >= 0 && items[j]->rssi < key->rssi) {
            items[j + 1] = items[j];
            j--;
        }
        items[j + 1] = key;
    }
    if (n == 0) {
        text(2, ROW_X + 8, LIST_Y + 18, DIM, PANEL, "no WPS access points yet");
        text(1, ROW_X + 8, LIST_Y + 44, DIM, PANEL, "Beacon IEs fill this on the next sweep.");
    }
    char buf[80];
    for (int row = 0; row < visibleRows(); row++) {
        const int idx = v.toolTop + row;
        if (idx < 0 || idx >= n) continue;
        const FieldSignal* s = items[idx];
        char title[64];
        copyClip(title, sizeof title, s->name[0] ? s->name : "(no SSID)", 32);
        snprintf(buf, sizeof buf, "WPS %s %s  ch %u  %s", (s->wps & 2) ? "locked" : "unlocked",
                 (s->wps & 4) ? "configured" : "unconfigured", (unsigned)s->channel, wifiMaker(s));
        char rs[8];
        snprintf(rs, sizeof rs, "%d", (int)s->rssi);
        drawAuxRow(row, "W", GREEN, title, FG, buf, DIM, rs, s->rssi > -70 ? FG : DIM);
    }
    snprintf(buf, sizeof buf, "%d WPS", n);
    auxRightText(buf);
}

int securityRank(const FieldSignal* s) {
    const char* lvl = wifiSecurityLevel(s->auth);
    if (strcmp(lvl, "OPEN") == 0) return 0;
    if (strcmp(lvl, "LOW") == 0) return 1;
    if (strcmp(lvl, "MEDIUM") == 0) return 2;
    return 3;
}

void drawSecurity(const UiView& v) {
    const FieldSignal* items[AUX_SORT_MAX];
    int n = 0;
    for (int i = 0; i < radio::tableCount() && n < AUX_SORT_MAX; i++) {
        const FieldSignal* s = radio::tableAt(i);
        if (s != nullptr && s->type == SIG_WIFI) items[n++] = s;
    }
    for (int i = 1; i < n; i++) {
        const FieldSignal* key = items[i];
        int j = i - 1;
        while (j >= 0 && (securityRank(items[j]) > securityRank(key) ||
                          (securityRank(items[j]) == securityRank(key) && items[j]->rssi < key->rssi))) {
            items[j + 1] = items[j];
            j--;
        }
        items[j + 1] = key;
    }
    if (n == 0) {
        text(2, ROW_X + 8, LIST_Y + 18, DIM, PANEL, "no access points yet");
    }
    char buf[80];
    for (int row = 0; row < visibleRows(); row++) {
        const int idx = v.toolTop + row;
        if (idx < 0 || idx >= n) continue;
        const FieldSignal* s = items[idx];
        char title[64];
        copyClip(title, sizeof title, s->name[0] ? s->name : "(no SSID)", 32);
        const char* pmf = (s->pmf & 2) ? "req" : ((s->pmf & 1) ? "cap" : "off");
        const char* wps = !(s->wps & 1) ? "off" : ((s->wps & 2) ? "locked" : "on");
        snprintf(buf, sizeof buf, "%s  PMF %s  WPS %s  ch %u", radio::authSuiteLabel(s), pmf, wps,
                 (unsigned)s->channel);
        const char* lvl = wifiSecurityLevel(s->auth);
        const char* shortLvl = strcmp(lvl, "MEDIUM") == 0 ? "MED" : lvl;
        uint16_t col = FG;
        if (strcmp(lvl, "OPEN") == 0 || strcmp(lvl, "LOW") == 0) col = AMBER;
        else if (strcmp(lvl, "HIGH") == 0) col = GREEN;
        char rl[8];
        snprintf(rl, sizeof rl, "%s", shortLvl);
        drawAuxRow(row, "S", col, title, FG, buf, DIM, rl, col);
    }
    snprintf(buf, sizeof buf, "%d APs", n);
    auxRightText(buf);
}

void drawAlerts(const UiView& v) {
    char buf[80];
    const int rows = visibleRows();
    for (int row = 0; row < rows; row++) {
        const int idx = v.toolTop + row;
        if (idx < 0 || idx >= radio::alertCount()) continue;
        radio::AlertInfo a;
        if (!radio::alertAt(idx, a)) continue;
        const uint32_t ageS = a.hits > 0 ? (millis() - a.lastMs) / 1000UL : 0;
        if (a.hits > 0) snprintf(buf, sizeof buf, "%u hits  %s", (unsigned)a.hits, a.detail);
        else snprintf(buf, sizeof buf, "no hits");
        char ar[16] = "";
        if (a.hits > 0) snprintf(ar, sizeof ar, "%lus", (unsigned long)ageS);
        const uint16_t col = a.hits > 0 ? RED : DIM;
        drawAuxRow(row, "!", a.hits > 0 ? RED : HEAD, a.name, a.hits > 0 ? AMBER : DIM,
                   buf, col, ar, col);
    }
    const int pages = (radio::alertCount() + rows - 1) / rows;
    snprintf(buf, sizeof buf, "%d/%d", (v.toolTop / rows) + 1, pages > 0 ? pages : 1);
    auxRightText(buf);
}

void drawChannels(const UiView& v) {
    (void)v;
    const int x = PANEL_X + 10;
    const int pw = panelW() - 20;
    const int top = LIST_PANEL_Y + 8;
    const int panelBottom = LIST_PANEL_Y + listPanelH();
    text(1, x, top, DIM, PANEL, "2.4 GHz FRAMES/S");
    char buf[32];
    snprintf(buf, sizeof buf, "BLE ADS %lu", (unsigned long)radio::bleAdvCount());
    textRight(1, x + pw, top, DIM, PANEL, buf);

    const int barTop = top + 20;
    const int barBottom = panelBottom - 20;
    const int barH = barBottom - barTop;
    int maxRate = 1;
    int maxAp = 1;
    for (int ch = 1; ch <= 13; ch++) {
        const int r = radio::channelFrameRate((uint8_t)ch);
        if (r > maxRate) maxRate = r;
        const int ap = radio::channelApCount((uint8_t)ch);
        if (ap > maxAp) maxAp = ap;
    }
    bool any = false;
    const int slot = pw / 13;
    const int barW = slot > 8 ? slot - 4 : slot - 1;
    for (int i = 0; i < 13; i++) {
        const int ch = i + 1;
        const int rate = radio::channelFrameRate((uint8_t)ch);
        const int aps = radio::channelApCount((uint8_t)ch);
        const int bx = x + i * slot + (slot - barW) / 2;
        tft.fillRect(bx, barTop, barW, barH, BG);
        int hgt = 0;
        if (rate > 0) {
            hgt = rate * barH / maxRate;
            if (hgt < 1) hgt = 1;
        }
        if (hgt > 0) {
            tft.fillRect(bx, barTop + barH - hgt, barW, hgt, aps > 0 ? ACCENT : EDGE);
            any = true;
        }
        if (aps > 0) {
            const int ah = aps * barH / maxAp;
            tft.fillRect(bx, barTop + barH - (ah > 0 ? ah : 1) - 1, 2, 2, GREEN);
        }
        char chs[4];
        snprintf(chs, sizeof chs, "%d", ch);
        textCenter(1, bx + barW / 2, barTop + barH + 10, aps > 0 ? GREEN : DIM, PANEL, chs);
    }
    if (!any) {
        text(1, x + 4, barTop + barH / 2 - 4, DIM, PANEL, "run a scan for channel noise");
    }
    auxRightText("CH 1-13");
}

void drawPhantom(const UiView& v) {
    (void)v;
    const int x = PANEL_X + 10;
    const int pw = panelW() - 20;
    const int chars = pw / 6;
    int y = LIST_PANEL_Y + 8;
    const bool on = phantom::active();
    char buf[96];
    char line[80];
    snprintf(buf, sizeof buf, "HONEYPOT %s", on ? "ON" : "OFF");
    text(2, x, y, on ? GREEN : DIM, PANEL, buf);
    snprintf(buf, sizeof buf, "HITS %lu", (unsigned long)phantom::hits());
    textRight(2, x + pw, y, phantom::hits() > 0 ? RED : DIM, PANEL, buf);
    y += 20;
    snprintf(buf, sizeof buf, "SSID %s  >", phantom::ssid());
    copyClip(line, sizeof line, buf, (size_t)chars);
    text(1, x, y, FG, PANEL, line);
    y += 11;
    char mac[18];
    phantom::formatBssid(mac);
    snprintf(buf, sizeof buf, "BSSID %s  >", mac);
    copyClip(line, sizeof line, buf, (size_t)chars);
    text(1, x, y, FG, PANEL, line);
    y += 11;
    snprintf(buf, sizeof buf, "PORTAL %s  >", phantom::portalTitle());
    copyClip(line, sizeof line, buf, (size_t)chars);
    text(1, x, y, FG, PANEL, line);
    y += 12;
    snprintf(buf, sizeof buf, "CLIENTS %d", phantom::clientCount());
    text(1, x, y, DIM, PANEL, buf);
    y += 10;
    const int count = phantom::clientCount();
    const int hintY = LIST_PANEL_Y + listPanelH() - 12;
    if (count == 0) {
        text(1, x, y, DIM, PANEL, on ? "none yet" : "tap ON to start the bait AP");
    } else {
        for (int i = 0; i < count; i++) {
            const phantom::Client* c = phantom::clientAt(i);
            if (c == nullptr) continue;
            char cm[18];
            radio::formatMac(c->mac, cm);
            snprintf(buf, sizeof buf, "%s  %d dBm  %lus", cm, (int)c->rssi,
                     (unsigned long)(c->dwellMs / 1000UL));
            text(1, x, y, PURPLE, PANEL, buf);
            y += 10;
            if (y > hintY - 10) break;
        }
    }
    text(1, x, hintY, DIM, PANEL, "tap SSID / BSSID / PORTAL to change");
    auxRightText(on ? "ON" : "OFF");
}

void drawPacketMon(const UiView& v) {
    (void)v;
    const int x = PANEL_X + 10;
    const int pw = panelW() - 20;
    const int top = LIST_PANEL_Y + 6;
    const bool on = radio::packetMonActive();
    const bool filtered = radio::packetMonFiltered();
    char buf[96];
    char line[80];
    snprintf(buf, sizeof buf, "%s", on ? (filtered ? "FILTER ON" : "MONITOR ON") : "MONITOR OFF");
    text(2, x, top, on ? GREEN : DIM, PANEL, buf);
    snprintf(buf, sizeof buf, "%lu f/s", (unsigned long)radio::packetMonRate());
    textRight(2, x + pw, top, on ? AMBER : DIM, PANEL, buf);
    snprintf(buf, sizeof buf, "TOTAL %lu  MGMT %lu  CTRL %lu  DATA %lu",
             (unsigned long)radio::packetMonTotal(), (unsigned long)radio::packetMonMgmt(),
             (unsigned long)radio::packetMonCtrl(), (unsigned long)radio::packetMonData());
    const int statChars = pw / 6;
    copyClip(line, sizeof line, buf, (size_t)(statChars > 1 ? statChars : 1));
    text(1, x, top + 18, DIM, PANEL, line);

    const int rows = g_portrait ? 6 : 4;
    int y = top + 32;
    char filterLabel[20] = "";
    if (filtered) {
        uint8_t fm[6];
        radio::packetMonFilterMac(fm);
        radio::formatMac(fm, filterLabel);
    }
    const int count = radio::packetMonCount();
    if (count == 0) {
        const char* msg = !on ? "tap START to listen"
                              : (filtered ? "waiting for its frames..." : "waiting for 802.11 frames...");
        text(1, x, y, DIM, PANEL, msg);
        auxRightText(filtered ? filterLabel : (on ? "ON" : "OFF"));
        return;
    }

    const int subChars = (rowW() - 28 - 6) / 6;
    for (int r = 0; r < rows; r++) {
        radio::PacketInfo pk;
        if (!radio::packetMonPacket(r, pk)) break;
        const char tag = pk.type == 0 ? 'M' : (pk.type == 1 ? 'C' : 'D');
        const uint16_t col = pk.type == 0 ? GREEN : (pk.type == 1 ? BLUE : PURPLE);
        tft.fillRect(ROW_X, y, rowW(), rowH(), PANEL);
        tft.fillRoundRect(ROW_X + 5, y + 5, 16, 15, 4, col);
        char ts[2] = {tag, '\0'};
        textCenter(1, ROW_X + 13, y + 12, BG, col, ts);
        char tx[18];
        char rx[18];
        radio::formatMac(pk.tx, tx);
        radio::formatMac(pk.rx, rx);
        text(2, ROW_X + 28, y + 1, FG, PANEL, tx);
        snprintf(buf, sizeof buf, "ch %u  %d dBm  len %u  to %s", (unsigned)pk.channel,
                 (int)pk.rssi, (unsigned)pk.len, rx);
        copyClip(line, sizeof line, buf, (size_t)(subChars > 1 ? subChars : 1));
        text(1, ROW_X + 28, y + 16, DIM, PANEL, line);
        y += rowH();
    }
    auxRightText(filtered ? filterLabel : (on ? "ON" : "OFF"));
}

void drawSpam(const UiView& v) {
    (void)v;
    static const char* const kTitles[5] = {"APPLE", "MICROSOFT", "SAMSUNG", "GOOGLE", "RANDOM"};
    static const char* const kSubs[5] = {
        "AirPods, Beats, Apple TV, HomePod popups",
        "Swift Pair beacon with a device name",
        "Galaxy Buds and Galaxy Watch popups",
        "Fast Pair model popup",
        "Mix of Apple, Microsoft, Samsung and Google",
    };
    const bool on = blespam::isRunning();
    const blespam::Mode cur = blespam::mode();
    for (int row = 0; row < 5; row++) {
        const blespam::Mode m = (blespam::Mode)(row + 1);
        const bool active = on && cur == m;
        char num[4];
        snprintf(num, sizeof num, "%d", row + 1);
        drawAuxRow(row, num, active ? GREEN : HEAD, kTitles[row], active ? GREEN : FG, kSubs[row], DIM,
                   active ? "ON" : nullptr, GREEN);
    }
    char buf[32];
    snprintf(buf, sizeof buf, "%s %lu", on ? blespam::modeName(cur) : "OFF",
             (unsigned long)blespam::packets());
    auxRightText(buf);
}

void renderAux(const UiView& v) {
    const uint32_t h = auxHash(v);
    if (h == g_prev.auxHash) return;
    tft.fillRect(PANEL_X + 2, LIST_PANEL_Y + 2, panelW() - 4, listPanelH() - 4, PANEL);
    switch (v.screen) {
        case UI_TOOLS: drawTools(v); break;
        case UI_CHANNELS: drawChannels(v); break;
        case UI_PROBES: drawProbes(v); break;
        case UI_WPS: drawWps(v); break;
        case UI_SECURITY: drawSecurity(v); break;
        case UI_ALERTS: drawAlerts(v); break;
        case UI_PHANTOM: drawPhantom(v); break;
        case UI_PACKETMON: drawPacketMon(v); break;
        case UI_SPAM: drawSpam(v); break;
        default: break;
    }
    g_prev.auxHash = h;
}

int headerBarInset(int localY) {
    const int r = 8;
    int dy = 0;
    if (localY >= HEAD_H - r) dy = localY - (HEAD_H - r);
    else if (localY < r) dy = r - 1 - localY;
    else return 0;
    const int v = r * r - dy * dy;
    if (v <= 0) return r;
    int d = 0;
    while ((d + 1) * (d + 1) <= v) d++;
    return r - d;
}

/** Fills the full-width header loading bar from percent [from] to [to]. */
void headerBarFill(int from, int to, uint16_t color) {
    if (to <= from) return;
    for (int row = 0; row < 3; row++) {
        const int local = HEAD_H - 4 + row;
        const int inset = headerBarInset(local);
        const int x0 = HEAD_X + inset;
        const int w = headW() - 2 * inset;
        int a = x0 + w * from / 100;
        int b = x0 + w * to / 100;
        if (a < x0) a = x0;
        if (b > x0 + w) b = x0 + w;
        if (b > a) tft.fillRect(a, HEAD_Y + local, b - a, 1, color);
    }
}

void renderFooter(const UiView& v) {
    const int count = footerCount();
    if (count != g_prev.footCount) {
        tft.fillRect(0, footY() - 1, screenW(), screenH() - (footY() - 1), BG);
        for (int i = 0; i < FOOT_MAX; i++) g_prev.foot[i] = FooterButton();
        g_prev.footCount = count;
    }
    for (int slot = 0; slot < count; slot++) {
        const FooterButton b = footerSpec(v, slot);
        if (!sameButton(b, g_prev.foot[slot])) {
            drawFooterButton(slot, b);
            g_prev.foot[slot] = b;
        }
    }
}

}  // namespace

namespace ui {

void begin() {
    Preferences prefs;
    if (prefs.begin("cyd", true)) {
        g_theme = prefs.getUChar("theme", 0);
        g_portrait = prefs.getUChar("portrait", 0) != 0;
        prefs.end();
    }
    if (g_theme >= THEME_COUNT) g_theme = 0;
    applyTheme(g_theme);

    tft.init();
    tft.setRotation(g_portrait ? 0 : 1);
    pinMode(PIN_TFT_BL, OUTPUT);
    digitalWrite(PIN_TFT_BL, HIGH);
    tft.fillScreen(BG);
    tft.setTextPadding(0);
    tft.setTextWrap(false);
    g_prev = Prev();
    resetRowState();
}

void backlight(uint8_t pct) { digitalWrite(PIN_TFT_BL, pct > 0 ? HIGH : LOW); }

bool portrait() { return g_portrait; }

void setPortrait(bool on) {
    if (g_portrait == on) return;
    g_portrait = on;
    saveSetting("portrait", on ? 1 : 0);
    tft.setRotation(g_portrait ? 0 : 1);
    tft.fillScreen(BG);
    tft.setTextPadding(0);
    tft.setTextWrap(false);
    g_prev = Prev();
    resetRowState();
}

int theme() { return g_theme; }

void setTheme(int index) {
    if (index < 0 || index >= THEME_COUNT || index == g_theme) return;
    applyTheme(index);
    saveSetting("theme", (uint8_t)g_theme);
    tft.fillScreen(BG);
    tft.setTextPadding(0);
    tft.setTextWrap(false);
    g_prev = Prev();
    resetRowState();
}

void render(const UiView& v) {
    int fc = 4;
    if (v.screen == UI_DETAIL) fc = 5;
    g_footCount = fc;

    const int hs = headerState(v);
    if (hs != g_prev.headerState) {
        drawHeader(v);
        g_prev.headerState = hs;
        g_prev.scanBar = -1;
    }

    // Full-width loading bar along the bottom of the header while a sweep runs.
    int bar = -1;
    if (v.scanning) {
        bar = v.scanProgress;
        if (bar < 0) bar = 0;
        if (bar > 100) bar = 100;
    }
    if (bar != g_prev.scanBar) {
        const int prevBar = g_prev.scanBar;
        if (prevBar >= 0 && bar < prevBar) headerBarFill(bar < 0 ? 0 : bar, prevBar, HEAD);
        if (bar > 0 && bar > prevBar) headerBarFill(prevBar < 0 ? 0 : prevBar, bar, ACCENT);
        g_prev.scanBar = bar;
    }

    if (v.screen != g_prev.screen) {
        tft.fillRect(0, BODY_Y, screenW(), footY() - BODY_Y, BG);
        resetBodyPrev();
        if (v.screen == UI_DETAIL) {
            drawPanel(DETAIL_PANEL_Y, detailPanelH());
        } else if (v.screen == UI_LIST) {
            drawPanel(LIST_PANEL_Y, listPanelH());
        } else if (v.screen == UI_STATUS) {
            drawPanel(STATUS_PANEL_Y, statusPanelH());
        } else if (v.screen == UI_HUNT) {
            drawPanel(HUNT_PANEL_Y, huntPanelH());
        } else if (v.screen == UI_ENUM) {
            drawPanel(ENUM_PANEL_Y, enumPanelH());
        } else if (isAuxScreen(v.screen)) {
            text(2, CHIP_X0 + 6, CHIP_Y + 3, FG, BG, auxTitle(v.screen));
            drawPanel(LIST_PANEL_Y, listPanelH());
        }
        g_prev.screen = v.screen;
    }

    if (v.screen == UI_DETAIL) {
        renderDetail(v);
    } else if (v.screen == UI_SETTINGS) {
        renderSettings(v);
    } else if (v.screen == UI_HUNT) {
        renderHunt(v);
    } else if (v.screen == UI_ENUM) {
        renderEnum(v);
    } else if (isAuxScreen(v.screen)) {
        renderAux(v);
    } else {
        renderChips(v);
        if (v.screen == UI_STATUS) {
            renderStatus(v);
        } else {
            renderList(v);
        }
    }

    renderFooter(v);
}

}  // namespace ui
