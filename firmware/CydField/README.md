# Signal IntelGo Field (Freenove CYD 2.8, FNK0103)

Firmware for the Freenove ESP32 Display 2.8 (FNK0103, classic ESP32-WROOM-32E).
It sweeps Wi-Fi 2.4 GHz and BLE, shows the findings on the 320x240 touch
screen, and sends the same transcript to the Android app and the desktop app.

## Board variants

Both 2.8-inch FNK0103 variants are 240x320, BGR, no inversion, with an XPT2046
resistive touch controller.

| Variant | Display driver | PlatformIO env |
| --- | --- | --- |
| **FNK0103F** | ILI9341 | `freenove_cyd_2_8` (default) |
| **FNK0103B** | ST7789 | `freenove_cyd_2_8_st7789` |

If the screen is blank or white after flashing, build and flash the other env.
The display pins, setup values and touch calibration come from Freenove's
`Freenove_ESP32_Display` documentation and board support files.

## Touch controls

- Tap a filter chip: ALL / AP / BLE. The AP chip shows access points and clients.
- Tap a list row: open its detail page.
- While a sweep runs, the signal list holds its rows. It refreshes when the
  sweep ends or when the screen changes.
- Footer on list: `STOP`/`SCAN`, `PREV`, `NEXT`, `SETUP`.
- Footer on status: `STOP`/`SCAN`, `SETUP`, `TOOLS`, `LIST`.
- The scan button is an on/off toggle. `STOP` means scanning is on: tap it to
  stop the current sweep and turn scanning off. `SCAN` means scanning is off:
  tap it to turn scanning on and start a sweep. When scanning is on, the board
  repeats sweeps while the screen is not busy with a tool. The same toggle is
  on the status, settings and channels footers.
- Footer on detail: `PREV`, `NEXT`, `LIST`, `HUNT`; Wi-Fi signals add `MON`, BLE
  signals add `ENUM`.
- GATT enum: tap `ENUM` on a BLE signal. The board stops any running scan at
  once, including a BLE scan, so the radio is free for the GATT connection. The
  scan stays stopped while the GATT screen is open and resumes after `BACK` or
  `LIST` if the scan toggle is on. The board connects and lists services,
  characteristics (with `R` when readable and `*` when writable), descriptor
  UUIDs, and hex values for readable characteristics. If service discovery
  times out or returns no services, the board tries the local GATT cache and
  lists raw cache entries with handles and UUIDs (`S` service, `C`
  characteristic, `D` descriptor, `I` included service). Footer: `BACK`, `PREV`,
  `NEXT`, `LIST`.
- BLE detail shows `connectable` or `adv only`. Advertising-only devices do not
  accept a GATT link, so ENUM shows a note instead of trying to connect.
- On an AP detail page, tap `SCAN CLIENTS` at the top to start a Wi-Fi client
  scan at once. New clients then appear under the AP in the AP filter.
- The list keeps one row per MAC. A repeated MAC is merged, not shown twice.
  Only a different MAC makes a separate row. Each scan removes rows of that
  type that the scan did not hear, so a signal disappears after it is gone.
- AP client rows prefer the DHCP hostname as their title. The DHCP fingerprint
  box shows the device type derived from DHCP options 12/81 (hostname), 55
  (parameter request list) and 60 (vendor class). The detail page also shows the
  client IPv4 address when seen, a `MAC random (per-network)` or `MAC public`
  label, connection stats (AP, channel, age, last seen, probes) and observed
  data traffic (`tx` client to AP, `rx` AP to client, frames and bytes). DHCP is
  decoded only from unprotected data frames, such as on an open network or
  while the honeypot AP is on. WPA/WPA2/WPA3 traffic stays encrypted.
- Selecting an AP client shows the DHCP fingerprint and connection/traffic
  stats on the detail page. The console `clientscan` and `probes` verbs add
  `HOSTNAME=`, `DHCP=`, `FP=`, `VENDOR=`, `IP=`, `MAC=` and traffic fields to the
  client listing.
- Fox hunt: tap `HUNT` on a selected signal. The full sweep stops at once and
  the board repeats sweeps for that signal only. It shows live RSSI, trend
  (HOTTER/COLDER/STEADY), peak and a meter. If the scan toggle is off, tap
  `SCAN` on this screen for one target sweep. The RGB LED shows strength: green
  strong, amber medium, red weak. Footer: `BACK`, `LIST`, `RESET` (peak), `SCAN`.
- Wi-Fi client scan: every normal sweep also listens on Wi-Fi channels 1-13
  for probe requests and data frames and lists client MACs with a green `C`
  icon. The console verb `clientscan` prints the same client list.
- AP filter lists each access point with its known clients below it. Clients
  with no known access point go at the bottom. The ALL view also puts clients
  with no known access point at the bottom.
- Footer on settings: `STOP`/`SCAN`, `LIST`, `STATUS`, `ROTATE`.
- Settings page: color theme, landscape/portrait orientation and a `TOOLS >`
  button, saved in flash.
  Themes: CLASSIC, AMBER, GREEN, VIOLET, WATERMELON, BUBBLEGUM, ICE and FIRE.
- RGB LED: smooth blue-to-green fade while a sweep runs. On the list, the AP
  chip sets steady green and the BLE chip sets steady blue. Fox hunt strength
  keeps priority.
- BOOT button (GPIO 0): start or stop scanning on the normal screens. On the
  SDR page it toggles `HOLD`/`LIVE`. In a game it returns to Tools.
- Footer buttons match the top filter chips: both use the same height, corner
  radius, text size and gap. The header loading bar fills the full header width
  while a sweep runs.

## Recon tools

Tap `TOOLS` on the status footer or `TOOLS >` on the settings page to open the
tool menu. The Signal IntelGo rounded panels, header, footer and list style stay
the same.

| Row | Tool | What it shows | Footer |
| --- | --- | --- | --- |
| 1 | Channels | 2.4 GHz frame rate bars, AP marker, BLE ad count | `BACK`, `STOP`/`SCAN`, `STATUS`, `LIST` |
| 2 | Probe watch | Clients that sent probe requests, by count and maker | `BACK`, `PREV`, `NEXT`, `LIST` |
| 3 | WPS survey | APs with WPS IE, locked/configured state, channel, maker | `BACK`, `PREV`, `NEXT`, `LIST` |
| 4 | Security survey | Auth suite, PMF (off/cap/req), WPS, weak-first sort | `BACK`, `PREV`, `NEXT`, `LIST` |
| 5 | Alerts | Passive monitors: deauth flood, beacon flood, evil twin, open bait AP, BLE flood, tool badge, Pwnagotchi, card skimmer | `BACK`, `PREV`, `NEXT`, `LIST` |
| 6 | Honeypot AP | Phantom open bait AP with a local captive portal, hit counter, client list and editable SSID/BSSID/title | `BACK`, `ON`/`OFF`, `SAVE`, `LIST` |
| 7 | Save CSV | Writes AP, client and BLE tables to microSD | same menu |
| 8 | USB capture | Starts/stops 802.11 radiotap PCAP streaming on USB | same menu |
| 9 | Packet monitor | Live 802.11 frames: rate, totals by type, channel, RSSI, length and MACs | `BACK`, `START`/`STOP`, `RESET`, `LIST` |
| 10 | BLE spam | Fake Apple, Microsoft, Samsung, Google or random BLE adverts | `BACK`, `STOP`, `RANDOM`, `LIST` |

Tools notes:

- Anomaly alerts are passive heuristics from captured 802.11 and BLE frames.
  A new alert flashes the RGB LED red for 1.5 seconds.
- Honeypot AP is the Phantom open-network honeypot. It uses a bait SSID and a
  locally-administered BSSID. While it is on, `HIT n` shows in the top bar.
- Tap the SSID, BSSID or PORTAL line on the Honeypot screen to cycle presets.
  Presets are saved in NVS. The USB console can set any text:
  `phantom name X`, `phantom bssid X`, `phantom title X`, `phantom body X`.
- The captive portal page is local. A file at `/wg_portal.html` on the microSD
  card overrides the built-in page. Nothing a client sends is read or logged.
- CSV files on the microSD card: `/wg_recon_aps.csv`, `/wg_recon_clients.csv`,
  `/wg_recon_ble.csv`. BLE CSV includes vendor, connectable and seen fields.
  Public BLE addresses use the MAC maker lookup like APs.
- PCAP mode hops channels 1-13 and streams radiotap records on USB. Custom
  pcap capture is on the USB serial port, not on the screen.
- Packet Monitor runs on the screen only. From the Tools row it hops channels
  1-13 and shows all newest management (M), control (C) and data (D) frames
  with transmitter and receiver MACs. From a Wi-Fi signal detail page, tap `MON`
  to lock to that signal's channel and show only frames where its MAC is the
  transmitter, receiver or BSSID. `BACK` returns to the detail page. Tap `STOP`
  and `START` to pause or restart.
- BLE spam sends fake non-connectable advertisements. Tap a mode row (APPLE,
  MICROSOFT, SAMSUNG, GOOGLE, RANDOM) to start it, or `STOP` to end it. The
  screen shows the active mode and the packet count. Starting a scan, a GATT
  enumeration or the USB capture stops the spam. For authorized testing only.
  The spam packet formats and device lists are adapted from Ghost ESP
  (https://github.com/GhostESP-Revival/GhostESP), which ports the Flipper Zero
  ble_spam app formats by @Willy-JL, @ECTO-1A and @Spooks4576. Credit to
  Ghost ESP and those authors.

## Games

Tools row **GAMES** opens two games: **GHOAZE** and **NEON RAID**. Tap a game
row to select and start it. Footer `PLAY` starts the selected game and `BACK`
returns to Tools.

- **GHOAZE** is the cyber maze. Swipe or tap a direction to steer.
- **NEON RAID** is a hacker space shooter. Drag left or right to move the ship.
  Tap the screen to fire packets. BOOT returns to Tools.

Both games stop the radio while they run and draw full screen with the header
and footer hidden.

## ESP-SDR receiver

Tools row **ESP-SDR** is the first row. It stops every scan and monitor and
shows a full-screen receive-only 2.4 GHz spectrum and waterfall.

- Tap the spectrum or waterfall to tune to that frequency.
- Swipe left or right to tune 1 MHz per swipe.
- Footer `MAIN` returns to the list. The `Z` button changes the span
  (16, 8, 4 or 2 MHz).
- BOOT toggles `HOLD` and `LIVE`.
- The header shows the frequency and the battery icon with percent on the top
  row. `LIVE` or `HOLD` and the span sit on the second row.

## Build and flash

Every Signal IntelGo build release carries `Signal_IntelGo-CYD-<version>.zip`
beside the APK and the desktop installers. It contains both display variants
(`freenove_cyd_2_8/` for ILI9341 and `freenove_cyd_2_8_st7789/` for ST7789),
each with `bootloader.bin`, `partitions.bin` and `firmware.bin`, plus
`FLASH.txt` with the esptool offsets.

From source:

```sh
pio run -e freenove_cyd_2_8 -t upload --upload-port COM8
```

Or write the three classic-ESP32 images with esptool:

```sh
pio run -e freenove_cyd_2_8
python -m esptool --chip esp32 -p COM8 -b 460800 write_flash \
  0x1000  .pio/build/freenove_cyd_2_8/bootloader.bin \
  0x8000  .pio/build/freenove_cyd_2_8/partitions.bin \
  0x10000 .pio/build/freenove_cyd_2_8/firmware.bin
```

For the ST7789 variant, use `-e freenove_cyd_2_8_st7789` and the matching
build folder. The partition table is `huge_app.csv` (3 MB app), because Wi-Fi,
BLE, the screen and the console do not fit the default 1.2 MB OTA slot.
Flashing erases the board's current firmware. A full 4 MB backup of the
stock firmware was made before flashing; keep it if you want the miner back.

## App and desktop connection

Plug the board into the phone or computer with a USB data cable. The console
runs at **115200 8N1** on the CH340 USB-serial bridge. Both apps recognise the
banner `Signal IntelGo sensor field` and send their normal sensor verbs:

```
status      banner, counts, board, link, battery
gps         "GPS: not detected" (this board has no GNSS)
scanap      AP <mac> RSSI <dbm> CH <n> SSID=<name>
clientscan  CLIENT <mac> RSSI <dbm> CH <n> [AP=<name>]
blescan     BLE <addr> RSSI <dbm> NAME=<name>
stopscan    acknowledged; sweeps are on demand
dump        status plus AP, client and BLE listings, closed by END
```

The app polls `status`, `gps`, `scanap`, `blescan`; the desktop SensorHost
uses the same parser and verbs. These new console verbs add the recon tools:

```
survey / security        AP auth, AKM suite, PMF bits, WPS bits
probes                   probe watch clients
channels                 channel frame rates, AP count, BLE ads
alerts                   anomaly monitor counters
csv                      save AP/client/BLE CSV to microSD
phantom on|off|name X|bssid X|title X|body X   honeypot AP and portal
pcap on|off              radiotap pcap stream on USB
hex on|off               text hex stream on USB
sort [0-3]               sort: 0 RSSI, 1 first heard, 2 channel, 3 busy
batt                     battery percent and voltage
dump                     adds client listing to the dump
gatten [n]               BLE GATT enumeration
blespam apple|ms|samsung|google|random|stop   fake BLE advert spam
reboot                   restart
```

The link to both the Android app and the desktop app is USB only. BLE is used
for scanning nearby devices, GATT enumeration and, when started by hand, the
BLE spam advertiser. The board does not advertise a BLE GATT service. The
header and the status page show `USB` after a cable poll.
