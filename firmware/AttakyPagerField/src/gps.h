// GNSS receiver on Expand: LoRa Pager 1W 1.0 (ATGM336H-5N31, GPS + BeiDou).
//
// The module streams NMEA-0183 (GPRMC / GPGGA / GNRMC, and the BeiDou
// equivalents) over UART at 9600 bps. The module's TXD lands on host RX
// GPIO17 and its RXD on host TX GPIO18, so the host listens on UART1 and
// never has to talk to it. Parsing is non-blocking and uses no heap.

#pragma once

#include <Print.h>
#include <stddef.h>
#include <stdint.h>

namespace gps {

/** Starts UART1 on the GNSS pins. Call after hw::begin(). */
void begin();

/** Reads whatever arrived on the GNSS UART and updates the fix. Call often. */
void poll();

/** True while the module reports a fix and its sentences are not stale. */
bool fix();

/** Satellites used in the fix (0 when there is none). */
int sats();

/** Horizontal dilution of precision, 0 when unknown. */
float hdop();

/** Position in decimal degrees and altitude in metres (valid when fix()). */
double lat();
double lon();
float altMeters();

/** The app's fix shape: summary line plus Lat/Lon/Alt on a fix. */
void printFix(Print& out);

/** Short label for the status page, e.g. "3D fix 9 sat" or "no fix". */
void summary(char* out, size_t cap);

}  // namespace gps
