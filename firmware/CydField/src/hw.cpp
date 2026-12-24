#include "hw.h"

#include <Arduino.h>
#include <TFT_Touch.h>

#include "board.h"

namespace {

TFT_Touch g_touch(PIN_TOUCH_CS, PIN_TOUCH_CLK, PIN_TOUCH_DIN, PIN_TOUCH_DOUT);
bool g_touchReady = false;
bool g_down = false;
bool g_tapped = false;
uint16_t g_x = 0;
uint16_t g_y = 0;

bool g_ledPwm = false;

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

Touch touch() {
    Touch t;
    if (!g_touchReady) return t;
    const bool down = g_touch.Pressed();
    if (down && !g_down) {
        g_x = g_touch.X();
        g_y = g_touch.Y();
        g_tapped = true;
    }
    g_down = down;
    if (g_tapped) {
        g_tapped = false;
        t.tapped = true;
        t.x = g_x;
        t.y = g_y;
    }
    return t;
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
    if (!g_touchReady) return;
    g_touch.setRotation(portrait ? 0 : 1);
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

}  // namespace hw
