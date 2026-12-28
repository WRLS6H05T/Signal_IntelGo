// The wireless carrier: a BLE service the app pairs with instead of a cable.
//
// It is the same transcript as the console, over a different wire: the phone
// subscribes to one notify characteristic and receives `AP ...` and `BLE ...`
// lines in chunks, exactly as a serial poll would have printed them. The
// parser is shared, so neither side needs a second format.

#pragma once

#include <stdint.h>

namespace blelink {

/** Service and characteristic the app scans for. */
constexpr const char* SERVICE_UUID = "7a1f5e20-3c6b-4a2e-9f1d-5b8c2d4e6f70";
constexpr const char* DATA_UUID = "7a1f5e21-3c6b-4a2e-9f1d-5b8c2d4e6f70";

/**
 * Creates the GATT server and starts advertising. Safe to call after every
 * radio::begin(): an existing server is kept, and advertising is restored
 * when no spam or HID feature is using the advertiser.
 */
void begin();

/** Loads the saved BLE link switch (default on). Call before radio::begin(). */
void loadSetting();

/** True when the BLE console link is allowed to advertise. */
bool enabled();

/** Turns the BLE console link on or off, saves the choice and starts or stops advertising. */
void setEnabled(bool on);

/**
 * Clears the saved server/characteristic pointers before BLEDevice::deinit.
 * Call this just before deinit so begin() rebuilds the service afterwards.
 */
void onBleDeinit();

/**
 * Sends one fresh dump when a phone is subscribed and a sweep has finished
 * since the last one. Cheap when nobody is listening. Also restores the
 * advertisement after BLE spam or a HID session releases the advertiser.
 */
void tick();

bool subscribed();

}  // namespace blelink
