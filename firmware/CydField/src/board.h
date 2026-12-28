// Freenove ESP32 Display 2.8 (CYD, FNK0103) - the board this firmware targets.
//
// Pins are from the Freenove FNK0103 documentation and board support files:
//   display: HSPI MOSI 13, MISO 12, SCK 14, CS 15, DC 2, backlight 21
//   touch:   XPT2046 CLK 25, DIN 32, DOUT 39, CS 33
//   RGB LED: R 22, G 16, B 17
//   BOOT:    GPIO 0 (also the only physical button)

#pragma once

#include <stdint.h>

// --- Board identity ---
constexpr const char* BOARD_NAME = "Freenove CYD 2.8 FNK0103, ESP32";
constexpr const char* FW_VERSION = "1.5.0";
constexpr const char* BLE_DEVICE_NAME = "IntelGo-CYD";

// --- Display ---
constexpr int PIN_TFT_BL = 21;

// --- Touch (XPT2046, separate GPIO, not on the display SPI bus) ---
constexpr int PIN_TOUCH_CLK = 25;
constexpr int PIN_TOUCH_DIN = 32;
constexpr int PIN_TOUCH_DOUT = 39;
constexpr int PIN_TOUCH_CS = 33;
// Calibration values from Freenove's own 2.8-inch draw example.
constexpr uint16_t TOUCH_X_MIN = 527;
constexpr uint16_t TOUCH_X_MAX = 3552;
constexpr uint16_t TOUCH_Y_MIN = 683;
constexpr uint16_t TOUCH_Y_MAX = 3464;

// --- Button and RGB LED ---
constexpr int PIN_BOOT = 0;
constexpr int PIN_RGB_R = 22;
constexpr int PIN_RGB_G = 16;
constexpr int PIN_RGB_B = 17;

// --- Battery voltage (1:2 divider from the battery connector) ---
constexpr int PIN_BAT_ADC = 34;
// 1-cell LiPo limits for the gauge: 4.20 V is full charge. 3.30 V is empty,
// above the 3.0 V cell minimum, so the gauge reads 0 before the cell is damaged.
constexpr int BAT_PRESENT_MV = 2500;
constexpr int BAT_EMPTY_MV = 3300;
constexpr int BAT_FULL_MV = 4200;

// --- microSD card (VSPI, separate bus from the display HSPI) ---
constexpr int PIN_SD_CS = 5;
constexpr int PIN_SD_SCK = 18;
constexpr int PIN_SD_MISO = 19;
constexpr int PIN_SD_MOSI = 23;

// --- Console ---
// The Android app and the desktop app open this port at 115200.
constexpr uint32_t CONSOLE_BAUD = 115200;

// --- Signal table ---
constexpr int MAX_SIGNALS = 40;  // keep DRAM free for BLE + Wi-Fi + the BLE link
constexpr uint32_t SIGNAL_STALE_MS = 5UL * 60UL * 1000UL;

// Standalone sweep cadence when no host is polling.
constexpr uint32_t SWEEP_PERIOD_MS = 15000;
