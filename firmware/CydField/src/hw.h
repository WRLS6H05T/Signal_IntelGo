// CYD hardware: the resistive touch panel, BOOT button, RGB LED and battery
// voltage input.
//
// The board has no battery fuel gauge, no gamepad and no keyboard. Battery
// voltage comes from a 1:2 divider on GPIO34. Every call here is safe when the
// touch controller does not answer.

#pragma once

#include <stdint.h>

namespace hw {

struct Touch {
    bool tapped = false;
    uint16_t x = 0;
    uint16_t y = 0;
};

/** Starts touch, BOOT pin, backlight and RGB LED. Call before ui::begin(). */
void begin();

/** True while the BOOT button (GPIO 0) is held. */
bool bootPressed();

/** Returns one fresh tap edge with screen pixel coordinates in the current orientation. */
Touch touch();

/** Switches the touch mapping between landscape (false) and portrait (true). */
void setPortrait(bool portrait);

/** True when the touch calibration was loaded; the screen shows this on STATUS. */
bool touchReady();

/** Brightness levels 0..255 for the common-anode RGB LED (smooth PWM). */
void ledRgb(uint8_t r, uint8_t g, uint8_t b);

/** Colour: 1 green, 2 amber, 3 red, 4 blue, 0 off. */
void led(uint8_t colour);

/** Battery pack voltage in mV, or a low value when no battery is fitted. */
int batteryMilliVolts();

/** Battery charge 0..100, or -1 when no battery is detected. */
int batteryPercent();

}  // namespace hw
