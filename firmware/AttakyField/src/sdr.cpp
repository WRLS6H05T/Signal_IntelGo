// ESP-SDR burst responder for the Attaky Core (ESP32-S3-WROOM-1U-N16R8).
//
// Receive-only snapshot SDR over the CH340X UART0 bridge. This implements the
// ESP-SDR protocol 6 subset the Android app uses on a bridge (SYNC, INFO,
// CAPS, TRANSPORT?, RANGE?, LIMITS?, FREQ, CAP16, RELEASE) at 2 Mbaud.
//
// The Wi-Fi MAC dump engine and PHY sequence follow ESPARGOS/esp-sdr
// (https://github.com/ESPARGOS/esp-sdr, GPL-3.0-or-later) and the Arduino
// port in BruceDevices/firmware (src/modules/wifi/sdr.cpp, GPL-3.0-or-later).
// Receive only: no TX path and no forced TX tone.
//
// Radio conflicts are avoided as follows:
//  - Only SRAM bank 1 (0x3FCC0000..0x3FCD0000) is given to the MAC dump engine
//    and is reserved from the heap at link time.
//  - BLE is deinitialised, Wi-Fi scanning/client monitor/BLE spam/honeypot and
//    USB capture are stopped, and Wi-Fi is parked promiscuous with no callback
//    before any capture.
//  - No board GPIO is touched: display, microSD, I2C, touch and UART pins stay
//    with their owners. The console RX edge interrupt only observes GPIO44.

#include "sdr.h"

#include <Arduino.h>
#include <WiFi.h>
#include <driver/gpio.h>
#include <driver/uart.h>
#include <esp_attr.h>
#include <esp_heap_caps.h>
#include <esp_private/regi2c_ctrl.h>
#include <esp_rom_crc.h>
#include <esp_timer.h>
#include <esp_wifi.h>
#include <heap_memory_layout.h>
#include <inttypes.h>
#include <math.h>
#include <soc/rtc.h>
#include <soc/soc.h>
#include <soc/uart_struct.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "board.h"
#include "hal/uart_ll.h"
#include "speaker.h"

#if !CONFIG_IDF_TARGET_ESP32S3
#error "ESP-SDR responder is for the ESP32-S3 Attaky Core only"
#endif

// Give the MAC dump engine the 64 KiB SRAM bank 2 that ESP-SDR uses for
// capture. It sits above the heap and BSS and below the bank holding ROM data.
// The linker keeps .reserved_memory_address, and the heap skips it.
SOC_RESERVE_MEMORY_REGION(0x3fcd0000u, 0x3fce0000u, attaky_sdr_bank);

namespace {

// --- ESP-SDR protocol constants ---
constexpr uint32_t SDR_BAUD = 2000000u;
constexpr uint32_t XTAL_HZ = 40000000u;  // Arduino S3 UART clock source: XTAL
constexpr uint32_t CONSOLE_RX_PIN = 44;  // UART0 RX, CH340X bridge
constexpr uint32_t FREQ_MIN_MHZ = 2300u;
constexpr uint32_t FREQ_MAX_MHZ = 2600u;
constexpr uint32_t SAMPLES_MIN = 256u;
constexpr uint32_t SAMPLES_MAX = 16380u;
constexpr uint32_t CAPTURE_TIMEOUT_US = 20000u;
constexpr uint32_t SESSION_IDLE_MS = 3500u;

// --- ESP32-S3 MAC dump engine (undocumented, from esp-sdr) ---
constexpr uint32_t BANK_ADDR = 0x3fcd0000u;  // 64 KiB capture bank 2
constexpr uint32_t BANK_USAGE = 4u;  // SENSITIVE_INTERNAL_SRAM_USAGE_3 one-hot bit 2
constexpr uint32_t USAGE3_REG = 0x600c101cu;
constexpr uint32_t DUMP_CTRL_REG = 0x60033d5cu;
constexpr uint32_t DUMP_CFG_REG = 0x60033d90u;
constexpr uint32_t DUMP_CFG_IQ = 0x000c2040u;  // lanes 0,1,2,3 = RX I/Q
constexpr uint32_t DUMP_CTRL_RUN = (1u << 31);
constexpr uint32_t DUMP_CTRL_TRIG = (1u << 19);
constexpr uint32_t DUMP_CTRL_DONE = (1u << 18);
constexpr uint32_t DUMP_CTRL_16M = (1u << 16);
constexpr uint32_t DUMP_CTRL_COUNT = 0x3fffu;
constexpr uint32_t DUMP_SENTINEL = 0xa5a0055au;

// --- analog LO selector (esp-sdr rx_lo.h, S3) ---
constexpr unsigned LO_BLOCK = 0x65u;
constexpr unsigned LO_HOST = 1u;
constexpr unsigned LO_REG = 0u;
constexpr unsigned LO_MASK = 0x10u;  // 6/5-divided LO

extern "C" {
unsigned rom_chip_i2c_readReg(unsigned block, unsigned host, unsigned reg_add);
void rom_chip_i2c_writeReg(unsigned block, unsigned host, unsigned reg_add, unsigned data);
void rom_pbus_workmode(void);
void rom_pbus_xpd_rx_on(unsigned en);
void rom_pbus_xpd_tx_off(void);
void rom_set_rxclk_en(unsigned en);
void set_chanfreq(unsigned mhz, unsigned cbw);
void set_rf_freq_offset(unsigned xtal, unsigned mhz, int khz);
void stop_tx_tone(unsigned en);
}

volatile uint8_t g_state = 0;  // 0 idle, 1 armed, 2 pending, 3 active
volatile int64_t g_lastEdgeUs = 0;

uint32_t g_usageSaved = 0;
bool g_radioReady = false;
uint32_t g_freqMhz = 2437u;
bool g_release = false;
volatile uint32_t* g_bank = reinterpret_cast<volatile uint32_t*>(BANK_ADDR);

void IRAM_ATTR rxEdgeIsr(void* arg) {
    (void)arg;
    if (g_state != 1) return;
    const int64_t now = esp_timer_get_time();
    const int64_t gap = now - g_lastEdgeUs;
    g_lastEdgeUs = now;
    // 2 Mbaud falling edges are 1-3 us apart; 115200 edges are >= 8.7 us apart.
    // Edges can share one microsecond, so gap 0 counts as fast too.
    if (gap >= 0 && gap < 5) {
        // Switch UART0 right in the ISR so the bytes after the leading newline
        // of "\nSYNC <nonce>" are received correctly at 2 Mbaud. Set the clock
        // source explicitly so 2 Mbaud does not depend on the core default.
        uart_dev_t* const hw = UART_LL_GET_HW(UART_NUM_0);
        uart_ll_set_sclk(hw, (soc_module_clk_t)UART_SCLK_XTAL);
        uart_ll_set_baudrate(hw, SDR_BAUD, XTAL_HZ);
        g_state = 2;
    }
}

void reply(const char* text) {
    Serial.write(reinterpret_cast<const uint8_t*>(text), strlen(text));
}

void rxLoSelect(bool alternate) {
    const unsigned old = rom_chip_i2c_readReg(LO_BLOCK, LO_HOST, LO_REG);
    const unsigned value = (old & ~LO_MASK) | (alternate ? LO_MASK : 0u);
    if (value != old) rom_chip_i2c_writeReg(LO_BLOCK, LO_HOST, LO_REG, value);
}

bool isChannel(uint32_t mhz) {
    return (mhz >= 2412u && mhz <= 2472u && ((mhz - 2412u) % 5u) == 0u) || mhz == 2484u;
}

void frontEnd() {
    stop_tx_tone(1);
    rom_pbus_workmode();
    rom_pbus_xpd_tx_off();
    rom_pbus_xpd_rx_on(1);
    rom_set_rxclk_en(1);
    regi2c_enter_critical();
    rxLoSelect(false);
    regi2c_exit_critical();
    delayMicroseconds(3000);  // PLL lock and RX chain settle
}

void tune(uint32_t mhz) {
    const bool channel = isChannel(mhz);
    regi2c_enter_critical();
    rxLoSelect(false);
    regi2c_exit_critical();
    // Wi-Fi channels use the vendor's calibrated channel setup; off-grid
    // requests (including 2300..2600 MHz outside Wi-Fi channels) park the
    // channel path at 2412 and program the PLL directly.
    set_chanfreq(channel ? mhz : 2412u, 0);
    if (!channel) set_rf_freq_offset(0, mhz, 0);
    frontEnd();
}

bool ensureRadio() {
    if (!g_radioReady) {
        WiFi.persistent(false);
        WiFi.mode(WIFI_STA);
        WiFi.disconnect();
        esp_wifi_set_ps(WIFI_PS_NONE);
        esp_wifi_set_promiscuous_rx_cb(nullptr);
        esp_wifi_set_promiscuous(true);
        esp_wifi_set_channel(1, WIFI_SECOND_CHAN_NONE);
        g_usageSaved = REG_READ(USAGE3_REG);
        g_radioReady = true;
        Serial.printf("[SDR] radio ready heap=%u usage=%08x\n",
                      (unsigned)ESP.getFreeHeap(), (unsigned)g_usageSaved);
    }
    tune(g_freqMhz);
    return true;
}

// Local monitor path: initialise once, then retune only when the frequency
// actually changes so consecutive snapshots do not pay the 3 ms PLL settle.
bool prepareRadio(uint32_t mhz) {
    if (!g_radioReady) {
        g_freqMhz = mhz;
        return ensureRadio();
    }
    if (mhz != g_freqMhz) {
        g_freqMhz = mhz;
        tune(mhz);
    }
    return true;
}

void stopRadio() {
    if (!g_radioReady) return;
    REG_WRITE(DUMP_CTRL_REG, 0);
    REG_WRITE(USAGE3_REG, g_usageSaved);
    esp_wifi_set_promiscuous(false);
    WiFi.disconnect();
    WiFi.mode(WIFI_MODE_NULL);
    g_radioReady = false;
}

// Hands SRAM bank 1 to the MAC dump engine for [n] IQ words and waits for the
// completion flag. Bank usage is restored before returning.
bool captureRaw(uint32_t n, bool checkAll = true) {
    if (n < 16 || n > SAMPLES_MAX) return false;
    REG_WRITE(DUMP_CTRL_REG, 0);
    REG_WRITE(DUMP_CFG_REG, DUMP_CFG_IQ);
    g_bank[0] = DUMP_SENTINEL;
    g_bank[n - 1] = DUMP_SENTINEL;

    // Hand SRAM bank 2 to the MAC dump engine, keeping the other usage fields.
    REG_WRITE(USAGE3_REG, (g_usageSaved & ~0xfu) | BANK_USAGE);
    __asm__ volatile("memw" ::: "memory");
    const uint32_t ctrl = DUMP_CTRL_RUN | DUMP_CTRL_16M | (n & DUMP_CTRL_COUNT);
    const int64_t start = esp_timer_get_time();
    REG_WRITE(DUMP_CTRL_REG, ctrl);
    REG_WRITE(DUMP_CTRL_REG, ctrl | DUMP_CTRL_TRIG);
    REG_WRITE(DUMP_CTRL_REG, ctrl);

    while ((REG_READ(DUMP_CTRL_REG) & DUMP_CTRL_DONE) == 0 &&
           esp_timer_get_time() - start < CAPTURE_TIMEOUT_US) {
    }
    const bool done = (REG_READ(DUMP_CTRL_REG) & DUMP_CTRL_DONE) != 0;
    REG_WRITE(DUMP_CTRL_REG, 0);
    REG_WRITE(USAGE3_REG, g_usageSaved);
    __asm__ volatile("memw" ::: "memory");

    if (!done || (checkAll ? false : (g_bank[0] == DUMP_SENTINEL || g_bank[n - 1] == DUMP_SENTINEL))) {
        static uint32_t lastLog = 0;
        if (millis() - lastLog > 3000UL) {
            lastLog = millis();
            Serial.printf("[SDR] capture failed: done=%d ctrl=%08x bank=%08x usage=%08x heap=%u\n",
                          done ? 1 : 0, (unsigned)REG_READ(DUMP_CTRL_REG),
                          (unsigned)g_bank[0], (unsigned)g_usageSaved,
                          (unsigned)ESP.getFreeHeap());
        }
        return false;
    }
    if (checkAll) {
        for (uint32_t j = 0; j < n; j++) {
            if (g_bank[j] == DUMP_SENTINEL) {
                static uint32_t lastLog2 = 0;
                if (millis() - lastLog2 > 3000UL) {
                    lastLog2 = millis();
                    Serial.printf("[SDR] capture short at %lu/%lu bank=%08x heap=%u\n",
                                  (unsigned long)j, (unsigned long)n,
                                  (unsigned)g_bank[j], (unsigned)ESP.getFreeHeap());
                }
                return false;
            }
        }
    }
    return true;
}

// --- local waterfall spectrum (1024-point FFT -> 256 display columns) ---
constexpr int FFT_N = 1024;
constexpr int FFT_BINS = 256;
constexpr float PI_F = 3.14159265358979323846f;
struct FftState {
    float cosT[FFT_N / 2];
    float sinT[FFT_N / 2];
    float hann[FFT_N];
    float re[FFT_N];
    float im[FFT_N];
    float pow[FFT_BINS];
};
FftState* g_fft = nullptr;

void fftInit(FftState& f) {
    for (int i = 0; i < FFT_N / 2; i++) {
        const float a = 2.0f * PI_F * (float)i / (float)FFT_N;
        f.cosT[i] = cosf(a);
        f.sinT[i] = sinf(a);
    }
    for (int i = 0; i < FFT_N; i++) {
        f.hann[i] = 0.5f - 0.5f * cosf(2.0f * PI_F * (float)i / (float)(FFT_N - 1));
    }
}

void fftRun(FftState& f) {
    // Bit reversal.
    for (int i = 1, j = 0; i < FFT_N; i++) {
        int bit = FFT_N >> 1;
        for (; j & bit; bit >>= 1) j ^= bit;
        j ^= bit;
        if (i < j) {
            float t = f.re[i];
            f.re[i] = f.re[j];
            f.re[j] = t;
            t = f.im[i];
            f.im[i] = f.im[j];
            f.im[j] = t;
        }
    }
    // Radix-2 Cooley-Tukey, e^{-i 2 pi k / N}.
    for (int len = 2; len <= FFT_N; len <<= 1) {
        const int half = len >> 1;
        const int step = FFT_N / len;
        for (int i = 0; i < FFT_N; i += len) {
            for (int j = 0; j < half; j++) {
                const int tw = j * step;
                const float c = f.cosT[tw];
                const float s = f.sinT[tw];
                const int a = i + j;
                const int b = a + half;
                const float tr = f.re[b] * c + f.im[b] * s;
                const float ti = f.im[b] * c - f.re[b] * s;
                f.re[b] = f.re[a] - tr;
                f.im[b] = f.im[a] - ti;
                f.re[a] += tr;
                f.im[a] += ti;
            }
        }
    }
}

// Capture [n] IQ samples at 16 MS/s, pack them as signed 8-bit (I8, Q8) in
// place and send the ESP-SDR DATA header plus payload.
bool captureAndSend(uint32_t n) {
    if (!ensureRadio()) return false;
    const int64_t start = esp_timer_get_time();
    if (!captureRaw(n)) return false;
    const uint32_t elapsedUs = (uint32_t)(esp_timer_get_time() - start);

    // RX word: I in bits 9:0, Q in bits 19:10, signed 10-bit. CAP16 keeps the
    // upper eight bits of each field, I then Q, exactly as esp-sdr pack_iq8.
    uint8_t* bytes = reinterpret_cast<uint8_t*>(const_cast<uint32_t*>(g_bank));
    for (uint32_t j = 0; j < n; j++) {
        const uint32_t w = g_bank[j];
        bytes[2u * j] = (uint8_t)((w >> 2) & 0xffu);
        bytes[2u * j + 1u] = (uint8_t)((w >> 12) & 0xffu);
    }
    const uint32_t wireBytes = n * 2u;
    const uint32_t crc = esp_rom_crc32_le(0, bytes, wireBytes);

    char header[96];
    const int headerLen = snprintf(header, sizeof header, "DATA %" PRIu32 " %08" PRIx32 " %" PRIu32 "\n", n,
                                   crc, elapsedUs);
    if (headerLen <= 0) return false;
    Serial.write(reinterpret_cast<const uint8_t*>(header), (size_t)headerLen);
    Serial.write(bytes, wireBytes);
    Serial.flush();
    return true;
}

bool captureSpectrumInternal(uint32_t mhz, int8_t* out, int nBins) {
    if (out == nullptr || nBins < 8 || nBins > FFT_BINS) return false;
    if (!prepareRadio(mhz)) return false;
    if (!captureRaw(FFT_N)) return false;
    if (g_fft == nullptr) {
        g_fft = (FftState*)malloc(sizeof(FftState));
        if (g_fft == nullptr) return false;
        fftInit(*g_fft);
    }
    FftState& f = *g_fft;

    float sumI = 0.0f;
    float sumQ = 0.0f;
    for (int i = 0; i < FFT_N; i++) {
        if (g_bank[i] == DUMP_SENTINEL) return false;
        const uint32_t w = g_bank[i];
        // I and Q are signed two's complement 10-bit fields (bit 9 and 19).
        int wi = (int)(w & 0x3ffu);
        if (wi & 0x200) wi -= 1024;
        int wq = (int)((w >> 10) & 0x3ffu);
        if (wq & 0x200) wq -= 1024;
        f.re[i] = (float)wi;
        f.im[i] = (float)wq;
        sumI += f.re[i];
        sumQ += f.im[i];
    }
    // Remove the per-burst DC offset so the LO/DC bin is not a solid bar.
    const float meanI = sumI / (float)FFT_N;
    const float meanQ = sumQ / (float)FFT_N;
    for (int i = 0; i < FFT_N; i++) {
        // Raw dump is (I, -Q) for standard I/Q with RF increasing to the right.
        // Negate raw Q so a carrier above the tuned LO appears on the right,
        // and remove the DC mean before the Hann window.
        f.re[i] = (f.re[i] - meanI) * f.hann[i];
        f.im[i] = -(f.im[i] - meanQ) * f.hann[i];
    }
    fftRun(f);

    for (int c = 0; c < FFT_BINS; c++) {
        const int b0 = c * FFT_N / FFT_BINS;
        const int b1 = (c + 1) * FFT_N / FFT_BINS;
        float p = 0.0f;
        for (int b = b0; b < b1; b++) {
            const int k = (b + FFT_N / 2) & (FFT_N - 1);  // fftshift: low RF left, high RF right
            p += f.re[k] * f.re[k] + f.im[k] * f.im[k];
        }
        p /= (float)(b1 - b0);
        f.pow[c] = p;
    }

    // Fixed dB scale (0.5 dB per code, floor offset -35 dB) leaves the noise
    // floor tracking and colour range to the display, like ESP-SDR firmware.
    for (int b = 0; b < nBins; b++) {
        const int c0 = b * FFT_BINS / nBins;
        const int c1 = (b + 1) * FFT_BINS / nBins;
        float p = 0.0f;
        int cnt = 0;
        for (int c = c0; c < c1 && c < FFT_BINS; c++) {
            p += f.pow[c];
            cnt++;
        }
        if (cnt > 0) p /= (float)cnt;
        const float db = 10.0f * log10f(p + 1.0f);
        float v = (db - 35.0f) * 2.0f;
        if (v < 0.0f) v = 0.0f;
        if (v > 120.0f) v = 120.0f;
        out[b] = (int8_t)(v + 0.5f);
    }
    return true;
}

// Decoder capture: chain several 16 MS/s bursts and boxcar-decimate each to
// the requested profile rate. Per-burst DC is removed and raw Q is negated
// (standard I/Q). One burst gives 16320/decim samples.
bool captureDecoderInternal(uint32_t mhz, int16_t* outI, int16_t* outQ, int maxSamples,
                            int& outCount, uint32_t decim, int maxBursts) {
    outCount = 0;
    if (outI == nullptr || outQ == nullptr || decim < 4u || decim > 128u ||
        (decim % 4u) != 0u || maxBursts <= 0) {
        return false;
    }
    int perBurst = 16320 / (int)decim;
    if (perBurst > maxSamples) perBurst = maxSamples;
    if (perBurst < 8) return false;
    if (!prepareRadio(mhz)) return false;
    int bursts = maxBursts;
    if (bursts > maxSamples / perBurst) bursts = maxSamples / perBurst;
    if (bursts <= 0) return false;
    int written = 0;
    for (int b = 0; b < bursts; b++) {
        if (!captureRaw((uint32_t)(perBurst * (int)decim), false)) {
            if (b == 0) return false;
            break;
        }
        int16_t* const di = outI + written;
        int16_t* const dq = outQ + written;
        int32_t sumI = 0;
        int32_t sumQ = 0;
        // 16 MS/s -> 4 MS/s uses a 9-tap Hann-windowed sinc low-pass
        // (cutoff 0.75 MHz, gain 512) then a 4-sample boxcar. This rejects
        // adjacent Wi-Fi and out-of-band noise before the FSK slicer.
        static const int32_t kFir[9] = {0, 17, 62, 111, 132, 111, 62, 17, 0};
        const int rawCount = perBurst * (int)decim;
        const int scaleShift = decim >= 64u ? 2 : 0;
        for (int g = 0; g < perBurst; g++) {
            int32_t ui = 0;
            int32_t uq = 0;
            const uint32_t base = (uint32_t)g * decim;
            if (decim == 4u) {
                int32_t accI = 0;
                int32_t accQ = 0;
                for (uint32_t j = 0; j < 4u; j++) {
                    int32_t sI = 0;
                    int32_t sQ = 0;
                    const int center = (int)(base + j);
                    if (center >= 4 && center <= rawCount - 5) {
                        // Fast path: 7 non-zero taps, no bounds checks.
                        const volatile uint32_t* const p = &g_bank[center - 3];
                        const int32_t i0 = (int32_t)(p[0] & 0x3ffu) - 512;
                        const int32_t i1 = (int32_t)(p[1] & 0x3ffu) - 512;
                        const int32_t i2 = (int32_t)(p[2] & 0x3ffu) - 512;
                        const int32_t i3 = (int32_t)(p[3] & 0x3ffu) - 512;
                        const int32_t i4 = (int32_t)(p[4] & 0x3ffu) - 512;
                        const int32_t i5 = (int32_t)(p[5] & 0x3ffu) - 512;
                        const int32_t i6 = (int32_t)(p[6] & 0x3ffu) - 512;
                        sI = i0 * 17 + i1 * 62 + i2 * 111 + i3 * 132 +
                             i4 * 111 + i5 * 62 + i6 * 17;
                        const int32_t q0 = (int32_t)((p[0] >> 10) & 0x3ffu) - 512;
                        const int32_t q1 = (int32_t)((p[1] >> 10) & 0x3ffu) - 512;
                        const int32_t q2 = (int32_t)((p[2] >> 10) & 0x3ffu) - 512;
                        const int32_t q3 = (int32_t)((p[3] >> 10) & 0x3ffu) - 512;
                        const int32_t q4 = (int32_t)((p[4] >> 10) & 0x3ffu) - 512;
                        const int32_t q5 = (int32_t)((p[5] >> 10) & 0x3ffu) - 512;
                        const int32_t q6 = (int32_t)((p[6] >> 10) & 0x3ffu) - 512;
                        sQ = q0 * 17 + q1 * 62 + q2 * 111 + q3 * 132 +
                             q4 * 111 + q5 * 62 + q6 * 17;
                    } else {
                        for (int t = 1; t < 8; t++) {
                            int idx = center + t - 4;
                            if (idx < 0) idx = 0;
                            else if (idx >= rawCount) idx = rawCount - 1;
                            const uint32_t w = g_bank[idx];
                            const int32_t coeff = kFir[t];
                            sI += ((int32_t)(w & 0x3ffu) - 512) * coeff;
                            sQ += ((int32_t)((w >> 10) & 0x3ffu) - 512) * coeff;
                        }
                    }
                    accI += sI;
                    accQ += sQ;
                }
                ui = (accI + 256) >> 9;
                uq = (accQ + 256) >> 9;
            } else {
                for (uint32_t k = 0; k < decim; k += 4) {
                    const uint32_t w0 = g_bank[base + k];
                    const uint32_t w1 = g_bank[base + k + 1u];
                    const uint32_t w2 = g_bank[base + k + 2u];
                    const uint32_t w3 = g_bank[base + k + 3u];
                    ui += ((int32_t)(w0 & 0x3ffu) - 512) + ((int32_t)(w1 & 0x3ffu) - 512) +
                          ((int32_t)(w2 & 0x3ffu) - 512) + ((int32_t)(w3 & 0x3ffu) - 512);
                    uq += ((int32_t)((w0 >> 10) & 0x3ffu) - 512) +
                          ((int32_t)((w1 >> 10) & 0x3ffu) - 512) +
                          ((int32_t)((w2 >> 10) & 0x3ffu) - 512) +
                          ((int32_t)((w3 >> 10) & 0x3ffu) - 512);
                }
                ui >>= scaleShift;
                uq >>= scaleShift;
            }
            if (ui > 32000) ui = 32000;
            if (ui < -32000) ui = -32000;
            if (uq > 32000) uq = 32000;
            if (uq < -32000) uq = -32000;
            di[g] = (int16_t)ui;
            dq[g] = (int16_t)uq;
            sumI += ui;
            sumQ += uq;
        }
        const int32_t meanI = sumI / perBurst;
        const int32_t meanQ = sumQ / perBurst;
        for (int g = 0; g < perBurst; g++) {
            int32_t vi = (int32_t)di[g] - meanI;
            int32_t vq = (int32_t)dq[g] - meanQ;
            if (vi > 32000) vi = 32000;
            if (vi < -32000) vi = -32000;
            if (vq > 32000) vq = 32000;
            if (vq < -32000) vq = -32000;
            di[g] = (int16_t)vi;
            dq[g] = (int16_t)(-vq);
        }
        written += perBurst;
    }
    outCount = written;
    return written > 0;
}

// --- local NFM/AM listen path: shared NS4168 speaker amp (Media I/O) ---
// The amplifier uses the legacy I2S setup in speaker.cpp (same pins and
// format as the working Attaky Core audio path). This part only makes the
// decimated NFM PCM and feeds it to the speaker module.
constexpr uint32_t AUDIO_DECIM = 512u;
constexpr uint32_t AUDIO_GROUPS = 31u;                       // 31 * 512 = 15872 <= 16380
constexpr uint32_t AUDIO_CHUNK = AUDIO_GROUPS * AUDIO_DECIM;
constexpr uint32_t AUDIO_OUT = AUDIO_GROUPS - 1u;          // 30 mono samples per burst
constexpr uint32_t AUDIO_DMA_FRAMES = 180u;                // PCM frames per write

bool g_audioOn = false;
uint8_t g_audioMode = 0;  // 0 = AM/OOK envelope, 1 = FM/FSK NFM
float g_audioLp = 0.0f;
uint32_t g_audioMhz = 0;
uint32_t g_audioPending = 0;  // mono frames waiting in g_audioPcm
int16_t g_audioPcm[AUDIO_DMA_FRAMES * 2u];  // stereo L/R duplicate

void audioShutdown() {
    g_audioOn = false;
    speaker::silence();
}

bool audioEnable(bool on) {
    if (!on) {
        g_audioOn = false;
        speaker::silence();
        return true;
    }
    if (!speaker::init()) return false;
    g_audioOn = true;
    g_audioLp = 0.0f;
    g_audioMhz = 0;
    g_audioPending = 0;
    Serial.printf("[SDR] audio on: NS4168 I2S 32 kHz %s, volume %u%%\n",
                  g_audioMode == 0 ? "AM" : "NFM", (unsigned)speaker::volume());
    speaker::beepStart();
    return true;
}

void audioSetModeInternal(uint8_t mode) {
    g_audioMode = (mode == 1) ? 1u : 0u;
    g_audioLp = 0.0f;
    g_audioPending = 0;
}

void audioService(uint32_t mhz) {
    if (!g_audioOn || !speaker::ready() || g_state == 3) return;
    const uint8_t volume = speaker::volume();
    if (volume == 0) return;
    if (!prepareRadio(mhz)) return;
    if (mhz != g_audioMhz) {
        g_audioMhz = mhz;
        g_audioLp = 0.0f;
        g_audioPending = 0;
    }
    if (!captureRaw(AUDIO_CHUNK, false)) return;

    // Boxcar-decimate the 16 MS/s IQ burst to 31.25 kS/s complex (31 groups).
    float gi[AUDIO_GROUPS];
    float gq[AUDIO_GROUPS];
    float sumI = 0.0f;
    float sumQ = 0.0f;
    for (uint32_t g = 0; g < AUDIO_GROUPS; g++) {
        int32_t si = 0;
        int32_t sq = 0;
        const uint32_t base = g * AUDIO_DECIM;
        // Average the raw 10-bit fields; the per-burst DC mean is removed
        // below, so sign-extension and the +512 offset cancel out.
        uint32_t ui = 0;
        uint32_t uq = 0;
        for (uint32_t k = 0; k < AUDIO_DECIM; k += 4) {
            const uint32_t w0 = g_bank[base + k];
            const uint32_t w1 = g_bank[base + k + 1u];
            const uint32_t w2 = g_bank[base + k + 2u];
            const uint32_t w3 = g_bank[base + k + 3u];
            ui += (w0 & 0x3ffu) + (w1 & 0x3ffu) + (w2 & 0x3ffu) + (w3 & 0x3ffu);
            uq += ((w0 >> 10) & 0x3ffu) + ((w1 >> 10) & 0x3ffu) +
                  ((w2 >> 10) & 0x3ffu) + ((w3 >> 10) & 0x3ffu);
        }
        si = (int32_t)ui;
        sq = (int32_t)uq;
        gi[g] = (float)si;
        gq[g] = (float)sq;
        sumI += gi[g];
        sumQ += gq[g];
    }
    const float meanI = sumI / (float)AUDIO_GROUPS;
    const float meanQ = sumQ / (float)AUDIO_GROUPS;

    // One-pole audio low-pass and a software volume scale. The first sample
    // of every burst is skipped so the snapshot jump is not heard as a click.
    const float gain = (float)volume * 70.0f;  // linear volume scale
    if (g_audioMode == 0) {
        // AM/OOK: envelope magnitude with the burst mean removed.
        float mag[AUDIO_GROUPS];
        float sumMag = 0.0f;
        for (uint32_t g = 0; g < AUDIO_GROUPS; g++) {
            const float a = gi[g] - meanI;
            const float b = -(gq[g] - meanQ);
            mag[g] = sqrtf(a * a + b * b);
            sumMag += mag[g];
        }
        const float meanMag = sumMag / (float)AUDIO_GROUPS;
        for (uint32_t g = 0; g + 1u < AUDIO_GROUPS; g++) {
            const float am = meanMag > 1.0f ? (mag[g] - meanMag) / meanMag : 0.0f;
            g_audioLp += 0.65f * (am - g_audioLp);
            int32_t s = (int32_t)(g_audioLp * gain * 2.0f);
            if (s > 32767) s = 32767;
            if (s < -32768) s = -32768;
            g_audioPcm[2u * g_audioPending] = (int16_t)s;
            g_audioPcm[2u * g_audioPending + 1u] = (int16_t)s;
            g_audioPending++;
        }
    } else {
        // FM/FSK discriminator: phase difference between samples.
        for (uint32_t g = 0; g + 1u < AUDIO_GROUPS; g++) {
            // Standard I/Q has Q negated relative to the raw dump.
            const float a = gi[g] - meanI;
            const float b = -(gq[g] - meanQ);
            const float c = gi[g + 1u] - meanI;
            const float d = -(gq[g + 1u] - meanQ);
            const float ang = atan2f(a * d - b * c, a * c + b * d);
            g_audioLp += 0.65f * (ang - g_audioLp);
            int32_t s = (int32_t)(g_audioLp * gain);
            if (s > 32767) s = 32767;
            if (s < -32768) s = -32768;
            g_audioPcm[2u * g_audioPending] = (int16_t)s;
            g_audioPcm[2u * g_audioPending + 1u] = (int16_t)s;
            g_audioPending++;
        }
    }
    // Send on whole buffers through the shared speaker module.
    if (g_audioPending >= AUDIO_DMA_FRAMES) {
        speaker::writeFrames(g_audioPcm, AUDIO_DMA_FRAMES);
        g_audioPending = 0;
    }
}

bool parseSync(char* line, char* out, size_t outCap) {
    // The first bytes after the baud switch can be lost or garbled, so accept
    // SYNC even when it starts at an offset or lost its leading letters.
    char* marker = strstr(line, "SYNC ");
    const char* number = nullptr;
    if (marker != nullptr) {
        number = marker + 5;
    } else if ((marker = strstr(line, "YNC ")) != nullptr) {
        number = marker + 4;
    } else if ((marker = strstr(line, "NC ")) != nullptr) {
        number = marker + 3;
    } else {
        return false;
    }
    while (*number == ' ') number++;
    char* end = nullptr;
    const unsigned long long nonce = strtoull(number, &end, 10);
    if (end == number) {
        reply("ERR args\n");
        return true;
    }
    snprintf(out, outCap, "SYNC %llu\n", nonce);
    reply(out);
    return true;
}

bool playLine(char* raw) {
    char* line = raw;
    while (*line == ' ' || *line == '\t') line++;
    if (*line == '\0') return false;

    char syncReply[48];
    if (parseSync(line, syncReply, sizeof syncReply)) return true;

    if (strcmp(line, "INFO") == 0) {
        reply("S3SDR 6 burst 16380\n");
    } else if (strcmp(line, "CAPS") == 0) {
        reply("CAPS UARTBAUD RXLIMITS TUNEEXT RX16 IQ8\n");
    } else if (strcmp(line, "TRANSPORT?") == 0) {
        reply("TRANSPORT UART 2000000\n");
    } else if (strcmp(line, "RANGE?") == 0) {
        reply("RANGE 2300 2600 1\n");
    } else if (strcmp(line, "LIMITS?") == 0) {
        reply("LIMITS {\"rates\":[16000000],\"bits\":[8]}\n");
    } else if (strcmp(line, "BAUD?") == 0) {
        reply("BAUD 2000000\n");
    } else if (strcmp(line, "BAUD 2000000") == 0) {
        reply("OK BAUD 2000000\n");
    } else if (strcmp(line, "RELEASE") == 0) {
        reply("OK\n");
        g_release = true;
    } else if (strncmp(line, "FREQ ", 5) == 0) {
        unsigned mhz = 0;
        char extra = 0;
        if (sscanf(line, "FREQ %u %c", &mhz, &extra) != 1) {
            reply("ERR args\n");
        } else if (mhz < FREQ_MIN_MHZ || mhz > FREQ_MAX_MHZ) {
            reply("ERR range\n");
        } else {
            g_freqMhz = (uint32_t)mhz;
            if (ensureRadio()) reply("OK\n");
            else reply("ERR radio\n");
        }
    } else if (strncmp(line, "CAP16 ", 6) == 0) {
        unsigned n = 0, rate = 0;
        char extra = 0;
        if (sscanf(line, "CAP16 %u %u %c", &n, &rate, &extra) != 2) {
            reply("ERR args\n");
        } else if (n < SAMPLES_MIN || n > SAMPLES_MAX) {
            reply("ERR args\n");
        } else if (rate != 6) {  // 16 MS/s only in this build
            reply("ERR rate\n");
        } else if (!captureAndSend((uint32_t)n)) {
            reply("ERR capture_timeout\n");
        }
    } else {
        reply("ERR command\n");
        return false;
    }
    return true;
}

}  // namespace

namespace sdr {

BandInfo bandInfo(uint32_t mhz) {
    if (mhz >= 2400u && mhz <= 2450u) {
        return {"2.4 GHz ISM / 13 cm Amateur", "2.4G+13CM",
                "Wi-Fi, Bluetooth/BLE, Drone Remote ID, nRF24L01+, RC, Zigbee, cameras/audio; ham weak-signal and custom links"};
    }
    if (mhz > 2450u && mhz <= 2483u) {
        return {"2.4 GHz ISM", "2.4G ISM",
                "Wi-Fi, Bluetooth/BLE, Drone Remote ID, nRF24L01+, RC, Zigbee, cameras/audio"};
    }
    if (mhz >= 2300u && mhz < 2400u) {
        return {"13 cm Amateur", "13CM",
                "Ham radio satellites like QO-100, weak-signal modes, custom data links"};
    }
    return {"2.5 GHz Band", "2.5GHZ",
            "Raw spectrum/interference: 2.5 GHz cellular towers, microwave ovens"};
}

void begin() {
    if (g_state != 0) return;
    gpio_install_isr_service(0);  // ignore ESP_ERR_INVALID_STATE if already installed
    gpio_intr_disable((gpio_num_t)CONSOLE_RX_PIN);
    gpio_set_intr_type((gpio_num_t)CONSOLE_RX_PIN, GPIO_INTR_NEGEDGE);
    gpio_isr_handler_add((gpio_num_t)CONSOLE_RX_PIN, rxEdgeIsr, nullptr);
    g_lastEdgeUs = 0;
    g_state = 1;
    gpio_intr_enable((gpio_num_t)CONSOLE_RX_PIN);
}

bool requested() { return g_state == 2; }

bool active() { return g_state == 3; }

void stopMonitor() {
    audioShutdown();
    stopRadio();
    if (g_fft != nullptr) {
        free(g_fft);
        g_fft = nullptr;
    }
}

bool captureSpectrum(uint32_t mhz, int8_t* out, int nBins) {
    return captureSpectrumInternal(mhz, out, nBins);
}

bool captureDecoder(uint32_t mhz, int16_t* outI, int16_t* outQ, int maxSamples, int& outCount,
                    uint32_t decim, int maxBursts) {
    return captureDecoderInternal(mhz, outI, outQ, maxSamples, outCount, decim, maxBursts);
}

bool audioEnable(bool on) { return ::audioEnable(on); }

void audioSetMode(uint8_t mode) { audioSetModeInternal(mode); }

void audioService(uint32_t mhz) { ::audioService(mhz); }

void run() {
    g_state = 3;
    g_release = false;
    char line[192];
    size_t len = 0;
    uint32_t lastCommand = millis();
    bool synced = false;

    for (;;) {
        bool readAny = false;
        while (Serial.available() > 0) {
            const int c = Serial.read();
            if (c < 0) break;
            readAny = true;
            if (c == '\r' || c == 0) continue;
            if (c == '\n') {
                if (len > 0) {
                    line[len] = '\0';
                    len = 0;
                    if (!synced) {
                        // The baud switch in the edge ISR can clip the first
                        // bytes of "SYNC". Accept the nonce from the digits and
                        // ignore other noise until the sync is echoed.
                        char syncReply[48];
                        if (parseSync(line, syncReply, sizeof syncReply)) {
                            synced = true;
                            lastCommand = millis();
                            continue;
                        }
                        const char* p = line;
                        while (*p != '\0' && (*p < '0' || *p > '9')) p++;
                        if (*p != '\0') {
                            const char* e = p;
                            while (*e >= '0' && *e <= '9' && e - p < 20) e++;
                            char out[48];
                            snprintf(out, sizeof out, "SYNC %.*s\n", (int)(e - p), p);
                            reply(out);
                            synced = true;
                            lastCommand = millis();
                            continue;
                        }
                        continue;
                    }
                    // Only real protocol commands count as activity; garbled
                    // bytes from a host switching back to 115200 must not keep
                    // the SDR session open forever.
                    if (playLine(line)) lastCommand = millis();
                }
            } else if (len < sizeof(line) - 1) {
                line[len++] = (char)c;
            } else {
                len = 0;
            }
        }
        if (g_release) break;
        if ((uint32_t)(millis() - lastCommand) >= SESSION_IDLE_MS) break;
        if (!readAny) delay(1);
    }

    stopRadio();
    Serial.flush();
    // Restore the sensor console and re-arm the 2 Mbaud detector. Bytes that
    // arrived during teardown belong to the SDR host and are discarded.
    g_state = 0;
    Serial.updateBaudRate(CONSOLE_BAUD);
    while (Serial.available() > 0) Serial.read();
    delay(5);
    while (Serial.available() > 0) Serial.read();
    g_lastEdgeUs = 0;
    g_state = 1;
}

}  // namespace sdr
