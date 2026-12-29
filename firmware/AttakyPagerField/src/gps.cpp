// NMEA-0183 GNSS parser for Expand: LoRa Pager 1W 1.0 (ATGM336H-5N31).
//
// The same line shape as the bare SignalSensor firmware, because the app and
// the desktop parse the transcript rather than a binary protocol:
//     GPS: 3D fix, Sats: <n>, HDOP: <x>
//     GPS: no fix, Sats: <n>, HDOP: 0.00
//     Lat: <deg>
//     Lon: <deg>
//     Alt: <m>
//
// UART1 listens on host RX GPIO17 / TX GPIO18 at 9600 bps. Parsing uses fixed
// buffers and no heap, so a board left running for days never fragments.

#include "gps.h"

#include <Arduino.h>
#include <stdlib.h>
#include <string.h>

#include "board.h"

namespace {

constexpr uint32_t GPS_STALE_MS = 12000UL;
constexpr int NMEA_MAX_FIELDS = 20;

HardwareSerial g_serial(1);
bool g_started = false;

char g_line[128];
uint8_t g_lineLen = 0;

double g_lat = 0.0;
double g_lon = 0.0;
float g_alt = 0.0f;
int g_sats = 0;
float g_hdop = 0.0f;
bool g_fix = false;
uint32_t g_lastSentence = 0;

// NMEA coordinate ddmm.mmmm with a hemisphere letter -> signed decimal degrees.
double nmeaDegrees(const char* value, const char* hemisphere) {
    if (value == nullptr || value[0] == '\0') return 0.0;
    const double raw = atof(value);
    const int whole = (int)(raw / 100.0);
    double out = (double)whole + (raw - (double)whole * 100.0) / 60.0;
    if (hemisphere != nullptr && (hemisphere[0] == 'S' || hemisphere[0] == 'W')) out = -out;
    return out;
}

void parseLine(const char* raw) {
    if (raw == nullptr || raw[0] != '$') return;
    char body[128];
    strncpy(body, raw, sizeof body - 1);
    body[sizeof body - 1] = '\0';
    char* star = strchr(body, '*');
    if (star != nullptr) *star = '\0';
    if (strlen(body) < 7) return;

    g_lastSentence = millis();
    // The last three letters of the address are the sentence type: GPGGA,
    // GNGGA and GBGGA (BeiDou) all end in GGA; RMC likewise.
    const char* type = body + strlen(body) - 3;

    const char* f[NMEA_MAX_FIELDS];
    int n = 0;
    char* p = body;
    while (n < NMEA_MAX_FIELDS) {
        f[n++] = p;
        char* comma = strchr(p, ',');
        if (comma == nullptr) break;
        *comma = '\0';
        p = comma + 1;
    }

    if (strcmp(type, "GGA") == 0 && n >= 10) {
        const int quality = atoi(f[6]);
        g_fix = quality > 0;
        g_sats = atoi(f[7]);
        g_hdop = (float)atof(f[8]);
        if (g_fix) {
            g_lat = nmeaDegrees(f[2], f[3]);
            g_lon = nmeaDegrees(f[4], f[5]);
            g_alt = (float)atof(f[9]);
        }
    } else if (strcmp(type, "RMC") == 0 && n >= 7) {
        g_fix = f[2][0] == 'A';
        if (g_fix) {
            g_lat = nmeaDegrees(f[3], f[4]);
            g_lon = nmeaDegrees(f[5], f[6]);
        }
    }
}

void drain() {
    while (g_serial.available() > 0) {
        const char c = (char)g_serial.read();
        if (c == '\n' || c == '\r') {
            if (g_lineLen > 0) {
                g_line[g_lineLen] = '\0';
                parseLine(g_line);
                g_lineLen = 0;
            }
        } else if (g_lineLen + 1 < sizeof g_line) {
            g_line[g_lineLen++] = c;
        } else {
            g_lineLen = 0;  // overlong line: drop it and resync on the next '$'
        }
    }
}

}  // namespace

namespace gps {

void begin() {
    if (g_started) return;
    g_serial.begin(GPS_BAUD, SERIAL_8N1, PIN_GPS_RX, PIN_GPS_TX);
    g_started = true;
    Serial.printf("[GPS] ATGM336H UART1 %lu bps, RX=%d TX=%d\n", (unsigned long)GPS_BAUD,
                  PIN_GPS_RX, PIN_GPS_TX);
}

void poll() {
    if (!g_started) return;
    drain();
    // A module unplugged mid-drive must stop placing the board at its last fix.
    if (g_lastSentence != 0 && millis() - g_lastSentence > GPS_STALE_MS) {
        g_fix = false;
        g_sats = 0;
        g_hdop = 0.0f;
    }
}

bool fix() { return g_fix; }
int sats() { return g_sats; }
float hdop() { return g_hdop; }
double lat() { return g_lat; }
double lon() { return g_lon; }
float altMeters() { return g_alt; }

void printFix(Print& out) {
    if (g_fix) {
        out.printf("GPS: 3D fix, Sats: %d, HDOP: %.2f\r\n", g_sats, g_hdop);
        out.printf("Lat: %.6f\r\n", g_lat);
        out.printf("Lon: %.6f\r\n", g_lon);
        out.printf("Alt: %.0f\r\n", g_alt);
    } else {
        out.printf("GPS: no fix, Sats: %d, HDOP: 0.00\r\n", g_sats);
    }
}

void summary(char* out, size_t cap) {
    if (out == nullptr || cap == 0) return;
    if (g_fix) snprintf(out, cap, "3D fix %d sat", g_sats);
    else snprintf(out, cap, "no fix");
}

}  // namespace gps
