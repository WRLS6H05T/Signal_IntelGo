// Attaky Mesh Deck Junior - Core: ESP32 1.0 (ESP32-S3-WROOM-1U-N16R8)
// with Expand: LoRa / GPS 1.0 (Lora Junior), Control: Keyboard (Bottom) 1.0
// and Power: Standard Cell 1.0 or 1.1. A Control: Gamepad (Bottom) 1.0 can
// chain on the bottom FPC cable beside the keyboard; the firmware reads it
// and the Core keys, and ignores the keyboard.
//
// Pins and I2C addresses are from the Attaky datasheets and Frame &
// Connections connector map:
//   display:   ST7789 240x320, SCLK 11, MOSI 13, CS 45, DC 12, RST 10, BL 14
//   touch:     FT6636 capacitive, I2C 0x38, reset on AW9523 0x59 P13
//   keys:      AW9523 0x59 P00..P07 (down/left/enter/right/up/L1/R1/power)
//   gamepad:   TCA9555 0x22 (left half), 0x26 (right half), on the FPC bus
//   RGB LED:   AW9523 0x59 P10 R, P11 G, P12 B (active low)
//   keyboard:  AW9523 0x5A and 0x5B (Bottom keyboard, ignored)
//   LoRa:      Ra-01SH (SX1262), receive only (never transmits): NSS 8
//              (M-BTB33 -> F-BTB43), RESET 9 (M-BTB38 -> F-BTB38), BUSY 16
//              (M-BTB30 -> F-BTB46), DIO1 21 (M-BTB39 -> F-BTB37). Shares
//              the FSPI bus SCK 5, MISO 7, MOSI 6. At boot it is held NSS
//              high and NRST low until a LoRa tool opens the radio.
//   GNSS:      ATGM336H-5N31 UART 9600 bps: module TXD -> host RX 17
//              (M-BTB31 -> F-BTB45), module RXD -> host TX 18
//              (M-BTB32 -> F-BTB44)
//   BOOT:      ESP32-S3 GPIO38
//   fuel:      MAX17048 0x36 (Standard Cell 1.0), INA219 0x44 (1.1)
//
// Expand: LoRa / GPS 1.0 has no microSD slot, buzzer or vibration motor.

#pragma once

#include <stdint.h>

// --- Board identity ---
constexpr const char* BOARD_NAME = "Attaky Mesh Deck Junior, ESP32-S3";
constexpr const char* FW_VERSION = "1.6.0";
constexpr const char* BLE_DEVICE_NAME = "IntelGo-Attaky";

// --- Display ---
constexpr int PIN_TFT_BL = 14;
constexpr int TFT_BACKLIGHT_PWM_HZ = 20000;

// --- Shared I2C bus ---
constexpr int PIN_I2C_SDA = 2;
constexpr int PIN_I2C_SCL = 1;

// --- Core, Gamepad, Keyboard and Power I2C addresses ---
constexpr uint8_t I2C_GP_LEFT = 0x22;   // Gamepad TCA9555, left half
constexpr uint8_t I2C_GP_RIGHT = 0x26;  // Gamepad TCA9555, right half
constexpr uint8_t I2C_FUEL = 0x36;      // Power MAX17048 (Standard Cell 1.0)
constexpr uint8_t I2C_TOUCH = 0x38;     // FT6636 capacitive touch
constexpr uint8_t I2C_FUEL_219 = 0x44;  // Power INA219 (Standard Cell 1.1)
constexpr uint8_t I2C_LIGHT = 0x48;     // STK3311-X (unused)
constexpr uint8_t I2C_AW_IRQ = 0x58;    // AW9523 interrupt aggregator
constexpr uint8_t I2C_AW_IO = 0x59;     // AW9523 buttons + RGB LED + touch reset
constexpr uint8_t I2C_KB_LEFT = 0x5A;   // Keyboard (Bottom), left half (ignored)
constexpr uint8_t I2C_KB_RIGHT = 0x5B;  // Keyboard (Bottom), right half (ignored)

// --- Buttons ---
constexpr int PIN_BOOT = 38;  // direct GPIO, active low; toggles scan

// --- LoRa radio (Ra-01SH, SX1262): parked deselected and in reset until used ---
// Expand LoRa / GPS 1.0: SCK 5, MISO 7, MOSI 6 on the FSPI bus.
constexpr int PIN_LORA_SCK = 5;
constexpr int PIN_LORA_MISO = 7;
constexpr int PIN_LORA_MOSI = 6;
constexpr int PIN_LORA_NSS = 8;
constexpr int PIN_LORA_NRST = 9;
constexpr int PIN_LORA_BUSY = 16;
constexpr int PIN_LORA_DIO1 = 21;

// --- GNSS (Expand LoRa / GPS 1.0, ATGM336H-5N31, 9600 bps NMEA) ---
constexpr int PIN_GPS_RX = 17;   // host RX <- module TXD (M-BTB31)
constexpr int PIN_GPS_TX = 18;   // host TX -> module RXD (M-BTB32)
constexpr uint32_t GPS_BAUD = 9600;

// --- Console ---
// The Android app and the desktop app open this port at 115200.
constexpr uint32_t CONSOLE_BAUD = 115200;

// --- Signal table ---
constexpr int MAX_SIGNALS = 64;
constexpr uint32_t SIGNAL_STALE_MS = 5UL * 60UL * 1000UL;

// Standalone sweep cadence when no host is polling.
constexpr uint32_t SWEEP_PERIOD_MS = 15000;
