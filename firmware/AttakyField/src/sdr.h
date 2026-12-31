// ESP-SDR burst protocol on the Attaky Core (ESP32-S3) USB-UART bridge.
//
// The Android app opens the CH340X at 2 Mbaud, sends SYNC/INFO and then
// CAP16 bursts. The normal sensor console runs at 115200, so the console RX
// edge detector switches UART0 to 2 Mbaud as soon as it sees the high-speed
// SYNC preamble. The SDR responder owns the radio only for that session and
// returns to 115200 after RELEASE or silence.

#pragma once

#include <stdint.h>

namespace sdr {

/** Arms the UART0 RX edge detector. Call once after console::begin(). */
void begin();

/** True when the 2 Mbaud preamble was seen and the SDR session is waiting. */
bool requested();

/** True while the SDR responder owns UART0 and the radio. */
bool active();

/**
 * Runs ESP-SDR burst commands until RELEASE or ~3.5 s of silence. Restores
 * UART0 to the console baud before returning. The caller must stop all radio
 * users and call radio::suspendForSdr() first, then radio::begin() after.
 */
void run();

/**
 * Releases the local waterfall monitor's raw radio (WiFi parked, dump engine
 * off). Idempotent. The main UI then calls radio::begin() to restore sensors.
 */
void stopMonitor();

/**
 * Captures one 16 MS/s burst at [mhz] and fills [nBins] spectrum magnitudes
 * (0..120, low to high frequency across the 16 MHz span).
 */
bool captureSpectrum(uint32_t mhz, int8_t* out, int nBins);

// Decoder capture: up to DECODER_BURSTS back-to-back 16 MS/s bursts, boxcar
// decimated by DECODER_DECIM to 250 kS/s standard I/Q.
constexpr uint32_t DECODER_RATE = 250000u;
constexpr uint32_t DECODER_DECIM = 64u;
constexpr int DECODER_BURST_SAMPLES = 255;  // (16380 / 64)
constexpr int DECODER_BURSTS = 8;
constexpr int DECODER_MAX_SAMPLES = DECODER_BURST_SAMPLES * DECODER_BURSTS;

/**
 * Captures up to DECODER_BURSTS bursts at [mhz], boxcar decimates them to
 * 250 kS/s and fills outI/outQ (per-burst DC removed, raw Q negated to
 * standard I/Q). Returns false when no burst could be captured.
 */
bool captureDecoder(uint32_t mhz, float* outI, float* outQ, int maxSamples, int& outCount);

/** Turns the NS4168 speaker NFM/AM output on or off. Returns false if I2S fails. */
bool audioEnable(bool on);

/** Selects the audio demodulator: 0 = AM/OOK envelope, 1 = FM/FSK NFM. */
void audioSetMode(uint8_t mode);

/**
 * Captures and demodulates one burst as NFM, then queues the PCM to the
 * NS4168 speaker amp at the shared sound setting volume. Call while listening.
 */
void audioService(uint32_t mhz);

}  // namespace sdr
