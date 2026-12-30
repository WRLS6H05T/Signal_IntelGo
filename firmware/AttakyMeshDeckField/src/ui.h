// The 320x240 landscape / 240x320 portrait screen: list, detail, status and
// settings, driven by touch.
//
// Layout helpers are shared with main.cpp so the touch hit zones match the
// drawn buttons exactly in both orientations.

#pragma once

#include <stdint.h>

#include "lora.h"

enum UiScreen : uint8_t {
    UI_LIST = 0,
    UI_DETAIL = 1,
    UI_STATUS = 2,
    UI_SETTINGS = 3,
    UI_HUNT = 4,
    UI_ENUM = 5,
    UI_TOOLS = 6,
    UI_CHANNELS = 7,
    UI_PROBES = 8,
    UI_WPS = 9,
    UI_SECURITY = 10,
    UI_ALERTS = 11,
    UI_PHANTOM = 12,
    UI_PACKETMON = 13,
    UI_SPAM = 14,
    UI_SDR = 15,
    UI_BLEWATCH = 16,
    UI_HIDDEN = 17,
    UI_CLIENTS = 18,
    UI_OPENAPS = 19,
    UI_TWINS = 20,
    UI_TERMEDIT = 21,
    UI_BLEPHANTOM = 22,
    UI_CALC = 25,
    UI_GHOSTMAZE = 26,
    UI_PREFS = 27,
    UI_GAMES = 28,
    UI_GALAXY = 29,
    UI_LORA = 30,
    UI_LORA_SPECTRUM = 31,
    UI_LORA_ACTIVITY = 32,
    UI_LORA_CAPTURE = 33,
    UI_LORA_METER = 34
};

namespace ui {

extern bool g_portrait;
extern int g_footCount;

inline int screenW() { return g_portrait ? 240 : 320; }
inline int screenH() { return g_portrait ? 320 : 240; }

constexpr int SDR_FREQ_MIN = 2300;
constexpr int SDR_FREQ_MAX = 2600;
constexpr int SDR_FREQ_DEFAULT = 2437;
constexpr int SDR_ZOOM_COUNT = 4;
inline int sdrSpanMhz(int zoom) {
    if (zoom < 0) zoom = 0;
    if (zoom >= SDR_ZOOM_COUNT) zoom = SDR_ZOOM_COUNT - 1;
    return 16 >> zoom;  // 16, 8, 4, 2 MHz
}

// CYD full-rectangle layout: every bar and panel touches the screen edges.
constexpr int HEAD_Y = 0;
constexpr int HEAD_H = 34;
inline int headW() { return screenW(); }
inline int headX() { return 0; }

constexpr int BODY_Y = HEAD_H;
constexpr int CHIP_COUNT = 3;
constexpr int CHIP_X0 = 1;
constexpr int CHIP_Y = BODY_Y + 2;
constexpr int CHIP_H = 22;
constexpr int CHIP_GAP = 2;
inline int chipW() {
    return (screenW() - 2 * CHIP_X0 - (CHIP_COUNT - 1) * CHIP_GAP) / CHIP_COUNT;
}
inline int chipPitch() { return chipW() + CHIP_GAP; }
inline int chipWAt(int i) {
    const int x = CHIP_X0 + i * chipPitch();
    return (i == CHIP_COUNT - 1) ? screenW() - CHIP_X0 - x : chipW();
}

constexpr int PANEL_X = 0;
constexpr int PANEL_R = 10;  // Rounded corners with a full-screen layout
inline int panelW() { return screenW(); }

constexpr int LIST_PANEL_Y = CHIP_Y + CHIP_H + 2;
constexpr int LIST_Y = LIST_PANEL_Y + 1;
constexpr int ROW_X = 10;
inline int rowW() { return screenW() - 2 * ROW_X; }
inline int rowH() { return g_portrait ? 24 : 24; }
inline int visibleRows() { return g_portrait ? 8 : 5; }
inline int listPanelH() { return screenH() - CHIP_H - 6 - LIST_PANEL_Y; }

// Footer buttons: full-width row near the bottom edge with rounded buttons.
constexpr int FOOT_H = CHIP_H;
constexpr int FOOT_MAX = 5;
constexpr int FOOT_MARGIN = 2;
constexpr int FOOT_GAP = 4;
inline int footerCount() { return g_footCount; }
inline int footY() { return screenH() - FOOT_H - 2; }
inline int footW() {
    const int n = footerCount();
    return (screenW() - 2 * FOOT_MARGIN - (n - 1) * FOOT_GAP) / (n > 0 ? n : 1);
}
inline int footPitch() { return footW() + FOOT_GAP; }
inline int footX(int slot) { return FOOT_MARGIN + slot * footPitch(); }
inline int footSlotW(int slot) {
    const int x = footX(slot);
    return (slot == footerCount() - 1) ? screenW() - FOOT_MARGIN - x : footW();
}

constexpr int DETAIL_PANEL_Y = BODY_Y;
constexpr int DETAIL_CONTENT_H = 145;
inline int detailPanelH() { return footY() - DETAIL_PANEL_Y; }
inline int detailTop() { return DETAIL_PANEL_Y + (detailPanelH() - DETAIL_CONTENT_H) / 2; }
// Signal HUD action buttons: HUNT, MON/ENUM, and SCAN CLIENTS for Wi-Fi APs.
// Portrait: one row at the bottom of the signal panel. Landscape: one column
// at the right side of the signal panel.
inline int detailBtnCount(bool wifiAp) { return wifiAp ? 3 : 2; }
inline void detailBtnRect(int count, int i, int& bx, int& by, int& bw, int& bh) {
    bh = 24;
    if (g_portrait) {
        const int panelBottom = DETAIL_PANEL_Y + detailPanelH();
        const int x0 = PANEL_X + 10;
        const int total = panelW() - 20;
        const int gap = 5;
        if (count == 3) {
            const int w1 = 56, w2 = 56;
            if (i == 0) {
                bx = x0;
                bw = w1;
            } else if (i == 1) {
                bx = x0 + w1 + gap;
                bw = w2;
            } else {
                bx = x0 + w1 + w2 + 2 * gap;
                bw = total - w1 - w2 - 2 * gap;
            }
        } else {
            bw = (total - gap) / 2;
            bx = x0 + i * (bw + gap);
        }
        by = panelBottom - 9 - bh;
    } else {
        bw = 86;
        const int gap = 5;
        bx = PANEL_X + panelW() - 8 - bw;
        const int total = count * bh + (count - 1) * gap;
        by = detailTop() + (DETAIL_CONTENT_H - total) / 2 + i * (bh + gap);
    }
}
inline int detailBtnAt(int x, int y, int count) {
    for (int i = 0; i < count; i++) {
        int bx, by, bw, bh;
        detailBtnRect(count, i, bx, by, bw, bh);
        if (x >= bx && x < bx + bw && y >= by && y < by + bh) return i;
    }
    return -1;
}

// Action buttons inside the rounded panel of tool pages.
constexpr int HUD_BTN_H = 22;
inline void hudBtnRect(int rowY, int rowH, int count, int i, int& bx, int& by, int& bw, int& bh) {
    const int x0 = PANEL_X + 12;
    const int total = panelW() - 24;
    const int gap = 6;
    bw = (total - (count - 1) * gap) / count;
    bx = x0 + i * (bw + gap);
    by = rowY;
    bh = rowH;
}
inline int hudBtnAt(int x, int y, int rowY, int rowH, int count) {
    for (int i = 0; i < count; i++) {
        int bx, by, bw, bh;
        hudBtnRect(rowY, rowH, count, i, bx, by, bw, bh);
        if (x >= bx && x < bx + bw && y >= by && y < by + bh) return i;
    }
    return -1;
}
inline int chanBtnY() { return LIST_PANEL_Y + listPanelH() - 26; }
inline int phantomBtnY() { return LIST_PANEL_Y + listPanelH() - 28; }
inline int pmBtnY() { return LIST_PANEL_Y + listPanelH() - 26; }
inline int spamBtnH() { return g_portrait ? 22 : 18; }
inline int spamBtnY() { return LIST_Y + 5 * rowH() + 2; }
inline int blephBtnY() { return LIST_Y + 4 * rowH() + 4; }
// Alerts page keeps one row free at the bottom for the SOUND/VIBRATE toggle.
inline int alertRows() {
    const int n = visibleRows() - 1;
    return n < 1 ? 1 : n;
}
inline int alertBtnY() { return LIST_Y + alertRows() * rowH() + 4; }
inline int termBtnY() { return LIST_PANEL_Y + listPanelH() - 26; }

constexpr int STATUS_PANEL_Y = LIST_PANEL_Y;
constexpr int STATUS_ROWS = 9;
inline int statusPanelH() { return footY() - STATUS_PANEL_Y; }
inline int statusPitch() { return g_portrait ? 25 : 15; }

constexpr int THEME_COUNT = 9;
constexpr int THEME_CLASSIC = 0;
constexpr int THEME_TERMINAL = 8;
constexpr int SETTINGS_PANEL_Y = BODY_Y;
constexpr int SETTING_ROWS = 5;
constexpr int SETTING_TIME_BTN_W = 34;
constexpr int SETTING_TIME_GAP = 3;
inline int settingsPanelH() { return footY() - SETTINGS_PANEL_Y; }
inline int settingsTop() { return SETTINGS_PANEL_Y + 5; }
inline int settingsAvailH() { return footY() - 8 - settingsTop(); }
// Large row at the bottom of the panel.
inline int settingRow3H() {
    int h = settingsAvailH() * 33 / 100;
    if (h < 34) h = 34;
    return h;
}
inline int settingRow3Y() { return footY() - 8 - 4 - settingRow3H(); }
inline int settingRowPitch() {
    const int p = settingsAvailH() / SETTING_ROWS;
    return p < 22 ? 22 : p;
}
inline int settingBtnH() {
    int h = settingRowPitch() - 8;
    if (h < 14) h = 14;
    if (h > 34) h = 34;
    return h;
}
inline int settingsCtlX() { return PANEL_X + 8; }
inline int settingsCtlW() { return panelW() - 16; }
// Setup menu: one large SETTINGS button above the TOOLS / STATUS / GAMES grid.
inline int setupOpenX() { return settingsCtlX(); }
inline int setupOpenY() { return settingsTop() + 2; }
inline int setupOpenW() { return settingsCtlW(); }
inline int setupOpenH() {
    int h = settingsAvailH() * 40 / 100;
    if (h < 44) h = 44;
    return h;
}
inline bool setupOpenAt(int x, int y);
// Setup grid under SETTINGS: TOOLS / STATUS, GAMES (two large rows).
inline int setupCellW() { return (settingsCtlW() - 6) / 2; }
inline int setupGridX(int col) { return settingsCtlX() + col * (setupCellW() + 6); }
inline int setupGridY0() { return setupOpenY() + setupOpenH() + 6; }
inline int setupGridH() {
    const int bottom = footY() - 8 - 4;
    const int h = (bottom - setupGridY0() - 6) / 2;
    return h < 18 ? 18 : h;
}
inline int setupGridY(int row) { return setupGridY0() + row * (setupGridH() + 6); }
inline bool setupCellAt(int col, int row, int x, int y) {
    const int bx = setupGridX(col);
    const int by = setupGridY(row);
    return x >= bx && x < bx + setupCellW() && y >= by && y < by + setupGridH();
}
inline bool setupClockAt(int x, int y) { (void)x; (void)y; return false; }
inline bool setupToolsAt(int x, int y) { return setupCellAt(0, 0, x, y); }
inline bool setupStatusAt(int x, int y) { return setupCellAt(1, 0, x, y); }
inline bool setupGamesAt(int x, int y) { return setupCellAt(0, 1, x, y) || setupCellAt(1, 1, x, y); }

inline int setBtnW() { return (settingsCtlW() - 4) / 2; }
inline int setThemeW() { return settingsCtlW(); }
inline int settingLabelY(int row) { return settingsTop() + row * settingRowPitch(); }
inline int settingRowY(int row) { return settingLabelY(row) + 8; }
inline int settingThemeX() { return settingsCtlX(); }
inline int settingThemeY() { return settingRowY(0); }
inline int settingOrientX(int i) { return settingsCtlX() + i * (setBtnW() + 4); }
inline int settingOrientY() { return settingRowY(1); }
// Setup row 2: SOUND and FLIP 180 buttons.
inline int settingSoundX() { return settingsCtlX(); }
inline int settingSoundY() { return settingRowY(2); }
inline int settingSoundW() { return setBtnW(); }
inline int settingFlipX() { return settingsCtlX(); }
inline int settingFlipY() { return settingRowY(2); }
inline int settingFlipW() { return setThemeW(); }
// Setup row 3: UI brightness, two buttons DIM - and BRT +.
inline int settingBrightX(int i) { return settingsCtlX() + i * (setBtnW() + 4); }
inline int settingBrightY() { return settingRowY(3); }
// Bottom row: three large buttons.
inline int settingRow3W() { return (settingsCtlW() - 2 * 6) / 3; }
inline int settingRow3X(int i) { return settingsCtlX() + i * (settingRow3W() + 6); }
inline int settingToolsX() { return settingRow3X(1); }
inline int settingToolsY() { return settingRow3Y(); }
inline int settingToolsW() { return settingRow3W(); }
inline int settingStatusX() { return settingRow3X(2); }
inline int settingStatusY() { return settingRow3Y(); }
inline int settingStatusW() { return settingRow3W(); }
constexpr int HUNT_PANEL_Y = BODY_Y;
constexpr int HUNT_CONTENT_H = 150;
inline int huntPanelH() { return footY() - HUNT_PANEL_Y; }

constexpr int ENUM_PANEL_Y = BODY_Y;
inline int enumPanelH() { return footY() - ENUM_PANEL_Y; }
inline int enumLinesPerPage() {
    const int per = (enumPanelH() - 36) / 12;
    return per < 1 ? 1 : per;
}
inline int enumPages(const char* text) {
    if (text == nullptr) return 1;
    int lines = 1;
    for (const char* p = text; *p; p++) {
        if (*p == '\n') lines++;
    }
    const int per = enumLinesPerPage();
    const int pages = (lines + per - 1) / per;
    return pages < 1 ? 1 : pages;
}

/** Touch hit zone of a drawn chip: returns 0..2, or -1 outside all chips. */
inline int chipAt(int x, int y) {
    if (y < CHIP_Y || y >= CHIP_Y + CHIP_H) return -1;
    for (int i = 0; i < CHIP_COUNT; i++) {
        const int cx = CHIP_X0 + i * chipPitch();
        if (x >= cx && x < cx + chipWAt(i)) return i;
    }
    return -1;
}

/** Touch hit zone of a drawn list row: returns the visible row, or -1. */
inline int rowAt(int x, int y) {
    if (x < ROW_X || x >= ROW_X + rowW()) return -1;
    if (y < LIST_Y || y >= LIST_Y + visibleRows() * rowH()) return -1;
    return (y - LIST_Y) / rowH();
}

/** Touch hit zone of a drawn footer button: returns the slot, or -1. */
inline int footerAt(int x, int y) {
    if (y < footY() || y >= footY() + FOOT_H) return -1;
    for (int i = 0; i < footerCount(); i++) {
        const int bx = footX(i);
        if (x >= bx && x < bx + footSlotW(i)) return i;
    }
    return -1;
}

// Tools list has no title: its panel fills the space under the header.
constexpr int TOOLS_PANEL_Y = BODY_Y;
inline int toolsPanelH() { return footY() - TOOLS_PANEL_Y; }
inline int toolsRowY0() { return TOOLS_PANEL_Y + 4; }
inline int toolsRowPitch() { return rowH() + 4; }
inline int toolsVisibleRows() {
    int n = (toolsPanelH() - 6) / toolsRowPitch();
    if (n < 1) n = 1;
    return n;
}
/** Touch hit zone of a drawn tools row: returns the visible row, or -1. */
inline int toolsRowAt(int x, int y) {
    if (x < ROW_X || x >= ROW_X + rowW()) return -1;
    const int y0 = toolsRowY0();
    const int n = toolsVisibleRows();
    const int pitch = toolsRowPitch();
    if (y < y0 || y >= y0 + n * pitch) return -1;
    const int row = (y - y0) / pitch;
    if (row < 0 || row >= n) return -1;
    const int ry = y0 + row * pitch;
    if (y >= ry + rowH()) return -1;
    return row;
}

/** Touch hit zone of Phantom editable fields: 1 SSID, 2 BSSID, 3 title, or -1. */
inline int phantomFieldAt(int x, int y) {
    if (x < PANEL_X + 6 || x >= PANEL_X + panelW() - 6) return -1;
    if (y >= 105 && y < 116) return 1;
    if (y >= 116 && y < 127) return 2;
    if (y >= 127 && y < 139) return 3;
    return -1;
}

/** True when the touch is inside the Setup SETTINGS button. */
inline bool setupOpenAt(int x, int y) {
    return x >= setupOpenX() && x < setupOpenX() + setupOpenW() &&
           y >= setupOpenY() && y < setupOpenY() + setupOpenH();
}

/** True when the touch is inside the current-theme swipe box. */
inline bool themeBoxAt(int x, int y) {
    return x >= settingThemeX() && x < settingThemeX() + setThemeW() &&
           y >= settingThemeY() && y < settingThemeY() + settingBtnH();
}

/** Touch hit zone of an orientation button: 0 landscape, 1 portrait, or -1. */
inline int orientAt(int x, int y) {
    const int by = settingOrientY();
    if (y < by || y >= by + settingBtnH()) return -1;
    for (int i = 0; i < 2; i++) {
        const int bx = settingOrientX(i);
        if (x >= bx && x < bx + setBtnW()) return i;
    }
    return -1;
}

/** True when the touch is inside the Settings Tools button. */
inline bool toolsAt(int x, int y) {
    const int bx = settingToolsX();
    const int by = settingToolsY();
    return x >= bx && x < bx + settingToolsW() && y >= by && y < by + settingRow3H();
}

/** True when the touch is inside the Settings Sound level button. */
inline bool soundAt(int x, int y) { (void)x; (void)y; return false; }

/** True when the touch is inside the Settings FLIP 180 button. */
inline bool flipAt(int x, int y) {
    const int bx = settingFlipX();
    const int by = settingFlipY();
    return x >= bx && x < bx + settingFlipW() && y >= by && y < by + settingBtnH();
}

/** Touch hit zone of the UI brightness buttons: 0 DIM -, 1 BRT +, or -1. */
inline int brightAt(int x, int y) {
    const int by = settingBrightY();
    if (y < by || y >= by + settingBtnH()) return -1;
    for (int i = 0; i < 2; i++) {
        const int bx = settingBrightX(i);
        if (x >= bx && x < bx + setBtnW()) return i;
    }
    return -1;
}

/** True when the touch is inside the Settings Status button. */
inline bool statusAt(int x, int y) {
    const int bx = settingStatusX();
    const int by = settingStatusY();
    return x >= bx && x < bx + settingStatusW() && y >= by && y < by + settingRow3H();
}

// --- GHOST MAZE mini game page layout (full screen, HUD inside) ---
constexpr int GAME_PANEL_Y = 0;
inline int gamePanelH() { return screenH(); }

// --- simple calculator page layout ---
constexpr int CALC_PANEL_Y = BODY_Y;
inline int calcPanelH() { return footY() - CALC_PANEL_Y; }
inline int calcPadX() { return PANEL_X + 6; }
inline int calcPadW() { return panelW() - 12; }
inline int calcDisplayY() { return CALC_PANEL_Y + 4; }
inline int calcDisplayH() { return g_portrait ? 44 : 30; }
inline int calcKeyGap() { return 4; }
inline int calcKeyW() { return (calcPadW() - 3 * calcKeyGap()) / 4; }
inline int calcRowY0() { return calcDisplayY() + calcDisplayH() + 4; }
inline int calcKeyH() {
    int h = (calcPanelH() - 8 - calcDisplayH() - 4 - 4 * calcKeyGap()) / 5;
    if (h < 14) h = 14;
    return h;
}
inline int calcKeyX(int col) { return calcPadX() + col * (calcKeyW() + calcKeyGap()); }
inline int calcKeyY(int row) { return calcRowY0() + row * (calcKeyH() + calcKeyGap()); }
/** Label of a calculator key, 4 columns x 5 rows. */
inline const char* calcKeyLabel(int row, int col) {
    static const char* const kKeys[5][4] = {
        {"C", "DEL", "%", "/"},
        {"7", "8", "9", "*"},
        {"4", "5", "6", "-"},
        {"1", "2", "3", "+"},
        {"0", "+/-", ".", "="},
    };
    if (row < 0 || row >= 5 || col < 0 || col >= 4) return nullptr;
    return kKeys[row][col];
}
/** Key label under a touch point, or nullptr. */
inline const char* calcKeyAt(int x, int y) {
    for (int r = 0; r < 5; r++) {
        const int ky = calcKeyY(r);
        if (y < ky || y >= ky + calcKeyH()) continue;
        for (int c = 0; c < 4; c++) {
            const int kx = calcKeyX(c);
            if (x >= kx && x < kx + calcKeyW()) return calcKeyLabel(r, c);
        }
    }
    return nullptr;
}

// --- local ESP-SDR page layout ---
inline int sdrPanelY() { return 0; }
inline int sdrPanelH() { return footY() - sdrPanelY(); }
// Content sits inside the rounded panel corners, like every other screen.
inline int sdrSpecX() { return PANEL_X + 4; }
inline int sdrSpecW() { return panelW() - 8; }
// Header text sits near the top, then spectrum, then the waterfall fills the rest.
// The header has two lines: frequency and battery on top, status below.
inline int sdrInfoY() { return sdrPanelY() + 6; }
inline int sdrSpecY() { return sdrPanelY() + 40; }
inline int sdrSpecH() { return g_portrait ? 76 : 38; }
inline int sdrWaterY() { return sdrSpecY() + sdrSpecH() + 16; }
/** SDR bottom row is the footer only: MAIN (gold) and Z 16M. PWR toggles HOLD. */
inline int sdrWaterH() { return sdrPanelY() + sdrPanelH() - 4 - sdrWaterY(); }
/** 0 = no tuning zone, 1 = spectrum, 2 = waterfall. */
inline int sdrTapZone(int x, int y) {
    if (x < sdrSpecX() || x >= sdrSpecX() + sdrSpecW()) return 0;
    if (y >= sdrSpecY() && y < sdrSpecY() + sdrSpecH()) return 1;
    if (y >= sdrWaterY() && y < sdrWaterY() + sdrWaterH()) return 2;
    return 0;
}
/** Whole-MHz frequency under a spectrum or waterfall tap. */
inline int sdrTapFreq(int x, int centerMhz, int zoom) {
    const int span = sdrSpanMhz(zoom);
    const int sw = sdrSpecW();
    const int num = (x - sdrSpecX() - sw / 2) * span;
    const int delta = num >= 0 ? (num + sw / 2) / sw : -((-num + sw / 2) / sw);
    int f = centerMhz + delta;
    if (f < SDR_FREQ_MIN) f = SDR_FREQ_MIN;
    if (f > SDR_FREQ_MAX) f = SDR_FREQ_MAX;
    return f;
}

// --- LoRa RF tools: sub-GHz spectrum, channel activity, capture and meter ---
inline bool isLoraToolScreen(int screen) {
    return screen == UI_LORA_SPECTRUM || screen == UI_LORA_ACTIVITY ||
           screen == UI_LORA_CAPTURE || screen == UI_LORA_METER;
}
inline int loraInfoY() { return LIST_PANEL_Y + 4; }
// Chart area: leaves a thin dB axis on the left and frequency labels below.
inline int loraChartX() { return PANEL_X + 34; }
inline int loraChartW() { return panelW() - 40; }
inline int loraChartY() { return LIST_PANEL_Y + 44; }
inline int loraChartBottom() { return footY() - 18; }
inline int loraChartH() { return loraChartBottom() - loraChartY(); }
inline bool loraSpecZone(int x, int y) {
    return x >= loraChartX() && x < loraChartX() + loraChartW() &&
           y >= loraChartY() && y < loraChartY() + loraChartH();
}
inline int loraSpecBinAt(int x) {
    if (x < loraChartX()) return 0;
    const int w = loraChartW();
    int bin = (x - loraChartX()) * lora::SPEC_BINS / (w > 0 ? w : 1);
    if (bin >= lora::SPEC_BINS) bin = lora::SPEC_BINS - 1;
    if (bin < 0) bin = 0;
    return bin;
}

}  // namespace ui

struct UiView {
    int screen = UI_LIST;
    int filter = 0;  // 0 all, 1 Wi-Fi, 2 BLE
    int sel = 0;     // row in the filtered order
    int top = 0;     // first visible row
    bool scanning = false;
    bool scanOn = true;    // scan toggle: ON runs sweeps, OFF stops them
    int scanProgress = 0;  // 0..100 while scanning
    bool touchOk = false;
    bool hostSeen = false;
    int batteryPct = -1;  // -1 = no battery detected
    uint32_t lastHostAgoS = 0;
    char lastVerb[10] = {0};
    uint8_t huntType = 0;
    uint8_t huntMac[6] = {0};
    int huntPeak = -127;
    int huntPrev = -127;
    int huntTrend = 0;  // 1 hotter, -1 colder, 0 steady
    bool enumBusy = false;
    int enumPage = 0;
    int toolTop = 0;
    int detailPage = 0;  // 0 summary, 1 more signal info
    int toolSel = 0;   // selected row on the Tools screen
    int termPos = 0;   // cursor in the terminal text editor
    int spamSel = 0;   // selected mode on the BLE Spam screen
    uint16_t sdrFreqMhz = ui::SDR_FREQ_DEFAULT;  // whole MHz, 2300..2600
    uint8_t sdrZoom = 0;   // 0=16 MHz, 1=8 MHz, 2=4 MHz, 3=2 MHz
    bool sdrHold = false;  // pause waterfall capture
    bool sdrListen = false;  // NFM audio to the speaker (no stream on the buzzer build)
    bool sdrAudioBad = false;  // no audio path (buzzer only)
    // LoRa RF tools: sub-GHz spectrum, channel activity, capture and meter.
    uint32_t loraSpecKhz = 890000;  // spectrum centre, kHz
    uint8_t loraSpan = 0;           // 0=80 MHz, 1=40, 2=16, 3=4 MHz
    bool loraHold = false;          // pause the spectrum sweep
    int8_t loraMarker = -1;         // spectrum marker bin, -1 = none
    uint8_t loraCadBand = 0;        // 0=868 band, 1=915 band
    uint8_t loraCadSf = 0;          // 0=SF7/125, 1=SF10/125, 2=SF11/250
    uint8_t loraCapPreset = 0;      // capture preset index
    uint8_t loraCapSync = 0;        // 0=0x12, 1=0x34, 2=0x2B
    uint32_t loraMeterKhz = 868000; // meter frequency, kHz
    char notice[48] = {0};
    uint8_t enumType = 0;
    uint8_t enumMac[6] = {0};
    uint8_t enumAddrType = 0;
    char enumText[1536] = {0};
    const char* boot = "poweron";
    uint32_t boots = 1;
    uint32_t uptimeS = 0;
    uint32_t heapKb = 0;
};

namespace ui {

void begin();
void render(const UiView& view);

/** Backlight on/off; 0 turns it off, any other value turns it on. */
void backlight(uint8_t pct);

/** True when the screen is in portrait orientation. */
bool portrait();
/** Applies and saves the orientation. Does not change the touch setting. */
void setPortrait(bool on);

/** True when the screen is turned 180 degrees. */
bool flip();
/** Turns the screen 180 degrees and saves the setting. */
void setFlip(bool on);

/** Current colour theme index (0..3). */
int theme();
/** Applies and saves a colour theme. */
void setTheme(int index);

/** Shared speaker sound setting in percent (0..100, 10% steps). */
uint8_t soundPct();
/** Applies and saves the sound percent (rounded down to 10% steps). */
void setSoundPct(uint8_t pct);

/** Alert feedback mode: 0 = sound, 1 = vibrate. */
uint8_t alertMode();
/** Applies and saves the alert feedback mode (0 or 1). */
void setAlertMode(uint8_t mode);
/** Switches the alert feedback between sound and vibrate. */
void toggleAlertMode();

/** Whole-UI backlight percent (5..100, 5% steps). */
uint8_t uiBright();
/** Applies and saves the whole-UI brightness. */
void setUiBright(int pct);

/** Shell prompt text for the terminal theme (max TERM_TEXT_MAX chars). */
constexpr int TERM_TEXT_MAX = 20;
const char* termText();
void setTermText(const char* text);

/** GHOST MAZE (custom mini Pac-Man): start, steer, tap, tick. */
void gameStart();
void gameInput(int dx, int dy);
void gameTap(int x, int y);
bool gameTick(uint32_t now);
/** True while the GHOAZE scanner has spotted the player. */
bool gameSpotted();

/** NEON RAID (hacker/space Galaga-style shooter): start, move, tap, fire, tick. */
void galaxyStart();
void galaxyInput(int dx, int dy);
void galaxyTap(int x, int y);
void galaxyFire();
bool galaxyTick(uint32_t now);

/** Simple calculator: current display text. */
const char* calcDisplay();
/** Simple calculator: press a key label from calcKeyLabel(). */
void calcPress(const char* key);
/** Terminal text editor: starts from the saved text, edits one char, saves. */
void termEditStart();
void termEditCycle(int pos, int delta);
const char* termEditText();
void termEditSave();

}  // namespace ui
