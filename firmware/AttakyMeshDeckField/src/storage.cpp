// Expand: LoRa / GPS 1.0 (Lora Junior) has no microSD slot. The storage API
// stays in place so the CSV export, honeypot portal page and BLE Phantom
// script loader report the missing card instead of failing.

#include "storage.h"

#include <stddef.h>
#include <string.h>

namespace {

void setMsg(char* msg, size_t cap, const char* text) {
    if (msg == nullptr || cap == 0) return;
    strncpy(msg, text, cap - 1);
    msg[cap - 1] = '\0';
}

}  // namespace

namespace storage {

void begin() {}

bool sdReady() { return false; }

const char* sdLabel() { return "not fitted"; }

bool beginUse() { return false; }

void endUse() {}

bool saveApsCsv(char* msg, size_t cap) {
    setMsg(msg, cap, "no SD card");
    return false;
}

bool saveClientsCsv(char* msg, size_t cap) {
    setMsg(msg, cap, "no SD card");
    return false;
}

bool saveBleCsv(char* msg, size_t cap) {
    setMsg(msg, cap, "no SD card");
    return false;
}

bool saveAllCsv(char* msg, size_t cap) {
    setMsg(msg, cap, "no SD card");
    return false;
}

bool readPortalPage(char* out, size_t cap) {
    if (out != nullptr && cap > 0) out[0] = '\0';
    return false;
}

void powerOff() {}

}  // namespace storage
