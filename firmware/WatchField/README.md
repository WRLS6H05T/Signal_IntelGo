# Signal IntelGo Field (Waveshare ESP32-S3-Touch-AMOLED-2.06 watch)

Firmware for the **Waveshare ESP32-S3-Touch-AMOLED-2.06** watch board. It runs
the Signal IntelGo Field sensor firmware: Wi-Fi 2.4 GHz and BLE sweeps, the
same recon tools as the Attaky build, ESP-SDR, and the BLE PHANTOM HID tool.

The board has a 410x502 AMOLED panel and a watch body with only two side keys.
Touch drives the whole UI, and the existing 240x320 / 320x240 layout is scaled
onto the panel so every page keeps the same design.

## Hardware

| Part | Details |
|---|---|
| MCU | ESP32-S3R8, 32 MB flash, 8 MB OPI PSRAM |
| Display | CO5300 QSPI AMOLED, 410x502, column offset 22; SIO0..3 4/5/6/7, SCLK 11, CS 12, RESET 8, TE 13 |
| Touch | FT3168 at I2C `0x38`; SDA 15, SCL 14, RESET 9, INT 38 |
| Power | AXP2101 at I2C `0x34` (battery percent and voltage) |
| Audio | ES8311 codec at I2C `0x18`; MCLK 16, BCLK 41, WS 45, DOUT 40, PA_CTRL 46 |
| microSD | SDMMC 1-bit: CLK 2, CMD 1, D0 3 |
| Keys | BOOT GPIO0 (low = pressed), PWR GPIO10 (high = pressed) |
| USB | Native USB CDC on GPIO19/20 |

## Controls

| Action | Input |
|---|---|
| Tap a row, chip, footer button or field | Touch |
| Open / confirm | BOOT |
| Scan toggle | PWR, or tap STOP/SCAN |
| Move selection in lists | Touch (or tap a row directly) |

The watch has no D-pad and no Gamepad. All screens remain usable by touch, and
BOOT/PWR cover confirm and scan on/off. The touch maps through the same scale
and rotation as the screen, for both portrait and landscape settings.

## Low-power watch face

After 30 seconds without touch or key input on the list, detail, status or
settings page, the firmware enters low-power mode. It stops scans and radio
tools, deinitialises BLE, parks Wi-Fi, dims the AMOLED to 12 % and shows a
portrait watch face with the time, seconds, date and battery level.

- Time and date come from the onboard PCF85063 RTC when its time is valid.
  If the RTC is not valid, the face shows time since boot and the label
  `SIGNAL INTELGO` instead of a date.
- Tap the screen, press BOOT or PWR, or send USB serial data to wake.
  The firmware returns to the page shown before low power and starts the
  radio again.
- Low-power mode does not start on tool pages, during a scan, or while a USB
  host has polled the board in the last 25 seconds.

## What is included

- The full AttakyField tool list: ESP-SDR, channels, probe watch, WPS and
  security surveys, alerts, honeypot AP, CSV export, packet monitor, BLE spam,
  BLE watch, hidden APs, Wi-Fi clients, open Wi-Fi, SSID twins, and BLE PHANTOM.
- All colour themes from AttakyField (Classic, Amber, Green, ..., Terminal),
  orientation setting, sound level, shell text editor, and the same console
  verbs.
- **ESP-SDR** local waterfall, Decoder mode and the ESP-SDR burst protocol. On
  the watch the bridge is native USB CDC, so the console receives the `SYNC`
  line directly instead of using the UART0 edge detector on the Attaky Core.
  The raw capture is still 16 MS/s, 2.4 GHz, receive only. Decoder mode has
  four profiles (OOK 250, FSK 250, FSK 2M, FSK 4M), BLE packet/name/Remote ID
  decode, a device list, band labels, the USB `ESP-SDR PKT` stream, and AM/NFM
  listen audio through the ES8311 codec. The Visualizer footer has `MAIN`,
  `DECODER` and a round zoom button at the right. The Decoder footer has two
  pill buttons of the same size and a round page button at the right: page 1
  has `DEVICES` and `VISUAL`, page 2 has the profile and `LISTEN`. The round
  button switches the page. All ESP-SDR pages use the watch-face border.
- **BLE PHANTOM** (Ghost ESP BadBLE style BLE HID keyboard) reads scripts from
  `/blephantom.txt`, `/badble.txt` or the first `.txt` file in `/badble` on the
  microSD card, with the same built-in demo fallback.
- Speaker alerts and SDR listen audio use the ES8311 codec over I2S at 32 kHz.
- microSD is mounted at `/` through `SD_MMC` 1-bit mode, so CSV paths stay
  `/wg_recon_aps.csv`, `/wg_recon_clients.csv` and `/wg_recon_ble.csv`.

The UI is drawn by a small `TFT_eSPI`-compatible shim (`src/gfx_compat.cpp`)
on top of Arduino_GFX. It keeps a 240x320 portrait or 320x240 landscape canvas
and scales the dirty rectangle onto the AMOLED. Fonts are FreeSans (Adafruit
GFX font data, BSD) plus the classic 5x7 GLCD font.

## Build

```sh
cd firmware/WatchField
pio run -e waveshare_s3_amoled_2_06
```

The environment uses `espressif32@8.0.0` (`esp32-s3-devkitc-1`, Arduino core
3.3.x), `qio_opi` PSRAM, native USB CDC, Arduino_GFX v1.7.0 and
XPowersLib v0.2.6. On Windows the libraries are installed under the short
PlatformIO core folder (`libdeps_dir`) because the Arduino_GFX example paths
are too long for the default project `.pio/libdeps` path.

The output is `.pio/build/waveshare_s3_amoled_2_06/firmware.bin`. A merged flash
image (bootloader + partition table + app) is written as
`SignalIntelGo-Watch-1.5.1-merged.bin` next to it.

### Flash

Connect the watch over USB-C. If the port does not enter download mode by
itself, hold **BOOT** while plugging in the cable, then flash.

```sh
pio run -e waveshare_s3_amoled_2_06 -t upload
```

or write the merged image from address `0x0` with esptool:

```sh
esptool.py --chip esp32s3 write_flash 0x0 SignalIntelGo-Watch-1.5.1-merged.bin
```

## Console

The console runs on native USB CDC at 115200 8N1 and keeps the same verbs as
AttakyField: `status`, `gps`, `scanap`, `blescan`, `clientscan`, `dump`,
`stopscan`, `survey`, `security`, `probes`, `channels`, `alerts`, `csv`,
`phantom`, `pcap`, `hex`, `sort`, `batt`, `gatten [n]`,
`blespam [apple|ms|samsung|google|random|stop]`,
`blephantom [on|off|run]` and `reboot`.

The ESP-SDR app opens the same USB serial port and sends `SYNC <nonce>`; the
console passes that line to the SDR responder, which answers with the same
protocol 6 burst commands as the Attaky Core.

## Credits

- BLE spam formats and BLE PHANTOM BadBLE concept adapt Ghost ESP
  (https://github.com/GhostESP-Revival/GhostESP), GPL-3.0; see the source
  headers. For authorized testing only.
- ES8311 driver: Espressif Systems, Apache-2.0 (copied from the Waveshare
  board examples).
- Arduino_GFX (moononournation) and XPowersLib (lewisxhe).
- FreeSans GFX fonts from Adafruit GFX Library (BSD).

## Hardware checks

The firmware was flashed and booted on the watch. Boot logs show the display,
touch, PMU, IMU, microSD and ES8311 setup. Check these on the screen and with
the controls:

- Decoder labels, packet lines and device-list rows in portrait and landscape.
- Footer taps: `DEVICES`, `VISUAL`, the round page button, profile, and `LISTEN`.
- Swipe tune and the up/down controls in Decoder mode.
- BLE packet decode and device list with a local BLE advertiser.
- AM/NFM listen audio volume through the ES8311 codec.
- Low-power watch face, RTC time, and wake on touch/BOOT/PWR.
- BLE PHANTOM pairing/typing and the ESP-SDR USB CDC `SYNC` handshake.
