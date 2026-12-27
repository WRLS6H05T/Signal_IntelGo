// Waveshare ESP32-S3-Touch-AMOLED-2.06 watch board.
//
// Pins and devices are from the Waveshare wiki and the Arduino examples:
//   display: CO5300 410x502 AMOLED, QSPI SIO0..3 4/5/6/7, SCLK 11, CS 12,
//            RESET 8, TE 13, column offset 22
//   touch:   FT3168 at I2C 0x38, SDA 15, SCL 14, RESET 9, INT 38
//   power:   AXP2101 at I2C 0x34, battery / charge gauge
//   audio:   ES8311 codec at I2C 0x18, MCLK 16, BCLK 41, WS 45, DOUT 40,
//            amplifier enable PA_CTRL 46
//   microSD: SDMMC 1-bit, CLK 2, CMD 1, D0 3 (card select 17)
//   keys:    BOOT GPIO0 active low, PWR GPIO10 active high
//   USB:     native USB CDC on GPIO19/20

#pragma once

#include <stdint.h>

// --- Board identity ---
constexpr const char* BOARD_NAME = "Waveshare ESP32-S3-Touch-AMOLED-2.06, ESP32-S3";
constexpr const char* FW_VERSION = "1.0.0";
constexpr const char* BLE_DEVICE_NAME = "IntelGo-Watch";

// --- Display ---
constexpr int PIN_LCD_SDIO0 = 4;
constexpr int PIN_LCD_SDIO1 = 5;
constexpr int PIN_LCD_SDIO2 = 6;
constexpr int PIN_LCD_SDIO3 = 7;
constexpr int PIN_LCD_SCLK = 11;
constexpr int PIN_LCD_CS = 12;
constexpr int PIN_LCD_RST = 8;
constexpr int PIN_LCD_TE = 13;
constexpr int LCD_WIDTH = 410;
constexpr int LCD_HEIGHT = 502;
constexpr int LCD_COL_OFFSET = 22;

// --- Shared I2C bus ---
constexpr int PIN_I2C_SDA = 15;
constexpr int PIN_I2C_SCL = 14;

// --- I2C addresses ---
constexpr uint8_t I2C_TOUCH = 0x38;    // FT3168 capacitive touch
constexpr uint8_t I2C_PMU = 0x34;      // AXP2101 power management
constexpr uint8_t I2C_CODEC = 0x18;    // ES8311 audio codec

// --- Touch ---
constexpr int PIN_TOUCH_RST = 9;
constexpr int PIN_TOUCH_INT = 38;

// --- Buttons ---
constexpr int PIN_BOOT = 0;   // direct GPIO, active low
constexpr int PIN_PWR = 10;   // active high while the PWR key is pressed

// --- Vibration motor (driver on board, motor pads may be empty) ---
constexpr int PIN_MOTOR = 18;  // high = motor on, powered by AXP2101 ALDO3

// --- microSD card (SDMMC 1-bit) ---
constexpr int PIN_SD_CLK = 2;
constexpr int PIN_SD_CMD = 1;
constexpr int PIN_SD_D0 = 3;
constexpr int PIN_SD_CS = 17;

// --- Console ---
// Native USB CDC, so the host baud rate does not change the USB link.
constexpr uint32_t CONSOLE_BAUD = 115200;

// --- Signal table ---
constexpr int MAX_SIGNALS = 64;
constexpr uint32_t SIGNAL_STALE_MS = 5UL * 60UL * 1000UL;

// Standalone sweep cadence when no host is polling.
constexpr uint32_t SWEEP_PERIOD_MS = 15000;
