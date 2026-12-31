// Lightweight 2.4 GHz decoder for the Cyber Deck Plus SDR page.
//
// Works on decimated 250 kS/s complex samples from sdr::captureDecoder().
// AM/OOK uses an envelope threshold (fast/slow magnitude) and FM/FSK uses
// the phase difference between samples. A simple edge-timed bit clock feeds
// a sync-word packet slicer (0xAA 0xAA or 0x55 0x55) that stores packet bytes
// for the on-screen hex and ASCII view.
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

constexpr int MAX_PACKETS = 4;
constexpr int MAX_PACKET_BYTES = 64;

struct Packet {
    uint8_t len;
    uint8_t data[MAX_PACKET_BYTES];
};

class Decoder {
  public:
    Decoder() { reset(); }

    /** Clears packets, bit clock and demodulator state. */
    void reset();

    /** Selects the demodulator and resets. */
    void setDemod(uint8_t demod);

    /**
     * Feeds one decimated burst of standard I/Q samples at 250 kS/s.
     * New packets become available through packet().
     */
    void feed(const float* i, const float* q, int n, uint32_t nowMs);

    uint8_t demod() const { return g_demod; }
    /** True while a packet is being collected after a sync word. */
    bool collecting() const { return g_collecting; }
    /** Complete bytes collected in the current packet. */
    int collectBytes() const { return g_bytePos; }
    /** Estimated bit rate in bits per second (0 until an edge is seen). */
    float bitRate() const { return g_periodInit ? 250000.0f / g_bitPeriod : 0.0f; }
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
    void startCollect();
    void finishCollect();
    void storePacket();
    void clampPeriod();

    uint8_t g_demod = DEMOD_OOK;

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

    // Sync matcher and packet assembly.
    uint16_t g_syncReg = 0;
    bool g_collecting = false;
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
};

const char* demodLabel(uint8_t demod);

}  // namespace decoder
