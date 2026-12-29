// Passive buzzer audio for alert tones and SDR listen feedback.
// Expand LoRa Pager 1W datasheet: buzzer on GPIO40 (M-BTB43), 4 kHz passive,
// driven with PWM. A buzzer makes tones only; it cannot stream NFM audio.

#pragma once

#include <stddef.h>
#include <stdint.h>

namespace speaker {

/** Sets up the buzzer PWM once. Returns false if it fails. */
bool init();

/** Drives the buzzer silent and releases the tone. */
void powerDown();

/** True when the buzzer PWM is set up. */
bool ready();

/** True when the board can stream PCM audio (speaker amplifier). The buzzer cannot. */
bool streamsAudio();

/** Sets the output volume in percent (0..100). 0 keeps all output silent. */
void setVolume(uint8_t percent);
uint8_t volume();

/** Writes silence to the output without removing the driver. */
void silence();

/** Streams interleaved stereo 16-bit PCM frames. Always false on the buzzer. */
bool writeFrames(const int16_t* pcm, size_t frames);

/** Short confirmation tone when SDR LISTEN starts. */
void beepStart();

/** Two-tone alert beep for an alert hit. */
void beepAlert();

}  // namespace speaker
