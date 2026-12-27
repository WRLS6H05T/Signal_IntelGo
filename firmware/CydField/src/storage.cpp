#include "storage.h"

#include <Arduino.h>
#include <SPI.h>
#include <SD.h>
#include <stdio.h>
#include <string.h>

#include "board.h"
#include "radio.h"

namespace {
SPIClass g_sdSpi(VSPI);
bool g_probed = false;
bool g_present = false;
bool g_mounted = false;
bool g_useSuspended = false;
int g_useDepth = 0;
char g_cachedLabel[24] = "not found";
char g_portalPage[1024] = {0};
size_t g_portalLen = 0;

void setCardLabel() {
    if (!g_mounted) {
        strcpy(g_cachedLabel, "not found");
        return;
    }
    const uint64_t mb = SD.cardSize() / (1024ULL * 1024ULL);
    if (mb >= 1000ULL) snprintf(g_cachedLabel, sizeof g_cachedLabel, "mounted %.1fG", (double)mb / 1024.0);
    else snprintf(g_cachedLabel, sizeof g_cachedLabel, "mounted %lluM", (unsigned long long)mb);
}

bool mountRaw() {
    g_sdSpi.begin(PIN_SD_SCK, PIN_SD_MISO, PIN_SD_MOSI, PIN_SD_CS);
    // Some cards do not answer at 20 MHz; try a slower clock before giving up.
    static const uint32_t kSpeeds[] = {4000000UL, 1000000UL, 20000000UL};
    for (uint8_t i = 0; i < sizeof(kSpeeds) / sizeof(kSpeeds[0]); i++) {
        if (SD.begin(PIN_SD_CS, g_sdSpi, kSpeeds[i])) {
            g_mounted = true;
            return true;
        }
        SD.end();
        delay(20);
    }
    g_sdSpi.end();
    return false;
}

void unmountRaw() {
    if (g_mounted) {
        SD.end();
        g_mounted = false;
    }
    g_sdSpi.end();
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
    if (SD.exists("/wg_recon_aps.csv")) SD.remove("/wg_recon_aps.csv");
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
    if (SD.exists("/wg_recon_clients.csv")) SD.remove("/wg_recon_clients.csv");
    File f = SD.open("/wg_recon_clients.csv", FILE_WRITE);
    if (!f) return 0;
    f.print("mac,rssi,channel,vendor,hostname,type,ip,dhcp_fp,dhcp_vendor,mac_type,probes,frames,data_frames,tx_frames,tx_bytes,rx_frames,rx_bytes,seen,ap,ssid\r\n");
    radio::sortFor(4);
    int count = 0;
    for (int i = 0; i < radio::orderCount(); i++) {
        const FieldSignal* s = radio::at(i);
        if (s == nullptr) continue;
        char mac[18];
        radio::formatMac(s->mac, mac);
        f.print(mac);
        const ClientInfo* ci = radio::clientInfo(s);
        char fp[48] = {0};
        char ip[16] = {0};
        if (ci != nullptr) {
            radio::formatClientFp(ci, fp, sizeof fp);
            radio::formatClientIp(ci, ip, sizeof ip);
        }
        const uint32_t txF = ci != nullptr ? ci->txFrames : 0;
        const uint32_t rxF = ci != nullptr ? ci->rxFrames : 0;
        const uint32_t txB = ci != nullptr ? ci->txBytes : 0;
        const uint32_t rxB = ci != nullptr ? ci->rxBytes : 0;
        f.printf(",%d,%u,", (int)s->rssi, (unsigned)s->channel);
        csvText(f, s->vendor);
        f.print(",");
        csvText(f, ci != nullptr ? ci->hostname : "");
        f.print(",");
        csvText(f, (ci != nullptr && ci->dhcpSeen) ? radio::clientTypeName(ci->dhcpType) : "");
        f.print(",");
        csvText(f, ip);
        f.print(",");
        csvText(f, fp);
        f.print(",");
        csvText(f, ci != nullptr ? ci->dhcpVendor : "");
        f.printf(",%s,%lu,%lu,%lu,%lu,%lu,%lu,%lu,%lu,",
                 (s->mac[0] & 0x02) != 0 ? "random-per-network" : "public",
                 (unsigned long)s->probes, (unsigned long)s->frames,
                 (unsigned long)(txF + rxF), (unsigned long)txF,
                 (unsigned long)txB, (unsigned long)rxF,
                 (unsigned long)rxB, (unsigned long)s->seen);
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
    if (SD.exists("/wg_recon_ble.csv")) SD.remove("/wg_recon_ble.csv");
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

void begin() {
    if (g_probed) return;
    g_probed = true;
    if (mountRaw()) {
        g_present = true;
        setCardLabel();
        // Cache the optional captive portal page now, while the radio is off.
        File f = SD.open("/wg_portal.html", FILE_READ);
        if (f) {
            g_portalLen = f.readBytes(g_portalPage, sizeof(g_portalPage) - 1);
            f.close();
            g_portalPage[g_portalLen] = '\0';
        }
    }
    unmountRaw();
}

bool sdReady() { return g_present; }

const char* sdLabel() { return g_cachedLabel; }

bool beginUse() {
    if (g_useDepth > 0) {
        g_useDepth++;
        return g_mounted;
    }
    g_useDepth = 1;
    if (!g_mounted) {
        // The card needs about 30 KiB of heap. The running radio leaves less
        // than that, so park BLE first and restart it after the card is closed.
        if (ESP.getFreeHeap() < 45000UL) {
            radio::suspendForSdr();
            g_useSuspended = true;
            delay(20);
        }
        if (!mountRaw()) {
            if (g_useSuspended) {
                radio::begin();
                g_useSuspended = false;
            }
            g_useDepth = 0;
            return false;
        }
    }
    return true;
}

void endUse() {
    if (g_useDepth <= 0) return;
    if (--g_useDepth > 0) return;
    unmountRaw();
    if (g_useSuspended) {
        radio::begin();
        g_useSuspended = false;
    }
}

void powerOff() {
    g_useDepth = 0;
    unmountRaw();
    if (g_useSuspended) {
        radio::begin();
        g_useSuspended = false;
    }
}

bool saveApsCsv(char* msg, size_t cap) {
    if (!beginUse()) {
        setMsg(msg, cap, "no SD card");
        return false;
    }
    const int n = writeAps();
    endUse();
    char b[40];
    snprintf(b, sizeof b, "saved %d APs", n);
    setMsg(msg, cap, b);
    return true;
}

bool saveClientsCsv(char* msg, size_t cap) {
    if (!beginUse()) {
        setMsg(msg, cap, "no SD card");
        return false;
    }
    const int n = writeClients();
    endUse();
    char b[40];
    snprintf(b, sizeof b, "saved %d clients", n);
    setMsg(msg, cap, b);
    return true;
}

bool saveBleCsv(char* msg, size_t cap) {
    if (!beginUse()) {
        setMsg(msg, cap, "no SD card");
        return false;
    }
    const int n = writeBle();
    endUse();
    char b[40];
    snprintf(b, sizeof b, "saved %d BLE", n);
    setMsg(msg, cap, b);
    return true;
}

bool saveAllCsv(char* msg, size_t cap) {
    if (!beginUse()) {
        setMsg(msg, cap, "no SD card");
        return false;
    }
    const int a = writeAps();
    const int c = writeClients();
    const int b = writeBle();
    endUse();
    char t[48];
    snprintf(t, sizeof t, "CSV %d AP %d cli %d BLE", a, c, b);
    setMsg(msg, cap, t);
    return true;
}

bool readPortalPage(char* out, size_t cap) {
    if (out == nullptr || cap < 2) return false;
    out[0] = '\0';
    if (g_portalLen == 0) return false;
    size_t n = g_portalLen < cap - 1 ? g_portalLen : cap - 1;
    memcpy(out, g_portalPage, n);
    out[n] = '\0';
    return n > 0;
}

}  // namespace storage
