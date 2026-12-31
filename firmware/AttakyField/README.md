# Signal IntelGo Field (Attaky Cyber Deck Plus)

Firmware for the **Attaky Cyber Deck Plus**: a Core: ESP32 1.0 handheld that
runs the field end of Signal IntelGo. It sweeps Wi-Fi 2.4 GHz and BLE, shows
the findings on the ST7789 240x320 screen, and sends the same transcript to the
Android app and the desktop app over the USB console only. The board does not
advertise a BLE console service.

The build produces **one app-only bin** for the Attaky launcher. Copy it to the
microSD card and install it from the launcher. It is not a merged image: it
starts with the ESP32 app magic `0xE9`, has no bootloader or partition table,
and the launcher writes it to the app partition at `0x10000`. The launcher
repartitions the flash when the app is larger than the current app partition.

For USB flashing, use the merged image in `firmware/releases`:
`SignalIntelGo-Attaky-CyberDeck-Plus-<version>-merged.bin`, written at `0x0`.
It carries the Attaky launcher bootloader, a partition table with a 4 MB app
slot (the stock Attaky table gives the app only 1.5 MB) and the same app at
`0x10000`. That is the image for the Attaky store, the browser flasher and
esptool.

## Hardware

| Module | Needed? | What the firmware uses |
|---|---|---|
| **Core: ESP32 1.0** | yes | ESP32-S3-WROOM-1U-N16R8, 16 MB flash, ST7789 240x320 display, FT6636 touch, Core keys, AW9523 LED |
| **Expand: Media I/O 1.0** | optional | microSD on FSPI: SCK 5, MISO 7, MOSI 6, CS 8; NS4168 speaker amp on I2S: BCLK 17, WS/LRCLK 21, SDATA 18 |
| **Power: Standard Cell 1.0/1.1** | optional | MAX17048 at `0x36` or INA219 at `0x44`; USB runs it without a cell |
| **Control: Gamepad** | optional | TCA9555 at `0x22` and `0x26` |
| **Control: Keyboard** | optional, ignored | it may stay attached; no key on it is read |

Hardware details:

- Display: ST7789 240x320, BGR, SPI SCLK 11, MOSI 13, CS 45, DC 12, RST 10,
  backlight 14. The panel is mounted 180 degrees, so the firmware uses
  TFT_eSPI rotation 3 in landscape and rotation 2 in portrait.
- Touch: FT6636 at `0x38`; reset is AW9523 `0x59` P13. A tap is the press edge.
- Core keys on AW9523 `0x59`: P00 DOWN, P01 LEFT, P02 ENTER/SELECT, P03 RIGHT,
  P04 UP, P05 L1, P06 R1 (top-right shoulder, acts as back), P07 POWER.
  POWER's long press is a hardware switch.
- Gamepad keys on TCA9555: left `0x22` P00 FN_L1, P01 FN_L2, P02 DOWN,
  P03 RIGHT, P04 LEFT, P05 UP, P06 L1, P07 L2; right `0x26` P00 R2, P01 R1,
  P02 X, P03 A, P04 B, P05 Y, P06 FN_R2, P07 FN_R1. All keys are active low.
- RGB LED on AW9523 `0x59`: P10 red, P11 green, P12 blue, active low.
- GPIO38 (BOOT) short press toggles the scan on and off, same as POWER.
- UI and radio are separate tasks: the UI runs on core 1 and the radio task
  runs on core 0. A lock guards the shared signal table.
- Every probe is non-blocking at the UI level. A missing optional module
  removes a feature, not a way to navigate.

## Controls

The Signal IntelGo look is the same as the CYD build: rounded panels, header,
filter chips, footer and list style. The selected row has a rounded accent
outline. Touch, Core buttons and the Gamepad all work.

| Action | Core | Gamepad | Touch |
|---|---|---|---|
| Move selection | D-pad up/down | D-pad up/down | Tap a row |
| Change filter (list/status) | D-pad left/right, or L1 | D-pad left/right, or X | Tap a filter chip |
| Open / confirm | SELECT | A | Tap row or primary footer |
| Context action | L1 | X or FN_R1 | Tap the footer action |
| Back | R1 | B or FN_R2 | Tap BACK |
| Toggle scan on/off | POWER, short press, or BOOT | Y | Tap STOP/SCAN |
| Previous page | - | L1, L2 or FN_L1 | Tap PREV |
| Next page | - | R1, R2 or FN_L2 | Tap NEXT |

Screen behaviour:

- Footer on list: `STOP`/`SCAN`, `PREV`, `NEXT`, `SETUP`.
- Footer on status: `STOP`/`SCAN`, `SETUP`, `TOOLS`, `LIST`.
- The scan button is an on/off toggle. `STOP` means scanning is on: tap it to
  stop the current sweep and turn scanning off. `SCAN` means scanning is off:
  tap it to turn scanning on and start a sweep. When scanning is on, the board
  repeats sweeps while the screen is not busy with a tool. The same toggle is
  on the status, settings and channels footers.
- **List:** up/down selects; SELECT/A opens the detail page (or starts a
  sweep when the list is empty); L1/X cycles the filter; R1/B opens settings.
  Gamepad L1/L2/FN_L1 and R1/R2/FN_L2 page the list.
- While a sweep is running, the List page holds its rows until the sweep
  finishes, so signals do not jump while you read the list. The Status page
  still updates during a sweep.
- **Detail:** up/down or left/right moves to the next/previous signal;
  SELECT/A opens HUNT; L1/X opens MON for Wi-Fi or ENUM for BLE; R1/B
  returns to the list. On an AP detail page, tap `SCAN CLIENTS` at the top to
  start a Wi-Fi client scan at once and open the WIFI CLIENTS list. New clients
  then appear in WIFI CLIENTS and under the AP in the AP filter.
- The list keeps one row per MAC. A repeated MAC is merged, not shown twice,
  and an AP wins over a client or BLE row with the same MAC. Each scan removes
  rows of that type that the scan did not hear, so a signal disappears after
  it is gone.
- **Status:** SELECT/A sweeps; L1/X opens Tools; left/right changes filter;
  R1/B returns to the list.
- **Settings:** up/left and down/right change the colour theme; SELECT/A
  rotates landscape/portrait; L1/X opens Tools; R1/B returns to the list. Touch
  selects a theme tile, orientation button, Shell Text button, sound level or
  Tools. **Classic** uses a blue header and blue footer buttons with a green
  centre and blue letters. **Terminal** is a shell look with a `$` prompt,
  bracketed footer keys and green-on-black text. Tap **SHELL TEXT** to edit the
  terminal prompt text (20 characters, saved on the board).
- **Tools:** up/down selects a row; SELECT/A or L1/X activates it; left/right
  or Gamepad L1/L2/R1/R2/FN keys page the menu; R1/B goes back. Touch taps a
  row to activate it directly.
- **BLE spam:** up/down selects APPLE, MICROSOFT, SAMSUNG, GOOGLE or RANDOM;
  SELECT/A starts the selected mode; L1/X stops; R1/B goes back. Touch
  taps a mode row to start it.
- **Honeypot AP:** SELECT/A toggles it; L1/X or left/right cycles the SSID
  or BSSID; up/down cycles the portal title; Gamepad L1/L2/R1/R2 cycle the
  BSSID. Touch the SSID, BSSID or PORTAL line to cycle presets.
- **Packet monitor:** SELECT/A starts/stops; L1/X resets counters; R1/B
  goes back.
- **GATT enum:** tap `ENUM` on a BLE signal. The board stops any running scan
  at once, including a BLE scan, so the radio is free for the GATT connection.
  The scan stays stopped while the GATT screen is open and resumes after `BACK`
  or `LIST` if the scan toggle is on. The board connects, starts service
  discovery, and lists services, characteristics (with `R` when readable and
  `*` when writable), descriptor UUIDs, and hex values for readable
  characteristics. The timeout message appears only when discovery fails or
  returns no services. up/down or left/right pages the text; SELECT/A
  returns to the detail page; L1/X returns to the list; R1/B goes back one page.
- **Fox hunt:** tap `HUNT` on a selected signal. The full sweep stops at once
  and the board repeats sweeps for that signal only. SELECT/A returns to
  detail; L1/X resets the peak; R1/B returns to the list. If the scan toggle is
  off, tap `SCAN` on this screen for one target sweep. The RGB LED shows signal
  strength (green strong, amber medium, red weak).

The footer buttons match the touch targets, so every action on screen also has
a button path.

## Games

Tools row **ARCADE** opens two games: **GHOAZE** and **NEON RAID**. Up/down
selects a game; PLAY, SELECT or A starts it; R1 or B goes back. Both games
save their high score in flash.

- **GHOAZE** is the cyber server-room maze. Swipe or tap a direction to steer,
  eat data bits and hack all 3 PCs. Each maze has 6 rooms filled with server
  racks. The game has 4 maze layouts that rotate per run. After all 3 PCs
  are hacked, the PCs scramble to new corners, the map stays the same, the
  player keeps their position and new files fill the maze.
- **NEON RAID** is a hacker space shooter. Drag left/right or hold left/right
to move the ship (the keys repeat while held). Tap the screen or press SELECT,
A or POWER to fire packets. Clear each wave to score. R1 or B goes back to Tools.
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
cd firmware/AttakyField
pio run -e attaky_cyberdeck_plus
```

The result is `.pio/build/attaky_cyberdeck_plus/firmware.bin`, an app-only
ESP32-S3 image for the Attaky launcher. The PlatformIO environment uses
`espressif32@8.0.0`, `esp32-s3-devkitc-1`, 16 MB flash, `default_16MB.csv`,
TFT_eSPI 2.5.43 and the ST7789 pin map above.

### Install with the Attaky launcher

1. Copy `firmware.bin` to the microSD card root. It can be renamed, for example
   `SignalIntelGo-Field-1.4.17.bin`.
2. Eject the card safely, insert it into the Cyber Deck Plus and open the
   Attaky launcher.
3. Choose the bin from the launcher's SD file list and install it. The launcher
   measures the app image, selects an app partition (repartitioning when
   needed), writes the bin at `0x10000` and reboots into it.

The release also includes the merged image
`SignalIntelGo-Attaky-CyberDeck-Plus-<version>-merged.bin` for USB flashing at
`0x0` with esptool, the Attaky store or the browser flasher. It contains the
launcher bootloader at `0x0`, the 4 MB app partition table at `0x8000` and the
same app at `0x10000`. The app-only bin at `0x10000` is only for the Attaky
launcher.

## The phone app

Plug the Core into the phone with a USB-C data cable and open the app's sensor
panel. The banner says `Signal IntelGo sensor field v1.4.17 (Attaky Cyber Deck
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

## USB only

The link to the Android app and the desktop app is USB only. The board does
not advertise a BLE console service, and the app does not scan for one. The
status page's APP LINK row shows the last USB verb and how long ago it arrived.

The BLE stack is NimBLE through the Arduino BLE library. The board still uses
BLE for scans, GATT enumeration, BLE spam and BLE Phantom, but those features
never share the console transcript with the app. The Attaky build has no
Bluedroid dependency.

## Visualizer and Decoder (ESP-SDR)

The Attaky Core also runs as a receive-only ESP-SDR for the app's SDR switch,
over the same CH340X USB cable. Tools row 1 is **VISUALIZER**. The page is full
screen with no app header and has two modes, **VISUALIZER** and **DECODER**.
The footer button between **MAIN** and the right-hand button switches modes:
it reads **DECODER** in Visualizer and **VISUAL** in Decoder. The header status
line names the current mode. Selecting VISUALIZER stops every Wi-Fi/BLE scan
and monitor, deinitialises BLE, and shows the live 2.4 GHz spectrum and
waterfall. The screen uses the same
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

Visualizer controls:

- **Tune:** tap the spectrum or waterfall to retune to the nearest whole MHz
  (2300..2600 MHz), or swipe left/right to step 1 MHz per swipe. Core or
  Gamepad up/down and left/right also step by 1 MHz. Up and right add 1 MHz;
  down and left subtract 1 MHz.
- **Zoom:** the right footer button (**Z 16M**) cycles the displayed span through
  16, 8, 4 and 2 MHz and crops/zooms the same live spectrum and waterfall around
  the tuned frequency. The RF capture span stays 16 MS/s.
- **Decoder toggle:** footer **DECODER** opens Decoder mode.
- **Battery:** the header shows a battery icon and percent on the top right,
  next to the tuned frequency. The status line (`LIVE`/`HOLD`, mode name) sits
  under it.
- **HOLD/RUN:** press Core **SELECT/ENTER** (P02), Gamepad A, or **Y/POWER** to
  pause or resume the waterfall.
- **MAIN UI:** returns to Signal IntelGo and restores scanning and BLE.
  In Decoder, use **DEVICES** then **MAIN**, or Core/Gamepad **B/R1**.

Decoder:

- **Footer buttons:** in Decoder the footer has **DEVICES**, **VISUAL**, the
  profile (**OOK 250**, **FSK 250**, **FSK 2M** or **FSK 4M**) and **LISTEN** /
  **STOP**. Visualizer keeps its 3 buttons: **MAIN**, **DECODER** and zoom.
  Core/Gamepad left/right also cycles the profile. Up/down and swipes tune
  1 MHz; tap tuning is Visualizer only.
- **Devices list:** footer **DEVICES** opens the list of decoded devices, like
  the ESPsoup finds list. Each row shows `BLE ADV` for an address with no
  captured name, a BLE name from a captured packet, or a Remote ID message,
  followed by the 6-byte address, hit count, frequency and profile. Up/down
  scrolls, and **BACK** returns to Decoder. **MAIN** returns to Signal IntelGo.
  The list holds the newest 6 BLE devices until the ESP-SDR tool is closed.
- **Profiles:**

  | Profile | Sample rate | Capture | Use |
  |---|---|---|---|
  | **OOK 250** | 250 kS/s | 8 bursts, ~8 ms | Narrowband OOK/AM only: sensors, 2.4 GHz OOK remotes, microwave oven bursts. No BLE. |
  | **FSK 250** | 250 kS/s | 8 bursts, ~8 ms | Narrowband slow FSK only: slow FSK remotes, telemetry and NFM audio. No BLE. |
  | **FSK 2M** | 4 MS/s | 1 burst, ~1 ms | High-rate FSK: BLE advertising (1M), Remote ID, nRF24 1 Mbps, 1 Mbps RC |
  | **FSK 4M** | 4 MS/s | 1 burst, ~1 ms | High-rate FSK: BLE advertising, nRF24 2 Mbps, 2 Mbps RC |

- **Decimation:** the radio task on core 0 captures back-to-back 16 MS/s
  bursts. The 250 kS/s profiles boxcar-decimate 64:1. Both high-rate profiles
  use a 9-tap low-pass filter and 4:1 boxcar decimation to 4 MS/s complex I/Q.
  The narrowband path covers OOK and slow FSK only. The high-rate path covers
  BLE. The UI task on core 1 draws the screen, so redraws do not steal capture
  time.
- **AM/OOK:** magnitude `sqrt(I*I + Q*Q)` with a fast envelope and a slow
  moving-average threshold extract 1s and 0s.
- **FM/FSK:** the phase difference between samples,
  `atan2(prevI*Q - prevQ*I, prevI*I + prevQ*Q)`, gives 1 for positive and 0 for
  negative.
- **Bit clock and packets:** transitions set a simple bit clock whose period
  estimate gives the shown bit rate. At 250 kS/s the sync word is 16-bit
  `0xAA 0xAA` (or `0x55 0x55`). At 2/4 MS/s it is the 8-bit `0xAA`/`0x55`
  preamble (nRF24, RC, generic GFSK), and the BLE advertising access address
  `0x8E89BED6` is matched directly. Packets are stored up to 64 bytes and shown
  as hex and ASCII. A packet ends after 24 bit periods without a transition, at
  64 bytes, at the BLE length, or at the end of the capture frame.
- **USB output:** while Decoder is live on the **ESP-SDR** tool, each new packet is
  sent on the USB serial port at 115200 as one line:
  `ESP-SDR PKT <MHz> <profile> rate=<bps> len=<bytes> kind=<0|1> info="<label>" hex=<hex> ascii="<text>"`.
  `kind=1` is a matched BLE packet. The USB ESP-SDR responder at 2 Mbaud is
  still available at the same time: the Android app `SYNC` handshake stops the
  local Decoder and streams raw IQ `DATA` frames over USB until `RELEASE`.
- **BLE advertising parser:** a matched BLE LEGACY ADV packet is decoded LSB
  first. Its PDU length is checked, advertising data elements are parsed, and
  the device name (AD types 0x08/0x09) or **REMOTE ID** service data is shown
  above the raw hex. The screen label gives the BLE device name or the Remote
  ID message type. **BLE names appear only when a captured packet contains a
  name field.** Many devices, such as scan-response-only beacons, send the
  name only in a scan response. The passive decoder does not send scan
  requests. Such a device stays `BLE ADV` with its address until an active
  scanner nearby causes a scan response and the decoder captures that
  response.
- **Drone Remote ID (BLE):** Service Data AD type `0x16`, UUID `0xFFFA`, app
  code `0x0D` (Open Drone ID / ASTM F3411) is recognized. The screen shows
  `REMOTE ID Basic ID`, `Location`, `Self ID`, `System`, `Operator ID` or
  `pack` from the 25-byte message header. Wi-Fi Beacon/NAN Remote ID frames
  are not decoded here because this decoder does not demodulate Wi-Fi OFDM.
- **Microwave / 2.4 GHz Bands (1.84 GHz – 2.8 GHz via ESP32-S3):** the page
  labels the tuned band in the status line and in the Decoder `BAND` row, and
  sends the label on USB as `ESP-SDR BAND <MHz> "<band>" uses="<uses>"` and as
  `band="<band>"` on every `ESP-SDR PKT` line.
  - **2.4 GHz (2.400–2.4835 GHz) ISM Band:** Wi-Fi, Bluetooth/BLE, Drone
    Remote ID, nRF24L01+ modules, RC controllers, Zigbee, and wireless
    cameras/audio. The narrowband **OOK 250** profile covers OOK/AM, and
    **FSK 250** covers slow FSK only. The high-rate **FSK 2M** and **FSK 4M**
    profiles capture at 4 MS/s and cover BLE advertising and Remote ID, plus
    nRF24 and RC links (1 Mbps and 2 Mbps). OOK remotes and oven bursts use
    **OOK 250**.
  - **13-Centimeter Amateur Radio (2.30–2.45 GHz):** Ham radio satellites
    (like QO-100), weak-signal modes, and custom data links. Narrowband AM/FM
    can be heard with LISTEN on **OOK 250** or **FSK 250**; weak-signal digital
    modes need external decoding of the raw ESP-SDR IQ stream. Frequencies
    2.400–2.450 GHz show both labels: `2.4 GHz ISM / 13 cm Amateur`.
  - **2.5 GHz Band (2.5–2.8 GHz):** Raw spectrum/interference visibility, for
    example the energy spikes of nearby 2.5 GHz cellular towers or microwave
    ovens. Cellular LTE/5G and Wi-Fi are wideband OFDM and encrypted or
    complex; this decoder does not decode them. Zigbee O-QPSK is also not
    decoded by the simple FSK slicer.
  - **Tuning range:** this build tunes 2300–2600 MHz. The ESP32-S3 radio range
    is labelled 1.84–2.8 GHz; the editable tune range stays inside the
    calibrated 2300–2600 MHz window.
  - **Snapshot limit:** capture is snapshot data, not a continuous stream.
    Both high-rate profiles capture one short burst (~1 ms at 4 MS/s), so
    packets and scan responses must fit inside that window. The first 32 bytes
    of each packet are shown; longer packets are marked `(first 32)`.
- **Listen:** turns on best-effort AM envelope audio for **AM/OOK** and NFM
  discriminator audio for **FM/FSK** on the Media I/O NS4168 speaker amp over
  I2S at 32 kHz. The Attaky Core and Media I/O datasheets map NS4168 BCLK
  (M-BTB31), SDATA (M-BTB32) and LRCLK (M-BTB39) to F-BTB45/44/37 = GPIO17,
  GPIO18 and GPIO21. The shared speaker code uses the ESP-IDF 5 standard I2S
  driver recommended by the Attaky hardware catalog, with Philips stereo
  16-bit frames and DMA 8 x 480. Mono PCM goes to both slots because the amp's
  CTRL pin is strapped on the module. LISTEN starts with a short 80 ms 1 kHz
  beep to confirm the speaker path. This is snapshot audio, not a gapless
  continuous stream; **STOP** turns it off. The status line shows `SOUND OFF`,
  or `NO I2S` if the I2S driver cannot start.
- **Sound:** the shared speaker sound setting is in Settings. Tap the **SND**
  button to cycle `SND OFF` and `SND 10%` through `SND 100%` in 10 % steps
  (default 70 %). The setting is saved and applies to SDR listen and alert
  beeps.

Gamepad/Core keys on this page: up/down tunes, left/right tunes in Visualizer
and cycles the demodulator in Decoder, SELECT / ENTER or Y/POWER holds/runs,
L1/X toggles LISTEN in Decoder (HOLD in Visualizer), B/R1 goes to MAIN UI.
Footer buttons handle zoom, mode toggle, demodulator and listen. Alert hits
also make a short two-tone speaker beep when the sound setting is not OFF.
Scanning and BLE return when MAIN UI is pressed. The normal sensor console is
115200 8N1; when
the SDR app opens the bridge at 2 Mbaud and sends `\nSYNC <nonce>`, the console
RX edge detector switches UART0 to 2 Mbaud before the `SYNC` bytes arrive. The
firmware answers the ESP-SDR protocol 6 subset used on a USB-UART bridge:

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
  microSD (5/6/7/8), I2C (1/2), BOOT (38) and UART0 (43/44, RX edge interrupt
  only) stay with their owners; the only audio GPIOs are the Media I/O I2S pins
  17, 21 and 18 when SDR listen or an alert beep uses the speaker. The S3's internal RF path is used and no
  external RF pin is driven.
- The raw receiver is RX only; no TX path is enabled. When the SDR app closes,
  or after 3.5 s of silence, the firmware restores 115200 and reinitialises BLE
  and Wi-Fi for the sensor console and screen.

The request/response framing and byte packing follow the open-source ESP-SDR
protocol (ESPARGOS/esp-sdr, GPL-3.0-or-later).

## Recon tools

Open Tools from the status footer, the settings page or with L1/X. ESP-SDR is
row 1, followed by the CYD tools:

| Row | Tool | What it shows |
|---|---|---|
| 1 | ESP-SDR | Full-screen receive-only 2.4 GHz page with a **VISUALIZER / DECODER** toggle: waterfall with tap/step tuning, 16/8/4/2 MHz zoom and HOLD/RUN; Decoder with narrowband OOK/slow FSK profiles and high-rate 4 MS/s FSK 2M/4M profiles for BLE/Remote ID parsing, scan-response names, hex/ASCII packet view, AM/NFM speaker listen and USB packet lines |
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
