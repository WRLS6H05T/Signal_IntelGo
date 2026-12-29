#include "ui.h"

#include <Arduino.h>
#include <Preferences.h>
#include <TFT_eSPI.h>
#include "hw.h"
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include <math.h>

#include "board.h"
#include "blephantom.h"
#include "blespam.h"
#include "gps.h"
#include "lora.h"
#include "oui.h"
#include "phantom.h"
#include "radio.h"
#include "sdr.h"
#include "speaker.h"
#include "storage.h"

namespace ui {
bool g_portrait = false;
bool g_flip = false;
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
uint8_t g_uiBrt = 100;
char g_termText[TERM_TEXT_MAX + 1] = "SIGNAL INTELGO";
char g_termWork[TERM_TEXT_MAX + 1] = "SIGNAL INTELGO";
int g_mzHigh = 0;
int g_glHigh = 0;
bool g_loraChromeDirty = true;  // set on entry to a LoRa chart page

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

void saveIntSetting(const char* key, int value) {
    Preferences prefs;
    if (!prefs.begin("sigfield", false)) return;
    prefs.putInt(key, value);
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
    {"ARCADE", "GHOAZE maze and NEON RAID shooter with saved high scores"},
    {"LORA TOOLS", "sub-GHz spectrum, channel activity, capture, RSSI meter"},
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
    hashU32(h, phantom::active() ? 1u : 0u);
    hashU32(h, phantom::hits());
    return (int)(hashDone(h) & 0x7FFFFFFFu);
}

bool isShellTheme() {
    return g_theme == THEME_CLASSIC || g_theme == THEME_TERMINAL;
}

// Paints the four corner areas outside a rounded rectangle with col.
void clearRoundedCorners(int x, int y, int w, int h, int r, uint16_t col) {
    if (r * 2 > w) r = w / 2;
    if (r * 2 > h) r = h / 2;
    if (r <= 0) return;
    for (int dy = 0; dy < r; dy++) {
        const int v = r - dy;
        const int dx = r - (int)floorf(sqrtf((float)(r * r - v * v)));
        if (dx > 0) {
            tft.fillRect(x, y + dy, dx, 1, col);
            tft.fillRect(x + w - dx, y + dy, dx, 1, col);
        }
    }
    for (int dy = 0; dy < r; dy++) {
        const int v = dy + 1;
        const int dx = r - (int)floorf(sqrtf((float)(r * r - v * v)));
        if (dx > 0) {
            tft.fillRect(x, y + h - r + dy, dx, 1, col);
            tft.fillRect(x + w - dx, y + h - r + dy, dx, 1, col);
        }
    }
}

void drawHeader(const UiView& v) {
    const int hx = headX();
    // Full-width bar: square top corners, clean rounded bottom corners.
    const int hr = 10;
    tft.fillRect(0, 0, screenW(), HEAD_H, BG);
    tft.fillRect(0, 0, screenW(), HEAD_H - hr, HEAD);
    tft.fillRoundRect(0, HEAD_H - 2 * hr, screenW(), 2 * hr, hr, HEAD);
    // Draw the rounded outline, then erase its top half and redraw the sides
    // so only the bottom corners are rounded.
    tft.drawRoundRect(0, HEAD_H - 2 * hr, screenW(), 2 * hr, hr, EDGE);
    tft.fillRect(0, HEAD_H - 2 * hr, screenW(), hr - 1, HEAD);
    tft.drawFastVLine(0, 0, HEAD_H - hr, EDGE);
    tft.drawFastVLine(screenW() - 1, 0, HEAD_H - hr, EDGE);
    text(2, hx + 8, HEAD_Y + (HEAD_H - 16) / 2, HEAD_FG, HEAD, "SIGNAL INTELGO");

    // Battery level at the top right: percent plus a small battery icon.
    const int rEdge = screenW() - 8;
    const int pct = v.batteryPct;
    const uint16_t battCol = pct < 0 ? DIM : (pct > 30 ? GREEN : (pct > 15 ? AMBER : RED));
    char pctText[8];
    if (pct < 0) snprintf(pctText, sizeof pctText, "--");
    else snprintf(pctText, sizeof pctText, "%d%%", pct);
    const int iconW = 24;
    const int iconH = 13;
    const int iconX = rEdge - 34 - 4 - iconW;
    const int iconY = HEAD_Y + (HEAD_H - iconH) / 2;
    textRight(1, rEdge, HEAD_Y + (HEAD_H - 8) / 2, battCol, HEAD, pctText);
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
        textRight(1, iconX - 4, HEAD_Y + (HEAD_H - 8) / 2, AMBER, HEAD, hits);
    }

    if (v.hostSeen && !phantom::active()) {
        textRight(1, iconX - 4, HEAD_Y + (HEAD_H - 8) / 2, GREEN, HEAD, "USB");
    }
}

void drawChip(int i, int filter) {
    const char* names[CHIP_COUNT] = {"ALL", "AP", "BLE"};
    const int aps = radio::wifiCount();
    const int counts[CHIP_COUNT] = {aps + radio::bleCount(), aps, radio::bleCount()};
    const int x = CHIP_X0 + i * chipPitch();
    const int cw = chipWAt(i);
    const bool on = (filter == i);
    const uint16_t fill = on ? ACCENT : PANEL;
    clearRoundedCorners(x, CHIP_Y, cw, CHIP_H, 11, BG);
    tft.fillRoundRect(x, CHIP_Y, cw, CHIP_H, 11, fill);
    char s[20];
    snprintf(s, sizeof s, "%s %d", names[i], counts[i]);
    textCenter(2, x + cw / 2, CHIP_Y + CHIP_H / 2, on ? ACCENT_FG : FG, fill, s);
    tft.drawRoundRect(x, CHIP_Y, cw, CHIP_H, 11, on ? ACCENT : EDGE);
}

void drawPanel(int y, int h) {
    clearRoundedCorners(PANEL_X, y, panelW(), h, PANEL_R, BG);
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

// Rounded panel for the ESP-SDR page.
void drawBezelPanel(int x, int y, int w, int h, int rTop, int rBot, uint16_t fill, uint16_t edge) {
    (void)rBot;
    int r = rTop;
    if (r * 2 > w) r = w / 2;
    if (r * 2 > h) r = h / 2;
    tft.fillRect(x, y, w, h, BG);
    tft.fillRoundRect(x, y, w, h, r, fill);
    tft.drawRoundRect(x, y, w, h, r, edge);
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
    const int x = footX(slot);
    const int w = footSlotW(slot);
    const uint16_t fill =
        (btn.state == BTN_PRIMARY) ? ACCENT : ((btn.state == BTN_NORMAL) ? HEAD : PANEL);
    const uint16_t border =
        (g_theme == THEME_CLASSIC)
            ? EDGE
            : ((btn.state == BTN_PRIMARY) ? ACCENT : ((btn.state == BTN_NORMAL) ? EDGE : HEAD));
    const uint16_t fg = (btn.state == BTN_DIM) ? DIM
                        : ((btn.state == BTN_PRIMARY) ? ACCENT_FG : HEAD_FG);
    clearRoundedCorners(x, footY(), w, FOOT_H, 11, BG);
    tft.fillRoundRect(x, footY(), w, FOOT_H, 11, fill);
    const int len = (int)strlen(btn.label);
    const int font = len <= w / 8 ? 2 : 1;
    textCenter(font, x + w / 2, footY() + FOOT_H / 2, fg, fill, btn.label);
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
    const int len = (int)strlen(label);
    const int font = len <= (w - 8) / 8 ? 2 : 1;
    textCenter(font, x + w / 2, y + h / 2, fg, fill, label);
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
        // One bottom row: MAIN (gold) and the zoom label. PWR toggles HOLD.
        static const char* const kZoomLabels[SDR_ZOOM_COUNT] = {"Z 16M", "Z 8M", "Z 4M", "Z 2M"};
        int zoom = v.sdrZoom;
        if (zoom < 0 || zoom >= SDR_ZOOM_COUNT) zoom = 0;
        if (slot == 0) return FooterButton("MAIN", BTN_PRIMARY);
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

    if (v.screen == UI_LORA) {
        if (slot == 0) return FooterButton("PLAY", BTN_PRIMARY);
        return FooterButton("BACK", BTN_NORMAL);
    }

    if (v.screen == UI_LORA_SPECTRUM) {
        static const char* const kSpanLabels[lora::SPEC_SPAN_COUNT] = {"SPAN 80M", "SPAN 40M",
                                                                      "SPAN 16M", "SPAN 4M"};
        int idx = v.loraSpan;
        if (idx < 0 || idx >= lora::SPEC_SPAN_COUNT) idx = 0;
        if (slot == 0) return FooterButton("MAIN", BTN_PRIMARY);
        if (slot == 1) return FooterButton(kSpanLabels[idx], BTN_NORMAL);
        return FooterButton(v.loraHold ? "HOLD" : "LIVE", BTN_NORMAL);
    }

    if (v.screen == UI_LORA_ACTIVITY) {
        if (slot == 0) return FooterButton("MAIN", BTN_PRIMARY);
        if (slot == 1) return FooterButton(v.loraCadBand ? "BAND 915" : "BAND 868", BTN_NORMAL);
        if (slot == 2) return FooterButton(lora::cadSfName(v.loraCadSf), BTN_NORMAL);
        return FooterButton("RESET", BTN_NORMAL);
    }

    if (v.screen == UI_LORA_CAPTURE) {
        static const char* const kPresetLabels[lora::CAP_PRESET_COUNT] = {
            "PRESET 1", "PRESET 2", "PRESET 3", "PRESET 4",
            "PRESET 5", "PRESET 6", "PRESET 7", "PRESET 8"};
        static const char* const kSyncLabels[lora::CAP_SYNC_COUNT] = {"SYNC 12", "SYNC 34", "SYNC 2B"};
        int p = v.loraCapPreset;
        if (p < 0 || p >= lora::CAP_PRESET_COUNT) p = 0;
        int s = v.loraCapSync;
        if (s < 0 || s >= lora::CAP_SYNC_COUNT) s = 0;
        if (slot == 0) return FooterButton("MAIN", BTN_PRIMARY);
        if (slot == 1) return FooterButton(kPresetLabels[p], BTN_NORMAL);
        if (slot == 2) return FooterButton(kSyncLabels[s], BTN_NORMAL);
        return FooterButton("CLEAR", BTN_NORMAL);
    }

    if (v.screen == UI_LORA_METER) {
        if (slot == 0) return FooterButton("MAIN", BTN_PRIMARY);
        return FooterButton("RESET", BTN_NORMAL);
    }

    if (v.screen == UI_PREFS) {
        if (slot == 0) return FooterButton("BACK", BTN_PRIMARY);
        return FooterButton("LIST", BTN_NORMAL);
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
    snprintf(rows[n++].value, 44, "Attaky Mesh Deck Pager 1W 6X");
    rows[n].label = "RADIOS";
    snprintf(rows[n++].value, 44, "%d AP / %d BLE", radio::wifiCount(), radio::bleCount());
    rows[n].label = "GPS";
    gps::summary(rows[n].value, 44);
    n++;
    rows[n].label = "TOUCH";
    snprintf(rows[n++].value, 44, "FT6636 %s", v.touchOk ? "ok" : "absent");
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
    snprintf(rows[n++].value, 44, "%s", storage::sdReady() ? storage::sdLabel() : "not found");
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
    int scanBar;
    uint32_t enumHash;
    uint32_t auxHash;
    int footCount;
    int8_t emptyState;
    uint32_t settingsState;
    FooterButton foot[FOOT_MAX];

    Prev() : screen(-1), headerState(-1), detailHash(0), huntHash(0), scanBar(-2), enumHash(0),
             auxHash(0), footCount(0), emptyState(-1), settingsState(0) {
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
    const int sy = settingFlipY();
    text(1, lx, settingLabelY(2), DIM, PANEL, "FLIP");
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
    // Redraw only when a setting changes. Scans set g_dirty often; a full
    // repaint on every scan step makes the page flash.
    uint32_t state = HASH_SEED;
    hashU32(state, (uint32_t)g_theme);
    hashU32(state, g_portrait ? 1u : 0u);
    hashU32(state, g_flip ? 1u : 0u);
    hashU32(state, (uint32_t)g_uiBrt);
    hashU32(state, (uint32_t)screenW());
    hashU32(state, (uint32_t)screenH());
    state = hashDone(state);
    if (state != g_prev.settingsState) {
        drawPrefs(v);
        g_prev.settingsState = state;
    }
}

// Setup menu: one SETTINGS button opens Theme, Orientation, Flip 180, Sound
// and Brightness. TOOLS, STATUS and ARCADE stay one tap away.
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
               "THEME  ORIENT  FLIP  BRIGHT");
    tft.drawRoundRect(sx, sy, sw, sh, 12, ACCENT);

    const int cw = setupCellW();
    const int ch = setupGridH();
    static const char* const kCell[2] = {"TOOLS", "STATUS"};
    for (int i = 0; i < 2; i++) {
        const int bx = setupGridX(i);
        const int by = setupGridY(0);
        tft.fillRoundRect(bx, by, cw, ch, 12, HEAD);
        textCenter(2, bx + cw / 2, by + ch / 2, HEAD_FG, HEAD, kCell[i]);
        tft.drawRoundRect(bx, by, cw, ch, 12, EDGE);
    }
    const int gx = setupGridX(0);
    const int gy = setupGridY(1);
    const int gw = settingsCtlW();
    tft.fillRoundRect(gx, gy, gw, ch, 12, HEAD);
    textCenter(2, gx + gw / 2, gy + ch / 2, HEAD_FG, HEAD, "ARCADE");
    tft.drawRoundRect(gx, gy, gw, ch, 12, EDGE);
}

void renderSettings(const UiView& v) {
    // Static menu: redraw only on entry, theme or orientation change. Scans
    // set g_dirty often; a full repaint on every scan step makes it flash.
    uint32_t state = HASH_SEED;
    hashU32(state, (uint32_t)g_theme);
    hashU32(state, g_portrait ? 1u : 0u);
    hashU32(state, g_flip ? 1u : 0u);
    hashU32(state, (uint32_t)screenW());
    hashU32(state, (uint32_t)screenH());
    state = hashDone(state);
    if (state != g_prev.settingsState) {
        drawSettings(v);
        g_prev.settingsState = state;
    }
}

void drawAuxRow(int row, const char* tag, uint16_t tagCol, const char* title, uint16_t titleCol,
                const char* sub, uint16_t subCol, const char* right, uint16_t rightCol,
                bool selected, int listY, int pitch);

void drawGames(const UiView& v) {
    const int sel = v.toolSel == 1 ? 1 : 0;
    char h1[16], h2[16];
    snprintf(h1, sizeof h1, "HI %d", g_mzHigh);
    snprintf(h2, sizeof h2, "HI %d", g_glHigh);
    drawAuxRow(0, "1", HEAD, "GHOAZE", FG,
               "cyber maze: eat data bits, dodge 3 security bots", DIM,
               h1, GREEN, sel == 0, toolsRowY0(), toolsRowPitch());
    drawAuxRow(1, "2", PURPLE, "NEON RAID", FG,
               "hacker space shooter: blast the ICE swarm", DIM,
               h2, GREEN, sel == 1, toolsRowY0(), toolsRowPitch());
    text(1, ROW_X + 4, toolsRowY0() + 2 * toolsRowPitch() + 6, DIM, PANEL,
         "UP/DOWN: SELECT   TAP OR PLAY: START");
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
    bool hold;
    bool listen;
    bool audioBad;
    int8_t batt;
};
SdrChromeState g_sdrChrome = {};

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

void invalidateSdrDraw() {
    g_sdrRowGen++;
    g_sdrSpecGen = 0xFFFFFFFFu;
    g_sdrWaterGen = 0xFFFFFFFFu;
    g_sdrWaterCleared = false;
    g_sdrChromeValid = false;
    g_sdrSpecErrShown = false;
    g_sdrWaterErrShown = false;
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
    return screen == UI_TOOLS || screen == UI_GAMES || screen == UI_LORA ||
           screen == UI_CHANNELS || screen == UI_PROBES ||
           screen == UI_WPS || screen == UI_SECURITY || screen == UI_ALERTS ||
           screen == UI_PHANTOM || screen == UI_PACKETMON || screen == UI_SPAM ||
           screen == UI_BLEWATCH || screen == UI_HIDDEN || screen == UI_CLIENTS ||
           screen == UI_OPENAPS || screen == UI_TWINS || screen == UI_TERMEDIT ||
           screen == UI_BLEPHANTOM;
}

const char* auxTitle(int screen) {
    switch (screen) {
        case UI_TOOLS: return "";
        case UI_GAMES: return "ARCADE";
        case UI_LORA: return "LORA TOOLS";
        case UI_LORA_SPECTRUM: return "LORA SPECTRUM";
        case UI_LORA_ACTIVITY: return "LORA ACTIVITY";
        case UI_LORA_CAPTURE: return "LORA CAPTURE";
        case UI_LORA_METER: return "LORA METER";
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
        hashU32(h, (uint32_t)g_mzHigh);
        hashU32(h, (uint32_t)g_glHigh);
    } else if (v.screen == UI_LORA) {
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
        if (idx == 1) {
            snprintf(sub, sizeof sub, "test AP + portal: %s", phantom::active() ? "ON" : "OFF");
        } else if (idx == 9) {
            const uint8_t mode = radio::streamMode();
            snprintf(sub, sizeof sub, "USB capture: %s", mode == 1 ? "PCAP ON" : (mode == 2 ? "HEX ON" : "OFF"));
        } else if (idx == 11) {
            snprintf(sub, sizeof sub, "test adverts: %s",
                     blespam::isRunning() ? blespam::modeName(blespam::mode()) : "OFF");
        } else if (idx == 17) {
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
                             g_sdrChrome.hold != (bool)v.sdrHold ||
                             g_sdrChrome.listen != (bool)v.sdrListen ||
                             g_sdrChrome.audioBad != (bool)v.sdrAudioBad ||
                             g_sdrChrome.batt != (int8_t)v.batteryPct ||
                             g_sdrChrome.soundLvl != soundLvl;
    char buf[40];
    if (chromeDirty) {
        // Top row: frequency left, battery icon + percent right. LIVE/HOLD/AUDIO
        // sits on a small second line under it.
        const int hx0 = PANEL_X + 32;
        const int rEdge = PANEL_X + panelW() - (g_portrait ? 30 : 10);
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
            text(1, hx0, iy + 20, RED, PANEL, "NO SOUND");
        } else if (v.sdrListen && soundLvl == 0) {
            text(1, hx0, iy + 20, AMBER, PANEL, "SOUND OFF");
        } else if (v.sdrListen) {
            snprintf(buf, sizeof buf, "AUDIO %dM%s", span, v.sdrHold ? " H" : "");
            text(1, hx0, iy + 20, GREEN, PANEL, buf);
        } else {
            snprintf(buf, sizeof buf, "%s  %dMHz", v.sdrHold ? "HOLD" : "LIVE", span);
            text(1, hx0, iy + 20, v.sdrHold ? AMBER : GREEN, PANEL, buf);
        }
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
    const float f0 = (float)mhz - (float)span / 2.0f;
    const float f1 = (float)mhz + (float)span / 2.0f;
    float tickStep = 1.0f, tickMinor = 0.2f;
    sdrTickStep(span, sw, tickStep, tickMinor);
    const int tick0 = (int)ceilf(f0 / tickMinor);
    const int tick1 = (int)floorf(f1 / tickMinor + 0.0001f);

    // --- Frequency axis between spectrum and waterfall (static per state) ---
    const int ay = sy + sh + 1;
    const int ah = wy - ay;
    if (chromeDirty) {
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
        g_sdrChrome.freq = (uint16_t)mhz;
        g_sdrChrome.zoom = (uint8_t)zoom;
        g_sdrChrome.soundLvl = soundLvl;
        g_sdrChrome.hold = v.sdrHold;
        g_sdrChrome.listen = v.sdrListen;
        g_sdrChrome.audioBad = v.sdrAudioBad;
        g_sdrChrome.batt = (int8_t)v.batteryPct;
        g_sdrChromeValid = true;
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
    if (chromeDirty || specPushed) {
        clearRoundedCorners(sx, sy, sw, sh, 9, PANEL);
        tft.drawRoundRect(sx, sy, sw, sh, 9, kBorder);
    }
    if (!haveTrace && g_sdrError && !g_sdrSpecErrShown) {
        text(1, sx + 8, sy + sh / 2 - 4, DIM, kSpecBg, "capture failed");
        g_sdrSpecErrShown = true;
    }

    // --- Waterfall (newest row at the top, peak-pooled like paintRows) ---
    if (!g_sdrWaterCleared) {
        tft.fillRect(sx, wy, sw, wh, kWaterBg);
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
        tft.fillRect(sx + 4, wy + 4, 72, 8, kWaterBg);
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
                for (int px = 0; px < sw; px++) {
                    const int val = sdrZoomedVal(row, px, sw, start, vis);
                    uint16_t col = g_sdrLut[sdrPaletteIndex(val)];
                    // pushImage writes raw uint16 bytes; store big-endian for ST7789.
                    col = (uint16_t)((col >> 8) | (col << 8));
                    for (int dy = 0; dy < rowPx; dy++) {
                        g_sdrStrip[(rr * rowPx + dy) * sw + px] = col;
                    }
                }
            }
            tft.pushImage(sx, wy + r0 * rowPx, sw, stripH, g_sdrStrip);
        }
        g_sdrWaterGen = g_sdrRowGen;
        waterPushed = true;
    }
    if (chromeDirty || waterPushed) {
        clearRoundedCorners(sx, wy, sw, wh, 9, PANEL);
        tft.drawRoundRect(sx, wy, sw, wh, 9, kBorder);
    }
    if (g_sdrError && !g_sdrWaterErrShown) {
        text(1, sx + 4, wy + 4, RED, kWaterBg, "NO CAPTURE");
        g_sdrWaterErrShown = true;
    }
}

void renderSdr(const UiView& v) {
    int mhz = v.sdrFreqMhz;
    if (mhz < SDR_FREQ_MIN) mhz = SDR_FREQ_MIN;
    if (mhz > SDR_FREQ_MAX) mhz = SDR_FREQ_MAX;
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

// --- LoRa RF tools: sub-GHz spectrum, channel activity, capture and meter ---

int loraDbmY(int dbm, int cy, int ch) {
    const int top = -40;
    const int bottom = -120;
    if (dbm < bottom) dbm = bottom;
    if (dbm > top) dbm = top;
    return cy + (top - dbm) * (ch - 1) / (top - bottom);
}

void drawLoraMenu(const UiView& v) {
    const int sel = v.toolSel < 0 ? 0 : (v.toolSel > 3 ? 3 : v.toolSel);
    drawAuxRow(0, "1", HEAD, "SPECTRUM", FG, "850-930 MHz sweep, peak hold, span + hold", DIM,
               nullptr, DIM, sel == 0, toolsRowY0(), toolsRowPitch());
    drawAuxRow(1, "2", HEAD, "ACTIVITY", FG, "LoRa preamble (CAD) scan: 868 or 915 band", DIM,
               nullptr, DIM, sel == 1, toolsRowY0(), toolsRowPitch());
    drawAuxRow(2, "3", HEAD, "CAPTURE", FG, "raw LoRa frames: RSSI, SNR, length, payload", DIM,
               nullptr, DIM, sel == 2, toolsRowY0(), toolsRowPitch());
    drawAuxRow(3, "4", HEAD, "METER", FG, "live RSSI on one frequency, peak and average", DIM,
               nullptr, DIM, sel == 3, toolsRowY0(), toolsRowPitch());
    text(1, ROW_X + 4, toolsRowY0() + 4 * toolsRowPitch() + 6, DIM, PANEL,
         "UP/DOWN: SELECT   TAP OR PLAY: START");
}

void drawLoraSpectrum(const UiView& v) {
    static int chromeScreen = -1;
    static uint32_t chromeKey = 0;
    if (g_loraChromeDirty) {
        chromeScreen = -1;
        chromeKey = 0;
    }
    const uint32_t center = v.loraSpecKhz;
    int spanIdx = v.loraSpan;
    if (spanIdx < 0 || spanIdx >= lora::SPEC_SPAN_COUNT) spanIdx = 0;
    const uint32_t spanKhz = (uint32_t)lora::specSpanKhz(spanIdx);
    const int cx = loraChartX(), cw = loraChartW(), cy = loraChartY(), ch = loraChartH();
    const int iy = loraInfoY();
    const bool ready = lora::ready();
    const int8_t* bins = lora::specBins();
    const int8_t* hold = lora::specPeakHold();

    uint32_t key = HASH_SEED;
    hashU32(key, center);
    hashU32(key, spanKhz);
    hashU32(key, ready ? 1u : 0u);
    key = hashDone(key);
    if (chromeScreen != v.screen || chromeKey != key) {
        chromeScreen = v.screen;
        chromeKey = key;
        tft.fillRect(PANEL_X + 2, cy - 4, panelW() - 4, ch + 20, PANEL);
        // dB axis labels.
        static const int kDbm[5] = {-40, -60, -80, -100, -120};
        for (int i = 0; i < 5; i++) {
            const int y = loraDbmY(kDbm[i], cy, ch);
            char b[8];
            snprintf(b, sizeof b, "%d", kDbm[i]);
            textRight(1, cx - 3, y - 4, DIM, PANEL, b);
        }
        // Frequency labels: left, centre and right of the span.
        const float f0 = (float)center - (float)spanKhz * 0.5f +
                         (float)spanKhz / (float)lora::SPEC_BINS * 0.5f;
        const float f1 = (float)center + (float)spanKhz * 0.5f -
                         (float)spanKhz / (float)lora::SPEC_BINS * 0.5f;
        const int dec = spanKhz <= 16000 ? 1 : 0;
        const int ly = cy + ch + 3;
        char b[16];
        snprintf(b, sizeof b, "%.*f", dec, f0 / 1000.0f);
        text(1, cx, ly, DIM, PANEL, b);
        snprintf(b, sizeof b, "%.*f", dec, (float)center / 1000.0f);
        textCenter(1, cx + cw / 2, ly + 4, DIM, PANEL, b);
        snprintf(b, sizeof b, "%.*f", dec, f1 / 1000.0f);
        textRight(1, cx + cw, ly, DIM, PANEL, b);
        tft.fillRect(cx, cy, cw, ch, PANEL);
        tft.drawRect(cx - 1, cy - 1, cw + 2, ch + 2, EDGE);
    }

    // Info lines every refresh.
    char l1[40], l2[40];
    tft.fillRect(PANEL_X + 4, iy, panelW() - 8, 36, PANEL);
    snprintf(l1, sizeof l1, "%lu.%03lu MHz", (unsigned long)(center / 1000),
             (unsigned long)(center % 1000));
    text(2, PANEL_X + 8, iy, FG, PANEL, l1);
    snprintf(l1, sizeof l1, "%luM %s", (unsigned long)(spanKhz / 1000), v.loraHold ? "HOLD" : "LIVE");
    textRight(1, PANEL_X + panelW() - 8, iy + 5, v.loraHold ? AMBER : GREEN, PANEL, l1);
    if (!ready) {
        text(1, PANEL_X + 8, iy + 18, RED, PANEL, "SX1262 NOT FOUND");
    } else if (lora::specSweeps() == 0) {
        snprintf(l2, sizeof l2, "sweeping %u%%", (unsigned)lora::specProgress());
        text(1, PANEL_X + 8, iy + 18, DIM, PANEL, l2);
    } else if (v.loraMarker >= 0 && v.loraMarker < lora::SPEC_BINS) {
        const float khz = (float)center + ((float)v.loraMarker - (float)(lora::SPEC_BINS - 1) * 0.5f) *
                                             (float)spanKhz / (float)lora::SPEC_BINS;
        snprintf(l2, sizeof l2, "MKR %d @ %.2f", (int)bins[v.loraMarker], khz / 1000.0f);
        text(1, PANEL_X + 8, iy + 18, ACCENT, PANEL, l2);
        snprintf(l2, sizeof l2, "PK %d", (int)lora::specPeakDbm());
        textRight(1, PANEL_X + panelW() - 8, iy + 18, AMBER, PANEL, l2);
    } else {
        snprintf(l2, sizeof l2, "PK %d @ %.2f", (int)lora::specPeakDbm(),
                 (float)lora::specPeakKhz() / 1000.0f);
        text(1, PANEL_X + 8, iy + 18, FG, PANEL, l2);
        snprintf(l2, sizeof l2, "AVG %d", (int)lora::specAvgDbm());
        textRight(1, PANEL_X + panelW() - 8, iy + 18, DIM, PANEL, l2);
    }

    // Trace: each bin column is cleared above and filled from its level down.
    if (ready) {
        for (int i = 0; i < lora::SPEC_BINS; i++) {
            const int x0 = cx + i * cw / lora::SPEC_BINS;
            int x1 = cx + (i + 1) * cw / lora::SPEC_BINS;
            if (x1 <= x0) x1 = x0 + 1;
            const int y = loraDbmY(bins[i], cy, ch);
            if (y > cy) tft.fillRect(x0, cy, x1 - x0, y - cy, PANEL);
            tft.fillRect(x0, y, x1 - x0, cy + ch - y, GREEN);
            const int hy = loraDbmY(hold[i], cy, ch);
            if (hold[i] > -127) tft.fillRect(x0, hy, x1 - x0, 1, AMBER);
        }
        if (v.loraMarker >= 0 && v.loraMarker < lora::SPEC_BINS) {
            const int mx = cx + (int)v.loraMarker * cw / lora::SPEC_BINS;
            tft.drawFastVLine(mx, cy, ch, ACCENT);
        }
    } else {
        tft.fillRect(cx, cy, cw, ch, PANEL);
    }
    tft.drawRect(cx - 1, cy - 1, cw + 2, ch + 2, EDGE);
    g_loraChromeDirty = false;
}

void drawLoraActivity(const UiView& v) {
    static int chromeScreen = -1;
    static uint32_t chromeKey = 0;
    if (g_loraChromeDirty) {
        chromeScreen = -1;
        chromeKey = 0;
    }
    int band = v.loraCadBand ? 1 : 0;
    int sfIdx = v.loraCadSf;
    if (sfIdx < 0 || sfIdx >= lora::CAD_SF_COUNT) sfIdx = 0;
    const int nch = lora::cadBandChannels(band);
    const uint32_t start = lora::cadBandStartKhz(band);
    const uint32_t step = lora::cadBandStepKhz(band);
    const int iy = loraInfoY();
    const bool ready = lora::ready();
    const int cx = PANEL_X + 10;
    const int cw = panelW() - 20;
    const int cy = LIST_PANEL_Y + 46;
    const int bottom = footY() - 18;
    const int chH = bottom - cy;

    uint32_t key = HASH_SEED;
    hashU32(key, (uint32_t)band);
    hashU32(key, (uint32_t)sfIdx);
    hashU32(key, ready ? 1u : 0u);
    key = hashDone(key);
    if (chromeScreen != v.screen || chromeKey != key) {
        chromeScreen = v.screen;
        chromeKey = key;
        tft.fillRect(PANEL_X + 2, cy - 4, panelW() - 4, chH + 20, PANEL);
        int lastEnd = -1000;
        for (int i = 0; i < nch; i++) {
            const uint32_t f = start + (uint32_t)i * step;
            if (f % 1000 != 0) continue;
            const int x = cx + i * cw / nch;
            if (x < lastEnd + 4) continue;
            char b[8];
            snprintf(b, sizeof b, "%lu", (unsigned long)(f / 1000));
            const int tw = (int)strlen(b) * 6;
            int tx = x - tw / 2;
            if (tx < cx) tx = cx;
            if (tx + tw > cx + cw) tx = cx + cw - tw;
            text(1, tx, bottom + 3, DIM, PANEL, b);
            lastEnd = tx + tw;
        }
        tft.fillRect(cx - 1, cy, cw + 2, chH, PANEL);
    }

    char b[48];
    tft.fillRect(PANEL_X + 4, iy, panelW() - 8, 36, PANEL);
    snprintf(b, sizeof b, "%s MHz band", lora::cadBandName(band));
    text(2, PANEL_X + 8, iy, FG, PANEL, b);
    snprintf(b, sizeof b, "%d ch  %s", nch, lora::cadSfName(sfIdx));
    textRight(1, PANEL_X + panelW() - 8, iy + 5, FG, PANEL, b);
    if (!ready) {
        text(1, PANEL_X + 8, iy + 18, RED, PANEL, "SX1262 NOT FOUND");
    } else {
        snprintf(b, sizeof b, "PASS %lu  HITS %lu", (unsigned long)lora::cadPasses(),
                 (unsigned long)lora::cadHitsTotal());
        text(1, PANEL_X + 8, iy + 18, FG, PANEL, b);
        const int cur = lora::cadChannel();
        if (cur >= 0) {
            const uint32_t f = start + (uint32_t)cur * step;
            snprintf(b, sizeof b, "SCAN %.2f", (float)f / 1000.0f);
            textRight(1, PANEL_X + panelW() - 8, iy + 18, ACCENT, PANEL, b);
        }
    }

    if (ready) {
        const int hitMax = lora::cadHitMax();
        for (int i = 0; i < nch; i++) {
            const int x0 = cx + i * cw / nch;
            int x1 = cx + (i + 1) * cw / nch;
            if (x1 <= x0) x1 = x0 + 1;
            const int hits = lora::cadHit(i);
            tft.fillRect(x0, cy, x1 - x0, chH, PANEL);
            if (hits > 0) {
                int h = chH / 2 + (chH / 2) * hits / (hitMax > 0 ? hitMax : 1);
                if (h > chH) h = chH;
                const uint16_t col = (hits == hitMax && hits >= 2) ? AMBER : GREEN;
                tft.fillRect(x0 + 1, cy + chH - h, (x1 - x0) - 1, h, col);
            } else {
                tft.fillRect(x0, cy + chH - 1, (x1 - x0), 1, EDGE);
            }
        }
        const int cur = lora::cadChannel();
        if (cur >= 0 && cur < nch) {
            const int x0 = cx + cur * cw / nch;
            int x1 = cx + (cur + 1) * cw / nch;
            if (x1 <= x0) x1 = x0 + 1;
            tft.fillRect(x0, bottom - 2, x1 - x0, 2, ACCENT);
        }
    } else {
        tft.fillRect(cx, cy, cw, chH, PANEL);
    }
    tft.drawRect(cx - 1, cy - 1, cw + 2, chH + 1, EDGE);
    g_loraChromeDirty = false;
}

// SNR in tenths of a dB with its sign, e.g. 75 -> "7.5", -5 -> "-0.5".
void snrText(int16_t snr10, char* buf, size_t n) {
    const int a = snr10 < 0 ? -(int)snr10 : (int)snr10;
    snprintf(buf, n, "%s%d.%d", snr10 < 0 ? "-" : "", a / 10, a % 10);
}

void drawLoraCapture(const UiView& v) {
    const int x = PANEL_X + 8;
    const int w = panelW() - 16;
    int y = LIST_PANEL_Y + 4;
    const bool ready = lora::ready();
    const lora::CapPreset& pr = lora::capPreset(v.loraCapPreset);
    char b[80];
    tft.fillRect(PANEL_X + 2, LIST_PANEL_Y + 2, panelW() - 4, listPanelH() - 4, PANEL);
    snprintf(b, sizeof b, "P%d %.3f MHz  SF%u  BW%u", (int)v.loraCapPreset + 1,
             (double)pr.freqKhz / 1000.0, (unsigned)pr.sf, (unsigned)pr.bwKhz);
    text(1, x, y, FG, PANEL, b);
    y += 11;
    snprintf(b, sizeof b, "CR4/%u  SYNC %s  CRC off", (unsigned)pr.cr,
             lora::capSyncName(v.loraCapSync));
    text(1, x, y, DIM, PANEL, b);
    y += 11;
    if (!ready) {
        text(1, x, y + 4, RED, PANEL, "SX1262 NOT FOUND");
        return;
    }
    const lora::CapPacket* p = lora::capNewest();
    snprintf(b, sizeof b, "PKT %lu  %s", (unsigned long)lora::capCount(), p ? "" : "listening...");
    text(1, x, y, FG, PANEL, b);
    if (p != nullptr) {
        char snr[10];
        snrText(p->snr10, snr, sizeof snr);
        snprintf(b, sizeof b, "RSSI %d  SNR %s  LEN %u", (int)p->rssi, snr, (unsigned)p->len);
        textRight(1, x + w, y, FG, PANEL, b);
    }
    y += 12;
    if (p != nullptr) {
        static const char* kHex = "0123456789abcdef";
        char hex[3 * lora::CAP_DATA + 1];
        size_t pos = 0;
        for (int i = 0; i < p->stored && pos + 2 < sizeof hex; i++) {
            hex[pos++] = kHex[p->data[i] >> 4];
            hex[pos++] = kHex[p->data[i] & 0x0F];
        }
        hex[pos] = '\0';
        char asc[lora::CAP_DATA + 1];
        for (int i = 0; i < p->stored; i++) {
            const uint8_t c = p->data[i];
            asc[i] = (c >= 32 && c < 127) ? (char)c : '.';
        }
        asc[p->stored] = '\0';
        const int hexChars = w / 6;
        int li = 0;
        for (size_t off = 0; off < pos && li < 2; off += (size_t)hexChars, li++) {
            char seg[64];
            copyClip(seg, sizeof seg, hex + off, (size_t)hexChars);
            text(1, x, y, GREEN, PANEL, seg);
            y += 9;
        }
        text(1, x, y, DIM, PANEL, asc);
        y += 12;
    } else {
        y += 2;
    }
    const int n = lora::capLogCount();
    if (n > 0) {
        text(1, x, y, DIM, PANEL, "RECENT");
        y += 10;
        const int maxLines = (footY() - 4 - y) / 9;
        const int shown = n < maxLines ? n : maxLines;
        static const char* kHex2 = "0123456789abcdef";
        for (int i = 0; i < shown; i++) {
            const lora::CapPacket* e = lora::capLogAt(i);
            if (e == nullptr) break;
            char hx[9];
            int k = 0;
            for (int j = 0; j < e->stored && k < 8; j++) {
                hx[k++] = kHex2[e->data[j] >> 4];
                hx[k++] = kHex2[e->data[j] & 0x0F];
            }
            hx[k] = '\0';
            char snr[10];
            snrText(e->snr10, snr, sizeof snr);
            snprintf(b, sizeof b, "%d  %d %s L%u %s", i + 1, (int)e->rssi, snr,
                     (unsigned)e->len, hx);
            text(1, x, y, i == 0 ? FG : DIM, PANEL, b);
            y += 9;
        }
    }
}

void drawLoraMeter(const UiView& v) {
    const int x = PANEL_X + 8;
    const int w = panelW() - 16;
    const int y0 = LIST_PANEL_Y + 6;
    const bool ready = lora::ready();
    char b[48];
    tft.fillRect(PANEL_X + 2, y0, panelW() - 4, 24, PANEL);
    snprintf(b, sizeof b, "%lu.%03lu MHz", (unsigned long)(v.loraMeterKhz / 1000),
             (unsigned long)(v.loraMeterKhz % 1000));
    text(2, x, y0, FG, PANEL, b);
    const int cy1 = y0 + 28;
    const int bigH = 40;
    tft.fillRect(PANEL_X + 2, cy1, panelW() - 4, bigH, PANEL);
    if (!ready) {
        textCenter(2, screenW() / 2, cy1 + bigH / 2, RED, PANEL, "SX1262 NOT FOUND");
        return;
    }
    snprintf(b, sizeof b, "%d dBm", (int)lora::meterRssi());
    textCenter(4, screenW() / 2, cy1 + bigH / 2, FG, PANEL, b);
    const int barY = cy1 + bigH + 8;
    const int barH = 18;
    tft.fillRect(PANEL_X + 2, barY - 4, panelW() - 4, barH + 26, PANEL);
    tft.drawRoundRect(x, barY, w, barH, 5, EDGE);
    const int lo = -120;
    const int hi = -40;
    int val = lora::meterRssi();
    if (val < lo) val = lo;
    if (val > hi) val = hi;
    const int fillW = (w - 4) * (val - lo) / (hi - lo);
    if (fillW > 0) tft.fillRect(x + 2, barY + 2, fillW, barH - 4, val > -70 ? AMBER : GREEN);
    int peak = lora::meterPeak();
    if (peak < lo) peak = lo;
    if (peak > hi) peak = hi;
    const int px = x + 2 + (w - 4) * (peak - lo) / (hi - lo);
    tft.fillRect(px, barY - 2, 2, barH + 4, AMBER);
    text(1, x, barY + barH + 3, DIM, PANEL, "-120");
    textCenter(1, x + w / 2, barY + barH + 7, DIM, PANEL, "-80");
    textRight(1, x + w, barY + barH + 3, DIM, PANEL, "-40");
    const int sy = barY + barH + 20;
    snprintf(b, sizeof b, "PEAK %d  AVG %d  MIN %d", (int)lora::meterPeak(), (int)lora::meterAvg(),
             (int)lora::meterMin());
    text(1, x, sy, FG, PANEL, b);
}

void renderLoraTool(const UiView& v) {
    switch (v.screen) {
        case UI_LORA_SPECTRUM: drawLoraSpectrum(v); break;
        case UI_LORA_ACTIVITY: drawLoraActivity(v); break;
        case UI_LORA_CAPTURE: drawLoraCapture(v); break;
        case UI_LORA_METER: drawLoraMeter(v); break;
        default: break;
    }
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
        case UI_LORA: drawLoraMenu(v); break;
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
    (void)localY;
    return 0;
}

/** Fills the full-width header loading bar from percent [from] to [to]. */
void headerBarFill(int from, int to, uint16_t color) {
    if (to <= from) return;
    for (int row = 0; row < 3; row++) {
        const int local = HEAD_H - 4 + row;
        const int inset = headerBarInset(local);
        const int x0 = headX() + inset;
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
        tft.fillRect(0, footY() - 2, screenW(), screenH() - (footY() - 2), BG);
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

// --- GHOAZE: custom cyber mini maze game. Eat green data bits, dodge three
// security bots. One bot is a slow signal scanner: it stops to scan, and if
// the player is close, it spots the player and chases at full speed.
// A large EMP burst scrambles the bots for 6 s and lets the player eat them.
// Four server room layouts rotate per run. The maze has 6 rooms filled with
// server racks. After all 3 PCs are hacked, the PCs scramble to new corners,
// the map stays the same and the player keeps their position. Swipe or tap a
// direction to steer.
constexpr int MZ_W = 13;
constexpr int MZ_H = 15;
constexpr int MZ_GHOSTS = 3;
constexpr int MZ_STATIONS = 3;
constexpr int MZ_MAZES = 4;
// PC stations start in room corners: top-left, bottom-right, top-right.
int g_mzStnX[MZ_STATIONS] = {1, 11, 11};
int g_mzStnY[MZ_STATIONS] = {1, 13, 1};
constexpr int MZ_ROOMS = 6;
struct MzRoom {
    int x0, y0, x1, y1;
    const char* name;
};
// Six room pictures in a 2 x 3 grid that cover the whole maze.
const MzRoom kMzRooms[MZ_ROOMS] = {
    {0, 0, 6, 4, "SERVER LAB"},
    {7, 0, 12, 4, "RACK HALL"},
    {0, 5, 6, 9, "SWITCH BAY"},
    {7, 5, 12, 9, "MAIN HUB"},
    {0, 10, 6, 14, "CORE ROOM"},
    {7, 10, 12, 14, "VAULT"},
};
// Four server room layouts. Interior walls are server racks (R), so every
// room is lined with racks. Every layout keeps the start, bot and corner PC
// cells open.
const char* const kMazeRows[MZ_MAZES][MZ_H] = {
    {
        "#############",
        "#H.........H#",
        "#o..RRR.RR.o#",
        "#...R.R.....#",
        "#.RRR.R.RRR.#",
        "#.....R.....#",
        "#.RR..R..RR.#",
        "#.....R.....#",
        "#.RR..R..RR.#",
        "#.....R.....#",
        "#.RRR.R.RRR.#",
        "#...R.R.....#",
        "#o..RRR.RR.o#",
        "#S.........H#",
        "#############",
    },
    {
        "#############",
        "#H..R......H#",
        "#o.R.R.R.R.o#",
        "#..R........#",
        "#R.RRR.RRR.R#",
        "#...........#",
        "#R.RR.R.RR.R#",
        "#.....R.....#",
        "#R.RR.R.RR.R#",
        "#...........#",
        "#R.RRR.RRR.R#",
        "#..R........#",
        "#o.R.R.R.R.o#",
        "#H..R......H#",
        "#############",
    },
    {
        "#############",
        "#H.........H#",
        "#oR.RRR.R.Ro#",
        "#...R.......#",
        "#.R.R.R.R.R.#",
        "#...R...R...#",
        "#.RRR.R.RRR.#",
        "#S....R.....#",
        "#.RRR.R.RRR.#",
        "#...R...R...#",
        "#.R.R.R.R.R.#",
        "#...R.......#",
        "#oR.RRR.R.Ro#",
        "#H.........H#",
        "#############",
    },
    {
        "#############",
        "#H.R..R..R.H#",
        "#..RR.R.RR..#",
        "#..R..R.....#",
        "#.RR.RRR.R..#",
        "#....R.R....#",
        "#.R..R.R..R.#",
        "#R...R.R...R#",
        "#.R..R.R..R.#",
        "#....R.R....#",
        "#..RRR.RRR..#",
        "#..R.....R..#",
        "#..RR.R.RR..#",
        "#H.........H#",
        "#############",
    },
};
// 0 empty, 1 wall, 2 dot, 3 power dot
uint8_t g_mzCell[MZ_H][MZ_W];
bool g_mzRack[MZ_H][MZ_W];  // wall cell drawn as a server rack
bool g_mzDirty[MZ_H][MZ_W];
int g_mzMaze = 0;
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
void mzCommitHigh() {
    if (g_mzScore > g_mzHigh) {
        g_mzHigh = g_mzScore;
        saveIntSetting("mzHi", g_mzHigh);
    }
}
uint32_t g_mzFrightUntil = 0;
uint32_t g_mzLastP = 0, g_mzLastG = 0, g_mzLastG1 = 0;
uint32_t g_mzLastS = 0;  // scanner bot slow move clock
// Smooth render interpolation: sprite starts at the old cell and glides to
// the new cell over the move interval.
int g_mzPFx = 5, g_mzPFy = 13;
uint32_t g_mzPMoveAt = 0, g_mzPMoveMs = 0;
int g_mzGFx[MZ_GHOSTS] = {8, 9, 10};
int g_mzGFy[MZ_GHOSTS] = {3, 3, 3};
uint32_t g_mzGMoveAt[MZ_GHOSTS] = {0, 0, 0};
uint32_t g_mzGMoveMs[MZ_GHOSTS] = {0, 0, 0};

// Rounds: after all computers are hacked, new encrypted files appear and
// the computers must be hacked again. Each round adds hack time.
int g_mzRound = 1;
uint32_t g_mzRoundT = 0;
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
bool g_mzFullRedraw = true;  // redraw every cell on a new room, level or reset
bool g_mzClearFrame = true;  // clear the whole screen only on start/retry/size change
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

int mzRoomOf(int x, int y) {
    const int col = x > 6 ? 1 : 0;
    const int row = y < 5 ? 0 : (y < 10 ? 1 : 2);
    return row * 2 + col;
}

void mzSnapActors() {
    g_mzPFx = g_mzPx;
    g_mzPFy = g_mzPy;
    g_mzPMoveAt = 0;
    g_mzPMoveMs = 0;
    for (int i = 0; i < MZ_GHOSTS; i++) {
        g_mzGFx[i] = g_mzGx[i];
        g_mzGFy[i] = g_mzGy[i];
        g_mzGMoveAt[i] = 0;
        g_mzGMoveMs[i] = 0;
    }
}

void mzResetPcs() {
    const int sx[MZ_STATIONS] = {1, 11, 11};
    const int sy[MZ_STATIONS] = {1, 13, 1};
    for (int s = 0; s < MZ_STATIONS; s++) {
        g_mzStnX[s] = sx[s];
        g_mzStnY[s] = sy[s];
    }
}

// Move all 3 PCs to corners they did not just occupy. No PC lands on the
// player's current cell.
void mzScramblePcs() {
    static const int kCx[4] = {1, 11, 11, 1};
    static const int kCy[4] = {1, 1, 13, 13};
    int cur[MZ_STATIONS];
    for (int s = 0; s < MZ_STATIONS; s++) {
        cur[s] = -1;
        for (int c = 0; c < 4; c++) {
            if (g_mzStnX[s] == kCx[c] && g_mzStnY[s] == kCy[c]) cur[s] = c;
        }
    }
    int cand[8][MZ_STATIONS];
    int nCand = 0;
    for (int a = 0; a < 4; a++) {
        for (int b = 0; b < 4; b++) {
            for (int c = 0; c < 4; c++) {
                if (a == b || a == c || b == c) continue;
                const int o[MZ_STATIONS] = {a, b, c};
                bool ok = true;
                for (int s = 0; s < MZ_STATIONS; s++) {
                    if (o[s] == cur[s]) ok = false;
                    if (kCx[o[s]] == g_mzPx && kCy[o[s]] == g_mzPy) ok = false;
                }
                if (!ok || nCand >= 8) continue;
                for (int s = 0; s < MZ_STATIONS; s++) cand[nCand][s] = o[s];
                nCand++;
            }
        }
    }
    if (nCand == 0) return;
    const int pick = (int)(random((long)nCand));
    for (int s = 0; s < MZ_STATIONS; s++) {
        g_mzStnX[s] = kCx[cand[pick][s]];
        g_mzStnY[s] = kCy[cand[pick][s]];
    }
}

void mzLoadMaze() {
    g_mzFullRedraw = true;
    memset(g_mzDirty, 0, sizeof g_mzDirty);
    int dots = 0;
    for (int y = 0; y < MZ_H; y++) {
        for (int x = 0; x < MZ_W; x++) {
            const char c = kMazeRows[g_mzMaze][y][x];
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
    g_mzFullRedraw = true;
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
    g_mzSlowUntil = 0;
    g_mzRoom = mzRoomOf(g_mzPx, g_mzPy);
    g_mzRoomT = millis();
    g_mzAnimLast = 0;
    g_mzTransDir = 0;
    memset(g_mzDirty, 0, sizeof g_mzDirty);
    mzSnapActors();
}

void mzNewLevel() {
    for (int s = 0; s < MZ_STATIONS; s++) g_mzStnDone[s] = false;
    mzLoadMaze();
    mzPlaceActors();
}

// Next round: the player stays in place and keeps the same room view. The
// bots return to their top-right start cells and the player gets a short
// grace period.
void mzNextRoundActors(uint32_t now) {
    g_mzFullRedraw = true;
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
    g_mzNextScan = now + 2200UL;
    g_mzHackStn = -1;
    g_mzHackStart = 0;
    g_mzHackLast = 0;
    g_mzGraceUntil = now + 1200UL;
    g_mzSlowUntil = 0;
    g_mzAnimLast = 0;
    memset(g_mzDirty, 0, sizeof g_mzDirty);
    mzSnapActors();
}

void mzStartRun() {
    static int nextMaze = 0;
    mzCommitHigh();
    g_mzFullRedraw = true;
    g_mzClearFrame = true;
    g_mzMaze = nextMaze;
    nextMaze = (nextMaze + 1) % MZ_MAZES;
    mzResetPcs();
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
        tx = g_mzStnX[g_mzHackStn];
        ty = g_mzStnY[g_mzHackStn];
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
            const int oldx = g_mzPx;
            const int oldy = g_mzPy;
            g_mzPx += kMzDx[g_mzDir];
            g_mzPy += kMzDy[g_mzDir];
            g_mzPFx = oldx;
            g_mzPFy = oldy;
            g_mzPMoveAt = now;
            g_mzPMoveMs = pEvery;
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
        }
    }
    // Switch the room picture when the player enters another room.
    {
        const int r = mzRoomOf(g_mzPx, g_mzPy);
        if (r != g_mzRoom) {
            const int oldR = g_mzRoom;
            const int dxR = (r & 1) - (oldR & 1);
            const int dyR = (r >> 1) - (oldR >> 1);
            if (dyR != 0 && dxR == 0) g_mzTransDir = dyR > 0 ? 0 : 1;
            else if (dxR != 0 && dyR == 0) g_mzTransDir = dxR > 0 ? 2 : 3;
            else if (g_mzDir == 3 || g_mzDir == 4) g_mzTransDir = (g_mzDir == 4) ? 2 : 3;
            else g_mzTransDir = 0;
            g_mzRoom = r;
            g_mzRoomT = now;
            g_mzFullRedraw = true;
            mzSnapActors();
            moved = true;
        }
    }
    // Hack the PCs: stand still on a PC to fill the bar.
    if (g_mzHackStn >= 0 && (g_mzPx != g_mzStnX[g_mzHackStn] || g_mzPy != g_mzStnY[g_mzHackStn])) {
        g_mzHackStn = -1;
        moved = true;
    }
    for (int s = 0; s < MZ_STATIONS; s++) {
        if (g_mzStnDone[s]) continue;
        if (g_mzPx != g_mzStnX[s] || g_mzPy != g_mzStnY[s]) continue;
        if (g_mzHackStn != s) {
            g_mzHackStn = s;
            g_mzHackStart = now;
            g_mzHackLast = now;
            moved = true;
        } else if (now - g_mzHackStart >= mzHackMs(s)) {
            g_mzStnDone[s] = true;
            g_mzDirty[g_mzStnY[s]][g_mzStnX[s]] = true;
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
                g_mzDirty[y][x] = true;
                moved = true;
            } else if (g_mzRkState[y][x] == MZRK_BOOM && now - g_mzRkAt[y][x] >= 450UL) {
                // Blown rack stays as a wreck and still blocks the cell.
                g_mzRkState[y][x] = MZRK_GONE;
                g_mzDirty[y][x] = true;
                // Player in the blast area: screen flash and slow for 1 s.
                if (abs(g_mzPx - x) <= 1 && abs(g_mzPy - y) <= 1) {
                    g_mzSlowUntil = now + 1000UL;
                }
                moved = true;
            }
        }
    }
    if (allStn) {
        // All 3 PCs hacked: next round. The map stays the same, the PCs
        // scramble to new corners and the player keeps their position and
        // room view. New encrypted files refill the maze.
        g_mzRound++;
        g_mzLevel++;
        g_mzScore += 100;
        for (int s = 0; s < MZ_STATIONS; s++) g_mzStnDone[s] = false;
        mzScramblePcs();
        mzLoadMaze();
        if (g_mzCell[g_mzPy][g_mzPx] >= 2) {
            g_mzCell[g_mzPy][g_mzPx] = 0;
            g_mzDots--;
        }
        g_mzHackStn = -1;
        g_mzHackStart = 0;
        g_mzHackLast = 0;
        g_mzRoundT = now;
        mzNextRoundActors(now);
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
                const int oldx = g_mzGx[i];
                const int oldy = g_mzGy[i];
                g_mzGx[i] += kMzDx[d];
                g_mzGy[i] += kMzDy[d];
                g_mzGd[i] = d;
                g_mzGFx[i] = oldx;
                g_mzGFy[i] = oldy;
                g_mzGMoveAt[i] = now;
                g_mzGMoveMs[i] = (i == 1) ? gEvery * 2UL : gEvery;
            }
        }
        moved = true;
    }
    if (!grace && scannerSlow && now >= g_mzChaseFrom && !g_mzScanOn && now - g_mzLastS >= 520UL) {
        g_mzLastS = now;
        const int d = mzPickGhostDir(2, now);
        if (d != 0) {
            const int oldx = g_mzGx[2];
            const int oldy = g_mzGy[2];
            g_mzGx[2] += kMzDx[d];
            g_mzGy[2] += kMzDy[d];
            g_mzGd[2] = d;
            g_mzGFx[2] = oldx;
            g_mzGFy[2] = oldy;
            g_mzGMoveAt[2] = now;
            g_mzGMoveMs[2] = 520UL;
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
            g_mzGFx[i] = g_mzGx[i];
            g_mzGFy[i] = g_mzGy[i];
            g_mzGMoveAt[i] = 0;
            g_mzGMoveMs[i] = 0;
        } else {
            g_mzLives--;
            if (g_mzLives <= 0) {
                g_mzLives = 0;
                g_mzOver = true;
                mzCommitHigh();
            } else {
                mzPlaceActors();
            }
            return true;
        }
        moved = true;
    }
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
    tft.fillScreen(PANEL);
    tft.drawRect(0, 0, w, h, EDGE);
    const int cx = w / 2;
    auto Y = [&](int y) { return h >= 300 ? y : y * h / 320; };
    const int isz = h >= 300 ? 24 : 16;
    const int icx = h >= 300 ? 42 : 36;
    const int lx = icx + isz + 6;
    textCenter(2, cx, Y(38), ACCENT, PANEL, "GHOAZE BOOT");
    {
        char hb[32];
        snprintf(hb, sizeof hb, "6 ROOMS  HIGH %d", g_mzHigh);
        textCenter(1, cx, Y(54), GREEN, PANEL, hb);
    }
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
    textCenter(2, cx, Y(234), FG, PANEL, "DODGE THE 3 BOTS");
    textCenter(2, cx, Y(268), AMBER, PANEL, "TAP TO START");
    textCenter(1, cx, Y(288), DIM, PANEL, "R1/B: BACK");
}

int mzInterpPx(int from, int cur, int v0, int o, int cell,
               uint32_t at, uint32_t ms, uint32_t now) {
    const int curPx = o + (cur - v0) * cell;
    if (ms == 0) return curPx;
    const uint32_t elapsed = now - at;
    if (elapsed >= ms) return curPx;
    const int fromPx = o + (from - v0) * cell;
    return fromPx + (int)(((int32_t)(curPx - fromPx) * (int32_t)elapsed) / (int32_t)ms);
}

// Draw one maze cell (background, wall/rack, bit, power dot, portal and PC).
// All sprites stay inside their cell so repainting these cells clears them.
void mzDrawCell(int x, int y, int vx0, int vy0, int cell, int ox, int oy, uint32_t now) {
    const uint8_t c = g_mzCell[y][x];
    const int cx = ox + (x - vx0) * cell;
    const int cy = oy + (y - vy0) * cell;
    tft.fillRect(cx, cy, cell, cell, PANEL);
    if (c == 1) {
        if (g_mzRack[y][x]) {
            const uint8_t rk = g_mzRkState[y][x];
            if (rk == MZRK_BOOM) {
                // Blow up: flash and expanding fire burst, kept inside the cell.
                const int t = (int)((now - g_mzRkAt[y][x]) * 100UL / 450UL);
                const int mx = cx + cell / 2;
                const int my = cy + cell / 2;
                int r1 = 2 + cell / 2 * t / 100;
                const int maxR = cell / 2 - 1;
                if (r1 > maxR) r1 = maxR;
                if (r1 < 2) r1 = 2;
                tft.fillRoundRect(mx - r1, my - r1, 2 * r1, 2 * r1, r1, AMBER);
                const int r2 = r1 * 2 / 3;
                if (r2 > 0) tft.fillRoundRect(mx - r2, my - r2, 2 * r2, 2 * r2, r2, FG);
                const int r3 = r1 / 3;
                if (r3 > 0) tft.fillRoundRect(mx - r3, my - r3, 2 * r3, 2 * r3, r3, RED);
            } else if (rk == MZRK_GONE) {
                // Blown rack wreck: burnt cabinet, cracks and a dying ember.
                tft.fillRoundRect(cx + 2, cy + 2, cell - 4, cell - 4, 3, BG);
                tft.drawRoundRect(cx + 2, cy + 2, cell - 4, cell - 4, 3, RED);
                const int u = cell >= 24 ? 2 : 1;
                tft.fillRect(cx + 4, cy + 4, cell - 8, 1, DIM);
                tft.fillRect(cx + 4 + u, cy + 5, u, cell / 2, DIM);
                tft.fillRect(cx + cell / 2 + u, cy + cell / 2, cell / 3, u, DIM);
                tft.fillRect(cx + cell - 7, cy + cell - 7, u, u, RED);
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
                                 ((row + x + y) & 1) ? GREEN : HEAD);
                    tft.fillRect(cx + 5 + 3 * u, ly + 2, u, u,
                                 ((row + x) & 1) ? AMBER : HEAD);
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
    } else if (c == 3 && ((now / 300UL) & 1UL) == 0) {
        const int d = cell >= 28 ? 12 : (cell >= 12 ? 8 : 5);
        const int px = cx + (cell - d) / 2;
        const int py = cy + (cell - d) / 2;
        tft.fillRoundRect(px, py, d, d, 2, AMBER);
        tft.drawRoundRect(px, py, d, d, 2, FG);
    }
    // Hack PC stations.
    for (int s = 0; s < MZ_STATIONS; s++) {
        if (x != g_mzStnX[s] || y != g_mzStnY[s]) continue;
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
}

void drawMazeGame() {
    const int w = screenW();
    const int h = screenH();
    const int room = (g_mzRoom >= 0 && g_mzRoom < MZ_ROOMS) ? g_mzRoom : 0;
    const MzRoom& rm = kMzRooms[room];
    int vx0, vy0, vx1, vy1;
    mzRoomView(room, vx0, vy0, vx1, vy1);
    const int rw = vx1 - vx0 + 1;
    const int rh = vy1 - vy0 + 1;
    int cell, ox, oy;
    mzLayoutRoom(room, cell, ox, oy);
    const uint32_t now = millis();

    static int lastRoom = -1;
    static int lastW = 0, lastH = 0;
    static bool pvPlayerOn = false;
    static int pvPlayerPx = 0, pvPlayerPy = 0;
    static bool pvBotOn[MZ_GHOSTS] = {false, false, false};
    static int pvBotPx[MZ_GHOSTS] = {0, 0, 0};
    static int pvBotPy[MZ_GHOSTS] = {0, 0, 0};
    static uint32_t lastPowPhase = 0xFFFFFFFFu;
    static char sHint[40] = "";
    static char dScore[28] = "";
    static char dInfo[28] = "";
    static char dHack[16] = "";

    const bool sizeChanged = (w != lastW || h != lastH);
    const bool roomChanged = (room != lastRoom) || sizeChanged;
    const bool doFill = g_mzClearFrame || sizeChanged;
    const bool full = g_mzFullRedraw || roomChanged || doFill;

    if (doFill) {
        tft.fillScreen(PANEL);
        tft.drawRect(0, 0, w, h, EDGE);
        g_mzClearFrame = false;
        sHint[0] = '\0';
        dScore[0] = '\0';
        dInfo[0] = '\0';
        dHack[0] = '\0';
        lastPowPhase = 0xFFFFFFFFu;
        pvPlayerOn = false;
        for (int i = 0; i < MZ_GHOSTS; i++) pvBotOn[i] = false;
    }

    const bool fright = now < g_mzFrightUntil;
    const int pPx = mzInterpPx(g_mzPFx, g_mzPx, vx0, ox, cell,
                               g_mzPMoveAt, g_mzPMoveMs, now);
    const int pPy = mzInterpPx(g_mzPFy, g_mzPy, vy0, oy, cell,
                               g_mzPMoveAt, g_mzPMoveMs, now);
    bool botVis[MZ_GHOSTS];
    int botPx[MZ_GHOSTS];
    int botPy[MZ_GHOSTS];
    for (int i = 0; i < MZ_GHOSTS; i++) {
        botVis[i] = (g_mzGx[i] >= vx0 && g_mzGx[i] <= vx1 &&
                     g_mzGy[i] >= vy0 && g_mzGy[i] <= vy1);
        int fromX = g_mzGFx[i];
        int fromY = g_mzGFy[i];
        if (fromX < vx0 || fromX > vx1 || fromY < vy0 || fromY > vy1) {
            fromX = g_mzGx[i];
            fromY = g_mzGy[i];
        }
        botPx[i] = botVis[i] ? mzInterpPx(fromX, g_mzGx[i], vx0, ox, cell,
                                          g_mzGMoveAt[i], g_mzGMoveMs[i], now)
                             : 0;
        botPy[i] = botVis[i] ? mzInterpPx(fromY, g_mzGy[i], vy0, oy, cell,
                                          g_mzGMoveAt[i], g_mzGMoveMs[i], now)
                             : 0;
    }

    auto markRectCells = [&](int rx, int ry, int rw, int rh) {
        if (rw <= 0 || rh <= 0) return;
        const int rx1 = rx + rw - 1;
        const int ry1 = ry + rh - 1;
        for (int y = vy0; y <= vy1; y++) {
            const int cy0 = oy + (y - vy0) * cell;
            const int cy1 = cy0 + cell - 1;
            if (cy1 < ry || cy0 > ry1) continue;
            for (int x = vx0; x <= vx1; x++) {
                const int cx0 = ox + (x - vx0) * cell;
                const int cx1 = cx0 + cell - 1;
                if (cx1 < rx || cx0 > rx1) continue;
                g_mzDirty[y][x] = true;
            }
        }
    };

    if (full) {
        // Redraw the whole current room view cell by cell. Room changes draw
        // straight over the old view, then clear only the exposed margins.
        for (int y = vy0; y <= vy1; y++) {
            for (int x = vx0; x <= vx1; x++) {
                mzDrawCell(x, y, vx0, vy0, cell, ox, oy, now);
            }
        }
        if (!doFill && roomChanged) {
            const int topY = 28;
            const int botY = h - 30;
            const int vx1Px = ox + rw * cell - 1;
            const int vy1Px = oy + rh * cell - 1;
            if (ox > 1) tft.fillRect(1, topY, ox - 1, botY - topY, PANEL);
            if (vx1Px < w - 2) tft.fillRect(vx1Px + 1, topY, w - 2 - vx1Px, botY - topY, PANEL);
            if (oy > topY) tft.fillRect(ox, topY, rw * cell, oy - topY, PANEL);
            if (vy1Px < botY - 1)
                tft.fillRect(ox, vy1Px + 1, rw * cell, (botY - 1) - vy1Px, PANEL);
        }
        memset(g_mzDirty, 0, sizeof g_mzDirty);
        g_mzFullRedraw = false;
        pvPlayerOn = false;
        for (int i = 0; i < MZ_GHOSTS; i++) pvBotOn[i] = false;
        lastRoom = room;
        lastW = w;
        lastH = h;
    } else {
        // Repaint only cells touched by old/new sprites or changing effects.
        if (pvPlayerOn) markRectCells(pvPlayerPx, pvPlayerPy, cell, cell);
        markRectCells(pPx, pPy, cell, cell);
        for (int i = 0; i < MZ_GHOSTS; i++) {
            if (pvBotOn[i]) markRectCells(pvBotPx[i], pvBotPy[i], cell, cell);
            if (botVis[i]) markRectCells(botPx[i], botPy[i], cell, cell);
        }
        for (int y = vy0; y <= vy1; y++) {
            for (int x = vx0; x <= vx1; x++) {
                const uint8_t rk = g_mzRkState[y][x];
                if (rk == MZRK_SPARK || rk == MZRK_BOOM) g_mzDirty[y][x] = true;
            }
        }
        const uint32_t powPhase = now / 300UL;
        if (powPhase != lastPowPhase) {
            lastPowPhase = powPhase;
            for (int y = vy0; y <= vy1; y++) {
                for (int x = vx0; x <= vx1; x++) {
                    if (g_mzCell[y][x] == 3) g_mzDirty[y][x] = true;
                }
            }
        }
        for (int y = vy0; y <= vy1; y++) {
            for (int x = vx0; x <= vx1; x++) {
                if (g_mzDirty[y][x]) {
                    mzDrawCell(x, y, vx0, vy0, cell, ox, oy, now);
                    g_mzDirty[y][x] = false;
                }
            }
        }
    }

    // HUD text: update only the parts that changed, never clear whole strips.
    char scoreBuf[28];
    snprintf(scoreBuf, sizeof scoreBuf, "SCORE %d", g_mzScore);
    char infoBuf[28];
    snprintf(infoBuf, sizeof infoBuf, "R%d L%d LV%d", g_mzRound, g_mzLives, g_mzLevel);
    int stnDone = 0;
    for (int s = 0; s < MZ_STATIONS; s++) if (g_mzStnDone[s]) stnDone++;
    char hackBuf[16];
    snprintf(hackBuf, sizeof hackBuf, "H%d/%d", stnDone, MZ_STATIONS);
    const bool topChanged = strcmp(scoreBuf, dScore) != 0 ||
                            strcmp(infoBuf, dInfo) != 0 ||
                            strcmp(hackBuf, dHack) != 0;
    if (topChanged) {
        if (dScore[0] != '\0') {
            tft.fillRect(40, 5, (int)strlen(dScore) * 9 + 4, 19, PANEL);
        }
        if (dInfo[0] != '\0') {
            const int ow = (int)strlen(dInfo) * 9 + 4;
            tft.fillRect(w - 42 - ow + 1, 5, ow, 19, PANEL);
        }
        if (dHack[0] != '\0') tft.fillRect(w / 2 - 22, 9, 44, 14, PANEL);
        strncpy(dScore, scoreBuf, sizeof dScore - 1);
        dScore[sizeof dScore - 1] = '\0';
        strncpy(dInfo, infoBuf, sizeof dInfo - 1);
        dInfo[sizeof dInfo - 1] = '\0';
        strncpy(dHack, hackBuf, sizeof dHack - 1);
        dHack[sizeof dHack - 1] = '\0';
        text(2, 42, 8, AMBER, PANEL, dScore);
        textRight(2, w - 42, 8, FG, PANEL, dInfo);
        const uint16_t hcol = stnDone >= MZ_STATIONS ? GREEN : (stnDone > 0 ? AMBER : DIM);
        textCenter(1, w / 2, 16, hcol, PANEL, dHack);
    }
    // Hint line.
    char hackHint[24];
    const char* hint = "SWIPE/TAP STEER  R1/B BACK";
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
        p = (p / 5) * 5;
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
    if (strcmp(hint, sHint) != 0) {
        if (sHint[0] != '\0') {
            const int ow = (int)strlen(sHint) * 6 + 10;
            tft.fillRect((w - ow) / 2, h - 26, ow, 13, PANEL);
        }
        strncpy(sHint, hint, sizeof sHint - 1);
        sHint[sizeof sHint - 1] = '\0';
        textCenter(1, w / 2, h - 20, hintCol, PANEL, sHint);
    }

    // Security bots.
    static const uint16_t kBotCols[MZ_GHOSTS] = {AMBER, PURPLE, GREEN};
    for (int i = 0; i < MZ_GHOSTS; i++) {
        if (botVis[i]) {
            const int gx = botPx[i];
            const int gy = botPy[i];
            const uint16_t col = fright ? ACCENT : kBotCols[i];
            if (i == 2 && !fright && g_mzScanOn) {
                // Scanner radar ring stays inside the cell.
                tft.drawRoundRect(gx + 1, gy + 1, cell - 2, cell - 2, 4, GREEN);
            }
            mzBotSprite(i, gx, gy, cell, col);
            pvBotOn[i] = true;
            pvBotPx[i] = gx;
            pvBotPy[i] = gy;
        } else {
            pvBotOn[i] = false;
        }
    }
    // Player: blue dot in the cell with a white point and direction arrow.
    {
        const int pcx = pPx + cell / 2;
        const int pcy = pPy + cell / 2;
        int pr = cell * 30 / 100;
        if (pr < 4) pr = 4;
        for (int dy = -pr; dy <= pr; dy++) {
            const int dx = (int)sqrtf((float)(pr * pr - dy * dy));
            tft.fillRect(pcx - dx, pcy + dy, 2 * dx + 1, 1, BLUE);
        }
        int ir = pr / 3;
        if (ir < 2) ir = 2;
        tft.fillRect(pcx - ir, pcy - ir, 2 * ir + 1, 2 * ir + 1, FG);
        const int gap = pr + 2;
        for (int i = 0; i < 3; i++) {
            const int half = i;
            if (g_mzDir == 1) tft.fillRect(pcx - half, pcy - gap - 3 + i, 2 * half + 1, 1, FG);
            else if (g_mzDir == 2) tft.fillRect(pcx - half, pcy + gap + 2 - i, 2 * half + 1, 1, FG);
            else if (g_mzDir == 3) tft.fillRect(pcx - gap - 3 + i, pcy - half, 1, 2 * half + 1, FG);
            else if (g_mzDir == 4) tft.fillRect(pcx + gap + 2 - i, pcy - half, 1, 2 * half + 1, FG);
        }
        pvPlayerOn = true;
        pvPlayerPx = pPx;
        pvPlayerPy = pPy;
    }
    if (g_mzOver) {
        const int my = oy + cell * rh / 2;
        tft.fillRect(20, my - 28, w - 40, 56, HEAD);
        tft.drawRect(20, my - 28, w - 40, 56, AMBER);
        textCenter(2, w / 2, my - 15, FG, HEAD, "GAME OVER");
        char sb[40];
        snprintf(sb, sizeof sb, "SCORE %d  HIGH %d", g_mzScore, g_mzHigh);
        textCenter(1, w / 2, my + 3, AMBER, HEAD, sb);
        textCenter(1, w / 2, my + 17, HEAD_DIM, HEAD, "TAP TO PLAY AGAIN  R1/B BACK");
    }
}

// --- NEON RAID: hacker/space Galaga-style shooter (full screen) ---
// Enemy roster: Packet Sniffers (ping bots), Spambots, Trojan Horses,
// Ransomware Nodes, Phishing Hooks and Logic Bombs.
// Every third wave is a DDoS Swarm challenge stage.
constexpr int GL_COLS = 5;
constexpr int GL_ROWS = 4;
constexpr int GL_FIELD = GL_COLS * GL_ROWS;
constexpr int GL_ENEMIES = 28;  // 20 formation slots + 8 Trojan split slots
constexpr int GL_BULLETS = 12;
constexpr int GL_EBULLETS = 24;
constexpr int GL_POWERUPS = 4;
constexpr int GL_DDOS = 36;
constexpr int GL_DDOS_GROUP = 12;
constexpr int GL_BLASTS = 4;
constexpr int GL_BLAST_R = 64;
constexpr int GL_MAX_PULL = 58;

enum GlKind : uint8_t {
    GLK_PING = 0,
    GLK_SPAM,
    GLK_TROJAN,
    GLK_RANSOM,
    GLK_PHISH,
    GLK_BOMB,
    GLK_SPLIT,
};

struct GlShot {
    bool on;
    int x;
    int y;
    int vx;
    int vy;
    int remX;
    int remY;
    uint8_t kind;  // 0 laser, 1 junk pop-up
};
struct GlEnemy {
    bool on;
    uint8_t kind;
    uint8_t hp;
    uint8_t hit;        // Ransomware / Phishing host already damaged once
    uint8_t seed;
    uint8_t diveState;  // 0 row, 1 diving, 2 climbing back
    uint8_t diveSeed;
    int diveY;
    int diveT;
    int remDive;
    int remX;
    int remY;
    int vx;
    int vy;
    int x;
    int y;
    uint32_t nextShot;
    uint32_t nextDive;
    uint32_t fuseAt;
    uint32_t fuseMs;
    uint32_t hitAt;
};
struct GlBlast {
    bool on;
    int x;
    int y;
    uint32_t startAt;
    uint32_t until;
};
struct GlDdosBot {
    bool on;
    bool visible;
    uint8_t group;
    uint8_t idx;
    int x;
    int y;
    uint32_t startAt;
    uint32_t dur;
};
enum GlPowerKind : uint8_t {
    GLP_RAPID = 0,
    GLP_SPREAD,
    GLP_ROOT,
};
struct GlPowerUp {
    bool on;
    uint8_t kind;
    int x;
    int y;
    int remY;
};

bool g_glBrief = true;
bool g_glOn = false;
bool g_glOver = false;
bool g_glChallenge = false;
bool g_glDdosMissed = false;
int g_glDdosLeft = 0;
int g_glScore = 0;
int g_glLives = 3;
int g_glWave = 1;
uint32_t g_glRapidUntil = 0;
uint32_t g_glSpreadUntil = 0;
int g_glPlayerX = 120;
int g_glPlayerPull = 0;  // pixels the ship is pulled up by a phishing beam
int g_glDescent = 0;
uint32_t g_glDescendAt = 0;
uint32_t g_glCooldownUntil = 0;
uint32_t g_glInvulnUntil = 0;
uint32_t g_glFlashUntil = 0;
uint32_t g_glRng = 0x1234567u;
uint32_t g_glLastStep = 0;
int g_glFlashX = 0;
int g_glFlashY = 0;
// Phishing Hook tether.
bool g_glTetherOn = false;
bool g_glTetherCaught = false;
int g_glTetherHost = -1;
int g_glTetherX = 0;
int g_glTetherTop = 0;
int g_glTetherBottom = 0;
uint32_t g_glTetherCaughtAt = 0;
uint32_t g_glTetherUntil = 0;
// Toast/banner.
char g_glToastText[32] = "";
uint32_t g_glToastUntil = 0;

uint8_t g_glFrameMode = 0;  // 0 none, 1 brief, 2 run, 3 over
struct GlFramePrev {
    bool shipOn;
    int shipX;
    int shipY;
    bool enemyOn[GL_ENEMIES];
    int enemyX[GL_ENEMIES];
    int enemyY[GL_ENEMIES];
    uint8_t enemyKind[GL_ENEMIES];
    bool shotOn[GL_BULLETS];
    int shotX[GL_BULLETS];
    int shotY[GL_BULLETS];
    bool eshotOn[GL_EBULLETS];
    int eshotX[GL_EBULLETS];
    int eshotY[GL_EBULLETS];
    bool botOn[GL_DDOS];
    int botX[GL_DDOS];
    int botY[GL_DDOS];
    bool puOn[GL_POWERUPS];
    int puX[GL_POWERUPS];
    int puY[GL_POWERUPS];
    bool tetherOn;
    int tetherX;
    int tetherTop;
    int tetherBottom;
    bool blastOn[GL_BLASTS];
    int blastX[GL_BLASTS];
    int blastY[GL_BLASTS];
    int blastR[GL_BLASTS];
    bool flashOn;
    int flashX;
    int flashY;
    bool toastOn;
    int toastX;
    int toastY;
    int toastW;
    int toastH;
    char toastText[32];
    bool hudOn;
    int hudLeft;
    int score;
    int wave;
    int lives;
};
GlFramePrev g_glPrev;
GlEnemy g_glEnemies[GL_ENEMIES];
GlShot g_glShots[GL_BULLETS];
GlShot g_glEShots[GL_EBULLETS];
GlBlast g_glBlasts[GL_BLASTS];
GlDdosBot g_glBots[GL_DDOS];
GlPowerUp g_glPowers[GL_POWERUPS];

uint32_t glRand() {
    g_glRng = g_glRng * 1664525u + 1013904223u;
    return g_glRng >> 8;
}
// Move a pixel position by vel px/s over dt ms. The remainder keeps slow
// enemy ammo and slow enemies moving every frame instead of stalling.
inline void glAdvance(int& pos, int& rem, int vel, int dt) {
    const int total = rem + vel * dt;
    pos += total / 1000;
    rem = total % 1000;
}
int glPlayerY() { return screenH() - 38; }
int glShipY() { return glPlayerY() - g_glPlayerPull; }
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
int glDiveX(const GlEnemy& en) {
    if (en.diveT <= 0) return 0;
    int amp = 10 + g_glWave;
    if (amp > 18) amp = 18;
    const int t = en.diveT % 560;
    const int half = 280;
    const int tri = t < half ? t : 560 - t;
    const int off = (tri * 2 * amp / half) - amp;
    return (en.diveSeed & 1) ? -off : off;
}
void glEnemyPos(int e, uint32_t now, int& x, int& y) {
    if (e < 0 || e >= GL_ENEMIES) {
        x = 0;
        y = 0;
        return;
    }
    const GlEnemy& en = g_glEnemies[e];
    if (e < GL_FIELD) {
        const int col = e % GL_COLS;
        const int row = e / GL_COLS;
        const bool ping = en.kind == GLK_PING;
        const bool drift = (en.kind == GLK_PING || en.kind == GLK_BOMB);
        x = glEnemyX(col, now) + (ping ? glDiveX(en) : 0);
        y = glEnemyY(row) + (drift ? en.diveY : 0);
    } else {
        x = en.x;
        y = en.y;
    }
}
int glHitRadius(uint8_t kind) {
    switch (kind) {
        case GLK_RANSOM: return 11;
        case GLK_PHISH: return 10;
        case GLK_BOMB: return 9;
        case GLK_TROJAN: return 9;
        case GLK_SPLIT: return 7;
        default: return 7;
    }
}
void glClearShots() {
    for (int i = 0; i < GL_BULLETS; i++) g_glShots[i].on = false;
    for (int i = 0; i < GL_EBULLETS; i++) g_glEShots[i].on = false;
}
void glStopTether() {
    g_glTetherOn = false;
    g_glTetherCaught = false;
    g_glTetherHost = -1;
}
void glResetFormation() {
    memset(g_glEnemies, 0, sizeof g_glEnemies);
    memset(g_glBlasts, 0, sizeof g_glBlasts);
    memset(g_glBots, 0, sizeof g_glBots);
    memset(g_glPowers, 0, sizeof g_glPowers);
    glStopTether();
    g_glPlayerPull = 0;
    g_glDescent = 0;
    g_glChallenge = false;
    g_glDdosLeft = 0;
    g_glDdosMissed = false;
}
void glShowToast(uint32_t now, const char* s) {
    snprintf(g_glToastText, sizeof g_glToastText, "%s", s);
    g_glToastUntil = now + 1800;
}
void glCommitHigh() {
    if (g_glScore > g_glHigh) {
        g_glHigh = g_glScore;
        saveIntSetting("glHi", g_glHigh);
    }
}
void glSetupChallenge(uint32_t now) {
    memset(g_glEnemies, 0, sizeof g_glEnemies);
    memset(g_glBlasts, 0, sizeof g_glBlasts);
    memset(g_glBots, 0, sizeof g_glBots);
    glStopTether();
    g_glPlayerPull = 0;
    g_glChallenge = true;
    g_glDdosLeft = GL_DDOS;
    g_glDdosMissed = false;
    for (int i = 0; i < GL_DDOS; i++) {
        GlDdosBot& b = g_glBots[i];
        b.on = true;
        b.visible = false;
        b.group = (uint8_t)(i / GL_DDOS_GROUP);
        b.idx = (uint8_t)(i % GL_DDOS_GROUP);
        b.startAt = now + (uint32_t)b.group * 2300u;
        b.dur = 8200u;
        b.x = 0;
        b.y = 0;
    }
    glShowToast(now, "DDoS SWARM 36");
}
void glSetupNormalWave(uint32_t now) {
    static const uint8_t kLayout[GL_FIELD] = {
        GLK_RANSOM, GLK_PHISH, GLK_RANSOM, GLK_PHISH, GLK_RANSOM,
        GLK_BOMB, GLK_TROJAN, GLK_SPAM, GLK_TROJAN, GLK_BOMB,
        GLK_PING, GLK_SPAM, GLK_PING, GLK_SPAM, GLK_PING,
        GLK_PING, GLK_PING, GLK_PING, GLK_PING, GLK_PING,
    };
    memset(g_glEnemies, 0, sizeof g_glEnemies);
    memset(g_glBlasts, 0, sizeof g_glBlasts);
    memset(g_glBots, 0, sizeof g_glBots);
    glStopTether();
    g_glChallenge = false;
    g_glDdosLeft = 0;
    g_glDdosMissed = false;
    g_glPlayerPull = 0;
    g_glDescent = 0;
    // The first waves use fewer enemy rows. More rows join as waves go up:
    // wave 1 = 2 rows (10 enemies), wave 2 = 3 rows (15), wave 4+ = 4 rows.
    const int rows = (g_glWave <= 1) ? 2 : (g_glWave == 2 ? 3 : GL_ROWS);
    const int first = GL_FIELD - rows * GL_COLS;
    const uint32_t bombFuse = (uint32_t)(g_glWave < 2 ? 9000 : (g_glWave < 5 ? 7600 : 6200));
    int bombIdx = 0;
    for (int i = first; i < GL_FIELD; i++) {
        GlEnemy& en = g_glEnemies[i];
        en.on = true;
        en.kind = kLayout[i];
        en.hp = (en.kind == GLK_RANSOM || en.kind == GLK_PHISH) ? 2 : 1;
        en.seed = (uint8_t)(glRand() & 0xffu);
        en.nextDive = now + 2200 + glRand() % 2600;
        en.nextShot = now + 1500 + glRand() % 1200;
        if (en.kind == GLK_SPAM) {
            en.nextShot = now + 1100 + (uint32_t)(i % 5) * 300u;
        } else if (en.kind == GLK_RANSOM) {
            en.nextShot = now + 1600 + (uint32_t)(i % 5) * 360u;
        } else if (en.kind == GLK_PHISH) {
            en.nextShot = now + 2200 + (uint32_t)(i % 5) * 550u;
        }
        if (en.kind == GLK_BOMB) {
            en.fuseMs = bombFuse + (uint32_t)bombIdx * 1600u;
            en.fuseAt = now + en.fuseMs;
            bombIdx++;
        }
    }
    g_glDescendAt = now + 900;
    glClearShots();
}
void glStartRun(uint32_t now) {
    glCommitHigh();
    g_glBrief = false;
    g_glFrameMode = 0;
    g_glOn = true;
    g_glOver = false;
    g_glRapidUntil = 0;
    g_glSpreadUntil = 0;
    g_glScore = 0;
    g_glLives = 3;
    g_glWave = 1;
    g_glPlayerX = screenW() / 2;
    g_glCooldownUntil = 0;
    g_glInvulnUntil = now + 900;
    g_glFlashUntil = 0;
    g_glToastUntil = 0;
    g_glToastText[0] = '\0';
    g_glLastStep = now;
    glResetFormation();
    glSetupNormalWave(now);
    g_glDescendAt = now + 900;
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
    const bool rapid = (int32_t)(g_glRapidUntil - now) > 0;
    const bool spread = (int32_t)(g_glSpreadUntil - now) > 0;
    g_glCooldownUntil = now + (rapid ? 130UL : 240UL);
    const int want = spread ? 3 : 1;
    int made = 0;
    for (int i = 0; i < GL_BULLETS && made < want; i++) {
        if (g_glShots[i].on) continue;
        GlShot& s = g_glShots[i];
        s.on = true;
        s.x = g_glPlayerX;
        s.y = glShipY() - 12;
        if (spread) s.vx = (made == 0) ? -70 : (made == 1 ? 0 : 70);
        else s.vx = 0;
        s.vy = -230;
        s.remX = 0;
        s.remY = 0;
        s.kind = 0;
        made++;
    }
}
int glAliveCount() {
    int n = 0;
    for (int i = 0; i < GL_ENEMIES; i++) if (g_glEnemies[i].on) n++;
    return n;
}
uint32_t glDescendInterval() {
    int ms = 900 - g_glWave * 55;
    if (ms < 320) ms = 320;
    return (uint32_t)ms;
}
void glNextWave(uint32_t now) {
    const bool wasChallenge = g_glChallenge;
    g_glWave++;
    if (!wasChallenge) g_glScore += 100;
    glClearShots();
    glResetFormation();
    if (g_glWave % 3 == 0) glSetupChallenge(now);
    else glSetupNormalWave(now);
    g_glDescendAt = now + 800;
    g_glLastStep = now;
}
void glLoseLife(uint32_t now) {
    g_glFlashUntil = now + 160;
    g_glFlashX = g_glPlayerX;
    g_glFlashY = glShipY();
    g_glLives--;
    glClearShots();
    glStopTether();
    if (g_glLives <= 0) {
        g_glLives = 0;
        g_glOver = true;
        g_glOn = false;
        glCommitHigh();
        return;
    }
    memset(g_glPowers, 0, sizeof g_glPowers);
    g_glPlayerPull = 0;
    g_glDescent = 0;
    g_glPlayerX = screenW() / 2;
    g_glInvulnUntil = now + 1400;
    g_glDescendAt = now + 900;
    for (int i = 0; i < GL_FIELD; i++) {
        GlEnemy& en = g_glEnemies[i];
        if (!en.on) continue;
        if (en.kind == GLK_PING) {
            en.diveState = 0;
            en.diveY = 0;
            en.diveT = 0;
            en.remDive = 0;
            en.nextDive = now + 2000 + glRand() % 2400;
        }
        if (en.kind == GLK_PHISH) en.nextShot = now + 2200 + glRand() % 900;
    }
    // Push Trojan splits back to the top of the screen.
    for (int i = GL_FIELD; i < GL_ENEMIES; i++) {
        GlEnemy& en = g_glEnemies[i];
        if (!en.on) continue;
        en.y = glFormationTop() + glRowGap() * (GL_ROWS - 1);
        en.nextShot = now + 1500 + glRand() % 800;
    }
}
bool glSpawnEShot(int x, int y, int vx, int vy, uint8_t kind) {
    for (int i = 0; i < GL_EBULLETS; i++) {
        if (!g_glEShots[i].on) {
            GlShot& s = g_glEShots[i];
            s.on = true;
            s.x = x;
            s.y = y;
            s.vx = vx;
            s.vy = vy;
            s.remX = 0;
            s.remY = 0;
            s.kind = kind;
            return true;
        }
    }
    return false;
}
void glSpawnSplits(int sx, int sy, uint32_t now) {
    int made = 0;
    for (int s = GL_FIELD; s < GL_ENEMIES && made < 2; s++) {
        if (g_glEnemies[s].on) continue;
        GlEnemy& en = g_glEnemies[s];
        memset(&en, 0, sizeof en);
        en.on = true;
        en.kind = GLK_SPLIT;
        en.hp = 1;
        en.x = sx + (made == 0 ? -9 : 9);
        en.y = sy;
        const int w = screenW();
        if (en.x < 12) en.x = 12;
        if (en.x > w - 12) en.x = w - 12;
        en.seed = (uint8_t)(made & 1);
        en.vx = (made == 0 ? -1 : 1) * (30 + (int)(glRand() % 22u));
        en.vy = 46 + (int)(glRand() % 18u);
        en.nextShot = now + 1400 + glRand() % 900;
        made++;
    }
}
void glAddBlast(int x, int y, uint32_t now) {
    for (int i = 0; i < GL_BLASTS; i++) {
        if (g_glBlasts[i].on) continue;
        g_glBlasts[i].on = true;
        g_glBlasts[i].x = x;
        g_glBlasts[i].y = y;
        g_glBlasts[i].startAt = now;
        g_glBlasts[i].until = now + 520;
        return;
    }
    g_glBlasts[0].on = true;
    g_glBlasts[0].x = x;
    g_glBlasts[0].y = y;
    g_glBlasts[0].startAt = now;
    g_glBlasts[0].until = now + 520;
}
// Drop a falling power-up capsule. Only Ransomware Nodes, Phishing Hooks
// and Trojan Horses drop them.
void glDropPower(int x, int y) {
    for (int i = 0; i < GL_POWERUPS; i++) {
        if (g_glPowers[i].on) continue;
        GlPowerUp& p = g_glPowers[i];
        p.on = true;
        const uint32_t roll = glRand() % 10u;
        p.kind = roll < 4u ? GLP_RAPID : (roll < 7u ? GLP_SPREAD : GLP_ROOT);
        p.x = x;
        p.y = y;
        const int w = screenW();
        if (p.x < 12) p.x = 12;
        if (p.x > w - 12) p.x = w - 12;
        if (p.y < 40) p.y = 40;
        p.remY = 0;
        return;
    }
}
void glDamageEnemy(int e, int ex, int ey, uint32_t now) {
    GlEnemy& en = g_glEnemies[e];
    if (!en.on) return;
    if (en.kind == GLK_RANSOM) {
        if (en.hp > 1) {
            en.hp = 1;
            en.hit = 1;
            en.hitAt = now;
            g_glScore += 20;
            if ((int32_t)(en.nextShot - (now + 320)) > 0) en.nextShot = now + 320;
        } else {
            en.on = false;
            g_glScore += 90;
            if ((glRand() % 100u) < 45u) glDropPower(ex, ey);
        }
    } else if (en.kind == GLK_PHISH) {
        if (en.hp > 1) {
            en.hp = 1;
            en.hit = 1;
            en.hitAt = now;
            g_glScore += 25;
            if ((int32_t)(en.nextShot - (now + 700)) > 0) en.nextShot = now + 700;
        } else {
            en.on = false;
            g_glScore += 120;
            if (g_glTetherOn && g_glTetherHost == e) glStopTether();
            if ((glRand() % 100u) < 45u) glDropPower(ex, ey);
        }
    } else if (en.kind == GLK_TROJAN) {
        en.on = false;
        g_glScore += 40;
        glSpawnSplits(ex, ey, now);
        if ((glRand() % 100u) < 35u) glDropPower(ex, ey);
    } else if (en.kind == GLK_BOMB) {
        en.on = false;
        g_glScore += 60;
    } else if (en.kind == GLK_SPLIT) {
        en.on = false;
        g_glScore += 15;
    } else if (en.kind == GLK_PING) {
        en.on = false;
        g_glScore += 20;
    } else {
        en.on = false;
        g_glScore += 25;
    }
}
void glDdosPos(int i, uint32_t t, int& x, int& y) {
    const int w = screenW();
    const int h = screenH();
    const GlDdosBot& b = g_glBots[i];
    const float p = (float)t / (float)b.dur;
    const float cy = (float)(h / 2 - 6);
    float cx, pyc;
    if (b.group == 0) {
        // Rotating ring sweeping left to right.
        cx = -26.0f + (float)(w + 52) * p;
        pyc = cy + sinf(6.2831853f * (p * 1.25f + 0.15f)) * 20.0f;
        const float ang = 6.2831853f * (float)b.idx / 12.0f + (float)t * 0.0018f;
        const float rad = 20.0f + sinf((float)t * 0.0025f) * 4.0f;
        x = (int)(cx + cosf(ang) * rad);
        y = (int)(pyc + sinf(ang) * rad);
    } else if (b.group == 1) {
        // Rotating diamond sweeping right to left.
        cx = (float)(w + 26) - (float)(w + 52) * p;
        pyc = cy + cosf(6.2831853f * (p * 1.4f + 0.35f)) * 22.0f;
        const float ang = 6.2831853f * (float)b.idx / 12.0f - (float)t * 0.0024f;
        const float ca = cosf(ang);
        const float sa = sinf(ang);
        float denom = fabsf(ca) + fabsf(sa);
        if (denom < 0.01f) denom = 0.01f;
        const float rad = 23.0f / denom;
        x = (int)(cx + ca * rad);
        y = (int)(pyc + sa * rad);
    } else {
        // Alternating-radius star gear sweeping left to right.
        cx = -26.0f + (float)(w + 52) * p;
        pyc = cy + sinf(6.2831853f * (p * 1.1f + 0.6f)) * 24.0f;
        const float ang = 6.2831853f * (float)b.idx / 12.0f + (float)t * 0.0030f;
        const float rad = (b.idx & 1u) ? 11.0f : 24.0f;
        x = (int)(cx + cosf(ang) * rad);
        y = (int)(pyc + sinf(ang) * rad);
    }
    const int top = 40;
    const int bot = h - 62;
    if (y < top) y = top;
    if (y > bot) y = bot;
}
void glFinishChallenge(uint32_t now) {
    if (!g_glDdosMissed) {
        const int bonus = 1500 + g_glWave * 100;
        g_glScore += bonus;
        char buf[32];
        snprintf(buf, sizeof buf, "BANDWIDTH +%d", bonus);
        glShowToast(now, buf);
    } else {
        glShowToast(now, "BOTNET ESCAPED");
    }
    glNextWave(now);
}
bool glStep(uint32_t now) {
    if (!g_glOn || g_glOver) return false;
    if (g_glLastStep == 0 || now < g_glLastStep) g_glLastStep = now;
    int dt = (int)(now - g_glLastStep);
    g_glLastStep = now;
    if (dt > 70) dt = 70;
    const int w = screenW();
    const int h = screenH();

    if (g_glChallenge) {
        for (int i = 0; i < GL_DDOS; i++) {
            GlDdosBot& b = g_glBots[i];
            if (!b.on) continue;
            const int32_t t = (int32_t)(now - b.startAt);
            if (t < 0) {
                b.visible = false;
                continue;
            }
            if ((uint32_t)t >= b.dur) {
                b.on = false;
                b.visible = false;
                g_glDdosLeft--;
                g_glDdosMissed = true;
                continue;
            }
            glDdosPos(i, (uint32_t)t, b.x, b.y);
            b.visible = true;
        }
        // Player packets hit DDoS bots.
        for (int i = 0; i < GL_BULLETS; i++) {
            GlShot& s = g_glShots[i];
            if (!s.on) continue;
            glAdvance(s.x, s.remX, s.vx, dt);
            glAdvance(s.y, s.remY, s.vy, dt);
            if (s.y < 26 || s.x < 4 || s.x > w - 4) {
                s.on = false;
                continue;
            }
            bool hit = false;
            for (int b = 0; b < GL_DDOS && !hit; b++) {
                GlDdosBot& bot = g_glBots[b];
                if (!bot.on || !bot.visible) continue;
                if (abs(s.x - bot.x) <= 6 && abs(s.y - bot.y) <= 6) {
                    bot.on = false;
                    bot.visible = false;
                    g_glDdosLeft--;
                    g_glScore += 15;
                    g_glFlashUntil = now + 90;
                    g_glFlashX = bot.x;
                    g_glFlashY = bot.y;
                    s.on = false;
                    hit = true;
                }
            }
        }
        if (g_glDdosLeft <= 0) glFinishChallenge(now);
        return true;
    }

    const int px = g_glPlayerX;

    // Phishing Hook tractor beam.
    if (g_glTetherOn) {
        GlEnemy* host = (g_glTetherHost >= 0 && g_glTetherHost < GL_ENEMIES)
                            ? &g_glEnemies[g_glTetherHost]
                            : nullptr;
        if (!host || !host->on || host->kind != GLK_PHISH) {
            glStopTether();
        } else {
            int hx, hy;
            glEnemyPos(g_glTetherHost, now, hx, hy);
            g_glTetherX = hx;
            g_glTetherTop = hy + 5;
            g_glTetherBottom = glPlayerY() + 4;
            if (!g_glTetherCaught && abs(px - g_glTetherX) <= 13) {
                g_glTetherCaught = true;
                g_glTetherCaughtAt = now;
            }
            if (g_glTetherCaught) {
                if (abs(px - g_glTetherX) > 13) {
                    // Moved out of the beam: free again.
                    g_glTetherCaught = false;
                    g_glTetherCaughtAt = 0;
                } else {
                    g_glPlayerPull = (int)((now - g_glTetherCaughtAt) * 22u / 1000u);
                    if (g_glPlayerPull < 0) g_glPlayerPull = 0;
                    if (g_glPlayerPull > GL_MAX_PULL) g_glPlayerPull = GL_MAX_PULL;
                }
            }
            if ((int32_t)(now - g_glTetherUntil) >= 0) glStopTether();
        }
    } else {
        if (g_glPlayerPull > 0) {
            g_glPlayerPull -= (dt * 80) / 1000;
            if (g_glPlayerPull < 0) g_glPlayerPull = 0;
        }
        // Start a tether from the first ready Phishing Hook.
        for (int e = 0; e < GL_FIELD; e++) {
            GlEnemy& en = g_glEnemies[e];
            if (!en.on || en.kind != GLK_PHISH) continue;
            if ((int32_t)(now - en.nextShot) < 0) continue;
            int hx, hy;
            glEnemyPos(e, now, hx, hy);
            g_glTetherOn = true;
            g_glTetherCaught = false;
            g_glTetherHost = e;
            g_glTetherX = hx;
            g_glTetherTop = hy + 5;
            g_glTetherBottom = glPlayerY() + 4;
            g_glTetherCaughtAt = 0;
            g_glTetherUntil = now + 4200;
            en.nextShot = now + 5800 + glRand() % 1800;
            if (abs(px - g_glTetherX) <= 13) {
                g_glTetherCaught = true;
                g_glTetherCaughtAt = now;
            }
            break;
        }
    }
    const int shipY = glShipY();

    // Formation descent toward the ship.
    if ((int32_t)(now - g_glDescendAt) >= 0) {
        g_glDescent++;
        g_glDescendAt = now + glDescendInterval();
        if (g_glDescent >= glMaxDescent()) {
            glLoseLife(now);
            return true;
        }
    }

    // Logic Bomb countdowns. The cores drift down slowly while the fuse runs.
    for (int e = 0; e < GL_FIELD; e++) {
        GlEnemy& en = g_glEnemies[e];
        if (!en.on || en.kind != GLK_BOMB) continue;
        if (en.fuseAt == 0) continue;
        glAdvance(en.diveY, en.remDive, 15, dt);
        const int maxDrift = (h - 24) - glEnemyY(e / GL_COLS);
        if (maxDrift <= 0) {
            en.diveY = 0;
            en.remDive = 0;
        } else if (en.diveY > maxDrift) {
            en.diveY = maxDrift;
            en.remDive = 0;
        }
        if ((int32_t)(now - en.fuseAt) < 0) continue;
        int bx, by;
        glEnemyPos(e, now, bx, by);
        en.on = false;
        en.fuseAt = 0;
        glAddBlast(bx, by, now);
        const int bdx = bx - px;
        const int bdy = by - shipY;
        if (bdx * bdx + bdy * bdy <= GL_BLAST_R * GL_BLAST_R &&
            (int32_t)(now - g_glInvulnUntil) >= 0) {
            glLoseLife(now);
            return true;
        }
    }

    // Packet Sniffer dives and Trojan split drift.
    for (int e = 0; e < GL_ENEMIES; e++) {
        GlEnemy& en = g_glEnemies[e];
        if (!en.on) continue;
        if (e < GL_FIELD && en.kind == GLK_PING) {
            if (en.diveState == 0) {
                if ((int32_t)(now - en.nextDive) >= 0) {
                    en.diveState = 1;
                    en.diveT = 0;
                    en.diveY = 0;
                    en.remDive = 0;
                    en.diveSeed = (uint8_t)(glRand() & 1u);
                }
            } else if (en.diveState == 1) {
                en.diveT += dt;
                const int speed = 88 + g_glWave * 6;
                glAdvance(en.diveY, en.remDive, speed, dt);
                const int row = e / GL_COLS;
                int maxDive = 58 + g_glWave * 4;
                const int limit = glPlayerY() - 4 - glEnemyY(row);
                if (maxDive > limit) maxDive = limit;
                if (maxDive < 16) maxDive = 16;
                if (maxDive > 86) maxDive = 86;
                if (en.diveY >= maxDive) en.diveState = 2;
            } else {
                en.diveT += dt;
                glAdvance(en.diveY, en.remDive, -74, dt);
                if (en.diveY <= 0) {
                    en.diveY = 0;
                    en.remDive = 0;
                    en.diveState = 0;
                    en.nextDive = now + 1600 + glRand() % 2500;
                }
            }
        } else if (e >= GL_FIELD) {
            glAdvance(en.x, en.remX, en.vx, dt);
            if (en.x < 10) {
                en.x = 10;
                if (en.vx < 0) en.vx = -en.vx;
                en.remX = 0;
            }
            if (en.x > w - 10) {
                en.x = w - 10;
                if (en.vx > 0) en.vx = -en.vx;
                en.remX = 0;
            }
            glAdvance(en.y, en.remY, en.vy, dt);
            if (en.y > h - 24) en.on = false;
        }
    }

    // Blast visuals expire.
    for (int i = 0; i < GL_BLASTS; i++) {
        if (g_glBlasts[i].on && (int32_t)(now - g_glBlasts[i].until) >= 0) {
            g_glBlasts[i].on = false;
        }
    }

    // Player packets go up.
    for (int i = 0; i < GL_BULLETS; i++) {
        GlShot& s = g_glShots[i];
        if (!s.on) continue;
        const int oldY = s.y;
        glAdvance(s.x, s.remX, s.vx, dt);
        glAdvance(s.y, s.remY, s.vy, dt);
        if (s.y < 26 || s.x < 4 || s.x > w - 4) {
            s.on = false;
            continue;
        }
        // A packet that crosses the phishing beam severs it.
        if (g_glTetherOn && abs(s.x - g_glTetherX) <= 7 &&
            s.y <= g_glTetherBottom && oldY >= g_glTetherTop) {
            s.on = false;
            g_glScore += 25;
            g_glFlashUntil = now + 110;
            g_glFlashX = s.x;
            g_glFlashY = s.y;
            glStopTether();
            continue;
        }
        bool hit = false;
        for (int e = 0; e < GL_ENEMIES && !hit; e++) {
            if (!g_glEnemies[e].on) continue;
            int ex, ey;
            glEnemyPos(e, now, ex, ey);
            const int r = glHitRadius(g_glEnemies[e].kind);
            if (abs(s.x - ex) <= r && abs(s.y - ey) <= r) {
                s.on = false;
                g_glFlashUntil = now + 110;
                g_glFlashX = ex;
                g_glFlashY = ey;
                glDamageEnemy(e, ex, ey, now);
                hit = true;
            }
        }
        if (hit && glAliveCount() == 0) {
            glNextWave(now);
            return true;
        }
    }
    if (glAliveCount() == 0) {
        glNextWave(now);
        return true;
    }

    // Enemy attacks.
    for (int e = 0; e < GL_FIELD; e++) {
        GlEnemy& en = g_glEnemies[e];
        if (!en.on) continue;
        if (en.kind == GLK_SPAM && (int32_t)(now - en.nextShot) >= 0) {
            int ex, ey;
            glEnemyPos(e, now, ex, ey);
            const int spd = 92 + g_glWave * 6;
            // One predictable pop-up at a time.
            glSpawnEShot(ex, ey + 10, 0, spd, 1);
            int gap = 1600 - g_glWave * 60;
            if (gap < 900) gap = 900;
            gap += (int)(glRand() % 260u);
            en.nextShot = now + (uint32_t)gap;
        } else if (en.kind == GLK_RANSOM && (int32_t)(now - en.nextShot) >= 0) {
            int ex, ey;
            glEnemyPos(e, now, ex, ey);
            const bool enraged = (en.hp <= 1);
            const int spd = enraged ? (116 + g_glWave * 7) : (78 + g_glWave * 5);
            int dx = px - ex;
            int dy = shipY - ey;
            if (dy < 20) dy = 20;
            const int len = abs(dx) + dy;
            const int vx = (len > 0) ? (dx * spd) / len : 0;
            int vy = (len > 0) ? (dy * spd) / len : spd;
            if (vy < 24) vy = 24;
            glSpawnEShot(ex, ey + 9, vx, vy, 0);
            int gap = enraged ? (900 - g_glWave * 30) : (1700 - g_glWave * 60);
            const int minGap = enraged ? 420 : 950;
            if (gap < minGap) gap = minGap;
            en.nextShot = now + (uint32_t)gap;
        } else if (en.kind == GLK_SPLIT && (int32_t)(now - en.nextShot) >= 0) {
            int ex, ey;
            glEnemyPos(e, now, ex, ey);
            glSpawnEShot(ex, ey + 7, 0, 88 + g_glWave * 5, 0);
            en.nextShot = now + 2200 + glRand() % 1400;
        }
    }

    // Enemy packets drift down; check the ship.
    for (int i = 0; i < GL_EBULLETS; i++) {
        GlShot& s = g_glEShots[i];
        if (!s.on) continue;
        glAdvance(s.x, s.remX, s.vx, dt);
        glAdvance(s.y, s.remY, s.vy, dt);
        if (s.y > h - 20 || s.y < 26 || s.x < 4 || s.x > w - 4) {
            s.on = false;
            continue;
        }
        const int halfW = (s.kind == 1) ? 4 : 3;
        if (abs(s.x - px) <= 7 + halfW && s.y >= shipY - 11 && s.y <= shipY + 5) {
            s.on = false;
            if ((int32_t)(now - g_glInvulnUntil) >= 0) {
                glLoseLife(now);
                return true;
            }
        }
    }

    // Power-up capsules fall toward the ship.
    for (int i = 0; i < GL_POWERUPS; i++) {
        GlPowerUp& p = g_glPowers[i];
        if (!p.on) continue;
        glAdvance(p.y, p.remY, 58, dt);
        if (p.y > h - 20) {
            p.on = false;
            continue;
        }
        if (abs(p.x - px) <= 11 && p.y >= shipY - 14 && p.y <= shipY + 8) {
            p.on = false;
            g_glScore += 50;
            if (p.kind == GLP_RAPID) {
                g_glRapidUntil = now + 9000UL;
                glShowToast(now, "RAPID FIRE");
            } else if (p.kind == GLP_SPREAD) {
                g_glSpreadUntil = now + 9000UL;
                glShowToast(now, "SPREAD SHOT");
            } else {
                if (g_glLives < 5) g_glLives++;
                else g_glScore += 200;
                glShowToast(now, "EXTRA ROOT");
            }
            g_glFlashUntil = now + 110;
            g_glFlashX = p.x;
            g_glFlashY = p.y;
        }
    }

    // Direct collision with an enemy, including dives and Trojan splits.
    for (int e = 0; e < GL_ENEMIES; e++) {
        if (!g_glEnemies[e].on) continue;
        int ex, ey;
        glEnemyPos(e, now, ex, ey);
        const int r = (e >= GL_FIELD || g_glEnemies[e].kind == GLK_RANSOM) ? 12 : 11;
        if (abs(ex - px) <= r && ey >= shipY - 12 && ey <= shipY + 8) {
            if ((int32_t)(now - g_glInvulnUntil) >= 0) {
                glLoseLife(now);
                return true;
            }
        }
    }
    return true;
}

void glDrawStars(uint32_t now, int w, int h) {
    // Star field: fixed pseudo-random stars with light twinkle.
    for (int i = 0; i < 42; i++) {
        const int sx = (i * 73 + 17) % w;
        const int sy = (i * 151 + (i % 5) * 13) % (h - 30) + 6;
        uint16_t c = HEAD;
        if (i % 6 == 0) c = ((now / 260 + (uint32_t)i) & 1u) ? FG : DIM;
        else if (i % 3 == 0) c = DIM;
        tft.fillRect(sx, sy, 1, 1, c);
    }
}
void glStarsInRect(int x0, int y0, int x1, int y1, uint32_t now) {
    const int w = screenW();
    const int h = screenH();
    for (int i = 0; i < 42; i++) {
        const int sx = (i * 73 + 17) % w;
        const int sy = (i * 151 + (i % 5) * 13) % (h - 30) + 6;
        if (sx < x0 || sx > x1 || sy < y0 || sy > y1) continue;
        uint16_t c = HEAD;
        if (i % 6 == 0) c = ((now / 260 + (uint32_t)i) & 1u) ? FG : DIM;
        else if (i % 3 == 0) c = DIM;
        tft.fillRect(sx, sy, 1, 1, c);
    }
}
void glClampBox(int& x0, int& y0, int& x1, int& y1) {
    const int w = screenW();
    const int h = screenH();
    if (x0 < 1) x0 = 1;
    if (y0 < 23) y0 = 23;
    if (x1 > w - 2) x1 = w - 2;
    if (y1 > h - 12) y1 = h - 12;
}
void glClearRaw(int x0, int y0, int x1, int y1, uint32_t now) {
    glClampBox(x0, y0, x1, y1);
    if (x1 < x0 || y1 < y0) return;
    tft.fillRect(x0, y0, x1 - x0 + 1, y1 - y0 + 1, 0x0000);
    glStarsInRect(x0, y0, x1, y1, now);
}
void glClearRawTop(int x0, int y0, int x1, int y1, uint32_t now) {
    const int w = screenW();
    const int h = screenH();
    if (x0 < 1) x0 = 1;
    if (y0 < 2) y0 = 2;
    if (x1 > w - 2) x1 = w - 2;
    if (y1 > h - 12) y1 = h - 12;
    if (x1 < x0 || y1 < y0) return;
    tft.fillRect(x0, y0, x1 - x0 + 1, y1 - y0 + 1, 0x0000);
    glStarsInRect(x0, y0, x1, y1, now);
}
void glEraseOldNotNew(int ox0, int oy0, int ox1, int oy1,
                      bool newOn, int nx0, int ny0, int nx1, int ny1,
                      uint32_t now) {
    glClampBox(ox0, oy0, ox1, oy1);
    if (ox1 < ox0 || oy1 < oy0) return;
    if (newOn) glClampBox(nx0, ny0, nx1, ny1);
    if (!newOn || nx1 < nx0 || ny1 < ny0) {
        glClearRaw(ox0, oy0, ox1, oy1, now);
        return;
    }
    const int ix0 = ox0 > nx0 ? ox0 : nx0;
    const int iy0 = oy0 > ny0 ? oy0 : ny0;
    const int ix1 = ox1 < nx1 ? ox1 : nx1;
    const int iy1 = oy1 < ny1 ? oy1 : ny1;
    if (ix1 < ix0 || iy1 < iy0) {
        glClearRaw(ox0, oy0, ox1, oy1, now);
        return;
    }
    glClearRaw(ox0, oy0, ox1, iy0 - 1, now);
    glClearRaw(ox0, iy1 + 1, ox1, oy1, now);
    glClearRaw(ox0, iy0, ix0 - 1, iy1, now);
    glClearRaw(ix1 + 1, iy0, ox1, iy1, now);
}
void glEnemyHalf(uint8_t kind, int& hw, int& hh) {
    switch (kind) {
        case GLK_PING: hw = 7; hh = 5; break;
        case GLK_SPAM: hw = 6; hh = 5; break;
        case GLK_TROJAN: hw = 8; hh = 8; break;
        case GLK_RANSOM: hw = 10; hh = 6; break;
        case GLK_PHISH: hw = 9; hh = 6; break;
        case GLK_BOMB: hw = 8; hh = 11; break;
        case GLK_SPLIT:
        default: hw = 5; hh = 4; break;
    }
}
int glBlastRadius(const GlBlast& b, uint32_t now) {
    const uint32_t span = b.until - b.startAt;
    if (span == 0) return 8;
    uint32_t age = now - b.startAt;
    if ((int32_t)(now - b.until) > 0) age = span;
    int r = 8 + (int)((uint32_t)(GL_BLAST_R - 8) * age / span);
    if (r > GL_BLAST_R) r = GL_BLAST_R;
    const int w = screenW();
    const int h = screenH();
    int maxR = GL_BLAST_R;
    if (b.y - 28 < maxR) maxR = b.y - 28;
    if ((h - 14) - b.y < maxR) maxR = (h - 14) - b.y;
    if (b.x - 3 < maxR) maxR = b.x - 3;
    if ((w - 3) - b.x < maxR) maxR = (w - 3) - b.x;
    if (maxR < 8) maxR = 8;
    if (r > maxR) r = maxR;
    if (r < 4) r = 4;
    return r;
}
void glDrawBlastRing(int x, int y, int r, uint16_t c1, uint16_t c2, uint16_t c3) {
    tft.drawCircle(x, y, r, c1);
    if (r > 5) tft.drawCircle(x, y, r - 4, c2);
    if (r > 10) tft.drawCircle(x, y, r - 9, c3);
}
void glShotBox(int x, int y, int& x0, int& y0, int& x1, int& y1) {
    x0 = x - 3;
    y0 = y - 1;
    x1 = x + 3;
    y1 = y + 7;
}
void glDrawTether(uint32_t now) {
    if (!g_glTetherOn) return;
    const int x = g_glTetherX;
    const int top = g_glTetherTop;
    const int bot = g_glTetherBottom;
    if (bot <= top) return;
    const uint16_t glow = g_glTetherCaught ? (((now / 100u) & 1u) ? RED : AMBER) : ACCENT;
    tft.fillRect(x - 1, top, 3, bot - top, glow);
    tft.fillRect(x - 1, top, 1, bot - top, PURPLE);
    const int hy = bot - 4;
    tft.fillRect(x - 5, hy, 11, 8, glow);
    tft.drawRect(x - 5, hy, 11, 8, AMBER);
    tft.fillRect(x - 1, hy + 2, 3, 4, 0x0000);
}
void glDrawEnemy(int e, int ex, int ey, uint32_t now) {
    const GlEnemy& en = g_glEnemies[e];
    switch (en.kind) {
        case GLK_PING: {
            tft.fillRect(ex - 2, ey - 2, 5, 5, GREEN);
            const bool flap = (((now / 80u) + en.seed) & 1u) != 0;
            tft.fillRect(ex - 6, ey - 3 + (flap ? 0 : 1), 3, 3, ACCENT);
            tft.fillRect(ex + 3, ey - 3 + (flap ? 0 : 1), 3, 3, ACCENT);
            tft.fillRect(ex - 1, ey - 3, 2, 2, FG);
            break;
        }
        case GLK_SPAM:
            tft.fillRoundRect(ex - 5, ey - 4, 11, 8, 2, AMBER);
            tft.fillRect(ex - 3, ey - 2, 7, 1, 0x0000);
            tft.fillRect(ex - 3, ey, 7, 1, 0x0000);
            tft.fillRect(ex - 1, ey + 2, 3, 2, RED);
            break;
        case GLK_TROJAN: {
            if ((en.seed & 1u) == 0) {
                // Disguised as a harmless data packet.
                tft.fillRoundRect(ex - 7, ey - 5, 14, 10, 2, GREEN);
                tft.drawRect(ex - 6, ey - 4, 12, 8, 0x0000);
                tft.drawFastHLine(ex - 4, ey - 1, 8, 0x0000);
                tft.fillRect(ex - 2, ey, 4, 2, 0x0000);
            } else {
                // Disguised as a power-up cell.
                tft.fillRoundRect(ex - 6, ey - 5, 12, 10, 3, AMBER);
                tft.fillRect(ex - 1, ey - 3, 2, 6, FG);
                tft.fillRect(ex - 3, ey - 1, 6, 2, FG);
            }
            if ((((now / 300u) + en.seed) & 1u) != 0) {
                tft.fillRect(ex + 5, ey - 7, 2, 2, FG);
            }
            break;
        }
        case GLK_RANSOM: {
            const bool enraged = (en.hp <= 1);
            uint16_t c = enraged ? (((now / 110u) & 1u) ? RED : AMBER) : GREEN;
            if (en.hit && (int32_t)(now - en.hitAt) < 150) c = FG;
            tft.fillRoundRect(ex - 9, ey - 5, 19, 11, 2, c);
            tft.drawRoundRect(ex - 9, ey - 5, 19, 11, 2, FG);
            tft.fillRect(ex - 5, ey - 2, 3, 5, 0x0000);
            tft.fillRect(ex + 3, ey - 2, 3, 5, 0x0000);
            if (enraged) tft.drawFastVLine(ex, ey - 4, 8, 0x0000);
            break;
        }
        case GLK_PHISH: {
            const bool flash = en.hit && (int32_t)(now - en.hitAt) < 150;
            const uint16_t c = flash ? FG : PURPLE;
            tft.fillRoundRect(ex - 8, ey - 5, 16, 10, 3, c);
            tft.drawRect(ex - 8, ey - 5, 16, 10, AMBER);
            tft.fillCircle(ex, ey, 3, 0x0000);
            tft.drawCircle(ex, ey, 3, AMBER);
            tft.fillRect(ex - 1, ey - 4, 2, 2, AMBER);
            break;
        }
        case GLK_BOMB: {
            int32_t rem = (int32_t)(en.fuseAt - now);
            if (rem < 0) rem = 0;
            const bool urgent = rem < 1800;
            const bool blink = ((now / (urgent ? 90u : 220u)) & 1u) != 0;
            const uint16_t c = blink ? RED : AMBER;
            tft.fillCircle(ex, ey, 7, c);
            tft.fillCircle(ex, ey, 4, 0x0000);
            tft.fillCircle(ex, ey, 2, urgent ? RED : GREEN);
            tft.drawFastVLine(ex, ey - 9, 2, RED);
            const int bw = 14;
            tft.fillRect(ex - bw / 2, ey + 9, bw, 2, DIM);
            if (en.fuseMs > 0 && rem > 0) {
                int fill = (int)((uint32_t)rem * (uint32_t)bw / en.fuseMs);
                if (fill > bw) fill = bw;
                tft.fillRect(ex - bw / 2, ey + 9, fill, 2, urgent ? RED : GREEN);
            }
            break;
        }
        case GLK_SPLIT:
        default:
            tft.fillRoundRect(ex - 4, ey - 3, 9, 7, 2, RED);
            tft.fillRect(ex - 2, ey - 1, 2, 2, FG);
            tft.fillRect(ex + 1, ey - 1, 2, 2, FG);
            break;
    }
}
void glDrawBot(int i, uint32_t now) {
    const GlDdosBot& b = g_glBots[i];
    if (!b.on || !b.visible) return;
    const int w = screenW();
    if (b.x < 2 || b.x > w - 3) return;
    uint16_t c = ACCENT;
    if (b.group == 1) c = AMBER;
    else if (b.group == 2) c = GREEN;
    tft.fillRect(b.x - 2, b.y - 2, 4, 4, c);
    tft.fillRect(b.x - 1, b.y - 1, 2, 2, FG);
    if ((((now / 100u) + b.idx) & 1u) != 0) {
        tft.fillRect(b.x - 4, b.y, 2, 1, DIM);
        tft.fillRect(b.x + 2, b.y, 2, 1, DIM);
    }
}

void drawGalaxyGame() {
    const int w = screenW();
    const int h = screenH();
    const uint32_t now = millis();
    const uint8_t mode = g_glBrief ? 1 : (g_glOver ? 3 : 2);
    const bool reset = (mode != g_glFrameMode);
    if (reset) {
        // New screen or new mode: paint the whole frame once.
        g_glFrameMode = mode;
        memset(&g_glPrev, 0, sizeof g_glPrev);
        g_glPrev.score = -1;
        g_glPrev.wave = -1;
        g_glPrev.lives = -1;
        g_glPrev.hudLeft = -1;
        tft.fillScreen(0x0000);
        glDrawStars(now, w, h);
        tft.drawRect(0, 0, w, h, EDGE);
    }
    const int py = glShipY();
    const int px = g_glPlayerX;
    const bool run = (mode == 2);

    if (mode == 1 || mode == 3) {
        // Brief and game-over screens do not move: draw them once only.
        if (!reset) return;
        char buf[48];
        snprintf(buf, sizeof buf, "SCORE %d", g_glScore);
        text(2, 8, 7, FG, 0x0000, buf);
        snprintf(buf, sizeof buf, "WAVE %d", g_glWave);
        textRight(2, w - 8, 7, ACCENT, 0x0000, buf);
        if (mode == 1) {
            const int bx = 14, bw = w - 28;
            const int bh = 190;
            const int by = (h - bh) / 2 + 4;
            tft.fillRoundRect(bx, by, bw, bh, 14, PANEL);
            tft.drawRoundRect(bx, by, bw, bh, 14, ACCENT);
            textCenter(4, w / 2, by + 28, ACCENT, PANEL, "NEON RAID");
            textCenter(1, w / 2, by + 52, DIM, PANEL, "HACKER SPACE SHOOTER");
            {
                char hb[24];
                snprintf(hb, sizeof hb, "HIGH %d", g_glHigh);
                textCenter(2, w / 2, by + 65, GREEN, PANEL, hb);
            }
            textCenter(1, w / 2, by + 78, FG, PANEL, "YOU: ROOT SHIP");
            textCenter(1, w / 2, by + 94, FG, PANEL, "THEM: SWARM + HEAVY UNITS");
            textCenter(1, w / 2, by + 110, DIM, PANEL, "HEAVIES DROP POWER-UPS");
            textCenter(1, w / 2, by + 126, DIM, PANEL, "SEVER TETHERS / CLEAR DDoS");
            textCenter(1, w / 2, by + 142, DIM, PANEL, "DRAG / < >: MOVE SHIP");
            textCenter(1, w / 2, by + 156, DIM, PANEL, "TAP / SELECT: FIRE PACKETS");
            textCenter(2, w / 2, by + 178, AMBER, PANEL, "TAP TO START");
            return;
        }
    }

    // Top banner lives in the header strip so it never overlaps game sprites.
    bool toastOn = run && g_glToastUntil != 0 &&
                   (int32_t)(g_glToastUntil - now) > 0;
    char toastText[32] = "";
    int toastW = 0, toastX = 0, toastY = 3, toastH = 20;
    if (toastOn) {
        strncpy(toastText, g_glToastText, sizeof toastText - 1);
        toastText[sizeof toastText - 1] = '\0';
        toastW = (int)strlen(toastText) * 6 + 18;
        toastX = (w - toastW) / 2;
    }
    bool toastDraw = false;
    if (run) {
        const bool sameToast = g_glPrev.toastOn && toastOn &&
                               g_glPrev.toastW == toastW &&
                               strcmp(g_glPrev.toastText, toastText) == 0;
        if (!sameToast) {
            if (g_glPrev.toastOn) {
                glClearRawTop(g_glPrev.toastX, g_glPrev.toastY,
                              g_glPrev.toastX + g_glPrev.toastW - 1,
                              g_glPrev.toastY + g_glPrev.toastH - 1, now);
                g_glPrev.score = -1;
                g_glPrev.wave = -1;
            }
            toastDraw = toastOn;
            if (!toastOn) {
                g_glPrev.toastOn = false;
                g_glPrev.toastText[0] = '\0';
            }
        }
    }

    char buf[48];
    if (g_glPrev.score != g_glScore) {
        snprintf(buf, sizeof buf, "SCORE %d", g_glScore);
        text(2, 8, 7, FG, 0x0000, buf);
        g_glPrev.score = g_glScore;
    }
    if (g_glPrev.wave != g_glWave) {
        snprintf(buf, sizeof buf, "WAVE %d", g_glWave);
        textRight(2, w - 8, 7, ACCENT, 0x0000, buf);
        g_glPrev.wave = g_glWave;
    }
    if (g_glPrev.lives != g_glLives) {
        snprintf(buf, sizeof buf, "ROOT x%d", g_glLives);
        textCenter(1, w / 2, h - 10, DIM, 0x0000, buf);
        g_glPrev.lives = g_glLives;
    }
    if (run && toastDraw) {
        tft.fillRoundRect(toastX, toastY, toastW, toastH, 6, 0x0000);
        tft.drawRoundRect(toastX, toastY, toastW, toastH, 6, AMBER);
        textCenter(1, w / 2, toastY + toastH / 2, FG, 0x0000, toastText);
    }

    // DDoS remaining counter only redraws when the number changes.
    if (run) {
        const bool hudOn = g_glChallenge;
        const int hudLeft = g_glDdosLeft < 0 ? 0 : g_glDdosLeft;
        if (hudOn != g_glPrev.hudOn || (hudOn && hudLeft != g_glPrev.hudLeft)) {
            if (g_glPrev.hudOn) {
                glClearRaw(w / 2 - 36, 24, w / 2 + 35, 34, now);
            }
            if (hudOn) {
                snprintf(buf, sizeof buf, "DDoS %d", hudLeft);
                textCenter(1, w / 2, 30, ACCENT, 0x0000, buf);
            }
        }
    }

    // Erase old Logic Bomb rings before repainting all current objects.
    if (run) {
        for (int i = 0; i < GL_BLASTS; i++) {
            if (!g_glPrev.blastOn[i]) continue;
            const int r = g_glPrev.blastR[i];
            glDrawBlastRing(g_glPrev.blastX[i], g_glPrev.blastY[i], r, 0, 0, 0);
            glStarsInRect(g_glPrev.blastX[i] - r - 1, g_glPrev.blastY[i] - r - 1,
                          g_glPrev.blastX[i] + r + 1, g_glPrev.blastY[i] + r + 1, now);
        }
    }
    for (int i = 0; i < GL_BLASTS; i++) {
        if (!g_glBlasts[i].on) continue;
        glDrawBlastRing(g_glBlasts[i].x, g_glBlasts[i].y,
                        glBlastRadius(g_glBlasts[i], now), RED, AMBER, RED);
    }

    // Tether is thin, so clear only its old/new beam and hook boxes.
    if (run && g_glPrev.tetherOn) {
        glClearRaw(g_glPrev.tetherX - 2, g_glPrev.tetherTop,
                   g_glPrev.tetherX + 2, g_glPrev.tetherBottom, now);
        glClearRaw(g_glPrev.tetherX - 6, g_glPrev.tetherBottom - 4,
                   g_glPrev.tetherX + 6, g_glPrev.tetherBottom + 3, now);
    }
    if (g_glTetherOn) {
        glClearRaw(g_glTetherX - 2, g_glTetherTop,
                   g_glTetherX + 2, g_glTetherBottom, now);
        glClearRaw(g_glTetherX - 6, g_glTetherBottom - 4,
                   g_glTetherX + 6, g_glTetherBottom + 3, now);
        glDrawTether(now);
    }

    // Enemies update in place: clear the new box, draw over the old frame.
    for (int e = 0; e < GL_ENEMIES; e++) {
        const bool curOn = g_glEnemies[e].on;
        int ex = 0, ey = 0, hw = 0, hh = 0;
        if (curOn) {
            glEnemyPos(e, now, ex, ey);
            glEnemyHalf(g_glEnemies[e].kind, hw, hh);
        }
        if (run && g_glPrev.enemyOn[e]) {
            int ohw, ohh;
            glEnemyHalf(g_glPrev.enemyKind[e], ohw, ohh);
            glEraseOldNotNew(g_glPrev.enemyX[e] - ohw, g_glPrev.enemyY[e] - ohh,
                             g_glPrev.enemyX[e] + ohw, g_glPrev.enemyY[e] + ohh,
                             curOn, ex - hw, ey - hh, ex + hw, ey + hh, now);
        }
        if (curOn) {
            glClearRaw(ex - hw, ey - hh, ex + hw, ey + hh, now);
            glDrawEnemy(e, ex, ey, now);
        }
    }

    // Player ship (blinks briefly after a hit).
    const bool blink = (int32_t)(g_glInvulnUntil - now) > 0 && ((now / 90u) & 1u);
    const bool shipOn = !blink && !g_glOver;
    if (run && g_glPrev.shipOn) {
        glEraseOldNotNew(g_glPrev.shipX - 10, g_glPrev.shipY - 12,
                         g_glPrev.shipX + 10, g_glPrev.shipY + 8,
                         shipOn, px - 10, py - 12, px + 10, py + 8, now);
    }
    if (shipOn) {
        glClearRaw(px - 10, py - 12, px + 10, py + 8, now);
        tft.fillRect(px - 1, py - 11, 2, 9, FG);
        tft.fillRect(px - 6, py - 2, 12, 6, ACCENT);
        tft.fillRect(px - 9, py + 3, 4, 3, ACCENT);
        tft.fillRect(px + 5, py + 3, 4, 3, ACCENT);
        tft.fillRect(px - 2, py - 6, 4, 5, FG);
        tft.fillRect(px - 1, py - 1, 2, 2, 0x0000);
    }

    // Shot packets.
    for (int i = 0; i < GL_BULLETS; i++) {
        const bool curOn = g_glShots[i].on;
        int nx0 = 0, ny0 = 0, nx1 = 0, ny1 = 0;
        if (curOn) glShotBox(g_glShots[i].x, g_glShots[i].y, nx0, ny0, nx1, ny1);
        if (run && g_glPrev.shotOn[i]) {
            int ox0, oy0, ox1, oy1;
            glShotBox(g_glPrev.shotX[i], g_glPrev.shotY[i], ox0, oy0, ox1, oy1);
            glEraseOldNotNew(ox0, oy0, ox1, oy1, curOn, nx0, ny0, nx1, ny1, now);
        }
        if (!curOn) continue;
        glClearRaw(nx0, ny0, nx1, ny1, now);
        tft.fillRect(g_glShots[i].x - 1, g_glShots[i].y, 2, 6, FG);
        tft.fillRect(g_glShots[i].x - 2, g_glShots[i].y + 5, 4, 2, ACCENT);
    }
    for (int i = 0; i < GL_EBULLETS; i++) {
        const bool curOn = g_glEShots[i].on;
        int nx0 = 0, ny0 = 0, nx1 = 0, ny1 = 0;
        if (curOn) glShotBox(g_glEShots[i].x, g_glEShots[i].y, nx0, ny0, nx1, ny1);
        if (run && g_glPrev.eshotOn[i]) {
            int ox0, oy0, ox1, oy1;
            glShotBox(g_glPrev.eshotX[i], g_glPrev.eshotY[i], ox0, oy0, ox1, oy1);
            glEraseOldNotNew(ox0, oy0, ox1, oy1, curOn, nx0, ny0, nx1, ny1, now);
        }
        if (!curOn) continue;
        glClearRaw(nx0, ny0, nx1, ny1, now);
        if (g_glEShots[i].kind == 1) {
            // Spambot junk pop-up.
            tft.fillRect(g_glEShots[i].x - 2, g_glEShots[i].y, 5, 5, AMBER);
            tft.drawRect(g_glEShots[i].x - 2, g_glEShots[i].y, 5, 5, RED);
            tft.fillRect(g_glEShots[i].x - 1, g_glEShots[i].y + 1, 3, 2, 0x0000);
        } else {
            tft.fillRect(g_glEShots[i].x - 2, g_glEShots[i].y + 1, 4, 2, AMBER);
            tft.fillRect(g_glEShots[i].x - 1, g_glEShots[i].y, 2, 6, RED);
        }
    }

    // Falling power-up capsules.
    for (int i = 0; i < GL_POWERUPS; i++) {
        const bool curOn = g_glPowers[i].on;
        int nx0 = 0, ny0 = 0, nx1 = 0, ny1 = 0;
        if (curOn) {
            nx0 = g_glPowers[i].x - 8;
            ny0 = g_glPowers[i].y - 7;
            nx1 = g_glPowers[i].x + 8;
            ny1 = g_glPowers[i].y + 7;
        }
        if (run && g_glPrev.puOn[i]) {
            glEraseOldNotNew(g_glPrev.puX[i] - 8, g_glPrev.puY[i] - 7,
                             g_glPrev.puX[i] + 8, g_glPrev.puY[i] + 7,
                             curOn, nx0, ny0, nx1, ny1, now);
        }
        if (!curOn) continue;
        glClearRaw(nx0, ny0, nx1, ny1, now);
        const int pxp = g_glPowers[i].x;
        const int pyp = g_glPowers[i].y;
        const uint8_t k = g_glPowers[i].kind;
        const uint16_t pc = (k == GLP_RAPID) ? AMBER : (k == GLP_ROOT ? GREEN : ACCENT);
        tft.fillRoundRect(pxp - 7, pyp - 6, 15, 13, 4, 0x0000);
        tft.drawRoundRect(pxp - 7, pyp - 6, 15, 13, 4, pc);
        if (k == GLP_RAPID) {
            // Fast bars.
            tft.fillRect(pxp - 4, pyp - 3, 2, 6, pc);
            tft.fillRect(pxp - 1, pyp - 3, 2, 6, pc);
            tft.fillRect(pxp + 2, pyp - 3, 2, 6, pc);
        } else if (k == GLP_SPREAD) {
            // Three fanning shots.
            tft.fillRect(pxp - 1, pyp - 3, 2, 4, pc);
            tft.fillRect(pxp - 5, pyp - 1, 2, 4, pc);
            tft.fillRect(pxp + 3, pyp - 1, 2, 4, pc);
            tft.fillRect(pxp - 1, pyp + 1, 2, 2, pc);
        } else {
            // Plus sign: extra root.
            tft.fillRect(pxp - 1, pyp - 4, 2, 8, pc);
            tft.fillRect(pxp - 4, pyp - 1, 8, 2, pc);
        }
    }

    // DDoS Swarm challenge bots.
    for (int i = 0; i < GL_DDOS; i++) {
        const bool curOn = g_glBots[i].on && g_glBots[i].visible &&
                           g_glBots[i].x >= 2 && g_glBots[i].x <= w - 3;
        bool oldOn = false;
        if (run && g_glPrev.botOn[i]) oldOn = true;
        if (oldOn) {
            glEraseOldNotNew(g_glPrev.botX[i] - 5, g_glPrev.botY[i] - 4,
                             g_glPrev.botX[i] + 5, g_glPrev.botY[i] + 4,
                             curOn, g_glBots[i].x - 5, g_glBots[i].y - 4,
                             g_glBots[i].x + 5, g_glBots[i].y + 4, now);
        }
        if (curOn) {
            glClearRaw(g_glBots[i].x - 5, g_glBots[i].y - 4,
                       g_glBots[i].x + 5, g_glBots[i].y + 4, now);
            glDrawBot(i, now);
        }
    }

    // Hit flash.
    const bool flashOn = (int32_t)(g_glFlashUntil - now) > 0;
    if (run && g_glPrev.flashOn) {
        glEraseOldNotNew(g_glPrev.flashX - 9, g_glPrev.flashY - 9,
                         g_glPrev.flashX + 9, g_glPrev.flashY + 9,
                         flashOn, g_glFlashX - 9, g_glFlashY - 9,
                         g_glFlashX + 9, g_glFlashY + 9, now);
    }
    if (flashOn) {
        glClearRaw(g_glFlashX - 9, g_glFlashY - 9,
                   g_glFlashX + 9, g_glFlashY + 9, now);
        tft.fillRect(g_glFlashX - 8, g_glFlashY, 16, 1, AMBER);
        tft.fillRect(g_glFlashX, g_glFlashY - 8, 1, 16, AMBER);
    }

    if (run) {
        g_glPrev.shipOn = shipOn;
        g_glPrev.shipX = px;
        g_glPrev.shipY = py;
        for (int e = 0; e < GL_ENEMIES; e++) {
            g_glPrev.enemyOn[e] = g_glEnemies[e].on;
            g_glPrev.enemyKind[e] = g_glEnemies[e].kind;
            if (g_glEnemies[e].on) {
                glEnemyPos(e, now, g_glPrev.enemyX[e], g_glPrev.enemyY[e]);
            }
        }
        for (int i = 0; i < GL_BULLETS; i++) {
            g_glPrev.shotOn[i] = g_glShots[i].on;
            g_glPrev.shotX[i] = g_glShots[i].x;
            g_glPrev.shotY[i] = g_glShots[i].y;
        }
        for (int i = 0; i < GL_EBULLETS; i++) {
            g_glPrev.eshotOn[i] = g_glEShots[i].on;
            g_glPrev.eshotX[i] = g_glEShots[i].x;
            g_glPrev.eshotY[i] = g_glEShots[i].y;
        }
        for (int i = 0; i < GL_DDOS; i++) {
            const bool on = g_glBots[i].on && g_glBots[i].visible &&
                            g_glBots[i].x >= 2 && g_glBots[i].x <= w - 3;
            g_glPrev.botOn[i] = on;
            g_glPrev.botX[i] = g_glBots[i].x;
            g_glPrev.botY[i] = g_glBots[i].y;
        }
        for (int i = 0; i < GL_POWERUPS; i++) {
            g_glPrev.puOn[i] = g_glPowers[i].on;
            g_glPrev.puX[i] = g_glPowers[i].x;
            g_glPrev.puY[i] = g_glPowers[i].y;
        }
        g_glPrev.tetherOn = g_glTetherOn;
        g_glPrev.tetherX = g_glTetherX;
        g_glPrev.tetherTop = g_glTetherTop;
        g_glPrev.tetherBottom = g_glTetherBottom;
        for (int i = 0; i < GL_BLASTS; i++) {
            g_glPrev.blastOn[i] = g_glBlasts[i].on;
            g_glPrev.blastX[i] = g_glBlasts[i].x;
            g_glPrev.blastY[i] = g_glBlasts[i].y;
            g_glPrev.blastR[i] = g_glBlasts[i].on ? glBlastRadius(g_glBlasts[i], now) : 0;
        }
        g_glPrev.flashOn = flashOn;
        g_glPrev.flashX = g_glFlashX;
        g_glPrev.flashY = g_glFlashY;
        g_glPrev.toastOn = toastOn;
        g_glPrev.toastX = toastX;
        g_glPrev.toastY = toastY;
        g_glPrev.toastW = toastW;
        g_glPrev.toastH = toastH;
        strncpy(g_glPrev.toastText, toastText, sizeof g_glPrev.toastText - 1);
        g_glPrev.toastText[sizeof g_glPrev.toastText - 1] = '\0';
        g_glPrev.hudOn = g_glChallenge;
        g_glPrev.hudLeft = g_glDdosLeft < 0 ? 0 : g_glDdosLeft;
    }

    if (g_glOver) {
        const int bx = 18, bw = w - 36;
        const int by = h / 2 - 58;
        tft.fillRoundRect(bx, by, bw, 116, 12, PANEL);
        tft.drawRoundRect(bx, by, bw, 116, 12, RED);
        textCenter(2, w / 2, by + 22, RED, PANEL, "KERNEL PANIC");
        snprintf(buf, sizeof buf, "SWARM WON  WAVE %d", g_glWave);
        textCenter(1, w / 2, by + 46, DIM, PANEL, buf);
        snprintf(buf, sizeof buf, "SCORE %d", g_glScore);
        textCenter(2, w / 2, by + 68, FG, PANEL, buf);
        snprintf(buf, sizeof buf, "HIGH %d", g_glHigh);
        textCenter(1, w / 2, by + 86, GREEN, PANEL, buf);
        textCenter(1, w / 2, by + 102, ACCENT, PANEL, "TAP TO RETRY");
    }
}
}  // namespace

namespace ui {

void begin() {
    Preferences prefs;
    if (prefs.begin("sigfield", true)) {
        g_theme = prefs.getUChar("theme", 0);
        g_portrait = prefs.getUChar("portrait", 0) != 0;
        g_flip = prefs.getUChar("flip", 0) != 0;
        g_soundPct = prefs.getUChar("sndPct", 70);
        g_alertMode = prefs.getUChar("alertMode", 0) != 0 ? 1 : 0;
        g_uiBrt = prefs.getUChar("uiBrt", 100);
        String savedText = prefs.getString("termTxt", "");
        trimTermText(savedText.c_str(), g_termText, sizeof g_termText);
        g_mzHigh = prefs.getInt("mzHi", 0);
        g_glHigh = prefs.getInt("glHi", 0);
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
    if (g_termText[0] == '\0') {
        strncpy(g_termText, "SIGNAL INTELGO", sizeof g_termText - 1);
        g_termText[sizeof g_termText - 1] = '\0';
    }
    applyTheme(g_theme);
    speaker::setVolume(g_soundPct);

    tft.init();
    // Attaky: rotation 2 is portrait (240x320), 3 is landscape (320x240);
    // 0 and 1 are the same two turned 180 degrees.
    tft.setRotation(tftRotation());
    hw::panelBacklight(g_uiBrt);
    tft.fillScreen(BG);
    tft.setTextPadding(0);
    tft.setTextWrap(false);
    g_prev = Prev();
    resetRowState();
}

void backlight(uint8_t pct) {
    if (pct > 100) pct = 100;
    hw::panelBacklight(pct);
}

bool portrait() { return g_portrait; }

void setPortrait(bool on) {
    if (g_portrait == on) return;
    g_portrait = on;
    saveSetting("portrait", on ? 1 : 0);
    tft.setRotation(tftRotation());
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
    hw::panelBacklight(g_uiBrt);
}

const char* calcDisplay() { return g_calcEntry; }

void gameStart() {
    // Opening the game shows the boot briefing; play starts on the first tap.
    mzCommitHigh();
    g_mzFullRedraw = true;
    g_mzClearFrame = true;
    g_mzMaze = 0;
    mzResetPcs();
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
    if (!g_mzOn) return false;
    if (g_mzOver) return false;
    mzStep(now);
    return true;  // redraw every frame so sprite motion stays smooth
}

bool gameSpotted() {
    return g_mzOn && !g_mzOver && millis() < g_mzSpottedUntil;
}

void galaxyStart() {
    glCommitHigh();
    g_glBrief = true;
    g_glFrameMode = 0;
    g_glOn = false;
    g_glOver = false;
    g_glScore = 0;
    g_glLives = 3;
    g_glWave = 1;
    g_glPlayerX = screenW() / 2;
    g_glLastStep = 0;
    g_glToastUntil = 0;
    g_glToastText[0] = '\0';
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

void galaxyFire() { glFire(millis()); }

void galaxyTap(int x, int y) {
    (void)x;
    (void)y;
    if (g_glBrief || g_glOver) {
        glStartRun(millis());
        return;
    }
    galaxyFire();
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
    // GHOAZE and NEON RAID fill the whole panel.
    const bool fullGame = (v.screen == UI_GHOSTMAZE || v.screen == UI_GALAXY);
    static bool gameFit = false;
    if (fullGame && !gameFit) {
        gameFit = true;
        tft.fillScreen(BG);
        tft.setTextPadding(0);
        tft.setTextWrap(false);
        g_prev = Prev();
        resetRowState();
    } else if (!fullGame && gameFit) {
        gameFit = false;
        tft.fillScreen(BG);
        tft.setTextPadding(0);
        tft.setTextWrap(false);
        g_prev = Prev();
        resetRowState();
    }
    int fc = 2;
    if (v.screen == UI_HUNT) fc = 3;
    if (v.screen == UI_LORA_SPECTRUM) fc = 3;
    if (v.screen == UI_LORA_ACTIVITY || v.screen == UI_LORA_CAPTURE) fc = 4;
    if (fullGame) fc = 0;
    g_footCount = fc;

    if (v.screen != UI_SDR && !fullGame) {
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
            // Redraw from the start every time: clear the whole strip, then fill.
            headerBarFill(0, 100, HEAD);
            if (bar > 0) headerBarFill(0, bar, ACCENT);
            g_prev.scanBar = bar;
        }
    } else if (g_prev.screen != v.screen) {
        // SDR and full-screen games: force the header to redraw on return.
        g_prev.headerState = -1;
        g_prev.scanBar = -1;
    }

    const bool screenChanged = (v.screen != g_prev.screen);
    if (v.screen != g_prev.screen) {
        const int clearTop = (v.screen == UI_SDR || fullGame) ? 0 : BODY_Y;
        tft.fillRect(0, clearTop, screenW(), footY() - clearTop, BG);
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
        } else if (v.screen == UI_SDR) {
            drawBezelPanel(0, sdrPanelY(), screenW(), sdrPanelH(), PANEL_R, PANEL_R, PANEL, EDGE);
        } else if (v.screen == UI_TOOLS) {
            drawPanel(TOOLS_PANEL_Y, toolsPanelH());
        } else if (v.screen == UI_GAMES) {
            drawPanel(TOOLS_PANEL_Y, toolsPanelH());
        } else if (isLoraToolScreen(v.screen)) {
            const char* title = auxTitle(v.screen);
            if (title[0] != '\0') text(2, CHIP_X0 + 6, CHIP_Y + 3, FG, BG, title);
            drawPanel(LIST_PANEL_Y, listPanelH());
            if (v.screen == UI_LORA_SPECTRUM || v.screen == UI_LORA_ACTIVITY) g_loraChromeDirty = true;
        } else if (v.screen == UI_PREFS) {
            drawPanel(SETTINGS_PANEL_Y, settingsPanelH());
        } else if (v.screen == UI_GHOSTMAZE || v.screen == UI_GALAXY) {
            // Full-screen games paint their own frame.
        } else if (isAuxScreen(v.screen)) {
            const char* title = auxTitle(v.screen);
            if (title[0] != '\0') text(2, CHIP_X0 + 6, CHIP_Y + 3, FG, BG, title);
            drawPanel(LIST_PANEL_Y, listPanelH());
        }
        g_prev.screen = v.screen;
    }

    if (v.screen == UI_DETAIL) {
        renderDetail(v);
    } else if (v.screen == UI_SETTINGS) {
        renderSettings(v);
    } else if (v.screen == UI_PREFS) {
        renderPrefs(v);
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
    } else if (isLoraToolScreen(v.screen)) {
        renderLoraTool(v);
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
    else if (v.screen == UI_HUNT) maskPanelCorners(HUNT_PANEL_Y, huntPanelH());
    else if (v.screen == UI_ENUM) maskPanelCorners(ENUM_PANEL_Y, enumPanelH());
    else if (v.screen == UI_TOOLS) maskPanelCorners(TOOLS_PANEL_Y, toolsPanelH());
    else if (v.screen == UI_GAMES) maskPanelCorners(TOOLS_PANEL_Y, toolsPanelH());
    else if (v.screen == UI_SETTINGS || v.screen == UI_PREFS)
        maskPanelCorners(SETTINGS_PANEL_Y, settingsPanelH());
    else if (v.screen == UI_CALC) maskPanelCorners(CALC_PANEL_Y, calcPanelH());
    else if (isLoraToolScreen(v.screen) || isAuxScreen(v.screen))
        maskPanelCorners(LIST_PANEL_Y, listPanelH());

    if (!fullGame) {
        renderFooter(v);
    } else if (g_prev.footCount != 0) {
        // No footer in the full-screen games; force a footer redraw on return.
        for (int i = 0; i < FOOT_MAX; i++) g_prev.foot[i] = FooterButton();
        g_prev.footCount = 0;
    }
    ;
}

}  // namespace ui
