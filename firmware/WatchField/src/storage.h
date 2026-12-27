// CSV export to the watch microSD card (SDMMC 1-bit pins from board.h).
// Mounted at "/" so the file paths match the other firmware builds.

#pragma once

#include <stddef.h>

namespace storage {

/** True when a card is mounted and ready. */
bool sdReady();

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
