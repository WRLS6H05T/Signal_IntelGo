// Who an advertiser is, in the same words the app uses: `apple / audio`.
//
// A BLE advertisement carries no "device type" field. The kind comes from the
// name first, then the services it advertises, then the company that signed
// the packet, then the address prefix; the vendor comes from the company
// identifier first, then the address prefix. Both halves are resolved
// separately so one identifier cannot erase the other.
//
// The tables are the app's own (`shared/.../BleIdentity.kt`), trimmed to the
// entries that matter in a street sweep. A wrong maker is worse than a blank,
// so nothing here is invented: the company identifiers are SIG assignments and
// the prefixes are IEEE blocks.

#pragma once

#include <stdint.h>

namespace identity {

struct Id {
    const char* vendor;  // "" when nothing named a maker
    const char* kind;    // "" when nothing named a kind
};

/**
 * Resolves one advertiser. [uuids] are 16-bit service ids (0 entries ignored).
 * [addrType] is the BLE address type: 0 public, 1 random. The prefix is only
 * read for a public address - a randomised address is a made-up number, and
 * looking it up would name a real company for a stranger's device.
 */
Id resolve(const char* name, uint16_t company, const uint16_t* uuids, int uuidCount,
           const uint8_t mac[6], uint8_t addrType);

}  // namespace identity
