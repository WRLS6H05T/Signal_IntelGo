// Audio stub for the Mesh Deck Junior.
// Expand: LoRa / GPS 1.0 has no buzzer and no speaker amplifier, so the board
// makes no sound. The API stays the same so the UI and SDR code compile.

#pragma once

#include <stddef.h>
#include <stdint.h>

namespace speaker {

/** Always false: there is no buzzer to set up. */
bool init();

/** No-op: the board has no audio output. */
void powerDown();

/** Always false: there is no buzzer. */
bool ready();

/** Always false: no speaker amplifier, so PCM audio cannot stream. */
bool streamsAudio();

/** Sets the output volume in percent (0..100). Kept for the shared settings. */
void setVolume(uint8_t percent);
uint8_t volume();

/** No-op. */
void silence();

/** Always false: no audio path. */
bool writeFrames(const int16_t* pcm, size_t frames);

/** No-op. */
void beepStart();

/** No-op. */
void beepAlert();

}  // namespace speaker
