# Signal IntelGo Field (Attaky Mesh Deck Pager 1W 6X)

Firmware for the **Attaky Mesh Deck Pager 1W 6X**: a Core: ESP32 1.0 handheld
with an Expand: LoRa Pager 1W 1.0. It runs the field end of Signal IntelGo. It
sweeps Wi-Fi 2.4 GHz and BLE, shows the findings on the ST7789 240x320 screen,
reads the board's GNSS fix, runs receive-only LoRa RF tools on the E22 radio
(sub-GHz spectrum analyzer, channel activity scan, raw packet capture and signal
meter), and sends the same transcript to the Android app and the desktop app over
the USB console only. The board does not advertise a BLE console service.

The build produces **one app-only bin** for the Attaky launcher. Copy it to the
microSD card and install it from the launcher. It is not a merged image: it
starts with the ESP32 app magic `0xE9`, has no bootloader or partition table,
and the launcher writes it to the app partition at `0x10000`. The launcher
repartitions the flash when the app is larger than the current app partition.

## Hardware

| Module | Needed? | What the firmware uses |
|---|---|---|
| **Core: ESP32 1.0** | yes | ESP32-S3-WROOM-1U-N16R8, 16 MB flash, ST7789 240x320 display, FT6636 touch, Core keys, AW9523 RGB LED |
| **Expand: LoRa Pager 1W 1.0** | yes | microSD on SPI SCK 5, MISO 7, MOSI 6, CS 39; E22-900M30S LoRa radio (SX1262, receive only) on the same SPI lines; passive buzzer on GPIO40; vibration motor on AW9523 `0x59` P14; GNSS ATGM336H-5N31 on UART1 9600 bps (RX 17, TX 18) |
| **Power: 6X Standard Cell 1.0** | powerful use | MAX17048 at `0x36`, 6000 mAh; USB runs it without a cell |
| **Control: Keyboard (Bottom) 1.0** | optional, ignored | it may stay attached; no key on it is read |
| **Control: Gamepad** | not fitted | this build has no Gamepad |

Hardware details, from the Attaky Core: ESP32 1.0, Expand: LoRa Pager 1W 1.0,
Power: 6X Standard Cell 1.0, Control: Keyboard (Bottom) 1.0 datasheets and the
Frame & Connections pin map:

- Display: ST7789 240x320, BGR, SPI SCLK 11, MOSI 13, CS 45, DC 12, RST 10,
  backlight 14. The panel is mounted 180 degrees, so the firmware uses
  TFT_eSPI rotation 3 in landscape and rotation 2 in portrait.
- Touch: FT6636 at `0x38`; reset is AW9523 `0x59` P13. A tap is the press edge.
- Core keys on AW9523 `0x59`: P00 DOWN, P01 LEFT, P02 ENTER/SELECT, P03 RIGHT,
  P04 UP, P05 L1, P06 R1 (top-right shoulder, acts as back), P07 POWER.
  POWER's long press is a hardware switch.
- Keyboard: AW9523 `0x5A` and `0x5B`. It is probed for status only; no key on it
  is read.
- RGB LED on AW9523 `0x59`: P10 red, P11 green, P12 blue, active low.
- Vibration motor on AW9523 `0x59` P14 (module M-BTB15): high = on. It is the
  alert feedback when the alert mode is set to vibration.
- microSD on the Expand LoRa Pager 1W: SPI SCK 5, MISO 7, MOSI 6, CS 39
  (module M-BTB42). The card and the E22-900M30S LoRa radio share these three SPI
  lines; only the chip selects differ (microSD CS 39, E22 NSS GPIO8). At boot the
  E22 is held deselected (NSS high) and in reset (NRST low) so it never drives
  MISO while the card is read. A LoRa tool opens the radio only while its page is
  open, and the radio is put to sleep when you leave the page.
- LoRa radio: E22-900M30S (SX1262), **receive only, it never transmits**. NSS
  GPIO8, NRST GPIO9, BUSY GPIO16, DIO1 GPIO21, RXEN GPIO15. The control pins
  follow the v1.9 wiring: 32 MHz TCXO at 1.8 V on DIO3, DIO2 controls TXEN, RXEN
  on GPIO15, 140 mA current limit and boosted RX gain.
- Buzzer: passive 4 kHz buzzer on GPIO40 (module M-BTB43), driven with PWM for
  the alert beeps and the SDR LISTEN confirmation tone. A passive buzzer makes
  tones only, so SDR LISTEN reports `NO SOUND` instead of playing NFM audio.
- GNSS: ATGM336H-5N31, GPS + BeiDou, NMEA-0183 (GPRMC / GPGGA / GNRMC and the
  BeiDou equivalents) at 9600 bps on UART1: module TXD -> host RX GPIO17
  (M-BTB31), module RXD -> host TX GPIO18 (M-BTB32). A lost module or a fix
  older than 12 s is reported as no fix.
- GPIO38 (BOOT) short press toggles the scan on and off, same as POWER.
- UI and radio are separate tasks: the UI runs on core 1 and the radio task
  runs on core 0. A lock guards the shared signal table.
- Every probe is non-blocking at the UI level. A missing optional module
  removes a feature, not a way to navigate.

## Controls

The Signal IntelGo look is the same as the Cyber Deck Plus build: rounded panels, header,
filter chips, footer and list style. The selected row has a rounded accent
outline. Touch and Core buttons work.

| Action | Core | Touch |
|---|---|---|
| Move selection | D-pad up/down | Tap a row |
| Change filter (list/status) | D-pad left/right, or L1 | Tap a filter chip |
| Open / confirm | SELECT | Tap row or primary footer |
| Context action | L1 | Tap the footer action |
| Back | R1 | Tap BACK |
| Toggle scan on/off | POWER, short press, or BOOT | Tap STOP/SCAN |

Screen behaviour:

- Footer on list: `STOP`/`SCAN`, `PREV`, `NEXT`, `SETUP`.
- Footer on status: `STOP`/`SCAN`, `SETUP`, `TOOLS`, `LIST`.
- The scan button is an on/off toggle. `STOP` means scanning is on: tap it to
  stop the current sweep and turn scanning off. `SCAN` means scanning is off:
  tap it to turn scanning on and start a sweep. When scanning is on, the board
  repeats sweeps while the screen is not busy with a tool. The same toggle is
  on the status, settings and channels footers.
- **List:** up/down selects; SELECT opens the detail page (or starts a
  sweep when the list is empty); L1 cycles the filter; R1 opens settings.
- While a sweep is running, the List page holds its rows until the sweep
  finishes, so signals do not jump while you read the list. The Status page
  still updates during a sweep.
- **Detail:** up/down or left/right moves to the next/previous signal;
  SELECT opens HUNT; L1 opens MON for Wi-Fi or ENUM for BLE; R1
  returns to the list. On an AP detail page, tap `SCAN CLIENTS` at the top to
  start a Wi-Fi client scan at once and open the WIFI CLIENTS list. New clients
  then appear in WIFI CLIENTS and under the AP in the AP filter.
- The list keeps one row per MAC. A repeated MAC is merged, not shown twice,
  and an AP wins over a client or BLE row with the same MAC. Each scan removes
  rows of that type that the scan did not hear, so a signal disappears after
  it is gone.
- **Status:** SELECT sweeps; L1 opens Tools; left/right changes filter;
  R1 returns to the list. The status page also shows the board name and the
  GNSS fix (`3D fix 9 sat` or `no fix`).
- **Settings:** up/left and down/right change the colour theme; SELECT
  rotates landscape/portrait; L1 opens Tools; R1 returns to the list. Touch
  selects a theme tile, orientation button, Shell Text button, sound level or
  Tools. **Classic** uses a blue header and blue footer buttons with a green
  centre and blue letters. **Terminal** is a shell look with a `$` prompt,
  bracketed footer keys and green-on-black text. Tap **SHELL TEXT** to edit the
  terminal prompt text (20 characters, saved on the board).
- **Tools:** up/down selects a row; SELECT or L1 activates it; left/right
  pages the menu; R1 goes back. Touch taps a row to activate it directly.
- **BLE spam:** up/down selects APPLE, MICROSOFT, SAMSUNG, GOOGLE or RANDOM;
  SELECT starts the selected mode; L1 stops; R1 goes back. Touch
  taps a mode row to start it.
- **Honeypot AP:** SELECT toggles it; L1 or left/right cycles the SSID
  or BSSID; up/down cycles the portal title. Touch the SSID, BSSID or PORTAL
  line to cycle presets.
- **Packet monitor:** SELECT starts/stops; L1 resets counters; R1
  goes back.
- **GATT enum:** tap `ENUM` on a BLE signal. The board stops any running scan
  at once, including a BLE scan, so the radio is free for the GATT connection.
  The scan stays stopped while the GATT screen is open and resumes after `BACK`
  or `LIST` if the scan toggle is on. The board connects, starts service
  discovery, and lists services, characteristics (with `R` when readable and
  `*` when writable), descriptor UUIDs, and hex values for readable
  characteristics. The timeout message appears only when discovery fails or
  returns no services. up/down or left/right pages the text; SELECT
  returns to the detail page; L1 returns to the list; R1 goes back one page.
- **Fox hunt:** tap `HUNT` on a selected signal. The full sweep stops at once
  and the board repeats sweeps for that signal only. SELECT returns to
  detail; L1 resets the peak; R1 returns to the list. If the scan toggle is
  off, tap `SCAN` on this screen for one target sweep. The RGB LED shows signal
  strength (green strong, amber medium, red weak).

The footer buttons match the touch targets, so every action on screen also has
a button path.

## GNSS

The Expand LoRa Pager 1W has an ATGM336H-5N31 receiver (GPS + BeiDou). The board
listens to its NMEA sentences on UART1 and reports the fix on the `gps` verb,
in `status`, and on the status page:

```
GPS: 3D fix, Sats: 9, HDOP: 0.88
Lat: 51.507400
Lon: -0.127800
Alt: 32
```

With no fix it prints `GPS: no fix, Sats: 0, HDOP: 0.00`. Use the module outdoors
with a clear view of the sky. A cold start takes a little while.

## LoRa RF tools

Tools row **LORA TOOLS** opens four receive-only sub-GHz tools for the
E22-900M30S. All four cover 850-930 MHz. While a LoRa tool page is open, the
Wi-Fi/BLE radio task is parked and scanning and BLE stop; they return when you
leave the page. The E22 shares its SPI bus with the microSD, so the tool takes
the bus after the card is closed. Nothing here transmits.

- **SPECTRUM:** a live 850-930 MHz spectrum analyzer. It sweeps 128 bins and
  draws the trace (green) with peak hold (amber). The dB axis runs from -40 to
  -120 dBm. The info line shows the peak level and frequency, the average noise
  level and `HOLD`/`LIVE`. Tap the chart to set a marker line: its level and
  frequency replace the peak readout; tap the same bin again to clear it.
  Footer **SPAN 80M** cycles the span through 80, 40, 16 and 4 MHz. Footer
  **HOLD/LIVE** (or SELECT/POWER) pauses the sweep. Core left/right or a
  horizontal swipe moves the centre frequency by 1/16 of the span; up/down
  changes the span.
- **ACTIVITY:** a channel activity scan with LoRa CAD (preamble detect). Each
  channel bar grows with the number of hits since the scan started; the channel
  being scanned has an accent underline. Two bands: **868** (863.0-869.75 MHz,
  28 channels at 250 kHz) and **915** (902.0-927.2 MHz, 64 channels at 400 kHz).
  Three detector presets: SF7 BW125, SF10 BW125 and SF11 BW250. Footer **BAND**
  and **SF** cycle them, **RESET** clears the counters (also SELECT/L1).
- **CAPTURE:** a raw LoRa packet monitor. Eight presets cover common EU868 and
  US915 settings (frequency, spreading factor, bandwidth, coding rate). Footer
  **PRESET** cycles the preset and **SYNC** cycles the sync word (private 0x12,
  public 0x34, Meshtastic 0x2B). CRC check is off, so frames are shown even when
  their CRC does not match. The page shows the newest frame: sequence number,
  RSSI, SNR, length, hex payload (up to 40 bytes) and ASCII, then the last 8
  frames as a recent list. Footer **CLEAR** (or SELECT/L1) empties the list.
- **METER:** a live RSSI meter on one frequency. The large number is the
  smoothed level; the bar spans -120 to -40 dBm with an amber peak marker. The
  line below shows peak, average and minimum. Core left/right or a horizontal
  swipe steps 100 kHz; up/down steps 1 MHz. Footer **RESET** (or SELECT/L1)
  clears the peak, average and minimum.

On every LoRa tool page: **MAIN** returns to the LORA TOOLS menu and puts the
radio to sleep; R1 does the same. POWER runs the page's reset/hold action.

## Games

Tools row **ARCADE** opens two games: **GHOAZE** and **NEON RAID**. Up/down
selects a game; PLAY or SELECT starts it; R1 goes back. Both games
save their high score in flash.

- **GHOAZE** is the cyber server-room maze. Swipe or tap a direction to steer,
  eat data bits and hack all 3 PCs. Each maze has 6 rooms filled with server
  racks. The game has 4 maze layouts that rotate per run. After all 3 PCs
  are hacked, the PCs scramble to new corners, the map stays the same, the
  player keeps their position and new files fill the maze.
- **NEON RAID** is a hacker space shooter. Drag left/right or hold left/right
  to move the ship (the keys repeat while held). Tap the screen or press SELECT
  or POWER to fire packets. Clear each wave to score. R1 goes back to Tools.
  - **Wave size:** wave 1 has 2 enemy rows (10 enemies), wave 2 has 3 rows
    (15 enemies), and later waves fill all 4 rows. Enemy fire also starts
    slow and speeds up with each wave.
  - **Standard swarm:** Packet Sniffers (ping bots) are small, fast and dive
    erratically. Spambots fire a steady vertical stream of junk pop-ups.
    Trojan Horses look like data packets or power-up cells and split into two
    small threats when shot.
  - **Heavy units:** Ransomware Nodes take two hits and switch from green to
    flashing red with faster aimed attacks. Phishing Hooks drop a tether beam
    that pulls the ship up: move out of the beam, shoot the beam or destroy
    the host to break free. Logic Bombs do not fire, but explode in a wide
    shockwave when their timer bar runs out.
  - **Power-ups:** Ransomware Nodes, Phishing Hooks and Trojan Horses can drop
    a falling capsule. Collect it with the ship: amber = rapid fire, cyan =
    spread shot, green = extra root. Each lasts 9 seconds or adds a life.
  - **DDoS Swarm:** every third wave is a challenge with 36 tiny harmless bots
    flying in ring, diamond and star patterns. Shoot all 36 before they leave
    the screen for a large bandwidth score bonus.

Both games stop the radio while they run.

## Build

```sh
cd firmware/AttakyPagerField
pio run -e attaky_mesh_pager_1w_6x
```

The result is `.pio/build/attaky_mesh_pager_1w_6x/firmware.bin`, an app-only
ESP32-S3 image for the Attaky launcher. The PlatformIO environment uses
`espressif32@8.0.0`, `esp32-s3-devkitc-1`, 16 MB flash, `default_16MB.csv`,
TFT_eSPI 2.5.43, RadioLib 7.6.0 and the ST7789 pin map above.

### Install with the Attaky launcher

1. Copy `firmware.bin` to the microSD card root. It can be renamed, for example
   `SignalIntelGo-Field-1.6.0.bin`.
2. Eject the card safely, insert it into the Mesh Deck Pager 1W 6X and open the
   Attaky launcher.
3. Choose the bin from the launcher's SD file list and install it. The launcher
   measures the app image, selects an app partition (repartitioning when
   needed), writes the bin at `0x10000` and reboots into it.

`firmware/AttakyPagerField` does not write a merged flash image. If a board has no
Attaky bootloader or partition table at all, restore the Attaky image first,
then install this bin from the launcher.

## The phone app

Plug the Core into the phone with a USB-C data cable and open the app's sensor
panel. The banner says `Signal IntelGo sensor field v1.6.0 (Attaky Mesh Deck
Pager 1W 6X, ESP32-S3)`, so the app treats it as an Attaky sensor and polls the
same verbs it sends a bare C3/C5 sensor:

```
status      banner, counts, modules, GPS fix, battery
gps         GNSS fix report; with a fix: GPS line plus Lat, Lon and Alt
scanap      a Wi-Fi sweep, printed as AP <mac> RSSI <dbm> CH <n> SSID=<name>
blescan     a BLE sweep, printed as BLE <addr> RSSI <dbm> NAME=<name>
dump        status plus both listings, for a host that wants one copy of everything
stopscan    acknowledged; sweeps are on demand
```

The status page's APP LINK row names the last verb and how long ago it arrived,
so a cable that is carrying data is visible on the device.

## USB only

The link to the Android app and the desktop app is USB only. The board does
not advertise a BLE console service, and the app does not scan for one. The
status page's APP LINK row shows the last USB verb and how long ago it arrived.

The BLE stack is NimBLE through the Arduino BLE library. The board still uses
BLE for scans, GATT enumeration, BLE spam and BLE Phantom, but those features
never share the console transcript with the app. This build has no Bluedroid
dependency.

## ESP-SDR receiver

The Attaky Core also runs as a receive-only ESP-SDR for the app's SDR switch,
over the same CH340X USB cable. Selecting ESP-SDR in the Tools list stops every
Wi-Fi/BLE scan and monitor, deinitialises BLE, and shows a local live 2.4 GHz
spectrum and waterfall on the screen. ESP-SDR is the first row in the Tools
list. Its page is full screen with no app header. The screen uses the same
16 MS/s raw IQ path as the SDR app, with a 1024-point FFT and 256 waterfall
columns. The spectrum, frequency axis and waterfall match the ESP-WebSDR page
(`https://espargos.net/espsdr/app/`): newest row on top, peak per display
column, low RF on the left, the website blue / cyan / green / yellow / orange /
cream palette on `#11191e`, a green trace with gradient fill on `#182126`, a
1-2-5 frequency axis with an orange centre marker, and an auto floor/range that
follows the 20th percentile noise level and the strongest bin. The frequency
display and listen demodulation use standard I/Q orientation (raw Q negated),
so signals above the tuned frequency appear on the right. The spectrum is
pushed in 16-row strips with the shared strip buffer and the waterfall is
updated in place without clearing it first, so the SDR page does not flash
on each update and the SDR keeps enough free heap for capture.

Local controls:

- **Tune:** tap the spectrum or waterfall to retune to the nearest whole MHz
  (2300..2600 MHz), or swipe left/right to step 1 MHz per swipe. Core
  up/down and left/right also step by 1 MHz. Up and right add 1 MHz;
  down and left subtract 1 MHz.
- **Zoom:** only the footer **Z 16M** button cycles the displayed span through
  16, 8, 4 and 2 MHz and crops/zooms the same live spectrum and waterfall around
  the tuned frequency. The RF capture span stays 16 MS/s.
- **Battery:** the SDR header shows a battery icon and percent on the top right,
  next to the tuned frequency. The status line (`LIVE`/`HOLD`/`AUDIO`) sits
  under it.
- **HOLD/RUN:** there are no control buttons above the SDR chart. Press the Core
  **SELECT/ENTER** button (P02) to pause or resume the waterfall.
- **Sound:** the shared sound setting is in Settings. Tap the **SND** button to
  cycle `SND OFF` and `SND 10%` through `SND 100%` in 10 % steps (default 70 %).
  The setting is saved and applies to alert beeps.
- **Listen:** the Expand LoRa Pager 1W has a passive buzzer on GPIO40, not a
  speaker amplifier, so NFM audio cannot be streamed. Footer **LISTEN** plays a
  short 80 ms 1 kHz buzzer confirmation and the page shows `NO SOUND`; the
  spectrum and waterfall keep running.
- **MAIN UI:** returns to Signal IntelGo and restores scanning and BLE.

Core keys on this page: up/down and left/right tune, SELECT or L1 HOLD/RUN,
POWER scan, R1 goes to MAIN UI. Zoom is the footer button. Alert hits make a
short two-tone buzzer beep when the sound setting is not OFF, or pulse the
vibration motor when the alert mode is set to vibration.
Scanning and BLE return when MAIN UI is pressed. The normal sensor console is
115200 8N1; when the SDR app opens the bridge at 2 Mbaud and sends
`\nSYNC <nonce>`, the console RX edge detector switches UART0 to 2 Mbaud before
the `SYNC` bytes arrive. The firmware answers the ESP-SDR protocol 6 subset used
on a USB-UART bridge:

```
INFO        -> S3SDR 6 burst 16380
CAPS        -> CAPS UARTBAUD RXLIMITS TUNEEXT RX16 IQ8
TRANSPORT?  -> TRANSPORT UART 2000000
RANGE?      -> RANGE 2300 2600 1
LIMITS?     -> 16 MS/s, 8-bit IQ
FREQ <MHz>  -> OK (2300..2600 MHz, exact Wi-Fi channels use the calibrated path)
CAP16 <n> 6 -> DATA <n> <crc32> <us> + n*2 bytes of packed signed 8-bit (I,Q)
RELEASE     -> OK (also returns after 3.5 s of silence)
```

Radio and memory safety for the raw receiver:

- Every radio user is stopped first: sweeps, packet monitor, USB pcap/hex
  capture, BLE spam, honeypot and BLE GATT client. NimBLE is deinitialised and
  Wi-Fi is parked promiscuous with no callback before the MAC capture starts.
- The capture uses only SRAM bank 1 (`0x3FCC0000..0x3FCD0000`). It is reserved
  from the heap at link time, so no heap, stack or static data shares it.
- The RF capture does not change board GPIOs. Display (11/12/13/14/45/10),
  microSD (5/6/7/39), I2C (1/2), BOOT (38), GNSS (17/18) and UART0 (43/44, RX
  edge interrupt only) stay with their owners. The buzzer PWM is on GPIO40 and
  the vibration motor is on the AW9523 expander. The S3's internal RF path is
  used and no external RF pin is driven.
- The raw receiver is RX only; no TX path is enabled. The E22 LoRa module is
  not used while the SDR runs and stays asleep. When the SDR app closes, or after
  3.5 s of silence, the firmware restores 115200 and reinitialises BLE and Wi-Fi
  for the sensor console and screen.

The request/response framing and byte packing follow the open-source ESP-SDR
protocol (ESPARGOS/esp-sdr, GPL-3.0-or-later).

## Recon tools

Open Tools from the status footer, the settings page or with L1. ESP-SDR is
row 1, followed by the CYD tools. Row 19 is **ARCADE** and row 20 is **LORA
TOOLS**:

| Row | Tool | What it shows |
|---|---|---|
| 1 | ESP-SDR | Full-screen receive-only 2.4 GHz waterfall with tap/step tuning, 16/8/4/2 MHz zoom, Core SELECT HOLD/RUN, buzzer feedback and MAIN UI |
| 2 | Channels | 2.4 GHz frame rate bars, AP marker, BLE ad count |
| 3 | Probe watch | Clients that sent probe requests, by count and maker |
| 4 | WPS survey | APs with WPS IE, locked/configured state, channel, maker |
| 5 | Security survey | Auth suite, PMF state, WPS state |
| 6 | Alerts | Passive monitors for deauth/beacon flood, evil twin, open bait AP, BLE flood, tool badge, Pwnagotchi and card skimmer |
| 7 | Honeypot AP | Phantom open AP with local captive portal, hit counter, client list |
| 8 | Save CSV | Writes AP, client and BLE tables to microSD (`/wg_recon_aps.csv`, `/wg_recon_clients.csv`, `/wg_recon_ble.csv`) |
| 9 | USB capture | Starts/stops 802.11 radiotap PCAP on USB |
| 10 | Packet monitor | Live management/control/data frames with rate, totals and MACs |
| 11 | BLE spam | Fake Apple, Microsoft, Samsung, Google or random adverts |
| 12 | BLE watch | BLE devices sorted by RSSI with name, MAC, maker, link flag and sighting count |
| 13 | Hidden APs | Hidden SSID access points with BSSID, channel, maker and RSSI |
| 14 | Wi-Fi clients | Wi-Fi client devices from probe/data frames: MAC, maker, channel, probes, frames, parent AP and RSSI; runs a client scan on open |
| 15 | Open Wi-Fi | Open, WEP and OWE access points sorted weakest first: SSID, BSSID, channel, suite, maker and RSSI |
| 16 | SSID twins | One SSID heard on several BSSIDs, grouped by SSID: possible evil twin candidates |
| 17 | BLE phantom | Ghost ESP BadBLE-style BLE HID keyboard named `BLE PHANTOM`: pair, then run DuckyScript from SD or the built-in demo |
| 19 | Arcade | GHOAZE and NEON RAID games with saved high scores |
| 20 | LoRa tools | Receive-only E22 tools: SPECTRUM, ACTIVITY, CAPTURE and METER |

BLE spam sends fake non-connectable advertisements with NimBLE advertising.
Packet formats and device lists are adapted from Ghost ESP
(https://github.com/GhostESP-Revival/GhostESP), which ports the Flipper Zero
`ble_spam` app formats by @Willy-JL, @ECTO-1A and @Spooks4576. For authorized
testing only.

BLE Phantom adapts the Ghost ESP BadBLE HID keyboard idea. It advertises as
`BLE PHANTOM`, uses Just Works pairing, then runs DuckyScript as BLE HID
keystrokes. Put a script at `/blephantom.txt`, `/badble.txt` or the first
`.txt` file in `/badble` on microSD. Without a card it runs a small built-in
demo script. Credit to Ghost ESP (`main/managers/badble_manager.c`).

## Console

The USB console is 115200 8N1 and keeps the same verbs as the CYD build:
`status`, `gps`, `scanap`, `blescan`, `clientscan`, `dump`, `stopscan`,
`survey`, `security`, `probes`, `channels`, `alerts`, `csv`, `phantom`,
`pcap`, `hex`, `sort`, `batt`, `gatten [n]`, `blespam [apple|ms|samsung|google|random|stop]`,
`blephantom [on|off|run]` and `reboot`.
