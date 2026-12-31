// Lightweight AM/OOK and FM/FSK decoder for the Cyber Deck Plus SDR page.

#include "decoder.h"

#include <math.h>
#include <string.h>

namespace decoder {
namespace {

constexpr float SAMPLE_RATE = 250000.0f;
constexpr float MIN_BIT_PERIOD = 4.0f;     // 62.5 kbps at 250 kS/s
constexpr float MAX_BIT_PERIOD = 2000.0f;  // 125 bps at 250 kS/s
constexpr float INIT_BIT_PERIOD = 16.0f;   // 15.6 kbps default

constexpr uint16_t SYNC_A = 0xAAAAu;  // 1010 1010 1010 1010 (0xAA 0xAA)
constexpr uint16_t SYNC_B = 0x5555u;  // same preamble with inverted polarity
constexpr int MIN_PACKET_BYTES = 2;
constexpr float OOK_FAST_ALPHA = 0.5f;
constexpr float OOK_SLOW_ALPHA = 0.002f;

}  // namespace

const char* demodLabel(uint8_t d) { return d == DEMOD_FSK ? "FM/FSK" : "AM/OOK"; }

void Decoder::clampPeriod() {
    if (g_bitPeriod < MIN_BIT_PERIOD) g_bitPeriod = MIN_BIT_PERIOD;
    if (g_bitPeriod > MAX_BIT_PERIOD) g_bitPeriod = MAX_BIT_PERIOD;
}

void Decoder::reset() {
    g_haveBurst = false;
    g_lastFeedMs = 0;
    g_havePrev = false;
    g_prevI = 0.0f;
    g_prevQ = 0.0f;
    g_ookInit = false;
    g_fast = 0.0f;
    g_slow = 0.0f;
    g_haveSym = false;
    g_seenEdge = false;
    g_prevSym = false;
    g_periodInit = false;
    g_bitPeriod = INIT_BIT_PERIOD;
    g_nextSample = 0.0f;
    g_sinceEdge = 0;
    g_syncReg = 0;
    g_collecting = false;
    memset(g_pktBuf, 0, sizeof g_pktBuf);
    g_bytePos = 0;
    g_curByte = 0;
    g_bitFill = 0;
    memset(g_packets, 0, sizeof g_packets);
    g_pktHead = 0;
    g_packetCount = 0;
    g_packetEvents = 0;
    g_lastBits = 0;
}

void Decoder::setDemod(uint8_t demod) {
    g_demod = (demod == DEMOD_FSK) ? DEMOD_FSK : DEMOD_OOK;
    reset();
}

const Packet* Decoder::packet(int newestIndex) const {
    if (newestIndex < 0 || newestIndex >= g_packetCount) return nullptr;
    int idx = g_pktHead - 1 - newestIndex;
    while (idx < 0) idx += MAX_PACKETS;
    return &g_packets[idx % MAX_PACKETS];
}

void Decoder::startCollect() {
    g_collecting = true;
    g_bytePos = 0;
    g_curByte = 0;
    g_bitFill = 0;
}

void Decoder::storePacket() {
    if (g_bytePos < MIN_PACKET_BYTES) return;
    Packet& p = g_packets[g_pktHead];
    memset(&p, 0, sizeof p);
    p.len = (uint8_t)g_bytePos;
    memcpy(p.data, g_pktBuf, (size_t)g_bytePos);
    g_pktHead = (g_pktHead + 1) % MAX_PACKETS;
    if (g_packetCount < MAX_PACKETS) g_packetCount++;
    g_packetEvents++;
}

void Decoder::finishCollect() {
    if (g_collecting) storePacket();
    g_collecting = false;
    g_bytePos = 0;
    g_curByte = 0;
    g_bitFill = 0;
    g_syncReg = 0;
}

void Decoder::emitBit(bool bit) {
    g_lastBits = (g_lastBits << 1) | (bit ? 1u : 0u);
    if (g_collecting) {
        g_curByte = (uint8_t)((g_curByte << 1) | (bit ? 1u : 0u));
        if (++g_bitFill == 8) {
            g_bitFill = 0;
            if (g_bytePos < MAX_PACKET_BYTES) g_pktBuf[g_bytePos++] = g_curByte;
            g_curByte = 0;
            if (g_bytePos >= MAX_PACKET_BYTES) finishCollect();
        }
        return;
    }
    g_syncReg = (uint16_t)((g_syncReg << 1) | (bit ? 1u : 0u));
    if (g_syncReg == SYNC_A || g_syncReg == SYNC_B) startCollect();
}

void Decoder::processSample(bool d) {
    if (!g_haveSym) {
        g_haveSym = true;
        g_prevSym = d;
        g_sinceEdge = 0;
        return;
    }

    if (d != g_prevSym) {
        const float interval = (float)(g_sinceEdge + 1);
        if (g_seenEdge && interval >= MIN_BIT_PERIOD && interval <= MAX_BIT_PERIOD * 4.0f) {
            if (!g_periodInit) {
                g_bitPeriod = interval;
                g_periodInit = true;
                clampPeriod();
            } else if (interval < g_bitPeriod) {
                // Shorter run: pull the estimate down toward one bit time.
                g_bitPeriod = g_bitPeriod * 0.70f + interval * 0.30f;
                clampPeriod();
            } else if (interval < g_bitPeriod * 1.35f) {
                // Near one bit time: track small drift both ways.
                g_bitPeriod = g_bitPeriod * 0.92f + interval * 0.08f;
                clampPeriod();
            } else if (interval > g_bitPeriod * 1.6f && interval < g_bitPeriod * 2.6f) {
                // Probably a two-bit run: pull gently toward half.
                const float half = interval * 0.5f;
                if (half < g_bitPeriod) {
                    g_bitPeriod = g_bitPeriod * 0.96f + half * 0.04f;
                    clampPeriod();
                }
            }
        }
        g_prevSym = d;
        g_sinceEdge = 0;
        g_seenEdge = true;
        // Re-align to the middle of the new bit and wait for the sample point.
        g_nextSample = g_bitPeriod * 0.5f;
        return;
    }

    g_sinceEdge++;
    if (!g_seenEdge) return;

    if (g_collecting && (float)g_sinceEdge > g_bitPeriod * 24.0f) {
        finishCollect();
        return;
    }

    g_nextSample -= 1.0f;
    if (g_nextSample <= 0.0f) {
        emitBit(d);
        g_nextSample += g_bitPeriod;
        if (g_nextSample <= 0.0f) g_nextSample = g_bitPeriod;
    }
}

void Decoder::feed(const float* i, const float* q, int n, uint32_t nowMs) {
    if (i == nullptr || q == nullptr || n <= 0) return;

    // A new capture frame is a new phase snapshot: reset the burst state but
    // keep the bit-period estimate so the clock locks faster.
    if (!g_haveBurst || (uint32_t)(nowMs - g_lastFeedMs) > 25UL) {
        g_havePrev = false;
        g_haveSym = false;
        g_seenEdge = false;
        g_nextSample = 0.0f;
        g_sinceEdge = 0;
        g_ookInit = false;
        g_syncReg = 0;
    }
    g_lastFeedMs = nowMs;
    g_haveBurst = true;

    if (g_demod == DEMOD_FSK) {
        for (int k = 0; k < n; k++) {
            if (!g_havePrev) {
                g_prevI = i[k];
                g_prevQ = q[k];
                g_havePrev = true;
                continue;
            }
            const float curI = i[k];
            const float curQ = q[k];
            // Instantaneous phase difference: positive = 1, negative = 0.
            const float cross = g_prevI * curQ - g_prevQ * curI;
            const float dot = g_prevI * curI + g_prevQ * curQ;
            const bool bit = atan2f(cross, dot) >= 0.0f;
            g_prevI = curI;
            g_prevQ = curQ;
            processSample(bit);
        }
    } else {
        for (int k = 0; k < n; k++) {
            const float mag = sqrtf(i[k] * i[k] + q[k] * q[k]);
            if (!g_ookInit) {
                g_fast = mag;
                g_slow = mag;
                g_ookInit = true;
            }
            g_fast += OOK_FAST_ALPHA * (mag - g_fast);
            g_slow += OOK_SLOW_ALPHA * (mag - g_slow);
            processSample(g_fast > g_slow);
        }
    }

    // The snapshot ends here: keep any bytes collected so far and wait for
    // the next capture frame.
    if (g_collecting) finishCollect();
}

}  // namespace decoder
