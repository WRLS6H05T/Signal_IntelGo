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
    radioBus().begin(PIN_LORA_SCK, PIN_LORA_MISO, PIN_LORA_MOSI, -1);
}
