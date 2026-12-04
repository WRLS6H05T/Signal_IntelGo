// Core hardware: the button expander, the optional Gamepad, the optional Cell.
//
// Everything is probed at boot and every read is allowed to fail. A Core with
// no modules attached is the normal case, not an error: the tool then runs on
// its own buttons, its screen and USB power.

#pragma once

#include <stdint.h>

namespace hw {

struct Keys {
    bool up = false, down = false, left = false, right = false;
    bool enter = false, l1 = false, r1 = false, r2 = false;
    bool pwr = false;
};

struct Gamepad {
    bool present = false;
    bool up = false, down = false, left = false, right = false;
    bool a = false, b = false, x = false, y = false;
    bool l1 = false, r1 = false, l2 = false, r2 = false;
};

/** Starts the shared I2C bus and probes/initialises everything it finds. */
void begin();

/** The eight expander buttons, active low, as pressed booleans. */
Keys keys();

/** The expander's port-0 input byte as read: 0xFF means nothing is pressed. */
uint8_t keysRaw();

/** The Core's BOOT button, on the MCU's own pin rather than an expander. */
bool bootPressed();

/** The capacitive panel: a second, independent way to press ENTER. */
bool touchBegin();
bool touchTapped();

/** The optional gamepad: all false when the module is absent. */
Gamepad gamepad();

/** True when a Cell with a MAX17048 answered at boot. */
bool cellPresent();
/** True when a Keyboard was seen. It is never read: it is not required. */
bool keyboardPresent();

/** Battery state; false when there is no gauge (USB-only). */
bool battery(int& percent, float& volts);

/** Status LED on the Core expander: 0 off, 1 green, 2 amber, 3 red, 4 blue. */
void led(uint8_t colour);

}  // namespace hw
