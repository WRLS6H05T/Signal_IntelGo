// IEEE OUI manufacturer lookup for Wi-Fi MAC addresses.
//
// The table covers the MA-L (24-bit) registry and lives in flash. A locally
// administered address has no registry owner, so it returns an empty string.

#pragma once

#include <stdint.h>

namespace oui {

/** Manufacturer name for a MAC prefix, or "" when the prefix is not listed. */
const char* vendor(const uint8_t mac[6]);

}  // namespace oui
