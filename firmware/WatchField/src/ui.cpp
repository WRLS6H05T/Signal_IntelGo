#include "ui.h"

#include <Arduino.h>
#include <Preferences.h>
#include <esp_heap_caps.h>
#include "gfx_compat.h"
#include "hw.h"
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include <math.h>

#include "board.h"
#include "blelink.h"
#include "blephantom.h"
#include "blespam.h"
#include "oui.h"
#include "phantom.h"
#include "radio.h"
#include "decoder.h"
#include "sdr.h"
#include "speaker.h"
#include "storage.h"

namespace ui {
bool g_portrait = true;
bool g_flip = false;
int g_footCount = 4;
int g_footRoundSlot = -1;
bool g_footSdr = false;
int g_footFont = 2;  // one text size for all footer buttons on the screen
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
    uint16_t onHead;
    uint16_t onHeadDim;
    uint16_t onAccent;
};

constexpr uint16_t rgb565(uint8_t r, uint8_t g, uint8_t b) {
    return (uint16_t)(((r & 0xF8) << 8) | ((g & 0xFC) << 3) | (b >> 3));
}

// Theme colours. Green and blue stay fixed on the Wi-Fi/BLE icons.
const Palette kThemes[THEME_COUNT] = {
    // CLASSIC: shell style. Blue stays on the header, accent and panels;
    // text, panels and button outlines use the terminal green.
    {rgb565(2, 12, 24), rgb565(90, 255, 130), rgb565(0, 165, 75), rgb565(60, 190, 255),
     rgb565(8, 68, 122), rgb565(4, 24, 40), rgb565(0, 255, 120),
     rgb565(120, 255, 155), rgb565(0, 185, 90), rgb565(0, 16, 24)},
    {0x0000, 0xFFE0, 0xC618, 0xFD20, 0x3180, 0x18A2, 0x7B40,
     0xFFE0, 0xC618, 0x0000},  // AMBER
    {0x0000, 0xFFFF, 0x9E66, 0x07E0, 0x0240, 0x0180, 0x0441,
     0xFFFF, 0x9E66, 0x0000},  // GREEN
    {0x0801, 0xFFFF, 0xB5BC, 0xB81F, 0x2946, 0x10A4, 0x5AAB,
     0xFFFF, 0xB5BC, 0x0801},  // VIOLET
    // Extra two-tone themes in the WirelessGhost palette family.
    {rgb565(8, 24, 16), rgb565(255, 255, 255), rgb565(180, 220, 190), rgb565(255, 72, 104),
     rgb565(24, 64, 44), rgb565(14, 40, 28), rgb565(80, 150, 110),
     rgb565(255, 255, 255), rgb565(180, 220, 190), rgb565(8, 24, 16)},  // WATERMELON
    {rgb565(28, 10, 32), rgb565(255, 255, 255), rgb565(235, 180, 225), rgb565(255, 105, 180),
     rgb565(72, 28, 72), rgb565(44, 18, 48), rgb565(180, 80, 140),
     rgb565(255, 255, 255), rgb565(235, 180, 225), rgb565(28, 10, 32)},  // BUBBLEGUM
    {rgb565(4, 12, 28), rgb565(240, 252, 255), rgb565(150, 200, 225), rgb565(96, 220, 255),
     rgb565(20, 52, 80), rgb565(10, 26, 44), rgb565(64, 140, 180),
     rgb565(240, 252, 255), rgb565(150, 200, 225), rgb565(4, 12, 28)},  // ICE
    {rgb565(20, 6, 2), rgb565(255, 240, 220), rgb565(220, 170, 140), rgb565(255, 120, 0),
     rgb565(72, 20, 8), rgb565(40, 12, 6), rgb565(180, 64, 20),
     rgb565(255, 240, 220), rgb565(220, 170, 140), rgb565(20, 6, 2)},  // FIRE
    // TERMINAL: shell look, black screen, green prompt and bracketed keys.
    {rgb565(0, 0, 0), rgb565(90, 255, 130), rgb565(0, 165, 75), rgb565(0, 255, 120),
     rgb565(0, 34, 14), rgb565(2, 10, 6), rgb565(0, 150, 65),
     rgb565(120, 255, 155), rgb565(0, 185, 90), rgb565(0, 0, 0)},
};

uint16_t BG = 0x0000;
uint16_t FG = 0xFFFF;
uint16_t DIM = 0x9CF3;
uint16_t ACCENT = 0x07FF;
uint16_t HEAD = 0x10A2;
uint16_t PANEL = 0x0841;
uint16_t EDGE = 0x3A8B;
uint16_t HEAD_FG = 0xFFFF;
uint16_t HEAD_DIM = 0x9CF3;
uint16_t ACCENT_FG = 0x0000;
uint16_t GREEN = 0x3E68;  // Classic uses the terminal green
constexpr uint16_t BLUE = 0x033F;
constexpr uint16_t PURPLE = 0xB81F;  // Wi-Fi client rows
constexpr uint16_t AMBER = 0xFD20;
constexpr uint16_t RED = 0xF800;

int g_theme = 0;
uint8_t g_soundPct = 70;
uint8_t g_alertMode = 0;  // 0 sound, 1 vibrate

// TFT rotation for the current orientation and 180 degree flip.
uint8_t tftRotation() {
    if (g_portrait) return g_flip ? 0 : 2;
    return g_flip ? 1 : 3;
}
uint8_t g_uiBrt = 70;
uint8_t g_sleepBrt = 10;
bool g_fullSleep = true;
int g_sleepFace = 0;  // 0 digital clock, 1 glowing dial
char g_termText[TERM_TEXT_MAX + 1] = "SIGNAL INTELGO";
char g_termWork[TERM_TEXT_MAX + 1] = "SIGNAL INTELGO";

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
    HEAD_FG = p.onHead;
    HEAD_DIM = p.onHeadDim;
    ACCENT_FG = p.onAccent;
    GREEN = (index == THEME_CLASSIC) ? rgb565(90, 255, 130) : 0x3E68;
}

void saveSetting(const char* key, uint8_t value) {
    Preferences prefs;
    if (!prefs.begin("sigfield", false)) return;
    prefs.putUChar(key, value);
    prefs.end();
}

void saveTermText(const char* value) {
    Preferences prefs;
    if (!prefs.begin("sigfield", false)) return;
    prefs.putString("termTxt", value != nullptr ? value : "");
    prefs.end();
}

void trimTermText(const char* src, char* dst, size_t cap) {
    if (dst == nullptr || cap == 0) return;
    dst[0] = '\0';
    if (src == nullptr) return;
    size_t n = strlen(src);
    if (n > cap - 1) n = cap - 1;
    while (n > 0 && src[n - 1] == ' ') n--;
    memcpy(dst, src, n);
    dst[n] = '\0';
}

const char* termCharset() { return " ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789._-/@:$"; }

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
constexpr int TOOL_COUNT = 20;
constexpr int AUX_SORT_MAX = 48;
const ToolRow kTools[TOOL_COUNT] = {
    {"HUD", "signal counters: Wi-Fi, BLE and cellular from the phone"},
    {"ESP-SDR", "waterfall, 2300-2600 MHz tuning, zoom + NFM listen"},
    {"HONEYPOT AP", "open bait SSID, portal, hits and clients"},
    {"CALCULATOR", "simple calculator: add, take, times and divide"},
    {"CHANNELS", "2.4 GHz frame rate, noise and BLE ads"},
    {"PROBE WATCH", "probe requests by address and maker"},
    {"WPS SURVEY", "APs answering WPS, locked or configured"},
    {"SECURITY SURVEY", "auth suite, PMF and WPS per AP"},
    {"ALERTS", "passive anomaly monitors and log"},
    {"SAVE CSV", "write AP, client and BLE CSV to microSD"},
    {"PCAP STREAM", "USB radiotap capture on/off"},
    {"PACKET MONITOR", "live 802.11 frames: rate, type, channel, MAC"},
    {"BLE SPAM", "fake Apple, Microsoft, Samsung, Google adverts"},
    {"BLE WATCH", "nearby BLE devices: name, maker, link and RSSI"},
    {"HIDDEN APS", "hidden SSID access points: BSSID, channel and maker"},
    {"WIFI CLIENTS", "client devices: MAC, maker, channel, probes, AP"},
    {"OPEN WIFI", "open, WEP and OWE access points: BSSID and channel"},
    {"SSID TWINS", "one SSID on several BSSIDs: possible evil twin"},
    {"BLE PHANTOM", "Ghost ESP BadBLE HID keyboard: pair and run script"},
    {"GAMES", "game selection: GHOAZE cyber maze"},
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
    uint32_t h = HASH_SEED;
    hashU32(h, v.hostSeen ? 1u : 0u);
    hashU32(h, (uint32_t)(v.batteryPct + 1));
    hashU32(h, (uint32_t)v.clockH);
    hashU32(h, (uint32_t)v.clockM);
    hashU32(h, phantom::active() ? 1u : 0u);
    hashU32(h, phantom::hits());
    hashU32(h, v.hudLinked ? 1u : 0u);
    return (int)(hashDone(h) & 0x7FFFFFFFu);
}

bool isShellTheme() {
    return g_theme == THEME_CLASSIC || g_theme == THEME_TERMINAL;
}

void drawHeader(const UiView& v) {
    tft.fillRect(0, 0, screenW(), BODY_Y, BG);
    const int hx = headX();
    tft.fillRoundRect(hx, HEAD_Y, headW(), HEAD_H, 10, HEAD);
    char clockText[8];
    snprintf(clockText, sizeof clockText, "%02d:%02d", v.clockH, v.clockM);
    text(2, hx + 8, HEAD_Y + 3, HEAD_FG, HEAD, clockText);

    // Battery level at the top right: percent plus a small battery icon.
    const int rEdge = hx + headW() - 8;
    const int pct = v.batteryPct;
    const uint16_t battCol = pct < 0 ? DIM : (pct > 30 ? GREEN : (pct > 15 ? AMBER : RED));
    char pctText[8];
    if (pct < 0) snprintf(pctText, sizeof pctText, "--");
    else snprintf(pctText, sizeof pctText, "%d%%", pct);
    const int iconW = 24;
    const int iconH = 13;
    const int iconX = rEdge - 34 - 4 - iconW;
    const int iconY = HEAD_Y + (HEAD_H - iconH) / 2;
    textRight(1, rEdge, HEAD_Y + 6, battCol, HEAD, pctText);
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
        textRight(1, iconX - 4, HEAD_Y + 6, AMBER, HEAD, hits);
    }

    if (v.hudLinked && !phantom::active()) {
        textRight(1, iconX - 4, HEAD_Y + 6, GREEN, HEAD, "LINK");
    } else if (v.hostSeen && !phantom::active()) {
        textRight(1, iconX - 4, HEAD_Y + 6, GREEN, HEAD, "USB");
    }
    tft.drawRoundRect(hx, HEAD_Y, headW(), HEAD_H, 10, EDGE);
}

void drawChip(int i, int filter) {
    const char* names[CHIP_COUNT] = {"ALL", "AP", "BLE"};
    const int aps = radio::wifiCount();
    const int counts[CHIP_COUNT] = {aps + radio::bleCount(), aps, radio::bleCount()};
    const int x = CHIP_X0 + i * chipPitch();
    const bool on = (filter == i);
    tft.fillRect(x - 1, CHIP_Y - 1, chipW() + 2, CHIP_H + 2, BG);
    const uint16_t fill = on ? ACCENT : PANEL;
    tft.fillRoundRect(x, CHIP_Y, chipW(), CHIP_H, 11, fill);
    char s[20];
    snprintf(s, sizeof s, "%s %d", names[i], counts[i]);
    textCenter(2, x + chipW() / 2, CHIP_Y + CHIP_H / 2, on ? ACCENT_FG : FG, fill, s);
    tft.drawRoundRect(x, CHIP_Y, chipW(), CHIP_H, 11, on ? ACCENT : EDGE);
}

void drawPanel(int y, int h) {
    tft.fillRoundRect(PANEL_X, y, panelW(), h, PANEL_R, PANEL);
    tft.drawRoundRect(PANEL_X, y, panelW(), h, PANEL_R, EDGE);
}

// Rows and body fills are square and can paint over the rounded panel corners.
// Clear the four corner areas outside the curve back to BG and redraw the edge.
void maskPanelCorners(int y, int h) {
    const int x = PANEL_X;
    const int w = panelW();
    int r = PANEL_R;
    if (r * 2 > w) r = w / 2;
    if (r * 2 > h) r = h / 2;
    if (r <= 0) return;
    for (int dy = 0; dy < r; dy++) {
        const int v = r - dy;
        const int dx = r - (int)floorf(sqrtf((float)(r * r - v * v)));
        if (dx > 0) {
            tft.fillRect(x, y + dy, dx, 1, BG);
            tft.fillRect(x + w - dx, y + dy, dx, 1, BG);
        }
    }
    for (int dy = 0; dy < r; dy++) {
        const int v = dy + 1;
        const int dx = r - (int)floorf(sqrtf((float)(r * r - v * v)));
        if (dx > 0) {
            tft.fillRect(x, y + h - r + dy, dx, 1, BG);
            tft.fillRect(x + w - dx, y + h - r + dy, dx, 1, BG);
        }
    }
    tft.drawRoundRect(x, y, w, h, r, EDGE);
}

// Panel with a large top corner radius and a
// normal bottom radius, used by the full-screen ESP-SDR page.
void drawBezelPanel(int x, int y, int w, int h, int rTop, int rBot, uint16_t fill, uint16_t edge) {
    if (rTop * 2 > w) rTop = w / 2;
    if (rBot * 2 > w) rBot = w / 2;
    if (rTop + rBot > h) rTop = rBot = h / 2;
    for (int dy = 0; dy < rTop; dy++) {
        const int v = rTop - dy;  // distance from the top corner circle centre
        const int dx = rTop - (int)floorf(sqrtf((float)(rTop * rTop - v * v)));
        tft.fillRect(x + dx, y + dy, w - 2 * dx, 1, fill);
    }
    tft.fillRect(x, y + rTop, w, h - rTop - rBot, fill);
    for (int dy = 0; dy < rBot; dy++) {
        const int v = dy + 1;
        const int dx = rBot - (int)floorf(sqrtf((float)(rBot * rBot - v * v)));
        tft.fillRect(x + dx, y + h - rBot + dy, w - 2 * dx, 1, fill);
    }
    // 1 px outline: straight edges plus four corner arcs.
    tft.fillRect(x + rTop, y, w - 2 * rTop, 1, edge);
    tft.fillRect(x + rBot, y + h - 1, w - 2 * rBot, 1, edge);
    tft.fillRect(x, y + rTop, 1, h - rTop - rBot, edge);
    tft.fillRect(x + w - 1, y + rTop, 1, h - rTop - rBot, edge);
    for (int a = 0; a <= 90; a++) {
        const float rad = (float)a * 0.017453293f;
        const float cs = cosf(rad);
        const float sn = sinf(rad);
        const int tx = x + rTop - (int)lroundf(cs * rTop);
        const int ty = y + rTop - (int)lroundf(sn * rTop);
        tft.fillRect(tx, ty, 1, 1, edge);
        tft.fillRect(x + w - 1 - (tx - x), ty, 1, 1, edge);
        const int bx = x + rBot - (int)lroundf(cs * rBot);
        const int by = y + h - 1 - rBot + (int)lroundf(sn * rBot);
        tft.fillRect(bx, by, 1, 1, edge);
        tft.fillRect(x + w - 1 - (bx - x), by, 1, 1, edge);
    }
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

// Pick the largest text font that fits inside the button width.
int fitFont(const char* s, int availW) {
    if (s == nullptr) return 2;
    tft.setTextFont(2);
    return tft.textWidth(s) <= availW ? 2 : 1;
}

// Copy the label clipped so it stays inside availW pixels at font 1.
void fitLabel(char* dst, size_t cap, const char* src, int availW) {
    if (dst == nullptr || cap == 0) return;
    dst[0] = '\0';
    if (src == nullptr) return;
    int maxLen = availW / 6;
    if (maxLen < 1) maxLen = 1;
    if (maxLen >= (int)cap) maxLen = (int)cap - 1;
    copyClip(dst, cap, src, (size_t)maxLen);
}

void drawFooterButton(int slot, const FooterButton& btn) {
    const bool round = (slot == g_footRoundSlot);
    const int x = footX(slot);
    const int w = round ? FOOT_H : footW();
    const uint16_t clearCol = g_footSdr ? PANEL : BG;
    const uint16_t fill =
        (btn.state == BTN_PRIMARY) ? ACCENT : ((btn.state == BTN_NORMAL) ? HEAD : PANEL);
    const uint16_t border =
        (g_theme == THEME_CLASSIC)
            ? EDGE
            : ((btn.state == BTN_PRIMARY) ? ACCENT : ((btn.state == BTN_NORMAL) ? EDGE : HEAD));
    const uint16_t fg = (btn.state == BTN_DIM) ? DIM
                        : ((btn.state == BTN_PRIMARY) ? ACCENT_FG : HEAD_FG);
    if (round) {
        // Round page/zoom button at the right edge: diameter equals FOOT_H.
        const int cx = x + w / 2;
        const int cy = footY() + FOOT_H / 2;
        tft.fillRect(x - FOOT_GAP, footY() - 1, w + FOOT_GAP + 2, FOOT_H + 2, clearCol);
        tft.fillRoundRect(x, footY(), w, w, w / 2, fill);
        const int avail = w - 2;
        const int font = g_footFont;
        if (font == 2) {
            textCenter(2, cx, cy, fg, fill, btn.label);
        } else {
            char clipped[16];
            fitLabel(clipped, sizeof clipped, btn.label, avail);
            textCenter(1, cx, cy, fg, fill, clipped);
        }
        tft.drawRoundRect(x, footY(), w, w, w / 2, border);
        return;
    }
    // Clear only this button cell, including the gap to the next button.
    tft.fillRect(x, footY() - 1, w + FOOT_GAP, FOOT_H + 2, clearCol);
    tft.fillRoundRect(x, footY(), w, FOOT_H, 11, fill);
    const int avail = w - 8;
    const int font = g_footFont;
    if (font == 2) {
        textCenter(2, x + w / 2, footY() + FOOT_H / 2, fg, fill, btn.label);
    } else {
        char clipped[24];
        fitLabel(clipped, sizeof clipped, btn.label, avail);
        textCenter(1, x + w / 2, footY() + FOOT_H / 2, fg, fill, clipped);
    }
    tft.drawRoundRect(x, footY(), w, FOOT_H, 11, border);
}

// Button inside a rounded HUD panel (signal actions, tool actions).
void drawHudButton(int x, int y, int w, int h, const char* label, uint8_t state) {
    const uint16_t fill =
        (state == BTN_PRIMARY) ? ACCENT : ((state == BTN_NORMAL) ? HEAD : PANEL);
    const uint16_t border =
        (g_theme == THEME_CLASSIC)
            ? EDGE
            : ((state == BTN_PRIMARY) ? ACCENT : ((state == BTN_NORMAL) ? EDGE : HEAD));
    const uint16_t fg = (state == BTN_DIM) ? DIM
                        : ((state == BTN_PRIMARY) ? ACCENT_FG : HEAD_FG);
    tft.fillRoundRect(x, y, w, h, 9, fill);
    const int avail = w - 8;
    const int font = fitFont(label, avail);
    if (font == 2) {
        textCenter(2, x + w / 2, y + h / 2, fg, fill, label);
    } else {
        char clipped[24];
        fitLabel(clipped, sizeof clipped, label, avail);
        textCenter(1, x + w / 2, y + h / 2, fg, fill, clipped);
    }
    tft.drawRoundRect(x, y, w, h, 9, border);
}

struct HudBtnSpec {
    const char* label;
    uint8_t state;
};

// Draws a row of HUD panel buttons using the same geometry as hudBtnAt.
void drawHudRow(int rowY, int rowH, int count, const HudBtnSpec* b) {
    for (int i = 0; i < count; i++) {
        int bx, by, bw, bh;
        hudBtnRect(rowY, rowH, count, i, bx, by, bw, bh);
        drawHudButton(bx, by, bw, bh, b[i].label, b[i].state);
    }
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

FooterButton scanToggle(const UiView& v, uint8_t offState) {
    if (v.scanOn) return FooterButton("STOP", BTN_NORMAL);
    return FooterButton("SCAN", offState);
}

FooterButton footerSpec(const UiView& v, int slot) {
    // Every screen has 2 footer buttons; HUNT has 3.
    if (v.screen == UI_DETAIL) {
        if (slot == 0) return FooterButton("LIST", BTN_PRIMARY);
        return FooterButton("TOOLS", BTN_NORMAL);
    }

    if (v.screen == UI_ENUM) {
        if (slot == 0) return FooterButton("BACK", BTN_PRIMARY);
        return FooterButton("LIST", BTN_NORMAL);
    }

    if (v.screen == UI_HUNT) {
        if (slot == 0) return FooterButton("BACK", BTN_PRIMARY);
        if (slot == 1) return FooterButton("RESET", BTN_NORMAL);
        return FooterButton("SCAN", BTN_NORMAL);
    }

    if (v.screen == UI_STATUS) {
        if (slot == 0) return FooterButton("SETUP", BTN_PRIMARY);
        return FooterButton("TOOLS", BTN_NORMAL);
    }

    if (v.screen == UI_TERMEDIT) {
        if (slot == 0) return FooterButton("DONE", BTN_PRIMARY);
        return FooterButton("LIST", BTN_NORMAL);
    }

    if (v.screen == UI_SDR) {
        // Visualizer: MAIN and DECODER pills plus a round zoom button at the
        // right. Decoder: two pills of the same size plus a round page button
        // at the right. Page 0: DEVICES and VISUAL; page 1: profile and
        // LISTEN/STOP. The device list has BACK and MAIN. All footer buttons
        // use the same text size.
        static const char* const kZoomLabels[SDR_ZOOM_COUNT] = {"16", "8", "4", "2"};
        int zoom = v.sdrZoom;
        if (zoom < 0 || zoom >= SDR_ZOOM_COUNT) zoom = 0;
        if (v.sdrDevList) {
            if (slot == 0) return FooterButton("BACK", BTN_PRIMARY);
            return FooterButton("MAIN", BTN_NORMAL);
        }
        if (v.sdrDecoder) {
            if (slot == 2) return FooterButton(v.sdrFootPage ? "<" : ">", BTN_NORMAL);
            if (!v.sdrFootPage) {
                if (slot == 0) return FooterButton("DEVICES", BTN_PRIMARY);
                return FooterButton("VISUAL", BTN_NORMAL);
            }
            if (slot == 0) return FooterButton(decoder::profileShort(v.sdrProfile), BTN_NORMAL);
            return FooterButton(v.sdrListen ? "STOP" : "LISTEN", BTN_NORMAL);
        }
        if (slot == 0) return FooterButton("MAIN", BTN_PRIMARY);
        if (slot == 1) return FooterButton("DECODER", BTN_NORMAL);
        return FooterButton(kZoomLabels[zoom], BTN_NORMAL);
    }

    if (v.screen == UI_SETTINGS) {
        if (slot == 0) return scanToggle(v, BTN_PRIMARY);
        return FooterButton("LIST", BTN_NORMAL);
    }

    if (v.screen == UI_GAMES) {
        if (slot == 0) return FooterButton("PLAY", BTN_PRIMARY);
        return FooterButton("BACK", BTN_NORMAL);
    }

    if (v.screen == UI_PREFS || v.screen == UI_CLOCKSET) {
        if (slot == 0) return FooterButton("BACK", BTN_PRIMARY);
        return FooterButton("LIST", BTN_NORMAL);
    }

    if (v.screen == UI_HUD) {
        if (slot == 0) return FooterButton("TOOLS", BTN_NORMAL);
        return FooterButton("SETUP", BTN_PRIMARY);
    }

    if (v.screen == UI_LIST) {
        if (slot == 0) return FooterButton("SCAN", v.scanOn ? BTN_PRIMARY : BTN_NORMAL);
        return FooterButton("SETUP", BTN_NORMAL);
    }

    // Tools, tool pages, aux lists and the remaining pages: BACK + LIST.
    if (slot == 0) return FooterButton("BACK", BTN_PRIMARY);
    return FooterButton("LIST", BTN_NORMAL);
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

uint32_t rowHash(const FieldSignal* s, bool selected) {
    uint32_t h = HASH_SEED;
    hashU32(h, selected ? 1u : 0u);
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

void drawRow(int row, const FieldSignal* s, bool selected) {
    const int y = LIST_Y + row * rowH();
    if (s == nullptr) {
        tft.fillRect(ROW_X, y, rowW(), rowH(), PANEL);
        g_rowState[row].valid = false;
        return;
    }
    const uint16_t rowBg = selected ? HEAD : PANEL;
    const uint16_t rowFg = selected ? HEAD_FG : FG;
    const uint16_t rowDim = selected ? HEAD_DIM : DIM;

    const bool isClient = s->type == SIG_WIFI_CLIENT;
    const int indent = isClient ? 12 : 0;
    const int x0 = ROW_X + indent;
    const char* shown = s->name[0] != '\0' ? s->name : "(no name)";

    char nameLine[48];
    int maxName = (rowW() - indent - 76) / 8;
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
        snprintf(sub, sizeof sub, "ch %u  %s  %ux", (unsigned)s->channel,
                 wifiMaker(s), (unsigned)s->seen);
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
    const int maxSub = (rowW() - indent - 30) / 6;
    char subLine[80];
    copyClip(subLine, sizeof subLine, sub, (size_t)maxSub);

    uint32_t baseKey = HASH_SEED;
    hashU32(baseKey, selected ? 1u : 0u);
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
    const uint16_t nameCol = isClient ? (selected ? HEAD_FG : PURPLE) : (s->name[0] ? rowFg : rowDim);
    const int subX = x0 + 26;
    const int subW = ROW_X + rowW() - subX - 2;

    const bool compact = rowH() <= 22;
    const int titleY = y + (compact ? 0 : 1);
    const int subY = y + (compact ? 13 : 16);
    const int tagY = y + (compact ? 4 : 5);
    const int tagH = compact ? 14 : 15;
    auto drawSub = [&]() {
        tft.fillRect(subX, subY, subW, 8, rowBg);
        text(1, subX, subY, (isClient && !selected) ? PURPLE : rowDim, rowBg, subLine);
    };
    auto drawRssi = [&]() {
        tft.fillRect(ROW_X + rowW() - 46, titleY, 40, compact ? 14 : 15, rowBg);
        textRight(2, ROW_X + rowW() - 6, titleY, s->rssi > -70 ? rowFg : rowDim, rowBg, rssi);
    };

    if (!st.valid || st.baseKey != baseKey) {
        tft.fillRect(ROW_X, y, rowW(), rowH(), rowBg);
        if (selected) tft.drawRoundRect(ROW_X, y, rowW() - 1, rowH() - 1, 10, ACCENT);
        tft.fillRoundRect(x0 + 5, tagY, 16, tagH, 7, tagCol);
        char tag[2] = {isClient ? 'C' : (s->type == SIG_WIFI ? 'A' : 'B'), '\0'};
        textCenter(1, x0 + 5 + 8, tagY + tagH / 2, BG, tagCol, tag);
        text(2, x0 + 26, titleY, nameCol, rowBg, nameLine);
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
    hashU32(h, (uint32_t)v.detailPage);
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
    hashU32(h, (uint32_t)s->probes);
    hashU32(h, (uint32_t)s->frames);
    hashU32(h, (uint32_t)s->seen);
    hashStr(h, s->name[0] != '\0' ? s->name : "(no name)");
    hashStr(h, s->vendor);
    hashStr(h, s->kind);
    hashBytes(h, s->raw, s->rawLen);
    hashU32(h, s->advEncrypted ? 1u : 0u);
    hashBytes(h, s->mac, sizeof s->mac);
    hashU32(h, s->company);
    hashU32(h, (uint32_t)((millis() - s->lastMs) / 1000UL));
    hashU32(h, (uint32_t)((millis() - s->firstMs) / 1000UL));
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
    // Landscape puts the signal buttons in a right column inside the HUD.
    const int avail = rowW() - 16 - (g_portrait ? 0 : 86);
    const FieldSignal* s = radio::at(v.sel);
    if (s == nullptr) {
        text(2, x, DETAIL_PANEL_Y + 42, DIM, PANEL, "nothing selected");
        return;
    }
    const FieldSignal* ap = radio::apForClient(s);

    // The same block sits centered vertically in the taller portrait panel.
    const int top = detailTop();
    int max2 = avail / 8;
    if (max2 > 34) max2 = 34;
    int max1 = avail / 6;
    if (max1 > 44) max1 = 44;
    int maxName = avail / 16;
    if (maxName > 17) maxName = 17;

    char buf[180];
    char line[64];
    char mac[18];
    radio::formatMac(s->mac, mac);
    const bool wifiFam = (s->type == SIG_WIFI || s->type == SIG_WIFI_CLIENT);
    const char* typeLabel = s->type == SIG_WIFI ? "AP"
                                                : (s->type == SIG_WIFI_CLIENT ? "AP CLIENT" : "BLE");
    const char* shown = s->name[0] != '\0' ? s->name : "(no name)";
    const int page = (v.detailPage == 1) ? 1 : 0;
    char pg[8];
    snprintf(pg, sizeof pg, "%d/2", page + 1);

    if (page == 0) {
        copyClip(buf, sizeof buf, shown, (size_t)maxName);
        text(4, x, top, FG, PANEL, buf);

        snprintf(buf, sizeof buf, "#%d %s / %s", v.sel + 1, typeLabel,
                 wifiFam ? wifiMaker(s) : (s->connectable ? "connectable" : "adv only"));
        copyClip(line, sizeof line, buf, (size_t)max2);
        text(2, x, top + 26, s->type == SIG_WIFI_CLIENT ? PURPLE : ACCENT, PANEL, line);
        text(2, x, top + 42, FG, PANEL, mac);

        snprintf(buf, sizeof buf, "RSSI %d dBm   peak %d", (int)s->rssi, (int)s->peak);
        copyClip(line, sizeof line, buf, (size_t)max2);
        text(2, x, top + 57, FG, PANEL, line);

        const char* secLevel;
        const char* secNote;
        if (s->type == SIG_WIFI) {
            secLevel = wifiSecurityLevel(s->auth);
            secNote = radio::authSuiteLabel(s);
        } else if (s->type == SIG_WIFI_CLIENT) {
            secLevel = "UNKNOWN";
            secNote = "client frame";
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
        else if (strcmp(secLevel, "UNKNOWN") == 0) secCol = DIM;

        // Security level in a rounded box labeled OPSEC.
        const int opX = x - 2;
        const int opY = top + 71;
        const int opW = avail + 4;
        const int opH = 25;
        tft.drawRoundRect(opX, opY, opW, opH, 8, secCol);
        text(1, x + 4, opY + 1, DIM, PANEL, "OPSEC");
        snprintf(buf, sizeof buf, "%s  %s", secLevel, secNote);
        copyClip(line, sizeof line, buf, (size_t)max2);
        text(2, x + 4, opY + 8, secCol, PANEL, line);

        if (s->type == SIG_WIFI) {
            const char* pmf = (s->pmf & 2) ? "req" : ((s->pmf & 1) ? "cap" : "off");
            const char* wps = !(s->wps & 1) ? "off" : ((s->wps & 2) ? "locked" : "on");
            snprintf(buf, sizeof buf, "ch %u  PMF %s  WPS %s", (unsigned)s->channel, pmf, wps);
        } else if (s->type == SIG_WIFI_CLIENT) {
            if (ap != nullptr) {
                char apName[34];
                if (ap->name[0] != '\0') copyClip(apName, sizeof apName, ap->name, sizeof apName - 1);
                else radio::formatMac(ap->mac, apName);
                snprintf(buf, sizeof buf, "via %s  ch %u", apName, (unsigned)s->channel);
            } else {
                snprintf(buf, sizeof buf, "channel %u   client device", (unsigned)s->channel);
            }
        } else if (s->vendor[0] != '\0' || s->kind[0] != '\0') {
            snprintf(buf, sizeof buf, "%s%s%s", s->vendor,
                     (s->vendor[0] && s->kind[0]) ? " / " : "", s->kind);
        } else {
            snprintf(buf, sizeof buf, "unknown maker, unknown kind");
        }
        copyClip(line, sizeof line, buf, (size_t)max2);
        text(2, x, top + 98, DIM, PANEL, line);

        if (s->type == SIG_WIFI_CLIENT) {
            snprintf(buf, sizeof buf, "probes %u  frames %u  seen %ux", (unsigned)s->probes,
                     (unsigned)s->frames, (unsigned)s->seen);
        } else {
            snprintf(buf, sizeof buf, "heard in %u sweeps   %lus ago", (unsigned)s->seen,
                     (unsigned long)((millis() - s->lastMs) / 1000UL));
        }
        copyClip(line, sizeof line, buf, (size_t)max1);
        text(1, x, top + 115, DIM, PANEL, line);

        const int barMax = 282;
        const int barW = rssiBarWidth(s->rssi) * avail / barMax;
        tft.fillRoundRect(x, top + 124, avail, 10, 5, HEAD);
        if (barW > 0) tft.fillRoundRect(x + 1, top + 125, barW, 8, 4, s->rssi > -70 ? GREEN : AMBER);
        tft.drawRoundRect(x, top + 124, avail, 10, 5, EDGE);

        text(1, x, top + 136, DIM, PANEL, "tap/swipe: more info");
        textRight(1, x + avail, top + 136, DIM, PANEL, pg);
    } else {
        // Page 2: extra signal fields in a compact label/value table.
        copyClip(buf, sizeof buf, shown, (size_t)maxName);
        text(4, x, top, FG, PANEL, buf);
        const int valX = x + 50;
        const int valChars = (avail - 50) / 6;
        const int clipChars = valChars > 1 ? valChars : 1;
        auto row = [&](int i, const char* label, const char* value) {
            const int y = top + 28 + i * 12;
            text(1, x, y, DIM, PANEL, label);
            char v[64];
            copyClip(v, sizeof v, value, (size_t)clipChars);
            text(1, valX, y, FG, PANEL, v);
        };
        const unsigned long firstS = (unsigned long)((millis() - s->firstMs) / 1000UL);
        const unsigned long lastS = (unsigned long)((millis() - s->lastMs) / 1000UL);
        int r = 0;
        if (s->type == SIG_WIFI) {
            row(r++, "BSSID", mac);
            row(r++, "MAKER", wifiMaker(s));
            snprintf(buf, sizeof buf, "%s  ch %u", radio::bandLabel(s->channel), (unsigned)s->channel);
            row(r++, "BAND", buf);
            snprintf(buf, sizeof buf, "%s / %s", radio::authLabel(s->auth), radio::authSuiteLabel(s));
            row(r++, "AUTH", buf);
            const char* pmf = (s->pmf & 2) ? ((s->pmf & 1) ? "capable + required" : "required")
                                           : ((s->pmf & 1) ? "capable" : "off");
            row(r++, "PMF", pmf);
            char wps[40];
            if (!(s->wps & 1)) snprintf(wps, sizeof wps, "off");
            else snprintf(wps, sizeof wps, "on, %s, %s", (s->wps & 2) ? "locked" : "unlocked",
                          (s->wps & 4) ? "configured" : "unconfigured");
            row(r++, "WPS", wps);
            snprintf(buf, sizeof buf, "%lus ago", firstS);
            row(r++, "FIRST", buf);
            snprintf(buf, sizeof buf, "%lu sweeps, last %lus ago", (unsigned long)s->seen, lastS);
            row(r++, "SEEN", buf);
            row(r++, "SSID", s->name[0] ? s->name : "(hidden)");
        } else if (s->type == SIG_WIFI_CLIENT) {
            row(r++, "MAC", mac);
            row(r++, "MAKER", wifiMaker(s));
            snprintf(buf, sizeof buf, "%s  ch %u", radio::bandLabel(s->channel), (unsigned)s->channel);
            row(r++, "BAND", buf);
            if (ap != nullptr) {
                char apName[34];
                if (ap->name[0] != '\0') copyClip(apName, sizeof apName, ap->name, sizeof apName - 1);
                else radio::formatMac(ap->mac, apName);
                row(r++, "VIA", apName);
                char apMac[18];
                radio::formatMac(ap->mac, apMac);
                row(r++, "AP MAC", apMac);
            } else {
                row(r++, "VIA", "(AP not seen)");
                row(r++, "AP MAC", "(none)");
            }
            snprintf(buf, sizeof buf, "%u probes, %u frames", (unsigned)s->probes, (unsigned)s->frames);
            row(r++, "TRAFFIC", buf);
            snprintf(buf, sizeof buf, "%lus ago", firstS);
            row(r++, "FIRST", buf);
            snprintf(buf, sizeof buf, "%lu sweeps, last %lus ago", (unsigned long)s->seen, lastS);
            row(r++, "SEEN", buf);
            row(r++, "NAME", s->name[0] ? s->name : "(no name)");
        } else {
            row(r++, "MAC", mac);
            snprintf(buf, sizeof buf, "%s  %s", s->addrType == 0 ? "public" : "random",
                     s->connectable ? "connectable" : "adv only");
            row(r++, "ADDR", buf);
            snprintf(buf, sizeof buf, "%s%s%s", s->vendor[0] ? s->vendor : "unknown maker",
                     s->kind[0] ? " / " : "", s->kind);
            row(r++, "MAKER", buf);
            if (s->company != 0) snprintf(buf, sizeof buf, "0x%04X", (unsigned)s->company);
            else snprintf(buf, sizeof buf, "none");
            row(r++, "COMPANY", buf);
            row(r++, "ADV", s->advEncrypted ? "encrypted" : "plain");
            snprintf(buf, sizeof buf, "%lus ago", firstS);
            row(r++, "FIRST", buf);
            snprintf(buf, sizeof buf, "%lu sweeps, last %lus ago", (unsigned long)s->seen, lastS);
            row(r++, "SEEN", buf);
            char hex[125];
            rawToHex(s->raw, s->rawLen, hex, sizeof hex);
            const size_t hlen = strlen(hex);
            char part[40];
            copyClip(part, sizeof part, hex, (size_t)clipChars);
            row(r++, "HEX", hlen > 0 ? part : "(none)");
            if (hlen > (size_t)clipChars) {
                copyClip(part, sizeof part, hex + clipChars, (size_t)clipChars);
                row(r++, "", part);
            }
        }
        text(1, x, top + 136, DIM, PANEL, "tap/swipe: summary");
        textRight(1, x + avail, top + 136, DIM, PANEL, pg);
    }

    // Signal action buttons inside the HUD panel.
    const int bCount = detailBtnCount(s->type == SIG_WIFI);
    for (int i = 0; i < bCount; i++) {
        int bx, by, bw, bh;
        detailBtnRect(bCount, i, bx, by, bw, bh);
        const char* label;
        uint8_t st = BTN_NORMAL;
        if (i == 0) {
            label = "HUNT";
            st = BTN_PRIMARY;
        } else if (i == 1) {
            label = (s->type == SIG_BLE) ? "ENUM" : "MON";
        } else {
            label = "SCAN CLIENTS";
        }
        drawHudButton(bx, by, bw, bh, label, st);
    }
}

struct StatusRow {
    const char* label;
    char value[44];
};

void buildStatus(const UiView& v, StatusRow rows[STATUS_ROWS]) {
    int n = 0;
    rows[n].label = "FIRMWARE";
    snprintf(rows[n++].value, 44, "field %s", FW_VERSION);
    rows[n].label = "BOARD";
    snprintf(rows[n++].value, 44, "Waveshare S3 AMOLED 2.06");
    rows[n].label = "RADIOS";
    snprintf(rows[n++].value, 44, "%d AP / %d BLE", radio::wifiCount(), radio::bleCount());
    rows[n].label = "TOUCH";
    snprintf(rows[n++].value, 44, "FT3168 %s", v.touchOk ? "ok" : "absent");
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
    rows[n].label = "SD CARD";
    snprintf(rows[n++].value, 44, "%s", storage::sdReady() ? "mounted" : "not found");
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
    const int textY = ry + (pitch - 8) / 2;
    tft.fillRect(ROW_X, ry, rowW(), pitch, PANEL);
    text(1, ROW_X + 5, textY, DIM, PANEL, row.label);
    text(1, g_portrait ? ROW_X + 62 : ROW_X + 84, textY, FG, PANEL, row.value);
}

struct Prev {
    int screen;
    int headerState;
    int chipState[CHIP_COUNT];
    uint32_t rowHash[MAX_ROWS];
    uint32_t detailHash;
    uint32_t huntHash;
    uint32_t statusHash[STATUS_ROWS];
    uint32_t hudHash;
    int scanBar;
    uint32_t enumHash;
    uint32_t auxHash;
    int footCount;
    int8_t emptyState;
    uint32_t settingsState;
    bool sdrDevList;
    FooterButton foot[FOOT_MAX];

    Prev() : screen(-1), headerState(-1), detailHash(0), huntHash(0), hudHash(0), scanBar(-2),
             enumHash(0), auxHash(0), footCount(0), emptyState(-1), settingsState(0),
             sdrDevList(false) {
        // settingsState is a uint32 hash; 0 means nothing drawn yet.
        for (int i = 0; i < CHIP_COUNT; i++) chipState[i] = -1;
        for (int i = 0; i < MAX_ROWS; i++) rowHash[i] = 0;
        for (int i = 0; i < STATUS_ROWS; i++) statusHash[i] = 0;
    }
};

Prev g_prev;

void resetSdrHistory();
void freeSdrBuffers();

void resetBodyPrev() {
    for (int i = 0; i < CHIP_COUNT; i++) g_prev.chipState[i] = -1;
    for (int i = 0; i < MAX_ROWS; i++) g_prev.rowHash[i] = 0;
    g_prev.detailHash = 0;
    g_prev.huntHash = 0;
    g_prev.hudHash = 0;
    g_prev.enumHash = 0;
    g_prev.auxHash = 0;
    for (int i = 0; i < STATUS_ROWS; i++) g_prev.statusHash[i] = 0;
    g_prev.settingsState = 0;
    g_prev.emptyState = -1;
    resetRowState();
    freeSdrBuffers();
    resetSdrHistory();
}

void renderChips(const UiView& v) {
    const int aps = radio::wifiCount();
    const int counts[CHIP_COUNT] = {aps + radio::bleCount(), aps, radio::bleCount()};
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
        const int8_t emptyState = (v.scanning ? 1 : 0) | (v.scanOn ? 2 : 0);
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
        const bool selected = false;  // no highlighted selection row
        const uint32_t h = s != nullptr ? rowHash(s, selected) : 0u;
        if (h != g_prev.rowHash[row]) {
            drawRow(row, s, selected);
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

uint32_t hudHash(const UiView& v) {
    uint32_t h = HASH_SEED;
    hashU32(h, (uint32_t)v.hudWifi);
    hashU32(h, (uint32_t)v.hudBle);
    hashU32(h, (uint32_t)v.hudCell);
    hashU32(h, v.hudLinked ? 1u : 0u);
    return hashDone(h);
}

void drawHud(const UiView& v) {
    const int x = PANEL_X + 10;
    const int w = panelW() - 20;
    const int top = HUD_PANEL_Y + 9;
    const int statusH = 15;
    const int rowTop = top + statusH;
    const int rowBottom = HUD_PANEL_Y + hudPanelH() - 8;
    const int rowH = (rowBottom - rowTop) / 3;
    tft.fillRect(PANEL_X + 2, HUD_PANEL_Y + 2, panelW() - 4, hudPanelH() - 4, PANEL);

    text(1, x, top, v.hudLinked ? GREEN : DIM, PANEL,
         v.hudLinked ? "PHONE LINK" : "WAITING FOR PHONE");

    const char* labels[3] = {"WIFI", "BLE", "CELL"};
    const int values[3] = {v.hudWifi, v.hudBle, v.hudCell};
    const uint16_t colors[3] = {GREEN, ACCENT, AMBER};
    for (int i = 0; i < 3; i++) {
        const int ry = rowTop + i * rowH;
        if (i > 0) tft.fillRect(x, ry, w, 1, EDGE);
        text(2, x, ry + (rowH - 16) / 2, colors[i], PANEL, labels[i]);
        char num[12];
        if (v.hudLinked) snprintf(num, sizeof num, "%d", values[i]);
        else snprintf(num, sizeof num, "--");
        textRight(4, x + w, ry + (rowH - 26) / 2, v.hudLinked ? FG : DIM, PANEL, num);
    }
}

void renderHud(const UiView& v) {
    const uint32_t h = hudHash(v);
    if (h == g_prev.hudHash) return;
    drawHud(v);
    g_prev.hudHash = h;
}

void renderStatus(const UiView& v) {
    StatusRow rows[STATUS_ROWS];
    buildStatus(v, rows);
    for (int i = 0; i < STATUS_ROWS; i++) {
        const uint32_t h = statusHash(i, rows[i].value);
        if (h != g_prev.statusHash[i]) {
            drawStatusRow(i, rows[i]);
            g_prev.statusHash[i] = h;
        }
    }
}

void drawPrefs(const UiView& v) {
    tft.fillRoundRect(PANEL_X, SETTINGS_PANEL_Y, panelW(), settingsPanelH(), PANEL_R, PANEL);
    tft.drawRoundRect(PANEL_X, SETTINGS_PANEL_Y, panelW(), settingsPanelH(), PANEL_R, EDGE);

    const int lx = settingsCtlX();
    const char* names[THEME_COUNT] = {"CLASSIC", "AMBER", "GREEN", "VIOLET", "MELON",
                                     "BUBBLE", "ICE", "FIRE", "TERMINAL"};
    text(1, lx, settingLabelY(0), DIM, PANEL, "COLOR");
    const int bx = settingThemeX();
    const int by = settingThemeY();
    const int bw = setThemeW();
    tft.fillRoundRect(bx, by, bw, settingBtnH(), 10, HEAD);
    tft.drawRoundRect(bx, by, bw, settingBtnH(), 10, kThemes[g_theme].accent);
    textCenter(2, bx + bw / 2, by + settingBtnH() / 2, HEAD_FG, HEAD, names[g_theme]);
    text(1, bx + 8, by + (settingBtnH() - 8) / 2, HEAD_DIM, HEAD, "<");
    textRight(1, bx + bw - 8, by + (settingBtnH() - 8) / 2, HEAD_DIM, HEAD, ">");

    const int oby = settingOrientY();
    text(1, lx, settingLabelY(1), DIM, PANEL, "ORIENT");
    const char* onames[2] = {"LANDSCAPE", "PORTRAIT"};
    for (int i = 0; i < 2; i++) {
        const int obx = settingOrientX(i);
        const bool on = ((g_portrait ? 1 : 0) == i);
        const uint16_t fill = on ? ACCENT : HEAD;
        const uint16_t fg = on ? ACCENT_FG : HEAD_FG;
        tft.fillRoundRect(obx, oby, setBtnW(), settingBtnH(), 10, fill);
        textCenter(2, obx + setBtnW() / 2, oby + settingBtnH() / 2, fg, fill, onames[i]);
        tft.drawRoundRect(obx, oby, setBtnW(), settingBtnH(), 10, on ? ACCENT : EDGE);
    }

    const int h = settingBtnH();
    const int sx = settingSoundX();
    const int sy = settingSoundY();
    const int sw = settingSoundW();
    text(1, lx, settingLabelY(2), DIM, PANEL, "SOUND / FLIP");
    char soundLabel[16];
    if (g_soundPct == 0) snprintf(soundLabel, sizeof soundLabel, "SND OFF");
    else snprintf(soundLabel, sizeof soundLabel, "SND %u%%", (unsigned)g_soundPct);
    const bool sndOn = g_soundPct != 0;
    const uint16_t sfill = sndOn ? ACCENT : HEAD;
    tft.fillRoundRect(sx, sy, sw, h, 10, sfill);
    textCenter(2, sx + sw / 2, sy + h / 2, sndOn ? ACCENT_FG : HEAD_FG, sfill, soundLabel);
    tft.drawRoundRect(sx, sy, sw, h, 10, sndOn ? ACCENT : EDGE);

    const int fx = settingFlipX();
    const uint16_t ffill = g_flip ? ACCENT : HEAD;
    tft.fillRoundRect(fx, sy, settingFlipW(), h, 10, ffill);
    textCenter(2, fx + settingFlipW() / 2, sy + h / 2, g_flip ? ACCENT_FG : HEAD_FG, ffill,
               "FLIP 180");
    tft.drawRoundRect(fx, sy, settingFlipW(), h, 10, g_flip ? ACCENT : EDGE);

    const int bry = settingBrightY();
    char brtLabel[24];
    snprintf(brtLabel, sizeof brtLabel, "BRIGHT %u%%", (unsigned)g_uiBrt);
    text(1, lx, settingLabelY(3), DIM, PANEL, brtLabel);
    static const char* const kBrightLabels[2] = {"DIM -", "BRT +"};
    for (int i = 0; i < 2; i++) {
        const int bbx = settingBrightX(i);
        tft.fillRoundRect(bbx, bry, setBtnW(), h, 10, HEAD);
        textCenter(2, bbx + setBtnW() / 2, bry + h / 2, HEAD_FG, HEAD, kBrightLabels[i]);
        tft.drawRoundRect(bbx, bry, setBtnW(), h, 10, EDGE);
    }

}

void renderPrefs(const UiView& v) {
    // Small screen: redraw on every render so it is never blank on return.
    drawPrefs(v);
}

// Setup menu: one SETTINGS button opens Theme, Orientation, Flip 180, Sound
// and Brightness. CLOCK, TOOLS and STATUS stay one tap away.
void drawSettings(const UiView& v) {
    (void)v;
    tft.fillRoundRect(PANEL_X, SETTINGS_PANEL_Y, panelW(), settingsPanelH(), PANEL_R, PANEL);
    tft.drawRoundRect(PANEL_X, SETTINGS_PANEL_Y, panelW(), settingsPanelH(), PANEL_R, EDGE);

    const int sx = setupOpenX();
    const int sy = setupOpenY();
    const int sw = setupOpenW();
    const int sh = setupOpenH();
    tft.fillRoundRect(sx, sy, sw, sh, 12, ACCENT);
    textCenter(2, sx + sw / 2, sy + sh / 2 - 6, ACCENT_FG, ACCENT, "SETTINGS");
    textCenter(1, sx + sw / 2, sy + sh / 2 + 8, ACCENT_FG, ACCENT,
               "THEME  ORIENT  FLIP  SOUND  BRIGHT");
    tft.drawRoundRect(sx, sy, sw, sh, 12, ACCENT);

    // HUD link toggle: the phone writes its live signal counters to the Watch.
    const int blx = setupBleX();
    const int bly = setupBleY();
    const int blw = setupBleW();
    const int blh = setupBleH();
    const bool linkOn = blelink::enabled();
    const uint16_t blfill = linkOn ? ACCENT : HEAD;
    tft.fillRoundRect(blx, bly, blw, blh, 10, blfill);
    textCenter(2, blx + blw / 2, bly + blh / 2, linkOn ? ACCENT_FG : HEAD_FG, blfill,
               linkOn ? "HUD LINK: ON" : "HUD LINK: OFF");
    tft.drawRoundRect(blx, bly, blw, blh, 10, linkOn ? ACCENT : EDGE);

    const int cw = setupCellW();
    const int ch = setupGridH();
    static const char* const kCell[4] = {"CLOCK", "TOOLS", "STATUS", "GAMES"};
    for (int i = 0; i < 4; i++) {
        const int bx = setupGridX(i % 2);
        const int by = setupGridY(i / 2);
        tft.fillRoundRect(bx, by, cw, ch, 12, HEAD);
        textCenter(2, bx + cw / 2, by + ch / 2, HEAD_FG, HEAD, kCell[i]);
        tft.drawRoundRect(bx, by, cw, ch, 12, EDGE);
    }
}

void renderSettings(const UiView& v) {
    // Static menu: redraw whenever the screen renders.
    drawSettings(v);
}

void drawAuxRow(int row, const char* tag, uint16_t tagCol, const char* title, uint16_t titleCol,
                const char* sub, uint16_t subCol, const char* right, uint16_t rightCol,
                bool selected, int listY, int pitch);

void drawGames(const UiView& v) {
    const int sel = v.toolSel == 1 ? 1 : 0;
    drawAuxRow(0, "1", HEAD, "GHOAZE", FG,
               "cyber maze: eat data bits, dodge 3 security bots", DIM,
               nullptr, DIM, sel == 0, toolsRowY0(), toolsRowPitch());
    drawAuxRow(1, "2", PURPLE, "NEON RAID", FG,
               "hacker space shooter: blast the ICE swarm", DIM,
               nullptr, DIM, sel == 1, toolsRowY0(), toolsRowPitch());
    text(1, ROW_X + 4, toolsRowY0() + 2 * toolsRowPitch() + 6, DIM, PANEL,
         "UP/DOWN: SELECT   TAP OR PLAY: START");
}

void drawClockSettings(const UiView& v) {
    tft.fillRoundRect(PANEL_X, SETTINGS_PANEL_Y, panelW(), settingsPanelH(), PANEL_R, PANEL);
    tft.drawRoundRect(PANEL_X, SETTINGS_PANEL_Y, panelW(), settingsPanelH(), PANEL_R, EDGE);
    const int lx = settingsCtlX();

    const int fy = settingFaceY();
    text(1, lx, clockLabelY(0), DIM, PANEL, "WAKE FACE");
    static const char* const kFaceLabels[2] = {"CLOCK", "DIAL"};
    for (int i = 0; i < 2; i++) {
        const int fbx = settingFaceX(i);
        const bool on = (g_sleepFace == i);
        const uint16_t fill = on ? ACCENT : HEAD;
        const uint16_t fg = on ? ACCENT_FG : HEAD_FG;
        tft.fillRoundRect(fbx, fy, setBtnW(), clockBtnH(), 10, fill);
        textCenter(2, fbx + setBtnW() / 2, fy + clockBtnH() / 2, fg, fill, kFaceLabels[i]);
        tft.drawRoundRect(fbx, fy, setBtnW(), clockBtnH(), 10, on ? ACCENT : EDGE);
    }

    const int ty = settingTimeY();
    text(1, lx, clockLabelY(1), DIM, PANEL, "TIME");
    char timeVal[8];
    snprintf(timeVal, sizeof timeVal, "%02d:%02d", v.clockH, v.clockM);
    const int vx = settingTimeValX();
    const int vw = settingTimeValW();
    tft.fillRoundRect(vx, ty, vw, clockBtnH(), 10, HEAD);
    textCenter(2, vx + vw / 2, ty + clockBtnH() / 2, HEAD_FG, HEAD, timeVal);
    tft.drawRoundRect(vx, ty, vw, clockBtnH(), 10, ACCENT);
    static const char* const kTimeLabels[4] = {"H-", "H+", "M-", "M+"};
    for (int i = 0; i < 4; i++) {
        const int tb = settingTimeBtnX(i);
        tft.fillRoundRect(tb, ty, SETTING_TIME_BTN_W, clockBtnH(), 10, HEAD);
        textCenter(2, tb + SETTING_TIME_BTN_W / 2, ty + clockBtnH() / 2, HEAD_FG, HEAD,
                   kTimeLabels[i]);
        tft.drawRoundRect(tb, ty, SETTING_TIME_BTN_W, clockBtnH(), 10, EDGE);
    }

    const int wy = settingWatchY();
    char watchLabel[24];
    snprintf(watchLabel, sizeof watchLabel, "SLEEP BRT %u%%", (unsigned)g_sleepBrt);
    text(1, lx, clockLabelY(2), DIM, PANEL, watchLabel);
    static const char* const kWatchLabels[2] = {"DIM -", "BRT +"};
    for (int i = 0; i < 2; i++) {
        const int wbx = settingWatchX(i);
        tft.fillRoundRect(wbx, wy, settingWatchW(), clockBtnH(), 10, HEAD);
        textCenter(2, wbx + settingWatchW() / 2, wy + clockBtnH() / 2, HEAD_FG, HEAD,
                   kWatchLabels[i]);
        tft.drawRoundRect(wbx, wy, settingWatchW(), clockBtnH(), 10, EDGE);
    }

    const int fsy = settingFullSleepY();
    text(1, lx, clockLabelY(3), DIM, PANEL, "FULL SLEEP");
    static const char* const kFullSleepLabels[2] = {"OFF", "ON"};
    for (int i = 0; i < 2; i++) {
        const int fbx = settingFullSleepX(i);
        const bool on = (i == 1) ? g_fullSleep : !g_fullSleep;
        const uint16_t fill = on ? ACCENT : HEAD;
        const uint16_t fg = on ? ACCENT_FG : HEAD_FG;
        tft.fillRoundRect(fbx, fsy, settingFullSleepW(), clockBtnH(), 10, fill);
        textCenter(2, fbx + settingFullSleepW() / 2, fsy + clockBtnH() / 2, fg, fill,
                   kFullSleepLabels[i]);
        tft.drawRoundRect(fbx, fsy, settingFullSleepW(), clockBtnH(), 10, on ? ACCENT : EDGE);
    }
}

void renderClockSettings(const UiView& v) {
    uint32_t state = HASH_SEED;
    hashU32(state, (uint32_t)g_sleepBrt);
    hashU32(state, (uint32_t)g_sleepFace);
    hashU32(state, (uint32_t)v.clockH);
    hashU32(state, (uint32_t)v.clockM);
    hashU32(state, g_fullSleep ? 1u : 0u);
    state = hashDone(state);
    if (state != g_prev.settingsState) {
        drawClockSettings(v);
        g_prev.settingsState = state;
    }
}

// --- simple calculator state and logic ---
char g_calcEntry[16] = "0";
double g_calcAcc = 0.0;
char g_calcOp = 0;
bool g_calcFresh = false;
bool g_calcErr = false;

void calcClearAll() {
    strcpy(g_calcEntry, "0");
    g_calcAcc = 0.0;
    g_calcOp = 0;
    g_calcFresh = false;
    g_calcErr = false;
}

void calcSetResult(double v) {
    if (!isfinite(v)) {
        g_calcErr = true;
        strcpy(g_calcEntry, "ERROR");
        return;
    }
    if (v == 0.0) v = 0.0;  // no negative zero
    snprintf(g_calcEntry, sizeof g_calcEntry, "%.6g", v);
}

double calcApply(double a, double b, char op) {
    if (op == '+') return a + b;
    if (op == '-') return a - b;
    if (op == '*') return a * b;
    if (op == '/') return b == 0.0 ? (0.0 / 0.0) : a / b;
    return b;
}

void calcPressKey(const char* key) {
    if (key == nullptr || key[0] == '\0') return;
    if (strcmp(key, "C") == 0) {
        calcClearAll();
        return;
    }
    if (g_calcErr) {
        calcClearAll();
        if (strcmp(key, "DEL") == 0) return;
    }
    if (strcmp(key, "DEL") == 0) {
        const size_t n = strlen(g_calcEntry);
        if (n <= 1) strcpy(g_calcEntry, "0");
        else g_calcEntry[n - 1] = '\0';
        return;
    }
    if (key[0] >= '0' && key[0] <= '9' && key[1] == '\0') {
        if (g_calcFresh) {
            strcpy(g_calcEntry, "0");
            g_calcFresh = false;
        }
        if (strcmp(g_calcEntry, "0") == 0) g_calcEntry[0] = key[0];
        else if (strlen(g_calcEntry) < 12) strcat(g_calcEntry, key);
        return;
    }
    if (strcmp(key, ".") == 0) {
        if (g_calcFresh) {
            strcpy(g_calcEntry, "0");
            g_calcFresh = false;
        }
        if (strchr(g_calcEntry, '.') == nullptr && strlen(g_calcEntry) < 12)
            strcat(g_calcEntry, ".");
        return;
    }
    if (strcmp(key, "+/-") == 0) {
        if (g_calcEntry[0] == '-') memmove(g_calcEntry, g_calcEntry + 1, strlen(g_calcEntry));
        else if (strcmp(g_calcEntry, "0") != 0 && strlen(g_calcEntry) < 13) {
            memmove(g_calcEntry + 1, g_calcEntry, strlen(g_calcEntry) + 1);
            g_calcEntry[0] = '-';
        }
        return;
    }
    if (strcmp(key, "%") == 0) {
        calcSetResult(atof(g_calcEntry) / 100.0);
        g_calcFresh = true;
        return;
    }
    if (strcmp(key, "=") == 0) {
        if (g_calcOp == 0) {
            g_calcFresh = true;
            return;
        }
        const double b = g_calcFresh ? g_calcAcc : atof(g_calcEntry);
        const double r = calcApply(g_calcAcc, b, g_calcOp);
        g_calcOp = 0;
        g_calcFresh = true;
        calcSetResult(r);
        return;
    }
    if (strcmp(key, "+") == 0 || strcmp(key, "-") == 0 || strcmp(key, "*") == 0 ||
        strcmp(key, "/") == 0) {
        const double v = atof(g_calcEntry);
        if (g_calcOp != 0 && !g_calcFresh) {
            const double r = calcApply(g_calcAcc, v, g_calcOp);
            if (!isfinite(r)) {
                g_calcOp = 0;
                g_calcFresh = true;
                calcSetResult(r);
                return;
            }
            g_calcAcc = r;
            calcSetResult(r);
        } else if (g_calcOp == 0) {
            g_calcAcc = v;
        }
        g_calcOp = key[0];
        g_calcFresh = true;
        return;
    }
}

void drawCalc(const UiView& v) {
    (void)v;
    tft.fillRoundRect(PANEL_X, CALC_PANEL_Y, panelW(), calcPanelH(), PANEL_R, PANEL);
    tft.drawRoundRect(PANEL_X, CALC_PANEL_Y, panelW(), calcPanelH(), PANEL_R, EDGE);
    const int dx = calcPadX();
    const int dy = calcDisplayY();
    const int dw = calcPadW();
    const int dh = calcDisplayH();
    tft.fillRoundRect(dx, dy, dw, dh, 10, HEAD);
    tft.drawRoundRect(dx, dy, dw, dh, 10, g_calcErr ? RED : ACCENT);
    // Pending operation on the left so each operator press shows at once.
    if (g_calcOp != 0) {
        char pend[24];
        snprintf(pend, sizeof pend, "%g %c", g_calcAcc, g_calcOp);
        text(1, dx + 8, dy + (dh - 8) / 2, HEAD_DIM, HEAD, pend);
    }
    textRight(2, dx + dw - 8, dy + (dh - 14) / 2, g_calcErr ? RED : HEAD_FG, HEAD, g_calcEntry);
    const int kw = calcKeyW();
    const int kh = calcKeyH();
    for (int r = 0; r < 5; r++) {
        for (int c = 0; c < 4; c++) {
            const char* k = calcKeyLabel(r, c);
            const int kx = calcKeyX(c);
            const int ky = calcKeyY(r);
            const bool eq = strcmp(k, "=") == 0;
            const bool clr = strcmp(k, "C") == 0;
            const bool op = k[1] == '\0' && strchr("+-*/%", k[0]) != nullptr;
            const uint16_t fill = eq ? ACCENT : HEAD;
            const uint16_t fg = eq ? ACCENT_FG : (clr ? RED : HEAD_FG);
            const uint16_t border = eq ? ACCENT : (op ? ACCENT : EDGE);
            tft.fillRoundRect(kx, ky, kw, kh, 10, fill);
            tft.drawRoundRect(kx, ky, kw, kh, 10, border);
            textCenter(2, kx + kw / 2, ky + kh / 2, fg, fill, k);
        }
    }
}

void renderCalc(const UiView& v) {
    uint32_t state = HASH_SEED;
    hashStr(state, g_calcEntry);
    hashU32(state, g_calcErr ? 1u : 0u);
    hashU32(state, (uint32_t)g_calcOp);
    hashU32(state, (uint32_t)(int32_t)(g_calcAcc * 1000.0));
    state = hashDone(state);
    if (state != g_prev.auxHash) {
        drawCalc(v);
        g_prev.auxHash = state;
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

// --- local ESP-SDR waterfall state (also safe when SDR is inactive) ---
constexpr int SDR_COLS = 256;
constexpr int SDR_ROWS = 110;  // full landscape waterfall; portrait uses 2 px per row
int8_t* g_sdrHist = nullptr;   // SDR_ROWS * SDR_COLS
int8_t* g_sdrBins = nullptr;   // SDR_COLS
uint16_t* g_sdrStrip = nullptr;  // 320 * 8 pixels
int g_sdrHistCount = 0;
uint32_t g_sdrFreq = 0;
bool g_sdrHasBins = false;
bool g_sdrError = false;
float g_sdrFloorDb = -100.0f;  // ESP-WebSDR display floor
float g_sdrRangeDb = 80.0f;    // ESP-WebSDR display range
bool g_sdrScaleInit = false;
uint16_t g_sdrLut[256];
bool g_sdrLutReady = false;
uint32_t g_sdrRowGen = 0;
uint32_t g_sdrSpecGen = 0xFFFFFFFFu;
uint32_t g_sdrWaterGen = 0xFFFFFFFFu;
bool g_sdrWaterCleared = false;
bool g_sdrChromeValid = false;
bool g_sdrSpecErrShown = false;
bool g_sdrWaterErrShown = false;
struct SdrChromeState {
    uint16_t freq;
    uint8_t zoom;
    uint8_t soundLvl;
    bool decoder;
    uint8_t demod;
    bool hold;
    bool listen;
    bool audioBad;
    int8_t batt;
};
SdrChromeState g_sdrChrome = {};

// Decoder text cache: only changed lines are redrawn, like the SDR chrome.
constexpr int DEC_LINES = 22;
constexpr int DEC_COLS = 64;
char g_decLines[DEC_LINES][DEC_COLS] = {{0}};
uint16_t g_decLineCols[DEC_LINES] = {0};
char g_decNew[DEC_LINES][DEC_COLS];
uint16_t g_decNewCols[DEC_LINES];
bool g_decValid = false;
bool g_sdrLastDecoder = false;
bool g_sdrDevListShown = false;
int g_decMaxLines = 0;
bool g_sdrDevShown = false;
uint32_t g_sdrDevHash = 0;

// ESP-WebSDR waterfall palette (app.js), weakest to strongest. Build the
// 256-entry LUT with the same rounding as the website.
void ensureSdrLut() {
    if (g_sdrLutReady) return;
    static const uint8_t stops[8][3] = {
        {3, 8, 23},     {18, 31, 81},   {38, 63, 153},  {30, 139, 181},
        {66, 213, 174}, {217, 237, 103}, {255, 162, 61}, {255, 244, 228},
    };
    for (unsigned v = 0; v < 256; v++) {
        const float p = (float)v * 7.0f / 255.0f;
        int j = (int)p;
        if (j > 6) j = 6;
        const float t = p - (float)j;
        int c[3];
        for (int k = 0; k < 3; k++) {
            c[k] = (int)((float)stops[j][k] * (1.0f - t) + (float)stops[j + 1u][k] * t + 0.5f);
        }
        g_sdrLut[v] = rgb565((uint8_t)c[0], (uint8_t)c[1], (uint8_t)c[2]);
    }
    g_sdrLutReady = true;
}

void freeSdrBuffers() {
    free(g_sdrHist);
    g_sdrHist = nullptr;
    free(g_sdrBins);
    g_sdrBins = nullptr;
    free(g_sdrStrip);
    g_sdrStrip = nullptr;
}

bool ensureSdrBuffers() {
    ensureSdrLut();
    if (g_sdrHist != nullptr && g_sdrBins != nullptr && g_sdrStrip != nullptr) return true;
    if (g_sdrHist == nullptr) g_sdrHist = (int8_t*)malloc((size_t)SDR_ROWS * SDR_COLS);
    if (g_sdrBins == nullptr) g_sdrBins = (int8_t*)malloc(SDR_COLS);
    if (g_sdrStrip == nullptr) g_sdrStrip = (uint16_t*)malloc(320 * 16 * sizeof(uint16_t));
    if (g_sdrHist == nullptr || g_sdrBins == nullptr || g_sdrStrip == nullptr) {
        freeSdrBuffers();
        return false;
    }
    return true;
}

void resetSdrDecoderUi() {
    g_decValid = false;
    g_decMaxLines = 0;
}

void invalidateSdrDraw() {
    g_sdrRowGen++;
    g_sdrSpecGen = 0xFFFFFFFFu;
    g_sdrWaterGen = 0xFFFFFFFFu;
    g_sdrWaterCleared = false;
    g_sdrChromeValid = false;
    g_sdrSpecErrShown = false;
    g_sdrWaterErrShown = false;
    resetSdrDecoderUi();
}

void resetSdrHistory() {
    if (g_sdrHist != nullptr) memset(g_sdrHist, 0, (size_t)SDR_ROWS * SDR_COLS);
    if (g_sdrBins != nullptr) memset(g_sdrBins, 0, SDR_COLS);
    g_sdrHistCount = 0;
    g_sdrFreq = 0;
    g_sdrHasBins = false;
    g_sdrError = false;
    g_sdrFloorDb = -100.0f;
    g_sdrRangeDb = 80.0f;
    g_sdrScaleInit = false;
    invalidateSdrDraw();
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
    return screen == UI_TOOLS || screen == UI_GAMES || screen == UI_CHANNELS || screen == UI_PROBES ||
           screen == UI_WPS || screen == UI_SECURITY || screen == UI_ALERTS ||
           screen == UI_PHANTOM || screen == UI_PACKETMON || screen == UI_SPAM ||
           screen == UI_BLEWATCH || screen == UI_HIDDEN || screen == UI_CLIENTS ||
           screen == UI_OPENAPS || screen == UI_TWINS || screen == UI_TERMEDIT ||
           screen == UI_BLEPHANTOM;
}

const char* auxTitle(int screen) {
    switch (screen) {
        case UI_TOOLS: return "";
        case UI_GAMES: return "GAMES";
        case UI_CHANNELS: return "CHANNELS";
        case UI_PROBES: return "PROBE WATCH";
        case UI_WPS: return "WPS SURVEY";
        case UI_SECURITY: return "SECURITY SURVEY";
        case UI_ALERTS: return "ALERTS";
        case UI_PHANTOM: return "PHANTOM HONEYPOT";
        case UI_PACKETMON: return "PACKET MONITOR";
        case UI_SPAM: return "BLE SPAM";
        case UI_BLEPHANTOM: return "BLE PHANTOM";
        case UI_BLEWATCH: return "BLE WATCH";
        case UI_HIDDEN: return "HIDDEN APS";
        case UI_CLIENTS: return "WIFI CLIENTS";
        case UI_OPENAPS: return "OPEN WIFI";
        case UI_TWINS: return "SSID TWINS";
        case UI_TERMEDIT: return "SHELL TEXT";
        case UI_SDR: return "ESP-SDR";
        default: return "";
    }
}

void auxRightText(const char* s) {
    tft.fillRect(screenW() / 2, BODY_Y, screenW() / 2, LIST_PANEL_Y - BODY_Y, BG);
    textRight(1, PANEL_X + panelW() - 8, CHIP_Y + 9, DIM, BG, s);
}

void drawAuxRow(int row, const char* tag, uint16_t tagCol, const char* title, uint16_t titleCol,
                const char* sub, uint16_t subCol, const char* right, uint16_t rightCol,
                bool selected = false, int listY = LIST_Y, int pitch = 0) {
    const int y = listY + row * (pitch > 0 ? pitch : rowH());
    const uint16_t rowBg = selected ? HEAD : PANEL;
    const uint16_t tTitle = selected ? HEAD_FG : titleCol;
    const uint16_t tSub = selected ? HEAD_DIM : subCol;
    const uint16_t tRight = selected ? HEAD_FG : rightCol;
    const bool compact = rowH() <= 22;
    const int titleY = y + (compact ? 0 : 1);
    const int subY = y + (compact ? 13 : 16);
    tft.fillRect(ROW_X, y, rowW(), rowH(), rowBg);
    if (selected) tft.drawRoundRect(ROW_X, y, rowW() - 1, rowH() - 1, 4, ACCENT);
    int tx = ROW_X + 4;
    if (tag != nullptr && tag[0] != '\0') {
        tft.fillRoundRect(ROW_X + 5, y + (compact ? 4 : 5), 16, compact ? 14 : 15, 4, tagCol);
        textCenter(1, ROW_X + 13, y + (compact ? 11 : 12), BG, tagCol, tag);
        tx = ROW_X + 28;
    }
    char line[80];
    const int titleChars = (rowW() - (tx - ROW_X) - 46) / 8;
    copyClip(line, sizeof line, title, (size_t)(titleChars > 1 ? titleChars : 1));
    text(2, tx, titleY, tTitle, rowBg, line);
    if (sub != nullptr) {
        const int subChars = (rowW() - (tx - ROW_X) - 6) / 6;
        copyClip(line, sizeof line, sub, (size_t)(subChars > 1 ? subChars : 1));
        text(1, tx, subY, tSub, rowBg, line);
    }
    if (right != nullptr && right[0] != '\0') {
        textRight(2, ROW_X + rowW() - 4, titleY, tRight, rowBg, right);
    }
}

uint32_t auxHash(const UiView& v) {
    uint32_t h = HASH_SEED;
    hashU32(h, (uint32_t)v.screen);
    hashU32(h, (uint32_t)v.toolTop);
    if (v.screen == UI_GAMES) {
        hashU32(h, (uint32_t)v.toolSel);
    } else if (v.screen == UI_TOOLS) {
        hashStr(h, v.notice);
        hashU32(h, (uint32_t)v.toolSel);
        hashU32(h, radio::streamMode());
        hashU32(h, phantom::active() ? 1u : 0u);
    } else if (v.screen == UI_CHANNELS) {
        for (int ch = 1; ch <= 13; ch++) {
            hashU32(h, (uint32_t)radio::channelFrameRate((uint8_t)ch));
            hashU32(h, (uint32_t)radio::channelApCount((uint8_t)ch));
        }
        hashU32(h, radio::bleAdvCount());
        hashU32(h, v.scanOn ? 1u : 0u);
    } else if (v.screen == UI_PROBES) {
        for (int i = 0; i < radio::tableCount(); i++) {
            const FieldSignal* s = radio::tableAt(i);
            if (s == nullptr || s->type != SIG_WIFI_CLIENT || s->probes == 0) continue;
            hashBytes(h, s->mac, 6);
            hashStr(h, s->name);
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
    } else if (v.screen == UI_BLEWATCH) {
        for (int i = 0; i < radio::tableCount(); i++) {
            const FieldSignal* s = radio::tableAt(i);
            if (s == nullptr || s->type != SIG_BLE) continue;
            hashBytes(h, s->mac, 6);
            hashStr(h, s->name);
            hashStr(h, s->vendor);
            hashStr(h, s->kind);
            hashU32(h, (uint32_t)(int32_t)s->rssi);
            hashU32(h, s->seen);
            hashU32(h, s->connectable);
        }
    } else if (v.screen == UI_HIDDEN) {
        for (int i = 0; i < radio::tableCount(); i++) {
            const FieldSignal* s = radio::tableAt(i);
            if (s == nullptr || s->type != SIG_WIFI || s->name[0] != '\0') continue;
            hashBytes(h, s->mac, 6);
            hashStr(h, s->vendor);
            hashU32(h, (uint32_t)(int32_t)s->rssi);
            hashU32(h, s->channel);
            hashU32(h, s->auth);
        }
    } else if (v.screen == UI_CLIENTS) {
        for (int i = 0; i < radio::tableCount(); i++) {
            const FieldSignal* s = radio::tableAt(i);
            if (s == nullptr || s->type != SIG_WIFI_CLIENT) continue;
            hashBytes(h, s->mac, 6);
            hashStr(h, s->name);
            hashStr(h, s->vendor);
            hashU32(h, s->probes);
            hashU32(h, s->frames);
            hashU32(h, s->channel);
            hashU32(h, (uint32_t)(int32_t)s->rssi);
            hashU32(h, s->hasParent ? 1u : 0u);
            hashBytes(h, s->parentMac, 6);
        }
    } else if (v.screen == UI_OPENAPS || v.screen == UI_TWINS) {
        for (int i = 0; i < radio::tableCount(); i++) {
            const FieldSignal* s = radio::tableAt(i);
            if (s == nullptr || s->type != SIG_WIFI) continue;
            if (v.screen == UI_OPENAPS && !openWeakAp(s)) continue;
            if (v.screen == UI_TWINS && !twinAp(s)) continue;
            hashBytes(h, s->mac, 6);
            hashStr(h, s->name);
            hashStr(h, s->vendor);
            hashU32(h, (uint32_t)(int32_t)s->rssi);
            hashU32(h, s->channel);
            hashU32(h, s->auth);
            hashU32(h, s->akm);
        }
    } else if (v.screen == UI_TERMEDIT) {
        hashStr(h, g_termWork);
        hashU32(h, (uint32_t)v.termPos);
        hashStr(h, g_termText);
    } else if (v.screen == UI_ALERTS) {
        hashU32(h, (uint32_t)g_alertMode);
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
        hashU32(h, (uint32_t)v.spamSel);
        hashU32(h, blespam::packets());
    } else if (v.screen == UI_BLEPHANTOM) {
        hashU32(h, blephantom::isRunning() ? 1u : 0u);
        hashU32(h, blephantom::isConnected() ? 1u : 0u);
        hashU32(h, blephantom::scriptRunning() ? 1u : 0u);
        hashStr(h, blephantom::stateLabel());
        hashStr(h, blephantom::scriptLabel());
        hashU32(h, blephantom::keysSent());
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
    const int rows = toolsVisibleRows();
    for (int row = 0; row < rows; row++) {
        const int idx = v.toolTop + row;
        if (idx < 0 || idx >= TOOL_COUNT) continue;
        char num[4];
        snprintf(num, sizeof num, "%d", idx + 1);
        char sub[64];
        if (idx == 2) {
            snprintf(sub, sizeof sub, "test AP + portal: %s", phantom::active() ? "ON" : "OFF");
        } else if (idx == 10) {
            const uint8_t mode = radio::streamMode();
            snprintf(sub, sizeof sub, "USB capture: %s", mode == 1 ? "PCAP ON" : (mode == 2 ? "HEX ON" : "OFF"));
        } else if (idx == 12) {
            snprintf(sub, sizeof sub, "test adverts: %s",
                     blespam::isRunning() ? blespam::modeName(blespam::mode()) : "OFF");
        } else if (idx == 18) {
            snprintf(sub, sizeof sub, "Ghost ESP BadBLE: %s",
                     blephantom::isRunning() ? blephantom::stateLabel() : "OFF");
        } else {
            copyClip(sub, sizeof sub, kTools[idx].sub, sizeof sub - 1);
        }
        drawAuxRow(row, num, HEAD, kTools[idx].title, FG, sub, DIM, nullptr, DIM,
                   false, toolsRowY0(), toolsRowPitch());
    }
    // Short message (for example a saved CSV) as a small overlay at the bottom.
    if (v.notice[0] != '\0') {
        char nb[26];
        copyClip(nb, sizeof nb, v.notice, 22);
        const int tw = (int)strlen(nb) * 6 + 14;
        const int tx = (screenW() - tw) / 2;
        const int ty = TOOLS_PANEL_Y + toolsPanelH() - 18;
        tft.fillRoundRect(tx, ty, tw, 14, 5, HEAD);
        tft.drawRoundRect(tx, ty, tw, 14, 5, AMBER);
        textCenter(1, screenW() / 2, ty + 7, FG, HEAD, nb);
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
        snprintf(buf, sizeof buf, "probes %u  frames %u  %s", (unsigned)s->probes,
                 (unsigned)s->frames, wifiMaker(s));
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
    const int rows = alertRows();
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
    const HudBtnSpec ab[1] = {{
        g_alertMode ? "ALERT: VIBRATE" : "ALERT: SOUND",
        g_alertMode ? BTN_PRIMARY : BTN_NORMAL,
    }};
    drawHudRow(alertBtnY(), HUD_BTN_H, 1, ab);
    const int pages = (radio::alertCount() + rows - 1) / rows;
    snprintf(buf, sizeof buf, "%d/%d", (v.toolTop / rows) + 1, pages > 0 ? pages : 1);
    auxRightText(buf);
}

void drawBleWatch(const UiView& v) {
    const FieldSignal* items[AUX_SORT_MAX];
    int n = 0;
    for (int i = 0; i < radio::tableCount() && n < AUX_SORT_MAX; i++) {
        const FieldSignal* s = radio::tableAt(i);
        if (s != nullptr && s->type == SIG_BLE) items[n++] = s;
    }
    for (int i = 1; i < n; i++) {
        const FieldSignal* key = items[i];
        int j = i - 1;
        while (j >= 0 && (items[j]->rssi < key->rssi ||
                          (items[j]->rssi == key->rssi && items[j]->seen < key->seen))) {
            items[j + 1] = items[j];
            j--;
        }
        items[j + 1] = key;
    }
    if (n == 0) {
        text(2, ROW_X + 8, LIST_Y + 18, DIM, PANEL, "no BLE devices yet");
        text(1, ROW_X + 8, LIST_Y + 44, DIM, PANEL, "Run a scan to listen for adverts.");
    }
    char buf[96];
    for (int row = 0; row < visibleRows(); row++) {
        const int idx = v.toolTop + row;
        if (idx < 0 || idx >= n) continue;
        const FieldSignal* s = items[idx];
        char title[64];
        copyClip(title, sizeof title, s->name[0] ? s->name : "(no name)", 32);
        char mac[18];
        radio::formatMac(s->mac, mac);
        const char* kind = s->vendor[0] ? s->vendor : (s->kind[0] ? s->kind : "BLE");
        snprintf(buf, sizeof buf, "%s  %s  x%lu", mac, kind, (unsigned long)s->seen);
        char rs[8];
        snprintf(rs, sizeof rs, "%d", (int)s->rssi);
        drawAuxRow(row, s->connectable ? "C" : "B", GREEN, title, FG, buf, DIM, rs,
                   s->rssi > -70 ? FG : DIM);
    }
    snprintf(buf, sizeof buf, "%d BLE", n);
    auxRightText(buf);
}

void drawHidden(const UiView& v) {
    const FieldSignal* items[AUX_SORT_MAX];
    int n = 0;
    for (int i = 0; i < radio::tableCount() && n < AUX_SORT_MAX; i++) {
        const FieldSignal* s = radio::tableAt(i);
        if (s != nullptr && s->type == SIG_WIFI && s->name[0] == '\0') items[n++] = s;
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
        text(2, ROW_X + 8, LIST_Y + 18, DIM, PANEL, "no hidden APs yet");
        text(1, ROW_X + 8, LIST_Y + 44, DIM, PANEL, "Hidden SSID beacons show here.");
    }
    char buf[96];
    for (int row = 0; row < visibleRows(); row++) {
        const int idx = v.toolTop + row;
        if (idx < 0 || idx >= n) continue;
        const FieldSignal* s = items[idx];
        char mac[18];
        radio::formatMac(s->mac, mac);
        snprintf(buf, sizeof buf, "%s  ch %u  %s", mac, (unsigned)s->channel, wifiMaker(s));
        char rs[8];
        snprintf(rs, sizeof rs, "%d", (int)s->rssi);
        drawAuxRow(row, "H", AMBER, "(hidden SSID)", AMBER, buf, DIM, rs,
                   s->rssi > -70 ? FG : DIM);
    }
    snprintf(buf, sizeof buf, "%d hidden", n);
    auxRightText(buf);
}

int securityRank(const FieldSignal* s);

void drawClients(const UiView& v) {
    const FieldSignal* items[AUX_SORT_MAX];
    int n = 0;
    for (int i = 0; i < radio::tableCount() && n < AUX_SORT_MAX; i++) {
        const FieldSignal* s = radio::tableAt(i);
        if (s != nullptr && s->type == SIG_WIFI_CLIENT) items[n++] = s;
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
        text(2, ROW_X + 8, LIST_Y + 18, DIM, PANEL, "no Wi-Fi clients yet");
        text(1, ROW_X + 8, LIST_Y + 44, DIM, PANEL, "Run SCAN CLIENTS on an AP detail.");
    }
    char buf[140];
    for (int row = 0; row < visibleRows(); row++) {
        const int idx = v.toolTop + row;
        if (idx < 0 || idx >= n) continue;
        const FieldSignal* s = items[idx];
        char mac[18];
        radio::formatMac(s->mac, mac);
        const FieldSignal* ap = radio::apForClient(s);
        char via[40] = "";
        if (ap != nullptr) {
            char apName[34];
            if (ap->name[0] != '\0') copyClip(apName, sizeof apName, ap->name, sizeof apName - 1);
            else radio::formatMac(ap->mac, apName);
            snprintf(via, sizeof via, "  via %s", apName);
        }
        snprintf(buf, sizeof buf, "ch %u  %s  pr %u  f %u%s", (unsigned)s->channel,
                 s->vendor[0] ? s->vendor : "client", (unsigned)s->probes,
                 (unsigned)s->frames, via);
        char rs[8];
        snprintf(rs, sizeof rs, "%d", (int)s->rssi);
        drawAuxRow(row, "C", PURPLE, mac, PURPLE, buf, DIM, rs,
                   s->rssi > -70 ? FG : DIM);
    }
    snprintf(buf, sizeof buf, "%d clients", n);
    auxRightText(buf);
}

void drawOpenAps(const UiView& v) {
    const FieldSignal* items[AUX_SORT_MAX];
    int n = 0;
    for (int i = 0; i < radio::tableCount() && n < AUX_SORT_MAX; i++) {
        const FieldSignal* s = radio::tableAt(i);
        if (s != nullptr && openWeakAp(s)) items[n++] = s;
    }
    for (int i = 1; i < n; i++) {
        const FieldSignal* key = items[i];
        const int kr = securityRank(key);
        int j = i - 1;
        while (j >= 0) {
            const int jr = securityRank(items[j]);
            if (jr < kr || (jr == kr && items[j]->rssi >= key->rssi)) break;
            items[j + 1] = items[j];
            j--;
        }
        items[j + 1] = key;
    }
    if (n == 0) {
        text(2, ROW_X + 8, LIST_Y + 18, DIM, PANEL, "no open or WEP access points");
        text(1, ROW_X + 8, LIST_Y + 44, DIM, PANEL, "They show here after a Wi-Fi sweep.");
    }
    char buf[110];
    for (int row = 0; row < visibleRows(); row++) {
        const int idx = v.toolTop + row;
        if (idx < 0 || idx >= n) continue;
        const FieldSignal* s = items[idx];
        char title[64];
        copyClip(title, sizeof title, s->name[0] ? s->name : "(hidden SSID)", 32);
        char mac[18];
        radio::formatMac(s->mac, mac);
        const char* suite = radio::authSuiteLabel(s);
        snprintf(buf, sizeof buf, "%s  ch %u  %s  %s", mac, (unsigned)s->channel, suite,
                 wifiMaker(s));
        char rs[8];
        snprintf(rs, sizeof rs, "%d", (int)s->rssi);
        drawAuxRow(row, "!", AMBER, title, AMBER, buf, DIM, rs,
                   s->rssi > -70 ? FG : DIM);
    }
    snprintf(buf, sizeof buf, "%d open", n);
    auxRightText(buf);
}

void drawTwins(const UiView& v) {
    const FieldSignal* items[AUX_SORT_MAX];
    int n = 0;
    for (int i = 0; i < radio::tableCount() && n < AUX_SORT_MAX; i++) {
        const FieldSignal* s = radio::tableAt(i);
        if (s != nullptr && twinAp(s)) items[n++] = s;
    }
    for (int i = 1; i < n; i++) {
        const FieldSignal* key = items[i];
        int j = i - 1;
        while (j >= 0) {
            const int c = strcmp(items[j]->name, key->name);
            if (c < 0 || (c == 0 && items[j]->rssi >= key->rssi)) break;
            items[j + 1] = items[j];
            j--;
        }
        items[j + 1] = key;
    }
    if (n == 0) {
        text(2, ROW_X + 8, LIST_Y + 18, DIM, PANEL, "no duplicate SSIDs yet");
        text(1, ROW_X + 8, LIST_Y + 44, DIM, PANEL, "One SSID on two BSSIDs shows here.");
    }
    char buf[120];
    for (int row = 0; row < visibleRows(); row++) {
        const int idx = v.toolTop + row;
        if (idx < 0 || idx >= n) continue;
        const FieldSignal* s = items[idx];
        char title[64];
        copyClip(title, sizeof title, s->name, 32);
        char mac[18];
        radio::formatMac(s->mac, mac);
        snprintf(buf, sizeof buf, "%s  ch %u  %s  %s", mac, (unsigned)s->channel,
                 radio::authSuiteLabel(s), wifiMaker(s));
        char rs[8];
        snprintf(rs, sizeof rs, "%d", (int)s->rssi);
        drawAuxRow(row, "T", AMBER, title, AMBER, buf, DIM, rs,
                   s->rssi > -70 ? FG : DIM);
    }
    snprintf(buf, sizeof buf, "%d rows", n);
    auxRightText(buf);
}

void drawTermEdit(const UiView& v) {
    const int x = PANEL_X + 10;
    const int pw = panelW() - 20;
    int y = LIST_PANEL_Y + 8;
    char preview[TERM_TEXT_MAX + 8];
    snprintf(preview, sizeof preview, "$ %s", g_termWork);
    text(2, x, y, ACCENT, PANEL, preview);
    y += 22;
    text(1, x, y, DIM, PANEL, "CHAR+ changes the letter. POS- / POS+ moves.");
    y += 14;
    for (int i = 0; i < TERM_TEXT_MAX; i++) {
        const int cx = x + i * 8;
        if (cx + 8 > x + pw) break;
        if (i == v.termPos) tft.drawRect(cx - 1, y - 2, 10, 14, ACCENT);
        const char c = g_termWork[i];
        char ch[2] = {c != '\0' ? c : ' ', '\0'};
        text(2, cx, y, c == ' ' ? DIM : FG, PANEL, ch);
    }
    y += 24;
    char info[64];
    snprintf(info, sizeof info, "POS %d/%d   CHAR '%c'", v.termPos + 1, TERM_TEXT_MAX,
             g_termWork[v.termPos] ? g_termWork[v.termPos] : ' ');
    text(1, x, y, FG, PANEL, info);
    y += 14;
    text(1, x, y, DIM, PANEL, "This text is the shell prompt in Terminal theme.");
    const HudBtnSpec tb[3] = {{"POS-", v.termPos > 0 ? BTN_NORMAL : BTN_DIM},
                              {"POS+", v.termPos + 1 < TERM_TEXT_MAX ? BTN_NORMAL : BTN_DIM},
                              {"CHAR+", BTN_NORMAL}};
    drawHudRow(termBtnY(), HUD_BTN_H, 3, tb);
    auxRightText("EDIT");
}

void drawChannels(const UiView& v) {
    const int x = PANEL_X + 10;
    const int pw = panelW() - 20;
    const int top = LIST_PANEL_Y + 8;
    text(1, x, top, DIM, PANEL, "2.4 GHz FRAMES/S");
    char buf[32];
    snprintf(buf, sizeof buf, "BLE ADS %lu", (unsigned long)radio::bleAdvCount());
    textRight(1, x + pw, top, DIM, PANEL, buf);

    const int barTop = top + 20;
    const int barBottom = chanBtnY() - 18;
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
    const HudBtnSpec cb[2] = {{v.scanOn ? "STOP" : "SCAN", BTN_PRIMARY}, {"STATUS", BTN_NORMAL}};
    drawHudRow(chanBtnY(), HUD_BTN_H, 2, cb);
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
    const int hintY = phantomBtnY() - 12;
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
    const HudBtnSpec pb[2] = {{on ? "OFF" : "ON", BTN_PRIMARY}, {"SAVE", BTN_NORMAL}};
    drawHudRow(phantomBtnY(), HUD_BTN_H, 2, pb);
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

    const int rowHt = rowH();
    int rowCount = (pmBtnY() - 4 - (top + 32)) / rowHt;
    if (rowCount < 1) rowCount = 1;
    if (rowCount > 6) rowCount = 6;
    const int rows = rowCount;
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
    } else {
        const int subChars = (rowW() - 28 - 6) / 6;
        const bool compactRow = rowHt <= 22;
        for (int r = 0; r < rows; r++) {
            radio::PacketInfo pk;
            if (!radio::packetMonPacket(r, pk)) break;
            const char tag = pk.type == 0 ? 'M' : (pk.type == 1 ? 'C' : 'D');
            const uint16_t col = pk.type == 0 ? GREEN : (pk.type == 1 ? BLUE : PURPLE);
            tft.fillRect(ROW_X, y, rowW(), rowHt, PANEL);
            tft.fillRoundRect(ROW_X + 5, y + (compactRow ? 4 : 5), 16, compactRow ? 14 : 15, 4, col);
            char ts[2] = {tag, '\0'};
            textCenter(1, ROW_X + 13, y + (compactRow ? 11 : 12), BG, col, ts);
            char tx[18];
            char rx[18];
            radio::formatMac(pk.tx, tx);
            radio::formatMac(pk.rx, rx);
            text(2, ROW_X + 28, y + (compactRow ? 0 : 1), FG, PANEL, tx);
            snprintf(buf, sizeof buf, "ch %u  %d dBm  len %u  to %s", (unsigned)pk.channel,
                     (int)pk.rssi, (unsigned)pk.len, rx);
            copyClip(line, sizeof line, buf, (size_t)(subChars > 1 ? subChars : 1));
            text(1, ROW_X + 28, y + (compactRow ? 13 : 16), DIM, PANEL, line);
            y += rowHt;
        }
    }
    const HudBtnSpec mb[2] = {{on ? "STOP" : "START", BTN_PRIMARY}, {"RESET", BTN_NORMAL}};
    drawHudRow(pmBtnY(), HUD_BTN_H, 2, mb);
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
    const int spamRows = visibleRows() < 5 ? visibleRows() : 5;
    for (int row = 0; row < spamRows; row++) {
        const blespam::Mode m = (blespam::Mode)(row + 1);
        const bool active = on && cur == m;
        char num[4];
        snprintf(num, sizeof num, "%d", row + 1);
        drawAuxRow(row, num, active ? GREEN : HEAD, kTitles[row], active ? GREEN : FG, kSubs[row], DIM,
                   active ? "ON" : nullptr, GREEN, false);
    }
    const HudBtnSpec sb[2] = {{"STOP", on ? BTN_PRIMARY : BTN_DIM}, {"RANDOM", BTN_NORMAL}};
    drawHudRow(spamBtnY(), spamBtnH(), 2, sb);
    char buf[32];
    snprintf(buf, sizeof buf, "%s %lu", on ? blespam::modeName(cur) : "OFF",
             (unsigned long)blespam::packets());
    auxRightText(buf);
}

void drawBlePhantom(const UiView& v) {
    (void)v;
    const bool on = blephantom::isRunning();
    const bool conn = blephantom::isConnected();
    const bool run = blephantom::scriptRunning();
    const uint16_t stateCol = run ? GREEN : (conn ? BLUE : (on ? AMBER : DIM));
    char right[16];
    snprintf(right, sizeof right, "%s", blephantom::stateLabel());
    drawAuxRow(0, "B", on ? GREEN : HEAD, "BLE PHANTOM", on ? FG : DIM,
               "Ghost ESP BadBLE HID keyboard", DIM, right, stateCol);
    drawAuxRow(1, "S", HEAD, blephantom::scriptLabel(), FG,
               "SD: /blephantom.txt or /badble/*.txt", DIM, nullptr, DIM);
    const char* pairTitle = conn ? "HOST CONNECTED" : (on ? "PAIR AS BLE KEYBOARD" : "START TO ADVERTISE");
    const char* pairSub = conn ? "Script runs after the host subscribes"
                               : "Just Works pairing. Name: BLE PHANTOM";
    drawAuxRow(2, "P", BLUE, pairTitle, conn ? GREEN : FG, pairSub, DIM, nullptr, DIM);
    char keys[16];
    snprintf(keys, sizeof keys, "%lu", (unsigned long)blephantom::keysSent());
    drawAuxRow(3, "K", HEAD, "KEYS SENT", FG, "Credit: Ghost ESP BadBLE", DIM, keys, FG);
    const HudBtnSpec bb[2] = {{on ? "STOP" : "START", BTN_PRIMARY},
                              {"RUN", (conn && !run) ? BTN_NORMAL : BTN_DIM}};
    drawHudRow(blephBtnY(), HUD_BTN_H, 2, bb);
    auxRightText(on ? (run ? "RUN" : (conn ? "LINK" : "ADV")) : "OFF");
}

// Peak value at a waterfall column, cropped to the selected zoom span. Like
// ESP-WebSDR paintRows, one pixel keeps the maximum of the bins it covers.
int sdrZoomedVal(const int8_t* row, int px, int sw, int start, int vis) {
    const int p0 = px * vis;
    const int p1 = (px + 1) * vis;
    int lo = start + p0 / sw;
    int hi = start + (p1 + sw - 1) / sw;
    if (hi <= lo) hi = lo + 1;
    const int end = start + vis;
    if (lo < start) lo = start;
    if (hi > end) hi = end;
    if (lo >= end) lo = end - 1;
    if (hi <= lo) hi = lo + 1;
    int m = 0;
    for (int i = lo; i < hi; i++) {
        const int v = row[i];
        if (v > m) m = v;
    }
    if (m < 0) m = 0;
    if (m > 120) m = 120;
    return m;
}

// Smooth trace value at a column: linearly interpolate the visible FFT bins.
int sdrTraceVal(const int8_t* row, int px, int sw, int start, int vis) {
    const int pos = start * sw + px * vis;
    int idx = pos / sw;
    const int frac = pos - idx * sw;
    int v0 = row[idx];
    if (frac > 0 && idx + 1 < SDR_COLS) {
        const int v1 = row[idx + 1];
        v0 += (v1 - v0) * frac / sw;
    }
    if (v0 < 0) v0 = 0;
    if (v0 > 120) v0 = 120;
    return v0;
}

// Fixed bin code -> dB (0.5 dB per code, -35 dB offset).
float sdrCodeDb(int code) { return 35.0f + (float)code * 0.5f; }

// Map a bin code to the 0..255 website palette index using the current
// display floor and range.
int sdrPaletteIndex(int code) {
    float range = g_sdrRangeDb;
    if (range < 1.0f) range = 1.0f;
    float q = (sdrCodeDb(code) - g_sdrFloorDb) * 255.0f / range;
    if (q < 0.0f) q = 0.0f;
    if (q > 255.0f) q = 255.0f;
    return (int)(q + 0.5f);
}

// Spectrum trace y for a bin code inside [innerY, innerY + innerH].
int sdrTraceY(int code, int innerY, int innerH) {
    float range = g_sdrRangeDb;
    if (range < 1.0f) range = 1.0f;
    float t = (sdrCodeDb(code) - g_sdrFloorDb) / range;
    if (t < 0.0f) t = 0.0f;
    if (t > 1.0f) t = 1.0f;
    return innerY + innerH - (int)(t * (float)innerH + 0.5f);
}

// 1-2-5 frequency tick step from the ESP-WebSDR axis.
void sdrTickStep(int spanMhz, int width, float& step, float& minor) {
    const float span = (float)spanMhz;
    const float budget = (float)width / 110.0f;
    const float raw = span / (budget > 2.0f ? budget : 2.0f);
    const float p = powf(10.0f, floorf(log10f(raw)));
    const float m = raw / p;
    step = (m < 1.5f ? 1.0f : m < 3.5f ? 2.0f : m < 7.5f ? 5.0f : 10.0f) * p;
    const float ratio = step / p;
    minor = step / ((ratio > 1.5f && ratio < 2.5f) ? 4.0f : 5.0f);
}

inline uint16_t sdrSwap16(uint16_t c) { return (uint16_t)((c >> 8) | (c << 8)); }

void drawSdrDecoder(const UiView& v) {
    const int x = sdrSpecX();
    const int w = sdrSpecW();
    const int y = sdrDecY();
    const int h = sdrDecH();
    const uint16_t kBg = rgb565(17, 25, 30);     // #11191e
    const uint16_t kBorder = rgb565(57, 67, 72);
    const uint16_t kText = rgb565(192, 201, 205);
    const uint16_t kGreen = rgb565(55, 201, 100);
    const uint16_t kAmber = rgb565(224, 160, 64);
    const uint16_t kCyan = rgb565(103, 215, 235);
    const int maxLines = (h - 14) / 11;
    if (!g_decValid || g_decMaxLines != maxLines) {
        drawBezelPanel(x, y, w, h, 9, 9, kBg, kBorder);
        for (int i = 0; i < DEC_LINES; i++) {
            g_decLines[i][0] = '\0';
            g_decLineCols[i] = 0;
        }
        g_decMaxLines = maxLines;
        g_decValid = true;
    }

    int n = 0;
    auto addLine = [&](const char* s, uint16_t col) {
        if (n >= maxLines || n >= DEC_LINES) return;
        strncpy(g_decNew[n], s, DEC_COLS - 1);
        g_decNew[n][DEC_COLS - 1] = '\0';
        g_decNewCols[n] = col;
        n++;
    };
    char buf[DEC_COLS];
    const int cols = (w - 16) / 6;
    const sdr::BandInfo band = sdr::bandInfo((uint32_t)v.sdrFreqMhz);
    snprintf(buf, sizeof buf, "BAND  %s", band.name);
    addLine(buf, kText);
    snprintf(buf, sizeof buf, "PROFILE  %s", decoder::profileLabel(v.sdrProfile));
    addLine(buf, kText);
    if (v.sdrBitRateX10 > 0) {
        snprintf(buf, sizeof buf, "BIT RATE  %u.%u kbps   PKTS %lu",
                 (unsigned)(v.sdrBitRateX10 / 10), (unsigned)(v.sdrBitRateX10 % 10),
                 (unsigned long)v.sdrPkts);
    } else {
        snprintf(buf, sizeof buf, "BIT RATE  --   PKTS %lu", (unsigned long)v.sdrPkts);
    }
    addLine(buf, kText);
    if (v.sdrCaptureFail) {
        addLine("CAPTURE FAILED", kAmber);
    } else if (v.sdrLocked) {
        snprintf(buf, sizeof buf, "SYNC  LOCKED  %u B", (unsigned)v.sdrCollect);
        addLine(buf, kGreen);
    } else {
        addLine(decoder::profileHighRate(v.sdrProfile) ? "SYNC SEARCH 0xAA / BLE AA"
                                                       : "SYNC SEARCH 0xAA 0xAA",
                kAmber);
    }
    {
        int p = 0;
        // Narrow portrait panel: short prefix leaves room for all 32 bits.
        const char* prefix = "B ";
        while (prefix[p] != '\0' && p < DEC_COLS - 1) {
            buf[p] = prefix[p];
            p++;
        }
        for (int bit = 31; bit >= 0 && p < DEC_COLS - 1; bit--) {
            buf[p++] = ((v.sdrBits >> bit) & 1u) ? '1' : '0';
        }
        buf[p] = '\0';
        addLine(buf, kGreen);
    }
    addLine("", kText);

    if (v.sdrPktCount == 0) {
        addLine("NO PACKETS YET", kText);
        const bool highRate = decoder::profileHighRate(v.sdrProfile);
        addLine(highRate ? "LOOK FOR BLE AA / 0xAA" : "NARROWBAND OOK / SLOW FSK", kText);
        addLine(highRate ? "NAMES NEED A SCAN RESPONSE" : "LOOK FOR SYNC 0xAA 0xAA", kText);
    } else {
        for (int pi = 0; pi < v.sdrPktCount && pi < 2; pi++) {
            const uint8_t total = v.sdrPktLen[pi];
            const int shown = total > 32 ? 32 : total;
            const unsigned long num = (unsigned long)(v.sdrPkts - (uint32_t)pi);
            snprintf(buf, sizeof buf, "#%lu  %u bytes%s", num, (unsigned)total,
                     total > shown ? " (first 32)" : "");
            addLine(buf, kAmber);
            if (v.sdrPktInfo[pi][0] != '\0') addLine(v.sdrPktInfo[pi], kGreen);
            // Hex bytes, wrapped to the screen width.
            char line[DEC_COLS];
            int len = 0;
            line[0] = '\0';
            for (int j = 0; j < shown; j++) {
                char hx[4];
                snprintf(hx, sizeof hx, "%02X", (unsigned)v.sdrPktData[pi][j]);
                const int need = (len > 0 ? 1 : 0) + 2;
                if (len + need > cols - 1 && len > 0) {
                    addLine(line, kText);
                    len = 0;
                    line[0] = '\0';
                }
                if (len > 0 && len < DEC_COLS - 1) line[len++] = ' ';
                if (len < DEC_COLS - 1) line[len++] = hx[0];
                if (len < DEC_COLS - 1) line[len++] = hx[1];
                line[len] = '\0';
            }
            if (total > shown) {
                if (len + 3 > cols - 1 && len > 0) {
                    addLine(line, kText);
                    len = 0;
                    line[0] = '\0';
                }
                if (len > 0 && len < DEC_COLS - 1) line[len++] = ' ';
                if (len < DEC_COLS - 1) line[len++] = '.';
                if (len < DEC_COLS - 1) line[len++] = '.';
                line[len] = '\0';
            }
            if (len > 0) addLine(line, kText);
            // ASCII view, wrapped.
            len = 0;
            line[0] = '\0';
            for (int j = 0; j < shown; j++) {
                const uint8_t b = v.sdrPktData[pi][j];
                if (len >= cols - 1) {
                    addLine(line, kCyan);
                    len = 0;
                    line[0] = '\0';
                }
                line[len++] = (b >= 32 && b <= 126) ? (char)b : '.';
                line[len] = '\0';
            }
            if (len > 0) addLine(line, kCyan);
        }
    }

    for (int i = 0; i < DEC_LINES; i++) {
        const char* const nv = (i < n) ? g_decNew[i] : "";
        const uint16_t nc = (i < n) ? g_decNewCols[i] : kText;
        const bool changed =
            strcmp(nv, g_decLines[i]) != 0 || (nv[0] != '\0' && nc != g_decLineCols[i]);
        if (!changed) continue;
        const int ly = y + 8 + i * 11;
        if (ly + 8 <= y + h - 4) {
            tft.fillRect(x + 8, ly, w - 16, 10, kBg);
            if (nv[0] != '\0') text(1, x + 8, ly + 1, nc, kBg, nv);
        }
        strncpy(g_decLines[i], nv, DEC_COLS - 1);
        g_decLines[i][DEC_COLS - 1] = '\0';
        g_decLineCols[i] = nc;
    }
}

void drawSdrDevices(const UiView& v) {
    // Same full-screen border as the watch face. Text starts below the large
    // top corner curve so it never sits on the border. Rows are spaced 28 px:
    // title, detail, then a clear separator.
    const int x0 = 22;
    const int x1 = screenW() - 22;
    const int top = 64;
    int rows = (footY() - 4 - top) / 28;
    if (rows < 1) rows = 1;
    if (rows > visibleRows()) rows = visibleRows();
    uint32_t h = HASH_SEED;
    hashU32(h, (uint32_t)v.sdrDevCount);
    hashU32(h, (uint32_t)v.toolTop);
    for (int i = 0; i < v.sdrDevCount && i < SDR_MAX_DEVICES; i++) {
        hashStr(h, v.sdrDevInfo[i]);
        hashBytes(h, v.sdrDevAddr[i], 6);
        hashU32(h, v.sdrDevHits[i]);
        hashU32(h, ((uint32_t)v.sdrDevMhz[i] << 8) | v.sdrDevProfile[i]);
    }
    if (g_sdrDevShown && h == g_sdrDevHash) return;
    g_sdrDevShown = true;
    g_sdrDevHash = h;

    tft.fillRect(0, 0, screenW(), screenH(), BG);
    drawBezelPanel(1, 1, screenW() - 2, screenH() - 2, 74, 74, PANEL, EDGE);
    // The full repaint erased the footer: force it to draw again this frame.
    for (int i = 0; i < FOOT_MAX; i++) g_prev.foot[i] = FooterButton();
    char buf[64];
    text(2, x0, 28, FG, PANEL, "ESP-SDR DEVICES");
    snprintf(buf, sizeof buf, "%u FOUND", (unsigned)v.sdrDevCount);
    textRight(1, x1, 32, GREEN, PANEL, buf);
    text(1, x0, 44, DIM, PANEL, "BLE adverts, names, Remote ID");
    int maxTop = v.sdrDevCount > rows ? v.sdrDevCount - rows : 0;
    int first = v.toolTop;
    if (first > maxTop) first = maxTop;
    if (first < 0) first = 0;
    if (v.sdrDevCount == 0) {
        text(1, x0, top + 8, DIM, PANEL, "NO BLE DEVICES YET");
        text(1, x0, top + 26, DIM, PANEL, "USE FSK 2M/4M ON BLE 37/38/39");
        text(1, x0, top + 44, DIM, PANEL, "NAMES NEED A SCAN RESPONSE");
        return;
    }
    int y = top;
    for (int r = 0; r < rows; r++) {
        const int idx = first + r;
        if (idx >= v.sdrDevCount || idx >= SDR_MAX_DEVICES) break;
        char title[24];
        copyClip(title, sizeof title, v.sdrDevInfo[idx], sizeof title - 1);
        if (title[0] == '\0') snprintf(title, sizeof title, "BLE DEVICE");
        text(1, x0, y, FG, PANEL, title);
        snprintf(buf, sizeof buf, "x%u", (unsigned)v.sdrDevHits[idx]);
        textRight(1, x1, y, AMBER, PANEL, buf);
        const uint8_t* const a = v.sdrDevAddr[idx];
        snprintf(buf, sizeof buf, "%02X:%02X:%02X:%02X:%02X:%02X", a[0], a[1], a[2],
                 a[3], a[4], a[5]);
        char detail[64];
        snprintf(detail, sizeof detail, "%s %uM %s", buf,
                 (unsigned)v.sdrDevMhz[idx], decoder::profileShort(v.sdrDevProfile[idx]));
        text(1, x0, y + 11, DIM, PANEL, detail);
        const bool hasNext = (r + 1 < rows) && (idx + 1 < v.sdrDevCount) &&
                             (idx + 1 < SDR_MAX_DEVICES);
        if (hasNext) tft.fillRect(x0, y + 24, x1 - x0, 1, EDGE);
        y += 28;
    }
}

// Mask the SDR corners to the watch-face border shape and redraw the bottom
// arc, so the wide waterfall stays inside the rounded frame.
void maskSdrCorners() {
    const int x = 1, y = 1, w = screenW() - 2, h = screenH() - 2, r = 74;
    for (int dy = 0; dy < r; dy++) {
        const int v = dy + 1;
        const int dx = r - (int)floorf(sqrtf((float)(r * r - v * v)));
        const int row = y + h - r + dy;
        if (dx > 0) {
            tft.fillRect(x, row, dx, 1, BG);
            tft.fillRect(x + w - dx, row, dx, 1, BG);
        }
    }
    for (int a = 0; a <= 90; a++) {
        const float rad = (float)a * 0.017453293f;
        const float cs = cosf(rad);
        const float sn = sinf(rad);
        const int bx = x + r - (int)lroundf(cs * r);
        const int by = y + h - 1 - r + (int)lroundf(sn * r);
        tft.fillRect(bx, by, 1, 1, EDGE);
        tft.fillRect(x + w - 1 - (bx - x), by, 1, 1, EDGE);
    }
}

void drawSdr(const UiView& v) {
    int mhz = v.sdrFreqMhz;
    if (mhz < SDR_FREQ_MIN) mhz = SDR_FREQ_MIN;
    if (mhz > SDR_FREQ_MAX) mhz = SDR_FREQ_MAX;
    int zoom = v.sdrZoom;
    if (zoom < 0 || zoom >= SDR_ZOOM_COUNT) zoom = 0;
    const int span = sdrSpanMhz(zoom);
    const int vis = SDR_COLS >> zoom;
    const int start = (SDR_COLS - vis) / 2;
    const int sx = sdrSpecX();
    const int sw = sdrSpecW();
    const int iy = sdrInfoY();

    const uint8_t soundLvl = g_soundPct;
    const bool chromeDirty = !g_sdrChromeValid ||
                             g_sdrChrome.freq != (uint16_t)mhz ||
                             g_sdrChrome.zoom != (uint8_t)zoom ||
                             g_sdrChrome.decoder != (bool)v.sdrDecoder ||
                             g_sdrChrome.demod != (uint8_t)v.sdrProfile ||
                             g_sdrChrome.hold != (bool)v.sdrHold ||
                             g_sdrChrome.listen != (bool)v.sdrListen ||
                             g_sdrChrome.audioBad != (bool)v.sdrAudioBad ||
                             g_sdrChrome.batt != (int8_t)v.batteryPct ||
                             g_sdrChrome.soundLvl != soundLvl;
    const char* const bandShort = sdr::bandInfo((uint32_t)mhz).shortName;
    char buf[40];
    if (chromeDirty) {
        // Top row: frequency left, battery icon + percent right, fitted in the
        // large watch-face top corner curve. LIVE/HOLD/AUDIO sits on a small
        // second line.
        const int hx0 = PANEL_X + 32;
        const int rEdge = PANEL_X + panelW() - 30;
        tft.fillRect(hx0, iy - 1, rEdge - hx0 + 1, 19, PANEL);
        tft.fillRect(hx0, iy + 20, rEdge - hx0 + 1, 10, PANEL);
        snprintf(buf, sizeof buf, "%u MHz", (unsigned)mhz);
        text(2, hx0, iy, FG, PANEL, buf);
        const int bpct = v.batteryPct;
        const uint16_t battCol = bpct < 0 ? DIM : (bpct > 30 ? GREEN : (bpct > 15 ? AMBER : RED));
        char pctText[8];
        if (bpct < 0) snprintf(pctText, sizeof pctText, "--");
        else snprintf(pctText, sizeof pctText, "%d%%", bpct);
        const int iconW = 24, iconH = 13;
        const int iconX = rEdge - 34 - 4 - iconW;
        const int iconY = iy + 1;
        textRight(1, rEdge, iy + 4, battCol, PANEL, pctText);
        tft.drawRoundRect(iconX, iconY, iconW, iconH, 2, battCol);
        tft.fillRect(iconX + iconW, iconY + 4, 2, iconH - 8, battCol);
        if (bpct >= 0) {
            const int fillW = (iconW - 4) * bpct / 100;
            if (fillW > 0) tft.fillRect(iconX + 2, iconY + 2, fillW, iconH - 4, battCol);
        }
        if (v.sdrListen && v.sdrAudioBad) {
            text(1, hx0, iy + 20, RED, PANEL, "NO I2S");
        } else if (v.sdrListen && soundLvl == 0) {
            text(1, hx0, iy + 20, AMBER, PANEL, "SOUND OFF");
        } else if (v.sdrDecoder) {
            if (v.sdrListen) {
                snprintf(buf, sizeof buf, "AUDIO %s %s", decoder::profileShort(v.sdrProfile), bandShort);
                text(1, hx0, iy + 20, GREEN, PANEL, buf);
            } else {
                snprintf(buf, sizeof buf, "%s DECODER %s %s", v.sdrHold ? "HOLD" : "LIVE",
                         decoder::profileShort(v.sdrProfile), bandShort);
                text(1, hx0, iy + 20, v.sdrHold ? AMBER : GREEN, PANEL, buf);
            }
        } else if (v.sdrListen) {
            snprintf(buf, sizeof buf, "AUDIO %dM%s", span, v.sdrHold ? " H" : "");
            text(1, hx0, iy + 20, GREEN, PANEL, buf);
        } else {
            snprintf(buf, sizeof buf, "%s  %dMHz", v.sdrHold ? "HOLD" : "LIVE", span);
            text(1, hx0, iy + 20, v.sdrHold ? AMBER : GREEN, PANEL, buf);
        }
        // One bottom row only: footer buttons. PWR toggles HOLD.
    }

    // ESP-WebSDR (espargos.net/espsdr/app) colours.
    const uint16_t kSpecBg = rgb565(24, 33, 38);      // #182126
    const uint16_t kWaterBg = rgb565(17, 25, 30);     // #11191e
    const uint16_t kGridH = rgb565(52, 64, 71);       // #344047
    const uint16_t kGridMinor = rgb565(32, 42, 47);   // #202a2f
    const uint16_t kGridMajor = rgb565(51, 66, 74);   // #33424a
    const uint16_t kTraceCol = rgb565(55, 201, 100);  // #37c964
    const uint16_t kAxisText = rgb565(192, 201, 205); // #c0c9cd
    const uint16_t kTickMinor = rgb565(91, 104, 110); // #5b686e
    const uint16_t kTickMajor = rgb565(161, 173, 178); // #a1adb2
    const uint16_t kMarker = rgb565(224, 160, 64);    // #e0a040
    const uint16_t kBorder = rgb565(57, 67, 72);
    // Green trace fill: #37c96445 at the top to #37c96403 at the bottom,
    // pre-blended over #182126 in four bands.
    const uint16_t kFill[4] = {rgb565(31, 73, 53), rgb565(29, 62, 49),
                               rgb565(27, 51, 45), rgb565(25, 40, 41)};

    const int sy = sdrSpecY();
    const int sh = sdrSpecH();
    const int wy = sdrWaterY();
    const int wh = sdrWaterH();
    const int wx = sdrWaterX();
    const int ww = sdrWaterW();
    const float f0 = (float)mhz - (float)span / 2.0f;
    const float f1 = (float)mhz + (float)span / 2.0f;
    float tickStep = 1.0f, tickMinor = 0.2f;
    sdrTickStep(span, sw, tickStep, tickMinor);
    const int tick0 = (int)ceilf(f0 / tickMinor);
    const int tick1 = (int)floorf(f1 / tickMinor + 0.0001f);

    // --- Frequency axis between spectrum and waterfall (static per state) ---
    const int ay = sy + sh + 1;
    const int ah = wy - ay;
    if (!v.sdrDecoder && chromeDirty) {
        tft.fillRect(sx, ay, sw, ah, kSpecBg);
        const int dec = tickStep < 0.25f ? 2 : (tickStep < 1.0f ? 1 : 0);
        for (int i = tick0; i <= tick1; i++) {
            const float f = (float)i * tickMinor;
            const float q = f / tickStep;
            const bool major = fabsf(q - roundf(q)) < 0.01f;
            const int x = sx + (int)((f - f0) / (float)span * (float)sw + 0.5f);
            if (x < sx || x >= sx + sw) continue;
            if (major) {
                tft.fillRect(x, ay, 1, 5, kTickMajor);
                if (dec == 0) snprintf(buf, sizeof buf, "%d", (int)roundf(f));
                else snprintf(buf, sizeof buf, "%.*f", dec, f);
                int tx = x - (int)strlen(buf) * 3;
                if (tx < sx + 1) tx = sx + 1;
                if (tx + (int)strlen(buf) * 6 > sx + sw) tx = sx + sw - (int)strlen(buf) * 6;
                text(1, tx, ay + 5, kAxisText, kSpecBg, buf);
            } else {
                tft.fillRect(x, ay, 1, 2, kTickMinor);
            }
        }
        // Orange tuned-frequency marker.
        tft.fillRect(sx + sw / 2 - 2, ay, 5, 1, kMarker);
        tft.fillRect(sx + sw / 2, ay, 1, 4, kMarker);
    }
    if (chromeDirty) {
        g_sdrChrome.freq = (uint16_t)mhz;
        g_sdrChrome.zoom = (uint8_t)zoom;
        g_sdrChrome.soundLvl = soundLvl;
        g_sdrChrome.decoder = v.sdrDecoder;
        g_sdrChrome.demod = v.sdrProfile;
        g_sdrChrome.hold = v.sdrHold;
        g_sdrChrome.listen = v.sdrListen;
        g_sdrChrome.audioBad = v.sdrAudioBad;
        g_sdrChrome.batt = (int8_t)v.batteryPct;
        g_sdrChromeValid = true;
    }
    if (v.sdrDecoder) {
        drawSdrDecoder(v);
        return;
    }

    // --- Spectrum plot: build the chart in horizontal strips in the shared
    // small strip buffer, then push each strip without clearing the chart ---
    const bool haveTrace = g_sdrHasBins && g_sdrBins != nullptr;
    bool specPushed = false;
    if (g_sdrSpecGen != g_sdrRowGen && g_sdrStrip != nullptr) {
        uint16_t* const b = g_sdrStrip;
        const uint16_t bgS = sdrSwap16(kSpecBg);
        const uint16_t gridHS = sdrSwap16(kGridH);
        const uint16_t gridMinS = sdrSwap16(kGridMinor);
        const uint16_t gridMajS = sdrSwap16(kGridMajor);
        const uint16_t traceS = sdrSwap16(kTraceCol);
        uint16_t fillS[4];
        for (int k = 0; k < 4; k++) fillS[k] = sdrSwap16(kFill[k]);
        static uint8_t sdrTrace[320];
        static uint8_t sdrLo[320];
        static uint8_t sdrHi[320];
        static uint8_t sdrGridV[320];
        for (int px = 0; px < sw; px++) sdrGridV[px] = 0;
        for (int i = tick0; i <= tick1; i++) {
            const float f = (float)i * tickMinor;
            const float q = f / tickStep;
            const bool major = fabsf(q - roundf(q)) < 0.01f;
            const int x = sx + (int)((f - f0) / (float)span * (float)sw + 0.5f);
            if (x > sx && x < sx + sw - 1) sdrGridV[x - sx] = major ? 2u : 1u;
        }
        const int innerH = sh - 2;
        if (haveTrace) {
            for (int px = 0; px < sw; px++) {
                const int val = sdrTraceVal(g_sdrBins, px, sw, start, vis);
                const int y = sdrTraceY(val, 1, innerH);
                sdrTrace[px] = (uint8_t)y;
                if (px == 0) {
                    sdrLo[px] = (uint8_t)y;
                    sdrHi[px] = (uint8_t)y;
                } else {
                    const int p = sdrTrace[px - 1];
                    sdrLo[px] = (uint8_t)(p < y ? p : y);
                    sdrHi[px] = (uint8_t)(p > y ? p : y);
                }
            }
        }
        const int stripRows = 16;
        for (int top = 0; top < sh; top += stripRows) {
            int rows = sh - top;
            if (rows > stripRows) rows = stripRows;
            for (int r = 0; r < rows; r++) {
                const int gy = top + r;
                bool hgrid = false;
                for (int i = 0; i <= 4; i++) {
                    if (gy == i * (sh - 1) / 4) hgrid = true;
                }
                int band = -1;
                for (int k = 0; k < 4; k++) {
                    if (gy >= 1 + k * innerH / 4 && gy < 1 + (k + 1) * innerH / 4) band = k;
                }
                for (int px = 0; px < sw; px++) {
                    uint16_t c = bgS;
                    if (haveTrace && band >= 0 && gy >= sdrTrace[px] && gy >= 1 && gy < sh - 1) {
                        c = fillS[band > 3 ? 3 : band];
                    }
                    if (hgrid) c = gridHS;
                    if (sdrGridV[px] != 0 && gy >= 1 && gy <= sh - 2) {
                        c = sdrGridV[px] == 2 ? gridMajS : gridMinS;
                    }
                    if (haveTrace && gy >= sdrLo[px] && gy <= sdrHi[px]) c = traceS;
                    b[r * sw + px] = c;
                }
            }
            tft.pushImage(sx, sy + top, sw, rows, b);
        }
        g_sdrSpecGen = g_sdrRowGen;
        g_sdrSpecErrShown = false;
        specPushed = true;
    }
    if (chromeDirty || specPushed) tft.drawRoundRect(sx, sy, sw, sh, 9, kBorder);
    if (!haveTrace && g_sdrError && !g_sdrSpecErrShown) {
        text(1, sx + 8, sy + sh / 2 - 4, DIM, kSpecBg, "capture failed");
        g_sdrSpecErrShown = true;
    }

    // --- Waterfall (newest row at the top, peak-pooled like paintRows) ---
    if (!g_sdrWaterCleared) {
        tft.fillRect(wx, wy, ww, wh, kWaterBg);
        g_sdrWaterCleared = true;
        g_sdrWaterGen = 0xFFFFFFFFu;
        g_sdrWaterErrShown = false;
    }
    const int rowPx = g_portrait ? 2 : 1;
    int maxRows = wh / rowPx;
    if (maxRows > SDR_ROWS) maxRows = SDR_ROWS;
    const int nrows = g_sdrHistCount < maxRows ? g_sdrHistCount : maxRows;
    bool waterPushed = false;
    if (!g_sdrError && g_sdrWaterErrShown) {
        tft.fillRect(wx + 4, wy + 4, 72, 8, kWaterBg);
        g_sdrWaterErrShown = false;
    }
    if (g_sdrWaterGen != g_sdrRowGen && nrows > 0 && g_sdrHist != nullptr &&
        g_sdrStrip != nullptr) {
        const int stripRows = g_portrait ? 8 : 16;
        for (int r0 = 0; r0 < nrows; r0 += stripRows) {
            int nr = nrows - r0;
            if (nr > stripRows) nr = stripRows;
            const int stripH = nr * rowPx;
            for (int rr = 0; rr < nr; rr++) {
                const int8_t* row = g_sdrHist + (size_t)(r0 + rr) * SDR_COLS;
                for (int px = 0; px < ww; px++) {
                    const int val = sdrZoomedVal(row, px, ww, start, vis);
                    uint16_t col = g_sdrLut[sdrPaletteIndex(val)];
                    // pushImage writes raw uint16 bytes; store big-endian for ST7789.
                    col = (uint16_t)((col >> 8) | (col << 8));
                    for (int dy = 0; dy < rowPx; dy++) {
                        g_sdrStrip[(rr * rowPx + dy) * ww + px] = col;
                    }
                }
            }
            tft.pushImage(wx, wy + r0 * rowPx, ww, stripH, g_sdrStrip);
        }
        g_sdrWaterGen = g_sdrRowGen;
        waterPushed = true;
    }
    maskSdrCorners();
    if (g_sdrError && !g_sdrWaterErrShown) {
        text(1, wx + 4, wy + 4, RED, kWaterBg, "NO CAPTURE");
        g_sdrWaterErrShown = true;
    }
}

void renderSdr(const UiView& v) {
    int mhz = v.sdrFreqMhz;
    if (mhz < SDR_FREQ_MIN) mhz = SDR_FREQ_MIN;
    if (mhz > SDR_FREQ_MAX) mhz = SDR_FREQ_MAX;
    if (v.sdrDevList != g_sdrDevListShown) {
        g_sdrDevListShown = v.sdrDevList;
        g_sdrChromeValid = false;
        g_decValid = false;
        g_sdrDevHash = 0;
        g_sdrDevShown = false;
    }
    if (v.sdrDevList) {
        drawSdrDevices(v);
        return;
    }
    if (v.sdrDecoder) {
        if (!g_sdrLastDecoder) {
            g_sdrLastDecoder = true;
            resetSdrDecoderUi();
        }
        if ((uint32_t)mhz != g_sdrFreq) {
            g_sdrFreq = mhz;
            resetSdrDecoderUi();
        }
        drawSdr(v);
        return;
    }
    if (g_sdrLastDecoder) {
        g_sdrLastDecoder = false;
        resetSdrDecoderUi();
        // Remove the Decoder panel and its text before the Visualizer returns.
        tft.fillRect(sdrSpecX(), sdrSpecY(), sdrSpecW(), sdrDecH(), PANEL);
        g_sdrWaterCleared = false;
        g_sdrChromeValid = false;
    }
    if (!ensureSdrBuffers()) {
        g_sdrError = true;
        drawSdr(v);
        return;
    }
    if ((uint32_t)mhz != g_sdrFreq) {
        resetSdrHistory();
        g_sdrFreq = mhz;
    }
    // Audio and waterfall share the radio: keep one fresh spectrum per update
    // while listen runs so the waterfall does not freeze.
    if (!v.sdrHold || !g_sdrHasBins) {
        int8_t bins[SDR_COLS];
        if (sdr::captureSpectrum((uint32_t)mhz, bins, SDR_COLS)) {
            // Auto-range like the ESP-WebSDR app: floor just below the 20th
            // percentile noise level, top above the strongest bin.
            uint16_t counts[121] = {0};
            int maxCode = 0;
            for (int i = 0; i < SDR_COLS; i++) {
                int v = bins[i];
                if (v < 0) v = 0;
                if (v > 120) v = 120;
                counts[v]++;
                if (v > maxCode) maxCode = v;
            }
            int p20 = 0;
            int seen = 0;
            const int target = SDR_COLS / 5;
            while (p20 < 120 && (seen += counts[p20]) < target) p20++;
            const float p20Db = sdrCodeDb(p20);
            const float maxDb = sdrCodeDb(maxCode);
            float tFloor = p20Db - 10.0f;
            float tRange = maxDb - tFloor + 8.0f;
            if (tRange < 24.0f) tRange = 24.0f;
            if (tRange > 90.0f) tRange = 90.0f;
            if (tFloor < 0.0f) tFloor = 0.0f;
            if (tFloor > 85.0f) tFloor = 85.0f;
            if (!g_sdrScaleInit) {
                g_sdrFloorDb = tFloor;
                g_sdrRangeDb = tRange;
                g_sdrScaleInit = true;
            } else {
                g_sdrFloorDb += (tFloor - g_sdrFloorDb) * 0.2f;
                g_sdrRangeDb += (tRange - g_sdrRangeDb) * 0.2f;
            }
            memmove(g_sdrHist + SDR_COLS, g_sdrHist, (size_t)(SDR_ROWS - 1) * SDR_COLS);
            memcpy(g_sdrHist, bins, SDR_COLS);
            memcpy(g_sdrBins, bins, SDR_COLS);
            if (g_sdrHistCount < SDR_ROWS) g_sdrHistCount++;
            g_sdrHasBins = true;
            g_sdrError = false;
            g_sdrRowGen++;
        } else {
            g_sdrError = true;
        }
    }
    drawSdr(v);
}

void renderAux(const UiView& v) {
    const uint32_t h = auxHash(v);
    if (h == g_prev.auxHash) return;
    if (v.screen == UI_TOOLS || v.screen == UI_GAMES) {
        tft.fillRect(PANEL_X + 2, TOOLS_PANEL_Y + 2, panelW() - 4, toolsPanelH() - 4, PANEL);
    } else {
        tft.fillRect(PANEL_X + 2, LIST_PANEL_Y + 2, panelW() - 4, listPanelH() - 4, PANEL);
    }
    switch (v.screen) {
        case UI_TOOLS: drawTools(v); break;
        case UI_GAMES: drawGames(v); break;
        case UI_CHANNELS: drawChannels(v); break;
        case UI_PROBES: drawProbes(v); break;
        case UI_WPS: drawWps(v); break;
        case UI_SECURITY: drawSecurity(v); break;
        case UI_ALERTS: drawAlerts(v); break;
        case UI_PHANTOM: drawPhantom(v); break;
        case UI_PACKETMON: drawPacketMon(v); break;
        case UI_SPAM: drawSpam(v); break;
        case UI_BLEPHANTOM: drawBlePhantom(v); break;
        case UI_BLEWATCH: drawBleWatch(v); break;
        case UI_HIDDEN: drawHidden(v); break;
        case UI_CLIENTS: drawClients(v); break;
        case UI_OPENAPS: drawOpenAps(v); break;
        case UI_TWINS: drawTwins(v); break;
        case UI_TERMEDIT: drawTermEdit(v); break;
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

/** Fills the scan bar strip between the header and the body from percent [from] to [to]. */
void headerBarFill(int from, int to, uint16_t color) {
    if (to <= from) return;
    const int x0 = PANEL_X;
    const int w = panelW();
    const int y0 = HEAD_Y + HEAD_H + 3;  // rows 35..37, below the header pill
    for (int row = 0; row < 3; row++) {
        int a = x0 + w * from / 100;
        int b = x0 + w * to / 100;
        if (a < x0) a = x0;
        if (b > x0 + w) b = x0 + w;
        if (b > a) tft.fillRect(a, y0 + row, b - a, 1, color);
    }
}

void renderFooter(const UiView& v) {
    const int count = footerCount();
    if (count != g_prev.footCount) {
        if (g_footSdr) {
            tft.fillRect(footSide() - FOOT_GAP, footY() - 1,
                         screenW() - 2 * (footSide() - FOOT_GAP), FOOT_H + 3, PANEL);
        } else {
            tft.fillRect(0, footY() - 1, screenW(), screenH() - (footY() - 1), BG);
        }
        for (int i = 0; i < FOOT_MAX; i++) g_prev.foot[i] = FooterButton();
        g_prev.footCount = count;
    }
    // One text size for all footer buttons on this screen.
    g_footFont = 2;
    for (int slot = 0; slot < count; slot++) {
        const FooterButton b = footerSpec(v, slot);
        const int avail = (slot == g_footRoundSlot) ? FOOT_H - 2 : footW() - 8;
        if (fitFont(b.label, avail) < 2) g_footFont = 1;
    }
    static int prevFootFont = -1;
    if (g_footFont != prevFootFont) {
        prevFootFont = g_footFont;
        for (int i = 0; i < FOOT_MAX; i++) g_prev.foot[i] = FooterButton();
    }
    for (int slot = 0; slot < count; slot++) {
        const FooterButton b = footerSpec(v, slot);
        if (!sameButton(b, g_prev.foot[slot])) {
            drawFooterButton(slot, b);
            g_prev.foot[slot] = b;
        }
    }
}

// PCB trace pattern for the sleep background, matching the site canvas:
// random walks on a grid in blue, round pads at trace ends, and chip pads.
struct PcbPt {
    int16_t x, y;
};
struct PcbTrace {
    PcbPt pts[24];
    uint8_t n;
    float lens[24];
    float total;
};
struct PcbIc {
    int16_t x, y, w, h;
    uint8_t pins;
};
constexpr int PCB_TRACES = 18;
constexpr int PCB_ICS = 4;
PcbTrace g_pcbTraces[PCB_TRACES];
PcbIc g_pcbIcs[PCB_ICS];
int g_pcbTraceCount = -1;
int g_pcbIcCount = 0;

void watchPcbPoint(const PcbTrace& tr, float dist, float& ox, float& oy);
void watchAddDisc(float cx, float cy, float rad, uint8_t r, uint8_t g, uint8_t b, float alpha);
void watchAddGlow(float cx, float cy);

uint32_t pcbNext(uint32_t& s) {
    s += 1831565813u;
    uint32_t e = (s ^ (s >> 15)) * (1u | s);
    e += ((e ^ (e >> 7)) * (61u | e)) ^ e;
    return e ^ (e >> 14);
}

float pcbRnd(uint32_t& s) {
    return (float)(pcbNext(s) >> 8) / 16777216.0f;
}

void watchPlot(int x, int y, uint16_t col) {
    if (x < 0 || x >= 240 || y < 0 || y >= 320) return;
    tft.fillRect(x, y, 1, 1, col);
}

void watchLine(int x0, int y0, int x1, int y1, uint16_t col) {
    const int dx = abs(x1 - x0);
    const int sx = x0 < x1 ? 1 : -1;
    const int dy = -abs(y1 - y0);
    const int sy = y0 < y1 ? 1 : -1;
    int err = dx + dy;
    for (int guard = 0; guard < 512; guard++) {
        watchPlot(x0, y0, col);
        if (x0 == x1 && y0 == y1) break;
        const int e2 = err * 2;
        if (e2 >= dy) {
            err += dy;
            x0 += sx;
        }
        if (e2 <= dx) {
            err += dx;
            y0 += sy;
        }
    }
}

void watchDisc(int cx, int cy, int r, uint16_t col) {
    for (int dy = -r; dy <= r; dy++) {
        const int dx = (int)sqrtf((float)(r * r - dy * dy));
        tft.fillRect(cx - dx, cy + dy, 2 * dx + 1, 1, col);
    }
}

void buildPcbPattern(PcbTrace* traces, int& traceCount, PcbIc* ics, int& icCount) {
    // Chip layout follows the Waveshare ESP32-S3-Touch-AMOLED-2.06 board in
    // the user's photo, in portrait: the large ESP32-S3 chip above centre,
    // the two memory chips side by side below it and the small sensor chip
    // near the bottom.
    static const PcbIc kDefs[PCB_ICS] = {
        {84, 92, 72, 72, 5},   // main ESP32-S3 chip
        {68, 182, 44, 52, 3},  // small memory chip (left)
        {132, 176, 64, 64, 4}, // memory chip (right)
        {100, 252, 32, 24, 2}, // small sensor chip
    };
    icCount = PCB_ICS;
    for (int i = 0; i < PCB_ICS; i++) ics[i] = kDefs[i];
    traceCount = 0;

    // Every trace starts at the outer end of a chip pin (the exact end of the
    // pin stub that drawWatchBg draws), leaves the chip straight outwards and
    // then bends on 45/90 degree corners to a via pad. No trace floats free
    // off a pin. Coordinates are in the 240x320 virtual canvas.
    struct PcbRoute {
        PcbPt pt[8];
        uint8_t n;
    };
    static const PcbRoute kRoutes[] = {
        // Main ESP32-S3 chip, top pins (y = 88).
        {{{96, 88}, {96, 64}, {72, 40}, {48, 40}}, 4},
        {{{108, 88}, {108, 32}}, 2},
        {{{120, 88}, {120, 56}, {140, 36}, {168, 36}}, 4},
        {{{144, 88}, {144, 70}, {182, 32}, {216, 32}}, 4},
        // Main chip, bottom pins (y = 168).
        {{{96, 168}, {96, 172}, {74, 172}}, 3},
        {{{120, 168}, {120, 240}}, 2},
        // Left memory chip, left pins (x = 64).
        {{{64, 195}, {44, 195}, {28, 179}}, 3},
        {{{64, 208}, {44, 208}, {24, 228}, {24, 246}}, 4},
        {{{64, 221}, {48, 221}, {36, 233}, {36, 264}}, 4},
        // Left memory chip, right pins (x = 116) join the centre bus.
        {{{116, 195}, {120, 195}}, 2},
        {{{116, 221}, {120, 221}}, 2},
        // Right memory chip, top pins (y = 172).
        {{{170, 172}, {170, 162}, {166, 158}, {166, 104}, {184, 86}, {214, 86}}, 6},
        {{{183, 172}, {183, 140}, {216, 107}}, 3},
        // Right memory chip, bottom pins (y = 244).
        {{{157, 244}, {157, 260}, {169, 272}, {190, 272}}, 4},
        {{{183, 244}, {183, 260}, {199, 276}, {214, 276}}, 4},
        // Small sensor chip, bottom pins (y = 280).
        {{{110, 280}, {110, 286}, {94, 286}, {76, 268}}, 4},
        {{{121, 280}, {121, 287}, {149, 287}, {163, 287}}, 4},
    };
    for (const PcbRoute& r : kRoutes) {
        if (traceCount >= PCB_TRACES || r.n < 2) continue;
        PcbTrace& tr = traces[traceCount];
        tr.n = r.n;
        tr.total = 0.0f;
        tr.lens[0] = 0.0f;
        for (int p = 0; p < r.n; p++) tr.pts[p] = r.pt[p];
        for (int p = 1; p < tr.n; p++) {
            const float ddx = (float)(tr.pts[p].x - tr.pts[p - 1].x);
            const float ddy = (float)(tr.pts[p].y - tr.pts[p - 1].y);
            tr.total += sqrtf(ddx * ddx + ddy * ddy);
            tr.lens[p] = tr.total;
        }
        traceCount++;
    }
}
// Low-power watch face: always drawn in portrait (240x320 virtual canvas)
// and mapped over the whole 410x502 panel. The background is pure black
// (AMOLED pixels off); only the chip outlines, pin stubs and PCB traces that
// come off the chip pins light up.
void drawWatchBg() {
    // Pure black base: AMOLED black pixels stay off, so the sleep face uses
    // less power. Only the traces, chips and pin stubs light up.
    tft.fillScreen(0x0000);

    if (g_pcbTraceCount < 0) buildPcbPattern(g_pcbTraces, g_pcbTraceCount, g_pcbIcs, g_pcbIcCount);

    const uint16_t icCol = rgb565(18, 48, 82);
    for (int i = 0; i < g_pcbIcCount; i++) {
        const PcbIc& ic = g_pcbIcs[i];
        tft.drawRect(ic.x, ic.y, ic.w, ic.h, icCol);
        const bool wide = ic.w >= ic.h;
        const int span = wide ? ic.w : ic.h;
        for (int p = 1; p <= ic.pins; p++) {
            const int pos = span * p / (ic.pins + 1);
            if (wide) {
                const int px = ic.x + pos;
                tft.fillRect(px, ic.y - 4, 1, 5, icCol);
                tft.fillRect(px, ic.y + ic.h, 1, 5, icCol);
            } else {
                const int py = ic.y + pos;
                tft.fillRect(ic.x - 4, py, 5, 1, icCol);
                tft.fillRect(ic.x + ic.w, py, 5, 1, icCol);
            }
        }
    }

    const uint16_t traceCol = rgb565(26, 84, 150);
    for (int i = 0; i < g_pcbTraceCount; i++) {
        const PcbTrace& tr = g_pcbTraces[i];
        for (int p = 1; p < tr.n; p++) {
            watchLine(tr.pts[p - 1].x, tr.pts[p - 1].y, tr.pts[p].x, tr.pts[p].y, traceCol);
        }
    }
}

// Site pulse animation: blue additive glow heads that travel along the PCB traces.
constexpr int WATCH_PULSE_COUNT = 5;
struct WatchPulse {
    int net;
    float d;
    float speed;
    float wait;
};
WatchPulse g_watchPulses[WATCH_PULSE_COUNT];
uint32_t g_watchPulseRng = 0x5EED1234u;
uint32_t g_watchPulseLastMs = 0;
bool g_watchPulsesReady = false;

float watchPulseRnd() {
    g_watchPulseRng = g_watchPulseRng * 1664525u + 1013904223u;
    return (float)(g_watchPulseRng >> 8) / 16777216.0f;
}

void watchPcbPoint(const PcbTrace& tr, float dist, float& ox, float& oy) {
    if (tr.n < 2 || dist <= 0.0f) {
        ox = (float)tr.pts[0].x;
        oy = (float)tr.pts[0].y;
        return;
    }
    for (int p = 1; p < tr.n; p++) {
        if (dist <= tr.lens[p]) {
            const float seg = tr.lens[p] - tr.lens[p - 1];
            const float t = seg > 0.0f ? (dist - tr.lens[p - 1]) / seg : 0.0f;
            ox = (float)tr.pts[p - 1].x + (float)(tr.pts[p].x - tr.pts[p - 1].x) * t;
            oy = (float)tr.pts[p - 1].y + (float)(tr.pts[p].y - tr.pts[p - 1].y) * t;
            return;
        }
    }
    ox = (float)tr.pts[tr.n - 1].x;
    oy = (float)tr.pts[tr.n - 1].y;
}

void watchAddDisc(float cx, float cy, float rad, uint8_t r, uint8_t g, uint8_t b, float alpha) {
    if (alpha <= 0.0f) return;
    const uint8_t a = (uint8_t)(alpha * 255.0f + 0.5f);
    if (a == 0) return;
    const float rr = rad + 0.2f;
    const int x0 = (int)floorf(cx - rr);
    const int x1 = (int)ceilf(cx + rr);
    const int y0 = (int)floorf(cy - rr);
    const int y1 = (int)ceilf(cy + rr);
    const float rr2 = rr * rr;
    for (int y = y0; y <= y1; y++) {
        for (int x = x0; x <= x1; x++) {
            const float dx = (float)x + 0.5f - cx;
            const float dy = (float)y + 0.5f - cy;
            if (dx * dx + dy * dy <= rr2) watchgfx::addPixel(x, y, r, g, b, a);
        }
    }
}

void watchAddGlow(float cx, float cy) {
    constexpr float R = 8.0f;
    const int x0 = (int)floorf(cx - R);
    const int x1 = (int)ceilf(cx + R);
    const int y0 = (int)floorf(cy - R);
    const int y1 = (int)ceilf(cy + R);
    for (int y = y0; y <= y1; y++) {
        if (y < 0 || y >= 320) continue;
        for (int x = x0; x <= x1; x++) {
            if (x < 0 || x >= 240) continue;
            const float dx = (float)x + 0.5f - cx;
            const float dy = (float)y + 0.5f - cy;
            const float d = sqrtf(dx * dx + dy * dy) / R;
            if (d >= 1.0f) continue;
            float a;
            if (d <= 0.16f) a = 0.95f + (0.80f - 0.95f) * (d / 0.16f);
            else if (d <= 0.42f) a = 0.80f + (0.22f - 0.80f) * ((d - 0.16f) / 0.26f);
            else a = 0.22f * (1.0f - (d - 0.42f) / 0.58f);
            watchgfx::addPixel(x, y, 43, 140, 255, (uint8_t)(a * 255.0f + 0.5f));
        }
    }
}

void drawWatchPulses() {
    if (g_pcbTraceCount <= 0) return;
    if (!g_watchPulsesReady) {
        for (int i = 0; i < WATCH_PULSE_COUNT; i++) {
            g_watchPulses[i].net = (int)(watchPulseRnd() * (float)g_pcbTraceCount);
            if (g_watchPulses[i].net >= g_pcbTraceCount) g_watchPulses[i].net = 0;
            g_watchPulses[i].d = watchPulseRnd() * 133.0f;
            g_watchPulses[i].speed = (34.0f + watchPulseRnd() * 70.0f) * (16.0f / 24.0f);
            g_watchPulses[i].wait = watchPulseRnd() * 3.0f;
        }
        g_watchPulsesReady = true;
        g_watchPulseLastMs = millis();
    }
    const uint32_t now = millis();
    float dt = (float)(now - g_watchPulseLastMs) / 1000.0f;
    g_watchPulseLastMs = now;
    if (dt < 0.0f) dt = 0.0f;
    if (dt > 0.1f) dt = 0.1f;
    for (int i = 0; i < WATCH_PULSE_COUNT; i++) {
        WatchPulse& p = g_watchPulses[i];
        if (p.wait > 0.0f) {
            p.wait -= dt;
            continue;
        }
        PcbTrace& tr = g_pcbTraces[p.net];
        p.d += p.speed * dt;
        if (p.d > tr.total + 20.0f) {
            p.net = (int)(watchPulseRnd() * (float)g_pcbTraceCount);
            if (p.net >= g_pcbTraceCount) p.net = 0;
            p.d = 0.0f;
            p.wait = 0.6f + watchPulseRnd() * 2.4f;
            continue;
        }
        tr = g_pcbTraces[p.net];
        // Shorter trail with fewer glow steps keeps the watch face smooth.
        for (int o = 5; o >= 0; o--) {
            const float c = p.d - (float)o * (5.0f * 16.0f / 24.0f);
            if (c < 0.0f) continue;
            const float u = 1.0f - (float)o / 6.0f;
            const float rad = (1.9f * u + 0.4f) * (16.0f / 24.0f);
            float px, py;
            watchPcbPoint(tr, c, px, py);
            watchAddDisc(px, py, rad, 43, 140, 255, 0.62f * u * u);
        }
        float hx, hy;
        watchPcbPoint(tr, p.d, hx, hy);
        watchAddGlow(hx, hy);
        watchAddDisc(hx, hy, 1.4f, 43, 140, 255, 0.96f);
    }
}

// Glowing analog dial on the bezel frame: ticks sit on the bezel and seconds
// move as a glowing dot along it. No numbers, no inner dial circle.
bool insideBezel(float x, float y, float hw, float hh, float r) {
    const float dx = fabsf(x) - (hw - r);
    const float dy = fabsf(y) - (hh - r);
    const float ox = dx > 0.0f ? dx : 0.0f;
    const float oy = dy > 0.0f ? dy : 0.0f;
    return ox * ox + oy * oy <= r * r;
}

// Distance from the dial center to the green bezel along a clock angle.
float bezelDist(float ang) {
    const float sx = sinf(ang);
    const float sy = -cosf(ang);
    float lo = 0.0f;
    float hi = 200.0f;
    for (int i = 0; i < 12; i++) {
        const float mid = (lo + hi) * 0.5f;
        if (insideBezel(sx * mid, sy * mid, 119.0f, 159.0f, 74.0f)) lo = mid;
        else hi = mid;
    }
    return lo;
}

void watchThickLine(int x0, int y0, int x1, int y1, int halfW, uint16_t col) {
    const float dx = (float)(x1 - x0);
    const float dy = (float)(y1 - y0);
    const float len = sqrtf(dx * dx + dy * dy);
    if (len <= 0.0f) return;
    const float nx = -dy / len;
    const float ny = dx / len;
    for (int o = -halfW; o <= halfW; o++) {
        const int ox = (int)lroundf(nx * (float)o);
        const int oy = (int)lroundf(ny * (float)o);
        watchLine(x0 + ox, y0 + oy, x1 + ox, y1 + oy, col);
    }
}

// Green glow halo along a segment.
void watchGreenGlow(float x0, float y0, float x1, float y1, float glowR, float alpha) {
    const float dx = x1 - x0;
    const float dy = y1 - y0;
    const float len = sqrtf(dx * dx + dy * dy);
    const int steps = (int)(len / glowR) + 1;
    if (steps < 1) return;
    for (int i = 0; i <= steps; i++) {
        const float t = (float)i / (float)steps;
        watchAddDisc(x0 + dx * t, y0 + dy * t, glowR, 60, 230, 120, alpha);
    }
}

// Hour hand: a green arrow. A thin line runs from the feathered tail, through
// the hub, to the bezel, with a sharp arrowhead near the tip.
void watchHourArrow(int cx, int cy, float ang, float len, uint16_t core) {
    const float ux = sinf(ang);
    const float uy = -cosf(ang);
    const float px = cosf(ang);
    const float py = sinf(ang);
    const float tailLen = len * 0.26f;
    const float tx = (float)cx + ux * len;
    const float ty = (float)cy + uy * len;
    const float sx = (float)cx - ux * tailLen;
    const float sy = (float)cy - uy * tailLen;
    const float bx = tx - ux * 12.0f;
    const float by = ty - uy * 12.0f;
    // Glow along the whole arrow, a little stronger at the head.
    watchGreenGlow(sx, sy, bx, by, 3.5f, 0.11f);
    watchGreenGlow(bx, by, tx, ty, 6.0f, 0.14f);
    // Feathered tail behind the hub.
    watchLine((int)lroundf(sx - px * 3.0f), (int)lroundf(sy - py * 3.0f),
              (int)lroundf(sx + px * 3.0f), (int)lroundf(sy + py * 3.0f), core);
    watchLine((int)lroundf(sx + px * 3.0f), (int)lroundf(sy + py * 3.0f),
              (int)lroundf(sx + ux * 5.0f), (int)lroundf(sy + uy * 5.0f), core);
    watchLine((int)lroundf(sx - px * 3.0f), (int)lroundf(sy - py * 3.0f),
              (int)lroundf(sx + ux * 5.0f), (int)lroundf(sy + uy * 5.0f), core);
    // Shaft from the hub to the arrowhead base.
    watchThickLine(cx, cy, (int)lroundf(bx), (int)lroundf(by), 1, core);
    // Sharp arrowhead near the tip.
    watchLine((int)lroundf(tx), (int)lroundf(ty), (int)lroundf(bx + px * 5.0f), (int)lroundf(by + py * 5.0f), core);
    watchLine((int)lroundf(tx), (int)lroundf(ty), (int)lroundf(bx - px * 5.0f), (int)lroundf(by - py * 5.0f), core);
    watchLine((int)lroundf(bx + px * 5.0f), (int)lroundf(by + py * 5.0f),
              (int)lroundf(bx - px * 5.0f), (int)lroundf(by - py * 5.0f), core);
}

// Glowing analog dial on the bezel frame. No numbers, no inner dial circle.
void drawWatchDial(const UiView& v) {
    const int cx = 120;
    const int cy = 160;
    const uint16_t tickMajor = rgb565(60, 230, 120);
    const uint16_t tickMinor = rgb565(18, 96, 56);
    // 60 ticks sit on the green bezel.
    for (int i = 0; i < 60; i++) {
        const float ang = (float)i * 0.104719755f;
        const float s = sinf(ang);
        const float c = cosf(ang);
        const float t = bezelDist(ang);
        if (i % 5 == 0) {
            const int x0 = cx + (int)lroundf(s * (t - 1.0f));
            const int y0 = cy - (int)lroundf(c * (t - 1.0f));
            const int x1 = cx + (int)lroundf(s * (t - 14.0f));
            const int y1 = cy - (int)lroundf(c * (t - 14.0f));
            watchThickLine(x0, y0, x1, y1, i % 15 == 0 ? 1 : 0, tickMajor);
            watchAddDisc((float)cx + s * (t - 7.0f), (float)cy - c * (t - 7.0f), 2.2f, 43, 140,
                         255, 0.5f);
        } else {
            watchLine(cx + (int)lroundf(s * (t - 1.0f)), cy - (int)lroundf(c * (t - 1.0f)),
                      cx + (int)lroundf(s * (t - 6.0f)), cy - (int)lroundf(c * (t - 6.0f)),
                      tickMinor);
        }
    }
    // Hour and minute hands; seconds are a glowing dot on the bezel.
    const float hAng = ((float)(((v.clockH % 12) * 60 + v.clockM) % 720) / 720.0f) * 6.2831853f;
    const float mAng = ((float)((v.clockM * 60 + v.clockS) % 3600) / 3600.0f) * 6.2831853f;
    const float sAng = ((float)(v.clockS % 60) / 60.0f) * 6.2831853f;
    const float hLen = bezelDist(hAng) - 1.0f;  // hour arrow reaches the bezel
    const float mLen = bezelDist(mAng) - 1.0f;  // needle reaches the bezel
    const int mx = cx + (int)lroundf(sinf(mAng) * mLen);
    const int my = cy - (int)lroundf(cosf(mAng) * mLen);
    const uint16_t hourCore = rgb565(90, 255, 130);
    const uint16_t minCore = rgb565(120, 255, 160);
    // Minute hand: thin green needle from the hub to the bezel.
    watchGreenGlow((float)cx, (float)cy, (float)mx, (float)my, 4.0f, 0.12f);
    watchThickLine(cx, cy, mx, my, 1, minCore);
    watchHourArrow(cx, cy, hAng, hLen, hourCore);
    const float sDist = bezelDist(sAng);
    const float sx = (float)cx + sinf(sAng) * sDist;
    const float sy = (float)cy - cosf(sAng) * sDist;
    watchAddDisc(sx, sy, 4.2f, 43, 140, 255, 0.85f);
    watchAddDisc(sx, sy, 2.2f, 140, 200, 255, 0.95f);
    watchAddDisc((float)cx, (float)cy, 7.0f, 60, 230, 120, 0.30f);
    watchAddDisc((float)cx, (float)cy, 4.0f, 60, 230, 120, 0.55f);
    watchDisc(cx, cy, 2, rgb565(170, 255, 190));
}

void drawWatchFace(const UiView& v) {
    const uint16_t bg = 0x0000;
    static uint16_t* bgCache = nullptr;
    static bool bgBuilt = false;
    if (bgCache == nullptr) {
        bgCache = (uint16_t*)heap_caps_malloc(240 * 320 * sizeof(uint16_t),
                                              MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
    }
    if (!bgBuilt) {
        drawWatchBg();
        if (bgCache != nullptr && watchgfx::saveCanvas(bgCache)) bgBuilt = true;
    } else if (bgCache != nullptr) {
        watchgfx::restoreCanvas(bgCache);
    } else {
        drawWatchBg();
    }
    tft.setTextWrap(false);
    tft.setTextPadding(0);
    // 10 mm fillet on the 33.09 mm wide panel is about 124 px radius, which is
    // 73 virtual px on the full-panel mapping; the frame sits just inside it.
    tft.drawRoundRect(1, 1, 238, 318, 74, EDGE);
    const int pct = v.batteryPct;
    // Low battery warning: flashes yellow below 18%, red at 5% or less.
    if (pct >= 0 && pct < 18) {
        const bool blinkOn = ((millis() / 500UL) & 1UL) == 0;
        if (blinkOn) {
            char warn[24];
            snprintf(warn, sizeof warn, "LOW BATTERY %d%%", pct);
            textCenter(2, 120, 34, pct <= 5 ? RED : 0xFFE0, bg, warn);
        }
    }
    char buf[24];
    if (g_sleepFace == 1) {
        drawWatchDial(v);
    } else {
        snprintf(buf, sizeof buf, "%02d:%02d", v.clockH, v.clockM);
        textCenter(8, 120, 140, FG, bg, buf);
    }
    // Small battery label at the bottom, no border.
    const uint16_t battCol = pct < 0 ? DIM : (pct <= 5 ? RED : (pct < 18 ? 0xFFE0 : FG));
    if (pct >= 0) snprintf(buf, sizeof buf, "BATTERY %d%%", pct);
    else snprintf(buf, sizeof buf, "USB POWER");
    textCenter(1, 120, 284, battCol, bg, buf);
}

// --- GHOAZE: custom cyber mini maze game. Eat green data bits, dodge three
// security bots. One bot is a slow signal scanner: it stops to scan, and if
// the player is close, it spots the player and chases at full speed.
// A large EMP burst scrambles the bots for 6 s and lets the player eat them.
// Swipe or tap a direction to steer.
constexpr int MZ_W = 13;
constexpr int MZ_H = 15;
constexpr int MZ_GHOSTS = 3;
constexpr int MZ_STATIONS = 3;
constexpr int MZ_TELEPORTS = 2;
// Stations sit in room corners (top-left, bottom-right, top-right).
const int kMzStnX[MZ_STATIONS] = {1, 11, 11};
const int kMzStnY[MZ_STATIONS] = {1, 13, 1};
// Pac-Man style portal pair: one in the top-left room, one in the bottom-right room.
const int kMzTpX[MZ_TELEPORTS] = {5, 7};
const int kMzTpY[MZ_TELEPORTS] = {1, 13};
constexpr int MZ_ROOMS = 4;
struct MzRoom {
    int x0, y0, x1, y1;
    const char* name;
};
// Four room pictures that cover the whole maze.
const MzRoom kMzRooms[MZ_ROOMS] = {
    {0, 0, 6, 6, "SERVER LAB"},
    {7, 0, 12, 6, "RACK HALL"},
    {0, 7, 6, 14, "MAIN HUB"},
    {7, 7, 12, 14, "CORE ROOM"},
};
// Four walled rooms with doorways: col 6 and row 7 are the room walls.
// Extra R cells add server racks to the rooms.
const char* const kMazeRows[MZ_H] = {
    "#############",
    "#H...PR.....#",
    "#o..RR.RRRRo#",
    "#...........#",
    "#...RRRRR...#",
    "#...........#",
    "#.....R.....#",
    "##.R####R#.##",
    "#.....R.....#",
    "#...........#",
    "#o....R....o#",
    "#...........#",
    "#...RRRRR...#",
    "#.....RP...H#",
    "#############",
};
// 0 empty, 1 wall, 2 dot, 3 power dot
uint8_t g_mzCell[MZ_H][MZ_W];
bool g_mzRack[MZ_H][MZ_W];  // wall cell drawn as a server rack
// Server rack states: some racks spark, then blow up and open the cell.
enum { MZRK_IDLE = 0, MZRK_SPARK = 1, MZRK_BOOM = 2, MZRK_GONE = 3, MZRK_FIXED = 255 };
uint8_t g_mzRkState[MZ_H][MZ_W];
uint32_t g_mzRkAt[MZ_H][MZ_W];
uint32_t g_mzRkNext = 0;
int g_mzPx = 5, g_mzPy = 13;
int g_mzDir = 0, g_mzWant = 0;  // 0 none, 1 up, 2 down, 3 left, 4 right
int g_mzGx[MZ_GHOSTS] = {5, 6, 7};
int g_mzGy[MZ_GHOSTS] = {7, 7, 7};
int g_mzGd[MZ_GHOSTS] = {2, 3, 4};
int g_mzScore = 0, g_mzLives = 3, g_mzLevel = 1, g_mzDots = 0;
uint32_t g_mzFrightUntil = 0;
uint32_t g_mzLastP = 0, g_mzLastG = 0, g_mzLastG1 = 0;
uint32_t g_mzLastS = 0;  // scanner bot slow move clock

// Rounds: after all computers are hacked, new encrypted files appear and
// the computers must be hacked again. Each round adds hack time.
int g_mzRound = 1;
uint32_t g_mzRoundT = 0;
uint32_t g_mzFlashUntil = 0;  // white blast flash
uint32_t g_mzSlowUntil = 0;   // short slow after a blast

// Hack time per computer: computer 2 takes longer, and every round adds 0.9 s.
uint32_t mzHackMs(int s) {
    const uint32_t base = (s == 1) ? 3600UL : 1800UL;
    return base + (uint32_t)(g_mzRound - 1) * 900UL;
}
uint32_t g_mzScanUntil = 0, g_mzNextScan = 0, g_mzSpottedUntil = 0, g_mzChaseFrom = 0;
bool g_mzScanOn = false;
bool g_mzStnDone[MZ_STATIONS] = {false, false, false};
int g_mzHackStn = -1;
uint32_t g_mzHackStart = 0, g_mzHackLast = 0;
uint32_t g_mzGraceUntil = 0;  // short head start for the player
bool g_mzOn = false, g_mzOver = false;
bool g_mzBrief = false;  // boot briefing screen before play
int g_mzRoom = 2;
uint32_t g_mzRoomT = 0, g_mzAnimLast = 0;
int g_mzTransDir = 0;  // 0 top-down, 1 bottom-up, 2 left-right, 3 right-left
const int kMzDx[5] = {0, 0, 0, -1, 1};
const int kMzDy[5] = {0, -1, 1, 0, 0};

int mzOpp(int d) { return d == 1 ? 2 : (d == 2 ? 1 : (d == 3 ? 4 : (d == 4 ? 3 : 0))); }

bool mzWall(int x, int y) {
    if (x < 0 || x >= MZ_W || y < 0 || y >= MZ_H) return true;
    return g_mzCell[y][x] == 1;
}

bool mzCan(int x, int y, int d) { return !mzWall(x + kMzDx[d], y + kMzDy[d]); }

int mzRoomOf(int x, int y) { return (x > 6 ? 1 : 0) | (y > 6 ? 2 : 0); }

void mzLoadMaze() {
    int dots = 0;
    for (int y = 0; y < MZ_H; y++) {
        for (int x = 0; x < MZ_W; x++) {
            const char c = kMazeRows[y][x];
            const bool wall = (c == '#' || c == 'R');
            g_mzRack[y][x] = (c == 'R');
            g_mzRkState[y][x] = (c == 'R') ? (((x * 7 + y * 3) % 3 == 0) ? MZRK_IDLE : MZRK_FIXED) : 0;
            g_mzRkAt[y][x] = 0;
            g_mzCell[y][x] = wall ? 1 : (c == '.' ? 2 : (c == 'o' ? 3 : 0));
            if (g_mzCell[y][x] >= 2) dots++;
        }
    }
    g_mzDots = dots;
    g_mzRkNext = millis() + 900UL;
    auto clearCell = [&](int x, int y) {
        if (g_mzCell[y][x] >= 2) g_mzDots--;
        g_mzCell[y][x] = 0;
    };
    // Player and bot start cells hold no dot.
    clearCell(3, 13);
    clearCell(8, 3);
    clearCell(9, 3);
    clearCell(10, 3);
}

void mzPlaceActors() {
    // Start in the bottom-left room; bots start in the far top-right room.
    g_mzPx = 3;
    g_mzPy = 13;
    g_mzDir = 0;
    g_mzWant = 0;
    g_mzGx[0] = 8;
    g_mzGy[0] = 3;
    g_mzGx[1] = 9;
    g_mzGy[1] = 3;
    g_mzGx[2] = 10;
    g_mzGy[2] = 3;
    g_mzGd[0] = 2;
    g_mzGd[1] = 3;
    g_mzGd[2] = 4;
    g_mzFrightUntil = 0;
    g_mzLastP = 0;
    g_mzLastG = 0;
    g_mzLastG1 = 0;
    g_mzLastS = 0;
    g_mzScanOn = false;
    g_mzScanUntil = 0;
    g_mzSpottedUntil = 0;
    g_mzChaseFrom = 0;
    g_mzNextScan = millis() + 2200UL;
    g_mzHackStn = -1;
    g_mzHackStart = 0;
    g_mzHackLast = 0;
    g_mzGraceUntil = millis() + 1200UL;
    g_mzFlashUntil = 0;
    g_mzSlowUntil = 0;
    g_mzRoom = mzRoomOf(g_mzPx, g_mzPy);
    g_mzRoomT = millis();
    g_mzAnimLast = 0;
    g_mzTransDir = 0;
}

void mzNewLevel() {
    for (int s = 0; s < MZ_STATIONS; s++) g_mzStnDone[s] = false;
    mzLoadMaze();
    mzPlaceActors();
}

void mzStartRun() {
    g_mzScore = 0;
    g_mzLives = 3;
    g_mzLevel = 1;
    g_mzRound = 1;
    g_mzRoundT = 0;
    g_mzOver = false;
    g_mzBrief = false;
    g_mzOn = true;
    mzNewLevel();
}

int mzPickGhostDir(int i, uint32_t now) {
    const bool fright = now < g_mzFrightUntil;
    const int rev = mzOpp(g_mzGd[i]);
    int opts[4];
    int n = 0;
    for (int d = 1; d <= 4; d++) {
        if (d == rev) continue;
        if (mzCan(g_mzGx[i], g_mzGy[i], d)) opts[n++] = d;
    }
    if (n == 0 && mzCan(g_mzGx[i], g_mzGy[i], rev)) return rev;
    if (n == 0) return 0;
    if (random(10) == 0) return opts[random(n)];  // custom: random twitch
    // While the player hacks a station, the chase bots head for that station.
    // The scanner bot (2) keeps its scan and chase behavior.
    int tx = g_mzPx;
    int ty = g_mzPy;
    if (i != 2 && !fright && g_mzHackStn >= 0) {
        tx = kMzStnX[g_mzHackStn];
        ty = kMzStnY[g_mzHackStn];
    }
    int best = opts[0];
    int bestD = -1;
    for (int k = 0; k < n; k++) {
        const int d = opts[k];
        const int nx = g_mzGx[i] + kMzDx[d];
        const int ny = g_mzGy[i] + kMzDy[d];
        const int dist = abs(nx - tx) + abs(ny - ty);
        if (bestD < 0 || (fright ? dist > bestD : dist < bestD)) {
            bestD = dist;
            best = d;
        }
    }
    return best;
}

// Blown racks slow the player in nearby cells.
bool mzNearWreck(int x, int y) {
    for (int dy = -1; dy <= 1; dy++) {
        for (int dx = -1; dx <= 1; dx++) {
            if (dx == 0 && dy == 0) continue;
            const int nx = x + dx;
            const int ny = y + dy;
            if (nx < 0 || nx >= MZ_W || ny < 0 || ny >= MZ_H) continue;
            if (g_mzRkState[ny][nx] == MZRK_GONE) return true;
        }
    }
    return false;
}

bool mzStep(uint32_t now) {
    bool moved = false;
    const bool blastSlow = (int32_t)(g_mzSlowUntil - now) > 0;
    const uint32_t pEvery = (mzNearWreck(g_mzPx, g_mzPy) || blastSlow) ? 240UL : 120UL;
    if (now - g_mzLastP >= pEvery) {
        g_mzLastP = now;
        if (g_mzWant != 0 && mzCan(g_mzPx, g_mzPy, g_mzWant)) g_mzDir = g_mzWant;
        if (g_mzDir != 0 && mzCan(g_mzPx, g_mzPy, g_mzDir)) {
            g_mzPx += kMzDx[g_mzDir];
            g_mzPy += kMzDy[g_mzDir];
            moved = true;
            const uint8_t c = g_mzCell[g_mzPy][g_mzPx];
            if (c == 2) {
                g_mzCell[g_mzPy][g_mzPx] = 0;
                g_mzScore += 10;
                g_mzDots--;
            } else if (c == 3) {
                g_mzCell[g_mzPy][g_mzPx] = 0;
                g_mzScore += 50;
                g_mzDots--;
                g_mzFrightUntil = now + 6000UL;
                for (int i = 0; i < MZ_GHOSTS; i++) g_mzGd[i] = mzOpp(g_mzGd[i]);
            }
            // Pac-Man style portal pair: the two pads warp to each other.
            for (int t = 0; t < MZ_TELEPORTS; t++) {
                if (g_mzPx == kMzTpX[t] && g_mzPy == kMzTpY[t]) {
                    const int o = (t == 0) ? 1 : 0;
                    g_mzPx = kMzTpX[o];
                    g_mzPy = kMzTpY[o];
                    g_mzDir = 0;
                    g_mzWant = 0;
                    break;
                }
            }
        }
    }
    // Switch the room picture when the player enters another room.
    {
        const int r = mzRoomOf(g_mzPx, g_mzPy);
        if (r != g_mzRoom) {
            const int oldR = g_mzRoom;
            const int dxR = (r & 1) - (oldR & 1);
            const int dyR = ((r >> 1) & 1) - ((oldR >> 1) & 1);
            if (dyR != 0 && dxR == 0) g_mzTransDir = dyR > 0 ? 0 : 1;
            else if (dxR != 0 && dyR == 0) g_mzTransDir = dxR > 0 ? 2 : 3;
            else if (g_mzDir == 3 || g_mzDir == 4) g_mzTransDir = (g_mzDir == 4) ? 2 : 3;
            else g_mzTransDir = 0;
            g_mzRoom = r;
            g_mzRoomT = now;
            moved = true;
        }
        // Redraw a few frames while the room wipe transition runs.
        if (now - g_mzRoomT < 300UL && now - g_mzAnimLast >= 50UL) {
            g_mzAnimLast = now;
            moved = true;
        }
    }
    // Hack the two stations: stand still on a station to fill the bar.
    if (g_mzHackStn >= 0 && (g_mzPx != kMzStnX[g_mzHackStn] || g_mzPy != kMzStnY[g_mzHackStn])) {
        g_mzHackStn = -1;
        moved = true;
    }
    for (int s = 0; s < MZ_STATIONS; s++) {
        if (g_mzStnDone[s]) continue;
        if (g_mzPx != kMzStnX[s] || g_mzPy != kMzStnY[s]) continue;
        if (g_mzHackStn != s) {
            g_mzHackStn = s;
            g_mzHackStart = now;
            g_mzHackLast = now;
            moved = true;
        } else if (now - g_mzHackStart >= mzHackMs(s)) {
            g_mzStnDone[s] = true;
            g_mzScore += 250;
            g_mzHackStn = -1;
            moved = true;
        } else if (now - g_mzHackLast >= 120UL) {
            g_mzHackLast = now;
            moved = true;
        }
    }
    bool allStn = true;
    for (int s = 0; s < MZ_STATIONS; s++) allStn = allStn && g_mzStnDone[s];
    // Server racks: spark, then blow up and open the wall cell.
    // More computers hacked means more racks spark at the same time.
    int hacked = 0;
    for (int s = 0; s < MZ_STATIONS; s++) if (g_mzStnDone[s]) hacked++;
    if ((int32_t)(now - g_mzRkNext) >= 0) {
        const uint32_t gap = hacked == 0 ? 650UL : (hacked == 1 ? 480UL : (hacked == 2 ? 320UL : 180UL));
        g_mzRkNext = now + gap;
        const int picks = 1 + hacked;
        for (int p = 0; p < picks; p++) {
            for (int t = 0; t < 24; t++) {
                const int rx = random(1, MZ_W - 1);
                const int ry = random(1, MZ_H - 1);
                if (g_mzRkState[ry][rx] == MZRK_IDLE &&
                    (g_mzPx != rx || g_mzPy != ry)) {
                    g_mzRkState[ry][rx] = MZRK_SPARK;
                    g_mzRkAt[ry][rx] = now;
                    moved = true;
                    break;
                }
            }
        }
    }
    for (int y = 1; y < MZ_H - 1; y++) {
        for (int x = 1; x < MZ_W - 1; x++) {
            if (g_mzRkState[y][x] == MZRK_SPARK || g_mzRkState[y][x] == MZRK_BOOM) moved = true;
            if (g_mzRkState[y][x] == MZRK_SPARK && now - g_mzRkAt[y][x] >= 650UL) {
                g_mzRkState[y][x] = MZRK_BOOM;
                g_mzRkAt[y][x] = now;
                moved = true;
            } else if (g_mzRkState[y][x] == MZRK_BOOM && now - g_mzRkAt[y][x] >= 450UL) {
                // Blown rack stays as a wreck and still blocks the cell.
                g_mzRkState[y][x] = MZRK_GONE;
                // Player in the blast area: screen flash and slow for 1 s.
                if (abs(g_mzPx - x) <= 1 && abs(g_mzPy - y) <= 1) {
                    g_mzFlashUntil = now + 160UL;
                    g_mzSlowUntil = now + 1000UL;
                }
                moved = true;
            }
        }
    }
    if (allStn) {
        // All computers hacked: start the next round. New encrypted files
        // appear (all data bits refill) and hack time grows.
        g_mzRound++;
        g_mzLevel++;
        g_mzScore += 100;
        for (int s = 0; s < MZ_STATIONS; s++) g_mzStnDone[s] = false;
        mzLoadMaze();
        g_mzHackStn = -1;
        g_mzHackStart = 0;
        g_mzHackLast = 0;
        g_mzRoundT = now;
        return true;
    }
    const bool fright = now < g_mzFrightUntil;
    const bool grace = (int32_t)(now - g_mzGraceUntil) < 0;
    // Spotted gives a short warning window before the scanner starts to chase.
    const bool spottedChase = now >= g_mzChaseFrom && now < g_mzSpottedUntil;
    const bool scannerSlow = !fright && !spottedChase;
    if (!grace && scannerSlow) {
        if (g_mzScanOn) {
            if (now >= g_mzScanUntil) {
                g_mzScanOn = false;
                g_mzNextScan = now + 2400UL;
            } else if (abs(g_mzGx[2] - g_mzPx) + abs(g_mzGy[2] - g_mzPy) <= 4) {
                // Player is in the scan area: spotted. Signal first, then chase.
                g_mzChaseFrom = now + 600UL;
                g_mzSpottedUntil = now + 5600UL;
                g_mzScanOn = false;
                g_mzNextScan = g_mzSpottedUntil + 1800UL;
                moved = true;
            }
        } else if (now >= g_mzNextScan) {
            g_mzScanOn = true;
            g_mzScanUntil = now + 1200UL;
            moved = true;
        }
    }
    const uint32_t gEvery = fright
                                ? 340UL
                                : (uint32_t)(g_mzLevel >= 5 ? 170 : 340 - (g_mzLevel - 1) * 35);
    if (!grace && now - g_mzLastG >= gEvery) {
        g_mzLastG = now;
        for (int i = 0; i < MZ_GHOSTS; i++) {
            if (i == 2 && scannerSlow) continue;  // scanner uses its own slow clock
            if (i == 1) {
                // Second bot (glitch) takes longer to move.
                if (now - g_mzLastG1 < gEvery * 2) continue;
                g_mzLastG1 = now;
            }
            const int d = mzPickGhostDir(i, now);
            if (d != 0) {
                g_mzGx[i] += kMzDx[d];
                g_mzGy[i] += kMzDy[d];
                g_mzGd[i] = d;
            }
        }
        moved = true;
    }
    if (!grace && scannerSlow && now >= g_mzChaseFrom && !g_mzScanOn && now - g_mzLastS >= 520UL) {
        g_mzLastS = now;
        const int d = mzPickGhostDir(2, now);
        if (d != 0) {
            g_mzGx[2] += kMzDx[d];
            g_mzGy[2] += kMzDy[d];
            g_mzGd[2] = d;
        }
        moved = true;
    }
    for (int i = 0; i < MZ_GHOSTS; i++) {
        if (g_mzGx[i] != g_mzPx || g_mzGy[i] != g_mzPy) continue;
        if (now < g_mzFrightUntil) {
            g_mzScore += 200;
            g_mzGx[i] = 8 + i;
            g_mzGy[i] = 3;
            g_mzGd[i] = 2;
        } else {
            g_mzLives--;
            if (g_mzLives <= 0) {
                g_mzLives = 0;
                g_mzOver = true;
            } else {
                mzPlaceActors();
            }
            return true;
        }
        moved = true;
    }
    if (now < g_mzFlashUntil) moved = true;
    return moved;
}

// Cyber GHOAZE sprites: glowing cyan cursor, neon data bits, security bots.
const uint8_t kMzPacR[8] = {0x80, 0xC0, 0xE0, 0xF0, 0xF8, 0xE0, 0xC0, 0x80};
const uint8_t kMzPacL[8] = {0x01, 0x03, 0x07, 0x0F, 0x1F, 0x07, 0x03, 0x01};
const uint8_t kMzPacU[8] = {0x18, 0x3C, 0x7E, 0xFF, 0x18, 0x18, 0x18, 0x18};
const uint8_t kMzPacD[8] = {0x18, 0x18, 0x18, 0x18, 0xFF, 0x7E, 0x3C, 0x18};
// Security bots: 0 firewall block, 1 glitch X, 2 signal scanner diamond.
const uint8_t kMzBot0[8] = {0xF0, 0xF0, 0xFF, 0x0F, 0x0F, 0xFF, 0xF0, 0xF0};
const uint8_t kMzBot1[8] = {0xC3, 0x66, 0x3C, 0x18, 0x18, 0x3C, 0x66, 0xC3};
const uint8_t kMzBot2[8] = {0x18, 0x3C, 0x7E, 0xFF, 0xFF, 0x7E, 0x3C, 0x18};
// Neon data bits: 5x7 glyphs for 0 and 1.
const uint8_t kMzBit0[7] = {0x0E, 0x11, 0x13, 0x15, 0x19, 0x11, 0x0E};
const uint8_t kMzBit1[7] = {0x04, 0x0C, 0x04, 0x04, 0x04, 0x04, 0x0E};
// Hack station: a small monitor with a stand and keyboard base.
const uint8_t kMzPc[8] = {0x7E, 0x42, 0x5A, 0x42, 0x7E, 0x18, 0x18, 0x7E};

int mzU(int cell) { return cell >= 28 ? 3 : (cell >= 16 ? 2 : 1); }

void mzBlit(int cellX, int cellY, int cell, const uint8_t* rows, uint16_t col) {
    const int u = mzU(cell);
    const int size = 8 * u;
    const int sx = cellX + (cell - size) / 2;
    const int sy = cellY + (cell - size) / 2;
    for (int r = 0; r < 8; r++) {
        for (int c = 0; c < 8; c++) {
            if (rows[r] & (0x80 >> c)) tft.fillRect(sx + c * u, sy + r * u, u, u, col);
        }
    }
}

void mzBotSprite(int i, int cellX, int cellY, int cell, uint16_t col) {
    const uint8_t* rows = i == 0 ? kMzBot0 : (i == 1 ? kMzBot1 : kMzBot2);
    mzBlit(cellX, cellY, cell, rows, col);
    const int u = mzU(cell);
    const int size = 8 * u;
    const int sx = cellX + (cell - size) / 2;
    const int sy = cellY + (cell - size) / 2;
    if (i == 2) {
        // Scanner bot: blinking centre LED.
        tft.fillRect(sx + 3 * u, sy + 3 * u, 2 * u, 2 * u, ((millis() / 200UL) & 1UL) ? col : FG);
    } else {
        tft.fillRect(sx + 3 * u, sy + 2 * u, 2 * u, 3 * u, FG);
        tft.fillRect(sx + 3 * u, sy + 3 * u, u, u, BG);
    }
}

void mzBitGlyph(int cellX, int cellY, int cell, bool one) {
    const uint8_t* g = one ? kMzBit1 : kMzBit0;
    const int s = mzU(cell);
    const int sx = cellX + (cell - 5 * s) / 2;
    const int sy = cellY + (cell - 7 * s) / 2;
    for (int r = 0; r < 7; r++) {
        for (int c = 0; c < 5; c++) {
            if (g[r] & (0x10 >> c)) tft.fillRect(sx + c * s, sy + r * s, s, s, GREEN);
        }
    }
}

// Room view includes one cell around the room, so wall lines at the room
// edge are visible. A doorway with no wall cell shows an open edge.
void mzRoomView(int room, int& x0, int& y0, int& x1, int& y1) {
    if (room < 0 || room >= MZ_ROOMS) room = 0;
    const MzRoom& rm = kMzRooms[room];
    x0 = rm.x0 - 1;
    y0 = rm.y0 - 1;
    x1 = rm.x1 + 1;
    y1 = rm.y1 + 1;
    if (x0 < 0) x0 = 0;
    if (y0 < 0) y0 = 0;
    if (x1 >= MZ_W) x1 = MZ_W - 1;
    if (y1 >= MZ_H) y1 = MZ_H - 1;
}

void mzLayoutRoom(int room, int& cell, int& ox, int& oy) {
    int vx0, vy0, vx1, vy1;
    mzRoomView(room, vx0, vy0, vx1, vy1);
    const int rw = vx1 - vx0 + 1;
    const int rh = vy1 - vy0 + 1;
    const int padX = 4;
    const int topY = 28;
    const int botY = screenH() - 30;
    const int availW = screenW() - 2 * padX;
    const int availH = botY - topY;
    const int cw = availW / rw;
    const int ch = availH / rh;
    cell = cw < ch ? cw : ch;
    if (cell < 6) cell = 6;
    ox = (screenW() - cell * rw) / 2;
    oy = topY + (availH - cell * rh) / 2;
}

void drawMazeBrief() {
    const int w = screenW();
    const int h = screenH();
    tft.fillScreen(BG);
    tft.fillRoundRect(1, 1, w - 2, h - 2, 74, PANEL);
    tft.drawRoundRect(1, 1, w - 2, h - 2, 74, EDGE);
    const int cx = w / 2;
    auto Y = [&](int y) { return h >= 300 ? y : y * h / 320; };
    const int isz = h >= 300 ? 24 : 16;
    const int icx = h >= 300 ? 42 : 36;
    const int lx = icx + isz + 6;
    textCenter(2, cx, Y(38), ACCENT, PANEL, "GHOAZE BOOT");
    textCenter(1, cx, Y(54), DIM, PANEL, "CYBER MAZE: 4 ROOMS");
    // Bot pictures with larger labels.
    const int rowY[3] = {Y(78), Y(110), Y(142)};
    mzBotSprite(0, icx, rowY[0] - isz / 2, isz, AMBER);
    mzBotSprite(1, icx, rowY[1] - isz / 2, isz, PURPLE);
    mzBotSprite(2, icx, rowY[2] - isz / 2, isz, GREEN);
    text(2, lx, rowY[0] - 8, AMBER, PANEL, "FIREWALL: CHASE");
    text(2, lx, rowY[1] - 8, PURPLE, PANEL, "GLITCH: CHASE");
    text(2, lx, rowY[2] - 8, GREEN, PANEL, "SCANNER: SPOTS");
    // How to play in larger text.
    textCenter(2, cx, Y(172), AMBER, PANEL, "HOW TO PLAY");
    textCenter(2, cx, Y(194), FG, PANEL, "SWIPE/TAP: STEER");
    textCenter(2, cx, Y(214), FG, PANEL, "EAT BITS  HACK 3 PCS");
    textCenter(2, cx, Y(234), FG, PANEL, "PORTALS WARP");
    textCenter(2, cx, Y(268), AMBER, PANEL, "TAP TO START");
    textCenter(1, cx, Y(288), DIM, PANEL, "FOOTER: BACK");
}

void drawMazeGame() {
    const int w = screenW();
    const int h = screenH();
    // Watch-face bezel: one rounded panel fills the whole AMOLED panel.
    tft.fillScreen(BG);
    tft.fillRoundRect(1, 1, w - 2, h - 2, 74, PANEL);
    tft.drawRoundRect(1, 1, w - 2, h - 2, 74, EDGE);
    const int room = (g_mzRoom >= 0 && g_mzRoom < MZ_ROOMS) ? g_mzRoom : 0;
    const MzRoom& rm = kMzRooms[room];
    int vx0, vy0, vx1, vy1;
    mzRoomView(room, vx0, vy0, vx1, vy1);
    const int rw = vx1 - vx0 + 1;
    const int rh = vy1 - vy0 + 1;
    int cell, ox, oy;
    mzLayoutRoom(room, cell, ox, oy);
    const uint32_t now = millis();
    const bool fright = now < g_mzFrightUntil;
    const bool blink = ((now / 300UL) & 1UL) == 0;
    char hud[40];
    snprintf(hud, sizeof hud, "SCORE %d", g_mzScore);
    text(2, 42, 8, AMBER, PANEL, hud);
    snprintf(hud, sizeof hud, "R%d L%d LV%d", g_mzRound, g_mzLives, g_mzLevel);
    textRight(2, w - 42, 8, FG, PANEL, hud);
    int stnDone = 0;
    for (int s = 0; s < MZ_STATIONS; s++) if (g_mzStnDone[s]) stnDone++;
    snprintf(hud, sizeof hud, "H%d/%d", stnDone, MZ_STATIONS);
    textCenter(1, w / 2, 16, stnDone >= MZ_STATIONS ? GREEN : (stnDone > 0 ? AMBER : DIM), PANEL, hud);
    char hackHint[24];
    const char* hint = "SWIPE/TAP STEER";
    uint16_t hintCol = DIM;
    if (!fright && now < g_mzSpottedUntil) {
        hint = "SPOTTED";
        hintCol = AMBER;
    } else if (!fright && g_mzScanOn) {
        hint = "SCANNING...";
        hintCol = GREEN;
    } else if (g_mzHackStn >= 0) {
        int p = (int)((now - g_mzHackStart) * 100UL / mzHackMs(g_mzHackStn));
        if (p > 100) p = 100;
        snprintf(hackHint, sizeof hackHint, "HACKING %d%%", p);
        hint = hackHint;
        hintCol = AMBER;
    } else if (g_mzDots <= 0 && stnDone < MZ_STATIONS) {
        hint = "HACK ALL PCS";
        hintCol = AMBER;
    } else if (g_mzDots <= 0) {
        hint = "NO FILES LEFT";
        hintCol = DIM;
    } else if (g_mzRoundT != 0 && now - g_mzRoundT < 1600UL) {
        snprintf(hackHint, sizeof hackHint, "ROUND %d FILES", g_mzRound);
        hint = hackHint;
        hintCol = ACCENT;
    } else if (mzNearWreck(g_mzPx, g_mzPy) || (int32_t)(g_mzSlowUntil - now) > 0) {
        hint = "SLOW ZONE";
        hintCol = AMBER;
    } else if (now - g_mzRoomT < 1200UL) {
        hint = rm.name;
        hintCol = ACCENT;
    }
    textCenter(1, w / 2, h - 20, hintCol, PANEL, hint);
    for (int y = vy0; y <= vy1; y++) {
        for (int x = vx0; x <= vx1; x++) {
            const uint8_t c = g_mzCell[y][x];
            const int cx = ox + (x - vx0) * cell;
            const int cy = oy + (y - vy0) * cell;
            if (c == 1) {
                if (g_mzRack[y][x]) {
                    const uint8_t rk = g_mzRkState[y][x];
                    if (rk == MZRK_BOOM) {
                        // Blow up: flash and expanding fire burst.
                        const int t = (int)((now - g_mzRkAt[y][x]) * 100UL / 450UL);
                        const int mx = cx + cell / 2;
                        const int my = cy + cell / 2;
                        const int r1 = 2 + cell / 2 * t / 100;
                        tft.fillRoundRect(mx - r1, my - r1, 2 * r1, 2 * r1, r1, AMBER);
                        const int r2 = r1 * 2 / 3;
                        tft.fillRoundRect(mx - r2, my - r2, 2 * r2, 2 * r2, r2, FG);
                        const int r3 = r1 / 3;
                        if (r3 > 0) tft.fillRoundRect(mx - r3, my - r3, 2 * r3, 2 * r3, r3, RED);
                        tft.fillRect(cx + 3, cy + 3, 2, 2, FG);
                        tft.fillRect(cx + cell - 5, cy + 3, 2, 2, FG);
                        tft.fillRect(cx + 3, cy + cell - 5, 2, 2, FG);
                        tft.fillRect(cx + cell - 5, cy + cell - 5, 2, 2, FG);
                    } else if (rk == MZRK_GONE) {
                        // Blown rack wreck: burnt cabinet, cracks and a dying ember.
                        tft.fillRoundRect(cx + 2, cy + 2, cell - 4, cell - 4, 3, BG);
                        tft.drawRoundRect(cx + 2, cy + 2, cell - 4, cell - 4, 3, RED);
                        const int u = cell >= 24 ? 2 : 1;
                        tft.fillRect(cx + 4, cy + 4, cell - 8, 1, DIM);
                        tft.fillRect(cx + 4 + u, cy + 5, u, cell / 2, DIM);
                        tft.fillRect(cx + cell / 2 + u, cy + cell / 2, cell / 3, u, DIM);
                        tft.fillRect(cx + cell - 7, cy + cell - 7, u, u,
                                     ((now / 250UL) & 1UL) ? AMBER : RED);
                    } else {
                        // Server rack: dark cabinet with shelf lines and LEDs.
                        tft.fillRoundRect(cx + 2, cy + 2, cell - 4, cell - 4, 3, BG);
                        tft.drawRoundRect(cx + 2, cy + 2, cell - 4, cell - 4, 3, EDGE);
                        const int u = cell >= 24 ? 2 : 1;
                        const int step = (cell - 8) / 3;
                        for (int row = 0; row < 3; row++) {
                            const int ly = cy + 4 + row * step;
                            tft.fillRect(cx + 4, ly, cell - 8, 1, EDGE);
                            tft.fillRect(cx + 5, ly + 2, u, u,
                                         ((now / 400UL + (uint32_t)(row + x + y)) & 1UL) ? GREEN : HEAD);
                            tft.fillRect(cx + 5 + 3 * u, ly + 2, u, u,
                                         ((now / 300UL + (uint32_t)(row + x)) & 1UL) ? AMBER : HEAD);
                        }
                        if (rk == MZRK_SPARK) {
                            // Spark: fast flicker of bright pixels across the rack.
                            const int f = (int)((now / 60UL) & 3UL);
                            tft.fillRect(cx + 4 + f * (cell - 10) / 4, cy + 5, 2, 2, FG);
                            tft.fillRect(cx + cell - 7 - f * (cell - 12) / 4, cy + cell - 8, 2, 2, AMBER);
                            tft.fillRect(cx + cell / 2, cy + cell / 2 - 1, 2, 2, FG);
                            if (f == 0 && cell >= 16)
                                tft.fillRect(cx + 5, cy + cell / 2, cell - 10, 2, AMBER);
                        }
                    }
                } else {
                    // Neon PCB-style wall traces on the dark panel.
                    tft.fillRoundRect(cx + 2, cy + 2, cell - 4, cell - 4, 4, HEAD);
                    tft.drawRoundRect(cx + 2, cy + 2, cell - 4, cell - 4, 4, ACCENT);
                }
            } else if (c == 2) {
                mzBitGlyph(cx, cy, cell, ((x + y) & 1) != 0);
            } else if (c == 3 && blink) {
                const int d = cell >= 28 ? 12 : (cell >= 12 ? 8 : 5);
                const int px = cx + (cell - d) / 2;
                const int py = cy + (cell - d) / 2;
                tft.fillRoundRect(px, py, d, d, 2, AMBER);
                tft.drawRoundRect(px, py, d, d, 2, FG);
            }
        }
    }
    // Pac-Man style portal pads: pulsing rings, warp to the other pad.
    for (int t = 0; t < MZ_TELEPORTS; t++) {
        if (kMzTpX[t] < vx0 || kMzTpX[t] > vx1 || kMzTpY[t] < vy0 || kMzTpY[t] > vy1) continue;
        const int cx = ox + (kMzTpX[t] - vx0) * cell;
        const int cy = oy + (kMzTpY[t] - vy0) * cell;
        const int pad = 2 + (int)((now / 150UL) % 3UL);
        tft.drawRoundRect(cx + pad, cy + pad, cell - 2 * pad, cell - 2 * pad, cell / 2, ACCENT);
        if (cell - 2 * pad - 8 > 2)
            tft.drawRoundRect(cx + pad + 4, cy + pad + 4, cell - 2 * pad - 8, cell - 2 * pad - 8,
                              cell / 2, BLUE);
        tft.fillRect(cx + cell / 2 - 1, cy + cell / 2 - 1, 2, 2, ACCENT);
    }
    // Hack stations: computer terminals in room corners.
    for (int s = 0; s < MZ_STATIONS; s++) {
        if (kMzStnX[s] < vx0 || kMzStnX[s] > vx1 || kMzStnY[s] < vy0 || kMzStnY[s] > vy1) continue;
        const int cx = ox + (kMzStnX[s] - vx0) * cell;
        const int cy = oy + (kMzStnY[s] - vy0) * cell;
        const bool done = g_mzStnDone[s];
        const bool hacking = (g_mzHackStn == s);
        mzBlit(cx, cy, cell, kMzPc, done ? GREEN : AMBER);
        if (hacking) {
            int p = (int)((now - g_mzHackStart) * 100UL / mzHackMs(s));
            if (p > 100) p = 100;
            const int bw = cell - 6;
            tft.fillRect(cx + 3, cy + cell - 5, bw, 2, HEAD);
            tft.fillRect(cx + 3, cy + cell - 5, bw * p / 100, 2, AMBER);
        }
    }
    static const uint16_t kBotCols[MZ_GHOSTS] = {AMBER, PURPLE, GREEN};
    for (int i = 0; i < MZ_GHOSTS; i++) {
        if (g_mzGx[i] < vx0 || g_mzGx[i] > vx1 || g_mzGy[i] < vy0 || g_mzGy[i] > vy1) continue;
        const int gx = ox + (g_mzGx[i] - vx0) * cell;
        const int gy = oy + (g_mzGy[i] - vy0) * cell;
        const uint16_t col = fright ? ACCENT : kBotCols[i];
        if (i == 2 && !fright && g_mzScanOn) {
            // Scanner radar ring while it stops to scan.
            tft.drawRoundRect(gx - 5, gy - 5, cell + 10, cell + 10, 6, GREEN);
        }
        mzBotSprite(i, gx, gy, cell, col);
    }
    // Player: blue dot in the cell with a small white point and a small
    // arrow tip that shows the current move direction.
    {
        const int pcx = ox + (g_mzPx - vx0) * cell + cell / 2;
        const int pcy = oy + (g_mzPy - vy0) * cell + cell / 2;
        int pr = cell * 30 / 100;
        if (pr < 4) pr = 4;
        for (int dy = -pr; dy <= pr; dy++) {
            const int dx = (int)sqrtf((float)(pr * pr - dy * dy));
            tft.fillRect(pcx - dx, pcy + dy, 2 * dx + 1, 1, BLUE);
        }
        // Small bright point in the centre of the blue dot.
        int ir = pr / 3;
        if (ir < 2) ir = 2;
        tft.fillRect(pcx - ir, pcy - ir, 2 * ir + 1, 2 * ir + 1, FG);
        // Small arrow tip in the move direction.
        const int gap = pr + 2;
        for (int i = 0; i < 3; i++) {
            const int half = i;
            if (g_mzDir == 1) tft.fillRect(pcx - half, pcy - gap - 3 + i, 2 * half + 1, 1, FG);
            else if (g_mzDir == 2) tft.fillRect(pcx - half, pcy + gap + 2 - i, 2 * half + 1, 1, FG);
            else if (g_mzDir == 3) tft.fillRect(pcx - gap - 3 + i, pcy - half, 1, 2 * half + 1, FG);
            else if (g_mzDir == 4) tft.fillRect(pcx + gap + 2 - i, pcy - half, 1, 2 * half + 1, FG);
        }
    }
    // Room change wipe: the new room picture is revealed across the view.
    if (now - g_mzRoomT < 300UL) {
        const int vx = ox;
        const int vy = oy;
        const int vw = cell * rw;
        const int vh = cell * rh;
        const int t = (int)((now - g_mzRoomT) * 100UL / 300UL);
        if (g_mzTransDir == 0) {
            const int cut = vy + vh * t / 100;
            tft.fillRect(vx, cut, vw, vy + vh - cut, PANEL);
            tft.fillRect(vx, cut - 2, vw, 2, ACCENT);
        } else if (g_mzTransDir == 1) {
            const int cut = vy + vh * (100 - t) / 100;
            tft.fillRect(vx, vy, vw, cut - vy, PANEL);
            tft.fillRect(vx, cut, vw, 2, ACCENT);
        } else if (g_mzTransDir == 2) {
            const int cut = vx + vw * t / 100;
            tft.fillRect(cut, vy, vx + vw - cut, vh, PANEL);
            tft.fillRect(cut - 2, vy, 2, vh, ACCENT);
        } else {
            const int cut = vx + vw * (100 - t) / 100;
            tft.fillRect(vx, vy, cut - vx, vh, PANEL);
            tft.fillRect(cut, vy, 2, vh, ACCENT);
        }
    }
    if (now < g_mzFlashUntil) {
        // Blast flash when the player is in the explosion area.
        tft.fillRect(0, 0, w, h, ((now / 40UL) & 1UL) ? FG : AMBER);
    }
    if (g_mzOver) {
        const int my = oy + cell * rh / 2;
        tft.fillRoundRect(20, my - 18, w - 40, 36, 8, HEAD);
        tft.drawRoundRect(20, my - 18, w - 40, 36, 8, AMBER);
        textCenter(2, w / 2, my - 8, FG, HEAD, "GAME OVER");
        textCenter(1, w / 2, my + 8, HEAD_DIM, HEAD, "TAP TO PLAY AGAIN");
    }
}

// --- NEON RAID: hacker/space Galaga-style shooter (full screen) ---
constexpr int GL_COLS = 5;
constexpr int GL_ROWS = 4;
constexpr int GL_ENEMIES = GL_COLS * GL_ROWS;
constexpr int GL_BULLETS = 6;
constexpr int GL_EBULLETS = 4;
struct GlShot {
    bool on;
    int x;
    int y;
};
bool g_glBrief = true;
bool g_glOn = false;
bool g_glOver = false;
int g_glScore = 0;
int g_glLives = 3;
int g_glWave = 1;
int g_glPlayerX = 120;
int g_glTiltZero = 0;
bool g_glTiltZeroOk = false;
int g_glDescent = 0;
uint32_t g_glDescendAt = 0;
uint32_t g_glNextEnemyShot = 0;
uint32_t g_glCooldownUntil = 0;
uint32_t g_glInvulnUntil = 0;
uint32_t g_glFlashUntil = 0;
uint32_t g_glRng = 0x1234567u;
int g_glFlashX = 0;
int g_glFlashY = 0;
bool g_glAlive[GL_ENEMIES];
GlShot g_glShots[GL_BULLETS];
GlShot g_glEShots[GL_EBULLETS];

int glPlayerY() { return screenH() - 38; }
int glFormationTop() { return 64; }
int glColGap() {
    const int g = (screenW() - 48) / (GL_COLS - 1);
    return g < 20 ? 20 : g;
}
int glRowGap() { return screenH() > 260 ? 21 : 18; }
int glSway() {
    const int s = screenW() / 14;
    return s > 20 ? 20 : s;
}
int glMaxDescent() {
    const int bottom = glFormationTop() + (GL_ROWS - 1) * glRowGap();
    const int m = glPlayerY() - 26 - bottom;
    return m < 20 ? 20 : m;
}
int glEnemyX(int col, uint32_t now) {
    const int total = (GL_COLS - 1) * glColGap();
    const int base = (screenW() - total) / 2;
    const int amp = glSway();
    const uint32_t period = 2600;
    const int t = (int)(now % period);
    const int half = (int)(period / 2);
    const int tri = t < half ? t : (int)period - t;
    const int off = tri * 2 * amp / half - amp;
    return base + col * glColGap() + off;
}
int glEnemyY(int row) { return glFormationTop() + row * glRowGap() + g_glDescent; }
void glClearShots() {
    for (int i = 0; i < GL_BULLETS; i++) g_glShots[i].on = false;
    for (int i = 0; i < GL_EBULLETS; i++) g_glEShots[i].on = false;
}
void glResetFormation() {
    for (int i = 0; i < GL_ENEMIES; i++) g_glAlive[i] = true;
    g_glDescent = 0;
}
void glStartRun(uint32_t now) {
    g_glBrief = false;
    g_glOn = true;
    g_glOver = false;
    g_glScore = 0;
    g_glLives = 3;
    g_glWave = 1;
    g_glPlayerX = screenW() / 2;
    for (int i = 0; i < GL_ENEMIES; i++) g_glAlive[i] = true;
    g_glDescent = 0;
    glClearShots();
    int16_t ax = 0, ay = 0, az = 0;
    g_glTiltZeroOk = hw::imuAccel(ax, ay, az);
    // IMU is rotated 90 degrees clockwise on this board: screen left/right is Y.
    if (g_glTiltZeroOk) g_glTiltZero = ay;
    g_glDescendAt = now + 900;
    g_glNextEnemyShot = now + 1400;
    g_glCooldownUntil = 0;
    g_glInvulnUntil = now + 900;
    g_glFlashUntil = 0;
}
void glMovePlayer(int dx) {
    if (!g_glOn || g_glOver) return;
    g_glPlayerX += dx;
    const int lo = 14, hi = screenW() - 14;
    if (g_glPlayerX < lo) g_glPlayerX = lo;
    if (g_glPlayerX > hi) g_glPlayerX = hi;
}
void glFire(uint32_t now) {
    if (g_glBrief || g_glOver) {
        glStartRun(now);
        return;
    }
    if (!g_glOn) return;
    if ((int32_t)(now - g_glCooldownUntil) < 0) return;
    g_glCooldownUntil = now + 240;
    for (int i = 0; i < GL_BULLETS; i++) {
        if (!g_glShots[i].on) {
            g_glShots[i].on = true;
            g_glShots[i].x = g_glPlayerX;
            g_glShots[i].y = glPlayerY() - 12;
            return;
        }
    }
}
int glAliveCount() {
    int n = 0;
    for (int i = 0; i < GL_ENEMIES; i++) if (g_glAlive[i]) n++;
    return n;
}
uint32_t glDescendInterval() {
    int ms = 820 - g_glWave * 55;
    if (ms < 300) ms = 300;
    return (uint32_t)ms;
}
void glNextWave(uint32_t now) {
    g_glWave++;
    g_glScore += 100;
    for (int i = 0; i < GL_ENEMIES; i++) g_glAlive[i] = true;
    g_glDescent = 0;
    glClearShots();
    g_glDescendAt = now + 800;
    g_glNextEnemyShot = now + 1000;
}
void glLoseLife(uint32_t now) {
    g_glFlashUntil = now + 160;
    g_glFlashX = g_glPlayerX;
    g_glFlashY = glPlayerY();
    g_glLives--;
    glClearShots();
    if (g_glLives <= 0) {
        g_glLives = 0;
        g_glOver = true;
        g_glOn = false;
        return;
    }
    g_glDescent = 0;
    g_glPlayerX = screenW() / 2;
    g_glInvulnUntil = now + 1400;
    g_glDescendAt = now + 900;
    g_glNextEnemyShot = now + 1100;
    // Regroup all remaining drones at the top of the formation.
    for (int i = 0; i < GL_ENEMIES; i++) {
        if (g_glAlive[i]) g_glAlive[i] = true;
    }
}
bool glStep(uint32_t now) {
    if (!g_glOn || g_glOver) return false;
    static uint32_t last = 0;
    if (last == 0 || now < last) last = now;
    int dt = (int)(now - last);
    last = now;
    if (dt > 70) dt = 70;

    const int py = glPlayerY();
    // Tilt control: read the accelerometer X axis (left/right roll).
    if (g_glTiltZeroOk) {
        int16_t ax = 0, ay = 0, az = 0;
        if (hw::imuAccel(ax, ay, az)) {
            int tilt = (int)ay - g_glTiltZero;
            const int dead = 600;
            if (tilt > dead) tilt -= dead;
            else if (tilt < -dead) tilt += dead;
            else tilt = 0;
            // Tilt right side down reads negative X: subtract so the ship follows the tilt.
            int dx = -(int)((int32_t)tilt * dt / 45000);
            g_glPlayerX += dx;
            const int lo = 14, hi = screenW() - 14;
            if (g_glPlayerX < lo) g_glPlayerX = lo;
            if (g_glPlayerX > hi) g_glPlayerX = hi;
        }
    }
    // Descent toward the player.
    if ((int32_t)(now - g_glDescendAt) >= 0) {
        g_glDescent++;
        g_glDescendAt = now + glDescendInterval();
        if (g_glDescent >= glMaxDescent()) {
            glLoseLife(now);
            return true;
        }
    }
    // Player packets go up.
    for (int i = 0; i < GL_BULLETS; i++) {
        if (!g_glShots[i].on) continue;
        g_glShots[i].y -= (dt * 230) / 1000;
        if (g_glShots[i].y < 30) {
            g_glShots[i].on = false;
            continue;
        }
        bool hit = false;
        for (int e = 0; e < GL_ENEMIES && !hit; e++) {
            if (!g_glAlive[e]) continue;
            const int col = e % GL_COLS;
            const int row = e / GL_COLS;
            const int ex = glEnemyX(col, now);
            const int ey = glEnemyY(row);
            if (abs(g_glShots[i].x - ex) <= 10 && abs(g_glShots[i].y - ey) <= 10) {
                g_glAlive[e] = false;
                g_glShots[i].on = false;
                g_glScore += 30 - row * 5 + g_glWave * 2;
                g_glFlashUntil = now + 110;
                g_glFlashX = ex;
                g_glFlashY = ey;
                hit = true;
            }
        }
        if (hit && glAliveCount() == 0) {
            glNextWave(now);
            return true;
        }
    }
    // Enemy drone fire.
    if ((int32_t)(now - g_glNextEnemyShot) >= 0) {
        g_glRng = g_glRng * 1664525u + 1013904223u;
        int start = (int)((g_glRng >> 16) % GL_ENEMIES);
        for (int k = 0; k < GL_ENEMIES; k++) {
            const int e = (start + k) % GL_ENEMIES;
            if (!g_glAlive[e]) continue;
            for (int s = 0; s < GL_EBULLETS; s++) {
                if (!g_glEShots[s].on) {
                    g_glEShots[s].on = true;
                    g_glEShots[s].x = glEnemyX(e % GL_COLS, now);
                    g_glEShots[s].y = glEnemyY(e / GL_COLS) + 9;
                    break;
                }
            }
            break;
        }
        int gap = 800 - g_glWave * 45;
        if (gap < 320) gap = 320;
        gap += (int)((g_glRng >> 8) % 320u);
        g_glNextEnemyShot = now + (uint32_t)gap;
    }
    // Enemy packets drift down; check player hit.
    for (int i = 0; i < GL_EBULLETS; i++) {
        if (!g_glEShots[i].on) continue;
        g_glEShots[i].y += (dt * (95 + g_glWave * 8)) / 1000;
        if (g_glEShots[i].y > screenH() - 6) {
            g_glEShots[i].on = false;
            continue;
        }
        if (abs(g_glEShots[i].x - g_glPlayerX) <= 9 && g_glEShots[i].y >= py - 11 &&
            g_glEShots[i].y <= py + 5) {
            g_glEShots[i].on = false;
            if ((int32_t)(now - g_glInvulnUntil) >= 0) {
                glLoseLife(now);
                return true;
            }
        }
    }
    // Direct collision with a drone that reached the ship line.
    for (int e = 0; e < GL_ENEMIES; e++) {
        if (!g_glAlive[e]) continue;
        const int ex = glEnemyX(e % GL_COLS, now);
        const int ey = glEnemyY(e / GL_COLS);
        if (abs(ex - g_glPlayerX) <= 13 && ey >= py - 12 && ey <= py + 8) {
            if ((int32_t)(now - g_glInvulnUntil) >= 0) {
                glLoseLife(now);
                return true;
            }
        }
    }
    return true;
}

void drawGalaxyGame() {
    const int w = screenW();
    const int h = screenH();
    const uint32_t now = millis();
    tft.fillScreen(0x0000);
    // Star field: fixed pseudo-random stars with light twinkle.
    for (int i = 0; i < 42; i++) {
        const int sx = (i * 73 + 17) % w;
        const int sy = (i * 151 + (i % 5) * 13) % (h - 30) + 6;
        uint16_t c = HEAD;
        if (i % 6 == 0) c = ((now / 260 + (uint32_t)i) & 1u) ? FG : DIM;
        else if (i % 3 == 0) c = DIM;
        tft.fillRect(sx, sy, 1, 1, c);
    }
    const int bezel = h > w ? 74 : 20;
    tft.drawRoundRect(1, 1, w - 2, h - 2, bezel, EDGE);

    char buf[48];
    // HUD sits inside the rounded watch bezel corner curve.
    const int hudY = h > w ? 32 : 24;
    const int hudX = h > w ? 16 : 22;
    snprintf(buf, sizeof buf, "SCORE %d", g_glScore);
    text(2, hudX, hudY, FG, 0x0000, buf);
    snprintf(buf, sizeof buf, "WAVE %d", g_glWave);
    textRight(2, w - hudX, hudY, ACCENT, 0x0000, buf);

    if (g_glBrief) {
        const int bx = 14, bw = w - 28;
        const int bh = 190;
        const int by = (h - bh) / 2 + 4;
        tft.fillRoundRect(bx, by, bw, bh, 14, PANEL);
        tft.drawRoundRect(bx, by, bw, bh, 14, ACCENT);
        textCenter(4, w / 2, by + 28, ACCENT, PANEL, "NEON RAID");
        textCenter(1, w / 2, by + 52, DIM, PANEL, "HACKER SPACE SHOOTER");
        textCenter(1, w / 2, by + 78, FG, PANEL, "YOU: ROOT SHIP");
        textCenter(1, w / 2, by + 94, FG, PANEL, "THEM: ICE DRONE SWARM");
        textCenter(1, w / 2, by + 120, DIM, PANEL, "TILT LEFT/RIGHT: MOVE SHIP");
        textCenter(1, w / 2, by + 136, DIM, PANEL, "PWR BUTTON: FIRE PACKETS");
        textCenter(1, w / 2, by + 152, DIM, PANEL, "CLEAR EACH WAVE TO SCORE");
        textCenter(2, w / 2, by + 174, AMBER, PANEL, "TAP TO START");
        return;
    }

    // Player ship (blinks briefly after a hit).
    const int py = glPlayerY();
    const int px = g_glPlayerX;
    const bool blink = (int32_t)(g_glInvulnUntil - now) > 0 && ((now / 90u) & 1u);
    if (!blink && !g_glOver) {
        tft.fillRect(px - 1, py - 11, 2, 9, FG);
        tft.fillRect(px - 6, py - 2, 12, 6, ACCENT);
        tft.fillRect(px - 9, py + 3, 4, 3, ACCENT);
        tft.fillRect(px + 5, py + 3, 4, 3, ACCENT);
        tft.fillRect(px - 2, py - 6, 4, 5, FG);
        tft.fillRect(px - 1, py - 1, 2, 2, 0x0000);
    }

    // Enemy ICE drones.
    static const uint16_t kRowCol[GL_ROWS] = {PURPLE, ACCENT, AMBER, GREEN};
    for (int e = 0; e < GL_ENEMIES; e++) {
        if (!g_glAlive[e]) continue;
        const int col = e % GL_COLS;
        const int row = e / GL_COLS;
        const int ex = glEnemyX(col, now);
        const int ey = glEnemyY(row);
        const uint16_t c = kRowCol[row % GL_ROWS];
        tft.fillRoundRect(ex - 7, ey - 4, 14, 8, 3, c);
        tft.fillRect(ex - 3, ey - 7, 6, 4, c);
        tft.fillRect(ex - 9, ey + 2, 2, 3, c);
        tft.fillRect(ex + 7, ey + 2, 2, 3, c);
        tft.fillRect(ex - 3, ey - 2, 2, 2, 0x0000);
        tft.fillRect(ex + 1, ey - 2, 2, 2, 0x0000);
    }

    // Shot packets.
    for (int i = 0; i < GL_BULLETS; i++) {
        if (!g_glShots[i].on) continue;
        tft.fillRect(g_glShots[i].x - 1, g_glShots[i].y, 2, 6, FG);
        tft.fillRect(g_glShots[i].x - 2, g_glShots[i].y + 5, 4, 2, ACCENT);
    }
    for (int i = 0; i < GL_EBULLETS; i++) {
        if (!g_glEShots[i].on) continue;
        tft.fillRect(g_glEShots[i].x - 1, g_glEShots[i].y, 2, 6, RED);
        tft.fillRect(g_glEShots[i].x - 2, g_glEShots[i].y + 1, 4, 2, AMBER);
    }
    if ((int32_t)(g_glFlashUntil - now) > 0) {
        const int fx = g_glFlashX, fy = g_glFlashY;
        tft.fillRect(fx - 8, fy, 16, 1, AMBER);
        tft.fillRect(fx, fy - 8, 1, 16, AMBER);
    }
    // Remaining lives at the bottom.
    snprintf(buf, sizeof buf, "ROOT x%d", g_glLives);
    textCenter(1, w / 2, h - 10, DIM, 0x0000, buf);

    if (g_glOver) {
        const int bx = 18, bw = w - 36;
        const int by = h / 2 - 58;
        tft.fillRoundRect(bx, by, bw, 116, 12, PANEL);
        tft.drawRoundRect(bx, by, bw, 116, 12, RED);
        textCenter(2, w / 2, by + 22, RED, PANEL, "KERNEL PANIC");
        snprintf(buf, sizeof buf, "ICE SWARM WON  WAVE %d", g_glWave);
        textCenter(1, w / 2, by + 46, DIM, PANEL, buf);
        snprintf(buf, sizeof buf, "SCORE %d", g_glScore);
        textCenter(2, w / 2, by + 68, FG, PANEL, buf);
        textCenter(1, w / 2, by + 94, ACCENT, PANEL, "TAP TO RETRY");
    }
}

}  // namespace

namespace ui {

void begin() {
    Preferences prefs;
    if (prefs.begin("sigfield", true)) {
        g_theme = prefs.getUChar("theme", 0);
        g_portrait = prefs.getUChar("portrait", 1) != 0;
        g_flip = prefs.getUChar("flip", 0) != 0;
        g_soundPct = prefs.getUChar("sndPct", 70);
        g_alertMode = prefs.getUChar("alertMode", 0) != 0 ? 1 : 0;
        g_uiBrt = prefs.getUChar("uiBrt", 70);
        g_sleepBrt = prefs.getUChar("slpBrt", 10);
        g_fullSleep = prefs.getUChar("fullSlp", 1) != 0;
        g_sleepFace = prefs.getUChar("slpFace", 0);
        String savedText = prefs.getString("termTxt", "");
        trimTermText(savedText.c_str(), g_termText, sizeof g_termText);
        prefs.end();
    }
    if (g_theme >= THEME_COUNT) g_theme = 0;
    if (g_soundPct > 100) g_soundPct = 70;
    g_soundPct = (uint8_t)((g_soundPct / 10) * 10);
    if (g_uiBrt < 5) g_uiBrt = 5;
    if (g_uiBrt > 100) g_uiBrt = 100;
    g_uiBrt = (uint8_t)(((g_uiBrt + 2) / 5) * 5);
    if (g_uiBrt < 5) g_uiBrt = 5;
    if (g_uiBrt > 100) g_uiBrt = 100;
    if (g_sleepBrt < 5) g_sleepBrt = 5;
    if (g_sleepBrt > 100) g_sleepBrt = 100;
    g_sleepBrt = (uint8_t)(((g_sleepBrt + 2) / 5) * 5);
    if (g_sleepBrt < 5) g_sleepBrt = 5;
    if (g_sleepBrt > 100) g_sleepBrt = 100;
    if (g_sleepFace < 0 || g_sleepFace > 1) g_sleepFace = 0;
    if (g_termText[0] == '\0') {
        strncpy(g_termText, "SIGNAL INTELGO", sizeof g_termText - 1);
        g_termText[sizeof g_termText - 1] = '\0';
    }
    applyTheme(g_theme);
    speaker::setVolume(g_soundPct);

    tft.init();
    // Watch: rotation 2 is portrait (240x320), 3 is landscape (320x240);
    // 0 and 1 are the same two turned 180 degrees. gfx_compat scales the
    // canvas onto the 410x502 panel.
    tft.setRotation(tftRotation());
    tft.setBacklight(g_uiBrt);
    watchgfx::fillPanel(BG);
    tft.fillScreen(BG);
    tft.setTextPadding(0);
    tft.setTextWrap(false);
    g_prev = Prev();
    resetRowState();
}

void backlight(uint8_t pct) {
    if (pct > 100) pct = 100;
    tft.setBacklight(pct);
}

bool portrait() { return g_portrait; }

void setPortrait(bool on) {
    if (g_portrait == on) return;
    g_portrait = on;
    saveSetting("portrait", on ? 1 : 0);
    tft.setRotation(tftRotation());
    watchgfx::fillPanel(BG);
    tft.fillScreen(BG);
    tft.setTextPadding(0);
    tft.setTextWrap(false);
    g_prev = Prev();
    resetRowState();
}

bool flip() { return g_flip; }

void setFlip(bool on) {
    if (g_flip == on) return;
    g_flip = on;
    saveSetting("flip", on ? 1 : 0);
    tft.setRotation(tftRotation());
    watchgfx::fillPanel(BG);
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
    watchgfx::fillPanel(BG);
    tft.fillScreen(BG);
    tft.setTextPadding(0);
    tft.setTextWrap(false);
    g_prev = Prev();
    resetRowState();
}

uint8_t soundPct() { return g_soundPct; }

void setSoundPct(uint8_t pct) {
    if (pct > 100) pct = 100;
    pct = (uint8_t)((pct / 10) * 10);
    g_soundPct = pct;
    saveSetting("sndPct", g_soundPct);
    speaker::setVolume(g_soundPct);
    // Short confirmation tone so a volume change is audible.
    if (g_soundPct > 0) speaker::beepStart();
    else speaker::silence();
}

uint8_t alertMode() { return g_alertMode; }

void setAlertMode(uint8_t mode) {
    if (mode > 1) mode = 0;
    if (mode == g_alertMode) return;
    g_alertMode = mode;
    saveSetting("alertMode", g_alertMode);
}

void toggleAlertMode() { setAlertMode(g_alertMode ? 0 : 1); }

uint8_t uiBright() { return g_uiBrt; }

void setUiBright(int pct) {
    if (pct < 5) pct = 5;
    if (pct > 100) pct = 100;
    pct = (pct / 5) * 5;
    if ((uint8_t)pct == g_uiBrt) return;
    g_uiBrt = (uint8_t)pct;
    saveSetting("uiBrt", g_uiBrt);
    if (g_prev.screen != UI_WATCHFACE) tft.setBacklight(g_uiBrt);
}

uint8_t sleepBright() { return g_sleepBrt; }

bool fullSleep() { return g_fullSleep; }

void setFullSleep(bool on) {
    g_fullSleep = on;
    saveSetting("fullSlp", on ? 1 : 0);
}

void panelPower(bool on) {
    if (on) {
        watchgfx::displayPower(true);
        tft.setBacklight(g_prev.screen == UI_WATCHFACE ? g_sleepBrt : g_uiBrt);
        watchgfx::refreshPanel();
    } else {
        tft.setBacklight(0);
        watchgfx::displayPower(false);
    }
}

void setSleepBright(int pct) {
    if (pct < 5) pct = 5;
    if (pct > 100) pct = 100;
    pct = (pct / 5) * 5;
    g_sleepBrt = (uint8_t)pct;
    saveSetting("slpBrt", g_sleepBrt);
    if (g_prev.screen == UI_WATCHFACE) tft.setBacklight(g_sleepBrt);
}

int sleepFace() { return g_sleepFace; }

void setSleepFace(int style) {
    if (style < 0) style = 0;
    if (style > 1) style = 1;
    if (style == g_sleepFace) return;
    g_sleepFace = style;
    saveSetting("slpFace", (uint8_t)g_sleepFace);
}

const char* calcDisplay() { return g_calcEntry; }

void gameStart() {
    // Opening the game shows the boot briefing; play starts on the first tap.
    g_mzBrief = true;
    g_mzOn = false;
    g_mzOver = false;
    g_mzScore = 0;
    g_mzLives = 3;
    g_mzLevel = 1;
}

void gameInput(int dx, int dy) {
    if (g_mzBrief) {
        mzStartRun();
        return;
    }
    if (!g_mzOn) return;
    if (g_mzOver) {
        mzStartRun();
        return;
    }
    if (dx < 0) g_mzWant = 3;
    else if (dx > 0) g_mzWant = 4;
    else if (dy < 0) g_mzWant = 1;
    else if (dy > 0) g_mzWant = 2;
}

void gameTap(int x, int y) {
    if (g_mzBrief) {
        mzStartRun();
        return;
    }
    if (!g_mzOn) return;
    if (g_mzOver) {
        mzStartRun();
        return;
    }
    int cell, ox, oy;
    mzLayoutRoom(g_mzRoom, cell, ox, oy);
    int vx0, vy0, vx1, vy1;
    mzRoomView(g_mzRoom, vx0, vy0, vx1, vy1);
    const int rw = vx1 - vx0 + 1;
    const int rh = vy1 - vy0 + 1;
    // Use the room view centre: tap right half to go right, top half to go up.
    const int cx = ox + rw * cell / 2;
    const int cy = oy + rh * cell / 2;
    const int dx = x - cx;
    const int dy = y - cy;
    if (abs(dx) > abs(dy)) gameInput(dx < 0 ? -1 : 1, 0);
    else gameInput(0, dy < 0 ? -1 : 1);
}

bool gameTick(uint32_t now) {
    if (!g_mzOn || g_mzOver) return false;
    return mzStep(now);
}

bool gameSpotted() {
    return g_mzOn && !g_mzOver && millis() < g_mzSpottedUntil;
}

void galaxyStart() {
    g_glBrief = true;
    g_glOn = false;
    g_glOver = false;
    g_glScore = 0;
    g_glLives = 3;
    g_glWave = 1;
    g_glPlayerX = screenW() / 2;
    glResetFormation();
    glClearShots();
}

void galaxyInput(int dx, int dy) {
    (void)dy;
    if (g_glBrief || g_glOver) {
        glStartRun(millis());
        return;
    }
    if (dx < 0) glMovePlayer(-16);
    else if (dx > 0) glMovePlayer(16);
}

void galaxyTap(int x, int y) {
    (void)x;
    (void)y;
    if (g_glBrief || g_glOver) {
        glStartRun(millis());
    }
}

void galaxyFire() {
    glFire(millis());
}

bool galaxyTick(uint32_t now) {
    return glStep(now);
}

void calcPress(const char* key) { calcPressKey(key); }

const char* termText() { return g_termText; }

void setTermText(const char* text) {
    char tmp[TERM_TEXT_MAX + 1];
    trimTermText(text, tmp, sizeof tmp);
    if (tmp[0] == '\0') strncpy(tmp, "SHELL", sizeof tmp - 1);
    tmp[TERM_TEXT_MAX] = '\0';
    strncpy(g_termText, tmp, TERM_TEXT_MAX);
    g_termText[TERM_TEXT_MAX] = '\0';
    saveTermText(g_termText);
}

void termEditStart() {
    memset(g_termWork, ' ', TERM_TEXT_MAX);
    g_termWork[TERM_TEXT_MAX] = '\0';
    const size_t n = strlen(g_termText);
    for (int i = 0; i < TERM_TEXT_MAX && (size_t)i < n; i++) g_termWork[i] = g_termText[i];
}

void termEditCycle(int pos, int delta) {
    if (pos < 0 || pos >= TERM_TEXT_MAX) return;
    const char* cs = termCharset();
    const int len = (int)strlen(cs);
    if (len <= 0) return;
    int idx = 0;
    for (int i = 0; i < len; i++) {
        if (cs[i] == g_termWork[pos]) {
            idx = i;
            break;
        }
    }
    idx = (idx + delta) % len;
    if (idx < 0) idx += len;
    g_termWork[pos] = cs[idx];
}

const char* termEditText() { return g_termWork; }

void termEditSave() {
    char tmp[TERM_TEXT_MAX + 1];
    trimTermText(g_termWork, tmp, sizeof tmp);
    if (tmp[0] == '\0') strncpy(tmp, "SHELL", sizeof tmp - 1);
    tmp[TERM_TEXT_MAX] = '\0';
    strncpy(g_termText, tmp, TERM_TEXT_MAX);
    g_termText[TERM_TEXT_MAX] = '\0';
    saveTermText(g_termText);
}

void render(const UiView& v) {
    if (v.screen == UI_WATCHFACE) {
        // Watch face uses the natural portrait orientation on the watch and
        // fills the entire panel.
        if (g_prev.screen != UI_WATCHFACE) {
            watchgfx::setFit(true);
            tft.setRotation(g_flip ? 0 : 2);
            tft.setBacklight(g_sleepBrt);
            g_prev.screen = UI_WATCHFACE;
        }
        drawWatchFace(v);
        tft.flush();
        return;
    }
    if (g_prev.screen == UI_WATCHFACE) {
        // Leaving low power: restore the UI rotation, brightness and redraw.
        watchgfx::setFit(false);
        tft.setRotation(tftRotation());
        tft.setBacklight(g_uiBrt);
        watchgfx::fillPanel(BG);
        tft.fillScreen(BG);
        tft.setTextPadding(0);
        tft.setTextWrap(false);
        g_prev = Prev();
        resetRowState();
    }
    // GHOST MAZE and NEON RAID fill the whole AMOLED panel like the watch face.
    const bool fullGame = (v.screen == UI_GHOSTMAZE || v.screen == UI_GALAXY);
    static bool gameFit = false;
    if (fullGame && !gameFit) {
        gameFit = true;
        watchgfx::setFit(true);
        watchgfx::fillPanel(BG);
        tft.fillScreen(BG);
        tft.setTextPadding(0);
        tft.setTextWrap(false);
        g_prev = Prev();
        resetRowState();
    } else if (!fullGame && gameFit) {
        gameFit = false;
        watchgfx::setFit(false);
        watchgfx::fillPanel(BG);
        tft.fillScreen(BG);
        tft.setTextPadding(0);
        tft.setTextWrap(false);
        g_prev = Prev();
        resetRowState();
    }
    int fc = 2;
    if (v.screen == UI_HUNT) fc = 3;
    if (v.screen == UI_SDR) fc = v.sdrDevList ? 2 : 3;
    if (fullGame) fc = 0;
    g_footCount = fc;
    g_footSdr = (v.screen == UI_SDR);
    g_footRoundSlot = (v.screen == UI_SDR && !v.sdrDevList) ? 2 : -1;

    if (v.screen != UI_SDR && !fullGame) {
        const int hs = headerState(v);
        if (hs != g_prev.headerState) {
            drawHeader(v);
            g_prev.headerState = hs;
            g_prev.scanBar = -1;
        }

        // Loading bar between the header and the body while a sweep runs.
        int bar = -1;
        if (v.scanning) {
            bar = v.scanProgress;
            if (bar < 0) bar = 0;
            if (bar > 100) bar = 100;
        }
        if (bar != g_prev.scanBar) {
            if (bar < 0) {
                headerBarFill(0, 100, BG);
            } else {
                headerBarFill(0, 100, HEAD);
                if (bar > 0) headerBarFill(0, bar, ACCENT);
            }
            g_prev.scanBar = bar;
        }
    } else if (g_prev.screen != v.screen) {
        // SDR and full-screen games: force the header to redraw on return.
        g_prev.headerState = -1;
        g_prev.scanBar = -1;
    }

    const bool screenChanged = (v.screen != g_prev.screen);
    if (g_prev.screen == UI_SDR && v.screen != UI_SDR) {
        // Leaving the SDR page: remove its full-screen frame and footer.
        tft.fillRect(0, 0, screenW(), screenH(), BG);
        for (int i = 0; i < FOOT_MAX; i++) g_prev.foot[i] = FooterButton();
        g_prev.footCount = -1;
    }
    if (v.screen != g_prev.screen) {
        const int clearTop = (v.screen == UI_SDR || fullGame) ? 0 : BODY_Y;
        tft.fillRect(0, clearTop, screenW(), footY() - clearTop, BG);
        resetBodyPrev();
        if (v.screen == UI_DETAIL) {
            drawPanel(DETAIL_PANEL_Y, detailPanelH());
        } else if (v.screen == UI_LIST) {
            drawPanel(LIST_PANEL_Y, listPanelH());
        } else if (v.screen == UI_HUD) {
            drawPanel(HUD_PANEL_Y, hudPanelH());
        } else if (v.screen == UI_STATUS) {
            drawPanel(STATUS_PANEL_Y, statusPanelH());
        } else if (v.screen == UI_HUNT) {
            drawPanel(HUNT_PANEL_Y, huntPanelH());
        } else if (v.screen == UI_ENUM) {
            drawPanel(ENUM_PANEL_Y, enumPanelH());
        } else if (v.screen == UI_SDR) {
            // Same border as the watch face: full-screen rounded frame.
            drawBezelPanel(1, 1, screenW() - 2, screenH() - 2, 74, 74, PANEL, EDGE);
        } else if (v.screen == UI_TOOLS) {
            drawPanel(TOOLS_PANEL_Y, toolsPanelH());
        } else if (v.screen == UI_GAMES) {
            drawPanel(TOOLS_PANEL_Y, toolsPanelH());
        } else if (v.screen == UI_PREFS) {
            drawPanel(SETTINGS_PANEL_Y, settingsPanelH());
        } else if (v.screen == UI_GHOSTMAZE || v.screen == UI_GALAXY) {
            // Full-screen games paint their own bezel.
        } else if (isAuxScreen(v.screen)) {
            const char* title = auxTitle(v.screen);
            if (title[0] != '\0') text(2, CHIP_X0 + 6, CHIP_Y + 3, FG, BG, title);
            drawPanel(LIST_PANEL_Y, listPanelH());
        }
        g_prev.screen = v.screen;
        g_prev.sdrDevList = v.sdrDevList;
    }

    // Opening or closing the device list must repaint the whole SDR panel:
    // the list has its own border, and the decoder/visualizer border must come
    // back when the list closes.
    if (v.screen == UI_SDR && v.sdrDevList != g_prev.sdrDevList) {
        g_prev.sdrDevList = v.sdrDevList;
        tft.fillRect(0, 0, screenW(), screenH(), BG);
        drawBezelPanel(1, 1, screenW() - 2, screenH() - 2, 74, 74, PANEL, EDGE);
        g_sdrChromeValid = false;
        g_sdrDevShown = false;
        g_sdrDevHash = 0;
        g_sdrLastDecoder = false;
    }

    if (v.screen == UI_DETAIL) {
        renderDetail(v);
    } else if (v.screen == UI_SETTINGS) {
        renderSettings(v);
    } else if (v.screen == UI_PREFS) {
        renderPrefs(v);
    } else if (v.screen == UI_CLOCKSET) {
        renderClockSettings(v);
    } else if (v.screen == UI_HUD) {
        renderHud(v);
    } else if (v.screen == UI_CALC) {
        renderCalc(v);
    } else if (v.screen == UI_HUNT) {
        renderHunt(v);
    } else if (v.screen == UI_ENUM) {
        renderEnum(v);
    } else if (v.screen == UI_SDR) {
        renderSdr(v);
    } else if (v.screen == UI_GHOSTMAZE) {
        if (g_mzBrief) drawMazeBrief();
        else drawMazeGame();
    } else if (v.screen == UI_GALAXY) {
        drawGalaxyGame();
    } else if (isAuxScreen(v.screen)) {
        renderAux(v);
    } else {
        // Do not redraw the signal list while a sweep is running: the rows
        // would jump around as new signals arrive. It refreshes once the
        // scan finishes (or on first entry to the page).
        if (v.screen != UI_LIST || !v.scanning || screenChanged) {
            renderChips(v);
            if (v.screen == UI_STATUS) {
                renderStatus(v);
            } else {
                renderList(v);
            }
        }
    }

    // Clean the rounded panel corners after square rows and fills are drawn.
    if (v.screen == UI_DETAIL) maskPanelCorners(DETAIL_PANEL_Y, detailPanelH());
    else if (v.screen == UI_LIST) maskPanelCorners(LIST_PANEL_Y, listPanelH());
    else if (v.screen == UI_STATUS) maskPanelCorners(STATUS_PANEL_Y, statusPanelH());
    else if (v.screen == UI_HUD) maskPanelCorners(HUD_PANEL_Y, hudPanelH());
    else if (v.screen == UI_HUNT) maskPanelCorners(HUNT_PANEL_Y, huntPanelH());
    else if (v.screen == UI_ENUM) maskPanelCorners(ENUM_PANEL_Y, enumPanelH());
    else if (v.screen == UI_TOOLS) maskPanelCorners(TOOLS_PANEL_Y, toolsPanelH());
    else if (v.screen == UI_GAMES) maskPanelCorners(TOOLS_PANEL_Y, toolsPanelH());
    else if (v.screen == UI_SETTINGS || v.screen == UI_PREFS || v.screen == UI_CLOCKSET)
        maskPanelCorners(SETTINGS_PANEL_Y, settingsPanelH());
    else if (v.screen == UI_CALC) maskPanelCorners(CALC_PANEL_Y, calcPanelH());
    else if (isAuxScreen(v.screen)) maskPanelCorners(LIST_PANEL_Y, listPanelH());

    if (!fullGame) {
        renderFooter(v);
    } else if (g_prev.footCount != 0) {
        // No footer in the full-screen games; force a footer redraw on return.
        for (int i = 0; i < FOOT_MAX; i++) g_prev.foot[i] = FooterButton();
        g_prev.footCount = 0;
    }
    tft.flush();
}

}  // namespace ui
