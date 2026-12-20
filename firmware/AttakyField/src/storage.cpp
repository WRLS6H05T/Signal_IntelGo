#include "storage.h"

#include <Arduino.h>
#include <SPI.h>
#include <SD.h>
#include <stdio.h>
#include <string.h>

#include "board.h"
#include "radio.h"

namespace {
// Expand Media I/O microSD on its own SPI bus (FSPI), separate from the
// display which TFT_eSPI drives on HSPI.
SPIClass g_sdSpi(FSPI);
bool g_tried = false;
bool g_mounted = false;

bool mount() {
    if (g_mounted) return true;
    if (g_tried) return false;
    g_tried = true;
    g_sdSpi.begin(PIN_SD_SCK, PIN_SD_MISO, PIN_SD_MOSI, PIN_SD_CS);
    g_mounted = SD.begin(PIN_SD_CS, g_sdSpi, 20000000);
    return g_mounted;
}

void csvText(File& f, const char* s) {
    if (s == nullptr) s = "";
    bool quote = false;
    for (const char* p = s; *p; p++) {
        if (*p == ',' || *p == '"' || *p == '\n' || *p == '\r') {
            quote = true;
            break;
        }
    }
    if (!quote) {
        f.print(s);
        return;
    }
    f.write('"');
    for (const char* p = s; *p; p++) {
        if (*p == '"') f.write('"');
        f.write((uint8_t)*p);
    }
    f.write('"');
}

void setMsg(char* msg, size_t cap, const char* text) {
    if (msg == nullptr || cap == 0) return;
    strncpy(msg, text, cap - 1);
    msg[cap - 1] = '\0';
}

int writeAps() {
    File f = SD.open("/wg_recon_aps.csv", FILE_WRITE);
    if (!f) return 0;
    f.print("mac,rssi,channel,auth,suite,pmf,wps,vendor,ssid,seen\r\n");
    radio::sortFor(3);
    int count = 0;
    for (int i = 0; i < radio::orderCount(); i++) {
        const FieldSignal* s = radio::at(i);
        if (s == nullptr) continue;
        char mac[18];
        radio::formatMac(s->mac, mac);
        f.print(mac);
        f.printf(",%d,%u,", (int)s->rssi, (unsigned)s->channel);
        csvText(f, radio::authLabel(s->auth));
        f.print(",");
        csvText(f, radio::authSuiteLabel(s));
        f.printf(",%u,%u,", (unsigned)(s->pmf & 3), (unsigned)(s->wps & 7));
        csvText(f, s->vendor);
        f.print(",");
        csvText(f, s->name);
        f.printf(",%lu\r\n", (unsigned long)s->seen);
        count++;
    }
    f.close();
    return count;
}

int writeClients() {
    File f = SD.open("/wg_recon_clients.csv", FILE_WRITE);
    if (!f) return 0;
    f.print("mac,rssi,channel,vendor,probes,frames,seen,ap,ssid\r\n");
    radio::sortFor(4);
    int count = 0;
    for (int i = 0; i < radio::orderCount(); i++) {
        const FieldSignal* s = radio::at(i);
        if (s == nullptr) continue;
        char mac[18];
        radio::formatMac(s->mac, mac);
        f.print(mac);
        f.printf(",%d,%u,", (int)s->rssi, (unsigned)s->channel);
        csvText(f, s->vendor);
        f.printf(",%u,%u,%lu,", (unsigned)s->probes, (unsigned)s->frames, (unsigned long)s->seen);
        const FieldSignal* ap = radio::apForClient(s);
        if (ap != nullptr) {
            if (ap->name[0] != '\0') csvText(f, ap->name);
            else {
                char amac[18];
                radio::formatMac(ap->mac, amac);
                csvText(f, amac);
            }
        }
        f.print(",");
        csvText(f, s->name);
        f.print("\r\n");
        count++;
    }
    f.close();
    return count;
}

int writeBle() {
    File f = SD.open("/wg_recon_ble.csv", FILE_WRITE);
    if (!f) return 0;
    f.print("mac,rssi,name,vendor,kind,addrType,connectable,company,seen\r\n");
    radio::sortFor(2);
    int count = 0;
    for (int i = 0; i < radio::orderCount(); i++) {
        const FieldSignal* s = radio::at(i);
        if (s == nullptr) continue;
        char mac[18];
        radio::formatMac(s->mac, mac);
        f.print(mac);
        f.printf(",%d,", (int)s->rssi);
        csvText(f, s->name);
        f.print(",");
        csvText(f, s->vendor);
        f.print(",");
        csvText(f, s->kind);
        f.printf(",%s,%s,%u,%lu\r\n", s->addrType == 0 ? "public" : "random",
                 s->connectable ? "yes" : "no", (unsigned)s->company,
                 (unsigned long)s->seen);
        count++;
    }
    f.close();
    return count;
}

}  // namespace

namespace storage {

bool sdReady() { return mount(); }

bool saveApsCsv(char* msg, size_t cap) {
    if (!mount()) {
        setMsg(msg, cap, "no SD card");
        return false;
    }
    const int n = writeAps();
    char b[40];
    snprintf(b, sizeof b, "saved %d APs", n);
    setMsg(msg, cap, b);
    return true;
}

bool saveClientsCsv(char* msg, size_t cap) {
    if (!mount()) {
        setMsg(msg, cap, "no SD card");
        return false;
    }
    const int n = writeClients();
    char b[40];
    snprintf(b, sizeof b, "saved %d clients", n);
    setMsg(msg, cap, b);
    return true;
}

bool saveBleCsv(char* msg, size_t cap) {
    if (!mount()) {
        setMsg(msg, cap, "no SD card");
        return false;
    }
    const int n = writeBle();
    char b[40];
    snprintf(b, sizeof b, "saved %d BLE", n);
    setMsg(msg, cap, b);
    return true;
}

bool saveAllCsv(char* msg, size_t cap) {
    if (!mount()) {
        setMsg(msg, cap, "no SD card");
        return false;
    }
    const int a = writeAps();
    const int c = writeClients();
    const int b = writeBle();
    char t[48];
    snprintf(t, sizeof t, "CSV %d AP %d cli %d BLE", a, c, b);
    setMsg(msg, cap, t);
    return true;
}

bool readPortalPage(char* out, size_t cap) {
    if (out == nullptr || cap < 2) return false;
    out[0] = '\0';
    if (!mount()) return false;
    File f = SD.open("/wg_portal.html", FILE_READ);
    if (!f) return false;
    const size_t n = f.readBytes(out, cap - 1);
    f.close();
    out[n] = '\0';
    return n > 0;
}

}  // namespace storage
