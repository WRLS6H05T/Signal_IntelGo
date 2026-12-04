// Attaky Core: ESP32 1.0 - the only board this firmware targets.
//
// Every number here is from the public Attaky hardware catalog (Core pin map,
// module I2C addresses) and the validated Arduino template. Nothing in this
// file may be guessed: a wrong pin drives another module's signal, and a wrong
// address reads a stranger's registers.

#pragma once

#include <stdint.h>

// --- Core: ESP32 1.0 ---
constexpr int PIN_I2C_SDA = 2;   // IO2, the bus every module shares
constexpr int PIN_I2C_SCL = 1;   // IO1
constexpr int PIN_TFT_BL = 14;   // ST7789 backlight (LEDC)
constexpr int PIN_BOOT = 38;     // BOOT button, direct GPIO; unused here

// --- Main I2C addresses ---
constexpr uint8_t I2C_GP_LEFT = 0x22;   // Gamepad TCA9555, left half
constexpr uint8_t I2C_GP_RIGHT = 0x26;  // Gamepad TCA9555, right half
constexpr uint8_t I2C_FUEL = 0x36;      // Power MAX17048 fuel gauge
constexpr uint8_t I2C_TOUCH = 0x38;     // FT6636 touch (unused)
constexpr uint8_t I2C_LIGHT = 0x48;     // STK3311-X (unused)
constexpr uint8_t I2C_AW_IRQ = 0x58;    // AW9523 interrupt aggregator (unused)
constexpr uint8_t I2C_AW_IO = 0x59;     // AW9523: 8 buttons + RGB LED + CTP reset
constexpr uint8_t I2C_KB_LEFT = 0x5A;   // Keyboard AW9523, left half (optional)
constexpr uint8_t I2C_KB_RIGHT = 0x5B;  // Keyboard AW9523, right half (optional)

// --- Console ---
// The app opens this port at 115200 and reads the same line transcript it
// reads from a bare C3/C5 sensor, so the speed is part of the contract.
constexpr uint32_t CONSOLE_BAUD = 115200;

// --- Field table ---
// Wi-Fi (up to ~40 in a dense spot) and BLE (up to ~40) share one table. 80
// entries cover a street corner without letting a mall exhaust RAM.
constexpr int MAX_SIGNALS = 80;

// How long a signal stays in the table after its last hearing. Long enough to
// walk past a building and still see what was in it, short enough that the
// list is this walk and not the last one.
constexpr uint32_t SIGNAL_STALE_MS = 5UL * 60UL * 1000UL;

// The background sweep cadence when nothing is polling over USB. A phone that
// is polling drives the scans itself, so this only paces the standalone tool.
constexpr uint32_t SWEEP_PERIOD_MS = 15000;
