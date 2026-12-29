// Passive buzzer on Expand: LoRa Pager 1W 1.0.
// The Attaky datasheet puts the buzzer on M-BTB43 = host F-BTB33 = GPIO40 and
// says to drive it with PWM. It is a passive 4 kHz part, so a tone is a square
// wave at the wanted frequency; the volume setting scales the duty cycle.
// The buzzer cannot play sampled audio, so SDR LISTEN reports no sound path.

#include "speaker.h"

#include <Arduino.h>

#include "board.h"

namespace {

constexpr int BUZZER_LEDC_RES = 8;      // 8-bit duty
constexpr uint32_t BUZZER_IDLE_HZ = 4000;

bool g_installed = false;
uint8_t g_volume = 70;

void startTone(uint32_t freqHz) {
    if (!g_installed) return;
    ledcWriteTone(PIN_BUZZER, freqHz);
    const uint32_t duty = (uint32_t)g_volume * 255UL / 200UL;  // 50 % at full volume
    ledcWrite(PIN_BUZZER, duty > 255UL ? 255UL : duty);
}

void stopTone() {
    if (!g_installed) return;
    ledcWrite(PIN_BUZZER, 0);
}

void writeTone(uint32_t freqHz, uint32_t ms) {
    if (!g_installed || g_volume == 0 || freqHz == 0 || ms == 0) return;
    startTone(freqHz);
    delay(ms);
    stopTone();
}

}  // namespace

namespace speaker {

bool init() {
    if (g_installed) return true;
    g_installed = ledcAttach(PIN_BUZZER, BUZZER_IDLE_HZ, BUZZER_LEDC_RES);
    if (!g_installed) {
        Serial.printf("[AUDIO] buzzer PWM on GPIO%d failed\n", PIN_BUZZER);
        return false;
    }
    ledcWrite(PIN_BUZZER, 0);
    Serial.printf("[AUDIO] buzzer PWM up on GPIO%d, volume %u%%\n", PIN_BUZZER,
                  (unsigned)g_volume);
    return true;
}

void powerDown() {
    if (g_installed) {
        ledcWrite(PIN_BUZZER, 0);
    }
}

bool ready() { return g_installed; }

bool streamsAudio() { return false; }

void setVolume(uint8_t percent) {
    if (percent > 100) percent = 100;
    g_volume = percent;
}

uint8_t volume() { return g_volume; }

void silence() { stopTone(); }

bool writeFrames(const int16_t* pcm, size_t frames) {
    (void)pcm;
    (void)frames;
    return false;
}

void beepStart() {
    if (!init()) return;
    writeTone(1000, 80);
}

void beepAlert() {
    if (!init()) return;
    writeTone(2100, 80);
    writeTone(2800, 80);
}

}  // namespace speaker
