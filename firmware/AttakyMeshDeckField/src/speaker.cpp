// No audio output on the Mesh Deck Junior: Expand: LoRa / GPS 1.0 has no
// buzzer or speaker amplifier, and the Core has no speaker. Every call stays
// safe; the SDR LISTEN action reports no sound path.

#include "speaker.h"

#include <Arduino.h>

namespace {
uint8_t g_volume = 70;
}

namespace speaker {

bool init() { return false; }

void powerDown() {}

bool ready() { return false; }

bool streamsAudio() { return false; }

void setVolume(uint8_t percent) {
    if (percent > 100) percent = 100;
    g_volume = percent;
}

uint8_t volume() { return g_volume; }

void silence() {}

bool writeFrames(const int16_t* pcm, size_t frames) {
    (void)pcm;
    (void)frames;
    return false;
}

void beepStart() {}

void beepAlert() {}

}  // namespace speaker
