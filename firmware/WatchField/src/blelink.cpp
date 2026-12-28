#include "blelink.h"

#include <Arduino.h>
#include <Preferences.h>
#include <stdio.h>
#include <BLECharacteristic.h>
#include <BLEDevice.h>
#include <BLEServer.h>

#include "blephantom.h"
#include "blespam.h"

namespace {

bool g_enabled = true;
volatile bool g_connected = false;
volatile int g_hudWifi = 0;
volatile int g_hudBle = 0;
volatile int g_hudCell = 0;
volatile uint32_t g_hudAt = 0;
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

class ServerCb : public BLEServerCallbacks {
    void onConnect(BLEServer* server) override {
        (void)server;
        g_connected = true;
        Serial.println("[HUD] phone connected");
        BLEDevice::getAdvertising()->stop();
    }

    void onDisconnect(BLEServer* server) override {
        (void)server;
        g_connected = false;
        Serial.println("[HUD] phone disconnected");
        // Advertising has to be restarted by hand, or the Watch disappears
        // from the phone until it is power-cycled.
        if (g_enabled && !blephantom::isRunning() && !blespam::isRunning()) configureAdvertising();
    }
};

#if defined(CONFIG_NIMBLE_ENABLED)
int hudGapEvent(struct ble_gap_event* event, void* arg) {
    (void)arg;
    if (event != nullptr && event->type == BLE_GAP_EVENT_DISCONNECT) {
        Serial.printf("[HUD] disconnect reason=%d\r\n", (int)event->disconnect.reason);
    }
    return 0;
}
#endif

// The phone writes three comma-separated counters, for example `24,7,3`.
// The Watch keeps the last values so the HUD can show them after a screen
// redraw while the link is still open.
class HudCb : public BLECharacteristicCallbacks {
    void handle(BLECharacteristic* characteristic) {
        if (characteristic == nullptr) return;
        String value = characteristic->getValue();
        int w = 0, b = 0, c = 0;
        if (sscanf(value.c_str(), "%d,%d,%d", &w, &b, &c) != 3) return;
        if (w < 0) w = 0;
        if (b < 0) b = 0;
        if (c < 0) c = 0;
        if (w > 99999) w = 99999;
        if (b > 99999) b = 99999;
        if (c > 99999) c = 99999;
        g_hudWifi = w;
        g_hudBle = b;
        g_hudCell = c;
        g_hudAt = millis();
        Serial.printf("[HUD] wifi=%d ble=%d cell=%d\r\n", w, b, c);
    }

#if defined(CONFIG_NIMBLE_ENABLED)
    void onWrite(BLECharacteristic* characteristic, ble_gap_conn_desc* desc) override {
        (void)desc;
        handle(characteristic);
    }
#elif defined(CONFIG_BLUEDROID_ENABLED)
    void onWrite(BLECharacteristic* characteristic, esp_ble_gatts_cb_param_t* param) override {
        (void)param;
        handle(characteristic);
    }
#else
    void onWrite(BLECharacteristic* characteristic) override { handle(characteristic); }
#endif
};

HudCb g_hudCb;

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
        begin();
        return;
    }
    g_connected = false;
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
        g_char = service->createCharacteristic(
            DATA_UUID, BLECharacteristic::PROPERTY_WRITE | BLECharacteristic::PROPERTY_WRITE_NR);
        if (g_char == nullptr) return;
        g_char->setCallbacks(&g_hudCb);
        const bool started = service->start();
        Serial.printf("[HUD] service start=%d\r\n", started ? 1 : 0);
    }

    if (!g_server->isStarted()) g_server->start();
    Serial.printf("[HUD] server started=%d\r\n", g_server->isStarted() ? 1 : 0);
#if defined(CONFIG_NIMBLE_ENABLED)
    {
        BLEUUID uuid(SERVICE_UUID);
        uint16_t svcHandle = 0;
        const int rc = ble_gatts_find_svc(&uuid.getNative()->u, &svcHandle);
        Serial.printf("[HUD] find svc rc=%d handle=%u\r\n", rc, (unsigned)svcHandle);
        BLEDevice::setCustomGapHandler(hudGapEvent);
    }
#endif

    // Advertise unless BLE spam or the HID phantom is using the advertiser.
    // Those features call begin() again when they stop.
    if (!blephantom::isRunning() && !blespam::isRunning()) configureAdvertising();
}

void onBleDeinit() {
    // BLEDevice::deinit deletes the server and characteristic; never reuse
    // the old pointers after the stack comes back.
    g_connected = false;
    g_server = nullptr;
    g_char = nullptr;
}

void tick() {}

bool connected() { return g_connected; }

int hudWifi() { return g_hudWifi; }
int hudBle() { return g_hudBle; }
int hudCell() { return g_hudCell; }

bool subscribed() { return g_connected; }

}  // namespace blelink
