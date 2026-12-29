#include "radio_bus.h"

#include "board.h"

namespace {
bool s_begun = false;
}

SPIClass& radioBus() {
    static SPIClass bus(FSPI);
    return bus;
}

void radioBusBegin() {
    if (s_begun) return;
    s_begun = true;
    radioBus().begin(PIN_SD_SCK, PIN_SD_MISO, PIN_SD_MOSI, -1);
}
