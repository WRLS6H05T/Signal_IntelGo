// Attaky Cyber Deck Plus - Core: ESP32 1.0 (ESP32-S3-WROOM-1U-N16R8)
// with Expand: Media I/O 1.0 (microSD), Control: Gamepad (Bottom) 1.0 and
// Power: Standard Cell 1.0/1.1.
//
// Pins and I2C addresses are from the Attaky hardware catalog and the
// published Cyber Deck Plus datasheet:
//   display: ST7789 240x320, SCLK 11, MOSI 13, CS 45, DC 12, RST 10, BL 14
//   touch:   FT6636 capacitive, I2C 0x38, reset on AW9523 0x59 P13
//   keys:    AW9523 0x59 P00..P07 (up/down/left/right/enter/L1/R2/power)
//   gamepad: TCA9555 0x22 (left) and 0x26 (right)
//   RGB LED: AW9523 0x59 P10 R, P11 G, P12 B (active low)
//   microSD: Expand Media I/O, SCK 5, MISO 7, MOSI 6, CS 8
//   BOOT:    ESP32-S3 GPIO38
//   fuel:    MAX17048 0x36 (Standard Cell 1.0), INA219 0x44 (1.1)

#pragma once

#include <stdint.h>

// --- Board identity ---
constexpr const char* BOARD_NAME = "Attaky Cyber Deck Plus, ESP32-S3";
constexpr const char* FW_VERSION = "1.4.19";
constexpr const char* BLE_DEVICE_NAME = "IntelGo-Attaky";

// --- Display ---
constexpr int PIN_TFT_BL = 14;
constexpr int TFT_BACKLIGHT_PWM_HZ = 20000;

// --- Shared I2C bus ---
constexpr int PIN_I2C_SDA = 2;
constexpr int PIN_I2C_SCL = 1;

// --- Core, Gamepad and Power I2C addresses ---
constexpr uint8_t I2C_GP_LEFT = 0x22;   // Gamepad TCA9555, left half
constexpr uint8_t I2C_GP_RIGHT = 0x26;  // Gamepad TCA9555, right half
constexpr uint8_t I2C_FUEL = 0x36;      // Power MAX17048 (Standard Cell 1.0)
constexpr uint8_t I2C_TOUCH = 0x38;     // FT6636 capacitive touch
constexpr uint8_t I2C_LIGHT = 0x48;     // STK3311-X (unused)
constexpr uint8_t I2C_IRQ_226 = 0x40;   // INA226 (18650 Cell, unused fallback)
constexpr uint8_t I2C_FUEL_219 = 0x44;  // INA219 (Standard Cell 1.1)
constexpr uint8_t I2C_AW_IRQ = 0x58;    // AW9523 interrupt aggregator
constexpr uint8_t I2C_AW_IO = 0x59;     // AW9523 buttons + RGB LED + touch reset
constexpr uint8_t I2C_KB_LEFT = 0x5A;   // Keyboard (optional, not read)
constexpr uint8_t I2C_KB_RIGHT = 0x5B;

// --- Buttons ---
constexpr int PIN_BOOT = 38;  // direct GPIO, active low; toggles scan

// --- microSD card (Expand Media I/O, separate SPI bus from the display) ---
constexpr int PIN_SD_CS = 8;
constexpr int PIN_SD_SCK = 5;
constexpr int PIN_SD_MISO = 7;
constexpr int PIN_SD_MOSI = 6;

// --- Console ---
// The Android app and the desktop app open this port at 115200.
constexpr uint32_t CONSOLE_BAUD = 115200;

// --- Signal table ---
constexpr int MAX_SIGNALS = 64;
constexpr uint32_t SIGNAL_STALE_MS = 5UL * 60UL * 1000UL;

// Standalone sweep cadence when no host is polling.
constexpr uint32_t SWEEP_PERIOD_MS = 15000;
