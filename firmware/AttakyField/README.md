# Signal IntelGo Field (Attaky Core)

Firmware for an Attaky **Core: ESP32 1.0** that turns the handheld into the
field end of the Signal_IntelGo app: it sweeps Wi-Fi 2.4 GHz and BLE, shows
what it hears on the Core's 320×240 screen, and hands the same findings to the
phone over the USB-C cable.

## What it needs attached

| Module | Needed? | Why |
|---|---|---|
| **Core: ESP32 1.0** | yes | screen, eight buttons, radios |
| **Power: Standard Cell** | optional | battery % and a low-battery LED; USB runs it without one |
| **Control: Gamepad** | optional | D-pad / A / B / X / Y navigate alongside the Core keys |
| **Control: Keyboard** | optional, ignored | it may stay attached; no key on it is ever read |

With only the Core attached, the eight Core buttons plus the screen are the
whole interface. Nothing blocks on a module probe: a missing module removes a
line from the status page, not a way to use the tool.

## Keys

| Key | Core button | Gamepad | Action |
|---|---|---|---|
| Up / Down | D-pad | D-pad | move the selection |
| Enter | SELECT | A | open the selected signal |
| Back | right shoulder (R2) | B | leave the detail page |
| Filter | left shoulder (L1) | X | ALL → WIFI → BLE |
| Rescan | right shoulder (R1) | Y or R1 | sweep both radios now |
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
so a cable that is carrying data is visible on the device. The page's KEYS row
shows which buttons the expander currently reports, which tells a module that
is not answering apart from a list with nothing to select.

The transcript is the format `app/.../scan/Esp32Console.kt` parses, so the
Attaky shows up as a sensor and its networks land in the drive record, the map
and the log like any other board's.

While a host is polling, the tool stops its own background sweep so the antenna
is not spent twice; 25 seconds after the last verb it resumes a sweep every
15 seconds and the screen stays live on battery.
