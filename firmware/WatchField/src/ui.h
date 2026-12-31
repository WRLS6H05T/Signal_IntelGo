// The 320x240 landscape / 240x320 portrait screen: list, detail, status and
// settings, driven by touch.
//
// Layout helpers are shared with main.cpp so the touch hit zones match the
// drawn buttons exactly in both orientations.

#pragma once

#include <stdint.h>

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
    UI_WATCHFACE = 23,
    UI_CLOCKSET = 24,
    UI_CALC = 25,
    UI_GHOSTMAZE = 26,
    UI_PREFS = 27,
    UI_GAMES = 28,
    UI_GALAXY = 29,
    UI_HUD = 30
};

namespace ui {

extern bool g_portrait;
extern int g_footCount;
extern int g_footRoundSlot;  // footer slot drawn as a round button, or -1
extern bool g_footSdr;        // true on ESP-SDR pages: wider footer margin

inline int screenW() { return g_portrait ? 240 : 320; }
inline int screenH() { return g_portrait ? 320 : 240; }

constexpr int SDR_MAX_DEVICES = 6;
constexpr int SDR_FREQ_MIN = 2300;
constexpr int SDR_FREQ_MAX = 2600;
constexpr int SDR_FREQ_DEFAULT = 2437;
constexpr int SDR_ZOOM_COUNT = 4;
inline int sdrSpanMhz(int zoom) {
    if (zoom < 0) zoom = 0;
    if (zoom >= SDR_ZOOM_COUNT) zoom = SDR_ZOOM_COUNT - 1;
    return 16 >> zoom;  // 16, 8, 4, 2 MHz
}

constexpr int HEAD_Y = 12;
constexpr int HEAD_H = 20;
inline int headW() { return g_portrait ? 176 : 248; }
inline int headX() { return (screenW() - headW()) / 2; }

constexpr int BODY_Y = 38;
constexpr int CHIP_COUNT = 3;
constexpr int CHIP_X0 = 2;
constexpr int CHIP_Y = 40;
constexpr int CHIP_H = 22;
constexpr int CHIP_GAP = 4;
inline int chipW() { return g_portrait ? 74 : 100; }
inline int chipPitch() { return chipW() + CHIP_GAP; }

constexpr int PANEL_X = 2;
constexpr int PANEL_R = 20;
inline int panelW() { return screenW() - 2 * PANEL_X; }

constexpr int LIST_PANEL_Y = 66;
constexpr int LIST_Y = 67;
constexpr int ROW_X = 10;
inline int rowW() { return screenW() - 2 * ROW_X; }
inline int rowH() { return g_portrait ? 24 : 22; }
inline int visibleRows() { return g_portrait ? 8 : 5; }
inline int listPanelH() { return screenH() - CHIP_H - 24 - LIST_PANEL_Y; }


// Footer buttons match the top filter chips: same height, gap, radius and font.
constexpr int FOOT_H = CHIP_H;
constexpr int FOOT_MAX = 5;
constexpr int FOOT_MARGIN = 28;
constexpr int SDR_FOOT_MARGIN = 32;
constexpr int FOOT_GAP = CHIP_GAP;
inline int footerCount() { return g_footCount; }
inline int footY() { return screenH() - FOOT_H - 16; }
inline int footSide() { return g_footSdr ? SDR_FOOT_MARGIN : FOOT_MARGIN; }
// Width of each pill button. SDR pages use two pills and one round button at
// the right edge; the pills have the same size on the visualizer and decoder.
inline int footW() {
    const bool round = g_footRoundSlot >= 0;
    int n = footerCount() - (round ? 1 : 0);
    if (n < 1) n = 1;
    if (round) {
        return (screenW() - 2 * footSide() - FOOT_H - n * FOOT_GAP) / n;
    }
    return (screenW() - 2 * footSide() - (n - 1) * FOOT_GAP) / n;
}
inline int footX(int slot) {
    if (slot == g_footRoundSlot) return screenW() - footSide() - FOOT_H;
    return footSide() + slot * (footW() + FOOT_GAP);
}

constexpr int DETAIL_PANEL_Y = 46;
constexpr int DETAIL_CONTENT_H = 145;
inline int detailPanelH() { return footY() - 3 - DETAIL_PANEL_Y; }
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

constexpr int HUD_PANEL_Y = 44;
inline int hudPanelH() { return footY() - 8 - HUD_PANEL_Y; }

constexpr int STATUS_PANEL_Y = 66;
constexpr int STATUS_ROWS = 8;
inline int statusPanelH() { return footY() - 3 - STATUS_PANEL_Y; }
inline int statusPitch() { return g_portrait ? 26 : 15; }

constexpr int THEME_COUNT = 9;
constexpr int THEME_CLASSIC = 0;
constexpr int THEME_TERMINAL = 8;
constexpr int SETTINGS_PANEL_Y = 44;
constexpr int SETTING_ROWS = 5;
constexpr int SETTING_TIME_BTN_W = 34;
constexpr int SETTING_TIME_GAP = 3;
inline int settingsPanelH() { return footY() - 8 - SETTINGS_PANEL_Y; }
inline int settingsTop() { return SETTINGS_PANEL_Y + 5; }
inline int settingsAvailH() { return footY() - 8 - settingsTop(); }
// Large CLOCK / TOOLS / STATUS row at the bottom of the panel.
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
// Setup menu: one large SETTINGS button above the CLOCK / TOOLS / STATUS row.
inline int setupOpenX() { return settingsCtlX(); }
inline int setupOpenY() { return settingsTop() + 2; }
inline int setupOpenW() { return settingsCtlW(); }
inline int setupOpenH() {
    int h = settingsAvailH() * 34 / 100;
    if (h < 44) h = 44;
    return h;
}
inline bool setupOpenAt(int x, int y);
// Touch toggle row between SETTINGS and the grid: BLE LINK ON/OFF.
inline int setupBleX() { return settingsCtlX(); }
inline int setupBleH() {
    int h = settingsAvailH() * 13 / 100;
    if (h < 22) h = 22;
    return h;
}
inline int setupBleY() { return setupOpenY() + setupOpenH() + 6; }
inline int setupBleW() { return settingsCtlW(); }
inline bool setupBleAt(int x, int y) {
    return x >= setupBleX() && x < setupBleX() + setupBleW() &&
           y >= setupBleY() && y < setupBleY() + setupBleH();
}
// Setup grid under SETTINGS: CLOCK, TOOLS / STATUS, GAMES (two large rows).
inline int setupCellW() { return (settingsCtlW() - 6) / 2; }
inline int setupGridX(int col) { return settingsCtlX() + col * (setupCellW() + 6); }
inline int setupGridY0() { return setupBleY() + setupBleH() + 6; }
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
inline bool setupClockAt(int x, int y) { return setupCellAt(0, 0, x, y); }
inline bool setupToolsAt(int x, int y) { return setupCellAt(1, 0, x, y); }
inline bool setupStatusAt(int x, int y) { return setupCellAt(0, 1, x, y); }
inline bool setupGamesAt(int x, int y) { return setupCellAt(1, 1, x, y); }

inline int setBtnW() { return (settingsCtlW() - 4) / 2; }
inline int setThemeW() { return settingsCtlW(); }
inline int settingLabelY(int row) { return settingsTop() + row * settingRowPitch(); }
inline int settingRowY(int row) { return settingLabelY(row) + 8; }
inline int settingThemeX() { return settingsCtlX(); }
inline int settingThemeY() { return settingRowY(0); }
inline int settingTimeValX() { return settingsCtlX() + 2 * (SETTING_TIME_BTN_W + SETTING_TIME_GAP); }
inline int settingTimeValW() {
    return settingsCtlW() - 4 * SETTING_TIME_BTN_W - 4 * SETTING_TIME_GAP;
}
inline int settingTimeBtnX(int slot) {
    const int base = settingsCtlX();
    if (slot <= 0) return base;
    if (slot == 1) return base + SETTING_TIME_BTN_W + SETTING_TIME_GAP;
    const int m = base + 2 * (SETTING_TIME_BTN_W + SETTING_TIME_GAP) + settingTimeValW() + SETTING_TIME_GAP;
    return slot == 2 ? m : m + SETTING_TIME_BTN_W + SETTING_TIME_GAP;
}
inline int settingOrientX(int i) { return settingsCtlX() + i * (setBtnW() + 4); }
inline int settingOrientY() { return settingRowY(1); }
// Setup row 2: SOUND and FLIP 180 buttons.
inline int settingSoundX() { return settingsCtlX(); }
inline int settingSoundY() { return settingRowY(2); }
inline int settingSoundW() { return setBtnW(); }
inline int settingFlipX() { return settingsCtlX() + setBtnW() + 4; }
inline int settingFlipY() { return settingRowY(2); }
inline int settingFlipW() { return setBtnW(); }
// Setup row 3: UI brightness, two buttons DIM - and BRT +.
inline int settingBrightX(int i) { return settingsCtlX() + i * (setBtnW() + 4); }
inline int settingBrightY() { return settingRowY(3); }
// Bottom row: three large buttons CLOCK, TOOLS, STATUS.
inline int settingRow3W() { return (settingsCtlW() - 2 * 6) / 3; }
inline int settingRow3X(int i) { return settingsCtlX() + i * (settingRow3W() + 6); }
inline int settingClockX() { return settingRow3X(0); }
inline int settingClockY() { return settingRow3Y(); }
inline int settingClockW() { return settingRow3W(); }
inline int settingToolsX() { return settingRow3X(1); }
inline int settingToolsY() { return settingRow3Y(); }
inline int settingToolsW() { return settingRow3W(); }
inline int settingStatusX() { return settingRow3X(2); }
inline int settingStatusY() { return settingRow3Y(); }
inline int settingStatusW() { return settingRow3W(); }
// Clock page rows: WAKE FACE, TIME, SLEEP BRT, FULL SLEEP (4 rows).
inline int clockRowPitch() {
    const int p = settingsAvailH() / 4;
    return p < 22 ? 22 : p;
}
inline int clockBtnH() {
    int h = clockRowPitch() - 8;
    if (h < 14) h = 14;
    if (h > 34) h = 34;
    return h;
}
inline int clockLabelY(int row) { return settingsTop() + row * clockRowPitch(); }
inline int clockRowY(int row) { return clockLabelY(row) + 8; }
inline int settingWatchX(int i) { return settingsCtlX() + i * (setBtnW() + 4); }
inline int settingWatchY() { return clockRowY(2); }
inline int settingWatchW() { return setBtnW(); }
inline int settingFaceX(int i) { return settingsCtlX() + i * (setBtnW() + 4); }
inline int settingFaceY() { return clockRowY(0); }
inline int settingTimeY() { return clockRowY(1); }
inline int settingFullSleepX(int i) { return settingsCtlX() + i * (setBtnW() + 4); }
inline int settingFullSleepY() { return clockRowY(3); }
inline int settingFullSleepW() { return setBtnW(); }
constexpr int HUNT_PANEL_Y = 52;
constexpr int HUNT_CONTENT_H = 150;
inline int huntPanelH() { return footY() - 8 - HUNT_PANEL_Y; }

constexpr int ENUM_PANEL_Y = 52;
inline int enumPanelH() { return footY() - 8 - ENUM_PANEL_Y; }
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
        if (x >= cx && x < cx + chipW()) return i;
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
        if (i == g_footRoundSlot) {
            const int cx = bx + FOOT_H / 2;
            const int cy = footY() + FOOT_H / 2;
            const int dx = x - cx;
            const int dy = y - cy;
            const int r = FOOT_H / 2 + 6;
            if (dx * dx + dy * dy <= r * r) return i;
            continue;
        }
        if (x >= bx && x < bx + footW()) return i;
    }
    return -1;
}

// Tools list has no title: its panel fills the space under the header.
constexpr int TOOLS_PANEL_Y = BODY_Y;
inline int toolsPanelH() { return footY() - 4 - TOOLS_PANEL_Y; }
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

/** Touch hit zone of the time buttons: 0 H-, 1 H+, 2 M-, 3 M+, or -1. */
inline int timeBtnAt(int x, int y) {
    const int by = settingTimeY();
    if (y < by || y >= by + clockBtnH()) return -1;
    for (int i = 0; i < 4; i++) {
        const int bx = settingTimeBtnX(i);
        if (x >= bx && x < bx + SETTING_TIME_BTN_W) return i;
    }
    return -1;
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
inline bool soundAt(int x, int y) {
    const int bx = settingSoundX();
    const int by = settingSoundY();
    return x >= bx && x < bx + settingSoundW() && y >= by && y < by + settingBtnH();
}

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

/** Touch hit zone of the sleep brightness buttons: 0 dim, 1 bright, or -1. */
inline int watchBrightAt(int x, int y) {
    const int by = settingWatchY();
    if (y < by || y >= by + clockBtnH()) return -1;
    for (int i = 0; i < 2; i++) {
        const int bx = settingWatchX(i);
        if (x >= bx && x < bx + settingWatchW()) return i;
    }
    return -1;
}

/** True when the touch is inside the Settings Status button. */
inline bool statusAt(int x, int y) {
    const int bx = settingStatusX();
    const int by = settingStatusY();
    return x >= bx && x < bx + settingStatusW() && y >= by && y < by + settingRow3H();
}

/** True when the touch is inside the Settings Clock button. */
inline bool clockAt(int x, int y) {
    const int bx = settingClockX();
    const int by = settingClockY();
    return x >= bx && x < bx + settingClockW() && y >= by && y < by + settingRow3H();
}

/** Touch hit zone of the sleep face buttons: 0 clock, 1 dial, or -1. */
inline int faceAt(int x, int y) {
    const int by = settingFaceY();
    if (y < by || y >= by + clockBtnH()) return -1;
    for (int i = 0; i < 2; i++) {
        const int bx = settingFaceX(i);
        if (x >= bx && x < bx + setBtnW()) return i;
    }
    return -1;
}

/** Touch hit zone of the Clock FULL SLEEP buttons: 0 OFF, 1 ON, or -1. */
inline int fullSleepAt(int x, int y) {
    const int by = settingFullSleepY();
    if (y < by || y >= by + clockBtnH()) return -1;
    for (int i = 0; i < 2; i++) {
        const int bx = settingFullSleepX(i);
        if (x >= bx && x < bx + settingFullSleepW()) return i;
    }
    return -1;
}

// --- GHOST MAZE mini game page layout (full screen, HUD inside) ---
constexpr int GAME_PANEL_Y = 0;
inline int gamePanelH() { return screenH(); }

// --- simple calculator page layout ---
constexpr int CALC_PANEL_Y = BODY_Y;
inline int calcPanelH() { return footY() - 4 - CALC_PANEL_Y; }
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
inline int sdrPanelY() { return 2; }
inline int sdrPanelH() { return footY() - 4 - sdrPanelY(); }
// Content sits inside the large watch-face corner curve.
inline int sdrSpecX() { return PANEL_X + 8; }
inline int sdrSpecW() { return panelW() - 16; }
// Header text sits at the very top inside the wide corner curve.
inline int sdrInfoY() { return sdrPanelY() + 16; }
inline int sdrSpecY() { return sdrPanelY() + 50; }
inline int sdrSpecH() { return g_portrait ? 82 : 38; }
inline int sdrWaterY() { return sdrSpecY() + sdrSpecH() + 16; }
/** Waterfall spans the full screen width, inside the outer border. */
inline int sdrWaterX() { return PANEL_X; }
inline int sdrWaterW() { return panelW(); }
/** SDR bottom row is the footer only: MAIN (gold) and Z 16M. PWR toggles HOLD. */
inline int sdrWaterH() { return footY() - 6 - sdrWaterY(); }
/** Decoder body: same rectangle as the spectrum, axis and waterfall together. */
inline int sdrDecY() { return sdrSpecY(); }
inline int sdrDecH() { return sdrWaterY() + sdrWaterH() - sdrDecY(); }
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

}  // namespace ui

struct UiView {
    int screen = UI_LIST;
    int filter = 0;  // 0 all, 1 Wi-Fi, 2 BLE
    int sel = 0;     // row in the filtered order
    int top = 0;     // first visible row
    bool scanning = false;
    bool scanOn = true;    // scan toggle: ON runs sweeps, OFF stops them
    int scanProgress = 0;  // 0..100 while scanning
    int hudWifi = 0;
    int hudBle = 0;
    int hudCell = 0;
    bool hudLinked = false;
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
    bool sdrDecoder = false;  // false = visualizer, true = decoder
    bool sdrFootPage = false;  // decoder footer page: 0 = DEVICES/VISUAL, 1 = PROFILE/LISTEN
    bool sdrDevList = false;  // decoder: device list overlay
    uint8_t sdrProfile = 0;  // decoder: 0 OOK 250k, 1 FSK 250k, 2 FSK 2M, 3 FSK 4M
    bool sdrHold = false;  // pause waterfall capture
    bool sdrListen = false;  // audio to the ES8311 speaker
    bool sdrAudioBad = false;  // I2S start failed
    // Decoder snapshot filled by the decoder service.
    bool sdrLocked = false;  // sync word found, collecting packet
    uint8_t sdrCaptureFail = 0;  // last decoder capture failed
    uint16_t sdrBitRateX10 = 0;  // estimated kbps * 10
    uint32_t sdrPkts = 0;  // packets since decoder reset
    uint8_t sdrPktCount = 0;  // stored packets shown (0..2)
    uint8_t sdrPktLen[2] = {0, 0};  // full packet length in bytes
    uint8_t sdrPktKind[2] = {0, 0};  // 0 generic, 1 BLE
    char sdrPktInfo[2][44] = {{0}, {0}};  // decoded label (BLE name / Remote ID)
    uint8_t sdrPktData[2][32] = {{0}, {0}};  // first 32 bytes of each
    uint32_t sdrBits = 0;  // last 32 demodulated bits
    uint8_t sdrCollect = 0;  // bytes collected in the open packet
    // Decoder device list (BLE advertisements and Remote ID).
    uint8_t sdrDevCount = 0;
    char sdrDevInfo[ui::SDR_MAX_DEVICES][44] = {};
    uint8_t sdrDevAddr[ui::SDR_MAX_DEVICES][6] = {};
    uint16_t sdrDevHits[ui::SDR_MAX_DEVICES] = {};
    uint16_t sdrDevMhz[ui::SDR_MAX_DEVICES] = {};
    uint8_t sdrDevProfile[ui::SDR_MAX_DEVICES] = {};
    char notice[48] = {0};
    uint8_t enumType = 0;
    uint8_t enumMac[6] = {0};
    uint8_t enumAddrType = 0;
    char enumText[1536] = {0};
    const char* boot = "poweron";
    uint32_t boots = 1;
    uint32_t uptimeS = 0;
    uint32_t heapKb = 0;
    // Low-power watch face clock (portrait full-screen page).
    int clockH = 0;
    int clockM = 0;
    int clockS = 0;
    int clockDay = 1;
    int clockMon = 1;
    int clockYear = 2026;
    bool clockRtc = false;  // true when the PCF85063 RTC supplied the date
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

/** When true, the watch face turns the AMOLED fully off after 90 s idle. */
bool fullSleep();
/** Applies and saves the watch-face full sleep option. */
void setFullSleep(bool on);

/** Watch/sleep face backlight percent (5..100, 5% steps). */
uint8_t sleepBright();
/** Turns the AMOLED panel off (false) for deep sleep, or back on (true). */
void panelPower(bool on);
/** Applies and saves the watch/sleep face brightness. */
void setSleepBright(int pct);

/** Watch/sleep face style: 0 digital clock, 1 dial. */
int sleepFace();
/** Applies and saves the watch/sleep face style. */
void setSleepFace(int style);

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

/** NEON RAID (hacker/space Galaga-style shooter): start, move, tap, tick. */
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
