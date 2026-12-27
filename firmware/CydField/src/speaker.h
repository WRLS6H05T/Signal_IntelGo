// The CYD has no speaker. These stubs keep the shared UI and main loop building.

#pragma once

#include <stddef.h>
#include <stdint.h>

namespace speaker {

bool init();
void powerDown();
bool ready();
void setVolume(uint8_t percent);
uint8_t volume();
void silence();
bool writeFrames(const int16_t* pcm, size_t frames);
void beepStart();
void beepAlert();

}  // namespace speaker
