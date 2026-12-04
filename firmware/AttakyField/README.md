# Signal IntelGo Field (Attaky Core)

Firmware for an Attaky **Core: ESP32 1.0** that turns the handheld into the
field end of the Signal_IntelGo app: it sweeps Wi-Fi 2.4 GHz and BLE, shows
what it hears on the Core's 320×240 screen, and hands the same findings to the
phone over the USB-C cable.

## What it needs attached

| Module | Needed? | Why |
|---|---|---|
| **Core: ESP32 1.0** | yes | screen, eight buttons, touch, radios |
| **Power: Standard Cell** | optional | battery % and a low-battery LED; USB runs it without one |
| **Control: Gamepad** | optional | D-pad / A / B / X / Y navigate alongside the Core keys |
| **Control: Keyboard** | optional, ignored | it may stay attached; no key on it is ever read |

With only the Core attached, its seven expander buttons, its BOOT button and
the screen are the whole interface. The front keys are UP, DOWN, LEFT, RIGHT
and SELECT on expander `0x59` P00-P04; the top edge adds L1 (P05), R2 (P06)
and POWER (P07). POWER's long press is a hardware switch, so only its short
press is a key. Nothing blocks on a module probe: a missing module removes a
line from the status page, not a way to use the tool.

ENTER has three independent sources on purpose - the expander keys, the BOOT
pin on the MCU itself, and a tap on the capacitive panel - so one dead path is
not an unusable tool. The status page's KEYS row prints the expander's raw byte
beside the pressed names (`none ff` idle, `00` means nothing is being read),
and its BOOT row names the reset reason and how many boots since power, which
is how a restart loop is told from a still screen.

## Keys

| Key | Core button | Gamepad | Action |
|---|---|---|---|
| Up / Down | D-pad | D-pad | move the selection |
| Enter | SELECT, BOOT, or a screen tap | A | open the selected signal |
| Back | top-right shoulder (R2) | B | leave the detail page |
| Filter | top-left shoulder (L1) | X | ALL → WIFI → BLE |
| Rescan | POWER, short press | Y or R1 | sweep both radios now |
| Screen | D-pad left/right | D-pad | list ↔ status (or next signal in detail) |

## Build and flash

```sh
pio run                      # or: python -m platformio run
esptool --chip esp32s3 -p COM5 -b 460800 write_flash 0x0 .pio/build/attaky_core/firmware.bin
```

The board is flashed through its CH340X bridge over USB-C at 460800; the
validated Attaky settings (qio flash, arduino-esp32 3.x, 16 MB) are in
`platformio.ini`. `firmware.bin` is the app only — flash the merged image from
`.pio/build/attaky_core/` at `0x0` if the board has no Attaky bootloader/partition
table yet.

## The phone app

Plug the Core into the phone with a USB-C data cable and open the app's sensor
panel. The banner says `Signal IntelGo sensor`, which is the family the app
already knows, so it polls the same verbs it sends a bare C3/C5 sensor:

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

The transcript is the format `app/.../scan/Esp32Console.kt` parses, so the
Attaky shows up as a sensor and its networks land in the drive record, the map
and the log like any other board's.

While a host is polling, the tool stops its own background sweep so the antenna
is not spent twice; 25 seconds after the last verb it resumes a sweep every
15 seconds and the screen stays live on battery.
