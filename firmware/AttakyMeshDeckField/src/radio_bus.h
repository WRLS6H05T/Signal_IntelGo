// Shared FSPI bus for the Ra-01SH LoRa module on Expand: LoRa / GPS 1.0
// (SCK 5, MISO 7, MOSI 6; NSS on GPIO 8). The display has its own HSPI bus,
// so only the radio uses this one. The module has no microSD slot.
#pragma once

#include <SPI.h>

/** The shared FSPI bus object. */
SPIClass& radioBus();
/** Starts the shared bus with the LoRa pins once. */
void radioBusBegin();
