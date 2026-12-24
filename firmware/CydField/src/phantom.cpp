#include "phantom.h"

#include <Arduino.h>
#include <DNSServer.h>
#include <Preferences.h>
#include <WebServer.h>
#include <WiFi.h>
#include <esp_wifi.h>
#include <stdio.h>
#include <string.h>

#include "board.h"
#include "radio.h"
#include "storage.h"

namespace {
DNSServer g_dns;
WebServer g_web(80);
bool g_active = false;
bool g_started = false;
uint32_t g_hits = 0;
char g_ssid[33] = "IntelGo-Phantom";
uint8_t g_bssid[6] = {0x02, 0x49, 0x47, 0x50, 0x48, 0x4E};  // local test address
char g_title[33] = "Signal IntelGo Phantom";
char g_body[160] = "Phantom honeypot test access point. This page is local to the device.";
char g_page[1024];

constexpr int MAX_PCLIENTS = 8;
phantom::Client g_clients[MAX_PCLIENTS];
uint32_t g_firstMs[MAX_PCLIENTS];
int g_clientCount = 0;
uint32_t g_lastPoll = 0;

void buildPage() {
    // A page on the microSD card overrides the built-in landing page.
    if (storage::readPortalPage(g_page, sizeof g_page)) return;
    snprintf(g_page, sizeof g_page,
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
    g_web.send(200, "text/html", g_page);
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
    buildPage();
    WiFi.onEvent(onWifiEvent);
}

bool start() {
    if (g_active) return true;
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
    const IPAddress ip = WiFi.softAPIP();
    g_dns.setErrorReplyCode(DNSReplyCode::NoError);
    g_dns.start(53, "*", ip);
    g_web.on("/", handleRoot);
    g_web.onNotFound(handleRoot);
    g_web.begin();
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
    g_web.stop();
    g_dns.stop();
    WiFi.softAPdisconnect(true);
    WiFi.mode(WIFI_STA);
    WiFi.disconnect();
    g_active = false;
    g_clientCount = 0;
}

bool active() { return g_active; }

void poll() {
    if (!g_active) return;
    g_dns.processNextRequest();
    g_web.handleClient();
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
