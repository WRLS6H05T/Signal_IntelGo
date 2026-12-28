#include "blelink.h"

#include <Arduino.h>
#include <Preferences.h>
#include <BLEDescriptor.h>
#include <BLE2902.h>
#include <BLECharacteristic.h>
#include <BLEDevice.h>
#include <BLEServer.h>

#include "blephantom.h"
#include "blespam.h"
#include "console.h"
#include "radio.h"

namespace {

bool g_subscribed = false;
bool g_force = false;
bool g_enabled = true;
uint32_t g_lastSent = 0;
BLEServer* g_server = nullptr;
BLECharacteristic* g_char = nullptr;

void configureAdvertising() {
    if (!g_enabled) return;
    BLEAdvertising* adv = BLEDevice::getAdvertising();
    if (adv == nullptr) return;
    adv->stop();
    adv->reset();
    adv->addServiceUUID(blelink::SERVICE_UUID);
    adv->setScanResponse(true);
    adv->setMinPreferred(0x06);  // iOS-friendly connection interval
    adv->start();
}

/**
 * Pushes the transcript out in notifications.
 *
 * BLE gives a characteristic no message boundaries, so the text is cut into
 * chunks that fit the smallest MTU any phone will offer. The receiver joins
 * them back together and splits on newlines; `END` is what tells it the dump
 * is complete. Chunks are paced because Bluedroid will drop notifications sent
 * faster than the connection can carry them.
 */
class NotifyPrint : public Print {
   public:
    size_t write(uint8_t c) override {
        g_buf[g_len++] = c;
        if (g_len == sizeof g_buf) send();
        return 1;
    }

    size_t write(const uint8_t* data, size_t n) override {
        for (size_t i = 0; i < n; i++) write(data[i]);
        return n;
    }

    void flush() override { send(); }

   private:
    uint8_t g_buf[20];
    uint8_t g_len = 0;
    uint8_t g_since = 0;

    void send() {
        if (g_len == 0) return;
        if (g_char != nullptr && g_subscribed) {
            g_char->setValue(g_buf, g_len);
            g_char->notify();
            // ~8 chunks per pause: enough to keep a 20-byte link busy without
            // overflowing the controller's buffers mid-dump.
            if (++g_since >= 8) {
                g_since = 0;
                delay(6);
            }
        }
        g_len = 0;
    }
};

NotifyPrint g_out;

class ServerCb : public BLEServerCallbacks {
    void onConnect(BLEServer* server) override {
        (void)server;
        // One phone at a time: a second central would share the same stream.
        BLEDevice::getAdvertising()->stop();
    }

    void onDisconnect(BLEServer* server) override {
        (void)server;
        g_subscribed = false;
        // Advertising has to be restarted by hand, or the tool disappears from
        // the phone until it is power-cycled.
        if (g_enabled && !blephantom::isRunning() && !blespam::isRunning()) configureAdvertising();
    }
};

#if defined(CONFIG_BLUEDROID_ENABLED)
// Bluedroid builds use the CCCD callback. A CCCD write is delivered to the
// descriptor callback, and tells us the phone enabled notifications.
class CccdCb : public BLEDescriptorCallbacks {
    void onWrite(BLEDescriptor* descriptor) override {
        BLE2902* cccd = static_cast<BLE2902*>(descriptor);
        g_subscribed = cccd->getNotifications() || cccd->getIndications();
        if (g_subscribed) g_force = true;
    }
};

CccdCb g_cccdCb;
#else
class DataCb : public BLECharacteristicCallbacks {
    void onSubscribe(BLECharacteristic* characteristic, ble_gap_conn_desc* desc,
                     uint16_t subValue) override {
        (void)characteristic;
        (void)desc;
        // Bit 0 is notifications: the value a CCCD write leaves behind.
        g_subscribed = (subValue & 0x0001) != 0;
        if (g_subscribed) g_force = true;
    }
};

DataCb g_dataCb;
#endif

}  // namespace

namespace blelink {

void loadSetting() {
    Preferences prefs;
    if (prefs.begin("sigfield", true)) {
        g_enabled = prefs.getUChar("bleLink", 1) != 0;
        prefs.end();
    }
}

bool enabled() { return g_enabled; }

void setEnabled(bool on) {
    if (g_enabled == on) return;
    g_enabled = on;
    Preferences prefs;
    if (prefs.begin("sigfield", false)) {
        prefs.putUChar("bleLink", on ? 1 : 0);
        prefs.end();
    }
    if (on) {
        g_force = true;
        begin();
        return;
    }
    g_subscribed = false;
    g_force = false;
    if (!BLEDevice::getInitialized()) return;
    if (BLEAdvertising* adv = BLEDevice::getAdvertising()) adv->stop();
    if (g_server != nullptr && g_server->getConnectedCount() > 0) {
        g_server->disconnect(g_server->getConnId());
    }
}

void begin() {
    if (!g_enabled || !BLEDevice::getInitialized()) return;

    if (g_server == nullptr) {
        g_server = BLEDevice::createServer();
        if (g_server == nullptr) return;
        g_server->setCallbacks(new ServerCb());

        BLEService* service = g_server->createService(SERVICE_UUID);
        if (service == nullptr) return;
        g_char = service->createCharacteristic(DATA_UUID, BLECharacteristic::PROPERTY_NOTIFY);
        if (g_char == nullptr) return;
        BLE2902* cccd = new BLE2902();
#if defined(CONFIG_BLUEDROID_ENABLED)
        cccd->setCallbacks(&g_cccdCb);
#else
        g_char->setCallbacks(&g_dataCb);
#endif
        g_char->addDescriptor(cccd);
        service->start();
        g_lastSent = 0;
    }

    // Advertise our service unless BLE spam or the HID phantom is using the
    // advertiser. Those features call begin() again when they stop.
    if (!blephantom::isRunning() && !blespam::isRunning()) configureAdvertising();
}

void onBleDeinit() {
    // BLEDevice::deinit deletes the server and characteristic; never reuse
    // the old pointers after the stack comes back.
    g_subscribed = false;
    g_force = false;
    g_server = nullptr;
    g_char = nullptr;
    g_lastSent = 0;
}

void tick() {
    if (!g_enabled || !BLEDevice::getInitialized()) return;

    if (!g_subscribed) return;

    const uint32_t serial = radio::sweepSerial();
    if (!g_force && serial == g_lastSent) return;
    g_force = false;
    g_lastSent = serial;
    console::dumpTo(g_out);
    g_out.flush();
}

bool subscribed() { return g_subscribed; }

}  // namespace blelink
