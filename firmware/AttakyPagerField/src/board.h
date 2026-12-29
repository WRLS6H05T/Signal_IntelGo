// Attaky Mesh Deck Pager 1W 6X - Core: ESP32 1.0 (ESP32-S3-WROOM-1U-N16R8)
// with Expand: LoRa Pager 1W 1.0, Control: Keyboard (Bottom) 1.0 and
// Power: 6X Standard Cell 1.0.
//
// Pins and I2C addresses are from the Attaky datasheets (Core: ESP32 1.0,
// Expand: LoRa Pager 1W 1.0, Power: 6X Standard Cell 1.0, Control: Keyboard
// (Bottom) 1.0) and the Frame & Connections connector map:
//   display:   ST7789 240x320, SCLK 11, MOSI 13, CS 45, DC 12, RST 10, BL 14
//   touch:     FT6636 capacitive, I2C 0x38, reset on AW9523 0x59 P13
//   keys:      AW9523 0x59 P00..P07 (down/left/enter/right/up/L1/R1/power)
//   RGB LED:   AW9523 0x59 P10 R, P11 G, P12 B (active low)
//   vibration: AW9523 0x59 P14 -> LoRa Pager 1W vibration motor (M-BTB15)
//   keyboard:  AW9523 0x5A and 0x5B (Bottom keyboard, ignored)
//   microSD:   Expand LoRa Pager 1W, SCK 5, MISO 7, MOSI 6, CS 39 (M-BTB42)
//   buzzer:    GPIO40 -> LoRa Pager 1W passive 4 kHz buzzer (M-BTB43)
//   GNSS:      ATGM336H-5N31 UART 9600 bps: module TXD -> host RX 17
//              (M-BTB31), module RXD -> host TX 18 (M-BTB32)
//   LoRa:      E22-900M30S (SX1262), receive only (never transmits): NSS 8
//              (M-BTB33), NRST 9 (M-BTB38), BUSY 16, DIO1 21, RXEN 15.
//              Shares SCK/MOSI/MISO with the microSD. At boot it is held
//              NSS high and NRST low until a LoRa tool opens the radio.
//   BOOT:      ESP32-S3 GPIO38
//   fuel:      MAX17048 0x36 (6X Standard Cell)

#pragma once

#include <stdint.h>

// --- Board identity ---
constexpr const char* BOARD_NAME = "Attaky Mesh Deck Pager 1W 6X, ESP32-S3";
constexpr const char* FW_VERSION = "1.6.0";
constexpr const char* BLE_DEVICE_NAME = "IntelGo-Attaky";

// --- Display ---
constexpr int PIN_TFT_BL = 14;
constexpr int TFT_BACKLIGHT_PWM_HZ = 20000;

// --- Shared I2C bus ---
constexpr int PIN_I2C_SDA = 2;
constexpr int PIN_I2C_SCL = 1;

// --- Core, Keyboard and Power I2C addresses ---
constexpr uint8_t I2C_FUEL = 0x36;      // Power MAX17048 (6X Standard Cell)
constexpr uint8_t I2C_TOUCH = 0x38;     // FT6636 capacitive touch
constexpr uint8_t I2C_LIGHT = 0x48;     // STK3311-X (unused)
constexpr uint8_t I2C_AW_IRQ = 0x58;    // AW9523 interrupt aggregator
constexpr uint8_t I2C_AW_IO = 0x59;     // AW9523 buttons + RGB LED + touch reset
constexpr uint8_t I2C_KB_LEFT = 0x5A;   // Keyboard (Bottom), left half (ignored)
constexpr uint8_t I2C_KB_RIGHT = 0x5B;  // Keyboard (Bottom), right half (ignored)

// --- Buttons ---
constexpr int PIN_BOOT = 38;  // direct GPIO, active low; toggles scan

// --- microSD card (Expand LoRa Pager 1W, SPI bus shared with the LoRa radio) ---
constexpr int PIN_SD_CS = 39;
constexpr int PIN_SD_SCK = 5;
constexpr int PIN_SD_MISO = 7;
constexpr int PIN_SD_MOSI = 6;

// --- Buzzer (Expand LoRa Pager 1W) ---
constexpr int PIN_BUZZER = 40;     // passive buzzer, PWM tone

// --- GNSS (Expand LoRa Pager 1W, ATGM336H-5N31, 9600 bps NMEA) ---
constexpr int PIN_GPS_RX = 17;   // host RX <- module TXD (M-BTB31)
constexpr int PIN_GPS_TX = 18;   // host TX -> module RXD (M-BTB32)
constexpr uint32_t GPS_BAUD = 9600;

// --- LoRa radio (E22-900M30S): parked deselected and in reset until used ---
constexpr int PIN_LORA_NSS = 8;
constexpr int PIN_LORA_NRST = 9;
constexpr int PIN_LORA_RXEN = 15;
constexpr int PIN_LORA_BUSY = 16;
constexpr int PIN_LORA_DIO1 = 21;

// --- Console ---
// The Android app and the desktop app open this port at 115200.
constexpr uint32_t CONSOLE_BAUD = 115200;

// --- Signal table ---
constexpr int MAX_SIGNALS = 64;
constexpr uint32_t SIGNAL_STALE_MS = 5UL * 60UL * 1000UL;

// Standalone sweep cadence when no host is polling.
constexpr uint32_t SWEEP_PERIOD_MS = 15000;
