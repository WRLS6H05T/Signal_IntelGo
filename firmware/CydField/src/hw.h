// CYD hardware: resistive touch, BOOT button, RGB LED, battery input and a
// software clock. The CYD has no motor, no RTC and no second button.

#pragma once

#include <stdint.h>

namespace hw {

struct Touch {
    bool tapped = false;
    bool swiped = false;  // drag finished on release
    uint16_t x = 0;
    uint16_t y = 0;
    uint16_t startX = 0;
    uint16_t startY = 0;
    int16_t dx = 0;
    int16_t dy = 0;
};

struct Buttons {
    bool up = false, down = false, left = false, right = false;
    bool ok = false, back = false, act = false, scan = false, sleep = false;
    bool prev = false, next = false;
    bool held = false;
};

/** Starts touch, BOOT pin, backlight, RGB LED and the clock. Call before ui::begin(). */
void begin();

/** True while the BOOT button (GPIO 0) is held. */
bool bootPressed();

/** Returns the button state. BOOT is mapped to sleep/wake on the watch face. */
Buttons buttons();

/** Returns one fresh tap or swipe edge with UI pixel coordinates. */
Touch touch();

/** True while a finger is down; dx/dy give the drag from the press point. */
bool touchHeld(int16_t& dx, int16_t& dy);

/** Switches the touch mapping between landscape (false) and portrait (true). */
void setPortrait(bool portrait);

/** Selects the 180 degree flip for the touch mapping. */
void setFlip(bool flip);

/** Powers the touch controller down or up. No-op on the CYD. */
void touchPower(bool on);

/** True when the touch calibration was loaded. */
bool touchReady();

/** The CYD has no vibration motor. Always returns false. */
bool vibrate(bool on);

/** Brightness level 0..100 for the TFT backlight. */
void panelBacklight(uint8_t pct);

/** Smooth 0..255 channel levels for the common-anode RGB LED. */
void ledRgb(uint8_t r, uint8_t g, uint8_t b);

/** Colour: 1 green, 2 amber, 3 red, 4 blue, 0 off. */
void led(uint8_t colour);

/** Battery pack voltage in mV, or a low value when no battery is fitted. */
int batteryMilliVolts();

/** Battery charge 0..100, or -1 when no battery is detected. */
int batteryPercent();

/** The CYD has no keyboard module. */
bool keyboardPresent();

}  // namespace hw
