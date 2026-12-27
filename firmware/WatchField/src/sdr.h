// ESP-SDR burst protocol for the ESP32-S3 watch (native USB CDC).
//
// The Android app opens the USB serial port, sends SYNC/INFO and then CAP16
// bursts. The console passes the SYNC line to hostSync(), which arms the
// responder; main calls run() and the responder owns the radio for that
// session and returns after RELEASE or silence.

#pragma once

#include <stdint.h>

namespace sdr {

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

/** Turns the NS4168 speaker NFM output on or off. Returns false if I2S fails. */
bool audioEnable(bool on);

/**
 * Captures and demodulates one burst as NFM, then queues the PCM to the
 * NS4168 speaker amp at the shared sound setting volume. Call while listening.
 */
void audioService(uint32_t mhz);

}  // namespace sdr
