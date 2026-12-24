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
    UI_SPAM = 14
};

namespace ui {

extern bool g_portrait;
extern int g_footCount;

inline int screenW() { return g_portrait ? 240 : 320; }
inline int screenH() { return g_portrait ? 320 : 240; }

constexpr int HEAD_X = 4;
constexpr int HEAD_Y = 2;
constexpr int HEAD_H = 24;
inline int headW() { return screenW() - 2 * HEAD_X; }

constexpr int BODY_Y = 30;
constexpr int CHIP_COUNT = 3;
constexpr int CHIP_X0 = 4;
constexpr int CHIP_Y = 30;
constexpr int CHIP_H = 22;
constexpr int CHIP_GAP = 4;
inline int chipW() { return g_portrait ? 74 : 100; }
inline int chipPitch() { return chipW() + CHIP_GAP; }

constexpr int PANEL_X = 4;
constexpr int PANEL_R = 8;
inline int panelW() { return screenW() - 2 * PANEL_X; }

constexpr int LIST_PANEL_Y = 56;
constexpr int LIST_Y = 57;
constexpr int ROW_X = 10;
inline int rowW() { return screenW() - 2 * ROW_X; }
inline int rowH() { return g_portrait ? 26 : 23; }
inline int visibleRows() { return g_portrait ? 8 : 6; }
inline int listPanelH() { return visibleRows() * rowH() + 2; }

// Footer buttons match the top filter chips: same height, gap, radius and font.
constexpr int FOOT_H = CHIP_H;
constexpr int FOOT_MAX = 5;
constexpr int FOOT_MARGIN = 4;
constexpr int FOOT_GAP = CHIP_GAP;
inline int footerCount() { return g_footCount; }
inline int footY() { return screenH() - FOOT_H - 6; }
inline int footW() {
    const int n = footerCount();
    return (screenW() - 2 * FOOT_MARGIN - (n - 1) * FOOT_GAP) / n;
}
inline int footPitch() { return footW() + FOOT_GAP; }

constexpr int DETAIL_PANEL_Y = 30;
inline int detailPanelH() { return footY() - 3 - DETAIL_PANEL_Y; }
constexpr int AP_SCAN_BTN_W = 90;
constexpr int AP_SCAN_BTN_H = 18;
inline int detailTop() { return DETAIL_PANEL_Y + (detailPanelH() - 160) / 2; }
/** Touch hit zone of the SCAN CLIENTS button on an AP detail page. */
inline bool apScanClientsAt(int x, int y) {
    const int bx = ROW_X + 8 + rowW() - 16 - AP_SCAN_BTN_W;
    const int by = g_portrait ? detailTop() - 28 : detailTop() + 2;
    return x >= bx && x < bx + AP_SCAN_BTN_W && y >= by && y < by + AP_SCAN_BTN_H;
}

constexpr int STATUS_PANEL_Y = 56;
inline int statusPanelH() { return footY() - 3 - STATUS_PANEL_Y; }
inline int statusPitch() { return g_portrait ? 27 : 19; }

constexpr int THEME_COUNT = 8;
constexpr int SETTINGS_PANEL_Y = 34;
constexpr int SETTINGS_CONTENT_H = 162;
constexpr int SETTING_THEME_H = 19;
constexpr int SETTING_THEME_PITCH = 20;
constexpr int SETTING_ORIENT_H = 20;
constexpr int SETTING_TOOLS_H = 21;
inline int settingsPanelH() { return footY() - 8 - SETTINGS_PANEL_Y; }
inline int settingsTop() { return SETTINGS_PANEL_Y + (settingsPanelH() - SETTINGS_CONTENT_H) / 2; }
inline int setBtnW() { return (panelW() - 20 - 8) / 2; }
inline int settingThemeX(int i) { return PANEL_X + 10 + (i % 2) * (setBtnW() + 8); }
inline int settingThemeY(int i) { return settingsTop() + 17 + (i / 2) * SETTING_THEME_PITCH; }
inline int settingOrientX(int i) { return PANEL_X + 10 + i * (setBtnW() + 8); }
inline int settingOrientY() { return settingsTop() + 116; }
inline int settingToolsX() { return PANEL_X + 10; }
inline int settingToolsY() { return settingsTop() + 140; }
inline int settingToolsW() { return panelW() - 20; }

constexpr int HUNT_PANEL_Y = 34;
constexpr int HUNT_CONTENT_H = 150;
inline int huntPanelH() { return footY() - 8 - HUNT_PANEL_Y; }

constexpr int ENUM_PANEL_Y = 34;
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
        const int bx = FOOT_MARGIN + i * footPitch();
        if (x >= bx && x < bx + footW()) return i;
    }
    return -1;
}

/** Touch hit zone of Phantom editable fields: 1 SSID, 2 BSSID, 3 title, or -1. */
inline int phantomFieldAt(int x, int y) {
    if (x < PANEL_X + 6 || x >= PANEL_X + panelW() - 6) return -1;
    if (y >= 82 && y < 93) return 1;
    if (y >= 93 && y < 104) return 2;
    if (y >= 104 && y < 116) return 3;
    return -1;
}

/** Touch hit zone of a colour theme button: returns 0..3, or -1. */
inline int themeAt(int x, int y) {
    for (int i = 0; i < THEME_COUNT; i++) {
        const int bx = settingThemeX(i);
        const int by = settingThemeY(i);
        if (x >= bx && x < bx + setBtnW() && y >= by && y < by + SETTING_THEME_H) return i;
    }
    return -1;
}

/** Touch hit zone of an orientation button: 0 landscape, 1 portrait, or -1. */
inline int orientAt(int x, int y) {
    const int by = settingOrientY();
    if (y < by || y >= by + SETTING_ORIENT_H) return -1;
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
    return x >= bx && x < bx + settingToolsW() && y >= by && y < by + SETTING_TOOLS_H;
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

/** Current colour theme index (0..3). */
int theme();
/** Applies and saves a colour theme. */
void setTheme(int index);

}  // namespace ui
