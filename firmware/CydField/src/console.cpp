#include "console.h"

#include <Arduino.h>
#include <stdio.h>
#include <string.h>

#include "board.h"
#include "blephantom.h"
#include "blespam.h"
#include "hw.h"
#include "phantom.h"
#include "radio.h"
#include "sdr.h"
#include "storage.h"

namespace {

char g_line[64];
uint8_t g_len = 0;
char g_lastVerb[10] = {0};
bool g_hostSeen = false;

// One sweep's listing is capped so the app's poll window has room for both
// halves. The count still reports everything the sweep heard.
constexpr int MAX_LINES = 24;

bool known(const char* line) {
    static const char* const kVerbs[] = {"status", "gps",    "scanap", "scan",  "ap",
                                         "blescan", "bledetect", "ble", "stopscan",
                                         "clientscan", "dump", "help", "?", "reboot",
                                         "survey", "security", "probes", "channels",
                                         "alerts", "csv", "phantom", "pcap", "hex",
                                         "sort", "batt", "blephantom"};
    if (strncmp(line, "gatten", 6) == 0 && (line[6] == '\0' || line[6] == ' ')) return true;
    if (strncmp(line, "blephantom", 10) == 0 && (line[10] == '\0' || line[10] == ' ')) return true;
    if (strncmp(line, "phantom ", 8) == 0) return true;
    if (strncmp(line, "blespam", 7) == 0 && (line[7] == '\0' || line[7] == ' ')) return true;
    if (strncmp(line, "pcap", 4) == 0 && (line[4] == '\0' || line[4] == ' ')) return true;
    if (strncmp(line, "hex", 3) == 0 && (line[3] == '\0' || line[3] == ' ')) return true;
    if (strncmp(line, "sort", 4) == 0 && (line[4] == '\0' || line[4] == ' ')) return true;
    for (const char* v : kVerbs) {
        if (strcmp(line, v) == 0) return true;
    }
    return false;
}

void help() {
    Serial.printf("Signal IntelGo sensor field - console verbs\r\n");
    Serial.printf("  status                banner, counts, board, link\r\n");
    Serial.printf("  gps                   fix state (this board has no GNSS)\r\n");
    Serial.printf("  scanap / scan         a Wi-Fi sweep, listed\r\n");
    Serial.printf("  blescan / bledetect   a BLE sweep, listed\r\n");
    Serial.printf("  clientscan            a Wi-Fi client sweep (probe/data frames)\r\n");
    Serial.printf("  gatten [n]            GATT enumeration of BLE device n (default 0)\r\n");
    Serial.printf("  blespam [apple|ms|samsung|google|random|stop]  fake BLE advert spam\r\n");
    Serial.printf("  blephantom [on|off|run]  Ghost ESP BadBLE HID keyboard script\r\n");
    Serial.printf("  survey / security     AP auth suite, PMF and WPS survey\r\n");
    Serial.printf("  probes                probe requests by address and maker\r\n");
    Serial.printf("  channels              channel frame rates, AP count and BLE ads\r\n");
    Serial.printf("  alerts                passive anomaly monitor counters\r\n");
    Serial.printf("  csv                   write AP/client/BLE CSV to microSD\r\n");
    Serial.printf("  phantom [on|off|name X|bssid X|title X|body X]  honeypot AP + portal\r\n");
    Serial.printf("  pcap on|off           stream 802.11 radiotap pcap on USB\r\n");
    Serial.printf("  hex on|off            stream captured frames as text hex\r\n");
    Serial.printf("  sort [0-3]            sort: 0 RSSI, 1 first heard, 2 channel, 3 busy\r\n");
    Serial.printf("  batt                  battery percent and voltage\r\n");
    Serial.printf("  dump                  status and listings in one go\r\n");
    Serial.printf("  stopscan              acknowledged; sweeps are on demand\r\n");
    Serial.printf("  reboot                restart the board\r\n");
    Serial.printf("  The app and desktop link to this board over USB at 115200.\r\n");
}

/** Runs one verb. False means the line was not a verb and nothing was asked. */
bool handle(char* line) {
    while (*line == ' ') line++;
    if (strncmp(line, "SYNC ", 5) == 0) {
        sdr::hostSync(line);
        return true;
    }
    for (char* p = line; *p; p++) {
        if (*p >= 'A' && *p <= 'Z') *p = (char)(*p - 'A' + 'a');
    }

    if (!known(line)) {
        if (line[0] != '\0') Serial.printf("unknown verb: %s (try help)\r\n", line);
        Serial.flush();
        return false;
    }

    g_hostSeen = true;
    strncpy(g_lastVerb, line, sizeof g_lastVerb - 1);
    g_lastVerb[sizeof g_lastVerb - 1] = '\0';

    if (strcmp(line, "status") == 0) {
        console::statusTo(Serial);
    } else if (strcmp(line, "gps") == 0) {
        Serial.printf("GPS: not detected\r\n");
    } else if (strcmp(line, "scanap") == 0 || strcmp(line, "scan") == 0 ||
               strcmp(line, "ap") == 0) {
        if (phantom::active()) phantom::stop();
        if (radio::streamMode() != 0) radio::streamSet(0);
        radio::wifiSweep();
        console::listWifiTo(Serial);
    } else if (strcmp(line, "blescan") == 0 || strcmp(line, "bledetect") == 0 ||
               strcmp(line, "ble") == 0) {
        if (radio::streamMode() != 0) radio::streamSet(0);
        radio::bleSweep(5000);
        console::listBleTo(Serial);
    } else if (strcmp(line, "clientscan") == 0) {
        if (phantom::active()) phantom::stop();
        if (radio::streamMode() != 0) radio::streamSet(0);
        if (radio::clientScanStart()) {
            while (!radio::clientScanPoll()) delay(5);
        } else {
            Serial.printf("clientscan: busy\r\n");
        }
        console::listClientsTo(Serial);
    } else if (strcmp(line, "survey") == 0 || strcmp(line, "security") == 0) {
        console::listSurveyTo(Serial);
    } else if (strcmp(line, "probes") == 0) {
        console::listProbesTo(Serial);
    } else if (strcmp(line, "channels") == 0) {
        console::listChannelsTo(Serial);
    } else if (strcmp(line, "alerts") == 0) {
        console::listAlertsTo(Serial);
    } else if (strcmp(line, "csv") == 0) {
        char msg[48] = "";
        storage::saveAllCsv(msg, sizeof msg);
        Serial.printf("csv: %s\r\n", msg);
    } else if (strcmp(line, "batt") == 0) {
        const int pct = hw::batteryPercent();
        if (pct >= 0) Serial.printf("battery: %d%% (%d mV)\r\n", pct, hw::batteryMilliVolts());
        else Serial.printf("battery: not detected (%d mV)\r\n", hw::batteryMilliVolts());
    } else if (strncmp(line, "pcap", 4) == 0 && (line[4] == '\0' || line[4] == ' ')) {
        if (strcmp(line, "pcap off") == 0) {
            radio::streamSet(0);
            Serial.printf("pcap: off\r\n");
        } else if (strcmp(line, "pcap") == 0 || strcmp(line, "pcap on") == 0) {
            if (phantom::active()) phantom::stop();
            radio::streamSet(1);
            Serial.printf("pcap: streaming radiotap on USB, type 'pcap off' to stop\r\n");
        }
    } else if (strncmp(line, "hex", 3) == 0 && (line[3] == '\0' || line[3] == ' ')) {
        if (strcmp(line, "hex off") == 0) {
            radio::streamSet(0);
            Serial.printf("hex: off\r\n");
        } else if (strcmp(line, "hex") == 0 || strcmp(line, "hex on") == 0) {
            if (phantom::active()) phantom::stop();
            radio::streamSet(2);
            Serial.printf("hex: streaming frames, type 'hex off' to stop\r\n");
        }
    } else if (strncmp(line, "sort", 4) == 0 && (line[4] == '\0' || line[4] == ' ')) {
        int m = line[4] == ' ' ? atoi(line + 5) : (int)radio::sortMode();
        if (line[4] == ' ') radio::setSortMode((uint8_t)m);
        static const char* names[4] = {"rssi", "first", "channel", "busy"};
        Serial.printf("sort: %u (%s)\r\n", (unsigned)radio::sortMode(), names[radio::sortMode() & 3]);
    } else if (strcmp(line, "phantom") == 0 || strncmp(line, "phantom ", 8) == 0) {
        const char* arg = line[7] == ' ' ? line + 8 : "";
        if (strcmp(arg, "on") == 0) {
            if (radio::streamMode() != 0) radio::streamSet(0);
            if (blespam::isRunning()) blespam::stop();
            bool ok = phantom::start();
            Serial.printf("phantom: %s\r\n", ok ? "on" : "failed");
        } else if (strcmp(arg, "off") == 0) {
            phantom::stop();
            Serial.printf("phantom: off\r\n");
        } else if (strncmp(arg, "name ", 5) == 0 && arg[5] != '\0') {
            phantom::setSsid(arg + 5);
            Serial.printf("phantom ssid: %s\r\n", phantom::ssid());
        } else if (strncmp(arg, "title ", 6) == 0 && arg[6] != '\0') {
            phantom::setPortalTitle(arg + 6);
            Serial.printf("phantom title: %s\r\n", phantom::portalTitle());
        } else if (strncmp(arg, "body ", 5) == 0 && arg[5] != '\0') {
            phantom::setPortalBody(arg + 5);
            Serial.printf("phantom body: %s\r\n", phantom::portalBody());
        } else if (strncmp(arg, "bssid ", 6) == 0) {
            unsigned m[6] = {0};
            if (sscanf(arg + 6, "%x:%x:%x:%x:%x:%x", &m[0], &m[1], &m[2], &m[3], &m[4], &m[5]) == 6) {
                uint8_t b[6];
                for (int i = 0; i < 6; i++) b[i] = (uint8_t)m[i];
                phantom::setBssid(b);
                char out[18];
                phantom::formatBssid(out);
                Serial.printf("phantom bssid: %s\r\n", out);
            } else {
                Serial.printf("usage: phantom bssid aa:bb:cc:dd:ee:ff\r\n");
            }
        } else {
            char bmac[18];
            phantom::formatBssid(bmac);
            Serial.printf("phantom: %s  ssid=%s  bssid=%s  hits=%lu  clients=%d\r\n",
                          phantom::active() ? "on" : "off", phantom::ssid(), bmac,
                          (unsigned long)phantom::hits(), phantom::clientCount());
            Serial.printf("portal: http://192.168.4.1/  title=%s\r\n", phantom::portalTitle());
        }
    } else if (strncmp(line, "gatten", 6) == 0 && (line[6] == '\0' || line[6] == ' ')) {
        int idx = line[6] == ' ' ? atoi(line + 7) : 0;
        radio::sortFor(2);
        const FieldSignal* s = (idx >= 0 && idx < radio::orderCount()) ? radio::at(idx) : nullptr;
        if (s == nullptr) {
            Serial.printf("no BLE device at index %d\r\n", idx);
        } else {
            char mac[18];
            radio::formatMac(s->mac, mac);
            Serial.printf("GATT %s type %u\r\n", mac, (unsigned)s->addrType);
            char* buf = (char*)malloc(1536);
            if (buf == nullptr) {
                Serial.printf("GATT failed (no memory)\r\n");
            } else {
                bool ok = radio::gattEnumerate(s->addrType, s->mac, buf, 1536);
                for (char* p = buf; *p; p++) {
                    if (*p == '\n') Serial.print("\r");
                    Serial.print(*p);
                }
                Serial.printf("GATT %s\r\n", ok ? "connected" : "failed");
                free(buf);
            }
        }
    } else if (strncmp(line, "blespam", 7) == 0 && (line[7] == '\0' || line[7] == ' ')) {
        const char* arg = line[7] == ' ' ? line + 8 : "";
        if (arg[0] == '\0') {
            Serial.printf("blespam: %s  %s  %lu packets\r\n", blespam::isRunning() ? "on" : "off",
                          blespam::isRunning() ? blespam::modeName(blespam::mode()) : "-",
                          (unsigned long)blespam::packets());
        } else if (strcmp(arg, "stop") == 0 || strcmp(arg, "off") == 0) {
            blespam::stop();
            Serial.printf("blespam: off\r\n");
        } else {
            blespam::Mode m = blespam::OFF;
            if (strcmp(arg, "apple") == 0) m = blespam::APPLE;
            else if (strcmp(arg, "ms") == 0 || strcmp(arg, "microsoft") == 0) m = blespam::MICROSOFT;
            else if (strcmp(arg, "samsung") == 0) m = blespam::SAMSUNG;
            else if (strcmp(arg, "google") == 0) m = blespam::GOOGLE;
            else if (strcmp(arg, "random") == 0) m = blespam::RANDOM;
            if (m == blespam::OFF) {
                Serial.printf("usage: blespam apple|ms|samsung|google|random|stop\r\n");
            } else {
                if (phantom::active()) phantom::stop();
                if (radio::streamMode() != 0) radio::streamSet(0);
                blespam::start(m);
                Serial.printf("blespam: on (%s)\r\n", blespam::modeName(m));
            }
        }
    } else if (strcmp(line, "blephantom") == 0 || strncmp(line, "blephantom ", 11) == 0) {
        const char* arg = line[10] == ' ' ? line + 11 : "";
        if (strcmp(arg, "on") == 0 || strcmp(arg, "start") == 0) {
            if (radio::streamMode() != 0) radio::streamSet(0);
            if (blespam::isRunning()) blespam::stop();
            const bool ok = blephantom::start();
            Serial.printf("blephantom: %s\r\n", ok ? "advertising as BLE PHANTOM" : "failed");
        } else if (strcmp(arg, "off") == 0 || strcmp(arg, "stop") == 0) {
            blephantom::stop();
            Serial.printf("blephantom: off\r\n");
        } else if (strcmp(arg, "run") == 0) {
            const bool ok = blephantom::runScript();
            Serial.printf("blephantom run: %s\r\n", ok ? "started" : "not connected");
        } else {
            Serial.printf("blephantom: %s  name=BLE PHANTOM  script=%s  keys=%lu\r\n",
                          blephantom::stateLabel(), blephantom::scriptLabel(),
                          (unsigned long)blephantom::keysSent());
        }
    } else if (strcmp(line, "dump") == 0) {
        console::dumpTo(Serial);
    } else if (strcmp(line, "stopscan") == 0) {
        Serial.printf("stopscan: acknowledged, sweeps are on demand\r\n");
    } else if (strcmp(line, "help") == 0 || strcmp(line, "?") == 0) {
        help();
    } else if (strcmp(line, "reboot") == 0) {
        Serial.printf("rebooting\r\n");
        Serial.flush();
        delay(100);
        ESP.restart();
    }
    Serial.flush();
    return true;
}

}  // namespace

namespace console {

void begin() {
    Serial.setRxBufferSize(1024);
    Serial.begin(CONSOLE_BAUD);
    delay(50);
}

void resetInput() { g_len = 0; }

void banner() {
    Serial.printf("\r\nSignal IntelGo sensor field v%s (%s)\r\n", FW_VERSION, BOARD_NAME);
    Serial.printf("CYD 2.8: Wi-Fi 2.4 GHz + BLE, touchscreen, USB 115200\r\n");
    Serial.printf("console: status / gps / scanap / blescan / help\r\n\r\n");
    Serial.flush();
}

void statusTo(Print& out) {
    out.printf("Signal IntelGo sensor field v%s (%s)\r\n", FW_VERSION, BOARD_NAME);
    out.printf("APs found: %d\r\n", radio::wifiCount());
    out.printf("BLE devices: %d\r\n", radio::bleCount());
    // The CYD has no GNSS receiver. Saying so keeps the app from treating the
    // board as a position source.
    out.printf("GPS: not detected\r\n");
    out.printf("link: off\r\n");
    out.printf("board: CYD 2.8 FNK0103 (ESP32, 4MB)\r\n");
    out.printf("touch: %s\r\n", hw::touchReady() ? "ok" : "absent");
    out.printf("sd: %s\r\n", storage::sdReady() ? storage::sdLabel() : "not found");
    const int pct = hw::batteryPercent();
    if (pct >= 0) out.printf("battery: %d%% (%d mV)\r\n", pct, hw::batteryMilliVolts());
    else out.printf("battery: not detected (%d mV)\r\n", hw::batteryMilliVolts());
}

void listWifiTo(Print& out) {
    const int total = radio::wifiCount();
    out.printf("APs found: %d\r\n", total);

    radio::sortFor(3);
    const int n = radio::orderCount();
    const int show = n < MAX_LINES ? n : MAX_LINES;
    for (int i = 0; i < show; i++) {
        const FieldSignal* s = radio::at(i);
        if (s == nullptr) continue;
        char mac[18];
        radio::formatMac(s->mac, mac);
        if (s->name[0] != '\0') {
            out.printf("AP %s RSSI %d CH %u SSID=%s\r\n", mac, (int)s->rssi, (unsigned)s->channel,
                       s->name);
        } else {
            out.printf("AP %s RSSI %d CH %u\r\n", mac, (int)s->rssi, (unsigned)s->channel);
        }
    }
    if (n > show) out.printf("; %d more not listed\r\n", n - show);
}

void listBleTo(Print& out) {
    const int total = radio::bleCount();
    out.printf("BLE devices: %d\r\n", total);

    radio::sortFor(2);
    const int n = radio::orderCount();
    const int show = n < MAX_LINES ? n : MAX_LINES;
    for (int i = 0; i < show; i++) {
        const FieldSignal* s = radio::at(i);
        if (s == nullptr) continue;
        char mac[18];
        radio::formatMac(s->mac, mac);
        if (s->name[0] != '\0') {
            out.printf("BLE %s RSSI %d NAME=%s\r\n", mac, (int)s->rssi, s->name);
        } else {
            out.printf("BLE %s RSSI %d\r\n", mac, (int)s->rssi);
        }
    }
    if (n > show) out.printf("; %d more not listed\r\n", n - show);
}

void listClientsTo(Print& out) {
    const int total = radio::clientCount();
    out.printf("Wi-Fi clients: %d\r\n", total);

    radio::sortFor(4);
    const int n = radio::orderCount();
    const int show = n < MAX_LINES ? n : MAX_LINES;
    for (int i = 0; i < show; i++) {
        const FieldSignal* s = radio::at(i);
        if (s == nullptr) continue;
        char mac[18];
        radio::formatMac(s->mac, mac);
        const FieldSignal* ap = radio::apForClient(s);
        char apNote[44] = "";
        if (ap != nullptr) {
            if (ap->name[0] != '\0') {
                snprintf(apNote, sizeof apNote, " AP=%s", ap->name);
            } else {
                char amac[18];
                radio::formatMac(ap->mac, amac);
                snprintf(apNote, sizeof apNote, " AP=%s", amac);
            }
        }
        const ClientInfo* ci = radio::clientInfo(s);
        char fp[48] = {0};
        char ip[16] = {0};
        if (ci != nullptr) {
            radio::formatClientFp(ci, fp, sizeof fp);
            radio::formatClientIp(ci, ip, sizeof ip);
        }
        out.printf("CLIENT %s RSSI %d CH %u%s", mac, (int)s->rssi, (unsigned)s->channel, apNote);
        if (s->name[0] != '\0') out.printf(" SSID=%s", s->name);
        if (ci != nullptr && ci->hostname[0] != '\0') out.printf(" HOSTNAME=%s", ci->hostname);
        if (ci != nullptr && ci->dhcpSeen) out.printf(" DHCP=%s", radio::clientTypeName(ci->dhcpType));
        if (fp[0] != '\0') out.printf(" FP=%s", fp);
        if (ci != nullptr && ci->dhcpVendor[0] != '\0') out.printf(" VENDOR=%s", ci->dhcpVendor);
        if (ip[0] != '\0') out.printf(" IP=%s", ip);
        out.printf(" MAC=%s", (s->mac[0] & 0x02) != 0 ? "random-per-network" : "public");
        const uint32_t txF = ci != nullptr ? ci->txFrames : 0;
        const uint32_t rxF = ci != nullptr ? ci->rxFrames : 0;
        const uint32_t txB = ci != nullptr ? ci->txBytes : 0;
        const uint32_t rxB = ci != nullptr ? ci->rxBytes : 0;
        out.printf(" FRAMES=%lu DATA=%lu PROBES=%lu TX=%luf/%luB RX=%luf/%luB SEEN=%lux\r\n",
                   (unsigned long)s->frames, (unsigned long)(txF + rxF),
                   (unsigned long)s->probes, (unsigned long)txF, (unsigned long)txB,
                   (unsigned long)rxF, (unsigned long)rxB, (unsigned long)s->seen);
    }
    if (n > show) out.printf("; %d more not listed\r\n", n - show);
}

void listSurveyTo(Print& out) {
    out.printf("Security survey:\r\n");
    int n = 0;
    for (int i = 0; i < radio::tableCount(); i++) {
        const FieldSignal* s = radio::tableAt(i);
        if (s == nullptr || s->type != SIG_WIFI) continue;
        char mac[18];
        radio::formatMac(s->mac, mac);
        out.printf("AP %s RSSI %d CH %u AUTH=%s SUITE=%s PMF=%u WPS=%u", mac, (int)s->rssi,
                   (unsigned)s->channel, radio::authLabel(s->auth), radio::authSuiteLabel(s),
                   (unsigned)s->pmf, (unsigned)s->wps);
        if (s->name[0] != '\0') out.printf(" SSID=%s", s->name);
        out.printf("\r\n");
        n++;
        if (n >= MAX_LINES) break;
    }
    out.printf("APs surveyed: %d\r\n", n);
}

void listProbesTo(Print& out) {
    out.printf("Probe watch:\r\n");
    int n = 0;
    for (int i = 0; i < radio::tableCount(); i++) {
        const FieldSignal* s = radio::tableAt(i);
        if (s == nullptr || s->type != SIG_WIFI_CLIENT || s->probes == 0) continue;
        char mac[18];
        radio::formatMac(s->mac, mac);
        const ClientInfo* ci = radio::clientInfo(s);
        out.printf("PROBE %s RSSI %d CH %u PROBES=%lu FRAMES=%lu VENDOR=%s", mac, (int)s->rssi,
                   (unsigned)s->channel, (unsigned long)s->probes, (unsigned long)s->frames,
                   s->vendor[0] ? s->vendor : "unknown");
        if (s->name[0] != '\0') out.printf(" SSID=%s", s->name);
        if (ci != nullptr && ci->hostname[0] != '\0') out.printf(" HOSTNAME=%s", ci->hostname);
        if (ci != nullptr && ci->dhcpSeen) out.printf(" DHCP=%s", radio::clientTypeName(ci->dhcpType));
        out.printf("\r\n");
        n++;
        if (n >= MAX_LINES) break;
    }
    out.printf("Probe clients: %d\r\n", n);
}

void listChannelsTo(Print& out) {
    out.printf("Channel noise (frames/s) and APs:\r\n");
    for (int ch = 1; ch <= 13; ch++) {
        out.printf("CH %d RATE %d/s APS %d\r\n", ch, radio::channelFrameRate((uint8_t)ch),
                   radio::channelApCount((uint8_t)ch));
    }
    out.printf("BLE ads: %lu\r\n", (unsigned long)radio::bleAdvCount());
}

void listAlertsTo(Print& out) {
    out.printf("Alerts:\r\n");
    for (int i = 0; i < radio::alertCount(); i++) {
        radio::AlertInfo a;
        if (!radio::alertAt(i, a)) continue;
        out.printf("ALERT %s HITS=%u", a.name, (unsigned)a.hits);
        if (a.hits > 0) out.printf(" DETAIL=%s AGE=%lus", a.detail, (unsigned long)((millis() - a.lastMs) / 1000UL));
        out.printf("\r\n");
    }
}

void dumpTo(Print& out) {
    statusTo(out);
    listWifiTo(out);
    listClientsTo(out);
    listBleTo(out);
    out.printf("END\r\n");
}

bool poll() {
    bool handled = false;
    while (Serial.available() > 0) {
        const char c = (char)Serial.read();
        if (c == '\r' || c == '\n') {
            if (g_len > 0) {
                g_line[g_len] = '\0';
                g_len = 0;
                if (handle(g_line)) handled = true;
            }
        } else if (c >= 0x20 && c < 0x7F) {
            if (g_len < sizeof g_line - 1) {
                g_line[g_len++] = c;
            } else {
                g_len = 0;
            }
        } else {
            g_len = 0;
        }
    }
    return handled;
}

const char* lastVerb() { return g_lastVerb; }
bool hostSeen() { return g_hostSeen; }

}  // namespace console
