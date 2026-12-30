// Sub-GHz LoRa RF tools for the Ra-01SH (SX1262) on Expand LoRa / GPS 1.0
// (Lora Junior). Receive only: nothing here transmits. Four tools share the
// radio one at a time: spectrum analyzer, channel activity (CAD) scan, raw
// packet capture and a live RSSI meter.
#pragma once

#include <stdint.h>

namespace lora {

constexpr uint32_t FREQ_MIN_KHZ = 850000;  // 850 MHz
constexpr uint32_t FREQ_MAX_KHZ = 930000;  // 930 MHz

// --- radio ---
void end();  // stops the active tool and puts the radio to sleep
bool ready();

// --- spectrum analyzer ---
constexpr int SPEC_BINS = 128;
constexpr int SPEC_SPAN_COUNT = 4;
int specSpanKhz(int idx);  // 80000, 40000, 16000, 4000 kHz
void specStart(uint32_t centerKhz, int spanIdx);
void specPoll();  // advances the sweep by a few milliseconds of samples
const int8_t* specBins();      // SPEC_BINS values in dBm (-128 = not read yet)
const int8_t* specPeakHold();  // SPEC_BINS max values since specStart
uint32_t specSweeps();
uint8_t specProgress();  // 0..100 of the sweep in progress
int8_t specPeakDbm();
uint32_t specPeakKhz();
int8_t specAvgDbm();

// --- channel activity detection (LoRa preamble scan) ---
constexpr int CAD_MAX_CH = 64;
constexpr int CAD_BAND_COUNT = 2;
constexpr int CAD_SF_COUNT = 3;
const char* cadBandName(int band);  // "868" or "915"
uint32_t cadBandStartKhz(int band);
uint32_t cadBandStepKhz(int band);
int cadBandChannels(int band);
const char* cadSfName(int idx);  // "SF7 125", "SF10 125", "SF11 250"
void cadStart(int band, int sfIdx);
void cadPoll();
uint8_t cadHit(int ch);  // saturating hit count
uint8_t cadHitMax();
uint32_t cadPasses();
uint32_t cadHitsTotal();
int cadChannel();  // channel being scanned, 0..n-1

// --- raw packet capture ---
constexpr int CAP_PRESET_COUNT = 8;
constexpr int CAP_SYNC_COUNT = 3;
constexpr int CAP_LOG = 8;
constexpr int CAP_DATA = 40;
struct CapPreset {
    uint32_t freqKhz;
    uint16_t bwKhz;
    uint8_t sf;
    uint8_t cr;
};
struct CapPacket {
    int8_t rssi;
    int16_t snr10;  // SNR in tenths of a dB
    uint8_t len;
    uint8_t stored;
    uint8_t data[CAP_DATA];
};
const CapPreset& capPreset(int idx);
const char* capSyncName(int idx);  // "12", "34", "2B"
void capStart(int presetIdx, int syncIdx);
void capPoll();
void capClear();
uint32_t capCount();
const CapPacket* capNewest();
const CapPacket* capLogAt(int i);  // 0 = newest
int capLogCount();

// --- live signal meter ---
void meterStart(uint32_t freqKhz);
void meterPoll();
void meterReset();
int8_t meterRssi();
int8_t meterPeak();
int8_t meterAvg();
int8_t meterMin();

}  // namespace lora
