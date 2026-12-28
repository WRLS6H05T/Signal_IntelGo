// Waveshare ESP32-S3-Touch-AMOLED-2.06 hardware layer.
//
// Touch: FT3168 at I2C 0x38 (same report layout as the FT6636 used on the
// Attaky Core: 0x02 fingers, 0x03..0x06 first contact X/Y).
// Power: AXP2101 at I2C 0x34 through XPowersLib for battery percent/voltage.
// Keys:  BOOT GPIO0 (low = pressed) is sleep/wake, PWR GPIO10 (high = pressed) toggles scan
//        (high = pressed) acts as the scan toggle.
// There is no RGB LED and no Gamepad on this board; those calls are no-ops.

#include "hw.h"

#include <Arduino.h>
#include <Wire.h>
#include <math.h>

#include <XPowersLib.h>

#include "board.h"
#include "gfx_compat.h"

namespace {

bool g_bus = false;
volatile bool g_pwrSeen = false;
bool g_touch = false;
bool g_touchDown = false;
bool g_portrait = false;
bool g_pmu = false;
uint32_t g_battMs = 0;
int g_battPct = -1;
int g_battMv = 0;
uint8_t g_imuAddr = 0;
XPowersPMU g_power;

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

void IRAM_ATTR pwrKeyIsr() {
    g_pwrSeen = true;
}

hw::Touch g_lastTouch;
bool g_tapped = false;
bool g_touchActive = false;
bool g_swiped = false;
bool g_touchPower = true;
hw::Touch g_swipeTouch;
uint16_t g_startX = 0, g_startY = 0, g_lastX = 0, g_lastY = 0;

void touchRead() {
    if (!g_touch || !g_touchPower) return;
    // buf[0] = fingers, buf[1..4] = first contact:
    //   [1] = (event << 6) | x_hi, [2] = x_lo, [3] = id | y_hi, [4] = y_lo
    uint8_t buf[5] = {0};
    if (!readRegs(I2C_TOUCH, 0x02, buf, sizeof buf)) return;
    const uint8_t event = (uint8_t)((buf[1] >> 6) & 0x03);
    const bool down = buf[0] != 0 && event != 0x01;  // 0x01 = lift up
    if (down) {
        const uint16_t px = (uint16_t)(((buf[1] & 0x0F) << 8) | buf[2]);
        const uint16_t py = (uint16_t)(((buf[3] & 0x0F) << 8) | buf[4]);
        uint16_t vx = 0, vy = 0;
        watchgfx::nativeToVirtual(px, py, vx, vy);
        if (!g_touchDown) {
            g_touchActive = true;
            g_startX = vx;
            g_startY = vy;
            hw::Touch t;
            t.x = vx;
            t.y = vy;
            g_lastTouch = t;
        }
        g_lastX = vx;
        g_lastY = vy;
    } else if (g_touchDown && g_touchActive) {
        // Finger lifted: report a swipe after a drag, otherwise a tap at the
        // press point. Waiting for the lift lets a swipe start on any row.
        const int dx = (int)g_lastX - (int)g_startX;
        const int dy = (int)g_lastY - (int)g_startY;
        const int adx = dx < 0 ? -dx : dx;
        const int ady = dy < 0 ? -dy : dy;
        g_touchActive = false;
        if ((adx >= 24 && adx > ady) || (ady >= 24 && ady > adx)) {
            hw::Touch s;
            s.x = g_lastX;
            s.y = g_lastY;
            s.startX = g_startX;
            s.startY = g_startY;
            s.dx = (int16_t)dx;
            s.dy = (int16_t)dy;
            s.swiped = true;
            g_swipeTouch = s;
            g_swiped = true;
        } else {
            hw::Touch t;
            t.x = g_startX;
            t.y = g_startY;
            t.dx = (int16_t)dx;
            t.dy = (int16_t)dy;
            t.tapped = true;
            g_lastTouch = t;
            g_tapped = true;
        }
    }
    g_touchDown = down;
}

void refreshBattery() {
    if (!g_pmu) return;
    const uint32_t now = millis();
    if (g_battMs != 0 && now - g_battMs < 2000UL) return;
    g_battMs = now ? now : 1;
    if (!g_power.isBatteryConnect()) {
        g_battPct = -1;
        g_battMv = 0;
        return;
    }
    int pct = g_power.getBatteryPercent();
    if (pct < 0) pct = 0;
    if (pct > 100) pct = 100;
    g_battPct = pct;
    g_battMv = (int)g_power.getBattVoltage();
}

}  // namespace

namespace hw {

void begin() {
    pinMode(PIN_MOTOR, OUTPUT);
    digitalWrite(PIN_MOTOR, LOW);
    g_bus = Wire.begin(PIN_I2C_SDA, PIN_I2C_SCL, 400000);
    if (!g_bus) {
        Serial.println("[HW] I2C bus did not start; screen and radio only");
        return;
    }
    Wire.end();
    delay(10);
    Wire.begin(PIN_I2C_SDA, PIN_I2C_SCL, 400000);

    pinMode(PIN_BOOT, INPUT_PULLUP);
    pinMode(PIN_PWR, INPUT_PULLDOWN);
    // Latch short PWR pulses so an edge is never missed between key polls.
    attachInterrupt(digitalPinToInterrupt(PIN_PWR), pwrKeyIsr, RISING);

    // Touch reset is a real GPIO on this board (GPIO9).
    pinMode(PIN_TOUCH_RST, OUTPUT);
    digitalWrite(PIN_TOUCH_RST, LOW);
    delay(10);
    digitalWrite(PIN_TOUCH_RST, HIGH);
    delay(120);

    // FT3168 / FT6146 at 0x38. Newer boards can ship a CST820B at 0x15;
    // it is probed only to report touch presence, the FT register map is used.
    g_touch = probe(I2C_TOUCH);
    if (g_touch) {
        writeReg(I2C_TOUCH, 0x00, 0x00);
    }

    // AXP2101 PMU: battery detection and ADC channels.
    g_pmu = g_power.begin(Wire, AXP2101_SLAVE_ADDRESS, PIN_I2C_SDA, PIN_I2C_SCL);
    if (g_pmu) {
        g_power.disableIRQ(XPOWERS_AXP2101_ALL_IRQ);
        g_power.clearIrqStatus();
        g_power.enableBattDetection();
        g_power.enableBattVoltageMeasure();
        g_power.enableVbusVoltageMeasure();
        g_power.enableSystemVoltageMeasure();
        g_power.setChargeTargetVoltage(3);
        // Unused PMU ADC inputs off: TS pin and die temperature.
        g_power.disableTSPinMeasure();
        g_power.disableTemperatureMeasure();
        // Motor rail stays off until vibrate(true); it cuts sleep power.
        g_power.setALDO3Voltage(3300);
        g_power.disableALDO3();
    }
    refreshBattery();

    // QMI8658 6-axis IMU (accelerometer for tilt control). Probe both I2C
    // address straps, check WHO_AM_I 0x05, then enable accel-only at 4 g.
    static const uint8_t kImuAddrs[2] = {0x6B, 0x6A};
    for (uint8_t a : kImuAddrs) {
        uint8_t id = 0;
        if (probe(a) && readRegs(a, 0x00, &id, 1) && id == 0x05) {
            g_imuAddr = a;
            break;
        }
    }
    if (g_imuAddr != 0) {
        writeReg(g_imuAddr, 0x60, 0xB0);  // soft reset
        delay(25);
        writeReg(g_imuAddr, 0x02, 0x40);  // CTRL1: auto-increment, little-endian
        writeReg(g_imuAddr, 0x03, 0x15);  // CTRL2: ±4 g, 250 Hz
        writeReg(g_imuAddr, 0x04, 0x00);  // CTRL3: gyro off
        writeReg(g_imuAddr, 0x08, 0x01);  // CTRL7: accelerometer on
        delay(15);
    }

    Serial.printf("[HW] touch=%s pmu=%s imu=%s boot=%s pwr=%s\n", g_touch ? "ok" : "absent",
                  g_pmu ? "ok" : "absent",
                  g_imuAddr == 0x6B ? "ok@6B" : (g_imuAddr == 0x6A ? "ok@6A" : "absent"),
                  "GPIO0", "GPIO10");
}

bool bootPressed() { return digitalRead(PIN_BOOT) == LOW; }

bool pwrPressed() { return digitalRead(PIN_PWR) == HIGH; }

bool imuReady() { return g_imuAddr != 0; }

bool imuAccel(int16_t& ax, int16_t& ay, int16_t& az) {
    if (g_imuAddr == 0) return false;
    uint8_t b[6];
    if (!readRegs(g_imuAddr, 0x35, b, sizeof b)) return false;
    ax = (int16_t)((uint16_t)b[0] | ((uint16_t)b[1] << 8));
    ay = (int16_t)((uint16_t)b[2] | ((uint16_t)b[3] << 8));
    az = (int16_t)((uint16_t)b[4] | ((uint16_t)b[5] << 8));
    return true;
}

Buttons buttons() {
    Buttons b;
    // The watch has BOOT (sleep/wake) and PWR only. PWR toggles SDR audio on
    // the SDR page and scan on the other pages. Touch covers other actions.
    b.sleep = bootPressed();
    const bool pwrLevel = digitalRead(PIN_PWR) == HIGH;
    if (g_pwrSeen) {
        g_pwrSeen = false;
        b.scan = true;
    } else {
        b.scan = pwrLevel;
    }
    b.held = b.sleep || b.scan;
    return b;
}

Touch touch() {
    touchRead();
    Touch t;
    if (g_tapped) {
        g_tapped = false;
        t = g_lastTouch;
        t.tapped = true;
        return t;
    }
    if (g_swiped) {
        g_swiped = false;
        t = g_swipeTouch;
        t.swiped = true;
    }
    return t;
}

bool touchHeld(int16_t& dx, int16_t& dy) {
    if (!g_touchDown || !g_touchActive) return false;
    dx = (int16_t)((int)g_lastX - (int)g_startX);
    dy = (int16_t)((int)g_lastY - (int)g_startY);
    return true;
}

bool touchReady() { return g_touch; }

bool vibrate(bool on) {
    bool ok = true;
    if (on) {
        if (g_pmu) {
            ok = g_power.setALDO3Voltage(3300) && g_power.enableALDO3();
            delay(2);
        }
        digitalWrite(PIN_MOTOR, HIGH);
    } else {
        digitalWrite(PIN_MOTOR, LOW);
        if (g_pmu) ok = g_power.disableALDO3();
    }
    return ok;
}

void setPortrait(bool portrait) { g_portrait = portrait; }

void touchPower(bool on) {
    g_touchPower = on;
    g_tapped = false;
    g_swiped = false;
    g_touchDown = false;
    g_touchActive = false;
    if (!g_touch) return;
    if (on) {
        // Hibernate only exits through the reset line; reset the FT3168 and
        // put it back in active scanning.
        pinMode(PIN_TOUCH_RST, OUTPUT);
        digitalWrite(PIN_TOUCH_RST, LOW);
        delay(10);
        digitalWrite(PIN_TOUCH_RST, HIGH);
        delay(150);
        writeReg(I2C_TOUCH, 0xA5, 0x00);
    } else {
        // 0xA5 = 3 puts the FT3168 in hibernate (touch off, lowest power).
        writeReg(I2C_TOUCH, 0xA5, 0x03);
    }
}

int batteryMilliVolts() {
    refreshBattery();
    return g_battMv;
}

int batteryPercent() {
    refreshBattery();
    return g_battPct;
}

bool keyboardPresent() { return false; }

void ledRgb(uint8_t r, uint8_t g, uint8_t b) {
    (void)r;
    (void)g;
    (void)b;
}

void led(uint8_t colour) { (void)colour; }

bool watchTime(int& hour, int& minute, int& second, int& day, int& month, int& year) {
    // PCF85063ATL at 0x51: 0x04 sec, 0x05 min, 0x06 hour, 0x07 day,
    // 0x08 weekday, 0x09 month, 0x0A year. All values are BCD.
    constexpr uint8_t I2C_RTC = 0x51;
    if (!g_bus) return false;
    uint8_t b[7] = {0};
    if (!readRegs(I2C_RTC, 0x04, b, sizeof b)) return false;
    if (b[0] & 0x80) return false;  // OS flag: RTC stopped, time is not valid
    const auto bcd = [](uint8_t v) -> int {
        const int hi = (v >> 4) & 0x0F;
        const int lo = v & 0x0F;
        if (hi > 9 || lo > 9) return -1;
        return hi * 10 + lo;
    };
    const int sec = bcd(b[0] & 0x7F);
    const int min = bcd(b[1] & 0x7F);
    const int hr = bcd(b[2] & 0x3F);
    const int dy = bcd(b[3] & 0x3F);
    const int mo = bcd(b[5] & 0x1F);
    const int yr = bcd(b[6]);
    if (sec < 0 || sec > 59 || min < 0 || min > 59 || hr < 0 || hr > 23) return false;
    if (dy < 1 || dy > 31 || mo < 1 || mo > 12 || yr < 0) return false;
    hour = hr;
    minute = min;
    second = sec;
    day = dy;
    month = mo;
    year = 2000 + yr;
    return true;
}

bool setWatchTime(int hour, int minute, int second, int day, int month, int year) {
    // PCF85063ATL at 0x51: 0x04..0x0A sec, min, hour, day, weekday, month, year.
    constexpr uint8_t I2C_RTC = 0x51;
    if (!g_bus) return false;
    if (hour < 0 || hour > 23 || minute < 0 || minute > 59 || second < 0 || second > 59)
        return false;
    if (day < 1 || day > 31 || month < 1 || month > 12) return false;
    int yr = year - 2000;
    if (yr < 0) yr = 0;
    if (yr > 99) yr = 99;
    const auto bcd = [](int v) -> uint8_t {
        return (uint8_t)(((v / 10) << 4) | (v % 10));
    };
    // Day of week: 0 Sunday .. 6 Saturday, from Sakamoto's method.
    static const int kMonthDays[] = {0, 3, 2, 5, 0, 3, 5, 1, 4, 6, 2, 4};
    int y = year;
    if (month < 3) y -= 1;
    const int wd = (y + y / 4 - y / 100 + y / 400 + kMonthDays[month - 1] + day) % 7;
    const uint8_t regs[7] = {
        bcd(second), bcd(minute), bcd(hour), bcd(day),
        (uint8_t)(wd < 0 ? wd + 7 : wd), bcd(month), bcd(yr),
    };
    for (int i = 0; i < 7; i++) {
        if (!writeReg(I2C_RTC, (uint8_t)(0x04 + i), regs[i])) return false;
    }
    return true;
}

}  // namespace hw
