/*
 * Signal_IntelGo sensor firmware - ESP32-C3 Mini and ESP32-C5 Mini, as an ESP-IDF project.
 *
 * One firmware for both chips; the target is picked at build time by firmware/build.sh. The
 * two-chip rig is a C3 host wired by two pads to a C5 radio: the C3 runs this image with its own
 * BLE and 2.4 GHz Wi-Fi sweeps and the GPS module, and the C5 runs the radio-only image (c5-radio)
 * that sweeps 5 GHz and sends its networks to the C3 down the wire. The C3 prints both sets of
 * networks under its own fix on the USB console the app already has open, so nothing has to be
 * paired or configured. A lone C5 without a host still sweeps both bands (the plain c5 image).
 *
 * Everything printed here is in a shape app/src/main/java/dev/skyward/rf/scan/Esp32Console.kt
 * reads, because the app parses the transcript rather than a protocol:
 *
 *     APs found: <n>                                  the sweep's own count
 *     AP <bssid> RSSI <dbm> CH <n> SSID=<name>         one network
 *     BLE devices: <n>
 *     BLE <addr> RSSI <dbm> NAME=<name>                one advertiser
 *     GPS: 3D fix, Sats: <n>, HDOP: <x>                a fix
 *     GPS: no fix, Sats: <n>, HDOP: 0.00               no fix yet
 *     Lat: <deg>   Lon: <deg>   Alt: <m>
 *
 * Console verbs:
 *
 *     help                 this list
 *     status               one telemetry block now
 *     scan  / scanap        a Wi-Fi sweep, listed
 *     blescan / bledetect   a BLE sweep, listed
 *     stopscan             acknowledged; this firmware sweeps on demand, so nothing is running
 *     gps                  one fix report
 *     gpspin <n>           which GPIO the GPS module's TX is wired to
     linkpins <rx> <tx>   the two wires to the second chip, if the pair is swapped
 *     gpsbaud <n>          the GPS module's baud rate
 *     save                 write the pin and baud to NVS (they are also saved on change)
 *     reboot               restart the board
 *
 * The help text names `scanap` and `bledetect` on purpose: an app build that predates this
 * firmware's own family reads a board as GhostESP from that vocabulary alone, which is exactly
 * the poll that makes an older install sweep this board too. A build that knows the family
 * recognises the banner first and labels it correctly.
 *
 * This was an Arduino sketch. The move is about the radio: the sketch could only scan the band
 * the wrapper happened to leave the radio in, so a C5 never reported 5 GHz. Here the driver is
 * ours - `esp_wifi_set_band_mode()` between two scans - and the BLE side is NimBLE, so the
 * advertisement payload and the scan window are the numbers written below instead of whatever a
 * wrapper chose.
 *
 * The wire format, the console verbs and the NVS layout are unchanged: the app cannot tell which
 * of the two firmwares a board is running apart from the version in the banner.
 *
 * The BLE-only build (`firmware/build.sh c3-ble`, `-D SENSOR_BLE_ONLY=1`) is the same firmware
 * with the Wi-Fi half compiled out: it sweeps advertisers, advertises its own telemetry and keeps
 * the whole console, but never powers the Wi-Fi radio and never claims an AP count it did not
 * measure. A board that scans one thing is a sensor on a smaller power budget, not a different
 * protocol, so nothing else about it changes.
 */

#include <cmath>
#include <cstdarg>
#include <cstdio>
#include <cstdlib>
#include <cstring>

#include "freertos/FreeRTOS.h"
#include "freertos/event_groups.h"
#include "freertos/semphr.h"
#include "freertos/task.h"

#include "esp_err.h"
#include "esp_event.h"
#include "esp_mac.h"
#include "esp_netif.h"
#include "esp_system.h"
#include "esp_timer.h"
#include "esp_wifi.h"

#include "driver/uart.h"
#include "driver/usb_serial_jtag.h"

#include "nvs.h"
#include "nvs_flash.h"

#include "host/ble_hs.h"
#include "host/util/util.h"
#include "nimble/nimble_port.h"
#include "nimble/nimble_port_freertos.h"
#include "services/gap/ble_svc_gap.h"

#include "sdkconfig.h"
#include "sdr_mode.h"

static const char *FW_TAG = "Signal IntelGo sensor";
static const char *FW_VERSION = "1.5.6";
static const char *NVS_NAMESPACE = "sig-sensor";

// The chip names itself from the build target rather than at run time: this is the string the
// app's dual-band detection looks for, and a wrong one silently costs the C5 its 5 GHz choices.
#if CONFIG_IDF_TARGET_ESP32C5
static const char *CHIP_NAME = "ESP32-C5";
#elif CONFIG_IDF_TARGET_ESP32C3
static const char *CHIP_NAME = "ESP32-C3";
#else
static const char *CHIP_NAME = "esp32";
#endif

/** True on silicon with a 5 GHz radio: the C5. The C3 build compiles the band code out. */
#if defined(CONFIG_SOC_WIFI_SUPPORT_5G) && CONFIG_SOC_WIFI_SUPPORT_5G
#define SENSOR_DUAL_BAND 1
#else
#define SENSOR_DUAL_BAND 0
#endif

/**
 * True on the BLE-only build, which build.sh asks for with `-D SENSOR_BLE_ONLY=1`.
 *
 * Every Wi-Fi path below is compiled out rather than skipped at run time: a radio that is never
 * started cannot be left in a band, cannot refuse a scan and cannot hold the console.
 */
#ifndef SENSOR_BLE_ONLY
#define SENSOR_BLE_ONLY 0
#endif

/**
 * True on the image that is a radio and nothing else: the second chip of the two-chip rig.
 *
 * It has no GPS and no interest in BLE of its own. Its job is to sweep the 5 GHz band (the C3
 * host hears 2.4 GHz and BLE itself) and hand every network to the board the cable is plugged
 * into.
 */
#ifndef SENSOR_REMOTE_RADIO
#define SENSOR_REMOTE_RADIO 0
#endif

// ---------------------------------------------------------------- board wiring

// The GPS module's TX, until NVS says otherwise. The rig puts it on GPIO8 of the C3; a board with
// no module keeps the old pin, which costs nothing because nothing is wired to it there.
#if defined(CONFIG_IDF_TARGET_ESP32C3)
#define DEFAULT_GPS_PIN 8
#else
#define DEFAULT_GPS_PIN 4
#endif

// The two wires to the other chip. Each board listens on LINK_RX_PIN and talks on LINK_TX_PIN, so
// the pair crosses between them: the C3 reads GPIO3 and drives GPIO2, the second chip reads GPIO3
// and answers on GPIO4. Both are strapping pads on a C3, and a UART idling high is the state those
// pads want at boot - which is also why a link that stays silent after flashing usually has its
// two wires swapped. `linkpins` swaps them from the console without a rebuild.
#ifndef LINK_RX_PIN
#if SENSOR_REMOTE_RADIO
#define LINK_RX_PIN 3
#define LINK_TX_PIN 4
#else
#define LINK_RX_PIN 3
#define LINK_TX_PIN 2
#endif
#endif

static const int LINK_BAUD = 115200;

// Long enough for the longest quiet stretch the far end can have: its loop sends a heartbeat at
// the top of each pass and after every band, but one 5 GHz pass alone can hold it for nine
// seconds, so a six-second window called a busy chip a dead wire.
static const unsigned long LINK_STALE_MS = 20000;

// How often the radio-only image sweeps its band. A car covers a street between passes, and any
// faster has the main board printing instead of listening.
static const unsigned long REMOTE_SCAN_MS = 5000;

// How many findings one sweep lists. The app reads at most 8 000 characters per poll, roughly a
// hundred of these lines, and the whole sweep is still counted when the listing has to stop - so
// its INTEL row is right even if this cap cuts the tail. The Wi-Fi cap is shared by both bands
// and the list keeps the loudest; a 5 GHz network usually arrives weaker than the 2.4 GHz ones
// around it, so the cap is sized to leave the second band room rather than crowd it out.
static const int MAX_AP_LINES = 64;
static const int MAX_BLE_LINES = 32;

// How long a network counts as still being heard.
//
// The second chip sweeps every REMOTE_SCAN_MS (five seconds), so a row that has not been
// refreshed in eight passes is not in the air around the rig any more. Eight rather than six
// because one dual-band cycle can spend two WIFI_SCAN_DEADLINE_MS (nine seconds) and the app
// polls the main board every twenty: at thirty seconds a slow pass could prune a row the radio
// was still hearing, and `link: ok, aps 0` reads exactly like a broken wire. Without this the
// table - and the count the console and both apps read - only ever grew: every network ever
// heard stayed "current" and the number climbed all drive while the listing was capped at
// MAX_AP_LINES.
static const unsigned long AP_FRESH_MS = REMOTE_SCAN_MS * 8;

// A sweep nobody asked for keeps the counts and the BLE advert fresh, and prints nothing but its
// totals: the app's poll then always has room in the transcript for the sweep it asked for. Both
// are slower than the poll cycle because a board is a sensor, not a spectrum analyser.
static const unsigned long QUIET_WIFI_MS = 30000;
static const unsigned long QUIET_BLE_MS = 30000;
static const unsigned long ADVERT_MS = 2000;
static const unsigned long FIX_PRINT_MS = 15000;

// A module that stops talking has stopped knowing where it is. Twelve seconds is longer than one
// NMEA burst at 1 Hz and shorter than the app's idea of a live fix.
static const unsigned long GPS_STALE_MS = 12000;

// Seconds per passive BLE sweep. Long enough for advertisers on a one-second interval, and short
// enough that a `scanap` and a `blescan` in the same poll both finish inside the app's read
// window.
static const int BLE_SCAN_MS = 2000;

// How long one band's scan may take before the radio is told to stop. The scan is started
// asynchronously and waited on with this deadline, never with the driver's blocking form: on this
// chip a blocking scan stops returning when the band switch or a busy controller gets in its
// way, and a blocked app_main stops pumping the console - the board then looks bricked instead of
// out of range, which is exactly what a silent ESP32-C5 did.
static const unsigned long WIFI_SCAN_DEADLINE_MS = 4500;

// The 5 GHz pass needs its own, longer deadline. It carries many more channels than 2.4 GHz, and
// the DFS ones may not be probed at all, so a single pass takes several times as long: measured on
// this C5, 2.4 GHz finishes in about 2.3 s while 5 GHz is still running at 4.5 s. Cutting it off at
// the 2.4 GHz deadline reports an empty band that was never scanned.
static const unsigned long WIFI_SCAN_5G_DEADLINE_MS = 15000;

// Marker before each blocking call: a board that stops answering names the sweep it died in
// instead of just going quiet. Off by default, because every trace line is a line the app's
// parser has to step over.
#define BOOT_TRACE 0

#if BOOT_TRACE
#define TRACE(...) say(__VA_ARGS__)
#else
#define TRACE(...) ((void)0)
#endif

// ---------------------------------------------------------------- text

static void say(const char *fmt, ...) {
  char line[224];
  va_list ap;
  va_start(ap, fmt);
  int n = vsnprintf(line, sizeof(line), fmt, ap);
  va_end(ap);
  if (n <= 0) return;
  size_t len = (size_t)n < sizeof(line) ? (size_t)n : sizeof(line) - 1;
  // A console with nobody reading it must not stall a sweep: writes give up after 50 ms instead
  // of blocking the loop until a host drains the FIFO, which is what a board on a charger did.
  usb_serial_jtag_write_bytes(line, len, pdMS_TO_TICKS(50));
}

/**
 * One console-safe field.
 *
 * A console line is the only structure the app has, so a network or device name must not carry a
 * newline, a comma or a pipe into it. Anything unprintable becomes a space, and the result is
 * trimmed and capped, which is also what keeps a broken advertiser from printing garbage.
 */
static void copyText(char *out, size_t size, const char *in, size_t len) {
  if (size == 0) return;
  size_t j = 0;
  bool space = false;
  for (size_t i = 0; i < len && in[i] != '\0' && j + 1 < size; i++) {
    char c = in[i];
    if (c < 0x20 || c > 0x7E || c == ',' || c == ';' || c == '|') c = ' ';
    if (c == ' ') {
      if (space || j == 0) continue;  // no leading gap, no runs of them
      space = true;
    } else {
      space = false;
    }
    out[j++] = c;
  }
  out[j] = '\0';
}

static unsigned long nowMs() { return (unsigned long)(esp_timer_get_time() / 1000LL); }

// ---------------------------------------------------------------- settings (NVS)

static nvs_handle_t prefs;
static bool prefsReady = false;

static void prefsOpen() {
  if (prefsReady) return;
  prefsReady = nvs_open(NVS_NAMESPACE, NVS_READWRITE, &prefs) == ESP_OK;
}

static int prefsGet(const char *key, int fallback) {
  if (!prefsReady) return fallback;
  int32_t value = 0;
  if (nvs_get_i32(prefs, key, &value) != ESP_OK) return fallback;
  return (int)value;
}

static void prefsPut(const char *key, int value) {
  if (!prefsReady) return;
  nvs_set_i32(prefs, key, (int32_t)value);
  nvs_commit(prefs);
}

// ---------------------------------------------------------------- GPS

static int gpsPin = DEFAULT_GPS_PIN;
static int gpsBaud = 9600;
static bool gpsReady = false;

static double gpsLat = 0.0;
static double gpsLon = 0.0;
static float gpsAlt = 0.0f;
static int gpsSats = 0;
static float gpsHdop = 0.0f;
static bool gpsFix = false;
static unsigned long gpsLastSentence = 0;

static int wifiCount = 0;
static int bleCount = 0;

#if !SENSOR_BLE_ONLY
static unsigned long lastWifiScan = 0;
#endif
static unsigned long lastBleScan = 0;
static unsigned long lastAdvert = 0;
static unsigned long lastFixPrint = 0;

static char deviceName[24];

static void gpsBegin() {
  if (gpsReady) {
    uart_driver_delete(UART_NUM_1);
    gpsReady = false;
  }
  uart_config_t cfg = {};
  cfg.baud_rate = gpsBaud;
  cfg.data_bits = UART_DATA_8_BITS;
  cfg.parity = UART_PARITY_DISABLE;
  cfg.stop_bits = UART_STOP_BITS_1;
  cfg.flow_ctrl = UART_HW_FLOWCTRL_DISABLE;
  cfg.source_clk = UART_SCLK_DEFAULT;
  if (uart_driver_install(UART_NUM_1, 2048, 0, 0, nullptr, 0) != ESP_OK) return;
  if (uart_param_config(UART_NUM_1, &cfg) != ESP_OK) return;
  // RX only: the module's TX goes to gpsPin, and the board never talks to it.
  if (uart_set_pin(UART_NUM_1, UART_PIN_NO_CHANGE, gpsPin, UART_PIN_NO_CHANGE,
                   UART_PIN_NO_CHANGE) != ESP_OK) {
    return;
  }
  gpsReady = true;
}

/** NMEA coordinate ddmm.mmmm -> degrees, with the hemisphere as a letter. */
static double nmeaDegrees(const char *value, const char *hemisphere) {
  if (value[0] == '\0') return 0.0;
  double raw = strtod(value, nullptr);
  int whole = (int)(raw / 100.0);
  double out = whole + (raw - whole * 100.0) / 60.0;
  if (hemisphere[0] == 'S' || hemisphere[0] == 'W') out = -out;
  return out;
}

/**
 * One NMEA sentence into the fix.
 *
 * GGA carries everything at once - fix quality, satellites, HDOP and altitude - so it is read in
 * preference to RMC, which only states the position and whether the fix is valid.
 */
static void gpsSentence(const char *line) {
  if (line[0] != '$') return;
  const char *star = strchr(line, '*');
  size_t bodyLen = star ? (size_t)(star - line) : strlen(line);
  if (bodyLen < 7) return;
  gpsLastSentence = nowMs();
  // Fields split into a fixed array: NMEA sentences never exceed 20 fields, and a heap
  // allocation per sentence on a board that runs for days is how fragmentation starts.
  const char *field[20] = {};
  int n = 0;
  size_t start = 0;
  for (size_t i = 0; i <= bodyLen && n < 20; i++) {
    if (i == bodyLen || line[i] == ',') {
      field[n++] = line + start;
      start = i + 1;
    }
  }
  const char *kind = line + 3;
  if (strncmp(kind, "GGA", 3) == 0 && n >= 10) {
    int quality = atoi(field[6]);
    gpsFix = quality > 0;
    gpsSats = atoi(field[7]);
    gpsHdop = (float)atof(field[8]);
    if (gpsFix) {
      gpsLat = nmeaDegrees(field[2], field[3]);
      gpsLon = nmeaDegrees(field[4], field[5]);
      gpsAlt = (float)atof(field[9]);
    }
  } else if (strncmp(kind, "RMC", 3) == 0 && n >= 7) {
    gpsFix = field[2][0] == 'A';
    if (gpsFix) {
      gpsLat = nmeaDegrees(field[3], field[4]);
      gpsLon = nmeaDegrees(field[5], field[6]);
    }
  }
}

static void gpsPump() {
  if (!gpsReady) return;
  static char line[120];
  static size_t len = 0;
  uint8_t buf[64];
  int n;
  while ((n = uart_read_bytes(UART_NUM_1, buf, sizeof(buf), 0)) > 0) {
    for (int i = 0; i < n; i++) {
      char c = (char)buf[i];
      if (c == '\n' || c == '\r') {
        if (len > 0) {
          line[len] = '\0';
          gpsSentence(line);
          len = 0;
        }
      } else if (len < sizeof(line) - 1) {
        line[len++] = c;
      }
    }
  }
  // A module unplugged mid-drive must stop placing the board at its last known position.
  if (gpsFix && gpsLastSentence != 0 && nowMs() - gpsLastSentence > GPS_STALE_MS) {
    gpsFix = false;
    gpsSats = 0;
    gpsHdop = 0.0f;
  }
}

/**
 * The fix in the two shapes the app reads: one summary line for the counts and the fix state,
 * then a labelled position the panel can take as the board's own.
 *
 * "GPS: no fix" rather than "GPS: fix no": the app's first fix pattern looks for `gps:` followed
 * by `3d`/`fix`, so the negative has to be phrased so that it cannot also be read as a yes.
 */
static void printFix() {
#if SENSOR_REMOTE_RADIO
  // The receiver is on the host board; this image is only the 5 GHz radio.
  say("GPS: absent (no module on this radio)\r\n");
  return;
#endif
  if (gpsFix) {
    say("GPS: 3D fix, Sats: %d, HDOP: %.2f\r\n", gpsSats, gpsHdop);
    say("Lat: %.6f\r\n", gpsLat);
    say("Lon: %.6f\r\n", gpsLon);
    say("Alt: %.0f\r\n", gpsAlt);
  } else {
    say("GPS: no fix, Sats: %d, HDOP: 0.00\r\n", gpsSats);
  }
}

// ---------------------------------------------------------------- Wi-Fi

// The network table is not part of the Wi-Fi half. A board with its own radio compiled out still
// lists what the second chip heard over the link, under the same cap and in the same lines, so the
// table and its printer stay here and only the scanning sits behind the guard.

struct ApEntry {
  char bssid[18];
  char ssid[33];
  int rssi;
  int ch;
  /** True when this row arrived down the wire from the second chip. */
  bool peer;
  /** When it was last heard, in milliseconds since boot: a row nobody refreshed is not current. */
  unsigned long heard;
};

static ApEntry apTop[MAX_AP_LINES];
static int apTopCount = 0;

/** Signalled by the driver when a scan it was asked to start has finished. */
static EventGroupHandle_t wifiEvents = nullptr;
static const EventBits_t SCAN_DONE_BIT = BIT0;

static void onWifiEvent(void *arg, esp_event_base_t base, int32_t id, void *data) {
  (void)arg;
  (void)data;
  if (base == WIFI_EVENT && id == WIFI_EVENT_SCAN_DONE && wifiEvents != nullptr) {
    xEventGroupSetBits(wifiEvents, SCAN_DONE_BIT);
  }
}

/**
 * Keeps the strongest findings, in order, without an allocation.
 *
 * A dense street hears more networks than the listing cap, and those worth reporting are the
 * loudest ones. Keeping them sorted as they arrive means the cap falls on the tail instead of on
 * whatever happened to be scanned last.
 */
static void apRemember(const char *bssid, const char *ssid, size_t ssidLen, int rssi, int ch,
                       bool fromPeer) {
  unsigned long now = nowMs();
  bool peer = fromPeer;
  // One network, one line. The second chip sweeps its two bands as separate passes, and a pass
  // whose band the radio refused reports the band it was already in, so without this the listing
  // carries every nearby network twice and the app logs each of them.
  for (int i = 0; i < apTopCount; i++) {
    if (strcmp(apTop[i].bssid, bssid) == 0) {
      // Heard again, so it is current whoever heard it - even when the new reading is no louder
      // and the row keeps the level it already had.
      apTop[i].heard = now;
      apTop[i].peer = apTop[i].peer || fromPeer;
      peer = apTop[i].peer;
      if (rssi <= apTop[i].rssi) return;  // heard again, no louder: the first reading stands
      // Louder: drop the old row and fall through, so the new reading lands in its sorted place.
      for (int j = i; j + 1 < apTopCount; j++) apTop[j] = apTop[j + 1];
      apTopCount--;
      break;
    }
  }
  int at = 0;
  while (at < apTopCount && apTop[at].rssi >= rssi) at++;
  if (at >= MAX_AP_LINES) return;
  int last = apTopCount < MAX_AP_LINES ? apTopCount : MAX_AP_LINES - 1;
  for (int i = last; i > at; i--) apTop[i] = apTop[i - 1];
  snprintf(apTop[at].bssid, sizeof(apTop[at].bssid), "%s", bssid);
  copyText(apTop[at].ssid, sizeof(apTop[at].ssid), ssid, ssidLen);
  apTop[at].rssi = rssi;
  apTop[at].ch = ch;
  apTop[at].peer = peer;
  apTop[at].heard = now;
  if (apTopCount < MAX_AP_LINES) apTopCount++;
}

/** The listing, in the shape the app parses: the count, then one line per network. */
static void apPrint(int total) {
  say("APs found: %d\r\n", total);
  for (int i = 0; i < apTopCount; i++) {
    // A hidden network has no name to print; the address and the channel are the finding.
    if (apTop[i].ssid[0] != '\0') {
      say("AP %s RSSI %d CH %d SSID=%s\r\n", apTop[i].bssid, apTop[i].rssi, apTop[i].ch,
          apTop[i].ssid);
    } else {
      say("AP %s RSSI %d CH %d\r\n", apTop[i].bssid, apTop[i].rssi, apTop[i].ch);
    }
  }
  if (total > apTopCount) say("; %d more not listed\r\n", total - apTopCount);
}

/**
 * Drops rows nobody has heard for AP_FRESH_MS, keeping the strongest-first order.
 *
 * The table is what the listing prints and the count below is what it holds, so a network that is
 * no longer in the air has to leave it: a listing that only ever grows is a listing that keeps
 * claiming networks the rig has already driven away from.
 */
static int apPrune(unsigned long now) {
  int kept = 0;
  for (int i = 0; i < apTopCount; i++) {
    if (now - apTop[i].heard > AP_FRESH_MS) continue;
    if (kept != i) apTop[kept] = apTop[i];
    kept++;
  }
  apTopCount = kept;
  return kept;
}

/**
 * How many networks the second chip is contributing right now.
 *
 * Not the lines it has ever sent - that number only climbs - and not every row in the table
 * either, because the row it sent a minute ago belongs to a sweep that is over.
 */
static int peerApCount() {
  apPrune(nowMs());
  int n = 0;
  for (int i = 0; i < apTopCount; i++) {
    if (apTop[i].peer) n++;
  }
  return n;
}

// ---------------------------------------------------------------- link (the second radio)
//
// The rig is two chips: this one owns the console, the GPS and the cable, and the second one owns
// nothing but its radio, wired to this board by two wires. Those two wires are a UART, and the
// words on it are the console's own, so the app needs to learn nothing: the second chip sends
// `A <bssid> <rssi> <ch> <ssid>` lines, they go into the same table this board fills from its own
// scan, and the next listing prints both sets of networks under this board's fix. An `H` every two
// seconds says the wire is alive, which is what lets `status` tell a quiet band from a deaf link.
//
// Nothing here allocates: one line buffer, reused, because this is the board with the least to
// spare.

static int linkRxPin = LINK_RX_PIN;
static int linkTxPin = LINK_TX_PIN;
static bool linkReady = false;
static unsigned long linkLastHeard = 0;
// Counted on both ends: a link with nothing sent is a broken radio, a link with plenty sent and
// nothing received is a broken wire, and the console has to be able to tell those apart.
static unsigned long linkTxLines = 0;
static unsigned long linkRxLines = 0;
static unsigned long linkTxAttempts = 0;
static int linkWriteRc = 0;
static char linkLine[160];
static size_t linkLen = 0;

// The install that receives happens here, once, in the task that reads the port. A delete and
// reinstall issued from the NimBLE host task while this task was inside uart_read_bytes took the
// board off USB, so nothing outside the loop touches the driver.
static bool linkArmed = false;

// The main board's own beat. The second chip sends heartbeats of its own and hears nothing back
// otherwise, so without this its `status` can never say the wire is alive - and a rig where only
// one end can vouch for the cable is a rig that hides a broken wire until it matters.
static unsigned long lastLinkBeat = 0;

// Set while a console probe is using the radio: the radio-only loop sweeps on a timer, and a probe
// racing it would either be refused or measure the loop's pass instead of its own.
static volatile bool radioPaused = false;

// The link is installed twice and then left alone: once at boot so the pads are configured, and
// once from the main loop after the BLE controller has synced, which is the install that has been
// seen to receive. Both happen in the task that reads the port - a delete and reinstall issued from
// the NimBLE host task while this one is inside uart_read_bytes took the board off USB once - so the
// second install waits for a flag the loop checks, and there is no timer.

static void consolePump();
static bool consolePeekInput();

/** One line down the wire. The other chip is the only reader, so a full UART is not waited on. */
static void linkSend(const char *fmt, ...) {
  if (!linkReady) return;
  char line[160];
  va_list ap;
  va_start(ap, fmt);
  int n = vsnprintf(line, sizeof(line), fmt, ap);
  va_end(ap);
  if (n <= 0) return;
  size_t len = (size_t)n < sizeof(line) ? (size_t)n : sizeof(line) - 1;
  linkTxAttempts++;
  int rc = uart_write_bytes(UART_NUM_0, line, len);
  linkWriteRc = rc;
  if (rc == (int)len) linkTxLines++;
}

static void linkBegin() {
  if (linkReady) {
    uart_driver_delete(UART_NUM_0);
    linkReady = false;
  }
  uart_config_t cfg = {};
  cfg.baud_rate = LINK_BAUD;
  cfg.data_bits = UART_DATA_8_BITS;
  cfg.parity = UART_PARITY_DISABLE;
  cfg.stop_bits = UART_STOP_BITS_1;
  cfg.flow_ctrl = UART_HW_FLOWCTRL_DISABLE;
  cfg.source_clk = UART_SCLK_DEFAULT;
  // A transmit buffer as well as a receive one: this board answers the second chip as well as
  // listening to it. The receive ring holds one full sweep from the radio (up to MAX_AP_LINES
  // lines) while this board is blocked in its own 2.4 GHz scan.
  if (uart_driver_install(UART_NUM_0, 4096, 1024, 0, nullptr, 0) != ESP_OK) return;
  if (uart_param_config(UART_NUM_0, &cfg) != ESP_OK) return;
  if (uart_set_pin(UART_NUM_0, linkTxPin, linkRxPin, UART_PIN_NO_CHANGE, UART_PIN_NO_CHANGE) !=
      ESP_OK) {
    return;
  }
  linkReady = true;
}

/** One line from the other chip. Anything arriving at all is proof of life. */
static void linkHandleLine(char *line) {
  linkLastHeard = nowMs();
  linkRxLines++;
  if (line[0] != 'A') return;
  char *save = nullptr;
  char *bssid = strtok_r(line + 1, " ", &save);
  char *rssi = strtok_r(nullptr, " ", &save);
  char *ch = strtok_r(nullptr, " ", &save);
  if (bssid == nullptr || rssi == nullptr || ch == nullptr) return;
  // The SSID is the rest of the line, spaces and all: it is the last field, so it needs no
  // quoting and a name with a space in it arrives whole.
  const char *ssid = save;
  if (ssid != nullptr) {
    while (*ssid == ' ') ssid++;
  }
  apRemember(bssid, ssid != nullptr ? ssid : "", ssid != nullptr ? strlen(ssid) : 0, atoi(rssi),
             atoi(ch), true);
}

static void linkPump() {
  if (!linkReady) return;
  uint8_t buf[64];
  int n;
  while ((n = uart_read_bytes(UART_NUM_0, buf, sizeof(buf), 0)) > 0) {
    for (int i = 0; i < n; i++) {
      char c = (char)buf[i];
      if (c == '\r') continue;
      if (c == '\n') {
        linkLine[linkLen] = '\0';
        if (linkLen > 0) linkHandleLine(linkLine);
        linkLen = 0;
        continue;
      }
      // An overlong line is dropped rather than printed in pieces: half a BSSID is a worse finding
      // than none, and the next sweep sends it again in a few seconds.
      if (linkLen + 1 < sizeof(linkLine)) {
        linkLine[linkLen++] = c;
      } else {
        linkLen = 0;
      }
    }
  }
}

/** What `status` says about the wire, in the terms a rig is debugged with. */
static void printLink() {
  if (!linkReady) {
    say("link: off (could not start the UART)\r\n");
    return;
  }
  // Every branch states the same four facts, so the line cannot claim silence while the table is
  // filling: aps is what the other chip contributed, heard is lines parsed from it.
  unsigned long now = nowMs();
  const char *state = "ok";
  if (linkLastHeard == 0) {
    state = "silent";
  } else if (now - linkLastHeard > LINK_STALE_MS) {
    state = "lost";
  }
  // `aps` is the far end's live contribution, so it matches the listing printed beside it. The
  // line count (`heard`) is a wire counter and is allowed to climb: it says the cable works.
  say("link: %s, aps %d, heard %lu, sent %lu/%lu rc %d installed %d (rx %d tx %d)\r\n", state,
      peerApCount(), linkRxLines, linkTxLines, linkTxAttempts, linkWriteRc,
      (int)uart_is_driver_installed(UART_NUM_0), linkRxPin, linkTxPin);
}

#if !SENSOR_BLE_ONLY

static void csiPauseForScan();
static void csiResumeAfterScan();

#if SENSOR_DUAL_BAND
/**
 * Puts the radio in one band before a pass.
 *
 * The call only works once Wi-Fi is started, and a refusal - which is what a 5 GHz request gets
 * while the BLE controller is advertising on this chip - leaves the radio in the band it was
 * already in. The pass then still runs and still reports what it hears, it is just not the band
 * that was asked for, which is why the caller asks again next sweep instead of trusting this.
 */
static bool bandSelect(wifi_band_mode_t mode) {
  esp_err_t err = esp_wifi_set_band_mode(mode);
  if (err != ESP_OK) {
    TRACE("trace: band mode %d refused (%d)\r\n", (int)mode, (int)err);
    return false;
  }
  return true;
}
#endif

/**
 * How long the pass for the band the radio is in gets.
 *
 * Only a board with a 5 GHz radio has two answers: that band takes about 9 s here against 2.3 s
 * for 2.4 GHz, so a 5 GHz pass cut off at the 2.4 GHz deadline reports nothing while it is still
 * scanning - which is what made the band look empty until it was measured.
 */
static unsigned long scanDeadline() {
#if SENSOR_DUAL_BAND
  wifi_band_mode_t now = WIFI_BAND_MODE_AUTO;
  if (esp_wifi_get_band_mode(&now) == ESP_OK && now == WIFI_BAND_MODE_5G_ONLY) {
    return WIFI_SCAN_5G_DEADLINE_MS;
  }
#endif
  return WIFI_SCAN_DEADLINE_MS;
}

/** One pass over the band the radio is in. `total` carries across bands; the listing is shared. */
static bool wifiBandScan(bool list, int &total) {
  TRACE("trace: scan call\r\n");
  wifi_scan_config_t scan = {};
  scan.channel = 0;  // every channel of the current band
  scan.show_hidden = true;
  scan.scan_type = WIFI_SCAN_TYPE_ACTIVE;
  scan.scan_time.active.min = 80;
  scan.scan_time.active.max = 240;
  csiPauseForScan();
  xEventGroupClearBits(wifiEvents, SCAN_DONE_BIT);
  if (esp_wifi_scan_start(&scan, false) != ESP_OK) {
    TRACE("trace: scan would not start\r\n");
    csiResumeAfterScan();
    return false;
  }
  EventBits_t done = xEventGroupWaitBits(wifiEvents, SCAN_DONE_BIT, pdTRUE, pdTRUE,
                                         pdMS_TO_TICKS(scanDeadline()));
  if ((done & SCAN_DONE_BIT) == 0) {
    // The radio refused to finish - a 5 GHz pass while the controller is busy is the usual
    // reason. Stop it and let the sweep carry on: an empty band is a finding, a wedged board is
    // not.
    esp_wifi_scan_stop();
    esp_wifi_clear_ap_list();
    csiResumeAfterScan();
    TRACE("trace: scan timed out\r\n");
    return false;
  }
  uint16_t found = 0;
  if (esp_wifi_scan_get_ap_num(&found) != ESP_OK) {
    csiResumeAfterScan();
    return false;
  }
  TRACE("trace: scan returned %d\r\n", (int)found);
  total += found;
  if (found > 0) {
    wifi_ap_record_t *records =
        (wifi_ap_record_t *)malloc(sizeof(wifi_ap_record_t) * (size_t)found);
    if (records != nullptr) {
      uint16_t got = found;
      if (esp_wifi_scan_get_ap_records(&got, records) == ESP_OK && list) {
        for (int i = 0; i < got; i++) {
          char bssid[18];
          snprintf(bssid, sizeof(bssid), "%02X:%02X:%02X:%02X:%02X:%02X", records[i].bssid[0],
                   records[i].bssid[1], records[i].bssid[2], records[i].bssid[3],
                   records[i].bssid[4], records[i].bssid[5]);
          apRemember(bssid, (const char *)records[i].ssid, strnlen((const char *)records[i].ssid,
                                                                     sizeof(records[i].ssid)),
                     records[i].rssi, records[i].primary, false);
        }
      }
      free(records);
    }
  }
  // Frees whatever the driver still holds for this scan, so the next band starts clean.
  esp_wifi_clear_ap_list();
  csiResumeAfterScan();
  return true;
}

/** The band the radio is in, named for the console. */
static const char *bandName(wifi_band_mode_t mode) {
  switch (mode) {
    case WIFI_BAND_MODE_2G_ONLY:
      return "2.4 GHz";
    case WIFI_BAND_MODE_5G_ONLY:
      return "5 GHz";
    case WIFI_BAND_MODE_AUTO:
      return "2.4 + 5 GHz";
    default:
      return "unknown";
  }
}

/**
 * Asks for one band and reports what the radio answered, then scans only that band.
 *
 * A return code of OK is not the same as the radio being there: a request while the controller is
 * busy can be accepted and still leave the old band in place, so the mode is read back and the
 * pass that follows is what the console sees. `band scan: 0 APs in 5 GHz` is then a real empty
 * band; `asked 5 GHz -> rc ... now 2.4 GHz` is the switch being refused.
 */
static void bandProbe(wifi_band_mode_t wanted) {
  wifi_band_mode_t before = WIFI_BAND_MODE_AUTO;
  esp_err_t readBefore = esp_wifi_get_band_mode(&before);
  esp_err_t err = esp_wifi_set_band_mode(wanted);
  wifi_band_mode_t after = WIFI_BAND_MODE_AUTO;
  esp_err_t readBack = esp_wifi_get_band_mode(&after);
  say("band: was %s (%d), asked %s -> rc %d, now %s (%d)\r\n",
      readBefore == ESP_OK ? bandName(before) : "?", (int)readBefore, bandName(wanted), (int)err,
      readBack == ESP_OK ? bandName(after) : "?", (int)readBack);
  // The scan's own outcome, not only its count. A pass that timed out also reports nothing, and
  // "an empty band" and "a scan this deadline could not finish" are different answers: 5 GHz
  // carries far more channels than 2.4, some of them DFS channels that may not be probed at all,
  // so it is the band most likely to run past a deadline that 2.4 GHz never notices.
  wifi_scan_config_t scan = {};
  scan.channel = 0;
  scan.show_hidden = true;
  scan.scan_type = WIFI_SCAN_TYPE_ACTIVE;
  scan.scan_time.active.min = 80;
  scan.scan_time.active.max = 240;
  radioPaused = true;
  csiPauseForScan();
  xEventGroupClearBits(wifiEvents, SCAN_DONE_BIT);
  unsigned long started = nowMs();
  esp_err_t start = esp_wifi_scan_start(&scan, false);
  EventBits_t done = 0;
  if (start == ESP_OK) {
    unsigned long deadline = wanted == WIFI_BAND_MODE_5G_ONLY ? WIFI_SCAN_5G_DEADLINE_MS
                                                              : WIFI_SCAN_DEADLINE_MS;
    done = xEventGroupWaitBits(wifiEvents, SCAN_DONE_BIT, pdTRUE, pdTRUE,
                               pdMS_TO_TICKS(deadline));
    if ((done & SCAN_DONE_BIT) == 0) esp_wifi_scan_stop();
  }
  unsigned long took = nowMs() - started;
  uint16_t found = 0;
  bool complete = start == ESP_OK && (done & SCAN_DONE_BIT) != 0;
  if (complete) esp_wifi_scan_get_ap_num(&found);
  esp_wifi_clear_ap_list();
  csiResumeAfterScan();
  radioPaused = false;
  say("band scan: start rc %d, completed %d after %lums, %d APs in %s\r\n", (int)start,
      complete ? 1 : 0, took, (int)found,
      readBack == ESP_OK ? bandName(after) : "the band the radio kept");
}

#endif  // !SENSOR_BLE_ONLY

#if !SENSOR_BLE_ONLY
static bool advActive();
#endif
static void advRestart(bool force);
#if SENSOR_REMOTE_RADIO
static void remoteLoop();
#endif

/**
 * A sweep, and on a C5 one pass per band.
 *
 * `esp_wifi_scan_start()` only covers the band the radio is currently in, so both bands means
 * switching between passes. The advertisement shares the radio with the scan, and a 5 GHz scan
 * start is refused outright while the BLE controller is advertising (espressif/esp-idf#16059),
 * so it is parked for the two passes and restarted as soon as the sweep is over.
 */
static int wifiSweep(bool list) {
#if SENSOR_BLE_ONLY
  // This build has no Wi-Fi radio of its own, so a sweep is the second chip's findings. They are
  // printed under this board's fix, which is what the app reads from a board carrying both bands:
  // the radio is on the other end of the wire, the position is this board's.
  // The count and the listing are one number: what the second chip is contributing now.
  int peer = peerApCount();
  if (!list) return peer;
  apPrint(peer);
  return peer;
#else
#if SENSOR_DUAL_BAND && !SENSOR_REMOTE_RADIO
  // A lone C5 sweeps both bands itself; there is no peer to preserve.
  if (list) apTopCount = 0;
#else
  // The C3 host owns 2.4 GHz and BLE, and the C5 sends 5 GHz down the wire. A local sweep
  // replaces only this board's own rows: the peer's rows are kept and printed beside them.
  if (list) {
    int kept = 0;
    for (int i = 0; i < apTopCount; i++) {
      if (!apTop[i].peer) continue;
      if (kept != i) apTop[kept] = apTop[i];
      kept++;
    }
    apTopCount = kept;
  }
#endif
  int total = 0;
#if SENSOR_DUAL_BAND && !SENSOR_REMOTE_RADIO
  // Advertising blocks scanning on the C5, so it is parked for every pass, quiet ones too.
  bool advertising = advActive();
  if (advertising) ble_gap_adv_stop();
  bandSelect(WIFI_BAND_MODE_2G_ONLY);
  wifiBandScan(list, total);
  if (list) {
    bandSelect(WIFI_BAND_MODE_5G_ONLY);
    wifiBandScan(list, total);
  }
  // Back to 2.4 GHz, which is where the quiet sweeps and the advertisement expect the radio.
  bandSelect(WIFI_BAND_MODE_2G_ONLY);
  if (advertising) advRestart(true);
#else
  wifiBandScan(list, total);
#endif
  // The count the console and the app read is both radios: this board's own pass plus the
  // live rows the second chip is contributing now.
  wifiCount = total + peerApCount();
  if (!list) return wifiCount;

  apPrint(wifiCount);
  return wifiCount;
#endif  // SENSOR_BLE_ONLY
}

#if SENSOR_REMOTE_RADIO
// ---------------------------------------------------------------- radio only (the second chip)
//
// This image is the rig's second radio: it sweeps 5 GHz only (the C3 host owns 2.4 GHz and BLE),
// sends every network down the link in the main board's own line shape, and heartbeats so that
// board can tell a quiet band from a dead wire. Its console still answers, for when it is on a
// cable on a bench.

/** One pass over the band the radio is in; everything it hears goes down the wire, one line each. */
static bool remoteBandScan() {
  wifi_scan_config_t scan = {};
  scan.channel = 0;
  scan.show_hidden = true;
  scan.scan_type = WIFI_SCAN_TYPE_ACTIVE;
  scan.scan_time.active.min = 80;
  scan.scan_time.active.max = 240;
  csiPauseForScan();
  xEventGroupClearBits(wifiEvents, SCAN_DONE_BIT);
  if (esp_wifi_scan_start(&scan, false) != ESP_OK) {
    csiResumeAfterScan();
    return false;
  }
  // Short waits so a console command or an ESP-SDR attach can stop a pass early; without this a
  // 5 GHz pass blocks the USB console for seconds on the radio-only image.
  EventBits_t done = 0;
  unsigned long deadline = nowMs() + scanDeadline();
  while (nowMs() < deadline) {
    EventBits_t bits =
        xEventGroupWaitBits(wifiEvents, SCAN_DONE_BIT, pdTRUE, pdTRUE, pdMS_TO_TICKS(50));
    if ((bits & SCAN_DONE_BIT) != 0) {
      done = bits;
      break;
    }
    if (consolePeekInput()) {
      esp_wifi_scan_stop();
      esp_wifi_clear_ap_list();
      csiResumeAfterScan();
      return false;
    }
  }
  if ((done & SCAN_DONE_BIT) == 0) {
    esp_wifi_scan_stop();
    esp_wifi_clear_ap_list();
    csiResumeAfterScan();
    return false;
  }
  uint16_t found = 0;
  if (esp_wifi_scan_get_ap_num(&found) != ESP_OK || found == 0) {
    esp_wifi_clear_ap_list();
    csiResumeAfterScan();
    return false;
  }
  wifi_ap_record_t *records = (wifi_ap_record_t *)malloc(sizeof(wifi_ap_record_t) * (size_t)found);
  if (records != nullptr) {
    uint16_t got = found;
    if (esp_wifi_scan_get_ap_records(&got, records) == ESP_OK) {
      // Only the strongest travel: the host caps its table at MAX_AP_LINES too, and one line
      // per network down a 115200 wire must not overrun the host's receive ring.
      int send = got < MAX_AP_LINES ? (int)got : MAX_AP_LINES;
      for (int i = 0; i < send; i++) {
        char bssid[18];
        snprintf(bssid, sizeof(bssid), "%02X:%02X:%02X:%02X:%02X:%02X", records[i].bssid[0],
                 records[i].bssid[1], records[i].bssid[2], records[i].bssid[3],
                 records[i].bssid[4], records[i].bssid[5]);
        char ssid[33];
        copyText(ssid, sizeof(ssid), (const char *)records[i].ssid,
                 strnlen((const char *)records[i].ssid, sizeof(records[i].ssid)));
        if (ssid[0] != '\0') {
          linkSend("A %s %d %d %s\n", bssid, records[i].rssi, records[i].primary, ssid);
        } else {
          linkSend("A %s %d %d\n", bssid, records[i].rssi, records[i].primary);
        }
      }
      wifiCount = (int)got;
      say("APs found: %d\r\n", (int)got);
    }
    free(records);
  }
  esp_wifi_clear_ap_list();
  csiResumeAfterScan();
  return true;
}

static void remoteLoop() {
  unsigned long lastScan = 0;
  unsigned long lastBeat = 0;
  while (true) {
    unsigned long now = nowMs();
    if (lastBeat == 0 || now - lastBeat >= 2000) {
      lastBeat = now;
      linkSend("H\n");
    }
    if (!radioPaused && (lastScan == 0 || now - lastScan >= REMOTE_SCAN_MS) &&
        !consolePeekInput()) {
      lastScan = now;
#if SENSOR_DUAL_BAND
      // This image is the rig's 5 GHz radio: the C3 host hears 2.4 GHz and BLE itself. A beat
      // after the pass says the wire is alive even after a long scan.
      bandSelect(WIFI_BAND_MODE_5G_ONLY);
      remoteBandScan();
      linkSend("H\n");
#else
      remoteBandScan();
#endif
    }
    // The wire is read before the console. This image never reaches the main loop that normally
    // pumps it, so without this call the receive ring fills and is never parsed - the far end's
    // beats go unread and this end reports a dead cable that is in fact working.
    linkPump();
    // A cable still works: the console verbs are how this chip is checked on a bench.
    consolePump();
    vTaskDelay(pdMS_TO_TICKS(10));
  }
}
#endif  // SENSOR_REMOTE_RADIO

// ---------------------------------------------------------------- CSI (channel state information)
//
// A normal scan only gives one RSSI per network. With CSI enabled the Wi-Fi radio also reports the
// per-subcarrier channel response of every packet it receives: 52-64 OFDM subcarriers, each a
// complex amplitude and phase. A person moving between the access point and this board changes
// those values, which is what makes through-wall motion and presence detection possible.
//
// CSI only works while promiscuous mode is on, so this build turns that on and leaves it on while
// CSI is active. Summaries are captured in the driver callback, queued, and printed from the main
// loop at most four times a second so the 115200 console is not flooded:
//
//     CSI <bssid> <ch> <rssi> <variance> <doppler_hz> <subcarrier_b64>
//
// The base64 payload is 32 pairs of bytes: one amplitude byte (0-255) and one phase byte
// (0-255 mapped to -pi..+pi). Esp32Console on the app side decodes the same shape.

#if !SENSOR_BLE_ONLY && !SENSOR_REMOTE_RADIO && defined(CONFIG_ESP_WIFI_CSI_ENABLED)
#define SENSOR_CSI 1
#else
#define SENSOR_CSI 0
#endif

#if SENSOR_CSI
static const int CSI_OUT_SUB = 32;
static const int CSI_IN_MAX = 64;
static const int CSI_QUEUE_LEN = 8;
// At most four lines a second: each line is about 130 bytes, so this stays under 1 kB/s.
static const unsigned long CSI_MIN_GAP_MS = 250;

struct CsiSummary {
  uint8_t mac[6];
  uint8_t ch;
  int8_t rssi;
  float variance;
  float doppler;
  uint8_t payload[CSI_OUT_SUB * 2];
};

struct CsiPrev {
  uint8_t mac[6];
  bool valid;
  float phase[CSI_IN_MAX];
  unsigned long atUs;
};

static QueueHandle_t csiQueue = nullptr;
static wifi_csi_config_t csiCfg = {};
static volatile bool csiOn = false;
static unsigned long csiFrames = 0;
static unsigned long csiLines = 0;
static unsigned long csiLastCaptureMs = 0;
static CsiPrev csiPrev[4];
static int csiPrevNext = 0;

/** One CSI frame into a compact summary, captured in the Wi-Fi task. */
static void csiRxCb(void *ctx, wifi_csi_info_t *info) {
  (void)ctx;
  if (!csiOn || info == nullptr || info->buf == nullptr || info->len < 4) return;
  unsigned long now = nowMs();
  if (csiLastCaptureMs != 0 && now - csiLastCaptureMs < CSI_MIN_GAP_MS) return;
  csiLastCaptureMs = now;
  csiFrames++;

  int pairs = info->len / 2;
  if (pairs > CSI_IN_MAX) pairs = CSI_IN_MAX;
  if (pairs < 2) return;
  float amps[CSI_IN_MAX];
  float phases[CSI_IN_MAX];
  double sum = 0.0;
  double sum2 = 0.0;
  for (int i = 0; i < pairs; i++) {
    // The driver buffer is int8 pairs: imaginary first, then real.
    float im = (float)((int8_t)info->buf[2 * i]);
    float re = (float)((int8_t)info->buf[2 * i + 1]);
    amps[i] = sqrtf(re * re + im * im);
    phases[i] = atan2f(im, re);
    sum += amps[i];
    sum2 += (double)amps[i] * amps[i];
  }
  double mean = sum / pairs;
  double variance = sum2 / pairs - mean * mean;
  if (variance < 0.0) variance = 0.0;

  // Doppler from the mean phase change since the last frame of this transmitter.
  unsigned long nowUs = (unsigned long)esp_timer_get_time();
  CsiPrev *slot = nullptr;
  for (int i = 0; i < 4; i++) {
    if (csiPrev[i].valid && memcmp(csiPrev[i].mac, info->mac, 6) == 0) {
      slot = &csiPrev[i];
      break;
    }
  }
  float doppler = 0.0f;
  if (slot != nullptr && nowUs > slot->atUs) {
    double dt = (double)(nowUs - slot->atUs) / 1e6;
    if (dt > 0.001) {
      double sumPhase = 0.0;
      for (int i = 0; i < pairs; i++) {
        double d = (double)phases[i] - (double)slot->phase[i];
        while (d > 3.14159265) d -= 6.2831853;
        while (d < -3.14159265) d += 6.2831853;
        sumPhase += d;
      }
      doppler = (float)(sumPhase / pairs / (6.2831853 * dt));
      if (doppler > 500.0f) doppler = 500.0f;
      if (doppler < -500.0f) doppler = -500.0f;
    }
  }
  if (slot == nullptr) {
    slot = &csiPrev[csiPrevNext];
    csiPrevNext = (csiPrevNext + 1) % 4;
  }
  memcpy(slot->mac, info->mac, 6);
  slot->valid = true;
  slot->atUs = nowUs;
  for (int i = 0; i < pairs; i++) slot->phase[i] = phases[i];

  CsiSummary s = {};
  memcpy(s.mac, info->mac, 6);
  s.ch = info->rx_ctrl.channel;
  s.rssi = info->rx_ctrl.rssi;
  s.variance = (float)variance;
  s.doppler = doppler;
  for (int k = 0; k < CSI_OUT_SUB; k++) {
    int src = (k * (pairs - 1)) / (CSI_OUT_SUB - 1);
    int amp = (int)(amps[src] * 1.4f);
    if (amp < 0) amp = 0;
    if (amp > 255) amp = 255;
    int ph = (int)((phases[src] + 3.14159265f) / 6.2831853f * 255.0f);
    if (ph < 0) ph = 0;
    if (ph > 255) ph = 255;
    s.payload[2 * k] = (uint8_t)amp;
    s.payload[2 * k + 1] = (uint8_t)ph;
  }
  if (csiQueue != nullptr) xQueueSend(csiQueue, &s, 0);
}

static void base64Encode(const uint8_t *in, int len, char *out) {
  static const char T[] =
      "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
  int o = 0;
  for (int i = 0; i < len; i += 3) {
    uint32_t v = ((uint32_t)in[i]) << 16;
    if (i + 1 < len) v |= ((uint32_t)in[i + 1]) << 8;
    if (i + 2 < len) v |= (uint32_t)in[i + 2];
    out[o++] = T[(v >> 18) & 63];
    out[o++] = T[(v >> 12) & 63];
    out[o++] = (i + 1 < len) ? T[(v >> 6) & 63] : '=';
    out[o++] = (i + 2 < len) ? T[v & 63] : '=';
  }
  out[o] = '\0';
}

/** Turns queued summaries into console lines. Called from the main loop. */
static void csiDrain() {
  if (csiQueue == nullptr) return;
  CsiSummary s;
  while (xQueueReceive(csiQueue, &s, 0) == pdTRUE) {
    char b64[96];
    base64Encode(s.payload, sizeof(s.payload), b64);
    say("CSI %02X:%02X:%02X:%02X:%02X:%02X %d %d %.2f %.1f %s\r\n", s.mac[0], s.mac[1],
        s.mac[2], s.mac[3], s.mac[4], s.mac[5], (int)s.ch, (int)s.rssi, s.variance, s.doppler,
        b64);
    csiLines++;
  }
}

static bool csiEnable() {
  if (csiOn) return true;
  if (csiQueue == nullptr) csiQueue = xQueueCreate(CSI_QUEUE_LEN, sizeof(CsiSummary));
  wifi_csi_config_t cfg = {};
#if defined(CONFIG_SOC_WIFI_HE_SUPPORT) && CONFIG_SOC_WIFI_HE_SUPPORT
  // HE Wi-Fi PHYs (ESP32-C5) use the acquire bitfield layout instead of the
  // legacy lltf/htltf switches.
  cfg.enable = 1;
  cfg.acquire_csi_legacy = 1;
  cfg.acquire_csi_ht20 = 1;
  cfg.acquire_csi_ht40 = 1;
#if CONFIG_SOC_WIFI_MAC_VERSION_NUM == 3
  cfg.acquire_csi_vht = 1;
#endif
  cfg.acquire_csi_su = 1;
  cfg.acquire_csi_mu = 1;
  cfg.acquire_csi_dcm = 1;
  cfg.acquire_csi_beamformed = 1;
  cfg.dump_ack_en = 0;
#else
  cfg.lltf_en = true;
  cfg.htltf_en = true;
  cfg.stbc_htltf2_en = true;
  cfg.ltf_merge_en = true;
  cfg.channel_filter_en = false;
  cfg.manu_scale = false;
  cfg.shift = 0;
#endif
  csiCfg = cfg;
  // CSI only arrives while promiscuous mode is on.
  esp_err_t err = esp_wifi_set_promiscuous(true);
  if (err == ESP_OK) err = esp_wifi_set_csi_rx_cb(&csiRxCb, nullptr);
  if (err == ESP_OK) err = esp_wifi_set_csi_config(&csiCfg);
  if (err == ESP_OK) err = esp_wifi_set_csi(true);
  if (err != ESP_OK) {
    say("csi: unavailable (%d)\r\n", (int)err);
    return false;
  }
  csiOn = true;
  return true;
}

static void csiDisable() {
  if (!csiOn) return;
  esp_wifi_set_csi(false);
  esp_wifi_set_csi_rx_cb(nullptr, nullptr);
  esp_wifi_set_promiscuous(false);
  csiOn = false;
}

// On C5 a scan returns no APs while CSI and promiscuous mode are active, so CSI is parked for
// the pass and switched back on afterwards.
static void csiPauseForScan() {
#if defined(CONFIG_IDF_TARGET_ESP32C5)
  if (!csiOn) return;
  esp_wifi_set_promiscuous(false);
  vTaskDelay(pdMS_TO_TICKS(30));
#endif
}

static void csiResumeAfterScan() {
#if defined(CONFIG_IDF_TARGET_ESP32C5)
  if (!csiOn) return;
  esp_wifi_set_promiscuous(true);
#endif
}

static void csiStatus() {
  say("csi: %s, frames %lu, lines %lu\r\n", csiOn ? "on" : "off", csiFrames, csiLines);
}
#else
static bool csiEnable() {
  say("csi: this image has no CSI\r\n");
  return false;
}
static void csiDisable() {}
static void csiPauseForScan() {}
static void csiResumeAfterScan() {}
static void csiStatus() { say("csi: off (not in this image)\r\n"); }
static void csiDrain() {}
#endif

// ---------------------------------------------------------------- BLE

struct BleEntry {
  char addr[18];
  char name[33];
  int rssi;
};

static BleEntry bleTop[MAX_BLE_LINES];
static int bleTopCount = 0;
static int bleSeen = 0;

static bool bleSynced = false;
static uint8_t ownAddrType = BLE_OWN_ADDR_PUBLIC;
static SemaphoreHandle_t discDone = nullptr;

static void addrText(const ble_addr_t &addr, char *out, size_t size) {
  // NimBLE keeps the bytes least significant first; the canonical form is the reverse.
  snprintf(out, size, "%02X:%02X:%02X:%02X:%02X:%02X", addr.val[5], addr.val[4], addr.val[3],
           addr.val[2], addr.val[1], addr.val[0]);
}

static void bleRemember(const char *addr, const char *name, size_t nameLen, int rssi) {
  int at = 0;
  while (at < bleTopCount && bleTop[at].rssi >= rssi) at++;
  if (at >= MAX_BLE_LINES) return;
  int last = bleTopCount < MAX_BLE_LINES ? bleTopCount : MAX_BLE_LINES - 1;
  for (int i = last; i > at; i--) bleTop[i] = bleTop[i - 1];
  snprintf(bleTop[at].addr, sizeof(bleTop[at].addr), "%s", addr);
  copyText(bleTop[at].name, sizeof(bleTop[at].name), name, nameLen);
  bleTop[at].rssi = rssi;
  if (bleTopCount < MAX_BLE_LINES) bleTopCount++;
}

// ---------------------------------------------------------------- Remote ID

// ASTM F3411 "Open Drone ID" rides in BLE as service data under the 16-bit UUID 0xFFFA, one
// message per advertisement - so a drone's identity and its position arrive in different packets
// and are merged per advertiser here. Only what can be shown is decoded: the broadcast identity
// and the position. A drone that has only named itself is still a finding.
//
// Printed in a shape Esp32Console.kt reads, and kept on its own line prefix (`RID`, not `BLE`) so
// a drone's position is never mistaken for the board's own fix:
//
//     Remote ID: <n>
//     RID <addr> RSSI <dbm> ID=<uas id> LAT=<deg> LON=<deg> ALT=<m>

static const int MAX_RID_LINES = 8;
static const uint16_t RID_SERVICE_UUID = 0xFFFA;

struct RidEntry {
  char addr[18];
  char uasId[24];
  double lat;
  double lon;
  float altM;
  bool hasPos;
  int rssi;
};

static RidEntry ridTop[MAX_RID_LINES];
static int ridCount = 0;

static uint16_t le16(const uint8_t *p) { return (uint16_t)(p[0] | (p[1] << 8)); }

static int32_t le32(const uint8_t *p) {
  return (int32_t)((uint32_t)p[0] | ((uint32_t)p[1] << 8) | ((uint32_t)p[2] << 16) |
                   ((uint32_t)p[3] << 24));
}

/** One ODID message into an entry; `b` is the body after the type/version byte. */
static void ridMessage(int type, const uint8_t *b, size_t n, RidEntry *e) {
  if (type == 0 && n >= 2) {
    // Basic ID: the UAS id is ASCII, 20 bytes at most and often shorter, padded with zeros.
    char id[sizeof(e->uasId)] = {};
    size_t j = 0;
    for (size_t i = 1; i < n && i <= 20 && j + 1 < sizeof(id); i++) {
      if (b[i] >= 0x20 && b[i] <= 0x7E) id[j++] = (char)b[i];
    }
    if (j > 0) {
      id[j] = '\0';
      snprintf(e->uasId, sizeof(e->uasId), "%s", id);
    }
  } else if (type == 1 && n >= 16) {
    // Location/Vector: latitude and longitude are int32 degrees * 1e7, and altitude is
    // (raw - 1000) / 2 m with 0 meaning "unknown". Both zero means no position yet.
    int32_t latRaw = le32(&b[4]);
    int32_t lonRaw = le32(&b[8]);
    uint16_t geo = le16(&b[14]);
    if (latRaw != 0 && lonRaw != 0) {
      e->lat = (double)latRaw / 1e7;
      e->lon = (double)lonRaw / 1e7;
      e->hasPos = true;
    }
    if (geo != 0 && geo != 0xFFFF) e->altM = (float)((int)geo - 1000) / 2.0f;
  }
}

/** The messages one service-data payload carries: a single message or a message pack. */
static void ridPayload(const uint8_t *p, size_t n, RidEntry *e) {
  if (n == 0) return;
  if (((p[0] >> 4) & 0x0F) == 0x0F) {
    size_t i = 1;
    while (i + 1 < n) {
      int type = (p[i] >> 4) & 0x0F;
      size_t size = p[i + 1];
      if (size == 0 || i + 2 + size > n) break;
      ridMessage(type, &p[i + 2], size, e);
      i += 2 + size;
    }
    return;
  }
  ridMessage((p[0] >> 4) & 0x0F, &p[1], n - 1, e);
}

/** The entry for an advertiser, created if this sweep still has room for it. */
static RidEntry *ridSlot(const char *addr) {
  for (int i = 0; i < ridCount; i++) {
    if (strcmp(ridTop[i].addr, addr) == 0) return &ridTop[i];
  }
  if (ridCount >= MAX_RID_LINES) return nullptr;
  RidEntry *e = &ridTop[ridCount++];
  memset(e, 0, sizeof(*e));
  snprintf(e->addr, sizeof(e->addr), "%s", addr);
  return e;
}

/**
 * Every advertisement is checked: Remote ID is one service-data field inside it, and a scan that
 * only counted advertisers would walk past the drone overhead.
 */
static void ridFromAdv(const ble_addr_t &addr, const uint8_t *data, size_t len, int rssi) {
  size_t i = 0;
  while (i + 1 < len) {
    uint8_t fieldLen = data[i];
    if (fieldLen == 0 || i + fieldLen >= len) break;
    // Service Data - 16-bit UUID, then the UUID, then the ODID payload.
    if (data[i + 1] == 0x16 && fieldLen >= 4 && le16(&data[i + 2]) == RID_SERVICE_UUID) {
      char text[18];
      addrText(addr, text, sizeof(text));
      RidEntry *e = ridSlot(text);
      if (e != nullptr) {
        e->rssi = rssi;
        ridPayload(&data[i + 4], (size_t)fieldLen - 3, e);
      }
      return;
    }
    i += (size_t)fieldLen + 1;
  }
}

static void ridPrint() {
  say("Remote ID: %d\r\n", ridCount);
  for (int i = 0; i < ridCount; i++) {
    RidEntry &e = ridTop[i];
    if (e.uasId[0] != '\0' && e.hasPos) {
      say("RID %s RSSI %d ID=%s LAT=%.6f LON=%.6f ALT=%.0f\r\n", e.addr, e.rssi, e.uasId, e.lat,
          e.lon, e.altM);
    } else if (e.uasId[0] != '\0') {
      say("RID %s RSSI %d ID=%s\r\n", e.addr, e.rssi, e.uasId);
    } else if (e.hasPos) {
      say("RID %s RSSI %d LAT=%.6f LON=%.6f ALT=%.0f\r\n", e.addr, e.rssi, e.lat, e.lon, e.altM);
    }
  }
}

/** The local name out of one advertising payload, if it carries one. */
static void nameFromAdv(const uint8_t *data, size_t len, char *out, size_t size) {
  out[0] = '\0';
  size_t i = 0;
  while (i + 1 < len) {
    uint8_t fieldLen = data[i];
    if (fieldLen == 0) break;
    uint8_t type = data[i + 1];
    if ((type == 0x08 || type == 0x09) && fieldLen > 1) {
      size_t nameLen = fieldLen - 1;
      if (i + 2 + nameLen > len) nameLen = len - i - 2;
      copyText(out, size, (const char *)&data[i + 2], nameLen);
      return;
    }
    i += (size_t)fieldLen + 1;
  }
}

/**
 * Packs the telemetry exactly as Esp32Codec.decode expects it: company id, "SG", version, then
 * little-endian latitude, longitude, altitude, satellites, HDOP, battery and flags.
 */
static void buildAdvert(uint8_t *b) {
  b[0] = 0xFF;
  b[1] = 0xFF;  // company id 0xFFFF, little-endian
  b[2] = 'S';
  b[3] = 'G';
  b[4] = 0x01;  // protocol version

  int32_t lat = gpsFix ? (int32_t)(gpsLat * 1e7) : 0;
  int32_t lon = gpsFix ? (int32_t)(gpsLon * 1e7) : 0;
  int16_t alt = gpsFix ? (int16_t)gpsAlt : 0;
  memcpy(&b[5], &lat, 4);
  memcpy(&b[9], &lon, 4);
  memcpy(&b[13], &alt, 2);
  b[15] = (uint8_t)(gpsSats < 0 ? 0 : (gpsSats > 255 ? 255 : gpsSats));
  b[16] = gpsHdop > 0.0f
              ? (uint8_t)((int)(gpsHdop * 10.0f) < 1 ? 1 : ((int)(gpsHdop * 10.0f) > 254
                                                               ? 254
                                                               : (int)(gpsHdop * 10.0f)))
              : 0xFF;
  b[17] = 0xFF;  // no battery sense on a mini board

  uint8_t flags = 0;
  if (gpsFix) flags |= 0x01;
  if (wifiCount > 0) flags |= 0x02;
  if (bleCount > 0) flags |= 0x04;
  b[18] = flags;
  b[19] = (uint8_t)(wifiCount & 0xFF);
  b[20] = (uint8_t)((wifiCount >> 8) & 0xFF);
  b[21] = (uint8_t)(bleCount & 0xFF);
  b[22] = (uint8_t)((bleCount >> 8) & 0xFF);
}

static uint8_t advLast[23];
static bool advHave = false;

#if !SENSOR_BLE_ONLY
// Only a dual-band sweep parks the advertisement; a BLE-only build never asks.
static bool advActive() { return bleSynced && ble_gap_adv_active() != 0; }
#endif

static int onAdvEvent(struct ble_gap_event *event, void *arg) {
  (void)event;
  (void)arg;
  return 0;
}

/**
 * (Re)starts the advertisement with the current telemetry.
 *
 * The telemetry goes in the advertisement and the name in the scan response: 23 bytes of
 * manufacturer data plus the flags is 27, which fits a legacy 31-byte advertisement, while both
 * of them together does not, and a payload the controller rejects is an advertisement nobody
 * hears.
 */
static void advRestart(bool force) {
  if (!bleSynced) return;
  uint8_t b[23];
  buildAdvert(b);
  if (!force && advHave && memcmp(b, advLast, sizeof(b)) == 0 && ble_gap_adv_active()) return;
  memcpy(advLast, b, sizeof(b));
  advHave = true;

  ble_gap_adv_stop();

  struct ble_hs_adv_fields fields = {};
  fields.flags = BLE_HS_ADV_F_DISC_GEN | BLE_HS_ADV_F_BREDR_UNSUP;
  fields.mfg_data = b;
  fields.mfg_data_len = sizeof(b);
  if (ble_gap_adv_set_fields(&fields) != 0) return;

  struct ble_hs_adv_fields rsp = {};
  rsp.name = (const uint8_t *)deviceName;
  rsp.name_len = (uint8_t)strlen(deviceName);
  rsp.name_is_complete = 1;
  if (ble_gap_adv_rsp_set_fields(&rsp) != 0) return;

  struct ble_gap_adv_params params = {};
  params.conn_mode = BLE_GAP_CONN_MODE_NON;
  params.disc_mode = BLE_GAP_DISC_MODE_GEN;
  ble_gap_adv_start(ownAddrType, nullptr, BLE_HS_FOREVER, &params, onAdvEvent, nullptr);
}

static int onDisc(struct ble_gap_event *event, void *arg) {
  (void)arg;
  switch (event->type) {
    case BLE_GAP_EVENT_DISC: {
      char addr[18];
      char name[33];
      addrText(event->disc.addr, addr, sizeof(addr));
      nameFromAdv(event->disc.data, event->disc.length_data, name, sizeof(name));
      // Same payload, second listen: a drone overhead is an advertiser like any other.
      ridFromAdv(event->disc.addr, event->disc.data, event->disc.length_data, event->disc.rssi);
      bleSeen++;
      TRACE("trace: adv %s rssi %d\r\n", addr, event->disc.rssi);
      bleRemember(addr, name, strlen(name), event->disc.rssi);
      return 0;
    }
    case BLE_GAP_EVENT_DISC_COMPLETE:
      if (discDone != nullptr) xSemaphoreGive(discDone);
      return 0;
    default:
      return 0;
  }
}

/**
 * A passive BLE sweep.
 *
 * Passive on purpose: sweeping is listening, and answering a scan request would both cost air
 * time and make the board visible as an active prober. The scan is bounded by the controller's
 * own timer, so a controller that stops reporting still returns here and the board keeps
 * answering its console.
 */
static int bleSweep(bool list) {
  if (!bleSynced) return 0;
  if (list) {
    bleTopCount = 0;
    bleSeen = 0;
    // The listing is a fresh window: a drone that has left this sweep is not this sweep's finding.
    ridCount = 0;
  }
  struct ble_gap_disc_params params = {};
  params.itvl = 100;
  params.window = 80;
  params.passive = 1;
  params.filter_duplicates = 1;
  if (discDone != nullptr) xSemaphoreTake(discDone, 0);
  int rc = ble_gap_disc(ownAddrType, BLE_SCAN_MS, &params, onDisc, nullptr);
  TRACE("trace: disc rc %d synced %d\r\n", rc, (int)bleSynced);
  if (rc != 0) return 0;
  if (discDone != nullptr) xSemaphoreTake(discDone, pdMS_TO_TICKS(BLE_SCAN_MS + 1000));
  TRACE("trace: disc seen %d\r\n", bleSeen);

  bleCount = bleSeen;
  // A scan can leave the controller's advertising state changed: restart it only when it has
  // actually stopped.
  if (!ble_gap_adv_active()) advRestart(true);
  if (!list) return bleCount;

  say("BLE devices: %d\r\n", bleCount);
  for (int i = 0; i < bleTopCount; i++) {
    // An advertiser with no name in its packet is still a finding; printing an empty NAME= only
    // gives the parser a field with nothing in it.
    if (bleTop[i].name[0] != '\0') {
      say("BLE %s RSSI %d NAME=%s\r\n", bleTop[i].addr, bleTop[i].rssi, bleTop[i].name);
    } else {
      say("BLE %s RSSI %d\r\n", bleTop[i].addr, bleTop[i].rssi);
    }
  }
  if (bleCount > bleTopCount) say("; %d more not listed\r\n", bleCount - bleTopCount);
  ridPrint();
  return bleCount;
}

static void onBleSync() {
  ble_hs_util_ensure_addr(0);
  int rc = ble_hs_id_infer_auto(0, &ownAddrType);
  if (rc != 0) ownAddrType = BLE_OWN_ADDR_PUBLIC;
  bleSynced = true;
  advRestart(true);
}

static void onBleReset(int reason) {
  (void)reason;
  bleSynced = false;
}

static void bleHostTask(void *param) {
  (void)param;
  nimble_port_run();
  nimble_port_freertos_deinit();
}

// ---------------------------------------------------------------- console

static void printStatus() {
  say("%s v%s esp32 (%s)\r\n", FW_TAG, FW_VERSION, CHIP_NAME);
#if !SENSOR_BLE_ONLY
  say("APs found: %d\r\n", wifiCount);
#endif
  say("BLE devices: %d\r\n", bleCount);
#if SENSOR_REMOTE_RADIO
  // The GPS module stays on the C3 host, so this image never claims a receiver.
  printFix();
#else
  printFix();
  say("GPS pin: %d baud: %d\r\n", gpsPin, gpsBaud);
#endif
  printLink();
  csiStatus();
}

static void printHelp() {
  say("%s v%s esp32 (%s)\r\n", FW_TAG, FW_VERSION, CHIP_NAME);
  say("commands: help status gps scan scanap blescan bledetect stopscan gpspin <n> gpsbaud <n> "
      "link linkpins <rx> <tx> band <2|5|auto> csi csion csioff save reboot\r\n");
  say("USB ESP-SDR: SYNC INFO CAPS FREQ CAP16 RELEASE\r\n");
}

static void saveConfig() {
  prefsPut("gpspin", gpsPin);
  prefsPut("gpsbaud", gpsBaud);
  prefsPut("linkrx", linkRxPin);
  prefsPut("linktx", linkTxPin);
}

static bool equalsIgnoreCase(const char *a, const char *b) {
  while (*a != '\0' && *b != '\0') {
    char ca = (*a >= 'A' && *a <= 'Z') ? (char)(*a + 32) : *a;
    char cb = (*b >= 'A' && *b <= 'Z') ? (char)(*b + 32) : *b;
    if (ca != cb) return false;
    a++;
    b++;
  }
  return *a == '\0' && *b == '\0';
}

static void handleConsole(char *line) {
#if !SENSOR_BLE_ONLY
  // ESP-SDR protocol lines (SYNC/INFO/CAPS/FREQ/CAP16...) take over the radio for one
  // session. Checked before trimming so the protocol sees its exact lines.
  if (sdrIsCommand(line)) {
#if SENSOR_CSI
    const bool hadCsi = csiOn;
    csiDisable();
#endif
    sdrServeLine(line);
#if SENSOR_CSI
    if (hadCsi) csiEnable();
#endif
    return;
  }
#endif
  // Trim both ends: a console that sends "scan " means the same as "scan".
  while (*line == ' ') line++;
  size_t len = strlen(line);
  while (len > 0 && (line[len - 1] == ' ' || line[len - 1] == '\t')) line[--len] = '\0';

  if (len == 0) {
    // A panel that has just opened is talking to a board that booted long ago, so one blank line
    // is treated as "who are you": banner, command list and the current GPS setting.
    printHelp();
    say("GPS pin: %d baud: %d\r\n", gpsPin, gpsBaud);
    return;
  }

  char *arg = strchr(line, ' ');
  if (arg != nullptr) {
    *arg = '\0';
    arg++;
    while (*arg == ' ') arg++;
  }
  const char *verb = line;

  if (equalsIgnoreCase(verb, "help") || equalsIgnoreCase(verb, "?")) {
    printHelp();
  } else if (equalsIgnoreCase(verb, "version") || equalsIgnoreCase(verb, "chipinfo")) {
    say("%s v%s esp32 (%s)\r\n", FW_TAG, FW_VERSION, CHIP_NAME);
  } else if (equalsIgnoreCase(verb, "status")) {
    printStatus();
  } else if (equalsIgnoreCase(verb, "scan") || equalsIgnoreCase(verb, "scanap")) {
    wifiSweep(true);
  } else if (equalsIgnoreCase(verb, "blescan") || equalsIgnoreCase(verb, "bledetect")) {
    bleSweep(true);
  } else if (equalsIgnoreCase(verb, "stopscan")) {
    // Nothing is ever left running: every sweep above is one blocking pass that has already
    // finished printing by the time the next command is read.
    say("no sweep running\r\n");
  } else if (equalsIgnoreCase(verb, "gps")) {
    printFix();
  } else if (equalsIgnoreCase(verb, "gpspin")) {
    int pin = arg != nullptr ? atoi(arg) : -1;
    // 0 is a real pin; the check is on the parse, not the value. Beyond 48 nothing on either chip
    // can drive a UART, so a typo is rejected rather than saved.
    if (arg == nullptr || pin < 0 || pin > 48) {
      say("GPS pin: %d (give gpspin <0-48>)\r\n", gpsPin);
      return;
    }
    if (pin == 20 || pin == 21) {
      // These pads are spoken for on a mini board; using one kills the console.
      say("GPS pin: %d rejected, reserved on a mini board\r\n", pin);
      return;
    }
    gpsPin = pin;
    gpsBegin();
    saveConfig();
    say("GPS pin: %d baud: %d\r\n", gpsPin, gpsBaud);
  } else if (equalsIgnoreCase(verb, "gpsbaud")) {
    int rate = arg != nullptr ? atoi(arg) : 0;
    if (rate < 1200 || rate > 921600) {
      say("GPS baud: %d (give gpsbaud <1200-921600>)\r\n", gpsBaud);
      return;
    }
    gpsBaud = rate;
    gpsBegin();
    saveConfig();
    say("GPS pin: %d baud: %d\r\n", gpsPin, gpsBaud);
  } else if (equalsIgnoreCase(verb, "link")) {
    printLink();
  } else if (equalsIgnoreCase(verb, "csi")) {
    csiStatus();
  } else if (equalsIgnoreCase(verb, "csion")) {
    csiEnable();
    csiStatus();
  } else if (equalsIgnoreCase(verb, "csioff")) {
    csiDisable();
    csiStatus();
  } else if (equalsIgnoreCase(verb, "band")) {
#if SENSOR_DUAL_BAND && !SENSOR_BLE_ONLY
    if (arg == nullptr) {
      wifi_band_mode_t now = WIFI_BAND_MODE_AUTO;
      esp_wifi_get_band_mode(&now);
      say("band: %s (give band 2, band 5 or band auto)\r\n", bandName(now));
    } else if (arg[0] == '5') {
      bandProbe(WIFI_BAND_MODE_5G_ONLY);
    } else if (arg[0] == '2') {
      bandProbe(WIFI_BAND_MODE_2G_ONLY);
    } else {
      bandProbe(WIFI_BAND_MODE_AUTO);
    }
#else
    say("band: this image has no radio to move\r\n");
#endif
  } else if (equalsIgnoreCase(verb, "linkpins")) {
    // Two numbers, in the order this board reads them: rx then tx. A link that stays silent after
    // flashing is usually the two wires swapped, and this swaps them without a rebuild.
    int rx = -1;
    int tx = -1;
    if (arg != nullptr) {
      rx = atoi(arg);
      const char *sp = strchr(arg, ' ');
      if (sp != nullptr) tx = atoi(sp + 1);
    }
    if (rx < 0 || tx < 0 || rx > 48 || tx > 48 || rx == tx) {
      say("link pins: rx %d tx %d (give linkpins <rx> <tx>)\r\n", linkRxPin, linkTxPin);
      return;
    }
    linkRxPin = rx;
    linkTxPin = tx;
    linkBegin();
    saveConfig();
    printLink();
  } else if (equalsIgnoreCase(verb, "save")) {
    saveConfig();
    say("saved: pin %d baud %d\r\n", gpsPin, gpsBaud);
  } else if (equalsIgnoreCase(verb, "reboot")) {
    say("rebooting\r\n");
    vTaskDelay(pdMS_TO_TICKS(100));
    esp_restart();
  } else {
    say("unknown command: %s\r\n", verb);
  }
}

static char serialLine[96];
static size_t serialLen = 0;
static bool lastWasCr = false;
static uint8_t consolePushback[128];
static size_t consolePushbackLen = 0;

static void consoleFeed(const uint8_t *buf, int n) {
  for (int i = 0; i < n; i++) {
    char c = (char)buf[i];
    if (c == '\r' || c == '\n') {
      // CRLF is one line ending, not two: the second half is swallowed so a blank line prints
      // its banner once.
      if (c == '\n' && lastWasCr) {
        lastWasCr = false;
        continue;
      }
      lastWasCr = (c == '\r');
      serialLine[serialLen] = '\0';
      handleConsole(serialLine);
      serialLen = 0;
    } else {
      lastWasCr = false;
      if (serialLen < sizeof(serialLine) - 1) serialLine[serialLen++] = c;
    }
  }
}

/** Reads bytes that are already waiting without parsing them, so a scan can stop first. */
static bool consolePeekInput() {
  if (consolePushbackLen > 0) return true;
  int n = usb_serial_jtag_read_bytes(consolePushback, sizeof(consolePushback), 0);
  if (n > 0) {
    consolePushbackLen = (size_t)n;
    return true;
  }
  return false;
}

static void consolePump() {
  if (consolePushbackLen > 0) {
    size_t n = consolePushbackLen;
    consolePushbackLen = 0;
    consoleFeed(consolePushback, (int)n);
  }
  uint8_t buf[64];
  int n;
  while ((n = usb_serial_jtag_read_bytes(buf, sizeof(buf), 0)) > 0) {
    consoleFeed(buf, n);
  }
}

// ---------------------------------------------------------------- lifecycle

/**
 * Why the board started this time.
 *
 * A board that resets over and over is usually not the firmware: a brown-out is the supply or the
 * cable, and a panic is where in startup it died. Naming the reason on the first line of the boot
 * log is the difference between "it reboots" and a diagnosis.
 */
static const char *resetReasonName() {
  switch (esp_reset_reason()) {
    case ESP_RST_POWERON: return "power-on";
    case ESP_RST_EXT: return "external pin";
    case ESP_RST_SW: return "software restart";
    case ESP_RST_PANIC: return "panic (crash)";
    case ESP_RST_INT_WDT: return "interrupt watchdog";
    case ESP_RST_TASK_WDT: return "task watchdog";
    case ESP_RST_WDT: return "other watchdog";
    case ESP_RST_BROWNOUT: return "brown-out, check the supply";
    case ESP_RST_SDIO: return "sdio";
    default: return "unknown";
  }
}

static void wifiBegin() {
#if SENSOR_BLE_ONLY
  return;
#else
  ESP_ERROR_CHECK(esp_netif_init());
  ESP_ERROR_CHECK(esp_event_loop_create_default());
  wifiEvents = xEventGroupCreate();
  ESP_ERROR_CHECK(
      esp_event_handler_register(WIFI_EVENT, WIFI_EVENT_SCAN_DONE, &onWifiEvent, nullptr));
  esp_netif_create_default_wifi_sta();
  wifi_init_config_t init = WIFI_INIT_CONFIG_DEFAULT();
  ESP_ERROR_CHECK(esp_wifi_init(&init));
  // Never connected: the sensor only listens, so nothing has to survive a reboot in NVS.
  ESP_ERROR_CHECK(esp_wifi_set_storage(WIFI_STORAGE_RAM));
  ESP_ERROR_CHECK(esp_wifi_set_mode(WIFI_MODE_STA));
  ESP_ERROR_CHECK(esp_wifi_start());
  esp_wifi_set_ps(WIFI_PS_NONE);
#if SENSOR_DUAL_BAND
  // The band can only be selected once the driver is started, which is exactly what the sketch
  // could not do: it asked before the wrapper had started Wi-Fi, and the call answered
  // ESP_ERR_WIFI_NOT_STARTED. The radio-only image rests on 5 GHz; a standalone C5 rests on
  // 2.4 GHz.
#if SENSOR_REMOTE_RADIO
  bandSelect(WIFI_BAND_MODE_5G_ONLY);
#else
  bandSelect(WIFI_BAND_MODE_2G_ONLY);
#endif
#endif
#endif  // SENSOR_BLE_ONLY
}

static void bleBegin() {
  if (nimble_port_init() != ESP_OK) return;
  ble_hs_cfg.sync_cb = onBleSync;
  ble_hs_cfg.reset_cb = onBleReset;
  ble_svc_gap_init();
  ble_svc_gap_device_name_set(deviceName);
  nimble_port_freertos_init(bleHostTask);
}

extern "C" void app_main(void) {
  // The app reads this console as a transcript, so it is opened before anything else: a board
  // that dies bringing up a radio has to have said something by then.
  usb_serial_jtag_driver_config_t consoleCfg = USB_SERIAL_JTAG_DRIVER_CONFIG_DEFAULT();
  usb_serial_jtag_driver_install(&consoleCfg);
  vTaskDelay(pdMS_TO_TICKS(200));

  say("\r\n%s v%s esp32 (%s)\r\n", FW_TAG, FW_VERSION, CHIP_NAME);
  say("boot: %s\r\n", resetReasonName());

  esp_err_t nvs = nvs_flash_init();
  if (nvs == ESP_ERR_NVS_NO_FREE_PAGES || nvs == ESP_ERR_NVS_NEW_VERSION_FOUND) {
    nvs_flash_erase();
    nvs_flash_init();
  }
  prefsOpen();
  gpsPin = prefsGet("gpspin", gpsPin);
  gpsBaud = prefsGet("gpsbaud", gpsBaud);
  // A pin saved by an older build, or for a different board, must not be trusted at boot: a UART
  // started on a USB or flash pad leaves the console deaf, which looks the same as a board that
  // cannot stay up. Out-of-range values fall back instead of being applied.
  if (gpsPin < 0 || gpsPin > 48 || gpsPin == 20 || gpsPin == 21) gpsPin = DEFAULT_GPS_PIN;
  if (gpsBaud < 1200 || gpsBaud > 921600) gpsBaud = 9600;
#if SENSOR_REMOTE_RADIO
  // The GPS in this rig is on the main board; starting its UART here would drive pads wired to
  // nothing on this chip.
#else
  gpsBegin();
#endif
  linkRxPin = prefsGet("linkrx", linkRxPin);
  linkTxPin = prefsGet("linktx", linkTxPin);
  if (linkRxPin < 0 || linkRxPin > 48 || linkTxPin < 0 || linkTxPin > 48 ||
      linkRxPin == linkTxPin) {
    linkRxPin = LINK_RX_PIN;
    linkTxPin = LINK_TX_PIN;
  }
  linkBegin();

  uint8_t mac[6] = {};
  esp_read_mac(mac, ESP_MAC_WIFI_STA);
  snprintf(deviceName, sizeof(deviceName), "IntelGo-%04X",
           (unsigned)((mac[4] << 8) | mac[5]));

  wifiBegin();
#if !SENSOR_BLE_ONLY
  sdrInit();
#endif
#if !SENSOR_BLE_ONLY && !SENSOR_REMOTE_RADIO
  // CSI starts with the board so the app sees summaries as soon as the cable is open. The console
  // verbs csioff and csion turn it off and on again.
  csiEnable();
#endif

#if SENSOR_REMOTE_RADIO
  // The second chip's whole life: sweep both bands, hand the findings down the wire, say it is up.
  printLink();
  say("ready\r\n");
  remoteLoop();
#endif

  discDone = xSemaphoreCreateBinary();
  bleBegin();
 

  say("GPS pin: %d baud: %d\r\n", gpsPin, gpsBaud);
#if SENSOR_BLE_ONLY
  say("radio: BLE only\r\n");
#endif
  say("type help for commands\r\n");
  say("ready\r\n");

  while (true) {
    consolePump();
    gpsPump();
    csiDrain();
    // The other chip's findings join the table between one line of this board's own work and the
    // next, so every listing carries both radios.
    linkPump();
    if (!linkArmed && bleSynced) {
      linkArmed = true;
      linkBegin();
    }
    unsigned long now = nowMs();

    if (now - lastLinkBeat >= 5000) {
      lastLinkBeat = now;
      linkSend("H\n");
    }

    // Quiet sweeps: counts and advert only, so a poll transcript is never filled with a sweep
    // nobody asked for.
#if !SENSOR_BLE_ONLY
    if (lastWifiScan == 0 || now - lastWifiScan > QUIET_WIFI_MS) {
      lastWifiScan = now;
      wifiSweep(false);
    }
#endif
    if (lastBleScan == 0 || now - lastBleScan > QUIET_BLE_MS) {
      lastBleScan = now;
      bleSweep(false);
    }
    if (lastAdvert == 0 || now - lastAdvert > ADVERT_MS) {
      lastAdvert = now;
      advRestart(false);
    }

    // A fix is repeated between polls so a phone without one of its own can still place the map,
    // and nothing is printed while there is no fix to repeat.
    if (gpsFix && (lastFixPrint == 0 || now - lastFixPrint > FIX_PRINT_MS)) {
      lastFixPrint = now;
      printFix();
    }

    vTaskDelay(pdMS_TO_TICKS(10));
  }
}
