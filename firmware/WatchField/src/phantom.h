// Phantom test AP with a local captive portal, for authorized testing only.
//
// The AP is open, uses a locally administered BSSID and serves a local page
// only. Nothing that a client sends is read, stored or logged.

#pragma once

#include <stddef.h>
#include <stdint.h>

namespace phantom {

struct Client {
    uint8_t mac[6];
    int8_t rssi;
    uint32_t dwellMs;
};

void begin();
bool start();
void stop();
bool active();
void poll();

uint32_t hits();
int clientCount();
const Client* clientAt(int index);

const char* ssid();
const uint8_t* bssid();
void setSsid(const char* name);
void setBssid(const uint8_t mac[6]);
void formatBssid(char out[18]);
const char* portalTitle();
void setPortalTitle(const char* title);
const char* portalBody();
void setPortalBody(const char* text);
/** Touch-only editing: cycle bait SSID, local BSSID or portal title presets. */
void cycleSsid();
void cycleBssid();
void cycleTitle();

}  // namespace phantom
