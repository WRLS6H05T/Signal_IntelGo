#include "console.h"

#include <Arduino.h>
#include <stdio.h>
#include <string.h>

#include <driver/gpio.h>

#include "board.h"
#include "hw.h"
#include "radio.h"

namespace {

char g_line[64];
uint8_t g_len = 0;
uint32_t g_polls = 0;
char g_lastVerb[10] = {0};
bool g_hostSeen = false;

// UART0's default receive pin on the S3. It is pulled up so an unpowered
// CH340X (the board running on its battery) cannot float the line.
constexpr int PIN_UART_RX = 44;

bool known(const char* line) {
    static const char* const kVerbs[] = {"status", "gps", "scanap", "scan", "ap",
                                         "blescan", "bledetect", "ble", "stopscan",
                                         "dump", "help", "?", "reboot"};
    for (const char* v : kVerbs) {
        if (strcmp(line, v) == 0) return true;
    }
    return false;
}

// One sweep's listing is capped: the app reads what arrives in its poll
// window, and a mall's 90 networks would push the BLE half past it.
constexpr int MAX_LINES = 24;

void listWifi() {
    const int total = radio::wifiCount();
    Serial.printf("APs found: %d\r\n", total);

    radio::sortFor(1);
    const int n = radio::orderCount();
    const int show = n < MAX_LINES ? n : MAX_LINES;
    for (int i = 0; i < show; i++) {
        const FieldSignal* s = radio::at(i);
        if (s == nullptr) continue;
        char mac[18];
        radio::formatMac(s->mac, mac);
        // A hidden network has no name to print; its address and channel are
        // still the finding.
        if (s->name[0] != '\0') {
            Serial.printf("AP %s RSSI %d CH %u SSID=%s\r\n", mac, (int)s->rssi,
                          (unsigned)s->channel, s->name);
        } else {
            Serial.printf("AP %s RSSI %d CH %u\r\n", mac, (int)s->rssi, (unsigned)s->channel);
        }
    }
    if (n > show) Serial.printf("; %d more not listed\r\n", n - show);
}

void listBle() {
    const int total = radio::bleCount();
    Serial.printf("BLE devices: %d\r\n", total);

    radio::sortFor(2);
    const int n = radio::orderCount();
    const int show = n < MAX_LINES ? n : MAX_LINES;
    for (int i = 0; i < show; i++) {
        const FieldSignal* s = radio::at(i);
        if (s == nullptr) continue;
        char mac[18];
        radio::formatMac(s->mac, mac);
        // No name is a finding too; an empty NAME= would only give the parser
        // a field with nothing in it.
        if (s->name[0] != '\0') {
            Serial.printf("BLE %s RSSI %d NAME=%s\r\n", mac, (int)s->rssi, s->name);
        } else {
            Serial.printf("BLE %s RSSI %d\r\n", mac, (int)s->rssi);
        }
    }
    if (n > show) Serial.printf("; %d more not listed\r\n", n - show);
}

void status() {
    int pct = -1;
    float volts = 0.0f;
    const bool hasCell = hw::battery(pct, volts);

    Serial.printf("Signal IntelGo sensor field 1.0.2 (Attaky Core, ESP32-S3)\r\n");
    Serial.printf("APs found: %d\r\n", radio::wifiCount());
    Serial.printf("BLE devices: %d\r\n", radio::bleCount());
    // This board has no GNSS: the Attaky's only positioning module is the
    // LoRa-GPS expand, whose pins this firmware never claims. Saying so is the
    // honest answer, and the app shows the board as having no fix rather than
    // a fix of zero.
    Serial.printf("GPS: not detected\r\n");
    Serial.printf("link: off\r\n");
    Serial.printf("modules: gamepad=%s keyboard=%s\r\n", hw::gamepad().present ? "ok" : "absent",
                  hw::keyboardPresent() ? "ignored" : "absent");
    if (hasCell) {
        Serial.printf("battery: %d%% %.2fV\r\n", pct, volts);
    } else {
        Serial.printf("battery: usb\r\n");
    }
}

void help() {
    Serial.printf("Signal IntelGo sensor field - console verbs\r\n");
    Serial.printf("  status                banner, counts, modules, power\r\n");
    Serial.printf("  gps                   fix state (this board has no GNSS)\r\n");
    Serial.printf("  scanap / scan         a Wi-Fi sweep, listed\r\n");
    Serial.printf("  blescan / bledetect   a BLE sweep, listed\r\n");
    Serial.printf("  dump                  status and both listings in one go\r\n");
    Serial.printf("  stopscan              acknowledged; sweeps are on demand\r\n");
    Serial.printf("  reboot                restart the board\r\n");
}

/** Runs one verb. False means the line was not a verb and nothing was asked. */
bool handle(char* line) {
    while (*line == ' ') line++;
    for (char* p = line; *p; p++) {
        if (*p >= 'A' && *p <= 'Z') *p = (char)(*p - 'A' + 'a');
    }

    // Only a known verb is a host. Treating any line as one let line noise from
    // an undriven RX pin count as a poll, which stopped the tool's own sweeps
    // and left the app with an empty board.
    if (!known(line)) {
        if (line[0] != '\0') Serial.printf("unknown verb: %s (try help)\r\n", line);
        Serial.flush();
        return false;
    }

    g_polls++;
    g_hostSeen = true;
    strncpy(g_lastVerb, line, sizeof g_lastVerb - 1);
    g_lastVerb[sizeof g_lastVerb - 1] = '\0';

    if (strcmp(line, "status") == 0) {
        status();
    } else if (strcmp(line, "gps") == 0) {
        Serial.printf("GPS: not detected\r\n");
    } else if (strcmp(line, "scanap") == 0 || strcmp(line, "scan") == 0 ||
               strcmp(line, "ap") == 0) {
        radio::wifiSweep();
        listWifi();
    } else if (strcmp(line, "blescan") == 0 || strcmp(line, "bledetect") == 0 ||
               strcmp(line, "ble") == 0) {
        radio::bleSweep(3000);
        listBle();
    } else if (strcmp(line, "stopscan") == 0) {
        Serial.printf("stopscan: acknowledged, sweeps are on demand\r\n");
    } else if (strcmp(line, "dump") == 0) {
        // The whole table on demand: a host that just connected can take one
        // copy of everything the screen holds instead of waiting out a cycle.
        status();
        listWifi();
        listBle();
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
    // Pull the receive line up without touching its UART function, so noise
    // from an unpowered bridge cannot become bytes at all.
    gpio_set_pull_mode((gpio_num_t)PIN_UART_RX, GPIO_PULLUP_ONLY);
    delay(50);
}

void banner() {
    Serial.printf("\r\nSignal IntelGo sensor field 1.0.2\r\n");
    Serial.printf("Attaky Core (ESP32-S3), Wi-Fi 2.4 GHz + BLE\r\n");
    Serial.printf("console: status / gps / scanap / blescan / help\r\n\r\n");
    Serial.flush();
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
            // A full buffer is dropped rather than held: a partial line that
            // never ends would swallow every real verb behind it.
            if (g_len < sizeof g_line - 1) {
                g_line[g_len++] = c;
            } else {
                g_len = 0;
            }
        } else {
            // Line noise is not a partial verb.
            g_len = 0;
        }
    }
    return handled;
}

uint32_t polls() { return g_polls; }
const char* lastVerb() { return g_lastVerb; }
bool hostSeen() { return g_hostSeen; }

}  // namespace console
