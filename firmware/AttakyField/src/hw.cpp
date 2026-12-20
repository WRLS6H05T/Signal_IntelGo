#include "hw.h"

#include <Arduino.h>
#include <Wire.h>

#include "board.h"

namespace {

bool g_bus = false;
bool g_aw59 = false;
bool g_aw58 = false;
bool g_gpLeft = false;
bool g_gpRight = false;
bool g_keyboard = false;
bool g_touch = false;
bool g_touchDown = false;
bool g_portrait = false;
uint8_t g_rgbBits = 0x0F;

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
// A reset clears the power-on state that drives every port low into the
// pull-ups (and shows every button as pressed).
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
           writeReg(addr, 0x02, outP0) && writeReg(addr, 0x03, outP1) &&
           writeReg(addr, 0x06, 0xFF) && writeReg(addr, 0x07, 0xFF);
}

// 0x58 aggregates every peripheral interrupt and powers up driving all
// sixteen ports low into the chips that own those lines. Nothing here reads
// it, so it is left as inputs with its own interrupts masked.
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

// TCA9555: configuration 1 = input, so the whole chip stays as inputs.
// The keys are all this firmware reads; the module's LED pins are untouched.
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

// Writes the RGB output bits only (P10..P12 and the always-released CTP
// reset on P13), never touching the button inputs on P00..P07.
void ledWrite(uint8_t r, uint8_t g, uint8_t b) {
    if (!g_aw59) return;
    // Bits 0..2 are R/G/B, active low; bit 3 keeps CTP_RESET released.
    const uint8_t bits = (uint8_t)(0x08 | (r ? 0x00 : 0x01) | (g ? 0x00 : 0x02) |
                                   (b ? 0x00 : 0x04));
    if (bits == g_rgbBits) return;
    g_rgbBits = bits;
    writeReg(I2C_AW_IO, 0x03, bits);
}

hw::Touch g_lastTouch;
bool g_tapped = false;

void touchRead() {
    if (!g_touch) return;
    // buf[0] = fingers, buf[1..4] = first contact:
    //   [1] = (event << 6) | x_hi, [2] = x_lo, [3] = id | y_hi, [4] = y_lo
    uint8_t buf[5] = {0};
    if (!readRegs(I2C_TOUCH, 0x02, buf, sizeof buf)) return;
    const uint8_t event = (uint8_t)((buf[1] >> 6) & 0x03);
    const bool down = buf[0] != 0 && event != 0x01;  // 0x01 = lift up
    // A tap is the press edge. Coordinates are latched on that edge, mapped
    // to the current screen orientation, and returned once by hw::touch().
    if (down && !g_touchDown) {
        uint16_t px = (uint16_t)(((buf[1] & 0x0F) << 8) | buf[2]);
        uint16_t py = (uint16_t)(((buf[3] & 0x0F) << 8) | buf[4]);
        if (px > 239) px = 239;
        if (py > 319) py = 319;
        hw::Touch t;
        if (!g_portrait) {
            // Rotation 3: landscape 320x240, upright on the 180-degree panel.
            t.x = (uint16_t)(319 - py);
            t.y = px;
        } else {
            // Rotation 2: portrait 240x320, upright on the 180-degree panel.
            t.x = (uint16_t)(239 - px);
            t.y = (uint16_t)(319 - py);
        }
        g_lastTouch = t;
        g_tapped = true;
    }
    g_touchDown = down;
}

bool batteryMax17048(int& percent, float& volts) {
    uint8_t b[2];
    if (!readRegs(I2C_FUEL, 0x02, b, 2)) return false;
    // MAX17048 VCELL is 78.125 uV per LSB (5/64 mV).
    volts = (float)(((uint16_t)b[0] << 8) | b[1]) * 0.000078125f;
    // A gauge that answers with no cell fitted (USB powered) reports a
    // near-zero pack; treat that as no battery, not 0 %.
    if (volts < 2.8f) return false;
    if (!readRegs(I2C_FUEL, 0x04, b, 2)) return false;  // SOC, 1/256 %
    percent = (int)((((uint16_t)b[0] << 8) | b[1]) / 256.0f);
    if (percent < 0) percent = 0;
    if (percent > 100) percent = 100;
    return true;
}

bool batteryINA219(int& percent, float& volts) {
    uint8_t b[2];
    if (!readRegs(I2C_FUEL_219, 0x02, b, 2)) return false;  // bus voltage
    const uint16_t raw = (uint16_t)(((uint16_t)b[0] << 8) | b[1]);
    volts = (float)((raw >> 3) * 0.004f);  // 4 mV per LSB
    if (volts < 2.8f) return false;
    int p = (int)((volts - 3.3f) * 100.0f / 0.9f);
    if (p < 0) p = 0;
    if (p > 100) p = 100;
    percent = p;
    return true;
}

bool batteryINA226(int& percent, float& volts) {
    uint8_t b[2];
    if (!readRegs(I2C_IRQ_226, 0x02, b, 2)) return false;  // bus voltage
    const uint16_t raw = (uint16_t)(((uint16_t)b[0] << 8) | b[1]);
    volts = (float)raw * 0.00125f;  // 1.25 mV per LSB
    if (volts < 2.8f) return false;
    int p = (int)((volts - 3.3f) * 100.0f / 0.9f);
    if (p < 0) p = 0;
    if (p > 100) p = 100;
    percent = p;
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
    // before us; one reset at boot is cheap, later is not.
    Wire.end();
    delay(10);
    Wire.begin(PIN_I2C_SDA, PIN_I2C_SCL, 400000);

    // P00..P07 inputs (buttons), P10..P13 outputs (RGB + touch reset).
    // Reset line released high, RGB off.
    g_aw59 = aw9523Init(I2C_AW_IO, 0xFF, 0xF0, 0x00, 0x0F);
    g_rgbBits = 0x0F;
    // Before the touch controller leaves reset, quiet 0x58 so it does not
    // drive the controller's interrupt line while it wakes up.
    g_aw58 = aw9523Quiet(I2C_AW_IRQ);

    g_gpLeft = tca9555Init(I2C_GP_LEFT);
    g_gpRight = tca9555Init(I2C_GP_RIGHT);
    g_keyboard = probe(I2C_KB_LEFT) || probe(I2C_KB_RIGHT);
    pinMode(PIN_BOOT, INPUT_PULLUP);

    // FT6636 touch: pulse CTP_RESET (AW9523 0x59 P13, active low), then apply
    // the known-good report period.
    if (g_aw59) {
        writeReg(I2C_AW_IO, 0x03, 0x07);  // RGB off, reset asserted low
        delay(10);
        writeReg(I2C_AW_IO, 0x03, 0x0F);  // RGB off, reset released high
        delay(300);
    }
    if (probe(I2C_TOUCH)) {
        const bool mode = writeReg(I2C_TOUCH, 0x00, 0x00);
        writeReg(I2C_TOUCH, 0x86, 0x00);
        writeReg(I2C_TOUCH, 0x88, 0x06);
        g_touch = mode;
    }

    Serial.printf("[HW] core keys=%s irq=%s gamepad=%s keyboard=%s touch=%s\n",
                  g_aw59 ? "ok" : "absent", g_aw58 ? "ok" : "absent",
                  (g_gpLeft || g_gpRight) ? "ok" : "absent",
                  g_keyboard ? "ignored" : "absent", g_touch ? "ok" : "absent");
}

bool bootPressed() { return digitalRead(PIN_BOOT) == LOW; }

Buttons buttons() {
    Buttons b;
    uint8_t p0 = 0xFF;
    uint8_t p1 = 0xFF;
    if (g_aw59 && aw9523Read(I2C_AW_IO, p0, p1)) {
        b.down = !(p0 & (1u << 0));   // P00
        b.left = !(p0 & (1u << 1));   // P01
        b.ok = !(p0 & (1u << 2));     // P02 SELECT / ENTER
        b.right = !(p0 & (1u << 3));  // P03
        b.up = !(p0 & (1u << 4));     // P04
        b.act = !(p0 & (1u << 5));    // P05 L1
        b.back = !(p0 & (1u << 6));   // P06 R2 top-right shoulder
        b.scan = !(p0 & (1u << 7));   // P07 POWER short press
    }

    if (g_gpLeft) {
        uint16_t v = 0xFFFF;
        if (tca9555Read(I2C_GP_LEFT, v)) {
            b.up = b.up || !(v & (1u << 5));
            b.down = b.down || !(v & (1u << 2));
            b.left = b.left || !(v & (1u << 4));
            b.right = b.right || !(v & (1u << 3));
            const bool l1 = !(v & (1u << 6));
            const bool l2 = !(v & (1u << 7));
            b.prev = b.prev || l1 || l2;
        }
    }
    if (g_gpRight) {
        uint16_t v = 0xFFFF;
        if (tca9555Read(I2C_GP_RIGHT, v)) {
            b.ok = b.ok || !(v & (1u << 3));   // A
            b.back = b.back || !(v & (1u << 4));  // B
            b.act = b.act || !(v & (1u << 2));  // X
            b.scan = b.scan || !(v & (1u << 5)) || !(v & (1u << 1));  // Y, R1
            b.next = b.next || !(v & (1u << 0));  // R2
        }
    }
    b.ok = b.ok || bootPressed();
    b.held = b.up || b.down || b.left || b.right || b.ok || b.back || b.act ||
             b.scan || b.prev || b.next;
    return b;
}

Touch touch() {
    touchRead();
    Touch t;
    if (g_tapped) {
        g_tapped = false;
        t = g_lastTouch;
        t.tapped = true;
    }
    return t;
}

bool touchReady() { return g_touch; }

void setPortrait(bool portrait) { g_portrait = portrait; }

int batteryMilliVolts() {
    int pct = -1;
    float volts = 0.0f;
    if (batteryMax17048(pct, volts)) return (int)(volts * 1000.0f + 0.5f);
    if (batteryINA219(pct, volts)) return (int)(volts * 1000.0f + 0.5f);
    if (batteryINA226(pct, volts)) return (int)(volts * 1000.0f + 0.5f);
    return 0;
}

int batteryPercent() {
    int pct = -1;
    float volts = 0.0f;
    if (batteryMax17048(pct, volts)) return pct;
    if (batteryINA219(pct, volts)) return pct;
    if (batteryINA226(pct, volts)) return pct;
    return -1;
}

bool keyboardPresent() { return g_keyboard; }

void ledRgb(uint8_t r, uint8_t g, uint8_t b) {
    // The expander channels are on/off in plain GPIO mode. Use a low
    // threshold so the smooth sweep animation still crosses over.
    ledWrite(r > 24 ? 255 : 0, g > 24 ? 255 : 0, b > 24 ? 255 : 0);
}

void led(uint8_t colour) {
    switch (colour) {
        case 1: ledWrite(0, 255, 0); break;    // green
        case 2: ledWrite(255, 165, 0); break;  // amber
        case 3: ledWrite(255, 0, 0); break;    // red
        case 4: ledWrite(0, 0, 255); break;    // blue
        default: ledWrite(0, 0, 0); break;
    }
}

}  // namespace hw
