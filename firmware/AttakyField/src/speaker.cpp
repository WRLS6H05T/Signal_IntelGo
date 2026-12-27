// NS4168 mono Class-D speaker amplifier on Expand: Media I/O 1.0.
// Pins from the Attaky Core/Media I/O datasheets: BCLK IO17, SDATA IO18,
// LRCLK/WS IO21. The NS4168 plays one slot (CTRL strapped on the module), so
// mono PCM is written to both left and right slots.
//
// Uses the ESP-IDF 5 standard I2S driver (driver/i2s_std.h), which the Attaky
// hardware catalog recommends for this board. Philips stereo 16-bit frames,
// 32 kHz (the rate Retro-Go uses on this hardware), DMA 8 x 480.

#include "speaker.h"

#include <Arduino.h>
#include <driver/gpio.h>
#include <driver/i2s_std.h>
#include <math.h>

namespace {

constexpr int PIN_BCLK = 17;
constexpr int PIN_WS = 21;
constexpr int PIN_DOUT = 18;
constexpr uint32_t SAMPLE_RATE = 32000u;
constexpr int DMA_DESC_NUM = 8;
constexpr int DMA_FRAME_NUM = 480;

i2s_chan_handle_t g_tx = nullptr;
bool g_installed = false;
uint8_t g_volume = 70;

bool writeBytes(const void* data, size_t bytes) {
    if (!g_installed || g_tx == nullptr) return false;
    size_t written = 0;
    const esp_err_t err = i2s_channel_write(g_tx, data, bytes, &written,
                                            pdMS_TO_TICKS(500));
    if (err != ESP_OK) {
        Serial.printf("[AUDIO] I2S write failed: %d\n", (int)err);
        return false;
    }
    return written == bytes;
}

void writeTone(uint16_t freqHz, uint16_t ms, float gainScale) {
    if (!g_installed || g_volume == 0 || freqHz == 0 || ms == 0) return;
    const uint32_t total = (uint32_t)ms * SAMPLE_RATE / 1000u;
    const float gain = gainScale * (float)g_volume / 100.0f;
    int16_t pcm[128 * 2];
    uint32_t done = 0;
    while (done < total) {
        uint32_t n = total - done;
        if (n > 128u) n = 128u;
        for (uint32_t i = 0; i < n; i++) {
            const float phase = 2.0f * 3.14159265f * (float)freqHz *
                                (float)(done + i) / (float)SAMPLE_RATE;
            const int16_t s = (int16_t)(sinf(phase) * gain);
            pcm[2u * i] = s;
            pcm[2u * i + 1u] = s;
        }
        if (!writeBytes(pcm, (size_t)n * 4u)) return;
        done += n;
    }
}

}  // namespace

namespace speaker {

bool init() {
    if (g_installed) return true;

    i2s_chan_config_t chanCfg = I2S_CHANNEL_DEFAULT_CONFIG(I2S_NUM_0, I2S_ROLE_MASTER);
    chanCfg.auto_clear = true;
    chanCfg.dma_desc_num = DMA_DESC_NUM;
    chanCfg.dma_frame_num = DMA_FRAME_NUM;

    esp_err_t err = i2s_new_channel(&chanCfg, &g_tx, nullptr);
    if (err != ESP_OK) {
        Serial.printf("[AUDIO] I2S channel failed: %d\n", (int)err);
        g_tx = nullptr;
        return false;
    }

    i2s_std_config_t stdCfg = {};
    stdCfg.clk_cfg = I2S_STD_CLK_DEFAULT_CONFIG(SAMPLE_RATE);
    stdCfg.slot_cfg =
        I2S_STD_PHILIPS_SLOT_DEFAULT_CONFIG(I2S_DATA_BIT_WIDTH_16BIT, I2S_SLOT_MODE_STEREO);
    stdCfg.gpio_cfg.mclk = I2S_GPIO_UNUSED;
    stdCfg.gpio_cfg.bclk = (gpio_num_t)PIN_BCLK;
    stdCfg.gpio_cfg.ws = (gpio_num_t)PIN_WS;
    stdCfg.gpio_cfg.dout = (gpio_num_t)PIN_DOUT;
    stdCfg.gpio_cfg.din = I2S_GPIO_UNUSED;

    err = i2s_channel_init_std_mode(g_tx, &stdCfg);
    if (err != ESP_OK) {
        Serial.printf("[AUDIO] I2S std init failed: %d\n", (int)err);
        i2s_del_channel(g_tx);
        g_tx = nullptr;
        return false;
    }

    err = i2s_channel_enable(g_tx);
    if (err != ESP_OK) {
        Serial.printf("[AUDIO] I2S enable failed: %d\n", (int)err);
        i2s_del_channel(g_tx);
        g_tx = nullptr;
        return false;
    }

    g_installed = true;
    Serial.printf("[AUDIO] NS4168 I2S up: %u Hz, BCLK=%d WS=%d DOUT=%d, volume %u%%\n",
                  (unsigned)SAMPLE_RATE, PIN_BCLK, PIN_WS, PIN_DOUT, (unsigned)g_volume);
    return true;
}

void powerDown() {
    if (g_tx != nullptr) {
        i2s_channel_disable(g_tx);
        i2s_del_channel(g_tx);
        g_tx = nullptr;
    }
    g_installed = false;
}

bool ready() { return g_installed; }

void setVolume(uint8_t percent) {
    if (percent > 100) percent = 100;
    g_volume = percent;
}

uint8_t volume() { return g_volume; }

void silence() {
    if (!g_installed) return;
    static int16_t zero[DMA_FRAME_NUM * 2] = {0};
    writeBytes(zero, sizeof(zero));
}

bool writeFrames(const int16_t* pcm, size_t frames) {
    if (!g_installed || pcm == nullptr || frames == 0) return false;
    return writeBytes(pcm, frames * 4u);
}

void beepStart() {
    if (!init()) return;
    writeTone(1000, 80, 10000.0f);
}

void beepAlert() {
    if (!init()) return;
    writeTone(2100, 80, 13000.0f);
    writeTone(2800, 80, 13000.0f);
}

}  // namespace speaker
