// BLE PHANTOM - BLE HID keyboard that runs DuckyScript after a host pairs.
//
// BadBLE concept, HID keyboard behavior, VID/PID (0x303A:0x4001), script folder
// and DuckyScript handling are adapted from Ghost ESP:
//   https://github.com/GhostESP-Revival/GhostESP
//   main/managers/badble_manager.c
//   include/managers/badble_manager.h
// Credit to Ghost ESP.
//
// This build uses the Arduino BLE HID device layer (NimBLE on ESP32-S3).
// Scripts come from /blephantom.txt, /badble.txt or the first .txt file in
// /badble on microSD. Without a card, a small built-in demo script runs.

#include "blephantom.h"
#include "blelink.h"

#include <Arduino.h>
#include <BLEDevice.h>
#include <BLEHIDDevice.h>
#include <BLESecurity.h>
#include <BLEServer.h>
#include <SD.h>
#include <ctype.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "blespam.h"
#include "board.h"
#include "radio.h"
#include "storage.h"

namespace {

bool g_bleDeinit = false;

constexpr const char* kDeviceName = "BLE PHANTOM";
constexpr const char* kManufacturer = "Ghost ESP";
constexpr uint16_t kVendorId = 0x303A;
constexpr uint16_t kProductId = 0x4001;
constexpr int kScriptMax = 2048;

// Standard boot keyboard report map: modifiers, reserved byte, then 6 keys.
const uint8_t kReportMap[] = {
    0x05, 0x01,  // Usage Page (Generic Desktop)
    0x09, 0x06,  // Usage (Keyboard)
    0xA1, 0x01,  // Collection (Application)
    0x85, 0x01,  //   Report ID (1)
    0x05, 0x07,  //   Usage Page (Key Codes)
    0x19, 0xE0,  //   Usage Minimum (224)
    0x29, 0xE7,  //   Usage Maximum (231)
    0x15, 0x00,  //   Logical Minimum (0)
    0x25, 0x01,  //   Logical Maximum (1)
    0x75, 0x01,  //   Report Size (1)
    0x95, 0x08,  //   Report Count (8)
    0x81, 0x02,  //   Input (Data, Variable, Absolute) - modifiers
    0x95, 0x01,  //   Report Count (1)
    0x75, 0x08,  //   Report Size (8)
    0x81, 0x01,  //   Input (Constant) - reserved
    0x95, 0x05,  //   Report Count (5)
    0x75, 0x01,  //   Report Size (1)
    0x05, 0x08,  //   Usage Page (LEDs)
    0x19, 0x01,  //   Usage Minimum (1)
    0x29, 0x05,  //   Usage Maximum (5)
    0x91, 0x02,  //   Output (Data, Variable, Absolute) - LEDs
    0x95, 0x01,  //   Report Count (1)
    0x75, 0x03,  //   Report Size (3)
    0x91, 0x01,  //   Output (Constant) - LED padding
    0x95, 0x06,  //   Report Count (6)
    0x75, 0x08,  //   Report Size (8)
    0x15, 0x00,  //   Logical Minimum (0)
    0x25, 0x65,  //   Logical Maximum (101)
    0x05, 0x07,  //   Usage Page (Key Codes)
    0x19, 0x00,  //   Usage Minimum (0)
    0x29, 0x65,  //   Usage Maximum (101)
    0x81, 0x00,  //   Input (Data, Array) - 6 key slots
    0xC0         // End Collection
};

const char kBuiltinScript[] =
    "REM BLE PHANTOM built-in DuckyScript (Ghost ESP BadBLE style)\n"
    "DEFAULTDELAY 30\n"
    "DELAY 500\n"
    "GUI r\n"
    "DELAY 900\n"
    "STRING notepad\n"
    "ENTER\n"
    "DELAY 1000\n"
    "STRING BLE PHANTOM ready\n"
    "ENTER\n";

enum State : uint8_t { OFF = 0, ADVERTISING, CONNECTED, RUNNING, DONE };

BLEServer* g_server = nullptr;
BLEHIDDevice* g_hid = nullptr;
BLECharacteristic* g_input = nullptr;
BLESecurity* g_security = nullptr;
volatile bool g_active = false;
volatile bool g_connected = false;
volatile bool g_subscribed = false;
volatile uint32_t g_connectedAt = 0;
volatile uint32_t g_subscribedAt = 0;
volatile bool g_pairingDone = false;
uint32_t g_notifySent = 0;
uint32_t g_notifyErr = 0;

State g_state = OFF;
uint32_t g_readyAt = 0;
uint32_t g_keysSent = 0;

char g_script[kScriptMax + 1];
char g_scriptName[40] = "built-in";
size_t g_scriptLen = 0;
size_t g_pos = 0;
char g_typeBuf[256];
size_t g_typeLen = 0;
size_t g_typePos = 0;
uint32_t g_waitUntil = 0;
uint32_t g_defaultDelay = 20;
bool g_pendingRelease = false;

class ServerCb : public BLEServerCallbacks {
    void onConnect(BLEServer* server) override {
        (void)server;
        g_connected = true;
        g_subscribed = false;
        g_connectedAt = millis();
        g_state = CONNECTED;
        g_readyAt = millis() + 900;
        Serial.println("[BLEPH] host connected");
    }

    void onDisconnect(BLEServer* server) override {
        Serial.println("[BLEPH] host disconnected");
        g_connected = false;
        g_subscribed = false;
        g_pairingDone = false;
        g_pendingRelease = false;
        g_typeLen = 0;
        g_typePos = 0;
        g_pos = 0;
        if (g_active) {
            g_state = ADVERTISING;
            // Keep the keyboard discoverable for the next host.
            server->startAdvertising();
        } else {
            g_state = OFF;
        }
    }
};

ServerCb g_serverCb;

#if defined(CONFIG_NIMBLE_ENABLED)
class InputCb : public BLECharacteristicCallbacks {
    void onSubscribe(BLECharacteristic* characteristic, ble_gap_conn_desc* desc,
                     uint16_t subValue) override {
        (void)characteristic;
        g_subscribed = (subValue & 0x0001) != 0;
        if (g_subscribed) g_subscribedAt = millis();
        Serial.printf("[BLEPH] notify subscribe=%d handle=%u\n", g_subscribed ? 1 : 0,
                      desc != nullptr ? desc->conn_handle : 0xFFFF);
    }
    void onStatus(BLECharacteristic* characteristic, Status s, uint32_t code) override {
        (void)characteristic;
        if (s == BLECharacteristicCallbacks::SUCCESS_NOTIFY) {
            g_notifySent++;
        } else {
            g_notifyErr++;
            if (g_notifyErr <= 3) {
                Serial.printf("[BLEPH] notify failed status=%d code=%lu\n", (int)s,
                              (unsigned long)code);
            }
        }
    }
};
InputCb g_inputCb;
#endif

#if defined(CONFIG_NIMBLE_ENABLED)
class OutputCb : public BLECharacteristicCallbacks {
    void onWrite(BLECharacteristic* characteristic, ble_gap_conn_desc* desc) override {
        (void)desc;
        Serial.printf("[BLEPH] output report write len=%u\n",
                      characteristic != nullptr ? (unsigned)characteristic->getValue().length() : 0u);
    }
};
OutputCb g_outputCb;
#endif

class SecurityCb : public BLESecurityCallbacks {
    bool onSecurityRequest() override {
        Serial.println("[BLEPH] sec request");
        return true;
    }
    bool onConfirmPIN(uint32_t pin) override {
        (void)pin;
        Serial.println("[BLEPH] confirm pin");
        return true;
    }
    uint32_t onPassKeyRequest() override {
        Serial.println("[BLEPH] passkey request");
        return 0;
    }
    void onPassKeyNotify(uint32_t pass_key) override { (void)pass_key; }
#if defined(CONFIG_NIMBLE_ENABLED)
    void onAuthenticationComplete(ble_gap_conn_desc* desc) override {
        g_pairingDone = desc != nullptr;
        Serial.println("[BLEPH] auth complete ok");
    }
    void onAuthenticationComplete(ble_gap_conn_desc* desc, int status) override {
        g_pairingDone = desc != nullptr && status == 0;
        Serial.printf("[BLEPH] auth complete status=%d\n", status);
    }
#endif
};

SecurityCb g_securityCb;

bool eqNoCase(const char* a, const char* b) {
    if (a == nullptr || b == nullptr) return false;
    while (*a != '\0' && *b != '\0') {
        if (tolower((unsigned char)*a) != tolower((unsigned char)*b)) return false;
        a++;
        b++;
    }
    return *a == '\0' && *b == '\0';
}

bool startsNoCase(const char* s, const char* prefix) {
    while (*prefix != '\0') {
        if (*s == '\0' || tolower((unsigned char)*s) != tolower((unsigned char)*prefix)) {
            return false;
        }
        s++;
        prefix++;
    }
    return true;
}

bool endsNoCase(const char* s, const char* suffix) {
    const size_t ns = strlen(s);
    const size_t nx = strlen(suffix);
    if (ns < nx) return false;
    return eqNoCase(s + ns - nx, suffix);
}

void copyLabel(const char* src) {
    if (src == nullptr || src[0] == '\0') src = "built-in";
    strncpy(g_scriptName, src, sizeof g_scriptName - 1);
    g_scriptName[sizeof g_scriptName - 1] = '\0';
}

const char* baseName(const char* path) {
    if (path == nullptr) return "built-in";
    const char* slash = strrchr(path, '/');
    return slash != nullptr ? slash + 1 : path;
}

void stripBom(char* buf, size_t& len) {
    if (len >= 3 && (uint8_t)buf[0] == 0xEF && (uint8_t)buf[1] == 0xBB &&
        (uint8_t)buf[2] == 0xBF) {
        memmove(buf, buf + 3, len - 3);
        len -= 3;
        buf[len] = '\0';
    }
}

bool readFileScript(const char* path) {
    File f = SD.open(path, FILE_READ);
    if (!f) return false;
    if (f.isDirectory()) {
        f.close();
        return false;
    }
    const size_t n = f.read((uint8_t*)g_script, kScriptMax);
    f.close();
    if (n == 0) return false;
    g_script[n] = '\0';
    g_scriptLen = n;
    stripBom(g_script, g_scriptLen);
    if (g_scriptLen == 0) return false;
    copyLabel(baseName(path));
    return true;
}

bool loadScript() {
    g_scriptLen = 0;
    g_script[0] = '\0';
    copyLabel("built-in");
    bool loaded = false;
    if (storage::sdReady() && storage::beginUse()) {
        if (readFileScript("/blephantom.txt")) {
            loaded = true;
        } else if (!loaded && readFileScript("/badble.txt")) {
            loaded = true;
        }
        if (!loaded) {
            File dir = SD.open("/badble");
            if (dir && dir.isDirectory()) {
                File entry = dir.openNextFile();
                while (entry) {
                    if (!entry.isDirectory()) {
                        String name = entry.name();
                        if (endsNoCase(name.c_str(), ".txt")) {
                            const size_t n = entry.read((uint8_t*)g_script, kScriptMax);
                            entry.close();
                            dir.close();
                            if (n > 0) {
                                g_script[n] = '\0';
                                g_scriptLen = n;
                                stripBom(g_script, g_scriptLen);
                                if (g_scriptLen > 0) {
                                    copyLabel(baseName(name.c_str()));
                                    loaded = true;
                                }
                            }
                            break;
                        }
                    }
                    entry.close();
                    entry = dir.openNextFile();
                }
                if (dir) dir.close();
            }
        }
        storage::endUse();
    }
    if (loaded) return true;
    g_scriptLen = 0;
    g_script[0] = '\0';
    copyLabel("built-in");
    strncpy(g_script, kBuiltinScript, kScriptMax);
    g_script[kScriptMax] = '\0';
    g_scriptLen = strlen(g_script);
    copyLabel("built-in");
    return true;
}

bool asciiToHid(char c, uint8_t& key, uint8_t& mod) {
    mod = 0;
    if (c >= 'a' && c <= 'z') {
        key = (uint8_t)(0x04 + (c - 'a'));
        return true;
    }
    if (c >= 'A' && c <= 'Z') {
        key = (uint8_t)(0x04 + (c - 'A'));
        mod = 0x02;  // left shift
        return true;
    }
    if (c >= '1' && c <= '9') {
        key = (uint8_t)(0x1E + (c - '1'));
        return true;
    }
    if (c == '0') {
        key = 0x27;
        return true;
    }
    switch (c) {
        case '\n': case '\r': key = 0x28; return true;  // Enter
        case '\t': key = 0x2B; return true;             // Tab
        case ' ': key = 0x2C; return true;              // Space
        case '-': key = 0x2D; return true;
        case '_': key = 0x2D; mod = 0x02; return true;
        case '=': key = 0x2E; return true;
        case '+': key = 0x2E; mod = 0x02; return true;
        case '[': key = 0x2F; return true;
        case '{': key = 0x2F; mod = 0x02; return true;
        case ']': key = 0x30; return true;
        case '}': key = 0x30; mod = 0x02; return true;
        case '\\': key = 0x31; return true;
        case '|': key = 0x31; mod = 0x02; return true;
        case ';': key = 0x33; return true;
        case ':': key = 0x33; mod = 0x02; return true;
        case '\'': key = 0x34; return true;
        case '"': key = 0x34; mod = 0x02; return true;
        case '`': key = 0x35; return true;
        case '~': key = 0x35; mod = 0x02; return true;
        case ',': key = 0x36; return true;
        case '<': key = 0x36; mod = 0x02; return true;
        case '.': key = 0x37; return true;
        case '>': key = 0x37; mod = 0x02; return true;
        case '/': key = 0x38; return true;
        case '?': key = 0x38; mod = 0x02; return true;
        case '!': key = 0x1E; mod = 0x02; return true;
        case '@': key = 0x1F; mod = 0x02; return true;
        case '#': key = 0x20; mod = 0x02; return true;
        case '$': key = 0x21; mod = 0x02; return true;
        case '%': key = 0x22; mod = 0x02; return true;
        case '^': key = 0x23; mod = 0x02; return true;
        case '&': key = 0x24; mod = 0x02; return true;
        case '*': key = 0x25; mod = 0x02; return true;
        case '(': key = 0x26; mod = 0x02; return true;
        case ')': key = 0x27; mod = 0x02; return true;
        default: break;
    }
    key = 0;
    return false;
}

uint8_t modifierToken(const char* t) {
    if (eqNoCase(t, "CTRL") || eqNoCase(t, "CONTROL")) return 0x01;
    if (eqNoCase(t, "SHIFT")) return 0x02;
    if (eqNoCase(t, "ALT") || eqNoCase(t, "OPTION")) return 0x04;
    if (eqNoCase(t, "GUI") || eqNoCase(t, "WINDOWS") || eqNoCase(t, "WIN") ||
        eqNoCase(t, "COMMAND") || eqNoCase(t, "CMD") || eqNoCase(t, "META")) {
        return 0x08;
    }
    return 0;
}

uint8_t namedKey(const char* t) {
    if (eqNoCase(t, "ENTER") || eqNoCase(t, "RETURN")) return 0x28;
    if (eqNoCase(t, "ESC") || eqNoCase(t, "ESCAPE")) return 0x29;
    if (eqNoCase(t, "BACKSPACE") || eqNoCase(t, "BKSP")) return 0x2A;
    if (eqNoCase(t, "TAB")) return 0x2B;
    if (eqNoCase(t, "SPACE")) return 0x2C;
    if (eqNoCase(t, "CAPSLOCK") || eqNoCase(t, "CAPS")) return 0x39;
    if (eqNoCase(t, "F1")) return 0x3A;
    if (eqNoCase(t, "F2")) return 0x3B;
    if (eqNoCase(t, "F3")) return 0x3C;
    if (eqNoCase(t, "F4")) return 0x3D;
    if (eqNoCase(t, "F5")) return 0x3E;
    if (eqNoCase(t, "F6")) return 0x3F;
    if (eqNoCase(t, "F7")) return 0x40;
    if (eqNoCase(t, "F8")) return 0x41;
    if (eqNoCase(t, "F9")) return 0x42;
    if (eqNoCase(t, "F10")) return 0x43;
    if (eqNoCase(t, "F11")) return 0x44;
    if (eqNoCase(t, "F12")) return 0x45;
    if (eqNoCase(t, "PRINTSCREEN") || eqNoCase(t, "PRTSC")) return 0x46;
    if (eqNoCase(t, "SCROLLLOCK")) return 0x47;
    if (eqNoCase(t, "PAUSE")) return 0x48;
    if (eqNoCase(t, "INSERT") || eqNoCase(t, "INS")) return 0x49;
    if (eqNoCase(t, "HOME")) return 0x4A;
    if (eqNoCase(t, "PAGEUP") || eqNoCase(t, "PGUP")) return 0x4B;
    if (eqNoCase(t, "DELETE") || eqNoCase(t, "DEL")) return 0x4C;
    if (eqNoCase(t, "END")) return 0x4D;
    if (eqNoCase(t, "PAGEDOWN") || eqNoCase(t, "PGDN")) return 0x4E;
    if (eqNoCase(t, "RIGHT") || eqNoCase(t, "RIGHTARROW")) return 0x4F;
    if (eqNoCase(t, "LEFT") || eqNoCase(t, "LEFTARROW")) return 0x50;
    if (eqNoCase(t, "DOWN") || eqNoCase(t, "DOWNARROW")) return 0x51;
    if (eqNoCase(t, "UP") || eqNoCase(t, "UPARROW")) return 0x52;
    if (eqNoCase(t, "NUMLOCK")) return 0x53;
    if (eqNoCase(t, "MENU") || eqNoCase(t, "APP") || eqNoCase(t, "APPLICATION")) return 0x65;
    return 0;
}

uint8_t parseKeyToken(const char* t, uint8_t& mods) {
    if (t == nullptr || t[0] == '\0') return 0;
    if (strlen(t) == 1) {
        uint8_t key = 0;
        uint8_t shift = 0;
        if (asciiToHid(t[0], key, shift)) {
            mods |= shift;
            return key;
        }
        return 0;
    }
    return namedKey(t);
}

void sendReport(uint8_t mod, uint8_t key) {
    if (g_input == nullptr || !g_connected) return;
    // HID over GATT sends the report value without the Report ID byte;
    // the host takes the Report ID from the Report Reference descriptor.
    uint8_t report[8] = {mod, 0, key, 0, 0, 0, 0, 0};
    g_input->setValue(report, sizeof report);
    g_input->notify(true);
}

void pressKey(uint8_t mod, uint8_t key) {
    if (key == 0) return;
    sendReport(mod, key);
    g_keysSent++;
    g_pendingRelease = true;
    g_waitUntil = millis() + 12;
}

bool handleCommandLine(const char* rawLine) {
    char line[256];
    const size_t rawLen = strlen(rawLine);
    if (rawLen >= sizeof line) return true;
    memcpy(line, rawLine, rawLen + 1);
    size_t n = strlen(line);
    while (n > 0 && (line[n - 1] == '\r' || line[n - 1] == '\n')) line[--n] = '\0';
    char* s = line;
    while (*s == ' ' || *s == '\t') s++;
    if (*s == '\0') return true;
    if (startsNoCase(s, "REM") && (s[3] == '\0' || s[3] == ' ' || s[3] == '\t')) {
        return true;
    }
    if (startsNoCase(s, "DELAY") && (s[5] == '\0' || s[5] == ' ' || s[5] == '\t')) {
        long ms = s[5] == '\0' ? 0 : atol(s + 6);
        if (ms < 0) ms = 0;
        if (ms > 30000) ms = 30000;
        g_waitUntil = millis() + (uint32_t)ms;
        return true;
    }
    if (startsNoCase(s, "DEFAULTDELAY") || startsNoCase(s, "DEFAULT_DELAY")) {
        const char* p = s;
        while (*p != '\0' && *p != ' ' && *p != '\t') p++;
        long ms = *p == '\0' ? 20 : atol(p + 1);
        if (ms < 0) ms = 0;
        if (ms > 2000) ms = 2000;
        g_defaultDelay = (uint32_t)ms;
        return true;
    }
    if (startsNoCase(s, "STRING") && (s[6] == '\0' || s[6] == ' ' || s[6] == '\t')) {
        const char* text = s + 6;
        if (*text == ' ' || *text == '\t') text++;
        size_t len = strlen(text);
        if (len >= sizeof g_typeBuf) len = sizeof g_typeBuf - 1;
        memcpy(g_typeBuf, text, len);
        g_typeBuf[len] = '\0';
        g_typeLen = len;
        g_typePos = 0;
        return true;
    }
    uint8_t mods = 0;
    uint8_t key = 0;
    char* save = nullptr;
    for (char* tok = strtok_r(s, " \t", &save); tok != nullptr;
         tok = strtok_r(nullptr, " \t", &save)) {
        const uint8_t m = modifierToken(tok);
        if (m != 0) {
            mods |= m;
        } else {
            uint8_t localMods = mods;
            const uint8_t k = parseKeyToken(tok, localMods);
            if (k != 0) {
                key = k;
                mods = localMods;
            }
        }
    }
    if (key != 0) {
        pressKey(mods, key);
    }
    return true;
}

void resetScriptPosition() {
    g_notifySent = 0;
    g_notifyErr = 0;
    g_pos = 0;
    g_typeLen = 0;
    g_typePos = 0;
    g_pendingRelease = false;
    g_waitUntil = 0;
    g_keysSent = 0;
}

bool setupHidDevice() {
    if (g_hid != nullptr) return true;
    if (!BLEDevice::getInitialized()) {
        if (!BLEDevice::init(kDeviceName)) return false;
    }
    g_server = BLEDevice::createServer();
    if (g_server == nullptr) return false;
    g_server->setCallbacks(&g_serverCb);

    g_security = new BLESecurity();
    BLESecurity::setCapability(ESP_IO_CAP_NONE);
    BLESecurity::setAuthenticationMode(true, false, true);
    // Let the host start pairing when it needs an encrypted link.
    BLESecurity::setForceAuthentication(false);
    BLEDevice::setSecurityCallbacks(&g_securityCb);

    g_hid = new BLEHIDDevice(g_server);
    if (g_hid == nullptr) return false;
    // The setter needs the characteristic that manufacturer() creates.
    g_hid->manufacturer();
    g_hid->manufacturer(kManufacturer);
    g_hid->pnp(0x02, kVendorId, kProductId, 0x0110);
    g_hid->hidInfo(0x00, 0x01);
    g_hid->reportMap((uint8_t*)kReportMap, sizeof kReportMap);
    g_input = g_hid->inputReport(1);
    // The report map also declares an LED output report; create it so the
    // HID service matches the descriptor.
    BLECharacteristic* output = g_hid->outputReport(1);
    if (output != nullptr) {
#if defined(CONFIG_NIMBLE_ENABLED)
        output->setCallbacks(&g_outputCb);
#endif
    }
#if defined(CONFIG_NIMBLE_ENABLED)
    if (g_input != nullptr) g_input->setCallbacks(&g_inputCb);
#endif
    g_hid->setBatteryLevel(100);
    g_hid->startServices();
    return g_input != nullptr;
}

void startAdv() {
#if defined(CONFIG_NIMBLE_ENABLED)
    // Match Ghost ESP BadBLE's advertised HID name.
    if (g_server != nullptr) ble_svc_gap_device_name_set(kDeviceName);
#else
    if (g_server != nullptr) esp_ble_gap_set_device_name(kDeviceName);
#endif
    BLEAdvertising* adv = BLEDevice::getAdvertising();
    if (adv == nullptr) return;
    adv->stop();
    adv->reset();
#if defined(CONFIG_NIMBLE_ENABLED)
    adv->setName(kDeviceName);
    adv->setAppearance(0x03C1);  // HID keyboard
#else
    BLEAdvertisementData advData;
    advData.setName(kDeviceName);
    advData.setAppearance(0x03C1);  // HID keyboard
    adv->setAdvertisementData(advData);
    adv->setAdvertisementType(0);  // connectable undirected
#endif
    if (g_hid != nullptr && g_hid->hidService() != nullptr) {
        adv->addServiceUUID(g_hid->hidService()->getUUID());
    }
    adv->setScanResponse(true);
    adv->setMinPreferred(0x06);
    adv->setMaxPreferred(0x12);
    adv->start();
}

}  // namespace

namespace blephantom {

bool start() {
    if (g_active) return true;
    // BadBLE owns the BLE radio while it runs.
    if (blespam::isRunning()) blespam::stop();
    radio::abortScan();
    // Read the SD script before the HID server starts: mounting the card can
    // pause the radio when heap is low, which would tear down a live server.
    loadScript();
    if (!setupHidDevice()) {
        return false;
    }
    resetScriptPosition();
    g_active = true;
    g_connected = false;
    g_subscribed = false;
    g_pairingDone = false;
    g_state = ADVERTISING;
    startAdv();
    g_state = ADVERTISING;
    return true;
}

void stop() {
    g_active = false;
    g_connected = false;
    g_subscribed = false;
    g_pairingDone = false;
    g_pendingRelease = false;
    g_state = OFF;
    resetScriptPosition();
    if (g_server != nullptr) {
        BLEAdvertising* adv = BLEDevice::getAdvertising();
        if (adv != nullptr) adv->stop();
        auto peers = g_server->getPeerDevices(false);
        for (auto& kv : peers) {
            g_server->disconnect(kv.first);
        }
    }
#if defined(CONFIG_NIMBLE_ENABLED)
    if (g_server != nullptr) ble_svc_gap_device_name_set(BLE_DEVICE_NAME);
#else
    if (g_server != nullptr) esp_ble_gap_set_device_name(BLE_DEVICE_NAME);
#endif
    // Give the advertiser back to the wireless console link (not during a
    // BLE stack deinit, when no server may be created).
    if (!g_bleDeinit) blelink::begin();
}

bool isRunning() { return g_active; }
bool isConnected() { return g_active && g_connected; }
bool scriptRunning() { return g_active && g_state == RUNNING; }

bool runScript() {
    if (!g_active || !g_connected || g_state == RUNNING) return false;
    resetScriptPosition();
    g_readyAt = millis() + 40;
    g_state = RUNNING;
    return true;
}

const char* stateLabel() {
    switch (g_state) {
        case ADVERTISING: return "ADV";
        case CONNECTED: return "CONNECTED";
        case RUNNING: return "RUNNING";
        case DONE: return "DONE";
        default: return "OFF";
    }
}

const char* scriptLabel() { return g_scriptName; }
uint32_t keysSent() { return g_keysSent; }

void poll() {
    if (!g_active) return;
    const uint32_t now = millis();

    if (g_state == ADVERTISING && g_connected) {
        g_state = CONNECTED;
        g_readyAt = now + 900;
    }

    if (g_state == CONNECTED) {
        if (!g_connected) {
            g_state = ADVERTISING;
            return;
        }
#if defined(CONFIG_BLUEDROID_ENABLED)
        // Bluedroid has no onSubscribe callback here. Start the script after
        // the pairing delay; RUN in the UI can start it again.
        if (now >= g_readyAt) {
            resetScriptPosition();
            g_waitUntil = now;
            g_state = RUNNING;
            Serial.println("[BLEPH] script start (connected)");
        }
#else
        if (g_subscribed && now >= g_subscribedAt + 300) {
            resetScriptPosition();
            g_waitUntil = now;
            g_state = RUNNING;
            Serial.println("[BLEPH] script start (subscribed)");
        }
#endif
        return;
    }

    if (g_state == RUNNING) {
        if (!g_connected) {
            g_state = ADVERTISING;
            resetScriptPosition();
            return;
        }
        if (g_pendingRelease) {
            if ((int32_t)(now - g_waitUntil) >= 0) {
                sendReport(0, 0);
                g_pendingRelease = false;
                g_waitUntil = now + g_defaultDelay;
            }
            return;
        }
        if ((int32_t)(now - g_waitUntil) < 0) return;

        if (g_typePos < g_typeLen) {
            uint8_t key = 0;
            uint8_t mod = 0;
            const char c = g_typeBuf[g_typePos++];
            if (!asciiToHid(c, key, mod)) return;
            pressKey(mod, key);
            return;
        }

        if (g_pos >= g_scriptLen) {
            sendReport(0, 0);
            g_state = DONE;
            Serial.printf("[BLEPH] script done, keys=%lu notify=%lu err=%lu peers=%u connected=%u\n",
                          (unsigned long)g_keysSent, (unsigned long)g_notifySent,
                          (unsigned long)g_notifyErr,
                          g_server != nullptr ? (unsigned)g_server->getPeerDevices(false).size() : 0u,
                          g_server != nullptr ? (unsigned)g_server->getConnectedCount() : 0u);
            return;
        }

        // Take one script line.
        char line[256];
        size_t start = g_pos;
        while (g_pos < g_scriptLen && g_script[g_pos] != '\n') g_pos++;
        size_t end = g_pos;
        if (g_pos < g_scriptLen) g_pos++;
        while (end > start && (g_script[end - 1] == '\r' || g_script[end - 1] == '\n')) end--;
        size_t len = end - start;
        if (len >= sizeof line) len = sizeof line - 1;
        memcpy(line, g_script + start, len);
        line[len] = '\0';
        handleCommandLine(line);
        return;
    }
}

void onBleDeinit() {
    g_bleDeinit = true;
    if (g_active) stop();
    g_bleDeinit = false;
    if (g_hid != nullptr) {
        delete g_hid;
        g_hid = nullptr;
    }
    g_input = nullptr;
    g_server = nullptr;
    g_security = nullptr;
    g_state = OFF;
    g_active = false;
    g_connected = false;
    g_subscribed = false;
    g_pairingDone = false;
}

}  // namespace blephantom
