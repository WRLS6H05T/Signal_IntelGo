// ESP-SDR burst protocol for the ESP32-S3 watch (native USB CDC).
//
// The Android app opens the USB serial port, sends SYNC/INFO and then CAP16
// bursts. The console passes the SYNC line to hostSync(), which arms the
// responder; main calls run() and the responder owns the radio for that
// session and returns after RELEASE or silence.

#pragma once

#include <stdint.h>

namespace sdr {

/** Band labels for the ESP-SDR page and USB output. */
struct BandInfo {
    const char* name;       // full band label
    const char* shortName;  // compact label for the status line
    const char* uses;       // signals and uses in this band
};
BandInfo bandInfo(uint32_t mhz);

/** Arms the responder. Call once after console::begin(). */
void begin();

/** Consumes a "SYNC <nonce>" line from the console and arms the session. */
void hostSync(const char* line);

/** True when a SYNC line was seen and the SDR session is waiting. */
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

// Decoder capture: back-to-back 16 MS/s bursts, filtered and decimated by
// [decim] (128/64 = 250 kS/s, 4 = 4 MS/s) into standard I/Q.
constexpr int DECODER_MAX_SAMPLES = 4080;  // ~1 ms at 4 MS/s

/**
 * Captures up to [maxBursts] bursts at [mhz], boxcar decimates them by
 * [decim] and fills outI/outQ (per-burst DC removed, raw Q negated to
 * standard I/Q). Each burst gives up to 16320/[decim] samples, capped by
 * maxSamples. Returns false when no burst could be captured.
 */
bool captureDecoder(uint32_t mhz, int16_t* outI, int16_t* outQ, int maxSamples, int& outCount,
                    uint32_t decim, int maxBursts);

/** Turns the ES8311 speaker NFM/AM output on or off. Returns false if I2S fails. */
bool audioEnable(bool on);

/** Selects the audio demodulator: 0 = AM/OOK envelope, 1 = FM/FSK NFM. */
void audioSetMode(uint8_t mode);

/**
 * Captures and demodulates one burst as NFM/AM, then queues the PCM to the
 * ES8311 speaker codec at the shared sound setting volume. Call while listening.
 */
void audioService(uint32_t mhz);

}  // namespace sdr
