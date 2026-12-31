// ESP-SDR burst responder for SignalSensor. Receive only: no TX path.
//
// Protocol subset the Android app uses on native USB:
//   SYNC <nonce> -> SYNC <nonce>
//   INFO -> C3SDR/C5SDR 6 burst 16380
//   CAPS -> RXLIMITS TUNEEXT RX16 IQ8 GAIN HWAGC
//   RANGE?, LIMITS?, TRANSPORT?, FREQ <MHz>, CAP16 <n> <rate>, RELEASE
// No SPEC capability is advertised, so the app requests CAP16 burst I/Q and
// computes the spectrum on the phone.
//
// Capture/tuning follows ESP-SDR (ESPARGOS/esp-sdr, GPL-3.0-or-later).

#include "sdr_mode.h"

#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <cinttypes>

#include "sdkconfig.h"
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "driver/usb_serial_jtag.h"
#include "esp_err.h"
#include "esp_rom_crc.h"
#include "esp_rom_sys.h"
#include "esp_timer.h"
#include "esp_wifi.h"
#include "heap_memory_layout.h"
#include "soc/soc.h"

#if !SENSOR_BLE_ONLY
#if defined(CONFIG_IDF_TARGET_ESP32C3)
#define SDR_CHIP "C3SDR"
#define SDR_RANGE_LO 2300
#define SDR_RANGE_HI 2600
#define SDR_RATE_JSON "[16000000]"
#define SDR_RATE_MASK 0x41u  // codes 0 (80M), 6 (16M)
#elif defined(CONFIG_IDF_TARGET_ESP32C5)
#define SDR_CHIP "C5SDR"
#define SDR_RANGE_LO 2200
#define SDR_RANGE_HI 5800
#define SDR_RATE_JSON "[40000000,20000000,10000000,8000000,4000000]"
#define SDR_RATE_MASK 0x3fu  // codes 0..5
#else
#error "ESP-SDR responder supports ESP32-C3 and ESP32-C5 only"
#endif

#define SDR_IQ_WORDS 16380u
#define SDR_IDLE_US 3500000

#if defined(CONFIG_IDF_TARGET_ESP32C3)
// Pinned C3 MAC dump aperture. Keep it out of the heap; start above the
// firmware's BSS so the heap layout checker accepts the region.
SOC_RESERVE_MEMORY_REGION(0x3fca3000, 0x3fcc0000, sdr_c3_rf_dump);
#define SDR_IQ_BUFFER ((uint32_t*)0x3fcb0000)
#define SDR_SRAM_OWNER 0x600c1020u
extern "C" {
void stop_tx_tone(unsigned);
void rom_pbus_workmode(void);
void rom_pbus_xpd_rx_on(unsigned);
void rom_pbus_xpd_tx_off(void);
void rom_set_rxclk_en(unsigned);
void set_chanfreq(unsigned mhz, unsigned cbw);
void phy_set_freq(unsigned mhz, int offset_khz);
void force_rx_gain(unsigned manual, unsigned index, unsigned);
}
static portMUX_TYPE sdrCaptureMux = portMUX_INITIALIZER_UNLOCKED;
#elif defined(CONFIG_IDF_TARGET_ESP32C5)
#include "esp_private/esp_modem_clock.h"
SOC_RESERVE_MEMORY_REGION(0x40830000, 0x40840000, sdr_c5_rf_dump);
#define SDR_IQ_BUFFER ((uint32_t*)0x40830000)
#define SDR_SRAM_OWNER 0x60095004u
extern "C" {
void adctrig(uint32_t, uint32_t, uint32_t, uint32_t, uint32_t, uint32_t, uint32_t, uint32_t, uint32_t);
void phy_stop_tx_tone(unsigned);
void phy_pbus_workmode(void);
void phy_pbus_xpd_rx_on(unsigned);
void phy_pbus_xpd_tx_off(void);
void phy_set_rxclk_en(unsigned);
void phy_set_chanfreq(unsigned mhz, unsigned mode);
void force_rx_gain(unsigned manual, unsigned index, unsigned);
}
#endif

static unsigned sdrFreq = 2437;
static bool sdrPrepared = false;
static bool sdrGainManual = false;
static unsigned sdrGainCode = 40;
static unsigned long sdrElapsedUs = 0;

static void sdrWriteRaw(const void* data, size_t len) {
  const uint8_t* p = (const uint8_t*)data;
  while (len > 0) {
    // The console driver's TX ring buffer is 256 bytes; a larger single write
    // is rejected outright by xRingbufferSend, so send small chunks.
    size_t chunk = len > 128 ? 128 : len;
    int w = usb_serial_jtag_write_bytes(p, chunk, pdMS_TO_TICKS(1000));
    if (w <= 0) return;
    p += w;
    len -= (size_t)w;
  }
}

static void sdrReply(const char* text) { sdrWriteRaw(text, strlen(text)); }

static void sdrPrepare() {
  bool isChannel = (sdrFreq >= 2412 && sdrFreq <= 2472 && ((sdrFreq - 2412) % 5) == 0) || sdrFreq == 2484;
#if defined(CONFIG_IDF_TARGET_ESP32C3)
  set_chanfreq(isChannel ? sdrFreq : 2412, 0);
  if (!isChannel) phy_set_freq(sdrFreq, 0);
  stop_tx_tone(1);
  rom_pbus_workmode();
  rom_pbus_xpd_tx_off();
  rom_pbus_xpd_rx_on(1);
  rom_set_rxclk_en(1);
#else
  (void)isChannel;
  // C5 accepts MHz directly; mode 0 is the narrow (20 MHz) channel path.
  phy_set_chanfreq(sdrFreq, 0);
  phy_stop_tx_tone(1);
  phy_pbus_workmode();
  phy_pbus_xpd_tx_off();
  phy_pbus_xpd_rx_on(1);
  phy_set_rxclk_en(1);
#endif
  esp_rom_delay_us(3000);
  force_rx_gain(sdrGainManual ? 1u : 0u, sdrGainCode, 0);
  sdrPrepared = true;
}

static bool sdrRateOk(unsigned code) {
  if (code > 9) return false;
  if ((SDR_RATE_MASK & (1u << code)) == 0) return false;
#if defined(CONFIG_IDF_TARGET_ESP32C5)
  return code <= 5;  // C5 burst clock codes 0..5
#else
  return code == 0 || code == 1 || code == 6;
#endif
}

static bool sdrAcquire(unsigned n, unsigned code) {
  if (n < 256 || n > SDR_IQ_WORDS || !sdrRateOk(code)) {
    sdrReply("ERR args\n");
    return false;
  }
  esp_wifi_set_promiscuous_rx_cb(nullptr);
  esp_wifi_set_promiscuous(true);
  if (!sdrPrepared) sdrPrepare();

  for (unsigned j = 0; j < n; j++) SDR_IQ_BUFFER[j] = 0xa5a0055au;
#if defined(CONFIG_IDF_TARGET_ESP32C5)
  for (unsigned j = 0; j < 4; j++) SDR_IQ_BUFFER[n + j] = 0x5a5aa5a5u ^ j;
#endif

  int64_t start = esp_timer_get_time();
  bool done = true;
#if defined(CONFIG_IDF_TARGET_ESP32C3)
  const uint32_t owner = REG_READ(SDR_SRAM_OWNER);
  uint32_t ctrl = 0x80000000u | (n & 0x3fffu) |
                  (code == 1 ? (1u << 15) : code == 6 ? (1u << 16) : 0u);
  taskENTER_CRITICAL(&sdrCaptureMux);
  REG_WRITE(0x60033d5c, 0);
  REG_WRITE(0x60033d90, (1u << 6) | (2u << 12) | (3u << 18));
  REG_WRITE(SDR_SRAM_OWNER, (owner & ~7u) | 2u | 8u);
  __asm__ volatile("fence rw,rw" ::: "memory");
  REG_WRITE(0x60033d5c, ctrl);
  REG_WRITE(0x60033d5c, ctrl | (1u << 19));
  REG_WRITE(0x60033d5c, ctrl);
  while ((REG_READ(0x60033d5c) & (1u << 18)) == 0 && esp_timer_get_time() - start < 20000) {}
  done = (REG_READ(0x60033d5c) & (1u << 18)) != 0;
  REG_WRITE(0x60033d5c, 0);
  REG_WRITE(SDR_SRAM_OWNER, owner);
  __asm__ volatile("fence rw,rw" ::: "memory");
  taskEXIT_CRITICAL(&sdrCaptureMux);
#else
  const uint32_t owner = REG_READ(SDR_SRAM_OWNER);
  // adctrig takes the SRAM bank that also holds Wi-Fi/BT static data. Keep
  // interrupts out while the modem owns the bank; the snapshot is < 1 ms.
  portDISABLE_INTERRUPTS();
  adctrig(n - 1u, 0, 0, code * 2u, 0, 0, 0, 0, 0);
  REG_WRITE(SDR_SRAM_OWNER, owner);
  portENABLE_INTERRUPTS();
  sdrElapsedUs = (unsigned long)(esp_timer_get_time() - start);
#endif
  sdrElapsedUs = (unsigned long)(esp_timer_get_time() - start);
  if (!done) {
    sdrReply("ERR capture_timeout\n");
    return false;
  }
  for (unsigned j = 0; j < n; j++) {
    if (SDR_IQ_BUFFER[j] == 0xa5a0055au) {
      sdrReply("ERR capture_timeout\n");
      return false;
    }
  }
#if defined(CONFIG_IDF_TARGET_ESP32C5)
  for (unsigned j = 0; j < 4; j++) {
    if (SDR_IQ_BUFFER[n + j] != (0x5a5aa5a5u ^ j)) {
      sdrReply("ERR capture_overrun\n");
      return false;
    }
  }
#endif
  return true;
}

static void sdrSendCapture(unsigned n) {
  uint8_t* p = (uint8_t*)SDR_IQ_BUFFER;
  for (unsigned j = 0; j < n; j++) {
    uint32_t w = SDR_IQ_BUFFER[j];
    p[2u * j] = (uint8_t)((w >> 2) & 0xffu);
    p[2u * j + 1u] = (uint8_t)((w >> 12) & 0xffu);
  }
  const uint32_t bytes = n * 2u;
  const uint32_t crc = esp_rom_crc32_le(0, p, bytes);
  char header[96];
  snprintf(header, sizeof header, "DATA %u %08" PRIx32 " %lu\n", n, (uint32_t)crc, sdrElapsedUs);
  sdrReply(header);
  sdrWriteRaw(p, bytes);
}

static bool sdrProcessLine(const char* raw, bool* release) {
  char line[160];
  size_t len = 0;
  while (*raw == ' ' || *raw == '\t') raw++;
  while (*raw != '\0' && len + 1 < sizeof(line)) line[len++] = *raw++;
  while (len > 0 && (line[len - 1] == ' ' || line[len - 1] == '\t' || line[len - 1] == '\r')) len--;
  line[len] = '\0';
  if (len == 0) return false;

  if (strncmp(line, "SYNC ", 5) == 0) {
    char* end = nullptr;
    unsigned long long nonce = strtoull(line + 5, &end, 10);
    if (end == line + 5) {
      sdrReply("ERR args\n");
    } else {
      char out[64];
      snprintf(out, sizeof out, "SYNC %llu\n", nonce);
      sdrReply(out);
    }
    return true;
  }
  if (strcmp(line, "INFO") == 0) {
    char out[64];
    snprintf(out, sizeof out, SDR_CHIP " 6 burst %u\n", (unsigned)SDR_IQ_WORDS);
    sdrReply(out);
    return true;
  }
  if (strcmp(line, "CAPS") == 0) {
    sdrReply("CAPS RXLIMITS TUNEEXT RX16 IQ8 GAIN HWAGC CAPPHASE\n");
    return true;
  }
  if (strcmp(line, "RANGE?") == 0) {
    char out[64];
    snprintf(out, sizeof out, "RANGE %u %u 1\n", (unsigned)SDR_RANGE_LO, (unsigned)SDR_RANGE_HI);
    sdrReply(out);
    return true;
  }
  if (strcmp(line, "LIMITS?") == 0) {
    char out[128];
    snprintf(out, sizeof out, "LIMITS {\"rates\":%s,\"bits\":[8]}\n", SDR_RATE_JSON);
    sdrReply(out);
    return true;
  }
  if (strcmp(line, "TRANSPORT?") == 0) {
    sdrReply("TRANSPORT USB 2000000\n");
    return true;
  }
  if (strcmp(line, "RELEASE") == 0) {
    sdrReply("OK\n");
    if (release) *release = true;
    return true;
  }
  if (strncmp(line, "FREQ ", 5) == 0) {
    unsigned mhz = 0;
    char extra = 0;
    if (sscanf(line + 5, "%u %c", &mhz, &extra) != 1 || mhz < SDR_RANGE_LO || mhz > SDR_RANGE_HI) {
      sdrReply("ERR range\n");
      return true;
    }
    if (mhz != sdrFreq) {
      sdrFreq = mhz;
      sdrPrepared = false;
    }
    sdrPrepare();
    sdrReply("OK\n");
    return true;
  }
  if (strncmp(line, "CAP16 ", 6) == 0) {
    unsigned n = 0, code = 0;
    char extra = 0;
    if (sscanf(line + 6, "%u %u %c", &n, &code, &extra) != 2 || !sdrRateOk(code) ||
        n < 256 || n > SDR_IQ_WORDS) {
      sdrReply("ERR args\n");
      return true;
    }
    if (sdrAcquire(n, code)) sdrSendCapture(n);
    return true;
  }
  if (strncmp(line, "GAIN ", 5) == 0) {
    if (strcmp(line, "GAIN HARDWARE") == 0) {
      sdrGainManual = false;
      sdrGainCode = 40;
    } else {
      unsigned code = 0;
      char extra = 0;
      if (sscanf(line + 5, "MANUAL %u %c", &code, &extra) != 1 || code > 127) {
        sdrReply("ERR args\n");
        return true;
      }
      sdrGainManual = true;
      sdrGainCode = code;
    }
    if (sdrPrepared) force_rx_gain(sdrGainManual ? 1u : 0u, sdrGainCode, 0);
    sdrReply("OK\n");
    return true;
  }
  if (strcmp(line, "GAIN?") == 0) {
    char out[64];
    snprintf(out, sizeof out, "GAIN %s %u\n", sdrGainManual ? "MANUAL" : "HARDWARE",
             sdrGainManual ? sdrGainCode : 40u);
    sdrReply(out);
    return true;
  }
  if (strncmp(line, "CAPPHASE", 8) == 0) {
    if (strcmp(line, "CAPPHASE?") == 0) sdrReply("CAPPHASE OFF\n");
    else sdrReply("OK\n");
    return true;
  }
  if (strncmp(line, "BANDWIDTH ", 10) == 0) {
    sdrReply("OK\n");
    return true;
  }
  sdrReply("ERR command\n");
  return false;
}

static bool sdrLooksLikeCommand(const char* line) {
  return strncmp(line, "SYNC ", 5) == 0 || strcmp(line, "INFO") == 0 || strcmp(line, "CAPS") == 0 ||
         strcmp(line, "RANGE?") == 0 || strcmp(line, "LIMITS?") == 0 ||
         strcmp(line, "TRANSPORT?") == 0 || strcmp(line, "RELEASE") == 0 ||
         strncmp(line, "FREQ ", 5) == 0 || strncmp(line, "CAP16 ", 6) == 0 ||
         strncmp(line, "GAIN", 4) == 0 || strncmp(line, "CAPPHASE", 8) == 0 ||
         strncmp(line, "BANDWIDTH ", 10) == 0;
}

bool sdrIsCommand(const char* line) { return sdrLooksLikeCommand(line); }

void sdrInit(void) {
#if defined(CONFIG_IDF_TARGET_ESP32C5)
  // adctrig() touches the BT block; hold its modem clock so each pass is fast.
  modem_clock_module_enable(PERIPH_BT_MODULE);
#endif
}

void sdrServeLine(const char* line) {
  bool release = false;
  if (!sdrProcessLine(line, &release)) {
    // STILL enters the session: a lone FREQ or CAP16 from a host that skipped SYNC.
  }
  if (release) return;

  char buf[160];
  size_t len = 0;
  int64_t lastActivity = esp_timer_get_time();
  while (!release) {
    uint8_t ch = 0;
    int r = usb_serial_jtag_read_bytes(&ch, 1, pdMS_TO_TICKS(20));
    if (r == 1) {
      if (ch == '\r' || ch == 0) continue;
      if (ch == '\n') {
        buf[len] = '\0';
        len = 0;
        const char* p = buf;
        while (*p == ' ' || *p == '\t') p++;
        if (*p != '\0') {
          const char* probe = p;
          bool isCmd = sdrLooksLikeCommand(probe);
          bool known = sdrProcessLine(p, &release);
          if (isCmd || known) lastActivity = esp_timer_get_time();
        }
      } else if (len + 1 < sizeof(buf)) {
        buf[len++] = (char)ch;
      } else {
        len = 0;
      }
    }
    if (esp_timer_get_time() - lastActivity > SDR_IDLE_US) break;
  }
  esp_wifi_set_promiscuous_rx_cb(nullptr);
  esp_wifi_set_promiscuous(false);
  sdrPrepared = false;
}

#else  // SENSOR_BLE_ONLY or no radio

bool sdrIsCommand(const char* line) {
  (void)line;
  return false;
}
void sdrServeLine(const char* line) { (void)line; }
void sdrInit(void) {}

#endif
