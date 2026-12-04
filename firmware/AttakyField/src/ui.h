// The 320x240 screen: one list, one detail, one status page.
//
// Drawn at 4 Hz only when something changed. Nothing on the screen needs a
// timer to stay correct, so a still device stays still.

#pragma once

#include <stdint.h>

enum UiScreen : uint8_t { UI_LIST = 0, UI_DETAIL = 1, UI_STATUS = 2 };

struct UiView {
    int screen = UI_LIST;
    int filter = 0;  // 0 all, 1 Wi-Fi, 2 BLE
    int sel = 0;     // row in the filtered order
    int top = 0;     // first visible row
    bool scanning = false;
    int batteryPct = -1;
    float volts = 0.0f;
    bool gamepad = false;
    bool cell = false;
    bool keyboard = false;
    uint32_t uptimeS = 0;
    uint32_t hostPolls = 0;
    uint32_t lastHostAgoS = 0;
    bool hostSeen = false;
    char lastVerb[10] = {0};
    uint32_t heapKb = 0;
    /** Live Core/Gamepad buttons, bit per action, so a press is visible on screen. */
    uint8_t keys = 0;
    /** The expander's raw port-0 byte: 0xFF nothing pressed, 0x00 nothing wired. */
    uint8_t keysRaw = 0xFF;
    /** Why the board last restarted, and how many boots since power was applied. */
    const char* boot = "poweron";
    uint32_t boots = 1;
    /** True while a phone is subscribed to the BLE stream. */
    bool ble = false;
};

namespace ui {

void begin();
void render(const UiView& view);

/** Backlight duty, 0-100. The Core's backlight is a PWM pin, not a switch. */
void backlight(uint8_t pct);

}  // namespace ui
