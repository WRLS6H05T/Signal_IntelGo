// ESP-SDR burst responder for the SignalSensor console (ESP32-C3 and ESP32-C5).
//
// The phone app probes the USB Serial/JTAG console with SYNC/INFO, then streams
// live captures with FREQ + CAP16. While a session is open the responder owns the
// radio, pauses normal scans, and returns to the sensor console after RELEASE or
// 3.5 s without a command.
//
// Hardware capture follows ESP-SDR (github.com/ESPARGOS/esp-sdr,
// GPL-3.0-or-later): C3 uses the MAC dump engine, C5 the vendor adctrig path.
#pragma once

#include <stdbool.h>

#ifdef __cplusplus
extern "C" {
#endif

/** True when the console line is an ESP-SDR protocol command. */
bool sdrIsCommand(const char* line);

/** Answers the first SDR line and runs the session until RELEASE or idle timeout. */
void sdrServeLine(const char* line);

/** One-time radio setup after Wi-Fi is started. */
void sdrInit(void);

#ifdef __cplusplus
}
#endif
