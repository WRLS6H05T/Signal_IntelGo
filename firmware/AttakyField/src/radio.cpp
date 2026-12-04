#include "radio.h"

#include <Arduino.h>
#include <BLEAdvertisedDevice.h>
#include <BLEDevice.h>
#include <BLEScan.h>
#include <WiFi.h>
#include <esp_arduino_version.h>
#include <stdio.h>
#include <string.h>

#include "identity.h"

namespace {

FieldSignal g_table[MAX_SIGNALS];
int g_count = 0;
uint32_t g_stamp = 0;
// Counts finished sweeps, not started ones: a dump carries whatever the table
// looks like right now, so it may only be sent once a sweep has merged into it.
uint32_t g_done = 0;
int g_order[MAX_SIGNALS];
int g_orderCount = 0;

FieldSignal* find(uint8_t type, const uint8_t mac[6]) {
    for (int i = 0; i < g_count; i++) {
        if (g_table[i].type == type && memcmp(g_table[i].mac, mac, 6) == 0) return &g_table[i];
    }
    return nullptr;
}

FieldSignal* acquire(uint8_t type, const uint8_t mac[6]) {
    FieldSignal* s = find(type, mac);
    if (s != nullptr) return s;
    if (g_count >= MAX_SIGNALS) return nullptr;
    s = &g_table[g_count++];
    *s = FieldSignal();
    s->type = type;
    memcpy(s->mac, mac, 6);
    return s;
}

void copyInto(char* dst, size_t cap, const char* src) {
    if (src == nullptr) src = "";
    strncpy(dst, src, cap - 1);
    dst[cap - 1] = '\0';
}

/** Drops entries nobody has heard for [SIGNAL_STALE_MS] and compacts the table. */
void prune(uint32_t now) {
    int out = 0;
    for (int i = 0; i < g_count; i++) {
        if (now - g_table[i].lastMs > SIGNAL_STALE_MS) continue;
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
        const String addr = dev.getAddress().toString();  // aa:bb:cc:dd:ee:ff
        unsigned m[6] = {0};
        if (sscanf(addr.c_str(), "%02x:%02x:%02x:%02x:%02x:%02x", &m[0], &m[1], &m[2], &m[3],
                   &m[4], &m[5]) != 6) {
            return;
        }
        uint8_t mac[6];
        for (int i = 0; i < 6; i++) mac[i] = (uint8_t)m[i];

        FieldSignal* s = hear(SIG_BLE, mac, (int8_t)dev.getRSSI(), millis());
        if (s == nullptr) return;

        if (dev.haveName()) copyInto(s->name, sizeof s->name, dev.getName().c_str());
        s->addrType = dev.getAddressType();  // 0 public, 1 random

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

        const identity::Id id =
            identity::resolve(s->name, s->company, uuids, uuidCount, mac, s->addrType);
        copyInto(s->vendor, sizeof s->vendor, id.vendor);
        copyInto(s->kind, sizeof s->kind, id.kind);
    }
};

AdvSink g_sink;
BLEScan* g_scan = nullptr;

}  // namespace

namespace radio {

void begin() {
    // Both radios are initialised here, once. The sweep functions only start
    // and stop them, so a failed Wi-Fi scan never leaves BLE un-booted.
    BLEDevice::init("SIG-FIELD");
    g_scan = BLEDevice::getScan();
    g_scan->setAdvertisedDeviceCallbacks(&g_sink, false);
    g_scan->setActiveScan(true);  // scan responses carry the name
    g_scan->setInterval(100);
    g_scan->setWindow(99);

    WiFi.persistent(false);
    WiFi.mode(WIFI_STA);
    WiFi.disconnect();
}

int wifiSweep() {
    const uint32_t now = millis();
    g_stamp++;
    prune(now);

    // Blocking on purpose: the app's `scanap` verb is answered with the sweep
    // that verb asked for, not with whatever the last cycle happened to hear.
    // 120 ms per channel keeps a 13-channel sweep near a second.
    const int n = WiFi.scanNetworks(false, true, false, 120);
    for (int i = 0; i < n; i++) {
        const uint8_t* bssid = WiFi.BSSID(i);
        if (bssid == nullptr) continue;
        FieldSignal* s = hear(SIG_WIFI, bssid, (int8_t)WiFi.RSSI(i), millis());
        if (s == nullptr) continue;
        copyInto(s->name, sizeof s->name, WiFi.SSID(i).c_str());
        s->channel = WiFi.channel(i);
        s->auth = (uint8_t)WiFi.encryptionType(i);
        s->vendor[0] = '\0';
        s->kind[0] = '\0';
    }
    WiFi.scanDelete();
    g_done++;
    return wifiCount();
}

int bleSweep(uint32_t ms) {
    if (g_scan == nullptr) return 0;
    const uint32_t now = millis();
    g_stamp++;
    prune(now);

    g_scan->clearResults();
    // A zero duration means "until stopped": the window is ours to choose, and
    // the core loop keeps drawing between this call and the stop.
    g_scan->start(0, true);
    delay(ms);
    g_scan->stop();
    g_done++;
    return bleCount();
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

void sortFor(int filter) {
    g_orderCount = 0;
    for (int i = 0; i < g_count; i++) {
        if (filter == 1 && g_table[i].type != SIG_WIFI) continue;
        if (filter == 2 && g_table[i].type != SIG_BLE) continue;
        g_order[g_orderCount++] = i;
    }
    // Insertion sort: the table is small and nearly sorted between sweeps,
    // which makes this cheaper than a library sort and keeps the code obvious.
    for (int i = 1; i < g_orderCount; i++) {
        const int key = g_order[i];
        int j = i - 1;
        while (j >= 0 && g_table[g_order[j]].rssi < g_table[key].rssi) {
            g_order[j + 1] = g_order[j];
            j--;
        }
        g_order[j + 1] = key;
    }
}

int orderCount() { return g_orderCount; }

const FieldSignal* at(int index) {
    if (index < 0 || index >= g_orderCount) return nullptr;
    return &g_table[g_order[index]];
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

uint32_t sweepSerial() { return g_done; }

void formatMac(const uint8_t mac[6], char out[18]) {
    snprintf(out, 18, "%02X:%02X:%02X:%02X:%02X:%02X", mac[0], mac[1], mac[2], mac[3], mac[4],
             mac[5]);
}

}  // namespace radio
