// BLE PHANTOM - BLE HID keyboard that runs DuckyScript after a host pairs.
//
// The BadBLE feature, HID keyboard behavior, VID/PID and script handling are
// adapted from Ghost ESP:
//   https://github.com/GhostESP-Revival/GhostESP
//   main/managers/badble_manager.c, include/managers/badble_manager.h
// Credit belongs to Ghost ESP. This is a smaller Arduino BLE port for the
// Attaky Mesh Deck Pager 1W 6X. For authorized testing only.

#pragma once

#include <stdint.h>

namespace blephantom {

/** Advertise as BLE HID keyboard "BLE PHANTOM" and wait for a host. */
bool start();
/** Stop advertising, disconnect the host and release the HID session.
 *  Keeps the HID server for the next start until BLE itself is deinitialized. */
void stop();
/** True while advertising, connected or running a script. */
bool isRunning();
/** True when a host is connected over BLE. */
bool isConnected();
/** True while the DuckyScript is sending keystrokes. */
bool scriptRunning();
/** Starts (or restarts) the loaded script on the connected host. */
bool runScript();

/** Short state name: "OFF", "ADV", "CONNECTED", "RUNNING", "DONE". */
const char* stateLabel();
/** Script source label: "built-in" or the SD file name. */
const char* scriptLabel();
/** Keys sent by the current or last script run. */
uint32_t keysSent();

/** Advances the script and connection state. Call from the main loop. */
void poll();

/** Clears pointers after BLEDevice::deinit() deleted the BLE server. */
void onBleDeinit();

}  // namespace blephantom
