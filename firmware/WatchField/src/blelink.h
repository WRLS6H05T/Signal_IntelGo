// The Watch HUD link: the phone finds the Watch over BLE and writes the live
// Wi-Fi, BLE and cellular counters to one writable characteristic. The Watch
// only displays them; it does not stream its own console over BLE.

#pragma once

#include <stdint.h>

namespace blelink {

/** HUD service and write characteristic the phone scans for. */
constexpr const char* SERVICE_UUID = "7a1f5e30-3c6b-4a2e-9f1d-5b8c2d4e6f70";
constexpr const char* DATA_UUID = "7a1f5e31-3c6b-4a2e-9f1d-5b8c2d4e6f70";

/**
 * Creates the GATT server and starts advertising. Safe to call after every
 * radio::begin(): an existing server is kept, and advertising is restored
 * when no spam or HID feature is using the advertiser.
 */
void begin();

/** Loads the saved BLE link switch (default on). Call before radio::begin(). */
void loadSetting();

/** True when the HUD link is allowed to advertise. */
bool enabled();

/** Turns the HUD link on or off, saves the choice and starts or stops advertising. */
void setEnabled(bool on);

/**
 * Clears the saved server/characteristic pointers before BLEDevice::deinit.
 * Call this just before deinit so begin() rebuilds the service afterwards.
 */
void onBleDeinit();

/** Restores the advertisement after BLE spam or a HID session releases it. */
void tick();

/** True while the phone is connected for HUD updates. */
bool connected();

/** Latest counters written by the phone; zero until the first update. */
int hudWifi();
int hudBle();
int hudCell();

/** Kept for callers that ask whether the link is live. */
bool subscribed();

}  // namespace blelink
