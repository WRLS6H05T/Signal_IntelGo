#include "radio.h"

#include <Arduino.h>
#include <BLEAdvertisedDevice.h>
#include <BLEDevice.h>
#include <BLEClient.h>
#include <BLEScan.h>
#include <WiFi.h>
#include <esp_arduino_version.h>
#include <esp_wifi.h>
#include <ctype.h>
#include <freertos/FreeRTOS.h>
#include <freertos/queue.h>
#include <stdio.h>
#include <string.h>

#include "board.h"
#include "blelink.h"
#include "blephantom.h"
#include "blespam.h"
#include "identity.h"
#include "oui.h"

namespace {

using namespace radio;

FieldSignal g_table[MAX_SIGNALS];
int g_count = 0;
uint32_t g_stamp = 0;
// Counts finished sweeps, not started ones: a dump carries whatever the table
// looks like right now, so it may only be sent once a sweep has merged into it.
uint32_t g_done = 0;
int g_order[MAX_SIGNALS];
int g_orderCount = 0;
bool g_wifiActive = false;
bool g_bleActive = false;
uint32_t g_bleEnd = 0;
volatile bool g_clientActive = false;
uint8_t g_clientChannel = 1;
uint32_t g_clientStart = 0;
volatile bool g_monitorActive = false;
uint8_t g_streamMode = 0;
uint8_t g_monitorChannel = 1;
uint32_t g_monitorHopMs = 0;

// On-screen packet monitor state.
constexpr int PM_RING = 24;
PacketInfo g_pmRing[PM_RING];
volatile uint8_t g_pmHead = 0;
volatile uint8_t g_pmStored = 0;
volatile uint32_t g_pmTotal = 0;
volatile uint32_t g_pmMgmt = 0;
volatile uint32_t g_pmCtrl = 0;
volatile uint32_t g_pmData = 0;
volatile uint32_t g_pmWinFrames = 0;
uint32_t g_pmRate = 0;
uint32_t g_pmWinMs = 0;
bool g_packetMon = false;
bool g_pmFilterOn = false;
uint8_t g_pmFilterMac[6] = {0};
uint8_t g_pmFilterChan = 1;

constexpr uint32_t CLIENT_HOP_MS = 150;
constexpr int CLIENT_CHANNELS = 13;

volatile uint16_t g_chanFrames[15] = {0};
uint16_t g_chanRate[15] = {0};
uint32_t g_bleAdv = 0;
uint32_t g_bleAdvTotal = 0;
uint8_t g_sortMode = 0;
uint32_t g_alertSerial = 1;

struct AlertSlot {
    const char* name;
    uint16_t hits;
    uint32_t lastMs;
    char detail[28];
};
AlertSlot g_alerts[ALERT_COUNT] = {
    {"DEAUTH FLOOD", 0, 0, ""},
    {"BEACON FLOOD", 0, 0, ""},
    {"EVIL TWIN", 0, 0, ""},
    {"OPEN BAIT AP", 0, 0, ""},
    {"BLE FLOOD", 0, 0, ""},
    {"TOOL BADGE", 0, 0, ""},
    {"PWNAGOTCHI", 0, 0, ""},
    {"CARD SKIMMER", 0, 0, ""},
    {"HONEYPOT HIT", 0, 0, ""},
};

// Rolling one-second counters for the flood monitors.
uint32_t g_deauthWinMs = 0;
uint16_t g_deauthWin = 0;
uint32_t g_beaconWinMs = 0;
uint16_t g_beaconWin = 0;
uint32_t g_bleWinMs = 0;
uint16_t g_bleWin = 0;
uint32_t g_lastAlertFlash = 0;

struct CapFrame {
    uint16_t len;
    int8_t rssi;
    uint8_t channel;
    uint8_t data[256];
};
CapFrame g_capQ[4];
volatile uint8_t g_capHead = 0;
volatile uint8_t g_capTail = 0;
bool g_pcapHeaderSent = false;

FieldSignal* find(uint8_t type, const uint8_t mac[6]) {
    for (int i = 0; i < g_count; i++) {
        if (g_table[i].type == type && memcmp(g_table[i].mac, mac, 6) == 0) return &g_table[i];
    }
    return nullptr;
}

void copyInto(char* dst, size_t cap, const char* src) {
    if (src == nullptr) src = "";
    strncpy(dst, src, cap - 1);
    dst[cap - 1] = '\0';
}

FieldSignal* acquire(uint8_t type, const uint8_t mac[6]) {
    FieldSignal* s = find(type, mac);
    if (s != nullptr) return s;
    if (g_count >= MAX_SIGNALS) return nullptr;
    s = &g_table[g_count++];
    *s = FieldSignal();
    s->type = type;
    s->firstMs = millis();
    memcpy(s->mac, mac, 6);
    if (type == SIG_WIFI || type == SIG_WIFI_CLIENT) {
        copyInto(s->vendor, sizeof s->vendor, oui::vendor(mac));
    }
    return s;
}

/** Drops stale entries and any repeated MAC rows, then compacts. */
void prune(uint32_t now) {
    int out = 0;
    for (int i = 0; i < g_count; i++) {
        if (now - g_table[i].lastMs > SIGNAL_STALE_MS) continue;
        int dup = -1;
        for (int j = 0; j < out; j++) {
            if (memcmp(g_table[j].mac, g_table[i].mac, 6) == 0) {
                dup = j;
                break;
            }
        }
        if (dup >= 0) {
            if (g_table[i].type == SIG_WIFI && g_table[dup].type != SIG_WIFI) {
                g_table[dup] = g_table[i];
            }
            continue;
        }
        if (out != i) g_table[out] = g_table[i];
        out++;
    }
    g_count = out;
}

/** Removes rows of [type] that the finished scan did not hear. */
void removeUnheard(uint8_t type, uint32_t stamp) {
    int out = 0;
    for (int i = 0; i < g_count; i++) {
        if (g_table[i].type == type && g_table[i].sweepStamp != stamp) continue;
        if (out != i) g_table[out] = g_table[i];
        out++;
    }
    g_count = out;
}

/** One sweep's hearing of one address: newest level, strongest peak, one sighting. */
FieldSignal* hear(uint8_t type, const uint8_t mac[6], int8_t rssi, uint32_t now) {
    FieldSignal* s = acquire(type, mac);
    if (s == nullptr) return nullptr;
    s->rssi = rssi;
    if (rssi > s->peak) s->peak = rssi;
    // A sweep that hears the same address ten times still heard it once; the
    // stamp is what keeps `seen` a count of sweeps rather than of packets.
    if (s->sweepStamp != g_stamp) {
        s->seen++;
        s->sweepStamp = g_stamp;
    }
    s->lastMs = now;
    return s;
}

void alertHit(uint8_t kind, const char* detail) {
    if (kind >= ALERT_COUNT) return;
    AlertSlot& a = g_alerts[kind];
    const uint32_t now = millis();
    if (a.lastMs != 0 && now - a.lastMs < 1000UL) return;
    a.hits++;
    g_alertSerial++;
    a.lastMs = now;
    copyInto(a.detail, sizeof a.detail, detail != nullptr ? detail : "");
}

void stopStreamInternal() {
    g_streamMode = 0;
    g_capHead = g_capTail = 0;
    g_pcapHeaderSent = false;
    if (g_monitorActive) {
        g_monitorActive = false;
        if (!g_clientActive) esp_wifi_set_promiscuous(false);
    }
}

bool containsNoCase(const char* hay, const char* needle) {
    if (hay == nullptr || needle == nullptr) return false;
    const size_t n = strlen(needle);
    if (n == 0) return false;
    for (const char* p = hay; *p != '\0'; p++) {
        size_t i = 0;
        while (i < n && p[i] != '\0' &&
               tolower((unsigned char)p[i]) == tolower((unsigned char)needle[i])) {
            i++;
        }
        if (i == n) return true;
    }
    return false;
}

void useAllPromiscuousFilters() {
    wifi_promiscuous_filter_t filter = {};
    filter.filter_mask = WIFI_PROMIS_FILTER_MASK_ALL;
    esp_wifi_set_promiscuous_filter(&filter);
}

void storePacket(const uint8_t* p, int len, uint8_t ch, int8_t rssi, uint8_t ftype) {
    if (p == nullptr || len < 24) return;
    const uint8_t i = g_pmHead;
    PacketInfo& r = g_pmRing[i];
    r.type = ftype & 3;
    r.channel = ch;
    r.rssi = rssi;
    r.len = (uint16_t)(len > 65535 ? 65535 : len);
    memcpy(r.tx, p + 10, 6);
    memcpy(r.rx, p + 4, 6);
    r.ms = millis();
    g_pmHead = (uint8_t)((i + 1) % PM_RING);
    if (g_pmStored < PM_RING) g_pmStored++;
}

void captureStore(const uint8_t* p, int len, int8_t rssi, uint8_t ch) {
    if (g_streamMode == 0 || p == nullptr || len <= 0) return;
    uint8_t next = (uint8_t)((g_capHead + 1) & 3);
    if (next == g_capTail) {
        // Drop the oldest frame rather than keep stale frames ahead of new ones.
        g_capTail = (uint8_t)((g_capTail + 1) & 3);
    }
    CapFrame& f = g_capQ[g_capHead];
    f.len = (uint16_t)(len > (int)sizeof f.data ? sizeof f.data : len);
    memcpy(f.data, p, f.len);
    f.rssi = rssi;
    f.channel = ch;
    g_capHead = next;
}

void parseBeacon(const uint8_t* p, int len, uint8_t channel, int8_t rssi, bool privacy) {
    if (len < 36) return;
    const uint8_t* bssid = p + 16;
    if ((bssid[0] & 1) != 0) return;  // multicast BSSID is not a real AP
    const uint8_t* end = p + len;
    const uint8_t* ie = p + 36;
    char ssid[33] = {0};
    for (const uint8_t* q = ie; q + 2 <= end;) {
        const uint8_t tag = q[0];
        const uint8_t l = q[1];
        const uint8_t* body = q + 2;
        if (body + l > end) break;
        if (tag == 0 && l > 0 && l <= 32) {
            memcpy(ssid, body, l);
            ssid[l] = '\0';
        }
        q = body + l;
    }

    FieldSignal* ap = hear(SIG_WIFI, bssid, rssi, millis());
    if (ap == nullptr) return;
    ap->channel = channel != 0 ? channel : ap->channel;
    if (ssid[0] != '\0') {
        if (ap->name[0] == '\0') copyInto(ap->name, sizeof ap->name, ssid);
        for (int i = 0; i < g_count; i++) {
            if (g_table[i].type == SIG_WIFI && &g_table[i] != ap &&
                g_table[i].name[0] != '\0' && strcmp(g_table[i].name, ssid) == 0) {
                alertHit(ALERT_EVIL_TWIN, ssid);
                break;
            }
        }
        if (!privacy) {
            static const char* const kBait[] = {"free", "guest", "public", "hotel", "airport",
                                                 "starbucks", "mcdonald", "open wifi"};
            for (const char* word : kBait) {
                if (containsNoCase(ssid, word)) {
                    alertHit(ALERT_OPEN_BAIT, ssid);
                    break;
                }
            }
        }
    }

    for (const uint8_t* q = ie; q + 2 <= end;) {
        const uint8_t tag = q[0];
        const uint8_t l = q[1];
        const uint8_t* body = q + 2;
        if (body + l > end) break;
        if (tag == 48 && l >= 2) {  // RSN information element
            bool psk = false, sae = false, ent = false, owe = false;
            int pos = 2;
            if (pos + 4 <= l) pos += 4;  // group cipher
            if (pos + 2 <= l) {
                const int pairwise = body[pos] | (body[pos + 1] << 8);
                pos += 2;
                if (pairwise <= 16) pos += pairwise * 4;
            }
            if (pos + 2 <= l) {
                const int akms = body[pos] | (body[pos + 1] << 8);
                pos += 2;
                for (int i = 0; i < akms && pos + 4 <= l; i++, pos += 4) {
                    if (body[pos] == 0x00 && body[pos + 1] == 0x0F && body[pos + 2] == 0xAC) {
                        switch (body[pos + 3]) {
                            case 1: case 3: case 5: ent = true; break;
                            case 2: case 4: case 6: psk = true; break;
                            case 8: case 9: sae = true; break;
                            case 18: owe = true; break;
                            default: break;
                        }
                    }
                }
            }
            if (pos + 2 <= l) {
                const uint16_t cap = (uint16_t)(body[pos] | (body[pos + 1] << 8));
                if (cap & 0x0040) ap->pmf |= 1;  // MFPC
                if (cap & 0x0080) ap->pmf |= 2;  // MFPR
            }
            uint8_t akm = 0;
            if (sae && psk) akm = 3;
            else if (sae) akm = 2;
            else if (owe) akm = 5;
            else if (ent) akm = 4;
            else if (psk) akm = 1;
            if (akm != 0) {
                ap->akm = akm;
                if (akm == 2) ap->auth = 6;
                else if (akm == 3) ap->auth = 7;
                else if (akm == 4) ap->auth = 5;
                else if (akm == 5) ap->auth = 9;
                else if (akm == 1 && (ap->auth == 0 || ap->auth == 2)) ap->auth = 3;
            }
        } else if (tag == 221 && l >= 4 && body[0] == 0x00 && body[1] == 0x50 &&
                   body[2] == 0xF2 && body[3] == 0x04) {
            ap->wps |= 1;  // WPS present
            int pos = 4;
            while (pos + 4 <= l) {
                const uint16_t id = (uint16_t)((body[pos] << 8) | body[pos + 1]);
                const uint16_t alen = (uint16_t)((body[pos + 2] << 8) | body[pos + 3]);
                if (pos + 4 + alen > l) break;
                if (id == 0x1044 && alen >= 1 && body[pos + 4] == 2) ap->wps |= 4;  // configured
                if (id == 0x1057 && alen >= 1 && body[pos + 4] != 0) ap->wps |= 2;  // locked
                pos += 4 + alen;
            }
        }
        q = body + l;
    }
}

void wifiFrameCb(void* buf, wifi_promiscuous_pkt_type_t type) {
    (void)type;
    if (buf == nullptr || (!g_clientActive && !g_monitorActive)) return;
    const wifi_promiscuous_pkt_t* pkt = (const wifi_promiscuous_pkt_t*)buf;
    const uint8_t* p = pkt->payload;
    const int len = pkt->rx_ctrl.sig_len;
    if (len < 24) return;
    const uint8_t ch = pkt->rx_ctrl.channel != 0 ? pkt->rx_ctrl.channel : g_clientChannel;
    if (ch >= 1 && ch <= 14) g_chanFrames[ch]++;
    if (g_streamMode != 0) captureStore(p, len, (int8_t)pkt->rx_ctrl.rssi, ch);

    const uint8_t fc0 = p[0];
    const uint8_t fc1 = p[1];
    const uint8_t ftype = (fc0 >> 2) & 0x03;
    const uint8_t subtype = (fc0 >> 4) & 0x0F;
    const uint32_t now = millis();

    if (g_packetMon) {
        bool match = true;
        if (g_pmFilterOn) {
            match = memcmp(p + 4, g_pmFilterMac, 6) == 0 ||
                    memcmp(p + 10, g_pmFilterMac, 6) == 0;
            if (!match && ftype != 1) match = memcmp(p + 16, g_pmFilterMac, 6) == 0;
            if (!match && ftype == 2 && len >= 30 && (fc1 & 0x03) == 0x03) {
                match = memcmp(p + 24, g_pmFilterMac, 6) == 0;
            }
        }
        if (match) {
            g_pmTotal++;
            g_pmWinFrames++;
            if (ftype == 0) g_pmMgmt++;
            else if (ftype == 1) g_pmCtrl++;
            else if (ftype == 2) g_pmData++;
            storePacket(p, len, ch, (int8_t)pkt->rx_ctrl.rssi, ftype);
        }
    }

    if (ftype == 0 && (subtype == 8 || subtype == 5)) {  // beacon or probe response
        const bool privacy = (p[34] & 0x10) != 0;
        parseBeacon(p, len, ch, (int8_t)pkt->rx_ctrl.rssi, privacy);
        if (subtype == 8) {
            if (now - g_beaconWinMs >= 1000UL) {
                g_beaconWinMs = now;
                g_beaconWin = 0;
            }
            if (++g_beaconWin > 150) {
                alertHit(ALERT_BEACON, "beacon flood");
                g_beaconWin = 0;
            }
        }
        return;
    }
    if (ftype == 0 && (subtype == 12 || subtype == 10)) {  // deauth / disassoc
        if (now - g_deauthWinMs >= 1000UL) {
            g_deauthWinMs = now;
            g_deauthWin = 0;
        }
        if (++g_deauthWin > 15) {
            alertHit(ALERT_DEAUTH, "deauth flood");
            g_deauthWin = 0;
        }
        return;
    }
    // Harvest clients in monitor mode too, so a passive capture does not hide
    // probe and data frames from the client table.
    if (!g_clientActive && !g_monitorActive) return;

    const uint8_t* mac = nullptr;
    const uint8_t* ap = nullptr;  // associated AP BSSID from data frames
    bool isProbe = false;
    char ssid[33] = {0};

    if (ftype == 0 && subtype == 4) {  // probe request from a client
        isProbe = true;
        mac = p + 10;                   // addr2: transmitter
        int pos = 24;
        while (pos + 2 <= len) {
            const uint8_t id = p[pos];
            const uint8_t l = p[pos + 1];
            if (pos + 2 + l > len) break;
            if (id == 0 && l > 0 && l <= 32) {
                memcpy(ssid, p + pos + 2, l);
                ssid[l] = '\0';
                break;
            }
            pos += 2 + l;
        }
    } else if (ftype == 2) {  // data frame between a client and an AP
        const bool toDs = (fc1 & 0x01) != 0;
        const bool fromDs = (fc1 & 0x02) != 0;
        if (toDs && !fromDs) {
            mac = p + 10;  // addr2: client -> AP
            ap = p + 4;    // addr1: BSSID
        } else if (fromDs && !toDs) {
            mac = p + 4;   // addr1: AP -> client
            ap = p + 10;   // addr2: BSSID
        } else {
            return;
        }
    } else {
        return;
    }
    if ((mac[0] & 1) != 0) return;  // multicast/broadcast is not a client

    FieldSignal* s = hear(SIG_WIFI_CLIENT, mac, (int8_t)pkt->rx_ctrl.rssi, millis());
    if (s == nullptr) return;
    s->frames++;
    if (isProbe) s->probes++;
    if (ssid[0] != '\0') copyInto(s->name, sizeof s->name, ssid);
    if (ap != nullptr && (ap[0] & 1) == 0) {
        memcpy(s->parentMac, ap, 6);
        s->hasParent = true;
    }
    s->channel = ch;
    s->auth = 0;
}

uint16_t shortUuid(const String& raw) {
    const char* s = raw.c_str();
    const size_t n = raw.length();
    if (n == 4) {
        char buf[5];
        memcpy(buf, s, 4);
        buf[4] = '\0';
        return (uint16_t)strtol(buf, nullptr, 16);
    }
    // `0000180D-0000-1000-8000-00805F9B34FB`: the short id is the first group.
    if (n == 36 && strncasecmp(s + 4, "0000-1000-8000-00805F9B34FB", 32) == 0) {
        char buf[5];
        memcpy(buf, s, 4);
        buf[4] = '\0';
        return (uint16_t)strtol(buf, nullptr, 16);
    }
    return 0;
}

class AdvSink : public BLEAdvertisedDeviceCallbacks {
    // The Arduino BLE library hands the callback a copy of the device, not a
    // pointer (that changed between core releases and this is the 3.x shape).
    void onResult(BLEAdvertisedDevice dev) override { harvest(dev); }

    void harvest(BLEAdvertisedDevice& dev) {
        // Read the address bytes directly. The String form needs a heap
        // allocation in the BLE callback, which can fail when the heap is low.
        BLEAddress addr = dev.getAddress();
        const uint8_t* native = addr.getNative();
        if (native == nullptr) return;
        uint8_t mac[6];
        memcpy(mac, native, 6);

        FieldSignal* s = hear(SIG_BLE, mac, (int8_t)dev.getRSSI(), millis());
        if (s == nullptr) return;

        if (dev.haveName()) copyInto(s->name, sizeof s->name, dev.getName().c_str());
        s->addrType = dev.getAddressType();  // 0 public, 1 random
        s->connectable = dev.isConnectable() ? 1 : 0;

        uint16_t uuids[8] = {0};
        int uuidCount = 0;
        const int n = dev.getServiceUUIDCount();
        for (int i = 0; i < n && uuidCount < 8; i++) {
            const uint16_t id = shortUuid(dev.getServiceUUID(i).toString());
            if (id != 0) uuids[uuidCount++] = id;
        }

        const String man = dev.getManufacturerData();
        if (man.length() >= 2) {
            s->company = (uint16_t)((uint8_t)man[0] | ((uint8_t)man[1] << 8));
        }

        s->rawLen = 0;
        const uint8_t* raw = dev.getPayload();
        const size_t rawLen = raw != nullptr ? dev.getPayloadLength() : 0;
        if (raw != nullptr && rawLen > 0) {
            size_t n = rawLen > sizeof s->raw ? sizeof s->raw : rawLen;
            memcpy(s->raw, raw, n);
            s->rawLen = (uint8_t)n;
            // Walk the AD structures: type 0x31 is Encrypted Advertising Data.
            for (size_t p = 0; p + 1 < n;) {
                const uint8_t len = raw[p];
                if (len == 0 || p + 1 + len > n) break;
                if (raw[p + 1] == 0x31) s->advEncrypted = true;
                p += len + 1;
            }
        }

        const identity::Id id =
            identity::resolve(s->name, s->company, uuids, uuidCount, mac, s->addrType);
        copyInto(s->vendor, sizeof s->vendor, id.vendor);
        copyInto(s->kind, sizeof s->kind, id.kind);
        // A public BLE address has a registry owner, just like an AP MAC.
        if (s->vendor[0] == '\0' && s->addrType == 0) {
            const char* v = oui::vendor(mac);
            if (v != nullptr && v[0] != '\0') copyInto(s->vendor, sizeof s->vendor, v);
        }
        // No advertised name: show the maker instead, so the row is not blank.
        if (s->name[0] == '\0' && s->vendor[0] != '\0') {
            copyInto(s->name, sizeof s->name, s->vendor);
        }

        g_bleAdv++;
        g_bleAdvTotal++;
        const uint32_t bnow = millis();
        if (bnow - g_bleWinMs >= 1000UL) {
            g_bleWinMs = bnow;
            g_bleWin = 0;
        }
        if (++g_bleWin > 150) {
            alertHit(ALERT_BLE_FLOOD, "BLE ad flood");
            g_bleWin = 0;
        }
        if (s->name[0] != '\0') {
            if (!(s->alertFlags & 1) && containsNoCase(s->name, "pwnagotchi")) {
                s->alertFlags |= 1;
                alertHit(ALERT_PWNAGOTCHI, s->name);
            }
            if (!(s->alertFlags & 2) &&
                (containsNoCase(s->name, "flipper") || containsNoCase(s->name, "marauder") ||
                 containsNoCase(s->name, "ghostesp") || containsNoCase(s->name, "bruce") ||
                 containsNoCase(s->name, "attaky"))) {
                s->alertFlags |= 2;
                alertHit(ALERT_TOOL_BADGE, s->name);
            }
            if (!(s->alertFlags & 4) &&
                (containsNoCase(s->name, "hc-05") || containsNoCase(s->name, "hc-06") ||
                 containsNoCase(s->name, "skimmer") || containsNoCase(s->name, "card reader"))) {
                s->alertFlags |= 4;
                alertHit(ALERT_SKIMMER, s->name);
            }
        }
    }
};

AdvSink g_sink;
BLEScan* g_scan = nullptr;
BLEClient* g_gattClient = nullptr;

}  // namespace

namespace radio {

void begin() {
    // Both radios are initialised here, once. The sweep functions only start
    // and stop them, so a failed Wi-Fi scan never leaves BLE un-booted.
    BLEDevice::init(BLE_DEVICE_NAME);
    g_scan = BLEDevice::getScan();
    // Report every advertisement, not only the first packet from an address:
    // Android phones often send sparse adverts and put the name in the scan
    // response, so later packets must reach the table too.
    g_scan->setAdvertisedDeviceCallbacks(&g_sink, true);
    g_scan->setActiveScan(true);  // scan responses carry the name
    // Full listen duty (window == interval) with Wi-Fi coexistence. A shorter
    // window misses sparse phone adverts while Wi-Fi shares the radio.
    g_scan->setInterval(100);
    g_scan->setWindow(100);
    // Rebuild the wireless console link after every BLE init so a phone or
    // the desk can fetch the sweep transcript over BLE as well as USB.
    blelink::begin();

    WiFi.persistent(false);
    WiFi.mode(WIFI_STA);
    WiFi.disconnect();
}

void suspendForSdr() {
    abortScan();
    stopStreamInternal();
    packetMonStop();
    if (g_scan != nullptr) {
        if (g_scan->isScanning()) g_scan->stop();
        g_scan = nullptr;
    }
    // BLEDevice::deinit deletes the client and scan objects, so forget both
    // pointers before the SDR session and recreate them through begin().
    g_gattClient = nullptr;
    g_packetMon = false;
    g_monitorActive = false;
    g_clientActive = false;
    g_wifiActive = false;
    g_bleActive = false;
    esp_wifi_set_promiscuous(false);
    blelink::onBleDeinit();
    blephantom::onBleDeinit();
    BLEDevice::deinit(false);
    delay(50);
    WiFi.disconnect();
    WiFi.mode(WIFI_MODE_NULL);  // releases the PHY for the raw receiver
    delay(50);
}

int wifiSweep() {
    if (wifiScanStart()) {
        while (!wifiScanPoll()) delay(5);
    }
    return wifiCount();
}

bool wifiScanStart() {
    if (g_wifiActive) return false;
    if (g_packetMon) packetMonStop();
    if (blespam::isRunning()) blespam::stop();
    if (g_streamMode != 0) stopStreamInternal();
    const uint32_t now = millis();
    g_stamp++;
    prune(now);

    // 120 ms per channel keeps a 13-channel sweep near a second.
    const int16_t r = WiFi.scanNetworks(true, true, false, 120);
    if (r == WIFI_SCAN_RUNNING) {
        g_wifiActive = true;
        return true;
    }
    return false;
}

bool wifiScanPoll() {
    if (!g_wifiActive) return true;
    const int16_t n = WiFi.scanComplete();
    if (n == WIFI_SCAN_RUNNING) return false;

    for (int i = 0; i < n; i++) {
        const uint8_t* bssid = WiFi.BSSID(i);
        if (bssid == nullptr) continue;
        FieldSignal* s = hear(SIG_WIFI, bssid, (int8_t)WiFi.RSSI(i), millis());
        if (s == nullptr) continue;
        copyInto(s->name, sizeof s->name, WiFi.SSID(i).c_str());
        s->channel = WiFi.channel(i);
        s->auth = (uint8_t)WiFi.encryptionType(i);
        s->kind[0] = '\0';
    }
    WiFi.scanDelete();
    g_wifiActive = false;
    if (n >= 0) removeUnheard(SIG_WIFI, g_stamp);
    g_done++;
    return true;
}

int bleSweep(uint32_t ms) {
    if (bleScanStart(ms)) {
        while (!bleScanPoll()) delay(5);
    }
    return bleCount();
}

bool bleScanStart(uint32_t ms) {
    if (g_scan == nullptr || g_bleActive) return false;
    if (g_packetMon) packetMonStop();
    if (blespam::isRunning()) blespam::stop();
    if (blephantom::isRunning()) blephantom::stop();
    if (g_streamMode != 0) stopStreamInternal();
    const uint32_t now = millis();
    g_stamp++;
    g_bleAdv = 0;
    prune(now);

    g_scan->clearResults();
    uint32_t seconds = ms / 1000UL;
    if (seconds < 1) seconds = 1;
    // Non-blocking: a null completion callback returns at once while the
    // controller scans for [seconds]; bleScanPoll waits out the duration.
    if (!g_scan->start(seconds, nullptr, false)) return false;
    g_bleEnd = now + seconds * 1000UL;
    g_bleActive = true;
    return true;
}

bool bleScanPoll() {
    if (!g_bleActive) return true;
    const uint32_t now = millis();
    if ((int32_t)(now - g_bleEnd) < 0) return false;
    if (g_scan->isScanning() && (int32_t)(now - g_bleEnd) < 1500) return false;
    g_bleActive = false;
    removeUnheard(SIG_BLE, g_stamp);
    g_done++;
    // Active BLE scanning can hold the radio; restore the console advert right away.
    blelink::begin();
    return true;
}

void abortScan() {
    if (g_wifiActive) {
        esp_wifi_scan_stop();
        WiFi.scanDelete();
        g_wifiActive = false;
        g_done++;
    }
    if (g_bleActive) {
        if (g_scan != nullptr && g_scan->isScanning()) g_scan->stop();
        g_bleActive = false;
        g_done++;
    }
    if (g_clientActive) {
        g_clientActive = false;
        if (!g_monitorActive && !g_packetMon) esp_wifi_set_promiscuous(false);
        g_done++;
    }
}

bool clientScanStart() {
    if (g_clientActive) return false;
    // A running Wi-Fi scan owns the radio but can be stopped for a client scan.
    if (g_wifiActive) {
        esp_wifi_scan_stop();
        WiFi.scanDelete();
        g_wifiActive = false;
    }
    if (g_packetMon) packetMonStop();
    if (blespam::isRunning()) blespam::stop();
    if (g_streamMode != 0) stopStreamInternal();
    const uint32_t now = millis();
    g_stamp++;
    prune(now);
    for (int i = 0; i < 15; i++) {
        g_chanFrames[i] = 0;
        g_chanRate[i] = 0;
    }
    g_clientStart = now;
    g_clientChannel = 1;
    useAllPromiscuousFilters();
    esp_wifi_set_promiscuous_rx_cb(wifiFrameCb);
    esp_wifi_set_promiscuous(true);
    esp_wifi_set_channel(1, WIFI_SECOND_CHAN_NONE);
    g_clientActive = true;
    return true;
}

bool clientScanPoll() {
    if (!g_clientActive) return true;
    const uint32_t elapsed = millis() - g_clientStart;
    const int ch = 1 + (int)((elapsed / CLIENT_HOP_MS) % CLIENT_CHANNELS);
    if (ch != g_clientChannel) {
        g_clientChannel = (uint8_t)ch;
        esp_wifi_set_channel((uint8_t)ch, WIFI_SECOND_CHAN_NONE);
    }
    if (elapsed >= CLIENT_CHANNELS * CLIENT_HOP_MS + 20) {
        for (int i = 1; i <= CLIENT_CHANNELS; i++) {
            g_chanRate[i] = (uint16_t)((uint32_t)g_chanFrames[i] * 1000UL / CLIENT_HOP_MS);
        }
        g_clientActive = false;
        esp_wifi_set_promiscuous(false);
        removeUnheard(SIG_WIFI_CLIENT, g_stamp);
        g_done++;
        return true;
    }
    return false;
}

int clientCount() {
    int n = 0;
    for (int i = 0; i < g_count; i++) {
        if (g_table[i].type == SIG_WIFI_CLIENT) n++;
    }
    return n;
}

int wifiCount() {
    int n = 0;
    for (int i = 0; i < g_count; i++) {
        if (g_table[i].type == SIG_WIFI) n++;
    }
    return n;
}

int bleCount() {
    int n = 0;
    for (int i = 0; i < g_count; i++) {
        if (g_table[i].type == SIG_BLE) n++;
    }
    return n;
}

const FieldSignal* apForClient(const FieldSignal* client) {
    if (client == nullptr || client->type != SIG_WIFI_CLIENT) return nullptr;
    if (client->hasParent) {
        for (int i = 0; i < g_count; i++) {
            if (g_table[i].type == SIG_WIFI && memcmp(g_table[i].mac, client->parentMac, 6) == 0) {
                return &g_table[i];
            }
        }
    }
    // Probe requests carry the SSID the client is looking for. Use it as a
    // fallback when no data frame gave the AP BSSID.
    if (client->name[0] != '\0') {
        const FieldSignal* best = nullptr;
        for (int i = 0; i < g_count; i++) {
            const FieldSignal& s = g_table[i];
            if (s.type != SIG_WIFI || s.name[0] == '\0') continue;
            if (strcmp(s.name, client->name) != 0) continue;
            // A probe request says which network the client wants, not which
            // channel it is on now, so match by SSID and keep the strongest AP.
            if (best == nullptr || s.rssi > best->rssi) best = &s;
        }
        if (best != nullptr) return best;
    }
    return nullptr;
}

void sortFor(int filter) {
    g_orderCount = 0;
    auto lessIdx = [](int a, int b) {
        const FieldSignal& A = g_table[a];
        const FieldSignal& B = g_table[b];
        switch (g_sortMode) {
            case 1: return A.firstMs < B.firstMs;
            case 2: return A.channel < B.channel;
            case 3: {
                const uint32_t ab = (uint32_t)A.seen + A.frames + A.probes;
                const uint32_t bb = (uint32_t)B.seen + B.frames + B.probes;
                return ab > bb;
            }
            default: return A.rssi > B.rssi;
        }
    };
    auto sortIdx = [&](int* idx, int n) {
        for (int i = 1; i < n; i++) {
            const int key = idx[i];
            int j = i - 1;
            while (j >= 0 && lessIdx(key, idx[j])) {
                idx[j + 1] = idx[j];
                j--;
            }
            idx[j + 1] = key;
        }
    };

    // One row per MAC in the visible order. If the same address is both an
    // AP and a client, keep the AP row.
    auto dedupeOrder = [&]() {
        int uniq = 0;
        for (int k = 0; k < g_orderCount; k++) {
            const int idx = g_order[k];
            int hit = -1;
            for (int j = 0; j < uniq; j++) {
                if (memcmp(g_table[g_order[j]].mac, g_table[idx].mac, 6) == 0) {
                    hit = j;
                    break;
                }
            }
            if (hit < 0) {
                g_order[uniq++] = idx;
            } else if (g_table[idx].type == SIG_WIFI && g_table[g_order[hit]].type != SIG_WIFI) {
                g_order[hit] = idx;
            }
        }
        g_orderCount = uniq;
    };

    if (filter == 1) {
        // AP chip: each AP is a block with its known clients below it.
        // Clients without a known AP go at the bottom.
        int parentAp[MAX_SIGNALS];
        for (int i = 0; i < MAX_SIGNALS; i++) parentAp[i] = -1;
        int aps[MAX_SIGNALS];
        int an = 0;
        int unknown[MAX_SIGNALS];
        int un = 0;
        for (int i = 0; i < g_count; i++) {
            const FieldSignal& s = g_table[i];
            if (s.type == SIG_WIFI) {
                aps[an++] = i;
            } else if (s.type == SIG_WIFI_CLIENT) {
                const FieldSignal* ap = apForClient(&s);
                if (ap != nullptr) parentAp[i] = (int)(ap - g_table);
                else unknown[un++] = i;
            }
        }
        sortIdx(aps, an);
        for (int k = 0; k < an; k++) {
            const int idx = aps[k];
            g_order[g_orderCount++] = idx;
            int kids[MAX_SIGNALS];
            int kn = 0;
            for (int c = 0; c < g_count; c++) {
                if (g_table[c].type == SIG_WIFI_CLIENT && parentAp[c] == idx) kids[kn++] = c;
            }
            sortIdx(kids, kn);
            for (int j = 0; j < kn; j++) g_order[g_orderCount++] = kids[j];
        }
        sortIdx(unknown, un);
        for (int k = 0; k < un; k++) g_order[g_orderCount++] = unknown[k];
        dedupeOrder();
        return;
    }

    if (filter == 2 || filter == 3 || filter == 4) {
        if (filter == 4) {
            int known[MAX_SIGNALS];
            int kn = 0;
            int unknown[MAX_SIGNALS];
            int un = 0;
            for (int i = 0; i < g_count; i++) {
                if (g_table[i].type != SIG_WIFI_CLIENT) continue;
                if (apForClient(&g_table[i]) != nullptr) known[kn++] = i;
                else unknown[un++] = i;
            }
            sortIdx(known, kn);
            sortIdx(unknown, un);
            for (int i = 0; i < kn; i++) g_order[g_orderCount++] = known[i];
            for (int i = 0; i < un; i++) g_order[g_orderCount++] = unknown[i];
            dedupeOrder();
            return;
        }
        uint8_t want = SIG_WIFI;
        if (filter == 2) want = SIG_BLE;
        for (int i = 0; i < g_count; i++) {
            if (g_table[i].type == want) g_order[g_orderCount++] = i;
        }
        sortIdx(g_order, g_orderCount);
        dedupeOrder();
        return;
    }

    // ALL: each AP is a block with its clients directly below it.
    struct Item {
        int idx;
        uint8_t kind;  // 0 = AP block, 1 = single row (BLE or unassociated client)
    };
    Item items[MAX_SIGNALS];
    int itemCount = 0;
    int parentAp[MAX_SIGNALS];
    int lonely[MAX_SIGNALS];
    int lonelyCount = 0;
    for (int i = 0; i < MAX_SIGNALS; i++) parentAp[i] = -1;

    for (int i = 0; i < g_count; i++) {
        const FieldSignal& s = g_table[i];
        if (s.type == SIG_WIFI) {
            items[itemCount++] = {i, 0};
        } else if (s.type == SIG_BLE) {
            if (filter == 0) items[itemCount++] = {i, 1};
        } else if (s.type == SIG_WIFI_CLIENT) {
            const FieldSignal* ap = apForClient(&s);
            const int apIdx = ap != nullptr ? (int)(ap - g_table) : -1;
            if (apIdx >= 0) parentAp[i] = apIdx;
            else lonely[lonelyCount++] = i;
        }
    }
    for (int i = 1; i < itemCount; i++) {
        const Item key = items[i];
        int j = i - 1;
        while (j >= 0 && lessIdx(key.idx, items[j].idx)) {
            items[j + 1] = items[j];
            j--;
        }
        items[j + 1] = key;
    }
    for (int i = 0; i < itemCount; i++) {
        const int idx = items[i].idx;
        g_order[g_orderCount++] = idx;
        if (items[i].kind != 0) continue;
        int kids[MAX_SIGNALS];
        int kn = 0;
        for (int c = 0; c < g_count; c++) {
            if (g_table[c].type == SIG_WIFI_CLIENT && parentAp[c] == idx) kids[kn++] = c;
        }
        sortIdx(kids, kn);
        for (int k = 0; k < kn; k++) g_order[g_orderCount++] = kids[k];
    }
    // Clients with no known AP go at the bottom.
    sortIdx(lonely, lonelyCount);
    for (int k = 0; k < lonelyCount; k++) g_order[g_orderCount++] = lonely[k];
    dedupeOrder();
}

int orderCount() { return g_orderCount; }

const FieldSignal* at(int index) {
    if (index < 0 || index >= g_orderCount) return nullptr;
    return &g_table[g_order[index]];
}

int tableCount() { return g_count; }

const FieldSignal* tableAt(int index) {
    if (index < 0 || index >= g_count) return nullptr;
    return &g_table[index];
}

const FieldSignal* findSignal(uint8_t type, const uint8_t mac[6]) {
    return find(type, mac);
}

const char* authLabel(uint8_t auth) {
    switch (auth) {
        case 0: return "open";
        case 1: return "wep";
        case 2: return "wpa";
        case 3: return "wpa2";
        case 4: return "wpa/2";
        case 5: return "ent";
        case 6: return "wpa3";
        case 7: return "wpa2/3";
        case 8: return "wapi";
        case 9: return "owe";
        default: return "?";
    }
}

const char* bandLabel(uint8_t channel) {
    return channel > 14 ? "5 GHz" : "2.4 GHz";
}

const char* authSuiteLabel(const FieldSignal* s) {
    if (s == nullptr) return "?";
    if (s->type != SIG_WIFI) return authLabel(s->auth);
    switch (s->akm) {
        case 1: return "WPA2-PSK";
        case 2: return "WPA3-SAE";
        case 3: return "WPA2/3";
        case 4: return "ENTERPRISE";
        case 5: return "OWE";
        default: return authLabel(s->auth);
    }
}

int channelFrameRate(uint8_t channel) {
    if (channel < 1 || channel > 14) return 0;
    return g_chanRate[channel];
}

int channelApCount(uint8_t channel) {
    int n = 0;
    for (int i = 0; i < g_count; i++) {
        if (g_table[i].type == SIG_WIFI && g_table[i].channel == channel) n++;
    }
    return n;
}

uint32_t bleAdvCount() { return (uint32_t)g_bleAdv; }

void setSortMode(uint8_t mode) {
    g_sortMode = mode > 3 ? 0 : mode;
}

uint8_t sortMode() { return g_sortMode; }

int alertCount() { return ALERT_COUNT; }

bool alertAt(int index, AlertInfo& out) {
    if (index < 0 || index >= ALERT_COUNT) return false;
    const AlertSlot& a = g_alerts[index];
    out.name = a.name;
    out.hits = a.hits;
    out.lastMs = a.lastMs;
    strncpy(out.detail, a.detail, sizeof out.detail - 1);
    out.detail[sizeof out.detail - 1] = '\0';
    return true;
}

uint32_t alertSerial() { return g_alertSerial; }

void alertRaise(uint8_t kind, const char* detail) { alertHit(kind, detail); }

void streamSet(uint8_t mode) {
    if (mode > 2) mode = 0;
    if (mode == g_streamMode) return;
    if (mode != 0 && g_packetMon) packetMonStop();
    if (mode != 0 && blespam::isRunning()) blespam::stop();
    stopStreamInternal();
    if (mode == 0) return;
    g_streamMode = mode;
    g_capHead = g_capTail = 0;
    g_pcapHeaderSent = false;
    if (!g_clientActive && !g_wifiActive && !g_bleActive) {
        useAllPromiscuousFilters();
        esp_wifi_set_promiscuous_rx_cb(wifiFrameCb);
        esp_wifi_set_promiscuous(true);
        g_monitorChannel = 1;
        esp_wifi_set_channel(g_monitorChannel, WIFI_SECOND_CHAN_NONE);
        g_monitorActive = true;
        g_monitorHopMs = millis();
    }
}

uint8_t streamMode() { return g_streamMode; }

bool monitorActive() { return g_monitorActive; }

void monitorPoll() {
    if (g_streamMode == 0 && !g_packetMon) return;
    if (g_wifiActive || g_bleActive || g_clientActive) return;
    const uint32_t now = millis();
    if (!g_monitorActive) {
        useAllPromiscuousFilters();
        esp_wifi_set_promiscuous_rx_cb(wifiFrameCb);
        esp_wifi_set_promiscuous(true);
        g_monitorChannel = g_pmFilterOn ? g_pmFilterChan : 1;
        esp_wifi_set_channel(g_monitorChannel, WIFI_SECOND_CHAN_NONE);
        g_monitorActive = true;
        g_monitorHopMs = now;
        g_pcapHeaderSent = false;
    } else if (!g_pmFilterOn && now - g_monitorHopMs >= 100UL) {
        g_monitorHopMs = now;
        g_monitorChannel = (uint8_t)((g_monitorChannel % 13) + 1);
        esp_wifi_set_channel(g_monitorChannel, WIFI_SECOND_CHAN_NONE);
    }

    if (g_packetMon) {
        if (g_pmWinMs == 0) g_pmWinMs = now;
        if (now - g_pmWinMs >= 1000UL) {
            g_pmRate = g_pmWinFrames;
            g_pmWinFrames = 0;
            g_pmWinMs = now;
        }
    }
    if (g_streamMode == 0) return;

    if (g_streamMode == 1 && !g_pcapHeaderSent) {
        const uint8_t gh[24] = {
            0xD4, 0xC3, 0xB2, 0xA1,  // little-endian pcap magic
            0x02, 0x00, 0x04, 0x00,  // version 2.4
            0, 0, 0, 0,              // timezone
            0, 0, 0, 0,              // timestamps accuracy
            0xFF, 0xFF, 0x00, 0x00,  // snaplen 65535
            0x7F, 0x00, 0x00, 0x00,  // link type 127: 802.11 radiotap
        };
        Serial.write(gh, sizeof gh);
        g_pcapHeaderSent = true;
    }

    // Send only a couple of frames per loop pass so the console can still
    // read commands such as `hex off` while the capture is busy.
    int budget = 2;
    while (g_capTail != g_capHead && budget-- > 0) {
        CapFrame& f = g_capQ[g_capTail];
        if (g_streamMode == 1) {
            const uint32_t ms = millis();
            const uint32_t sec = ms / 1000UL;
            const uint32_t usec = (ms % 1000UL) * 1000UL;
            uint8_t rt[16] = {0};
            rt[0] = 0;
            rt[2] = 16;
            rt[4] = 0x2E;  // flags, rate, channel, signal present
            rt[8] = 0;     // flags
            rt[9] = 2;     // rate (0.5 Mbps units)
            const uint16_t freq = (uint16_t)(2407 + (f.channel != 0 ? f.channel : 1) * 5);
            rt[10] = (uint8_t)(freq & 0xFF);
            rt[11] = (uint8_t)(freq >> 8);
            rt[12] = 0;
            rt[13] = 0;
            rt[14] = (uint8_t)f.rssi;
            rt[15] = 0;
            const uint32_t incl = (uint32_t)sizeof rt + f.len;
            uint8_t ph[16];
            ph[0] = (uint8_t)(sec & 0xFF);
            ph[1] = (uint8_t)((sec >> 8) & 0xFF);
            ph[2] = (uint8_t)((sec >> 16) & 0xFF);
            ph[3] = (uint8_t)((sec >> 24) & 0xFF);
            ph[4] = (uint8_t)(usec & 0xFF);
            ph[5] = (uint8_t)((usec >> 8) & 0xFF);
            ph[6] = (uint8_t)((usec >> 16) & 0xFF);
            ph[7] = (uint8_t)((usec >> 24) & 0xFF);
            ph[8] = (uint8_t)(incl & 0xFF);
            ph[9] = (uint8_t)((incl >> 8) & 0xFF);
            ph[10] = (uint8_t)((incl >> 16) & 0xFF);
            ph[11] = (uint8_t)((incl >> 24) & 0xFF);
            ph[12] = ph[8];
            ph[13] = ph[9];
            ph[14] = ph[10];
            ph[15] = ph[11];
            Serial.write(ph, sizeof ph);
            Serial.write(rt, sizeof rt);
            Serial.write(f.data, f.len);
        } else {
            Serial.printf("RX ch=%u rssi=%d len=%u ", (unsigned)f.channel, (int)f.rssi,
                          (unsigned)f.len);
            static const char* kHex = "0123456789abcdef";
            for (int i = 0; i < (int)f.len; i++) {
                char hx[2] = {kHex[f.data[i] >> 4], kHex[f.data[i] & 0x0F]};
                Serial.write((const uint8_t*)hx, 2);
            }
            Serial.write('\r');
            Serial.write('\n');
        }
        g_capTail = (uint8_t)((g_capTail + 1) & 3);
    }
}

bool packetMonBegin(bool filtered, const uint8_t* mac, uint8_t channel) {
    if (g_wifiActive || g_bleActive || g_clientActive) return false;
    if (g_streamMode != 0) stopStreamInternal();
    if (blespam::isRunning()) blespam::stop();
    g_pmFilterOn = filtered && mac != nullptr;
    if (g_pmFilterOn) {
        memcpy(g_pmFilterMac, mac, 6);
        g_pmFilterChan = (channel >= 1 && channel <= 13) ? channel : 1;
    }
    packetMonReset();
    g_packetMon = true;
    if (!g_monitorActive) {
        useAllPromiscuousFilters();
        esp_wifi_set_promiscuous_rx_cb(wifiFrameCb);
        esp_wifi_set_promiscuous(true);
        g_monitorChannel = g_pmFilterOn ? g_pmFilterChan : 1;
        esp_wifi_set_channel(g_monitorChannel, WIFI_SECOND_CHAN_NONE);
        g_monitorActive = true;
        g_monitorHopMs = millis();
    } else if (g_pmFilterOn) {
        g_monitorChannel = g_pmFilterChan;
        esp_wifi_set_channel(g_monitorChannel, WIFI_SECOND_CHAN_NONE);
    }
    return true;
}

bool packetMonStart() { return packetMonBegin(false, nullptr, 1); }

bool packetMonStartFiltered(const uint8_t mac[6], uint8_t channel) {
    if (mac == nullptr) return packetMonStart();
    return packetMonBegin(true, mac, channel);
}

bool packetMonFiltered() { return g_pmFilterOn; }

void packetMonFilterMac(uint8_t out[6]) {
    if (out != nullptr) memcpy(out, g_pmFilterMac, 6);
}

uint8_t packetMonFilterChannel() { return g_pmFilterChan; }

void packetMonStop() {
    if (!g_packetMon) return;
    g_packetMon = false;
    g_pmRate = 0;
    g_pmWinFrames = 0;
    if (g_streamMode == 0 && g_monitorActive) {
        g_monitorActive = false;
        if (!g_clientActive) esp_wifi_set_promiscuous(false);
    }
}

bool packetMonActive() { return g_packetMon; }

void packetMonReset() {
    g_pmHead = 0;
    g_pmStored = 0;
    g_pmTotal = 0;
    g_pmMgmt = 0;
    g_pmCtrl = 0;
    g_pmData = 0;
    g_pmWinFrames = 0;
    g_pmRate = 0;
    g_pmWinMs = millis();
}

uint32_t packetMonRate() { return g_pmRate; }
uint32_t packetMonTotal() { return g_pmTotal; }
uint32_t packetMonMgmt() { return g_pmMgmt; }
uint32_t packetMonCtrl() { return g_pmCtrl; }
uint32_t packetMonData() { return g_pmData; }
uint8_t packetMonChannel() { return g_monitorChannel; }
int packetMonCount() { return g_pmStored; }

bool packetMonPacket(int i, PacketInfo& out) {
    if (i < 0 || i >= (int)g_pmStored) return false;
    const int idx = ((int)g_pmHead - 1 - i + PM_RING * 2) % PM_RING;
    out = g_pmRing[idx];
    return true;
}

uint32_t sweepSerial() { return g_done; }

void formatMac(const uint8_t mac[6], char out[18]) {
    snprintf(out, 18, "%02X:%02X:%02X:%02X:%02X:%02X", mac[0], mac[1], mac[2], mac[3], mac[4],
             mac[5]);
}

namespace {

void appendText(char* out, size_t cap, size_t& len, const char* s) {
    if (len + 1 >= cap) return;
    size_t n = strlen(s);
    if (n > cap - 1 - len) n = cap - 1 - len;
    memcpy(out + len, s, n);
    len += n;
    out[len] = '\0';
}

void appendLine(char* out, size_t cap, size_t& len, const char* s) {
    appendText(out, cap, len, s);
    appendText(out, cap, len, "\n");
}

void formatUuid(BLEUUID uuid, char* out, size_t cap) {
    if (cap == 0) return;
    String s = uuid.toString();
    if (s.length() == 36 && s.substring(8) == "-0000-1000-8000-00805f9b34fb") {
        if (uuid.bitSize() == 16) snprintf(out, cap, "%s", s.substring(4, 8).c_str());
        else if (uuid.bitSize() == 32) snprintf(out, cap, "%s", s.substring(0, 8).c_str());
        else snprintf(out, cap, "%s", s.c_str());
    } else {
        snprintf(out, cap, "%s", s.c_str());
    }
}

void formatValue(const uint8_t* data, uint16_t n, char* out, size_t cap) {
    size_t pos = 0;
    const size_t lim = n > 24 ? 24 : n;
    for (size_t i = 0; i < lim && pos + 4 < cap; i++) {
        pos += (size_t)snprintf(out + pos, cap - pos, "%02x ", data[i]);
    }
    if (n > lim && pos + 3 < cap) snprintf(out + pos, cap - pos, "..");
}

}  // namespace

bool gattEnumerate(uint8_t addrType, const uint8_t mac[6], char* out, size_t cap) {
    if (out == nullptr || cap == 0) return false;
    out[0] = '\0';
    size_t len = 0;

    const FieldSignal* target = find(SIG_BLE, mac);
    if (target != nullptr && target->connectable == 0) {
        appendLine(out, cap, len, "Device is advertising only");
        appendLine(out, cap, len, "It does not accept GATT connections.");
        return false;
    }
    if (blespam::isRunning()) blespam::stop();
    if (blephantom::isRunning()) blephantom::stop();
    if (g_scan != nullptr) {
        if (g_scan->isScanning()) g_scan->stop();
        g_scan->clearResults();
    }
    delay(150);

    if (g_gattClient == nullptr) {
        g_gattClient = BLEDevice::createClient();
        if (g_gattClient == nullptr) {
            appendLine(out, cap, len, "GATT client busy");
            return false;
        }
    }
    BLEClient* client = g_gattClient;

    char macStr[18];
    formatMac(mac, macStr);
    bool connected = false;
    for (int attempt = 0; attempt < 2 && !connected; attempt++) {
        const uint8_t type = attempt == 0 ? addrType : (uint8_t)(addrType ^ 1);
        BLEAddress addr(String(macStr), type);
        if (client->connect(addr, type, 6000)) {
            connected = true;
            break;
        }
        client->disconnect();
        for (int i = 0; i < 25 && client->isConnected(); i++) delay(20);
        delay(250);
    }
    if (!connected) {
        appendLine(out, cap, len, "Connect failed");
        appendLine(out, cap, len, "Device may be off, out of range, busy, or not connectable.");
        delay(100);
        return false;
    }
    appendLine(out, cap, len, "Connected");

    // NimBLE's getServices() clears old services and starts service discovery
    // on the connected link. It returns an empty map on a failed discovery.
    auto* services = client->getServices();
    const int svcCount = services != nullptr ? (int)services->size() : 0;
    bool linkUp = client->isConnected();
    bool ok = linkUp && svcCount > 0;
    bool truncated = false;
    char line[112];
    if (!linkUp) {
        ok = false;
        appendLine(out, cap, len, "Disconnected");
    } else if (svcCount == 0) {
        appendLine(out, cap, len, "Service discovery timeout");
    } else {
        snprintf(line, sizeof line, "Services: %d", svcCount);
        appendLine(out, cap, len, line);
    }

    int reads = 0;
    int readStalls = 0;
    bool canReadMore = true;
    int svcSeen = 0;
    if (linkUp && services != nullptr) {
        for (auto& kv : *services) {
            if (++svcSeen > 20) {
                truncated = true;
                break;
            }
            if (len + 96 >= cap) {
                truncated = true;
                break;
            }
            BLERemoteService* svc = kv.second;
            if (svc == nullptr) continue;
            char uuid[44];
            formatUuid(svc->getUUID(), uuid, sizeof uuid);
            snprintf(line, sizeof line, "S %s", uuid);
            appendLine(out, cap, len, line);

            auto* chars = svc->getCharacteristics();
            if (chars == nullptr) continue;
            for (auto& ckv : *chars) {
                if (!client->isConnected()) {
                    linkUp = false;
                    appendLine(out, cap, len, "Disconnected");
                    break;
                }
                if (len + 96 >= cap) {
                    truncated = true;
                    break;
                }
                BLERemoteCharacteristic* chr = ckv.second;
                if (chr == nullptr) continue;
                formatUuid(chr->getUUID(), uuid, sizeof uuid);
                const bool readable = chr->canRead();
                const bool writable = chr->canWrite() || chr->canWriteNoResponse();
                snprintf(line, sizeof line, " C %s%s%s", uuid, readable ? " R" : "",
                         writable ? " *" : "");
                appendLine(out, cap, len, line);

                if (readable && canReadMore && reads < 24) {
                    reads++;
                    String value = chr->readValue();
                    if (value.length() > 0) {
                        readStalls = 0;
                        char vbuf[80];
                        formatValue((const uint8_t*)value.c_str(), (uint16_t)value.length(), vbuf, sizeof vbuf);
                        snprintf(line, sizeof line, "  V %s", vbuf);
                        appendLine(out, cap, len, line);
                    } else if (!client->isConnected()) {
                        linkUp = false;
                        appendLine(out, cap, len, "Disconnected");
                        break;
                    } else if (++readStalls >= 2) {
                        canReadMore = false;
                    }
                }

                auto* descs = chr->getDescriptors();
                int descSeen = 0;
                if (descs != nullptr) {
                    for (auto& dkv : *descs) {
                        if (descSeen >= 12) break;
                        if (len + 96 >= cap) {
                            truncated = true;
                            break;
                        }
                        BLERemoteDescriptor* desc = dkv.second;
                        if (desc == nullptr) continue;
                        descSeen++;
                        formatUuid(desc->getUUID(), uuid, sizeof uuid);
                        snprintf(line, sizeof line, "  D %s", uuid);
                        appendLine(out, cap, len, line);
                    }
                }
                if (truncated) break;
                if (!linkUp) break;
            }
            if (truncated || !linkUp) break;
        }
    }

    if (!linkUp) ok = false;
    if (client->isConnected()) {
        client->disconnect();
        for (int i = 0; i < 100 && client->isConnected(); i++) delay(20);
    }
    delay(100);
    if (truncated) appendLine(out, cap, len, "...");
    appendLine(out, cap, len, ok ? "Done" : "Failed");
    return ok;
}
}  // namespace radio
