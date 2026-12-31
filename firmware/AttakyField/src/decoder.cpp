// Lightweight AM/OOK and FM/FSK decoder for the Cyber Deck Plus SDR page.

#include "decoder.h"

#include <math.h>
#include <stdio.h>
#include <string.h>

namespace decoder {
namespace {

struct ProfileDef {
    const char* label;
    const char* shortName;
    uint8_t demod;
    uint32_t rate;
    bool highRate;
};

const ProfileDef kProfiles[PROFILE_COUNT] = {
    {"AM/OOK 250kS/s", "OOK 250", DEMOD_OOK, 250000u, false},
    {"FM/FSK 250kS/s", "FSK 250", DEMOD_FSK, 250000u, false},
    {"FM/FSK 2MS/s", "FSK 2M", DEMOD_FSK, 2000000u, true},
    {"FM/FSK 4MS/s", "FSK 4M", DEMOD_FSK, 4000000u, true},
};

const ProfileDef& prof(uint8_t p) {
    return kProfiles[p < PROFILE_COUNT ? p : 0];
}

constexpr uint32_t BLE_ACCESS_ADDRESS = 0x8E89BED6u;
constexpr uint16_t SYNC_LOW_A = 0xAAAAu;  // 16-bit 0xAA 0xAA (250 kS/s)
constexpr uint16_t SYNC_LOW_B = 0x5555u;  // same preamble, inverted polarity
constexpr uint8_t SYNC_HIGH_A = 0xAAu;    // 8-bit 0xAA preamble (2/4 MS/s)
constexpr uint8_t SYNC_HIGH_B = 0x55u;    // 8-bit 0x55 preamble
constexpr int MIN_PACKET_BYTES = 2;
constexpr float OOK_FAST_ALPHA = 0.5f;
constexpr float OOK_SLOW_ALPHA = 0.002f;

}  // namespace

uint32_t profileRate(uint8_t profile) { return prof(profile).rate; }
uint8_t profileDemod(uint8_t profile) { return prof(profile).demod; }
bool profileHighRate(uint8_t profile) { return prof(profile).highRate; }
const char* profileLabel(uint8_t profile) { return prof(profile).label; }
const char* profileShort(uint8_t profile) { return prof(profile).shortName; }

void Decoder::clampPeriod() {
    const float minP = 2.0f;
    const float maxP = g_sampleRate > 1000.0f ? g_sampleRate / 100.0f : 2000.0f;
    if (g_bitPeriod < minP) g_bitPeriod = minP;
    if (g_bitPeriod > maxP) g_bitPeriod = maxP;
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
    g_bitPeriod = 16.0f;
    g_nextSample = 0.0f;
    g_sinceEdge = 0;
    g_syncReg = 0;
    g_lsbReg = 0;
    g_collecting = false;
    g_collectingKind = PKT_GENERIC;
    g_bleExpected = 0;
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

void Decoder::setProfile(uint8_t profile) {
    g_profile = profile < PROFILE_COUNT ? profile : 0;
    const ProfileDef& pd = prof(g_profile);
    g_demod = pd.demod;
    g_sampleRate = (float)pd.rate;
    reset();
}

const Packet* Decoder::packet(int newestIndex) const {
    if (newestIndex < 0 || newestIndex >= g_packetCount) return nullptr;
    int idx = g_pktHead - 1 - newestIndex;
    while (idx < 0) idx += MAX_PACKETS;
    return &g_packets[idx % MAX_PACKETS];
}

void Decoder::startCollect(uint8_t kind) {
    g_collecting = true;
    g_collectingKind = kind;
    g_bytePos = 0;
    g_curByte = 0;
    g_bitFill = 0;
    g_bleExpected = 0;
}

void Decoder::fillBleInfo(Packet& p) const {
    strncpy(p.info, "BLE ADV", sizeof p.info - 1);
    if (p.len < 2) return;
    const uint8_t pduType = p.data[0] & 0x0Fu;
    const uint8_t pduLen = p.data[1] & 0x3Fu;
    int end = 2 + (int)pduLen;
    if (end > (int)p.len) end = (int)p.len;
    // Legacy advertising PDUs with AdvA carry 6 address bytes before AdvData.
    const bool hasAdvA = (pduType == 0 || pduType == 1 || pduType == 2 ||
                          pduType == 4 || pduType == 6);
    int pos = hasAdvA ? 8 : 2;
    bool hasName = false;
    char name[24] = {0};
    bool remoteId = false;
    int ridMsg = -1;
    while (pos + 2 <= end) {
        const int alen = p.data[pos];
        if (alen <= 0 || pos + 1 + alen > end) break;
        const uint8_t atype = p.data[pos + 1];
        const uint8_t* const ad = p.data + pos + 2;
        const int dlen = alen - 1;
        if ((atype == 0x08 || atype == 0x09) && dlen > 0) {
            int n = 0;
            for (int i = 0; i < dlen && n < 20; i++) {
                const uint8_t c = ad[i];
                if (c >= 32 && c <= 126) name[n++] = (char)c;
                else name[n++] = '.';
            }
            name[n] = '\0';
            hasName = true;
        } else if (atype == 0x16 && dlen >= 4) {
            const uint16_t uuid = (uint16_t)(ad[0] | ((uint16_t)ad[1] << 8));
            if (uuid == 0xFFFAu) {
                remoteId = true;
                // Open Drone ID: [app 0x0D][counter][25-byte ODID message...]
                if (ad[2] == 0x0Du && dlen >= 5) {
                    ridMsg = (ad[4] >> 4) & 0x0F;
                }
            }
        }
        pos += 1 + alen;
    }
    char out[44];
    if (remoteId) {
        static const char* const kMsg[] = {"Basic ID", "Location", "Self ID",
                                           "Auth", "System", "Operator ID"};
        if (ridMsg >= 0 && ridMsg <= 5) snprintf(out, sizeof out, "REMOTE ID %s", kMsg[ridMsg]);
        else if (ridMsg == 0x0F) snprintf(out, sizeof out, "REMOTE ID pack");
        else snprintf(out, sizeof out, "REMOTE ID");
    } else if (hasName && name[0] != '\0') {
        snprintf(out, sizeof out, "BLE %s", name);
    } else {
        snprintf(out, sizeof out, "BLE ADV");
    }
    strncpy(p.info, out, sizeof p.info - 1);
    p.info[sizeof p.info - 1] = '\0';
}

void Decoder::storePacket() {
    if (g_bytePos < MIN_PACKET_BYTES) return;
    Packet p;
    p.len = (uint8_t)g_bytePos;
    p.kind = g_collectingKind;
    memcpy(p.data, g_pktBuf, (size_t)g_bytePos);
    if (p.kind == PKT_BLE) fillBleInfo(p);
    g_packets[g_pktHead] = p;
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
    g_bleExpected = 0;
    g_syncReg = 0;
    g_lsbReg = 0;
}

void Decoder::emitBit(bool bit) {
    g_lastBits = (g_lastBits << 1) | (bit ? 1u : 0u);
    g_syncReg = (uint16_t)((g_syncReg << 1) | (bit ? 1u : 0u));
    g_lsbReg = (g_lsbReg >> 1) | (bit ? 0x80000000u : 0u);

    if (g_collecting) {
        if (g_collectingKind == PKT_BLE) {
            // BLE sends each byte least-significant bit first.
            g_curByte |= (uint8_t)((bit ? 1u : 0u) << g_bitFill);
            if (++g_bitFill == 8) {
                g_bitFill = 0;
                if (g_bytePos < MAX_PACKET_BYTES) g_pktBuf[g_bytePos++] = g_curByte;
                g_curByte = 0;
                if (g_bytePos == 2) {
                    const int total = 2 + (int)(g_pktBuf[1] & 0x3Fu) + 3;  // header + payload + CRC
                    g_bleExpected = (uint8_t)(total > MAX_PACKET_BYTES ? MAX_PACKET_BYTES : total);
                }
                if (g_bytePos >= MAX_PACKET_BYTES ||
                    (g_bleExpected != 0 && g_bytePos >= g_bleExpected)) {
                    finishCollect();
                }
            }
            return;
        }
        // Generic packets: bytes most-significant bit first.
        g_curByte = (uint8_t)((g_curByte << 1) | (bit ? 1u : 0u));
        if (++g_bitFill == 8) {
            g_bitFill = 0;
            if (g_bytePos < MAX_PACKET_BYTES) g_pktBuf[g_bytePos++] = g_curByte;
            g_curByte = 0;
            if (g_bytePos >= MAX_PACKET_BYTES) finishCollect();
        }
        // A BLE packet can begin on a generic preamble match: switch when
        // the 32-bit access address completes.
        if (g_collecting && g_lsbReg == BLE_ACCESS_ADDRESS) startCollect(PKT_BLE);
        return;
    }

    // Search for the BLE access address first; it is the most reliable frame.
    if (g_lsbReg == BLE_ACCESS_ADDRESS) {
        startCollect(PKT_BLE);
        return;
    }
    if (prof(g_profile).highRate) {
        const uint8_t b = (uint8_t)(g_syncReg & 0xFFu);
        if (b == SYNC_HIGH_A || b == SYNC_HIGH_B) startCollect(PKT_GENERIC);
    } else {
        if (g_syncReg == SYNC_LOW_A || g_syncReg == SYNC_LOW_B) startCollect(PKT_GENERIC);
    }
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
        const float minP = 2.0f;
        const float maxP = g_sampleRate > 1000.0f ? g_sampleRate / 100.0f : 2000.0f;
        if (g_seenEdge && interval >= minP && interval <= maxP * 4.0f) {
            if (!g_periodInit) {
                g_bitPeriod = interval;
                g_periodInit = true;
                clampPeriod();
            } else if (interval < g_bitPeriod) {
                g_bitPeriod = g_bitPeriod * 0.70f + interval * 0.30f;
                clampPeriod();
            } else if (interval < g_bitPeriod * 1.35f) {
                g_bitPeriod = g_bitPeriod * 0.92f + interval * 0.08f;
                clampPeriod();
            } else if (interval > g_bitPeriod * 1.6f && interval < g_bitPeriod * 2.6f) {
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
        g_lsbReg = 0;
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
