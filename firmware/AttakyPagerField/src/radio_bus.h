// Shared FSPI bus for the microSD card and the E22 LoRa module
// (Expand LoRa Pager 1W 1.0: SCK 5, MISO 7, MOSI 6; separate chip selects).
// The display has its own HSPI bus, so only these two devices share this one.
#pragma once

#include <SPI.h>

/** The shared FSPI bus object. */
SPIClass& radioBus();
/** Starts the shared bus with the SD/LoRa pins once. */
void radioBusBegin();
