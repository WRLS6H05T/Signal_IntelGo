#include "lora.h"

#include <Arduino.h>
#include <SPI.h>
#include <RadioLib.h>
#include <math.h>
#include <stdio.h>
#include <string.h>

#include "board.h"
#include "radio_bus.h"

namespace lora {
namespace {

Module* g_mod = nullptr;
SX1262* g_radio = nullptr;
bool g_ok = false;

// RSSI needs about four symbols to settle. The fast scan mode below is
// SF7 / BW500 (one symbol = 256 us), so 1.2 ms is enough for every bin.
constexpr uint32_t kRssiSettleUs = 1200;

// E22-900M30S on the Expand LoRa Pager 1W 1.0 (Attaky v1.9 wiring):
//   TCXO 1.8 V on DIO3, DIO2 drives TXEN, RXEN on GPIO15, 140 mA limit,
//   boosted RX gain. Receive only: this firmware never transmits.
bool initRadio() {
    if (g_ok) return true;
    radioBusBegin();
    if (g_radio == nullptr) {
        g_mod = new Module(PIN_LORA_NSS, PIN_LORA_DIO1, PIN_LORA_NRST, PIN_LORA_BUSY,
                           radioBus(), SPISettings(8000000, MSBFIRST, SPI_MODE0));
        if (g_mod == nullptr) return false;
        g_radio = new SX1262(g_mod);
        if (g_radio == nullptr) return false;
    }
    // Some modules need the TCXO voltage at 0 V; retry like the MeshCore port does.
    int16_t st = g_radio->begin(868.0f, 125.0f, 7, 5, 0x12, 10, 16, 1.8f, false);
    if (st == RADIOLIB_ERR_SPI_CMD_FAILED || st == RADIOLIB_ERR_SPI_CMD_INVALID) {
        st = g_radio->begin(868.0f, 125.0f, 7, 5, 0x12, 10, 16, 0.0f, false);
    }
    if (st != RADIOLIB_ERR_NONE) {
        Serial.printf("[LORA] SX1262 init failed: %d\r\n", (int)st);
        return false;
    }
    g_radio->setCurrentLimit(140.0f);
    g_radio->setDio2AsRfSwitch(true);
    g_radio->setRfSwitchPins(PIN_LORA_RXEN, RADIOLIB_NC);
    g_radio->setRxBoostedGainMode(true);
    g_radio->sleep();
    g_ok = true;
    Serial.println("[LORA] SX1262 ready (receive only)");
    return true;
}

// Modulation for receive-only tools. RadioLib needs standby for the parameter
// commands; the caller leaves the radio in standby when this returns.
void configure(uint32_t freqKhz, float bwKhz, uint8_t sf, uint8_t cr, uint8_t sync,
               uint16_t preamble, uint8_t crcLen) {
    g_radio->standby();
    g_radio->setFrequency((float)freqKhz / 1000.0f);
    g_radio->setBandwidth(bwKhz);
    g_radio->setSpreadingFactor(sf);
    g_radio->setCodingRate(cr);
    g_radio->setSyncWord(sync);
    g_radio->setPreambleLength(preamble);
    g_radio->setCRC(crcLen);
}

int8_t dbmToInt8(float dbm) {
    if (dbm < -128.0f) dbm = -128.0f;
    if (dbm > 0.0f) dbm = 0.0f;
    return (int8_t)lroundf(dbm);
}

// ---------------------------------------------------------------- spectrum
bool s_specActive = false;
uint32_t s_specCenter = 890000;
uint32_t s_specSpan = 80000;
int s_specIdx = 0;
int8_t s_specBins[SPEC_BINS];
int8_t s_specHold[SPEC_BINS];
uint32_t s_specSweeps = 0;
int8_t s_specPeak = -128;
uint32_t s_specPeakKhz = 0;
int8_t s_specAvg = -128;

float specBinMhz(int i) {
    const float off = ((float)i - (float)(SPEC_BINS - 1) * 0.5f) * (float)s_specSpan / (float)SPEC_BINS;
    float khz = (float)s_specCenter + off;
    if (khz < (float)FREQ_MIN_KHZ) khz = (float)FREQ_MIN_KHZ;
    if (khz > (float)FREQ_MAX_KHZ) khz = (float)FREQ_MAX_KHZ;
    return khz / 1000.0f;
}

void specFinishSweep() {
    int best = 0;
    int sum = 0;
    for (int i = 0; i < SPEC_BINS; i++) {
        const int v = s_specBins[i];
        if (v > s_specBins[best]) best = i;
        sum += v;
    }
    s_specPeak = s_specBins[best];
    const float off = ((float)best - (float)(SPEC_BINS - 1) * 0.5f) * (float)s_specSpan / (float)SPEC_BINS;
    float khz = (float)s_specCenter + off;
    if (khz < (float)FREQ_MIN_KHZ) khz = (float)FREQ_MIN_KHZ;
    if (khz > (float)FREQ_MAX_KHZ) khz = (float)FREQ_MAX_KHZ;
    s_specPeakKhz = (uint32_t)lroundf(khz);
    s_specAvg = (int8_t)(sum / SPEC_BINS);
    s_specSweeps++;
}

// ---------------------------------------------------------------- activity
const uint32_t kCadStart[CAD_BAND_COUNT] = {863000, 902000};
const uint32_t kCadStep[CAD_BAND_COUNT] = {250, 400};
const int kCadChannels[CAD_BAND_COUNT] = {28, 64};
const char* const kCadBandName[CAD_BAND_COUNT] = {"868", "915"};
const float kCadSf[CAD_SF_COUNT] = {7.0f, 10.0f, 11.0f};
const float kCadBw[CAD_SF_COUNT] = {125.0f, 125.0f, 250.0f};
const char* const kCadSfName[CAD_SF_COUNT] = {"SF7 125", "SF10 125", "SF11 250"};
constexpr uint32_t kCadTimeoutMs = 150;

bool s_cadActive = false;
bool s_cadBusy = false;  // CAD is running on the channel at s_cadIdx
uint32_t s_cadStartedMs = 0;
uint32_t s_cadStart = 0;
uint32_t s_cadStep = 0;
int s_cadChannels = 0;
int s_cadIdx = 0;
uint8_t s_cadHits[CAD_MAX_CH];
uint32_t s_cadPasses = 0;
uint32_t s_cadHitsTotal = 0;

void cadNextChannel() {
    s_cadBusy = false;
    s_cadIdx++;
    if (s_cadIdx >= s_cadChannels) {
        s_cadIdx = 0;
        s_cadPasses++;
    }
}

// ---------------------------------------------------------------- capture
// Common LoRa settings for exploration. The screen adds frequency, SF, BW and CR
// to the preset number; sync and CRC off are chosen on the screen.
const CapPreset kCapPresets[CAP_PRESET_COUNT] = {
    {868100, 125, 7, 5},
    {868500, 125, 9, 5},
    {868500, 125, 12, 5},
    {869525, 125, 9, 5},
    {902300, 125, 7, 5},
    {915000, 500, 7, 5},
    {906875, 250, 11, 5},
    {915000, 125, 12, 5},
};
const uint8_t kCapSync[CAP_SYNC_COUNT] = {0x12, 0x34, 0x2B};
const char* const kCapSyncName[CAP_SYNC_COUNT] = {"12", "34", "2B"};

// Final IRQ flags for a receive. HEADER_VALID also latches in the status
// register while a packet is still arriving, so it must not re-arm the radio.
constexpr uint32_t kCapDoneIrq = RADIOLIB_SX126X_IRQ_RX_DONE | RADIOLIB_SX126X_IRQ_CRC_ERR |
                                 RADIOLIB_SX126X_IRQ_HEADER_ERR | RADIOLIB_SX126X_IRQ_TIMEOUT;

bool s_capActive = false;
int s_capPreset = 0;
int s_capSync = 0;
uint32_t s_capCount = 0;
CapPacket s_capLog[CAP_LOG];
int s_capLogCount = 0;
uint8_t s_capBuf[256];

// ---------------------------------------------------------------- meter
bool s_meterActive = false;
uint32_t s_meterKhz = 868000;
uint32_t s_meterLastMs = 0;
uint32_t s_meterSamples = 0;
float s_meterSmooth = -120.0f;
float s_meterSum = 0.0f;
int8_t s_meterRssi = -120;
int8_t s_meterPeak = -120;
int8_t s_meterMin = 0;
int8_t s_meterAvg = -120;

}  // namespace

// =================================================================== radio

bool ready() { return g_ok; }

void end() {
    s_specActive = false;
    s_cadActive = false;
    s_cadBusy = false;
    s_capActive = false;
    s_meterActive = false;
    if (g_ok && g_radio != nullptr) g_radio->sleep();
}

// =================================================================== spectrum

int specSpanKhz(int idx) {
    if (idx < 0) idx = 0;
    if (idx >= SPEC_SPAN_COUNT) idx = SPEC_SPAN_COUNT - 1;
    static const int kSpan[SPEC_SPAN_COUNT] = {80000, 40000, 16000, 4000};
    return kSpan[idx];
}

void specStart(uint32_t centerKhz, int spanIdx) {
    if (!initRadio()) return;
    if (spanIdx < 0) spanIdx = 0;
    if (spanIdx >= SPEC_SPAN_COUNT) spanIdx = SPEC_SPAN_COUNT - 1;
    const uint32_t span = (uint32_t)specSpanKhz(spanIdx);
    const uint32_t lo = FREQ_MIN_KHZ + span / 2;
    const uint32_t hi = FREQ_MAX_KHZ - span / 2;
    if (centerKhz < lo) centerKhz = lo;
    if (centerKhz > hi) centerKhz = hi;
    s_cadActive = false;
    s_capActive = false;
    s_meterActive = false;
    s_specCenter = centerKhz;
    s_specSpan = span;
    s_specIdx = 0;
    s_specSweeps = 0;
    s_specPeak = -128;
    s_specAvg = -128;
    s_specPeakKhz = centerKhz;
    for (int i = 0; i < SPEC_BINS; i++) {
        s_specBins[i] = -128;
        s_specHold[i] = -128;
    }
    // Fast, wide LoRa mode settles the RSSI quickly per step.
    configure(s_specCenter, 500.0f, 7, 5, 0x12, 8, 0);
    g_radio->setFrequency(specBinMhz(0));
    s_specActive = true;
}

void specPoll() {
    if (!g_ok || !s_specActive) return;
    const uint32_t t0 = micros();
    while (s_specIdx < SPEC_BINS && (uint32_t)(micros() - t0) < 8000UL) {
        g_radio->standby();
        g_radio->setFrequency(specBinMhz(s_specIdx));
        g_radio->startReceive();
        delayMicroseconds(kRssiSettleUs);
        const int8_t v = dbmToInt8(g_radio->getRSSI(false));
        s_specBins[s_specIdx] = v;
        if (v > s_specHold[s_specIdx]) s_specHold[s_specIdx] = v;
        s_specIdx++;
    }
    if (s_specIdx >= SPEC_BINS) {
        specFinishSweep();
        s_specIdx = 0;
    }
}

const int8_t* specBins() { return s_specBins; }
const int8_t* specPeakHold() { return s_specHold; }
uint32_t specSweeps() { return s_specSweeps; }
uint8_t specProgress() { return (uint8_t)(s_specIdx * 100 / SPEC_BINS); }
int8_t specPeakDbm() { return s_specPeak; }
uint32_t specPeakKhz() { return s_specPeakKhz; }
int8_t specAvgDbm() { return s_specAvg; }

// =================================================================== activity

const char* cadBandName(int band) {
    if (band < 0 || band >= CAD_BAND_COUNT) band = 0;
    return kCadBandName[band];
}
uint32_t cadBandStartKhz(int band) {
    if (band < 0 || band >= CAD_BAND_COUNT) band = 0;
    return kCadStart[band];
}
uint32_t cadBandStepKhz(int band) {
    if (band < 0 || band >= CAD_BAND_COUNT) band = 0;
    return kCadStep[band];
}
int cadBandChannels(int band) {
    if (band < 0 || band >= CAD_BAND_COUNT) band = 0;
    return kCadChannels[band];
}
const char* cadSfName(int idx) {
    if (idx < 0 || idx >= CAD_SF_COUNT) idx = 0;
    return kCadSfName[idx];
}

void cadStart(int band, int sfIdx) {
    if (!initRadio()) return;
    if (band < 0 || band >= CAD_BAND_COUNT) band = 0;
    if (sfIdx < 0 || sfIdx >= CAD_SF_COUNT) sfIdx = 0;
    s_specActive = false;
    s_capActive = false;
    s_meterActive = false;
    s_cadStart = kCadStart[band];
    s_cadStep = kCadStep[band];
    s_cadChannels = kCadChannels[band];
    s_cadIdx = 0;
    s_cadBusy = false;
    s_cadPasses = 0;
    s_cadHitsTotal = 0;
    memset(s_cadHits, 0, sizeof s_cadHits);
    configure(s_cadStart, kCadBw[sfIdx], (uint8_t)kCadSf[sfIdx], 5, 0x12, 8, 0);
    s_cadActive = true;
}

void cadPoll() {
    if (!g_ok || !s_cadActive) return;
    if (!s_cadBusy) {
        const uint32_t khz = s_cadStart + (uint32_t)s_cadIdx * s_cadStep;
        g_radio->standby();
        g_radio->setFrequency((float)khz / 1000.0f);
        if (g_radio->startChannelScan() == RADIOLIB_ERR_NONE) {
            s_cadBusy = true;
            s_cadStartedMs = millis();
        } else {
            cadNextChannel();
        }
        return;
    }
    // CAD finishes on its own in a few ms (30-50 ms at SF11/BW250). Poll the
    // flags without blocking so the screen keeps responding.
    const uint32_t irq = g_radio->getIrqFlags();
    const bool done = (irq & (RADIOLIB_SX126X_IRQ_CAD_DONE | RADIOLIB_SX126X_IRQ_CAD_DETECTED)) != 0;
    if (!done && millis() - s_cadStartedMs < kCadTimeoutMs) return;
    if (g_radio->getChannelScanResult() == RADIOLIB_LORA_DETECTED) {
        if (s_cadHits[s_cadIdx] < 255) s_cadHits[s_cadIdx]++;
        s_cadHitsTotal++;
    }
    cadNextChannel();
}

uint8_t cadHit(int ch) {
    if (ch < 0 || ch >= CAD_MAX_CH) return 0;
    return s_cadHits[ch];
}
uint8_t cadHitMax() {
    uint8_t m = 0;
    for (int i = 0; i < CAD_MAX_CH; i++) {
        if (s_cadHits[i] > m) m = s_cadHits[i];
    }
    return m;
}
uint32_t cadPasses() { return s_cadPasses; }
uint32_t cadHitsTotal() { return s_cadHitsTotal; }
int cadChannel() { return s_cadActive ? s_cadIdx : -1; }

// =================================================================== capture

const CapPreset& capPreset(int idx) {
    if (idx < 0 || idx >= CAP_PRESET_COUNT) idx = 0;
    return kCapPresets[idx];
}
const char* capSyncName(int idx) {
    if (idx < 0 || idx >= CAP_SYNC_COUNT) idx = 0;
    return kCapSyncName[idx];
}

void capStart(int presetIdx, int syncIdx) {
    if (!initRadio()) return;
    if (presetIdx < 0 || presetIdx >= CAP_PRESET_COUNT) presetIdx = 0;
    if (syncIdx < 0 || syncIdx >= CAP_SYNC_COUNT) syncIdx = 0;
    s_specActive = false;
    s_cadActive = false;
    s_meterActive = false;
    s_capPreset = presetIdx;
    s_capSync = syncIdx;
    s_capCount = 0;
    s_capLogCount = 0;
    const CapPreset& p = kCapPresets[presetIdx];
    configure(p.freqKhz, (float)p.bwKhz, p.sf, p.cr, kCapSync[syncIdx], 8, 0);
    g_radio->startReceive();
    s_capActive = true;
}

void capClear() {
    s_capCount = 0;
    s_capLogCount = 0;
}

void capPoll() {
    if (!g_ok || !s_capActive) return;
    const uint32_t irq = g_radio->getIrqFlags() & kCapDoneIrq;
    if (irq == 0) return;
    if (irq & RADIOLIB_SX126X_IRQ_RX_DONE) {
        size_t len = g_radio->getPacketLength();
        if (len > sizeof s_capBuf) len = sizeof s_capBuf;
        const int16_t st = g_radio->readData(s_capBuf, len);
        if (st == RADIOLIB_ERR_NONE || st == RADIOLIB_ERR_CRC_MISMATCH) {
            CapPacket p;
            memset(&p, 0, sizeof p);
            p.rssi = dbmToInt8(g_radio->getRSSI(true));
            p.snr10 = (int16_t)lroundf(g_radio->getSNR() * 10.0f);
            p.len = (uint8_t)(len > 255 ? 255 : len);
            p.stored = (uint8_t)(len > CAP_DATA ? CAP_DATA : len);
            memcpy(p.data, s_capBuf, p.stored);
            for (int i = CAP_LOG - 1; i > 0; i--) s_capLog[i] = s_capLog[i - 1];
            s_capLog[0] = p;
            if (s_capLogCount < CAP_LOG) s_capLogCount++;
            s_capCount++;
        }
    }
    // A finished frame, a bad header or a timeout: listen again.
    g_radio->startReceive();
}

uint32_t capCount() { return s_capCount; }
const CapPacket* capNewest() { return s_capLogCount > 0 ? &s_capLog[0] : nullptr; }
const CapPacket* capLogAt(int i) {
    if (i < 0 || i >= s_capLogCount) return nullptr;
    return &s_capLog[i];
}
int capLogCount() { return s_capLogCount; }

// =================================================================== meter

void meterStart(uint32_t freqKhz) {
    if (!initRadio()) return;
    if (freqKhz < FREQ_MIN_KHZ) freqKhz = FREQ_MIN_KHZ;
    if (freqKhz > FREQ_MAX_KHZ) freqKhz = FREQ_MAX_KHZ;
    s_specActive = false;
    s_cadActive = false;
    s_capActive = false;
    s_meterKhz = freqKhz;
    configure(freqKhz, 500.0f, 7, 5, 0x12, 8, 0);
    meterReset();
    s_meterLastMs = 0;
    s_meterActive = true;
}

void meterReset() {
    s_meterSamples = 0;
    s_meterSmooth = -120.0f;
    s_meterSum = 0.0f;
    s_meterRssi = -120;
    s_meterPeak = -120;
    s_meterMin = 0;
    s_meterAvg = -120;
}

void meterPoll() {
    if (!g_ok || !s_meterActive) return;
    const uint32_t now = millis();
    if (s_meterLastMs != 0 && now - s_meterLastMs < 60UL) return;
    s_meterLastMs = now ? now : 1;
    g_radio->standby();
    g_radio->setFrequency((float)s_meterKhz / 1000.0f);
    g_radio->startReceive();
    delayMicroseconds(kRssiSettleUs);
    float dbm = g_radio->getRSSI(false);
    if (dbm < -128.0f) dbm = -128.0f;
    if (dbm > 0.0f) dbm = 0.0f;
    const int8_t v = (int8_t)lroundf(dbm);
    if (s_meterSamples == 0) {
        s_meterSmooth = dbm;
        s_meterPeak = v;
        s_meterMin = v;
    } else {
        s_meterSmooth += (dbm - s_meterSmooth) * 0.35f;
        if (v > s_meterPeak) s_meterPeak = v;
        if (v < s_meterMin) s_meterMin = v;
    }
    s_meterSum += dbm;
    s_meterSamples++;
    s_meterRssi = (int8_t)lroundf(s_meterSmooth);
    s_meterAvg = (int8_t)lroundf(s_meterSum / (float)s_meterSamples);
}

int8_t meterRssi() { return s_meterRssi; }
int8_t meterPeak() { return s_meterPeak; }
int8_t meterAvg() { return s_meterAvg; }
int8_t meterMin() { return s_meterMin; }

}  // namespace lora
