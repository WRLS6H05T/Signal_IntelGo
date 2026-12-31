#include "gfx_compat.h"

#include <Arduino.h>
#include <Arduino_GFX_Library.h>
#include <esp_heap_caps.h>
#include <font/glcdfont.h>
#include <math.h>
#include <stdlib.h>
#include <string.h>

#include "board.h"
#include "fonts/FreeSans18pt7b.h"
#include "fonts/FreeSans24pt7b.h"
#include "fonts/FreeSans9pt7b.h"

namespace {

// The virtual UI canvas (240x320 portrait or 320x240 landscape).
constexpr int MAX_CANVAS_W = 320;
constexpr int MAX_CANVAS_H = 320;
constexpr int CANVAS_PIXELS = MAX_CANVAS_W * MAX_CANVAS_H;

// UI content rectangle on the real 410x502 panel. It reaches close to the
// border on all sides (7 px margin, like the sleep face frame). The sleep face
// uses the full 410x502 panel instead.
constexpr int UI_X0 = 7;
constexpr int UI_Y0 = 7;
constexpr int UI_W = 396;
constexpr int UI_H = 488;
int g_realX0 = UI_X0;
int g_realY0 = UI_Y0;
int g_realW = UI_W;
int g_realH = UI_H;
constexpr int Q_W = 240;  // rotated virtual canvas is always 240x320
constexpr int Q_H = 320;

Arduino_DataBus* g_bus = nullptr;
Arduino_GFX* g_gfx = nullptr;
Arduino_CO5300* g_panel = nullptr;
uint16_t* g_canvas = nullptr;
bool g_begun = false;
bool g_ready = false;

int g_vw = 320;
int g_vh = 240;
uint8_t g_rot = 3;

int g_dx0 = 0, g_dy0 = 0, g_dx1 = -1, g_dy1 = -1;

uint8_t g_textFont = 1;
uint16_t g_textFg = 0xFFFF;
uint16_t g_textBg = 0x0000;
uint8_t g_textDatum = TL_DATUM;
bool g_textWrap = false;
uint16_t g_textPadding = 0;
int g_textScaleNum = 1;
int g_textScaleDen = 1;

int scalePx(int v) {
    if (g_textScaleNum == 1 && g_textScaleDen == 1) return v;
    const int n = v * g_textScaleNum;
    return n >= 0 ? (n + g_textScaleDen / 2) / g_textScaleDen
                  : -((-n + g_textScaleDen / 2) / g_textScaleDen);
}

int scaleSpan(int v) {
    if (g_textScaleNum == 1 && g_textScaleDen == 1) return v;
    return (v * g_textScaleNum + g_textScaleDen - 1) / g_textScaleDen;
}

struct FontMetric {
    bool ready;
    int ascent;
    int descent;
};
FontMetric g_metric9 = {false, 0, 0};
FontMetric g_metric18 = {false, 0, 0};
FontMetric g_metric24 = {false, 0, 0};

// Room for the 16-row batch plus the full-panel width and alignment slack.
uint16_t g_strip[(440 + 4) * 16];

void markDirty(int x0, int y0, int x1, int y1) {
    if (g_canvas == nullptr) return;
    if (x0 < 0) x0 = 0;
    if (y0 < 0) y0 = 0;
    if (x1 >= g_vw) x1 = g_vw - 1;
    if (y1 >= g_vh) y1 = g_vh - 1;
    if (x0 > x1 || y0 > y1) return;
    if (g_dx1 < g_dx0 || g_dy1 < g_dy0) {
        g_dx0 = x0;
        g_dy0 = y0;
        g_dx1 = x1;
        g_dy1 = y1;
        return;
    }
    if (x0 < g_dx0) g_dx0 = x0;
    if (y0 < g_dy0) g_dy0 = y0;
    if (x1 > g_dx1) g_dx1 = x1;
    if (y1 > g_dy1) g_dy1 = y1;
}

void putPixel(int x, int y, uint16_t c) {
    if (g_canvas == nullptr) return;
    if (x < 0 || y < 0 || x >= g_vw || y >= g_vh) return;
    g_canvas[y * g_vw + x] = c;
}

void fillSpan(int y, int x0, int x1, uint16_t c) {
    if (g_canvas == nullptr) return;
    if (y < 0 || y >= g_vh) return;
    if (x0 < 0) x0 = 0;
    if (x1 >= g_vw) x1 = g_vw - 1;
    if (x0 > x1) return;
    uint16_t* row = g_canvas + y * g_vw;
    for (int x = x0; x <= x1; x++) row[x] = c;
}

void canvasFillRect(int x, int y, int w, int h, uint16_t c) {
    if (g_canvas == nullptr || w <= 0 || h <= 0) return;
    int x0 = x < 0 ? 0 : x;
    int y0 = y < 0 ? 0 : y;
    int x1 = x + w - 1;
    int y1 = y + h - 1;
    if (x1 >= g_vw) x1 = g_vw - 1;
    if (y1 >= g_vh) y1 = g_vh - 1;
    if (x0 > x1 || y0 > y1) return;
    for (int yy = y0; yy <= y1; yy++) {
        uint16_t* row = g_canvas + yy * g_vw;
        for (int xx = x0; xx <= x1; xx++) row[xx] = c;
    }
    markDirty(x0, y0, x1, y1);
}

void canvasDrawRect(int x, int y, int w, int h, uint16_t c) {
    if (w <= 0 || h <= 0) return;
    fillSpan(y, x, x + w - 1, c);
    fillSpan(y + h - 1, x, x + w - 1, c);
    for (int yy = y + 1; yy < y + h - 1; yy++) {
        putPixel(x, yy, c);
        putPixel(x + w - 1, yy, c);
    }
    markDirty(x, y, x + w - 1, y + h - 1);
}

// Rounded corners use a quarter-circle radius profile per row.
int roundInset(int dy, int h, int r) {
    if (dy < 0) return r;
    if (dy >= h) return r;
    int d = -1;
    if (dy < r) d = r - dy;
    else if (dy >= h - r) d = dy - (h - 1 - r);
    if (d < 0) return 0;
    if (d >= r) return r;
    const float x = sqrtf((float)r * (float)r - (float)d * (float)d);
    int inset = r - (int)(x + 0.5f);
    if (inset < 0) inset = 0;
    if (inset > r) inset = r;
    return inset;
}

const GFXfont* currentGfxFont() {
    if (g_textFont >= 7) return &FreeSans24pt7b;
    if (g_textFont >= 3) return &FreeSans18pt7b;
    if (g_textFont == 2) return &FreeSans9pt7b;
    return nullptr;
}

FontMetric& glyphMetric(const GFXfont* f) {
    FontMetric& cache = (f == &FreeSans24pt7b) ? g_metric24
                        : (f == &FreeSans18pt7b) ? g_metric18 : g_metric9;
    if (cache.ready) return cache;
    int ascent = 0;
    int descent = 0;
    const uint16_t last = f->last;
    for (uint16_t ch = f->first; ch <= last; ch++) {
        const GFXglyph* g = &f->glyph[ch - f->first];
        const int h = pgm_read_byte(&g->height);
        const int yo = (int8_t)pgm_read_byte(&g->yOffset);
        if (h == 0) continue;
        if (-yo > ascent) ascent = -yo;
        if (yo + h > descent) descent = yo + h;
    }
    if (ascent <= 0) ascent = 12;
    if (descent < 2) descent = 2;
    cache.ascent = ascent;
    cache.descent = descent;
    cache.ready = true;
    return cache;
}

int glyphWidth(const char* s) {
    if (s == nullptr) return 0;
    const GFXfont* f = currentGfxFont();
    int w = 0;
    if (f == nullptr) {
        w = (int)strlen(s) * 6;
    } else {
        for (const char* p = s; *p; p++) {
            const uint8_t c = (uint8_t)*p;
            if (c < f->first || c > f->last) {
                w += 6;
                continue;
            }
            const GFXglyph* g = &f->glyph[c - f->first];
            w += scalePx(pgm_read_byte(&g->xAdvance));
        }
    }
    return w;
}

void drawGlcdGlyph(char ch, int x, int baseline, uint16_t fg, uint16_t bg) {
    // Classic 5x7 font: 5 column bytes per character, LSB is the top row.
    const uint8_t* f = font + (uint8_t)ch * 5;
    for (int col = 0; col < 5; col++) {
        const uint8_t bits = pgm_read_byte(&f[col]);
        for (int row = 0; row < 7; row++) {
            putPixel(x + col, baseline - 7 + row, (bits & (1u << row)) ? fg : bg);
        }
    }
    putPixel(x + 5, baseline - 1, bg);
}

void drawGfxGlyph(const GFXfont* f, char ch, int x, int baseline, uint16_t fg, uint16_t bg) {
    const uint8_t c = (uint8_t)ch;
    if (c < f->first || c > f->last) return;
    const GFXglyph* g = &f->glyph[c - f->first];
    const uint8_t w = pgm_read_byte(&g->width);
    const uint8_t h = pgm_read_byte(&g->height);
    const uint8_t adv = pgm_read_byte(&g->xAdvance);
    const int8_t xo = (int8_t)pgm_read_byte(&g->xOffset);
    const int8_t yo = (int8_t)pgm_read_byte(&g->yOffset);
    const uint32_t off = pgm_read_word(&g->bitmapOffset);
    const int gx = x + xo;
    const int gy = baseline + yo;
    int bit = 0;
    int bytePos = 0;
    for (int row = 0; row < h; row++) {
        for (int col = 0; col < w; col++) {
            if ((bit & 7) == 0) {
                bytePos = (int)(off + (bit >> 3));
            }
            const uint8_t b = pgm_read_byte(&f->bitmap[bytePos]);
            const bool on = (b & (0x80u >> (bit & 7))) != 0;
            putPixel(gx + col, gy + row, on ? fg : bg);
            bit++;
        }
    }
    // Clear the rest of the advance cell so old longer text does not show.
    if (adv > w + xo) {
        for (int row = 0; row < h; row++) {
            for (int col = w; col < adv - xo; col++) {
                putPixel(gx + col, gy + row, bg);
            }
        }
    }
}

void drawGfxGlyphScaled(const GFXfont* f, char ch, int x, int baseline, uint16_t fg,
                        uint16_t bg) {
    if (g_textScaleNum == 1 && g_textScaleDen == 1) {
        drawGfxGlyph(f, ch, x, baseline, fg, bg);
        return;
    }
    const uint8_t c = (uint8_t)ch;
    if (c < f->first || c > f->last) return;
    const GFXglyph* g = &f->glyph[c - f->first];
    const int w = pgm_read_byte(&g->width);
    const int h = pgm_read_byte(&g->height);
    const int adv = pgm_read_byte(&g->xAdvance);
    const int xo = (int8_t)pgm_read_byte(&g->xOffset);
    const int yo = (int8_t)pgm_read_byte(&g->yOffset);
    const uint32_t off = pgm_read_word(&g->bitmapOffset);
    const int wS = scaleSpan(w);
    const int hS = scaleSpan(h);
    const int gx = x + scalePx(xo);
    const int gy = baseline + scalePx(yo);
    for (int dr = 0; dr < hS; dr++) {
        int sr = dr * g_textScaleDen / g_textScaleNum;
        if (sr >= h) sr = h - 1;
        for (int dc = 0; dc < wS; dc++) {
            int sc = dc * g_textScaleDen / g_textScaleNum;
            if (sc >= w) sc = w - 1;
            const int bit = sr * w + sc;
            const uint8_t b = pgm_read_byte(&f->bitmap[off + (bit >> 3)]);
            const bool on = (b & (0x80u >> (bit & 7))) != 0;
            putPixel(gx + dc, gy + dr, on ? fg : bg);
        }
    }
    const int advS = scalePx(adv);
    const int startCol = (gx - x) + wS;
    for (int dr = 0; dr < hS; dr++) {
        for (int col = startCol; col < advS; col++) {
            putPixel(x + col, gy + dr, bg);
        }
    }
}

void flushDirty() {
    if (!g_ready || g_canvas == nullptr) return;
    if (g_dx1 < g_dx0 || g_dy1 < g_dy0) return;

    int qx0, qx1, qy0, qy1;
    if (g_rot == 3) {
        // Landscape 320x240 is rotated so the UI sits upright in portrait.
        qx0 = g_dy0;
        qx1 = g_dy1;
        qy0 = (Q_H - 1) - g_dx1;
        qy1 = (Q_H - 1) - g_dx0;
    } else if (g_rot == 1) {
        // Landscape turned 180 degrees.
        qx0 = (Q_W - 1) - g_dy1;
        qx1 = (Q_W - 1) - g_dy0;
        qy0 = g_dx0;
        qy1 = g_dx1;
    } else if (g_rot == 0) {
        // Portrait turned 180 degrees.
        qx0 = (Q_W - 1) - g_dx1;
        qx1 = (Q_W - 1) - g_dx0;
        qy0 = (Q_H - 1) - g_dy1;
        qy1 = (Q_H - 1) - g_dy0;
    } else {
        qx0 = g_dx0;
        qx1 = g_dx1;
        qy0 = g_dy0;
        qy1 = g_dy1;
    }
    if (qx0 < 0) qx0 = 0;
    if (qy0 < 0) qy0 = 0;
    if (qx1 >= Q_W) qx1 = Q_W - 1;
    if (qy1 >= Q_H) qy1 = Q_H - 1;
    if (qx0 > qx1 || qy0 > qy1) {
        g_dx1 = -1;
        g_dy1 = -1;
        return;
    }

    int rx0 = g_realX0 + (qx0 * g_realW) / Q_W;
    int rx1 = g_realX0 + ((qx1 + 1) * g_realW + Q_W - 1) / Q_W - 1;
    int ry0 = g_realY0 + (qy0 * g_realH) / Q_H;
    int ry1 = g_realY0 + ((qy1 + 1) * g_realH + Q_H - 1) / Q_H - 1;
    if (rx0 < g_realX0) rx0 = g_realX0;
    if (rx1 >= g_realX0 + g_realW) rx1 = g_realX0 + g_realW - 1;
    if (ry0 < g_realY0) ry0 = g_realY0;
    if (ry1 >= g_realY0 + g_realH) ry1 = g_realY0 + g_realH - 1;
    // The CO5300 silently snaps update windows with an odd start or odd size.
    // Round every window outward to even edges so it writes the pixels we sent.
    rx0 &= ~1;
    ry0 &= ~1;
    rx1 |= 1;
    ry1 |= 1;
    const int rw = rx1 - rx0 + 1;
    if (rw <= 0 || ry1 < ry0) {
        g_dx1 = -1;
        g_dy1 = -1;
        return;
    }

    int batchY = ry0;
    int batchRows = 0;
    for (int ry = ry0; ry <= ry1; ry++) {
        int qy = ((ry - g_realY0) * Q_H) / g_realH;
        if (qy < 0) qy = 0;
        if (qy >= Q_H) qy = Q_H - 1;
        uint16_t* dst = g_strip + batchRows * rw;
        for (int rx = rx0; rx <= rx1; rx++) {
            int qx = ((rx - g_realX0) * Q_W) / g_realW;
            if (qx < 0) qx = 0;
            if (qx >= Q_W) qx = Q_W - 1;
            int vx, vy;
            if (g_rot == 3) {
                vy = qx;
                vx = (Q_H - 1) - qy;
            } else if (g_rot == 1) {
                vx = qy;
                vy = (Q_W - 1) - qx;
            } else if (g_rot == 0) {
                vx = (Q_W - 1) - qx;
                vy = (Q_H - 1) - qy;
            } else {
                vx = qx;
                vy = qy;
            }
            if (vx < 0) vx = 0;
            if (vy < 0) vy = 0;
            if (vx >= g_vw) vx = g_vw - 1;
            if (vy >= g_vh) vy = g_vh - 1;
            dst[rx - rx0] = g_canvas[vy * g_vw + vx];
        }
        batchRows++;
        if (batchRows == 16 || ry == ry1) {
            g_gfx->draw16bitRGBBitmap(rx0, batchY, g_strip, rw, batchRows);
            batchY = ry + 1;
            batchRows = 0;
        }
    }

    g_dx1 = -1;
    g_dy1 = -1;
}

}  // namespace

void TFT_eSPI::init() {
    if (g_begun) return;
    g_begun = true;
    g_bus = new Arduino_ESP32QSPI(PIN_LCD_CS, PIN_LCD_SCLK, PIN_LCD_SDIO0, PIN_LCD_SDIO1,
                                  PIN_LCD_SDIO2, PIN_LCD_SDIO3);
    g_panel = new Arduino_CO5300(g_bus, PIN_LCD_RST, 0, LCD_WIDTH, LCD_HEIGHT,
                                 LCD_COL_OFFSET, 0, 0, 0);
    g_gfx = g_panel;
    if (!g_gfx->begin()) {
        Serial.println("[GFX] CO5300 begin failed");
        return;
    }
    g_gfx->fillScreen(0x0000);
    g_panel->setBrightness(200);
    g_canvas = (uint16_t*)heap_caps_malloc(CANVAS_PIXELS * sizeof(uint16_t),
                                           MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);
    if (g_canvas == nullptr) {
        g_canvas = (uint16_t*)malloc(CANVAS_PIXELS * sizeof(uint16_t));
    }
    if (g_canvas == nullptr) {
        Serial.println("[GFX] canvas allocation failed");
        return;
    }
    memset(g_canvas, 0, CANVAS_PIXELS * sizeof(uint16_t));
    g_ready = true;
    setRotation(3);
    Serial.printf("[GFX] CO5300 %dx%d up, col offset %d\n", LCD_WIDTH, LCD_HEIGHT,
                  LCD_COL_OFFSET);
}

void TFT_eSPI::setRotation(uint8_t r) {
    g_rot = (uint8_t)(r & 3);
    // 2 = portrait, 3 = landscape; 0 and 1 are the same two, turned 180.
    if (g_rot == 3 || g_rot == 1) {
        g_vw = 320;
        g_vh = 240;
    } else {
        g_vw = 240;
        g_vh = 320;
    }
    g_dx1 = -1;
    g_dy1 = -1;
    if (g_canvas != nullptr) {
        canvasFillRect(0, 0, g_vw, g_vh, 0);
    }
}

void TFT_eSPI::setBacklight(uint8_t pct) {
    if (!g_ready) return;
    if (pct > 100) pct = 100;
    if (g_panel != nullptr) g_panel->setBrightness((uint8_t)((pct * 255u + 50u) / 100u));
}

void TFT_eSPI::fillScreen(uint16_t color) {
    canvasFillRect(0, 0, g_vw, g_vh, color);
}

void TFT_eSPI::fillRect(int32_t x, int32_t y, int32_t w, int32_t h, uint16_t color) {
    canvasFillRect((int)x, (int)y, (int)w, (int)h, color);
}

void TFT_eSPI::drawRect(int32_t x, int32_t y, int32_t w, int32_t h, uint16_t color) {
    canvasDrawRect((int)x, (int)y, (int)w, (int)h, color);
}

void TFT_eSPI::fillRoundRect(int32_t x, int32_t y, int32_t w, int32_t h, int32_t r,
                             uint16_t color) {
    if (w <= 0 || h <= 0) return;
    if (r <= 0) {
        canvasFillRect((int)x, (int)y, (int)w, (int)h, color);
        return;
    }
    if (r > w / 2) r = w / 2;
    if (r > h / 2) r = h / 2;
    for (int dy = 0; dy < h; dy++) {
        const int inset = roundInset(dy, (int)h, (int)r);
        fillSpan((int)y + dy, (int)x + inset, (int)x + (int)w - 1 - inset, color);
    }
    markDirty((int)x, (int)y, (int)x + (int)w - 1, (int)y + (int)h - 1);
}

void TFT_eSPI::drawRoundRect(int32_t x, int32_t y, int32_t w, int32_t h, int32_t r,
                             uint16_t color) {
    if (w <= 0 || h <= 0) return;
    if (r <= 0) {
        canvasDrawRect((int)x, (int)y, (int)w, (int)h, color);
        return;
    }
    if (r > w / 2) r = w / 2;
    if (r > h / 2) r = h / 2;
    const int x0 = (int)x;
    const int y0 = (int)y;
    const int x1 = x0 + (int)w - 1;
    const int y1 = y0 + (int)h - 1;
    fillSpan(y0, x0 + r, x1 - r, color);
    fillSpan(y1, x0 + r, x1 - r, color);
    for (int yy = y0 + r; yy <= y1 - r; yy++) {
        putPixel(x0, yy, color);
        putPixel(x1, yy, color);
    }
    for (int d = 0; d <= r; d++) {
        const float q = sqrtf((float)r * (float)r - (float)(r - d) * (float)(r - d));
        const int dx = (int)(q + 0.5f);
        // corner rows d pixels in from the top/bottom edge
        putPixel(x0 + r - dx, y0 + d, color);
        putPixel(x1 - r + dx, y0 + d, color);
        putPixel(x0 + r - dx, y1 - d, color);
        putPixel(x1 - r + dx, y1 - d, color);
    }
    markDirty(x0, y0, x1, y1);
}

void TFT_eSPI::pushImage(int32_t x, int32_t y, int32_t w, int32_t h, const uint16_t* data) {
    if (g_canvas == nullptr || data == nullptr || w <= 0 || h <= 0) return;
    for (int row = 0; row < h; row++) {
        const int py = (int)y + row;
        if (py < 0 || py >= g_vh) continue;
        uint16_t* dst = g_canvas + py * g_vw;
        for (int col = 0; col < w; col++) {
            const int px = (int)x + col;
            if (px < 0 || px >= g_vw) continue;
            const uint16_t be = data[row * w + col];
            // ui.cpp stores the ST7789 big-endian word; canvas keeps native RGB565.
            dst[px] = (uint16_t)((be >> 8) | (be << 8));
        }
    }
    markDirty((int)x, (int)y, (int)x + (int)w - 1, (int)y + (int)h - 1);
}

void TFT_eSPI::setTextFont(uint8_t font) {
    g_textFont = font;
    if (font == 8) {
        g_textScaleNum = 3;
        g_textScaleDen = 2;
    } else {
        g_textScaleNum = 1;
        g_textScaleDen = 1;
    }
}
void TFT_eSPI::setTextColor(uint16_t fg, uint16_t bg) {
    g_textFg = fg;
    g_textBg = bg;
}
void TFT_eSPI::setTextColor(uint16_t fg) { g_textFg = fg; }
void TFT_eSPI::setTextDatum(uint8_t datum) { g_textDatum = datum; }
void TFT_eSPI::setTextWrap(bool wrap) { g_textWrap = wrap; }
void TFT_eSPI::setTextPadding(uint16_t padding) { g_textPadding = padding; }

void TFT_eSPI::drawString(const char* s, int32_t xIn, int32_t yIn) {
    if (g_canvas == nullptr || s == nullptr || *s == '\0') return;
    const GFXfont* f = currentGfxFont();
    int ascent;
    int descent;
    if (f == nullptr) {
        ascent = 8;
        descent = 0;
    } else {
        const FontMetric& m = glyphMetric(f);
        ascent = scalePx(m.ascent);
        descent = scalePx(m.descent);
    }
    const int textH = ascent + descent;
    const int strW = glyphWidth(s);
    int x = (int)xIn;
    int y = (int)yIn;
    const int datum = g_textDatum;
    if (datum == TR_DATUM || datum == MR_DATUM || datum == BR_DATUM) x -= strW;
    else if (datum == TC_DATUM || datum == MC_DATUM || datum == BC_DATUM) x -= strW / 2;
    if (datum == ML_DATUM || datum == MC_DATUM || datum == MR_DATUM) y -= textH / 2;
    else if (datum == BL_DATUM || datum == BC_DATUM || datum == BR_DATUM) y -= textH;
    const int top = y;
    if (g_textPadding > 0) {
        canvasFillRect((int)xIn - (datum == TR_DATUM ? (int)g_textPadding : 0), top,
                       (int)g_textPadding, textH, g_textBg);
    }
    const int baseline = top + ascent;
    int cx = x;
    for (const char* p = s; *p; p++) {
        const char ch = *p;
        if (f == nullptr) {
            // Clear the 6x8 cell before drawing the 5x7 glyph.
            for (int row = 0; row < 8; row++) {
                for (int col = 0; col < 6; col++) putPixel(cx + col, top + row, g_textBg);
            }
            drawGlcdGlyph(ch, cx, baseline, g_textFg, g_textBg);
            cx += 6;
        } else {
            const uint8_t c = (uint8_t)ch;
            int adv = 6;
            if (c >= f->first && c <= f->last) {
                const GFXglyph* g = &f->glyph[c - f->first];
                adv = pgm_read_byte(&g->xAdvance);
                const int gx = cx + scalePx((int8_t)pgm_read_byte(&g->xOffset));
                const int gy = baseline + scalePx((int8_t)pgm_read_byte(&g->yOffset));
                const int hS = scaleSpan(pgm_read_byte(&g->height));
                const int wS = scaleSpan(pgm_read_byte(&g->width));
                const int advS = scalePx(adv);
                int clearW = advS;
                if (gx - cx + wS > clearW) clearW = gx - cx + wS;
                canvasFillRect(cx, gy, clearW, hS, g_textBg);
                drawGfxGlyphScaled(f, ch, cx, baseline, g_textFg, g_textBg);
                cx += advS;
                continue;
            }
            cx += scalePx(adv);
        }
    }
    markDirty(x, top, x + strW + 1, top + textH);
}

int TFT_eSPI::textWidth(const char* s) { return glyphWidth(s); }

void TFT_eSPI::flush() { flushDirty(); }

namespace watchgfx {

bool ready() { return g_ready; }

void setFit(bool fullPanel) {
    if (fullPanel) {
        g_realX0 = 0;
        g_realY0 = 0;
        g_realW = LCD_WIDTH;
        g_realH = LCD_HEIGHT;
    } else {
        g_realX0 = UI_X0;
        g_realY0 = UI_Y0;
        g_realW = UI_W;
        g_realH = UI_H;
    }
}

void fillPanel(uint16_t color) {
    if (!g_ready || g_gfx == nullptr) return;
    g_gfx->fillScreen(color);
    g_dx1 = -1;
    g_dy1 = -1;
}

void displayPower(bool on) {
    if (!g_ready || g_panel == nullptr) return;
    if (on) {
        g_panel->displayOn();
    } else {
        // Zero brightness, a black GRAM frame and panel display-off/sleep-in,
        // so the AMOLED is dark even if one command is ignored.
        g_panel->setBrightness(0);
        g_panel->fillScreen(0x0000);
        g_dx1 = -1;
        g_dy1 = -1;
        g_panel->displayOff();
    }
}

void refreshPanel() {
    if (!g_ready || g_canvas == nullptr || g_gfx == nullptr) return;
    markDirty(0, 0, g_vw - 1, g_vh - 1);
    flushDirty();
}

bool saveCanvas(uint16_t* dst) {
    if (g_canvas == nullptr || dst == nullptr) return false;
    const size_t bytes = (size_t)g_vw * (size_t)g_vh * sizeof(uint16_t);
    memcpy(dst, g_canvas, bytes);
    return true;
}

void restoreCanvas(const uint16_t* src) {
    if (g_canvas == nullptr || src == nullptr) return;
    const size_t bytes = (size_t)g_vw * (size_t)g_vh * sizeof(uint16_t);
    memcpy(g_canvas, src, bytes);
    g_dx0 = 0;
    g_dy0 = 0;
    g_dx1 = g_vw - 1;
    g_dy1 = g_vh - 1;
}

void addPixel(int x, int y, uint8_t r, uint8_t g, uint8_t b, uint8_t alpha) {
    if (g_canvas == nullptr || x < 0 || y < 0 || x >= g_vw || y >= g_vh || alpha == 0) return;
    uint16_t& c = g_canvas[y * g_vw + x];
    int rr = (c >> 11) & 0x1F;
    int gg = (c >> 5) & 0x3F;
    int bb = c & 0x1F;
    rr = (rr << 3) | (rr >> 2);
    gg = (gg << 2) | (gg >> 4);
    bb = (bb << 3) | (bb >> 2);
    rr += (int)r * (int)alpha / 255;
    gg += (int)g * (int)alpha / 255;
    bb += (int)b * (int)alpha / 255;
    if (rr > 255) rr = 255;
    if (gg > 255) gg = 255;
    if (bb > 255) bb = 255;
    c = (uint16_t)(((rr & 0xF8) << 8) | ((gg & 0xFC) << 3) | (bb >> 3));
}

void nativeToVirtual(uint16_t nx, uint16_t ny, uint16_t& vx, uint16_t& vy) {
    // Native panel point -> q (240x320) -> virtual UI point.
    if (nx < g_realX0) nx = g_realX0;
    if (nx >= g_realX0 + g_realW) nx = g_realX0 + g_realW - 1;
    if (ny < g_realY0) ny = g_realY0;
    if (ny >= g_realY0 + g_realH) ny = g_realY0 + g_realH - 1;
    int qx = ((int)nx - g_realX0) * Q_W / g_realW;
    int qy = ((int)ny - g_realY0) * Q_H / g_realH;
    if (qx < 0) qx = 0;
    if (qx >= Q_W) qx = Q_W - 1;
    if (qy < 0) qy = 0;
    if (qy >= Q_H) qy = Q_H - 1;
    int x;
    int y;
    if (g_rot == 3) {
        y = qx;
        x = (Q_H - 1) - qy;
    } else if (g_rot == 1) {
        x = qy;
        y = (Q_W - 1) - qx;
    } else if (g_rot == 0) {
        x = (Q_W - 1) - qx;
        y = (Q_H - 1) - qy;
    } else {
        x = qx;
        y = qy;
    }
    if (x < 0) x = 0;
    if (y < 0) y = 0;
    if (x >= g_vw) x = g_vw - 1;
    if (y >= g_vh) y = g_vh - 1;
    vx = (uint16_t)x;
    vy = (uint16_t)y;
}

}  // namespace watchgfx
