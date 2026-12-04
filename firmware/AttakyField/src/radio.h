// The signal table and the two sweeps that fill it.
//
// Wi-Fi and BLE share one table because the screen and the console both show
// one street, not two lists. Entries are keyed by type plus address, merged
// across sweeps so a device gets stronger and older instead of duplicated.

#pragma once

#include <stdint.h>

#include "board.h"

enum SignalType : uint8_t { SIG_WIFI = 0, SIG_BLE = 1 };

struct FieldSignal {
    uint8_t type = SIG_WIFI;
    uint8_t mac[6] = {0};
    int8_t rssi = -127;
    int8_t peak = -127;
    uint8_t channel = 0;   // Wi-Fi only
    uint8_t auth = 0;      // Wi-Fi only
    uint8_t addrType = 0;  // BLE: 0 public, 1 random
    uint16_t company = 0;  // BLE SIG company identifier, 0 = none
    char name[33] = {0};
    char vendor[14] = {0};
    char kind[10] = {0};
    uint32_t seen = 0;     // sweeps this address was heard in
    uint32_t lastMs = 0;
    uint32_t sweepStamp = 0;
};

namespace radio {

void begin();

/** A blocking Wi-Fi sweep. Returns the number of networks in the table. */
int wifiSweep();
/** A blocking BLE sweep of [ms]. Returns the number of advertisers in the table. */
int bleSweep(uint32_t ms);

int wifiCount();
int bleCount();

/**
 * Orders the table for one view: 0 all, 1 Wi-Fi, 2 BLE. Strongest first, so
 * the top of the list is what is closest, not what was heard first.
 */
void sortFor(int filter);
int orderCount();
const FieldSignal* at(int index);  // index into the sorted order

/** Human strings for the screen and the console. */
const char* authLabel(uint8_t auth);
const char* bandLabel(uint8_t channel);

/** Increments on every sweep; the BLE link publishes when this changes. */
uint32_t sweepSerial();

/** Turns 6 address bytes into AA:BB:CC:DD:EE:FF. */
void formatMac(const uint8_t mac[6], char out[18]);

}  // namespace radio
