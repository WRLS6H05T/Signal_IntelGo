// Small TFT_eSPI-compatible drawing layer for the Waveshare watch.
//
// The Signal IntelGo Field UI draws on a 320x240 landscape / 240x320 portrait
// canvas. The watch panel is a 410x502 CO5300 QSPI AMOLED, so the shim keeps
// a virtual 16-bit canvas and scales the dirty rectangle to the panel after
// each ui::render(). Touch coordinates are mapped back the same way.

#pragma once

#include <stdint.h>

#define TL_DATUM 0
#define TC_DATUM 1
#define TR_DATUM 2
#define ML_DATUM 3
#define MC_DATUM 4
#define MR_DATUM 5
#define BL_DATUM 6
#define BC_DATUM 7
#define BR_DATUM 8

class TFT_eSPI {
   public:
    void init();
    void setRotation(uint8_t r);
    void setBacklight(uint8_t pct);
    void fillScreen(uint16_t color);
    void fillRect(int32_t x, int32_t y, int32_t w, int32_t h, uint16_t color);
    void drawRect(int32_t x, int32_t y, int32_t w, int32_t h, uint16_t color);
    void fillRoundRect(int32_t x, int32_t y, int32_t w, int32_t h, int32_t r, uint16_t color);
    void drawRoundRect(int32_t x, int32_t y, int32_t w, int32_t h, int32_t r, uint16_t color);
    void pushImage(int32_t x, int32_t y, int32_t w, int32_t h, const uint16_t* data);
    void setTextFont(uint8_t font);
    void setTextColor(uint16_t fg, uint16_t bg);
    void setTextColor(uint16_t fg);
    void setTextDatum(uint8_t datum);
    void setTextWrap(bool wrap);
    void setTextPadding(uint16_t padding);
    void drawString(const char* s, int32_t x, int32_t y);
    int textWidth(const char* s);
    void flush();
};

namespace watchgfx {

/** True once the AMOLED and the virtual canvas are up. */
bool ready();

/** True uses the full panel for the sleep face; false uses the UI rectangle. */
void setFit(bool fullPanel);

/** Fills the whole panel, including the area outside the scaled UI rectangle. */
void fillPanel(uint16_t color);

/** Turns the AMOLED panel off (sleep in) or back on. */
void displayPower(bool on);

/** Re-sends the whole virtual canvas to the panel. */
void refreshPanel();

/** Copies the whole virtual canvas to dst (RGB565, current canvas size). */
bool saveCanvas(uint16_t* dst);
/** Copies dst back into the virtual canvas and marks the whole panel dirty. */
void restoreCanvas(const uint16_t* src);
/** Additive RGB565 pixel blend used by the sleep face glow dots. */
void addPixel(int x, int y, uint8_t r, uint8_t g, uint8_t b, uint8_t alpha);

/** Maps a native panel touch point (0..409, 0..501) to current UI pixels. */
void nativeToVirtual(uint16_t nx, uint16_t ny, uint16_t& vx, uint16_t& vy);



}  // namespace watchgfx
