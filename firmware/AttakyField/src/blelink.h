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

/** Creates the GATT server and starts advertising. Call once, after radio::begin. */
void begin();

/**
 * Sends one fresh dump when a phone is subscribed and a sweep has finished
 * since the last one. Cheap when nobody is listening.
 */
void tick();

bool subscribed();
uint32_t dumpsSent();

}  // namespace blelink
