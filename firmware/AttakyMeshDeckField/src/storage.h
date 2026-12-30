// CSV export stub for the Mesh Deck Junior. Expand LoRa / GPS 1.0 has no
// microSD slot, so every call reports the missing card.

#pragma once

#include <stddef.h>

namespace storage {

/** Probes the card once at boot, then releases it to free heap for the radio. */
void begin();

/** True when a card was found at boot. */
bool sdReady();

/** Short status text for the card, for example "mounted 7.4G" or "not found". */
const char* sdLabel();

/** Mounts the card for one operation, pausing the radio if heap is low. */
bool beginUse();
void endUse();

/** Write recon CSV files to the card root. Returns true on success. */
bool saveApsCsv(char* msg, size_t cap);
bool saveClientsCsv(char* msg, size_t cap);
bool saveBleCsv(char* msg, size_t cap);
bool saveAllCsv(char* msg, size_t cap);

/** Reads /wg_portal.html from the card for the Phantom captive portal. */
bool readPortalPage(char* out, size_t cap);

/** Unmounts the card and releases its bus so it stops drawing power. */
void powerOff();

}  // namespace storage
