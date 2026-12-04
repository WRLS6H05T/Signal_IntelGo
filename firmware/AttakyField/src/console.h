// The USB console the app reads.
//
// The app identifies this board from its banner, then polls the same verbs it
// sends a bare C3/C5 sensor: status, gps, scanap, blescan. The reply is the
// same line transcript, so nothing about the phone has to change to use this
// tool instead of a dongle.

#pragma once

#include <stdint.h>

namespace console {

void begin();

/**
 * Reads whatever has arrived and runs every complete verb. Returns true if a
 * verb was handled, so the caller can mark the screen dirty.
 */
bool poll();

/** Prints the boot banner: the string that makes the app call this a sensor. */
void banner();

/** How many verbs the host has sent, and which one was last. */
uint32_t polls();
const char* lastVerb();
/** True once a host has ever polled this board. */
bool hostSeen();

}  // namespace console
