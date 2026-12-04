#include "hw.h"

#include <Arduino.h>
#include <Wire.h>

#include "board.h"

namespace {

bool g_bus = false;
bool g_aw59 = false;
bool g_gpLeft = false;
bool g_gpRight = false;
bool g_cell = false;
bool g_keyboard = false;
bool g_touch = false;
bool g_touchDown = false;
uint8_t g_ledBits = 0xFF;

bool probe(uint8_t addr) {
    Wire.beginTransmission(addr);
    return Wire.endTransmission() == 0;
}

bool writeReg(uint8_t addr, uint8_t reg, uint8_t value) {
    Wire.beginTransmission(addr);
    Wire.write(reg);
    Wire.write(value);
    return Wire.endTransmission() == 0;
}

bool readRegs(uint8_t addr, uint8_t reg, uint8_t* buf, size_t n) {
    Wire.beginTransmission(addr);
    Wire.write(reg);
    if (Wire.endTransmission(false) != 0) return false;
    if (Wire.requestFrom((int)addr, (int)n) != (int)n) return false;
    for (size_t i = 0; i < n; i++) buf[i] = (uint8_t)Wire.read();
    return true;
}

// AW9523 registers: 0x00/0x01 input, 0x02/0x03 output, 0x04/0x05 direction
// (0 = output, 1 = input), 0x12/0x13 LED mode (1 = plain GPIO), 0x7F reset.
//
// The reset is what makes the keys readable: POR leaves the pins actively
// driven, which fights the pull-ups and shows every button as pressed.
bool aw9523Init(uint8_t addr, uint8_t dirP0, uint8_t dirP1, uint8_t outP0, uint8_t outP1) {
    if (!probe(addr)) return false;
    Wire.beginTransmission(addr);
    Wire.write(0x7F);
    Wire.write(0x00);
    if (Wire.endTransmission() != 0) return false;
    delay(2);
    return writeReg(addr, 0x12, 0xFF) &&  // P0 pins as GPIO, not LED drivers
           writeReg(addr, 0x13, 0xFF) &&  // P1 pins as GPIO
           writeReg(addr, 0x04, dirP0) && writeReg(addr, 0x05, dirP1) &&
           writeReg(addr, 0x02, outP0) && writeReg(addr, 0x03, outP1);
}

// The Core's second expander (0x58) aggregates the interrupt lines of every
// other chip in the build, and it powers up with all sixteen ports as outputs
// driving low - straight into the chips that own those lines. Nothing here
// reads it, so it is left as inputs with its own interrupts masked.
bool aw9523Quiet(uint8_t addr) {
    if (!probe(addr)) return false;
    Wire.beginTransmission(addr);
    Wire.write(0x7F);
    Wire.write(0x00);
    if (Wire.endTransmission() != 0) return false;
    delay(2);
    return writeReg(addr, 0x12, 0xFF) && writeReg(addr, 0x13, 0xFF) &&
           writeReg(addr, 0x04, 0xFF) && writeReg(addr, 0x05, 0xFF) &&
           writeReg(addr, 0x06, 0xFF) && writeReg(addr, 0x07, 0xFF);
}

bool aw9523Read(uint8_t addr, uint8_t& p0, uint8_t& p1) {
    uint8_t b[2] = {0xFF, 0xFF};
    if (!readRegs(addr, 0x00, b, 2)) return false;
    p0 = b[0];
    p1 = b[1];
    return true;
}

// TCA9555: configuration 1 = input, so the whole chip is left as inputs.
// That is all the gamepad needs - the keys are the only thing read - and it
// cannot disturb the module's indicator LED pins.
bool tca9555Init(uint8_t addr) {
    if (!probe(addr)) return false;
    return writeReg(addr, 0x04, 0x00) && writeReg(addr, 0x05, 0x00) &&
           writeReg(addr, 0x06, 0xFF) && writeReg(addr, 0x07, 0xFF);
}

bool tca9555Read(uint8_t addr, uint16_t& value) {
    uint8_t b[2] = {0xFF, 0xFF};
    if (!readRegs(addr, 0x00, b, 2)) return false;
    value = (uint16_t)b[0] | ((uint16_t)b[1] << 8);
    return true;
}

}  // namespace

namespace hw {

void begin() {
    g_bus = Wire.begin(PIN_I2C_SDA, PIN_I2C_SCL, 400000);
    if (!g_bus) {
        Serial.println("[HW] I2C bus did not start; screen and radio only");
        return;
    }
    // The S3's I2C peripheral can be left hung by whatever touched the bus
    // before us; the Attaky bring-up notes record it as a known bus-hang case.
    // One reset at the start of boot is cheap, doing it later is not.
    Wire.end();
    delay(10);
    Wire.begin(PIN_I2C_SDA, PIN_I2C_SCL, 400000);

    // DIN 0xFF: all eight buttons are inputs. D1N 0xF0: P10-P13 are outputs
    // (RGB + CTP reset), P14-P17 inputs. Leaving the reset line released
    // (0x0F) so the touch controller is not held down by a tool that never
    // uses it.
    g_aw59 = aw9523Init(I2C_AW_IO, 0xFF, 0xF0, 0x00, 0x0F);
    // Before the touch controller is let out of reset, so 0x58 is not driving
    // the controller's interrupt line while it wakes up.
    const bool irq = aw9523Quiet(I2C_AW_IRQ);

    g_gpLeft = tca9555Init(I2C_GP_LEFT);
    g_gpRight = tca9555Init(I2C_GP_RIGHT);
    g_cell = probe(I2C_FUEL);

    // The keyboard is probed only so the status screen can say it was seen and
    // ignored. No key on it is ever read: nothing in this tool requires one.
    g_keyboard = probe(I2C_KB_LEFT) || probe(I2C_KB_RIGHT);

    // BOOT is a direct MCU pin, so it keeps working when no expander answers.
    pinMode(PIN_BOOT, INPUT_PULLUP);
    const bool touch = touchBegin();
    led(1);  // after touchBegin: it drives the same register the LEDs sit on.

    Serial.printf("[HW] core keys=%s irq=%s gamepad=%s cell=%s keyboard=%s touch=%s\n",
                  g_aw59 ? "ok" : "absent",
                  irq ? "ok" : "absent",
                  (g_gpLeft || g_gpRight) ? "ok" : "absent",
                  g_cell ? "ok" : "absent",
                  g_keyboard ? "ignored" : "absent",
                  touch ? "ok" : "absent");
}

// The byte the last keys() read saw. One I2C transaction per tick serves
// both the actions and the status page's diagnostic.
static uint8_t g_keysRaw = 0xFF;

uint8_t keysRaw() { return g_keysRaw; }

Keys keys() {
    Keys k;
    g_keysRaw = 0xFF;
    if (!g_aw59) return k;
    uint8_t p0 = 0xFF, p1 = 0xFF;
    if (!aw9523Read(I2C_AW_IO, p0, p1)) return k;
    g_keysRaw = p0;
    k.down = !(p0 & (1u << 0));   // P00
    k.left = !(p0 & (1u << 1));   // P01
    k.enter = !(p0 & (1u << 2));  // P02
    k.right = !(p0 & (1u << 3));  // P03
    k.up = !(p0 & (1u << 4));     // P04
    k.l1 = !(p0 & (1u << 5));     // P05
    // P06 is the top-right shoulder, which Attaky call R2 (not R1). Read as
    // R1 it left BACK unreachable on a Core with no gamepad clipped on.
    k.r2 = !(p0 & (1u << 6));     // P06
    k.pwr = !(p0 & (1u << 7));    // P07, short press; long press is the power switch
    return k;
}

Gamepad gamepad() {
    Gamepad g;
    g.present = g_gpLeft || g_gpRight;
    if (g_gpLeft) {
        uint16_t v = 0xFFFF;
        if (tca9555Read(I2C_GP_LEFT, v)) {
            g.up = !(v & (1u << 5));
            g.down = !(v & (1u << 2));
            g.left = !(v & (1u << 4));
            g.right = !(v & (1u << 3));
            g.l1 = !(v & (1u << 6));
            g.l2 = !(v & (1u << 7));
        }
    }
    if (g_gpRight) {
        uint16_t v = 0xFFFF;
        if (tca9555Read(I2C_GP_RIGHT, v)) {
            g.a = !(v & (1u << 3));
            g.b = !(v & (1u << 4));
            g.x = !(v & (1u << 2));
            g.y = !(v & (1u << 5));
            g.r1 = !(v & (1u << 1));
            g.r2 = !(v & (1u << 0));
        }
    }
    return g;
}

bool cellPresent() { return g_cell; }
bool keyboardPresent() { return g_keyboard; }

bool bootPressed() { return digitalRead(PIN_BOOT) == LOW; }

bool touchBegin() {
    // CTP_RESET is AW9523 @ 0x59 P13, active low; the LED channels stay off.
    if (g_aw59) {
        writeReg(I2C_AW_IO, 0x03, 0x07);
        delay(10);
        writeReg(I2C_AW_IO, 0x03, 0x0F);
        delay(350);
    }
    if (!probe(I2C_TOUCH)) return false;
    if (!writeReg(I2C_TOUCH, 0x00, 0x00)) return false;  // normal working mode
    delay(50);
    g_touch = true;
    return true;
}

bool touchTapped() {
    if (!g_touch) return false;
    uint8_t st = 0;
    if (!readRegs(I2C_TOUCH, 0x02, &st, 1)) return false;
    const bool down = (st & 0x0F) != 0;
    const bool fresh = down && !g_touchDown;
    g_touchDown = down;
    return fresh;
}

bool battery(int& percent, float& volts) {
    if (!g_cell) return false;
    uint8_t b[2];
    if (!readRegs(I2C_FUEL, 0x02, b, 2)) return false;
    // MAX17048 VCELL counts 78.125 uV per LSB (5/64 mV), so a 4.076 V cell
    // reads as 4.08 V, not 65 V.
    volts = (float)(((uint16_t)b[0] << 8) | b[1]) * 0.000078125f;
    // A gauge that answers while no cell is fitted (the module powered from
    // USB) reports a near-zero pack. That is not a flat battery, it is no
    // battery: calling it 0 % would paint the LED red on a healthy device.
    if (volts < 2.8f) return false;
    if (!readRegs(I2C_FUEL, 0x04, b, 2)) return false;  // SOC, 1/256 %
    percent = (int)((((uint16_t)b[0] << 8) | b[1]) / 256.0f);
    if (percent < 0) percent = 0;
    if (percent > 100) percent = 100;
    return true;
}

void led(uint8_t colour) {
    if (!g_aw59) return;
    // Bits 0..2 are R/G/B, active low; bit 3 keeps CTP_RESET released.
    uint8_t bits;
    switch (colour) {
        case 1: bits = 0x0D; break;  // green: G on
        case 2: bits = 0x09; break;  // amber: R + G
        case 3: bits = 0x0B; break;  // red
        case 4: bits = 0x0E; break;  // blue
        default: bits = 0x0F; break;
    }
    if (bits == g_ledBits) return;
    g_ledBits = bits;
    writeReg(I2C_AW_IO, 0x03, bits);
}

}  // namespace hw
