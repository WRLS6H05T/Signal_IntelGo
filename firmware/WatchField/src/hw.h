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
    bool swiped = false;  // horizontal drag finished on release
    uint16_t x = 0;
    uint16_t y = 0;
    uint16_t startX = 0;
    uint16_t startY = 0;
    int16_t dx = 0;
    int16_t dy = 0;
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

/** Returns the key state: BOOT is OK/confirm, PWR is scan. */
Buttons buttons();

/** Returns one fresh tap edge with screen pixel coordinates in the current orientation. */
Touch touch();

/** True while a finger is down; dx/dy give the drag from the press point in UI pixels. */
bool touchHeld(int16_t& dx, int16_t& dy);

/** Switches the touch mapping between landscape (false) and portrait (true). */
void setPortrait(bool portrait);

/** Powers the touch controller down (false) for sleep, or back up (true). */
void touchPower(bool on);

/** True when the FT6636 touch controller answered at boot. */
bool touchReady();

/** Switches the vibration motor driver on or off (GPIO18, motor rail on demand). */
bool vibrate(bool on);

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

/** Reads date and time from the PCF85063 RTC. False when it is not valid. */
bool watchTime(int& hour, int& minute, int& second, int& day, int& month, int& year);
/** Writes the date and time to the PCF85063 RTC and clears the stop flag. */
bool setWatchTime(int hour, int minute, int second, int day, int month, int year);
/** Reads the time from the PCF85063 RTC. False when it is not valid. */
bool rtcTime(int& hour, int& minute, int& second);

}  // namespace hw
