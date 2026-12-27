#include "phantom.h"

#include <Arduino.h>
#include <Preferences.h>
#include <WebServer.h>
#include <WiFi.h>
#include <WiFiUdp.h>
#include <esp_wifi.h>
#include <stdio.h>
#include <string.h>

#include "board.h"
#include "radio.h"
#include "storage.h"

namespace {
WiFiUDP* g_dnsUdp = nullptr;
uint8_t* g_dnsReq = nullptr;
uint8_t* g_dnsOut = nullptr;
WebServer* g_web = nullptr;
bool g_active = false;
bool g_started = false;
uint32_t g_hits = 0;
char g_ssid[33] = "IntelGo-Phantom";
uint8_t g_bssid[6] = {0x02, 0x49, 0x47, 0x50, 0x48, 0x4E};  // local test address
char g_title[33] = "Signal IntelGo Phantom";
char g_body[160] = "Phantom honeypot test access point. This page is local to the device.";
char* g_page = nullptr;  // allocated only while the honeypot is active

constexpr int MAX_PCLIENTS = 8;
phantom::Client g_clients[MAX_PCLIENTS];
uint32_t g_firstMs[MAX_PCLIENTS];
int g_clientCount = 0;
uint32_t g_lastPoll = 0;

void buildPage() {
    if (g_page == nullptr) return;
    // A page on the microSD card overrides the built-in landing page.
    if (storage::readPortalPage(g_page, 1024)) return;
    snprintf(g_page, 1024,
             "<!doctype html><html><head><meta charset=utf-8>"
             "<meta name=viewport content='width=device-width,initial-scale=1'>"
             "<title>%s</title><style>body{font-family:sans-serif;background:#081018;color:#fff;"
             "padding:28px}h1{color:#07ffff}p{color:#9cf3ff}</style></head><body>"
             "<h1>%s</h1><p>%s</p>"
             "<p>No data is read, stored or logged.</p>"
             "</body></html>",
             g_title, g_title, g_body);
}

void savePrefs() {
    Preferences p;
    if (!p.begin("phantom", false)) return;
    p.putString("ssid", g_ssid);
    p.putBytes("bssid", g_bssid, 6);
    p.putString("title", g_title);
    p.putString("body", g_body);
    p.end();
}

void loadPrefs() {
    Preferences p;
    if (!p.begin("phantom", true)) return;
    String s = p.getString("ssid", g_ssid);
    strncpy(g_ssid, s.c_str(), sizeof g_ssid - 1);
    g_ssid[sizeof g_ssid - 1] = '\0';
    if (p.getBytesLength("bssid") == 6) p.getBytes("bssid", g_bssid, 6);
    String t = p.getString("title", g_title);
    strncpy(g_title, t.c_str(), sizeof g_title - 1);
    g_title[sizeof g_title - 1] = '\0';
    String b = p.getString("body", g_body);
    strncpy(g_body, b.c_str(), sizeof g_body - 1);
    g_body[sizeof g_body - 1] = '\0';
    p.end();
}

void onWifiEvent(WiFiEvent_t event) {
    if (event == ARDUINO_EVENT_WIFI_AP_STACONNECTED) g_hits++;
}

void handleRoot() {
    if (g_web != nullptr && g_page != nullptr) g_web->send(200, "text/html", g_page);
}

uint16_t dnsRd16(const uint8_t* p) { return (uint16_t)((p[0] << 8) | p[1]); }
void dnsWr16(uint8_t* p, uint16_t v) {
    p[0] = (uint8_t)(v >> 8);
    p[1] = (uint8_t)(v & 0xFF);
}

// Small captive DNS responder on UDP 53. It answers A/ANY queries with the AP
// address and sends an empty NOERROR reply for other types. Unlike DNSServer
// it does not start a permanent AsyncUDP task, so the heap comes back after
// the honeypot stops.
void pollDns() {
    if (g_dnsUdp == nullptr || g_dnsReq == nullptr || g_dnsOut == nullptr) return;
    uint8_t* const req = g_dnsReq;
    uint8_t* const out = g_dnsOut;
    const int len = g_dnsUdp->parsePacket();
    if (len <= 0) return;
    int n = len;
    if (n > 512) n = 512;
    n = g_dnsUdp->read(req, n);
    if (n < 12) return;
    if (req[2] & 0x80) return;  // response packet, not a query
    if (dnsRd16(req + 4) == 0) return;
    int off = 12;
    while (off < n && req[off] != 0) {
        if (req[off] & 0xC0) {
            off += 2;
            break;
        }
        off += 1 + req[off];
    }
    if (off >= n) return;
    off++;  // skip the root label
    if (off + 4 > n) return;
    const uint16_t qtype = dnsRd16(req + off);
    const int qend = off + 4;
    if (qend > 512) return;
    memcpy(out, req, (size_t)qend);
    dnsWr16(out + 2, 0x8180);  // standard response, recursion available, NOERROR
    int pos = qend;
    int answers = 0;
    if (qtype == 1 || qtype == 255) {  // A or ANY
        out[pos++] = 0xC0;  // pointer to the question name
        out[pos++] = 0x0C;
        dnsWr16(out + pos, 1);  // type A
        pos += 2;
        dnsWr16(out + pos, 1);  // class IN
        pos += 2;
        out[pos++] = 0;
        out[pos++] = 0;
        out[pos++] = 0;
        out[pos++] = 60;  // TTL 60 s
        dnsWr16(out + pos, 4);
        pos += 2;
        const IPAddress ip = WiFi.softAPIP();
        out[pos++] = ip[0];
        out[pos++] = ip[1];
        out[pos++] = ip[2];
        out[pos++] = ip[3];
        answers = 1;
    }
    dnsWr16(out + 4, (uint16_t)1);  // QDCOUNT
    dnsWr16(out + 6, (uint16_t)answers);
    dnsWr16(out + 8, 0);
    dnsWr16(out + 10, 0);
    g_dnsUdp->beginPacket(g_dnsUdp->remoteIP(), g_dnsUdp->remotePort());
    g_dnsUdp->write(out, (size_t)pos);
    g_dnsUdp->endPacket();
}

void updateClients() {
    wifi_sta_list_t list;
    memset(&list, 0, sizeof list);
    if (esp_wifi_ap_get_sta_list(&list) != ESP_OK) return;
    const uint32_t now = millis();
    // Mark current entries as not seen this pass.
    bool seen[MAX_PCLIENTS] = {false};
    int nextCount = 0;
    for (int i = 0; i < list.num; i++) {
        const uint8_t* mac = list.sta[i].mac;
        int slot = -1;
        for (int j = 0; j < g_clientCount; j++) {
            if (memcmp(g_clients[j].mac, mac, 6) == 0) {
                slot = j;
                break;
            }
        }
        if (slot < 0) {
            if (g_clientCount >= MAX_PCLIENTS) continue;
            slot = g_clientCount++;
            memcpy(g_clients[slot].mac, mac, 6);
            g_firstMs[slot] = now;
        }
        seen[slot] = true;
        g_clients[slot].rssi = list.sta[i].rssi;
        g_clients[slot].dwellMs = now - g_firstMs[slot];
        if (slot >= nextCount) nextCount = slot + 1;
    }
    // Compact clients that left.
    int out = 0;
    for (int i = 0; i < g_clientCount; i++) {
        if (!seen[i]) continue;
        if (out != i) {
            g_clients[out] = g_clients[i];
            g_firstMs[out] = g_firstMs[i];
        }
        out++;
    }
    g_clientCount = out;
    (void)nextCount;
}

}  // namespace

namespace phantom {

void begin() {
    loadPrefs();
    WiFi.onEvent(onWifiEvent);
}

bool start() {
    if (g_active) return true;
    // The AP and web server need the heap that BLE holds. Stop scans and BLE
    // first; BLE starts again on demand after the AP is stopped.
    radio::abortScan();
    radio::pauseBle();
    if (g_page == nullptr) g_page = (char*)malloc(1024);
    buildPage();
    WiFi.mode(WIFI_AP);
    delay(100);
    // The AP BSSID stays in the locally administered range.
    g_bssid[0] = (uint8_t)((g_bssid[0] & 0xFE) | 0x02);
    esp_wifi_set_mac(WIFI_IF_AP, g_bssid);
    if (!WiFi.softAP(g_ssid)) return false;
    uint8_t primary = 1;
    wifi_second_chan_t second = WIFI_SECOND_CHAN_NONE;
    esp_wifi_get_channel(&primary, &second);
    radio::passiveSniffStart();
    radio::noteAp(g_bssid, g_ssid, primary, -35);
    if (g_dnsReq == nullptr) g_dnsReq = (uint8_t*)malloc(512);
    if (g_dnsOut == nullptr) g_dnsOut = (uint8_t*)malloc(512 + 16);
    if (g_dnsUdp == nullptr) g_dnsUdp = new WiFiUDP();
    if (g_dnsUdp != nullptr && g_dnsReq != nullptr && g_dnsOut != nullptr) {
        g_dnsUdp->begin(WiFi.softAPIP(), 53);
    }
    // Create the web server for each session, then delete it on stop so the
    // BLE stack gets the full boot heap back after the honeypot ends.
    if (g_web == nullptr) {
        g_web = new WebServer(80);
        if (g_web != nullptr) {
            g_web->on("/", handleRoot);
            g_web->onNotFound(handleRoot);
            g_web->begin();
        }
    }
    g_hits = 0;
    g_clientCount = 0;
    memset(g_clients, 0, sizeof g_clients);
    memset(g_firstMs, 0, sizeof g_firstMs);
    g_lastPoll = millis();
    g_active = true;
    return true;
}

void stop() {
    if (!g_active) return;
    radio::passiveSniffStop();
    if (g_web != nullptr) {
        g_web->stop();
        delete g_web;
        g_web = nullptr;
    }
    if (g_dnsUdp != nullptr) {
        g_dnsUdp->stop();
        delete g_dnsUdp;
        g_dnsUdp = nullptr;
    }
    free(g_dnsReq);
    g_dnsReq = nullptr;
    free(g_dnsOut);
    g_dnsOut = nullptr;
    free(g_page);
    g_page = nullptr;
    WiFi.softAPdisconnect(true);
    // Drop the AP driver state fully, then return to station mode for scans.
    WiFi.mode(WIFI_OFF);
    delay(50);
    WiFi.mode(WIFI_STA);
    WiFi.disconnect();
    g_active = false;
    g_clientCount = 0;
}

bool active() { return g_active; }

void poll() {
    if (!g_active) return;
    pollDns();
    if (g_web != nullptr) g_web->handleClient();
    const uint32_t now = millis();
    if (now - g_lastPoll >= 500) {
        g_lastPoll = now;
        updateClients();
    }
}

uint32_t hits() { return g_hits; }
int clientCount() { return g_clientCount; }
const Client* clientAt(int index) {
    if (index < 0 || index >= g_clientCount) return nullptr;
    return &g_clients[index];
}

const char* ssid() { return g_ssid; }
const uint8_t* bssid() { return g_bssid; }
void setSsid(const char* name) {
    if (name == nullptr || name[0] == '\0') return;
    const bool restart = g_active && strcmp(g_ssid, name) != 0;
    strncpy(g_ssid, name, sizeof g_ssid - 1);
    g_ssid[sizeof g_ssid - 1] = '\0';
    savePrefs();
    if (restart) {
        stop();
        start();
    }
}
void setBssid(const uint8_t mac[6]) {
    if (mac == nullptr) return;
    uint8_t next[6];
    memcpy(next, mac, 6);
    next[0] = (uint8_t)((next[0] & 0xFE) | 0x02);
    const bool restart = g_active && memcmp(g_bssid, next, 6) != 0;
    memcpy(g_bssid, next, 6);
    savePrefs();
    if (restart) {
        stop();
        start();
    }
}
void formatBssid(char out[18]) { radio::formatMac(g_bssid, out); }
const char* portalTitle() { return g_title; }
void setPortalTitle(const char* title) {
    if (title == nullptr || title[0] == '\0') return;
    strncpy(g_title, title, sizeof g_title - 1);
    g_title[sizeof g_title - 1] = '\0';
    buildPage();
    savePrefs();
}

const char* portalBody() { return g_body; }
void setPortalBody(const char* text) {
    if (text == nullptr || text[0] == '\0') return;
    strncpy(g_body, text, sizeof g_body - 1);
    g_body[sizeof g_body - 1] = '\0';
    buildPage();
    savePrefs();
}

void cycleSsid() {
    static const char* const kNames[] = {"Free_WiFi", "Guest_WiFi", "CoffeeShop",
                                         "Airport_WiFi", "Hotel_Guest", "IntelGo-Phantom"};
    int cur = -1;
    for (int i = 0; i < 6; i++) {
        if (strcmp(g_ssid, kNames[i]) == 0) cur = i;
    }
    setSsid(kNames[(cur + 1) % 6]);
}

void cycleBssid() {
    static const uint8_t kBssids[][6] = {
        {0x02, 0x49, 0x47, 0x50, 0x48, 0x4E}, {0x02, 0x11, 0x22, 0x33, 0x44, 0x55},
        {0x06, 0x47, 0x68, 0x6F, 0x73, 0x74}, {0x0A, 0x12, 0x34, 0x56, 0x78, 0x9A},
        {0x0E, 0x00, 0x5E, 0xED, 0x0A, 0x01},
    };
    int cur = -1;
    for (int i = 0; i < 5; i++) {
        if (memcmp(g_bssid, kBssids[i], 6) == 0) cur = i;
    }
    setBssid(kBssids[(cur + 1) % 5]);
}

void cycleTitle() {
    static const char* const kTitles[] = {"Signal IntelGo Phantom", "Free Wi-Fi", "Guest Network",
                                         "Welcome", "Sign in to continue"};
    int cur = -1;
    for (int i = 0; i < 5; i++) {
        if (strcmp(g_title, kTitles[i]) == 0) cur = i;
    }
    setPortalTitle(kTitles[(cur + 1) % 5]);
}

}  // namespace phantom
