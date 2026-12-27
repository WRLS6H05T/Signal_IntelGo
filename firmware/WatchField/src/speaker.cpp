// ES8311 audio codec + NS4150B speaker amplifier on the Waveshare watch.
// Pins from the board wiki: MCLK 16, BCLK 41, WS/LRCK 45, DOUT 40, PA_CTRL 46.
// The codec is configured over the shared I2C bus at address 0x18 with the
// Espressif ES8311 driver (Apache-2.0) from the Waveshare example.
//
// Mono PCM goes to both left and right slots. The shared speaker API keeps the
// same behaviour as the Attaky NS4168 build: snapshot NFM audio and alert beeps.

#include "speaker.h"

#include <Arduino.h>
#include <Wire.h>
#include <driver/gpio.h>
#include <driver/i2s_std.h>
#include <math.h>

#include "board.h"
#include "es8311.h"

namespace {

constexpr int PIN_MCLK = 16;
constexpr int PIN_BCLK = 41;
constexpr int PIN_WS = 45;
constexpr int PIN_DOUT = 40;
constexpr int PIN_PA_CTRL = 46;
// 24 kHz: ES8311 table entry {6144000, 24000} with 256x MCLK. This rate is
// close to the captured NFM sample rate so the audio pitch stays natural.
constexpr uint32_t SAMPLE_RATE = 24000u;
constexpr int DMA_DESC_NUM = 8;
constexpr int DMA_FRAME_NUM = 480;

i2s_chan_handle_t g_tx = nullptr;
es8311_handle_t g_codec = nullptr;
bool g_installed = false;
uint8_t g_volume = 70;

bool writeBytes(const void* data, size_t bytes) {
    if (!g_installed || g_tx == nullptr) return false;
    pinMode(PIN_PA_CTRL, OUTPUT);
    digitalWrite(PIN_PA_CTRL, HIGH);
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

bool initCodec() {
    if (g_codec != nullptr) return true;
    g_codec = es8311_create(0, ES8311_ADDRESS_0);
    if (g_codec == nullptr) return false;
    const es8311_clock_config_t clk = {
        false,  // mclk_inverted
        false,  // sclk_inverted
        true,   // mclk_from_mclk_pin
        (int)(SAMPLE_RATE * 256u),
        (int)SAMPLE_RATE,
    };
    esp_err_t err = es8311_init(g_codec, &clk, ES8311_RESOLUTION_16, ES8311_RESOLUTION_16);
    if (err == ESP_OK) {
        err = es8311_sample_frequency_config(g_codec, clk.mclk_frequency,
                                             clk.sample_frequency);
    }
    if (err == ESP_OK) err = es8311_voice_mute(g_codec, false);
    if (err == ESP_OK) err = es8311_voice_volume_set(g_codec, g_volume, nullptr);
    if (err != ESP_OK) {
        Serial.printf("[AUDIO] ES8311 init failed: %d\n", (int)err);
        es8311_delete(g_codec);
        g_codec = nullptr;
        return false;
    }
    return true;
}

}  // namespace

namespace speaker {

bool init() {
    if (g_installed) return true;

    pinMode(PIN_PA_CTRL, OUTPUT);
    digitalWrite(PIN_PA_CTRL, HIGH);

    if (!initCodec()) {
        // Leave the amplifier off when no codec answered.
        digitalWrite(PIN_PA_CTRL, LOW);
        return false;
    }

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
    stdCfg.clk_cfg.mclk_multiple = I2S_MCLK_MULTIPLE_256;
    stdCfg.slot_cfg =
        I2S_STD_PHILIPS_SLOT_DEFAULT_CONFIG(I2S_DATA_BIT_WIDTH_16BIT, I2S_SLOT_MODE_STEREO);
    stdCfg.gpio_cfg.mclk = (gpio_num_t)PIN_MCLK;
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
    Serial.printf("[AUDIO] ES8311 I2S up: %u Hz, MCLK=%d BCLK=%d WS=%d DOUT=%d, volume %u%%\n",
                  (unsigned)SAMPLE_RATE, PIN_MCLK, PIN_BCLK, PIN_WS, PIN_DOUT,
                  (unsigned)g_volume);
    return true;
}

void powerDown() {
    if (g_tx != nullptr) {
        i2s_channel_disable(g_tx);
        i2s_del_channel(g_tx);
        g_tx = nullptr;
    }
    if (g_codec != nullptr) {
        es8311_voice_mute(g_codec, true);
        es8311_delete(g_codec);
        g_codec = nullptr;
    }
    g_installed = false;
    pinMode(PIN_PA_CTRL, OUTPUT);
    digitalWrite(PIN_PA_CTRL, LOW);
}

bool ready() { return g_installed; }

void setVolume(uint8_t percent) {
    if (percent > 100) percent = 100;
    g_volume = percent;
    if (g_codec != nullptr) es8311_voice_volume_set(g_codec, g_volume, nullptr);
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
