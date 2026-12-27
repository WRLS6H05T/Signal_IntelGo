// The USB console the app reads, and the text builders the BLE link reuses.
//
// The app identifies this board from its banner, then polls the same verbs it
// sends a bare C3/C5 sensor: status, gps, scanap, blescan. The reply is the
// same line transcript, and the wireless link sends exactly those lines - one
// format, two carriers - so the phone parses both with one parser.

#pragma once

#include <Print.h>
#include <stdint.h>

namespace console {

void begin();

/** Drops any partial input line, e.g. after an ESP-SDR session. */
void resetInput();

/**
 * Reads whatever has arrived and runs every complete verb. Returns true if a
 * verb was handled, so the caller can mark the screen dirty.
 */
bool poll();

/** Prints the boot banner: the string that makes the app call this a sensor. */
void banner();

/** The three blocks, written to [out]: status, the AP listing, the BLE listing. */
void statusTo(Print& out);
void listWifiTo(Print& out);
void listBleTo(Print& out);
void listClientsTo(Print& out);
void listSurveyTo(Print& out);
void listProbesTo(Print& out);
void listChannelsTo(Print& out);
void listAlertsTo(Print& out);

/** Everything in one transcript, terminated by `END` for a chunked carrier. */
void dumpTo(Print& out);

/** Which verb the host sent last, for the status page. */
const char* lastVerb();
/** True once a host has ever polled this board. */
bool hostSeen();

}  // namespace console
