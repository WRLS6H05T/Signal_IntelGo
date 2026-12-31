// Lightweight 2.4 GHz decoder for the Cyber Deck Plus SDR page.
//
// Works on decimated complex I/Q samples from sdr::captureDecoder(). Each
// profile selects the sample rate and demodulator:
//   0  AM/OOK 250 kS/s  narrowband OOK/ASK sensors, remotes, oven bursts
//   1  FM/FSK 250 kS/s  narrowband FSK remotes, telemetry, audio
//   2  FM/FSK 2 MS/s    BLE 1M, nRF24 1M, 500 kbps-1 Mbps RC/telemetry
//   3  FM/FSK 4 MS/s    nRF24 2M, 2 Mbps RC/telemetry
//
// A simple edge-timed bit clock feeds sync detection. Low-rate profiles look
// for a 16-bit 0xAA 0xAA preamble (or 0x55 0x55). High-rate profiles look for
// an 8-bit 0xAA/0x55 preamble and the BLE advertising access address
// 0x8E89BED6. BLE advertising payloads are parsed for device names and
// ASTM F3411 Drone Remote ID service data (UUID 0xFFFA, app code 0x0D).
//
// Pure math: no Arduino calls, so the radio task can run it on core 0 while
// the UI task draws the result on core 1.

#pragma once

#include <stddef.h>
#include <stdint.h>

namespace decoder {

enum Demod : uint8_t {
    DEMOD_OOK = 0,  // AM / OOK: magnitude threshold
    DEMOD_FSK = 1,  // FM / FSK: phase difference sign
};

enum PacketKind : uint8_t {
    PKT_GENERIC = 0,
    PKT_BLE = 1,
};

constexpr int PROFILE_COUNT = 4;
constexpr int MAX_PACKETS = 4;
constexpr int MAX_PACKET_BYTES = 64;

struct Packet {
    uint8_t len = 0;
    uint8_t kind = PKT_GENERIC;
    char info[44] = {0};  // e.g. "BLE MyBand" or "REMOTE ID Location"
    uint8_t data[MAX_PACKET_BYTES] = {0};
};

/** Decoder profile properties. Out-of-range profiles fall back to profile 0. */
uint32_t profileRate(uint8_t profile);
uint8_t profileDemod(uint8_t profile);
bool profileHighRate(uint8_t profile);
const char* profileLabel(uint8_t profile);  // "FM/FSK 2MS/s"
const char* profileShort(uint8_t profile);  // "FSK 2M"
/** BLE channel index for an exact MHz tune, or -1 if not a BLE channel. */
int bleChannelForMhz(uint32_t mhz);

class Decoder {
  public:
    Decoder() { reset(); }

    /** Clears packets, bit clock and demodulator state. */
    void reset();

    /** Selects a profile (rate and demodulator) and resets. */
    void setProfile(uint8_t profile);

    /**
     * Feeds one decimated burst of standard I/Q samples at the profile rate.
     * New packets become available through packet().
     */
    void feed(const int16_t* i, const int16_t* q, int n, uint32_t nowMs, int bleChannel = -1);

    uint8_t profile() const { return g_profile; }
    uint8_t demod() const { return g_demod; }
    /** True while a packet is being collected. */
    bool collecting() const { return g_collecting; }
    /** Complete bytes collected in the current packet. */
    int collectBytes() const { return g_bytePos; }
    /** Estimated bit rate in bits per second (0 until an edge is seen). */
    float bitRate() const { return g_periodInit ? g_sampleRate / g_bitPeriod : 0.0f; }
    /** Total packets saved since reset. */
    uint32_t packetEvents() const { return g_packetEvents; }
    /** Number of packets kept in the ring (up to MAX_PACKETS). */
    int packetCount() const { return g_packetCount; }
    /** 0 = newest packet, 1 = previous. Null when out of range. */
    const Packet* packet(int newestIndex) const;
    /** Last 32 demodulated bits, newest in bit 0. */
    uint32_t lastBits() const { return g_lastBits; }

  private:
    void processSample(bool bit);
    void emitBit(bool bit);
    void startCollect(uint8_t kind, bool invert = false);
    void finishCollect();
    void storePacket();
    void fillBleInfo(Packet& p) const;
    void clampPeriod();
    void resetBleSampler();
    void processBleSample(uint8_t phase, bool rawBit, uint8_t channel);
    void finishBleStream(int idx, bool complete);
    void storeBlePacket(const uint8_t* data, int len);

    uint8_t g_profile = 0;
    uint8_t g_demod = DEMOD_OOK;
    float g_sampleRate = 250000.0f;

    // Burst state.
    bool g_haveBurst = false;
    uint32_t g_lastFeedMs = 0;
    bool g_havePrev = false;
    float g_prevI = 0.0f;
    float g_prevQ = 0.0f;

    // OOK envelope slicer.
    bool g_ookInit = false;
    float g_fast = 0.0f;
    float g_slow = 0.0f;

    // Edge-timed bit clock.
    bool g_haveSym = false;
    bool g_seenEdge = false;
    bool g_prevSym = false;
    bool g_periodInit = false;
    float g_bitPeriod = 16.0f;
    float g_nextSample = 0.0f;
    int g_sinceEdge = 0;

    // Sync matchers and packet assembly.
    uint16_t g_syncReg = 0;
    uint32_t g_lsbReg = 0;
    bool g_collecting = false;
    uint8_t g_collectingKind = PKT_GENERIC;
    bool g_bleInvert = false;
    uint8_t g_bleExpected = 0;
    uint8_t g_pktBuf[MAX_PACKET_BYTES] = {0};
    int g_bytePos = 0;
    uint8_t g_curByte = 0;
    uint8_t g_bitFill = 0;

    // Output ring.
    Packet g_packets[MAX_PACKETS] = {};
    int g_pktHead = 0;
    int g_packetCount = 0;
    uint32_t g_packetEvents = 0;
    uint32_t g_lastBits = 0;

    // Parallel 1 Msym/s samplers for high-rate FSK profiles: 2 streams at
    // 2 MS/s, 4 streams at 4 MS/s. Each stream searches for the BLE access
    // address, then dewhitens and stores advertising packets.
    static constexpr int BLE_STREAMS = 4;
    uint32_t g_bleReg[BLE_STREAMS] = {};
    bool g_bleActive[BLE_STREAMS] = {};
    bool g_bleStreamInv[BLE_STREAMS] = {};
    uint8_t g_bleWhite[BLE_STREAMS] = {};
    uint8_t g_bleBuf[BLE_STREAMS][MAX_PACKET_BYTES] = {};
    uint8_t g_blePos[BLE_STREAMS] = {};
    uint8_t g_bleCur[BLE_STREAMS] = {};
    uint8_t g_bleFill[BLE_STREAMS] = {};
    uint8_t g_bleTotal[BLE_STREAMS] = {};
};

}  // namespace decoder
