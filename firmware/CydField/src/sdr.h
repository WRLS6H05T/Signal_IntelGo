// ESP-SDR burst protocol on the classic ESP32 CYD UART0 bridge.
//
// The host opens the CH340 at 2 Mbaud, sends SYNC/INFO and then CAP16 bursts.
// The normal sensor console runs at 115200, so the UART0 RX edge detector
// switches to 2 Mbaud as soon as it sees the high-speed SYNC preamble. The
// SDR responder owns the radio only for that session and returns to 115200
// after RELEASE or silence.

#pragma once

#include <stdint.h>

namespace sdr {

/** Arms the UART0 RX edge detector. Call once after console::begin(). */
void begin();

/** Fallback for a SYNC line already read by the console. */
void hostSync(const char* line);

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

/** Audio is not available on the CYD (no speaker). Returns false. */
bool audioEnable(bool on);

/**
 * Captures and demodulates one burst as NFM, then queues the PCM to the
 * NS4168 speaker amp at the shared sound setting volume. Call while listening.
 */
void audioService(uint32_t mhz);

}  // namespace sdr
