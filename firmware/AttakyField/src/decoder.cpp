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
    {"OOK 250kS/s narrow", "OOK 250", DEMOD_OOK, 250000u, false},
    {"FSK 250kS/s slow", "FSK 250", DEMOD_FSK, 250000u, false},
    // Both high-rate profiles capture at 4 MS/s so BLE can fit. BLE names
    // appear only when a captured packet has a name field, usually in a scan response.
    {"FSK 2M 4MS/s (BLE)", "FSK 2M", DEMOD_FSK, 4000000u, true},
    {"FSK 4M 4MS/s (BLE)", "FSK 4M", DEMOD_FSK, 4000000u, true},
};

const ProfileDef& prof(uint8_t p) {
    return kProfiles[p < PROFILE_COUNT ? p : 0];
}

constexpr uint32_t BLE_ACCESS_ADDRESS = 0x8E89BED6u;
constexpr uint32_t BLE_ACCESS_ADDRESS_INV = 0x71764129u;  // bit-inverted polarity
constexpr uint16_t SYNC_LOW_A = 0xAAAAu;  // 16-bit 0xAA 0xAA (250 kS/s)
constexpr uint16_t SYNC_LOW_B = 0x5555u;  // same preamble, inverted polarity
constexpr uint8_t SYNC_HIGH_A = 0xAAu;    // 8-bit 0xAA preamble (2/4 MS/s)
constexpr uint8_t SYNC_HIGH_B = 0x55u;    // 8-bit 0x55 preamble
constexpr int MIN_PACKET_BYTES = 2;
constexpr float OOK_FAST_ALPHA = 0.5f;
constexpr float OOK_SLOW_ALPHA = 0.002f;

uint32_t bleCrc24(const uint8_t* pdu, int len) {
    uint32_t r = 0x555555u;
    for (int i = 0; i < len; i++) {
        const uint8_t b = pdu[i];
        for (int j = 0; j < 8; j++) {
            const uint32_t fb = ((r >> 23) & 1u) ^ ((b >> j) & 1u);
            r = (r << 1) & 0xFFFFFFu;
            if (fb != 0) r ^= 0x00065Bu;
        }
    }
    return r;
}

// BLE CRC is sent from position 23 down to position 0, LSB first per byte.
uint8_t bleCrcWireByte(uint32_t r, int byteIndex) {
    uint8_t out = 0;
    for (int j = 0; j < 8; j++) {
        const int bitPos = 23 - (byteIndex * 8 + j);
        if (bitPos >= 0 && ((r >> bitPos) & 1u)) out |= (uint8_t)(1u << j);
    }
    return out;
}

bool bleHeaderOk(const uint8_t* data, int len) {
    if (len < 2) return false;
    const uint8_t h0 = data[0];
    const uint8_t h1 = data[1];
    const uint8_t type = h0 & 0x0Fu;
    if (type > 6u || (h0 & 0x30u) != 0u || (h1 & 0xC0u) != 0u) return false;
    const int payload = (int)(h1 & 0x3Fu);
    if (payload < 6 || payload > 37) return false;
    return len <= 2 + payload + 3;
}

// CRC bytes are sent from bit 23 down to 0, LSB first in each wire byte.
uint32_t bleCrcWireToR(const uint8_t* crcBytes) {
    uint32_t r = 0;
    for (int k = 0; k < 3; k++) {
        for (int j = 0; j < 8; j++) {
            const int bitPos = 23 - (k * 8 + j);
            if (bitPos >= 0 && (crcBytes[k] & (1u << j)) != 0u) r |= (1u << bitPos);
        }
    }
    return r;
}

// Linear CRC-24 change caused by one bit flip in a pdu of [len] bytes.
uint32_t bleCrcDelta(int len, int bitIndex) {
    uint32_t r = 0;
    const int byteIndex = bitIndex >> 3;
    const uint8_t bitMask = (uint8_t)(1u << (bitIndex & 7));
    for (int i = 0; i < len; i++) {
        const uint8_t b = (i == byteIndex) ? bitMask : 0u;
        for (int j = 0; j < 8; j++) {
            const uint32_t fb = ((r >> 23) & 1u) ^ ((b >> j) & 1u);
            r = (r << 1) & 0xFFFFFFu;
            if (fb != 0u) r ^= 0x00065Bu;
        }
    }
    return r;
}

// Recover a packet with one or two bit errors and a valid CRC syndrome.
bool bleCorrectCrc(uint8_t* data, int payload, int len) {
    const int ldata = 2 + payload;
    const uint32_t expected = bleCrc24(data, ldata);
    const uint32_t received = bleCrcWireToR(data + ldata);
    const uint32_t syn = expected ^ received;
    if (syn == 0u) return true;
    constexpr int MAX_BITS = (2 + 37) * 8 + 24;
    uint32_t delta[MAX_BITS];
    uint16_t byteIndex[MAX_BITS];
    uint8_t bitMask[MAX_BITS];
    int count = 0;
    for (int bit = 0; bit < ldata * 8; bit++) {
        delta[count] = bleCrcDelta(ldata, bit);
        byteIndex[count] = (uint16_t)(bit >> 3);
        bitMask[count] = (uint8_t)(1u << (bit & 7));
        count++;
    }
    for (int k = 0; k < 3; k++) {
        for (int j = 0; j < 8; j++) {
            const int bitPos = 23 - (k * 8 + j);
            delta[count] = 1u << bitPos;
            byteIndex[count] = (uint16_t)(ldata + k);
            bitMask[count] = (uint8_t)(1u << j);
            count++;
        }
    }
    int a = -1;
    int b = -1;
    for (int i = 0; i < count; i++) {
        if (delta[i] == syn) {
            a = i;
            break;
        }
    }
    if (a < 0) {
        for (int i = 0; i < count && a < 0; i++) {
            for (int j = i + 1; j < count; j++) {
                if ((delta[i] ^ delta[j]) == syn) {
                    a = i;
                    b = j;
                    break;
                }
            }
        }
    }
    if (a < 0) return false;
    data[byteIndex[a]] ^= bitMask[a];
    if (b >= 0) data[byteIndex[b]] ^= bitMask[b];
    if (!bleHeaderOk(data, len)) return false;
    if ((int)(data[1] & 0x3Fu) != payload) return false;
    return bleCrcWireToR(data + ldata) == bleCrc24(data, ldata);
}

}  // namespace

uint32_t profileRate(uint8_t profile) { return prof(profile).rate; }
uint8_t profileDemod(uint8_t profile) { return prof(profile).demod; }
bool profileHighRate(uint8_t profile) { return prof(profile).highRate; }
const char* profileLabel(uint8_t profile) { return prof(profile).label; }
const char* profileShort(uint8_t profile) { return prof(profile).shortName; }

int bleChannelForMhz(uint32_t mhz) {
    if (mhz == 2402u) return 37;
    if (mhz == 2426u) return 38;
    if (mhz == 2480u) return 39;
    if (mhz >= 2404u && mhz <= 2424u && (mhz & 1u) == 0u) return (int)((mhz - 2404u) / 2u);
    if (mhz >= 2428u && mhz <= 2478u && (mhz & 1u) == 0u) return 11 + (int)((mhz - 2428u) / 2u);
    return -1;
}

void Decoder::clampPeriod() {
    // Profile 2 samples at 4 MS/s and targets 1 Mbps signals, so one bit is
    // at least 4 samples. This rejects half-bit glitches in the estimator.
    const float minP = (g_profile == 2u) ? 4.0f : 2.0f;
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
    g_bleInvert = false;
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
    memset(g_hints, 0, sizeof g_hints);
    g_hintHead = 0;
    g_hintCount = 0;
    g_deviceEvents = 0;
    resetBleSampler();
}

void Decoder::resetBleSampler() {
    for (int i = 0; i < BLE_STREAMS; i++) {
        g_bleReg[i] = 0;
        g_bleActive[i] = false;
        g_bleStreamInv[i] = false;
        g_bleWhite[i] = 0;
        g_bleBuf[i][0] = 0;
        g_blePos[i] = 0;
        g_bleCur[i] = 0;
        g_bleFill[i] = 0;
        g_bleTotal[i] = 0;
    }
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

bool Decoder::deviceHint(int newestIndex, BleDeviceHint& out) const {
    if (newestIndex < 0 || newestIndex >= g_hintCount) return false;
    int idx = g_hintHead - 1 - newestIndex;
    while (idx < 0) idx += MAX_HINTS;
    out = g_hints[idx % MAX_HINTS];
    return true;
}

void Decoder::startCollect(uint8_t kind, bool invert) {
    g_collecting = true;
    g_collectingKind = kind;
    g_bleInvert = invert;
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

bool Decoder::storeBlePacket(const uint8_t* data, int len) {
    if (data == nullptr || len < 8 || len > MAX_PACKET_BYTES) return false;
    uint8_t buf[MAX_PACKET_BYTES];
    memcpy(buf, data, (size_t)len);
    if (!bleHeaderOk(buf, len)) return false;
    const int payload = (int)(buf[1] & 0x3Fu);
    const int total = 2 + payload + 3;
    // Only complete packets with a valid or correctable CRC are real BLE packets.
    if (len != total) return false;
    if (!bleCorrectCrc(buf, payload, len)) return false;
    // Adjacent symbol timing phases can both see the same packet. Store one.
    if (g_packetCount > 0) {
        int last = g_pktHead - 1;
        if (last < 0) last += MAX_PACKETS;
        const Packet& prev = g_packets[last];
        if (prev.kind == PKT_BLE && prev.len == len && memcmp(prev.data, buf, (size_t)len) == 0) {
            return true;
        }
    }
    Packet p;
    p.len = (uint8_t)len;
    p.kind = PKT_BLE;
    memcpy(p.data, buf, (size_t)len);
    fillBleInfo(p);
    g_packets[g_pktHead] = p;
    g_pktHead = (g_pktHead + 1) % MAX_PACKETS;
    if (g_packetCount < MAX_PACKETS) g_packetCount++;
    g_packetEvents++;
    return true;
}

void Decoder::storeBleHint(const uint8_t* data, int len) {
    if (data == nullptr || len < 8) return;
    const uint8_t h0 = data[0];
    const uint8_t h1 = data[1];
    const uint8_t type = h0 & 0x0Fu;
    if ((h0 & 0x30u) != 0u || (h1 & 0xC0u) != 0u) return;
    if (!(type == 0 || type == 1 || type == 2 || type == 4 || type == 6)) return;
    uint8_t addr[6];
    for (int i = 0; i < 6; i++) addr[i] = data[7 - i];
    bool any = false;
    bool allFf = true;
    for (int i = 0; i < 6; i++) {
        if (addr[i] != 0) any = true;
        if (addr[i] != 0xFF) allFf = false;
    }
    if (!any || allFf) return;
    if (g_hintCount > 0) {
        int last = g_hintHead - 1;
        if (last < 0) last += MAX_HINTS;
        if (memcmp(g_hints[last].addr, addr, 6) == 0) return;
    }
    BleDeviceHint h;
    h.pduType = type;
    memcpy(h.addr, addr, 6);
    g_hints[g_hintHead] = h;
    g_hintHead = (g_hintHead + 1) % MAX_HINTS;
    if (g_hintCount < MAX_HINTS) g_hintCount++;
    g_deviceEvents++;
}

void Decoder::finishBleStream(int idx, bool complete) {
    if (!g_bleActive[idx]) return;
    const int len = (int)g_blePos[idx];
    if (complete && len >= 5) {
        if (!storeBlePacket(g_bleBuf[idx], len)) storeBleHint(g_bleBuf[idx], len);
    } else {
        storeBleHint(g_bleBuf[idx], len);
    }
    g_bleActive[idx] = false;
    g_bleReg[idx] = 0;
    g_blePos[idx] = 0;
    g_bleCur[idx] = 0;
    g_bleFill[idx] = 0;
    g_bleTotal[idx] = 0;
}

void Decoder::processBleSample(uint8_t phase, bool rawBit, uint8_t channel) {
    if (phase >= BLE_STREAMS) return;
    const int idx = phase;
    if (!g_bleActive[idx]) {
        g_bleReg[idx] = (g_bleReg[idx] >> 1) | (rawBit ? 0x80000000u : 0u);
        const uint32_t r = g_bleReg[idx];
        if (r == BLE_ACCESS_ADDRESS || r == BLE_ACCESS_ADDRESS_INV) {
            g_bleActive[idx] = true;
            g_bleStreamInv[idx] = (r == BLE_ACCESS_ADDRESS_INV);
            // Whiten LFSR: position 0 = 1, positions 1..6 = channel index MSB..LSB.
            g_bleWhite[idx] = (uint8_t)((channel & 0x3Fu) | 0x40u);
            g_blePos[idx] = 0;
            g_bleCur[idx] = 0;
            g_bleFill[idx] = 0;
            g_bleTotal[idx] = 0;
        }
        return;
    }

    const uint8_t wb = (uint8_t)(g_bleWhite[idx] & 1u);
    g_bleWhite[idx] >>= 1;
    if (wb != 0) g_bleWhite[idx] ^= 0x44u;
    const bool bit = rawBit ^ g_bleStreamInv[idx] ^ (wb != 0);
    g_bleCur[idx] |= (uint8_t)((bit ? 1u : 0u) << g_bleFill[idx]);
    if (++g_bleFill[idx] == 8) {
        g_bleFill[idx] = 0;
        if (g_blePos[idx] < MAX_PACKET_BYTES) {
            g_bleBuf[idx][g_blePos[idx]++] = g_bleCur[idx];
        }
        g_bleCur[idx] = 0;
        if (g_blePos[idx] == 2) {
            const int payload = (int)(g_bleBuf[idx][1] & 0x3Fu);
            if (payload >= 6 && payload <= 37) {
                const int total = 2 + payload + 3;
                g_bleTotal[idx] = (uint8_t)(total > MAX_PACKET_BYTES ? MAX_PACKET_BYTES : total);
            } else {
                g_bleTotal[idx] = 0;
            }
        }
        if (g_blePos[idx] >= MAX_PACKET_BYTES ||
            (g_bleTotal[idx] != 0 && g_blePos[idx] >= g_bleTotal[idx])) {
            finishBleStream(idx, true);
        }
    }
}

void Decoder::finishCollect() {
    if (g_collecting) storePacket();
    g_collecting = false;
    g_bytePos = 0;
    g_curByte = 0;
    g_bitFill = 0;
    g_bleInvert = false;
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
            const bool bleBit = bit ^ g_bleInvert;
            g_curByte |= (uint8_t)((bleBit ? 1u : 0u) << g_bitFill);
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
        return;
    }

    // High-rate profiles use the parallel 1 MS/s samplers for BLE. The edge
    // clock only looks for generic 16-bit preamble frames; at high rate this
    // avoids classifying random edge noise as packets.
    if (prof(g_profile).highRate) {
        if (g_syncReg == SYNC_LOW_A || g_syncReg == SYNC_LOW_B) startCollect(PKT_GENERIC);
    } else {
        if (g_lsbReg == BLE_ACCESS_ADDRESS) {
            startCollect(PKT_BLE, false);
            return;
        }
        if (g_lsbReg == BLE_ACCESS_ADDRESS_INV) {
            startCollect(PKT_BLE, true);
            return;
        }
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
        const float minP = (g_profile == 2u) ? 4.0f : 2.0f;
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

void Decoder::feed(const int16_t* i, const int16_t* q, int n, uint32_t nowMs, int bleChannel) {
    if (i == nullptr || q == nullptr || n <= 0) return;

    // Each capture frame is a separate snapshot: reset burst and BLE phase
    // state, but keep the generic bit-period estimate so the clock locks faster.
    g_havePrev = false;
    g_haveSym = false;
    g_seenEdge = false;
    g_nextSample = 0.0f;
    g_sinceEdge = 0;
    g_ookInit = false;
    g_syncReg = 0;
    g_lsbReg = 0;
    resetBleSampler();
    g_lastFeedMs = nowMs;
    g_haveBurst = true;

    if (g_demod == DEMOD_FSK) {
        // Sign of the sample-to-sample phase change. Avoiding atan2 per
        // sample keeps the printer loop short enough to catch more packets.
        g_prevI = (float)i[0];
        g_prevQ = (float)q[0];
        g_havePrev = true;
        const int period = (int)(g_sampleRate / 1000000.0f + 0.5f);
        const bool bleSampler = prof(g_profile).highRate && bleChannel >= 0 && period >= 2 && period <= 4;
        float hist[4] = {0.0f, 0.0f, 0.0f, 0.0f};
        int hcount = 0;
        for (int k = 1; k < n; k++) {
            const float curI = (float)i[k];
            const float curQ = (float)q[k];
            const float cross = g_prevI * curQ - g_prevQ * curI;
            const bool bit = cross >= 0.0f;
            g_prevI = curI;
            g_prevQ = curQ;
            processSample(bit);
            if (bleSampler) {
                // Sum one full symbol period for each possible symbol
                // alignment at the profile sample rate.
                for (int h = 3; h > 0; h--) hist[h] = hist[h - 1];
                hist[0] = cross;
                if (hcount < period) hcount++;
                if (hcount >= period) {
                    float sum = 0.0f;
                    for (int h = 0; h < period; h++) sum += hist[h];
                    int phase = (k - period + 1) % period;
                    if (phase < 0) phase += period;
                    processBleSample((uint8_t)phase, sum >= 0.0f, (uint8_t)bleChannel);
                }
            }
        }
    } else {
        for (int k = 0; k < n; k++) {
            const float fi = (float)i[k];
            const float fq = (float)q[k];
            const float mag = sqrtf(fi * fi + fq * fq);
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

    // The snapshot ends here: keep generic bytes and complete/partial BLE
    // frames, then wait for the next capture frame.
    if (g_collecting) finishCollect();
    if (prof(g_profile).highRate) {
        for (int idx = 0; idx < BLE_STREAMS; idx++) {
            if (g_bleActive[idx]) finishBleStream(idx, false);
        }
    }
}

}  // namespace decoder
