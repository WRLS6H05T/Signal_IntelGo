// Shared NS4168 speaker audio for SDR listen and alert tones.
// Media I/O datasheet: NS4168 BCLK=IO17, LRCLK/WS=IO21, SDATA=IO18.

#pragma once

#include <stddef.h>
#include <stdint.h>

namespace speaker {

/** Installs the legacy I2S TX driver once. Returns false if it fails. */
bool init();

/** Stops the I2S clocks, frees the codec and turns the amplifier off. */
void powerDown();

/** True when the I2S driver is installed. */
bool ready();

/** Sets the output volume in percent (0..100). 0 keeps all output silent. */
void setVolume(uint8_t percent);
uint8_t volume();

/** Writes silence to the I2S DMA buffers without removing the driver. */
void silence();

/** Writes interleaved stereo 16-bit PCM frames. */
bool writeFrames(const int16_t* pcm, size_t frames);

/** Short speaker confirmation tone when SDR LISTEN starts. */
void beepStart();

/** Two-tone alert beep for an alert hit. */
void beepAlert();

}  // namespace speaker
