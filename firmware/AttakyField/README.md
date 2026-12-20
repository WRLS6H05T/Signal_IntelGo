# Signal IntelGo Field (Attaky Cyber Deck Plus)

Firmware for the **Attaky Cyber Deck Plus**: a Core: ESP32 1.0 handheld that
runs the field end of Signal IntelGo. It sweeps Wi-Fi 2.4 GHz and BLE, shows
the findings on the ST7789 240x320 screen, and hands the same transcript to the
Android app and the desktop app over USB or the BLE GATT link.

The build produces **one app-only bin** for the Attaky launcher. Copy it to the
microSD card and install it from the launcher. It is not a merged image: it
starts with the ESP32 app magic `0xE9`, has no bootloader or partition table,
and the launcher writes it to the app partition at `0x10000`. The launcher
repartitions the flash when the app is larger than the current app partition.

## Hardware

| Module | Needed? | What the firmware uses |
|---|---|---|
| **Core: ESP32 1.0** | yes | ESP32-S3-WROOM-1U-N16R8, 16 MB flash, ST7789 240x320 display, FT6636 touch, Core keys, AW9523 LED, BOOT GPIO38 |
| **Expand: Media I/O 1.0** | optional | microSD on FSPI: SCK 5, MISO 7, MOSI 6, CS 8 |
| **Power: Standard Cell 1.0/1.1** | optional | MAX17048 at `0x36` or INA219 at `0x44`; USB runs it without a cell |
| **Control: Gamepad** | optional | TCA9555 at `0x22` and `0x26` |
| **Control: Keyboard** | optional, ignored | it may stay attached; no key on it is read |

Hardware details:

- Display: ST7789 240x320, BGR, SPI SCLK 11, MOSI 13, CS 45, DC 12, RST 10,
  backlight 14. The panel is mounted 180 degrees, so the firmware uses
  TFT_eSPI rotation 3 in landscape and rotation 2 in portrait.
- Touch: FT6636 at `0x38`; reset is AW9523 `0x59` P13. A tap is the press edge.
- Core keys on AW9523 `0x59`: P00 DOWN, P01 LEFT, P02 SELECT, P03 RIGHT,
  P04 UP, P05 L1, P06 R2, P07 POWER. POWER's long press is a hardware switch.
- RGB LED on AW9523 `0x59`: P10 red, P11 green, P12 blue, active low.
- BOOT is GPIO38 and acts as another SELECT/confirm key.
- Every probe is non-blocking at the UI level. A missing optional module
  removes a feature, not a way to navigate.

## Controls

The Signal IntelGo look is the same as the CYD build: rounded panels, header,
filter chips, footer and list style. The selected row has a rounded accent
outline. Touch, Core buttons, BOOT and the Gamepad all work.

| Action | Core / BOOT | Gamepad | Touch |
|---|---|---|---|
| Move selection | D-pad up/down | D-pad up/down | Tap a row |
| Change filter (list/status) | D-pad left/right, or L1 | D-pad left/right, or X | Tap a filter chip |
| Open / confirm | SELECT or BOOT | A | Tap row or primary footer |
| Context action | L1 | X | Tap the footer action |
| Back | R2 | B | Tap BACK |
| Sweep both radios now | POWER, short press | Y or R1 | Tap SCAN |
| Previous page | - | L1 or L2 | Tap PREV |
| Next page | - | R2 | Tap NEXT |

Screen behaviour:

- **List:** up/down selects; SELECT/BOOT/A opens the detail page (or starts a
  sweep when the list is empty); L1/X cycles the filter; R2/B opens settings.
  Gamepad L1/L2 and R2 page the list.
- **Detail:** up/down or left/right moves to the next/previous signal;
  SELECT/BOOT/A opens HUNT; L1/X opens MON for Wi-Fi or ENUM for BLE; R2/B
  returns to the list.
- **Status:** SELECT/BOOT/A sweeps; L1/X opens Tools; left/right changes filter;
  R2/B returns to the list.
- **Settings:** up/left and down/right change the colour theme; SELECT/BOOT/A
  rotates landscape/portrait; L1/X opens Tools; R2/B returns to the list. Touch
  selects a theme tile, orientation button or Tools.
- **Tools:** up/down selects a row; SELECT/BOOT/A or L1/X activates it; left/right
  or Gamepad L1/L2/R2 pages the menu; R2/B goes back. Touch taps a row to
  activate it directly.
- **BLE spam:** up/down selects APPLE, MICROSOFT, SAMSUNG, GOOGLE or RANDOM;
  SELECT/BOOT/A starts the selected mode; L1/X stops; R2/B goes back. Touch
  taps a mode row to start it.
- **Honeypot AP:** SELECT/BOOT/A toggles it; L1/X or left/right cycles the SSID
  or BSSID; up/down cycles the portal title; Gamepad L1/L2/R2 cycle the BSSID.
  Touch the SSID, BSSID or PORTAL line to cycle presets.
- **Packet monitor:** SELECT/BOOT/A starts/stops; L1/X resets counters; R2/B
  goes back.
- **GATT enum:** up/down or left/right pages the text; SELECT/BOOT/A returns to
  the detail page; L1/X returns to the list; R2/B goes back one page.
- **Fox hunt:** SELECT/BOOT/A returns to detail; L1/X resets the peak; R2/B
  returns to the list; the RGB LED shows signal strength (green strong, amber
  medium, red weak).

The footer buttons match the touch targets, so every action on screen also has
a button path.

## Build

```sh
cd firmware/AttakyField
pio run -e attaky_cyberdeck_plus
```

The result is `.pio/build/attaky_cyberdeck_plus/firmware.bin`, an app-only
ESP32-S3 image for the Attaky launcher. The PlatformIO environment uses
`espressif32@8.0.0`, `esp32-s3-devkitc-1`, 16 MB flash, `default_16MB.csv`,
TFT_eSPI 2.5.43 and the ST7789 pin map above.

### Install with the Attaky launcher

1. Copy `firmware.bin` to the microSD card root. It can be renamed, for example
   `SignalIntelGo-Field-1.3.0.bin`.
2. Eject the card safely, insert it into the Cyber Deck Plus and open the
   Attaky launcher.
3. Choose the bin from the launcher's SD file list and install it. The launcher
   measures the app image, selects an app partition (repartitioning when
   needed), writes the bin at `0x10000` and reboots into it.

`firmware/AttakyField` does not write a merged flash image. If a board has no
Attaky bootloader or partition table at all, restore the Attaky image first,
then install this bin from the launcher.

## The phone app

Plug the Core into the phone with a USB-C data cable and open the app's sensor
panel. The banner says `Signal IntelGo sensor field v1.3.0 (Attaky Cyber Deck
Plus, ESP32-S3)`, so the app treats it as a Signal IntelGo sensor and polls the
same verbs it sends a bare C3/C5 sensor:

```
status      banner, counts, modules, battery
gps         "GPS: not detected" (this board has no GNSS)
scanap      a Wi-Fi sweep, printed as AP <mac> RSSI <dbm> CH <n> SSID=<name>
blescan     a BLE sweep, printed as BLE <addr> RSSI <dbm> NAME=<name>
dump        status plus both listings, for a host that wants one copy of everything
stopscan    acknowledged; sweeps are on demand
```

The status page's APP LINK row names the last verb and how long ago it arrived,
so a cable that is carrying data is visible on the device.

## Without a cable: the BLE service

The tool also advertises a GATT service and streams the same transcript there,
so a phone can subscribe instead of plugging in.

```
service         7a1f5e20-3c6b-4a2e-9f1d-5b8c2d4e6f70
characteristic  7a1f5e21-3c6b-4a2e-9f1d-5b8c2d4e6f70  (notify)
```

On subscribe it sends `status`, the AP listing and the BLE listing in 20-byte
notifications, closed by a line reading `END`. The app joins the chunks, splits
on newlines and runs the same `Esp32Console` parser a wired poll uses, so a
sweep heard over the air reaches the drive, map and log unchanged. A new dump
follows every completed sweep; `APP LINK` on the status page shows
`BLE subscribed` while a phone is listening.

The BLE stack is NimBLE through the Arduino BLE library. Scan, GATT
enumeration and BLE spam use the same Arduino BLE API, so the Attaky build has
no Bluedroid dependency.

## Recon tools

Open Tools from the status footer, the settings page or with L1/X. The rows
match the CYD build:

| Row | Tool | What it shows |
|---|---|---|
| 1 | Channels | 2.4 GHz frame rate bars, AP marker, BLE ad count |
| 2 | Probe watch | Clients that sent probe requests, by count and maker |
| 3 | WPS survey | APs with WPS IE, locked/configured state, channel, maker |
| 4 | Security survey | Auth suite, PMF state, WPS state |
| 5 | Alerts | Passive monitors for deauth/beacon flood, evil twin, open bait AP, BLE flood, tool badge, Pwnagotchi and card skimmer |
| 6 | Honeypot AP | Phantom open AP with local captive portal, hit counter, client list |
| 7 | Save CSV | Writes AP, client and BLE tables to microSD (`/wg_recon_aps.csv`, `/wg_recon_clients.csv`, `/wg_recon_ble.csv`) |
| 8 | USB capture | Starts/stops 802.11 radiotap PCAP on USB |
| 9 | Packet monitor | Live management/control/data frames with rate, totals and MACs |
| 10 | BLE spam | Fake Apple, Microsoft, Samsung, Google or random adverts |

BLE spam sends fake non-connectable advertisements with NimBLE advertising.
Packet formats and device lists are adapted from Ghost ESP
(https://github.com/GhostESP-Revival/GhostESP), which ports the Flipper Zero
`ble_spam` app formats by @Willy-JL, @ECTO-1A and @Spooks4576. For authorized
testing only.

## Console

The USB console is 115200 8N1 and keeps the same verbs as the CYD build:
`status`, `gps`, `scanap`, `blescan`, `clientscan`, `dump`, `stopscan`,
`survey`, `security`, `probes`, `channels`, `alerts`, `csv`, `phantom`,
`pcap`, `hex`, `sort`, `batt`, `gatten [n]`, `blespam [apple|ms|samsung|google|random|stop]`
and `reboot`.
