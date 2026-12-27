#include "hw.h"

#include <Arduino.h>
#include <TFT_Touch.h>

#include "board.h"

namespace {

TFT_Touch g_touch(PIN_TOUCH_CS, PIN_TOUCH_CLK, PIN_TOUCH_DIN, PIN_TOUCH_DOUT);
bool g_touchReady = false;
bool g_portrait = false;
bool g_flip = false;

bool g_down = false;
bool g_tapped = false;
bool g_swiped = false;
uint16_t g_startX = 0;
uint16_t g_startY = 0;
uint16_t g_lastX = 0;
uint16_t g_lastY = 0;
uint16_t g_tapX = 0;
uint16_t g_tapY = 0;
uint16_t g_swipeStartX = 0;
uint16_t g_swipeStartY = 0;
int16_t g_swipeDx = 0;
int16_t g_swipeDy = 0;

bool g_ledPwm = false;
bool g_blPwm = false;

// Software clock: seconds since midnight plus a millis() anchor. The CYD has
// no RTC, so the clock restarts from the saved time after a power cycle.
void applyTouchRotation() {
    if (!g_touchReady) return;
    uint8_t rot = 1;
    if (g_portrait) rot = g_flip ? 2 : 0;
    else rot = g_flip ? 3 : 1;
    g_touch.setRotation(rot);
}

void rgb(uint8_t r, uint8_t g, uint8_t b) {
    // The CYD RGB LED is common-anode: a low duty turns a channel on.
    if (g_ledPwm) {
        ledcWrite(PIN_RGB_R, (uint32_t)(255 - r));
        ledcWrite(PIN_RGB_G, (uint32_t)(255 - g));
        ledcWrite(PIN_RGB_B, (uint32_t)(255 - b));
        return;
    }
    digitalWrite(PIN_RGB_R, r ? LOW : HIGH);
    digitalWrite(PIN_RGB_G, g ? LOW : HIGH);
    digitalWrite(PIN_RGB_B, b ? LOW : HIGH);
}

}  // namespace

namespace hw {

void begin() {
    pinMode(PIN_BOOT, INPUT_PULLUP);
    pinMode(PIN_BAT_ADC, INPUT);
    pinMode(PIN_TFT_BL, OUTPUT);
    digitalWrite(PIN_TFT_BL, HIGH);

    pinMode(PIN_RGB_R, OUTPUT);
    pinMode(PIN_RGB_G, OUTPUT);
    pinMode(PIN_RGB_B, OUTPUT);
    digitalWrite(PIN_RGB_R, HIGH);
    digitalWrite(PIN_RGB_G, HIGH);
    digitalWrite(PIN_RGB_B, HIGH);
    g_ledPwm = ledcAttach(PIN_RGB_R, 5000, 8) && ledcAttach(PIN_RGB_G, 5000, 8) &&
               ledcAttach(PIN_RGB_B, 5000, 8);
    rgb(0, 0, 0);

    g_touch.setCal(TOUCH_X_MIN, TOUCH_X_MAX, TOUCH_Y_MIN, TOUCH_Y_MAX, 320, 240, true);
    g_touch.setRotation(1);
    g_touchReady = true;

}

bool bootPressed() { return digitalRead(PIN_BOOT) == LOW; }

Buttons buttons() {
    Buttons b;
    // The CYD has only BOOT. It toggles the scan like the old CYD firmware.
    b.scan = bootPressed();
    b.held = b.scan;
    return b;
}

Touch touch() {
    if (g_touchReady) {
        const bool down = g_touch.Pressed();
        if (down) {
            const uint16_t x = g_touch.X();
            const uint16_t y = g_touch.Y();
            if (!g_down) {
                g_startX = x;
                g_startY = y;
                g_lastX = x;
                g_lastY = y;
                g_down = true;
            } else {
                g_lastX = x;
                g_lastY = y;
            }
        } else if (g_down) {
            g_down = false;
            const int dx = (int)g_lastX - (int)g_startX;
            const int dy = (int)g_lastY - (int)g_startY;
            const int adx = dx < 0 ? -dx : dx;
            const int ady = dy < 0 ? -dy : dy;
            if (adx >= 24 || ady >= 24) {
                g_swiped = true;
                g_swipeStartX = g_startX;
                g_swipeStartY = g_startY;
                g_swipeDx = (int16_t)dx;
                g_swipeDy = (int16_t)dy;
            } else {
                g_tapped = true;
                g_tapX = g_startX;
                g_tapY = g_startY;
            }
        }
    }
    Touch t;
    if (g_tapped) {
        g_tapped = false;
        t.tapped = true;
        t.x = g_tapX;
        t.y = g_tapY;
        return t;
    }
    if (g_swiped) {
        g_swiped = false;
        t.swiped = true;
        t.x = g_lastX;
        t.y = g_lastY;
        t.startX = g_swipeStartX;
        t.startY = g_swipeStartY;
        t.dx = g_swipeDx;
        t.dy = g_swipeDy;
    }
    return t;
}

bool touchHeld(int16_t& dx, int16_t& dy) {
    if (!g_down || !g_touchReady) return false;
    dx = (int16_t)((int)g_lastX - (int)g_startX);
    dy = (int16_t)((int)g_lastY - (int)g_startY);
    return true;
}

bool touchReady() { return g_touchReady; }

int batteryMilliVolts() {
    uint32_t sum = 0;
    for (int i = 0; i < 8; i++) sum += (uint32_t)analogReadMilliVolts(PIN_BAT_ADC);
    // The board divider scales the battery by 0.5 before the ADC pin.
    return (int)((sum / 8UL) * 2UL);
}

int batteryPercent() {
    const int mv = batteryMilliVolts();
    if (mv < BAT_PRESENT_MV) return -1;
    int pct = (mv - BAT_EMPTY_MV) * 100 / (BAT_FULL_MV - BAT_EMPTY_MV);
    if (pct < 0) pct = 0;
    if (pct > 100) pct = 100;
    return pct;
}

void setPortrait(bool portrait) {
    g_portrait = portrait;
    applyTouchRotation();
}

void setFlip(bool flip) {
    g_flip = flip;
    applyTouchRotation();
}

void touchPower(bool on) { (void)on; }

bool vibrate(bool on) {
    (void)on;
    return false;
}

void panelBacklight(uint8_t pct) {
    if (pct > 100) pct = 100;
    if (!g_blPwm) {
        g_blPwm = ledcAttach(PIN_TFT_BL, 5000, 8);
    }
    if (g_blPwm) {
        ledcWrite(PIN_TFT_BL, (uint32_t)pct * 255UL / 100UL);
    } else {
        digitalWrite(PIN_TFT_BL, pct > 0 ? HIGH : LOW);
    }
}

void ledRgb(uint8_t r, uint8_t g, uint8_t b) { rgb(r, g, b); }

void led(uint8_t colour) {
    switch (colour) {
        case 1: rgb(0, 255, 0); break;    // green
        case 2: rgb(255, 165, 0); break;  // amber
        case 3: rgb(255, 0, 0); break;    // red
        case 4: rgb(0, 0, 255); break;    // blue
        default: rgb(0, 0, 0); break;
    }
}

bool keyboardPresent() { return false; }

}  // namespace hw
