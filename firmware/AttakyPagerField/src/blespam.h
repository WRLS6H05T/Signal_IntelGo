// BLE advertisement spam, for authorized testing only.
//
// Packet formats, device lists and modes are adapted from Ghost ESP:
// https://github.com/GhostESP-Revival/GhostESP (main/features/ble/ble_spam.c).
// Ghost ESP ports the Flipper Zero ble_spam app formats by @Willy-JL,
// @ECTO-1A and @Spooks4576. Credit goes to Ghost ESP and those authors.
// This build uses the ESP32 Bluedroid GAP API instead of NimBLE.

#pragma once

#include <stdint.h>

namespace blespam {

enum Mode : uint8_t {
    OFF = 0,
    APPLE,
    MICROSOFT,
    SAMSUNG,
    GOOGLE,
    RANDOM,
    MODE_COUNT
};

/** Starts spam in [mode]. Stops any running spam first. */
bool start(Mode mode);
/** Stops spam and the advertiser. */
void stop();
bool isRunning();
Mode mode();
/** Advertisements sent since the current run started. */
uint32_t packets();
/** Short upper-case mode name: "APPLE", "MS", "SAMSUNG", "GOOGLE", "RANDOM". */
const char* modeName(Mode m);

/** Advances the advertiser state machine. Call from the main loop. */
void poll();

}  // namespace blespam
