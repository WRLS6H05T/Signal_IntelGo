// The signal table and the two sweeps that fill it.
//
// Wi-Fi and BLE share one table because the screen and the console both show
// one street, not two lists. Entries are keyed by type plus address, merged
// across sweeps so a device gets stronger and older instead of duplicated.

#pragma once

#include <stddef.h>
#include <stdint.h>

#include "board.h"

enum SignalType : uint8_t { SIG_WIFI = 0, SIG_BLE = 1, SIG_WIFI_CLIENT = 2 };

struct FieldSignal {
    uint8_t type = SIG_WIFI;
    uint8_t mac[6] = {0};
    int8_t rssi = -127;
    int8_t peak = -127;
    uint8_t channel = 0;   // Wi-Fi only
    uint8_t auth = 0;      // Wi-Fi only
    uint8_t addrType = 0;  // BLE: 0 public, 1 random
    uint8_t connectable = 0;  // BLE: advertisement accepts a connection
    uint8_t akm = 0;       // Wi-Fi security suite: 1 PSK, 2 SAE, 3 PSK+SAE, 4 enterprise, 5 OWE
    uint8_t pmf = 0;       // Wi-Fi RSN PMF: bit0 capable, bit1 required
    uint8_t wps = 0;       // Wi-Fi WPS: bit0 present, bit1 locked, bit2 configured
    uint32_t probes = 0;   // Wi-Fi client: probe requests seen
    uint32_t frames = 0;   // Wi-Fi client: all frames seen
    uint8_t alertFlags = 0;  // per-device anomaly detectors already fired
    uint8_t parentMac[6] = {0};  // Wi-Fi client: associated AP BSSID from data frames
    bool hasParent = false;
    uint16_t company = 0;  // BLE SIG company identifier, 0 = none
    char name[33] = {0};
    char vendor[32] = {0};  // Wi-Fi: OUI maker; BLE: company/service maker
    char kind[10] = {0};
    uint8_t raw[62] = {0};  // BLE raw advertisement payload, up to 62 bytes
    uint8_t rawLen = 0;
    bool advEncrypted = false;  // AD type 0x31 (Encrypted Advertising Data) seen
    uint32_t firstMs = 0;  // first time this address was heard
    uint32_t seen = 0;     // sweeps this address was heard in
    uint32_t lastMs = 0;
    uint32_t sweepStamp = 0;
};

enum ClientDhcpType : uint8_t {
    CLIENT_DHCP_UNKNOWN = 0,
    CLIENT_DHCP_APPLE,
    CLIENT_DHCP_ANDROID,
    CLIENT_DHCP_WINDOWS,
    CLIENT_DHCP_LINUX_IOT,
    CLIENT_DHCP_PRINTER,
    CLIENT_DHCP_GOOGLE,
    CLIENT_DHCP_TV_IOT,
    CLIENT_DHCP_CONSOLE,
    CLIENT_DHCP_ROUTER,
    CLIENT_DHCP_SAMSUNG,
    CLIENT_DHCP_CISCO,
    CLIENT_DHCP_ESP,
    CLIENT_DHCP_LINUX,
    CLIENT_DHCP_ROKU,
};

/** Compact per-client details, kept apart from the hot signal table. */
struct ClientInfo {
    bool used = false;
    bool dhcpSeen = false;
    bool hasIp = false;
    uint8_t mac[6] = {0};
    uint8_t dhcpType = CLIENT_DHCP_UNKNOWN;
    uint8_t dhcpPrlLen = 0;
    uint8_t dhcpPrl[16] = {0};  // DHCP option 55 parameter request list
    uint8_t ip[4] = {0};
    uint32_t dhcpFpHash = 0;
    uint32_t txFrames = 0;
    uint32_t rxFrames = 0;
    uint32_t txBytes = 0;
    uint32_t rxBytes = 0;
    char hostname[33] = {0};
    char dhcpVendor[24] = {0};
};

namespace radio {

void begin();
/** Initialises BLE on demand after a Wi-Fi scan paused it. */
bool ensureBle();
/** Stops BLE to free memory for a Wi-Fi scan, client scan or AP. */
void pauseBle();

/** A blocking Wi-Fi sweep. Returns the number of networks in the table. */
int wifiSweep();
/** A blocking BLE sweep of [ms]. Returns the number of advertisers in the table. */
int bleSweep(uint32_t ms);

/** Non-blocking Wi-Fi sweep: start now, poll until [wifiScanPoll] returns true. */
bool wifiScanStart();
bool wifiScanPoll();
/** Non-blocking BLE sweep: start now, poll until [bleScanPoll] returns true. */
bool bleScanStart(uint32_t ms);
bool bleScanPoll();
/** Stops any running Wi-Fi, client or BLE scan at once. */
void abortScan();

int wifiCount();
int bleCount();
int clientCount();

/**
 * Orders the table for one view: 0 all, 1 Wi-Fi (APs and clients), 2 BLE,
 * 3 Wi-Fi APs only, 4 clients only. Strongest first, except that a client
 * follows its associated AP as a child row.
 */
void sortFor(int filter);
/** AP a Wi-Fi client is associated with, or null when none is in the table. */
const FieldSignal* apForClient(const FieldSignal* client);
int orderCount();
const FieldSignal* at(int index);  // index into the sorted order
/** Raw table access for recon tools, without changing the list order. */
int tableCount();
const FieldSignal* tableAt(int index);
/** Find one signal by type and MAC, or null when it is not in the table. */
const FieldSignal* findSignal(uint8_t type, const uint8_t mac[6]);

/** Non-blocking Wi-Fi client sweep (probe requests and data frames). */
bool clientScanStart();
bool clientScanPoll();

/** Details for a Wi-Fi client row, or null when none were collected yet. */
const ClientInfo* clientInfo(const FieldSignal* s);
const char* clientTypeName(uint8_t type);
/** Formats option 55 as `1,3,6,15`; returns false when the list is empty. */
bool formatClientFp(const ClientInfo* info, char* out, size_t cap);
/** Formats the IPv4 address; returns false when none was seen. */
bool formatClientIp(const ClientInfo* info, char* out, size_t cap);

/** Passive sniff on the current channel (used while the honeypot AP is on). */
void passiveSniffStart();
void passiveSniffStop();

/** Adds or refreshes an access point entry, such as the local honeypot AP. */
void noteAp(const uint8_t mac[6], const char* ssid, uint8_t channel, int8_t rssi);

/** Human strings for the screen and the console. */
const char* authLabel(uint8_t auth);
const char* bandLabel(uint8_t channel);
const char* authSuiteLabel(const FieldSignal* s);

/** 2.4 GHz channel visualizer: last measured frame rate and AP count. */
int channelFrameRate(uint8_t channel);
int channelApCount(uint8_t channel);
/** Advertisements counted in the last BLE scan (BLE noise). */
uint32_t bleAdvCount();

/** Sort mode: 0 strongest, 1 first heard, 2 channel, 3 busiest. */
void setSortMode(uint8_t mode);
uint8_t sortMode();

/** Background anomaly monitors (passive). */
enum AlertKind : uint8_t {
    ALERT_DEAUTH = 0,
    ALERT_BEACON,
    ALERT_EVIL_TWIN,
    ALERT_OPEN_BAIT,
    ALERT_BLE_FLOOD,
    ALERT_TOOL_BADGE,
    ALERT_PWNAGOTCHI,
    ALERT_SKIMMER,
    ALERT_COUNT
};
struct AlertInfo {
    const char* name;
    uint16_t hits;
    uint32_t lastMs;
    char detail[28];
};
int alertCount();
bool alertAt(int index, AlertInfo& out);
uint32_t alertSerial();
void alertRaise(uint8_t kind, const char* detail);

/** Releases Wi-Fi and stops scans for the low-power face. */
void suspendForSdr();

/** Raw 802.11 monitor stream: 0 off, 1 radiotap pcap, 2 text hex. */
void streamSet(uint8_t mode);
uint8_t streamMode();
bool monitorActive();
/** Call from the main loop: hops channels and drains captured frames. */
void monitorPoll();

/** One captured 802.11 frame shown by the on-screen packet monitor. */
struct PacketInfo {
    uint8_t type;     // 0 management, 1 control, 2 data
    uint8_t channel;
    int8_t rssi;
    uint16_t len;
    uint8_t tx[6];    // transmitter (addr2)
    uint8_t rx[6];    // receiver (addr1)
    uint32_t ms;
};

/** On-screen 802.11 packet monitor (channel hop, no USB stream). */
bool packetMonStart();
/** Packet monitor for one MAC on one channel, no hopping. */
bool packetMonStartFiltered(const uint8_t mac[6], uint8_t channel);
bool packetMonFiltered();
void packetMonFilterMac(uint8_t out[6]);
uint8_t packetMonFilterChannel();
void packetMonStop();
bool packetMonActive();
void packetMonReset();
uint32_t packetMonRate();
uint32_t packetMonTotal();
uint32_t packetMonMgmt();
uint32_t packetMonCtrl();
uint32_t packetMonData();
uint8_t packetMonChannel();
int packetMonCount();
/** i = 0 is the newest stored frame. */
bool packetMonPacket(int i, PacketInfo& out);

/** Increments on every sweep; the BLE link publishes when this changes. */
uint32_t sweepSerial();

/** Turns 6 address bytes into AA:BB:CC:DD:EE:FF. */
void formatMac(const uint8_t mac[6], char out[18]);

/**
 * Connects to a BLE device and writes its GATT tree into [out]: services,
 * characteristics, descriptors and printable characteristic values.
 * Blocks for the connection and the reads. Returns true when connected.
 */
bool gattEnumerate(uint8_t addrType, const uint8_t mac[6], char* out, size_t cap);

}  // namespace radio
