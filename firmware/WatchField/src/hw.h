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
    bool ok = false, back = false, act = false, scan = false, sleep = false;
    bool prev = false, next = false;
    bool held = false;
};

/** Starts I2C, touch, keys, Gamepad, RGB LED and battery. Call before ui::begin(). */
void begin();

/** True while the BOOT button (GPIO0) is held. */
bool bootPressed();

/** True while the PWR button (GPIO10) is held. */
bool pwrPressed();

/** Returns the combined Core keys, Gamepad and BOOT state. */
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

/** True when the QMI8658 accelerometer/gyro answered and is enabled. */
bool imuReady();
/** Reads the QMI8658 accelerometer X/Y/Z counts (little-endian). */
bool imuAccel(int16_t& ax, int16_t& ay, int16_t& az);

/** Reads the watch clock from the PCF85063 RTC. False when it is not valid. */
bool watchTime(int& hour, int& minute, int& second, int& day, int& month, int& year);

/** Writes the PCF85063 RTC clock and date. */
bool setWatchTime(int hour, int minute, int second, int day, int month, int year);

}  // namespace hw
