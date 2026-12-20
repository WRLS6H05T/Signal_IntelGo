// Attaky Core hardware: capacitive touch, Core keys, Gamepad, RGB LED,
// battery gauge and BOOT pin.
//
// Every call here is safe when a module or controller does not answer.
// A missing module removes a feature, not a way to use the tool.

#pragma once

#include <stdint.h>

namespace hw {

struct Touch {
    bool tapped = false;
    uint16_t x = 0;
    uint16_t y = 0;
};

struct Buttons {
    bool up = false, down = false, left = false, right = false;
    bool ok = false, back = false, act = false, scan = false;
    bool prev = false, next = false;
    bool held = false;
};

/** Starts I2C, touch, keys, Gamepad, RGB LED and battery. Call before ui::begin(). */
void begin();

/** True while the BOOT button (GPIO 38) is held. */
bool bootPressed();

/** Returns the combined Core keys, Gamepad and BOOT state. */
Buttons buttons();

/** Returns one fresh tap edge with screen pixel coordinates in the current orientation. */
Touch touch();

/** Switches the touch mapping between landscape (false) and portrait (true). */
void setPortrait(bool portrait);

/** True when the FT6636 touch controller answered at boot. */
bool touchReady();

/** Smooth 0..255 channel levels; mapped to the Core RGB LED. */
void ledRgb(uint8_t r, uint8_t g, uint8_t b);

/** Colour: 1 green, 2 amber, 3 red, 4 blue, 0 off. */
void led(uint8_t colour);

/** Battery pack voltage in mV, or 0 when no gauge/cell is fitted. */
int batteryMilliVolts();

/** Battery charge 0..100, or -1 when no battery is detected. */
int batteryPercent();

/** True when a keyboard module answered at boot (ignored, for status only). */
bool keyboardPresent();

}  // namespace hw
