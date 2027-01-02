<div align="center">

  <h1>Signal_IntelGo</h1>

  <p><b>Live airspace and RF awareness for Android, built around a Wi-Fi / BLE war-driving recorder.</b></p>

  <p>
    <img src="https://img.shields.io/badge/status-in%20development-C0252B?style=flat-square" alt="Status" />
    <img src="https://img.shields.io/badge/version-1.2.0-2C2C2C?style=flat-square" alt="Version" />
    <img src="https://img.shields.io/badge/platform-Android%208.0%2B-007ACC?style=flat-square" alt="Platform" />
    <img src="https://img.shields.io/badge/license-GPL--3.0--or--later-6E40C9?style=flat-square" alt="License" />
  </p>

  <p>
    <a href="https://github.com/WRLS6H05T/Signal_IntelGo/releases/latest"><b>Download</b></a> &nbsp;·&nbsp; <a href="https://github.com/WRLS6H05T/Signal_IntelGo/releases">Releases</a> &nbsp;·&nbsp; <a href="#screenshots">Screenshots</a> &nbsp;·&nbsp; <a href="https://github.com/WRLS6H05T/Signal_IntelGo/issues">Issues</a>
  </p>

</div>

---

## Overview

A native Android app for live airspace + RF awareness, built around a **Wi-Fi / BLE war-driving recorder**.

One screen shows what is above you: **satellites** (SGP4), **aircraft** (ADS-B), **drones**
(ASTM F3411 Remote ID over BLE), **mesh nodes** (Meshtastic, plus **MeshCore** repeaters
from WADAMESH firmware and the MQTT observer bridges) and **live cyber attacks** from Check
Point's public threat map feed, drawn as arcs shooting from source to target. The recorder logs
**Wi-Fi and BLE** as you drive, and the driven path is painted on a **5-colour light blue → dark blue
scale** by how strong the best signal was at each fix.

## Contents

- [Overview](#overview)
- [Install](#install)
- [Screenshots](#screenshots)
- [The colour language](#the-colour-language)
- [Live cyber attacks](#live-cyber-attacks)
- [Zoom behaviour](#zoom-behaviour)
- [Data sources](#data-sources)
- [Build](#build)
- [Using it](#using-it)
- [Known limits](#known-limits)
- [Verification performed](#verification-performed)
- [ESP32 sensor boards](#esp32-sensor-boards)
- [Freenove CYD 2.8 field firmware](#freenove-cyd-28-field-firmware)
- [Attaky Cyber Deck Plus field firmware](#attaky-cyber-deck-plus-field-firmware)
- [Attaky Mesh Deck Pager 1W 6X field firmware](#attaky-mesh-deck-pager-1w-6x-field-firmware)
- [Attaky Mesh Deck Junior field firmware](#attaky-mesh-deck-junior-field-firmware)
- [Installing and updating without a cable or an SD card](#installing-and-updating-without-a-cable-or-an-sd-card)
- [F-Droid](#f-droid)
- [WiGLE](#wigle)
- [Offline map](#offline-map)
- [Getting around](#getting-around)
- [Clock and weather](#clock-and-weather)
- [Units](#units)
- [Clock](#clock)
- [Watcher](#watcher)
- [Watch list](#watch-list)
- [Two phones, one picture: peer to peer](#two-phones-one-picture-peer-to-peer)
- [BIRDS-3](#birds-3)
- [Drives: the cable, both ways](#drives-the-cable-both-ways)
- [Moving the intel to another phone](#moving-the-intel-to-another-phone)
- [Sensor firmware](#sensor-firmware)
- [License](#license)

## Install

**Install or update:** [download the latest APK](https://github.com/WRLS6H05T/Signal_IntelGo/releases/latest) - that page always lists the newest build, whose asset is named for its version. It is signed with the same key as every earlier build, so Android installs it over the old one instead of demanding an uninstall.

Each build is attached under [Releases](https://github.com/WRLS6H05T/Signal_IntelGo/releases) as the *Assets* of the **Latest build**, not in the file tree: it is rebuilt by CI on every push. Setup -> About shows the installed build (for example `Signal_IntelGo 1.2.0`), and the release notes name the commit it was built from, so the two can be compared.

---

## Screenshots

| Globe with the ESP32 board | LIVE |
| --- | --- |
| ![Globe with entity markers, live aircraft and the ESP32 box](docs/screenshots/signal-intelgo-1.png) | ![The LIVE strip and signal distribution](docs/screenshots/signal-intelgo-2.png) |
| Zoomed out the map is the lit globe: entities heard in this session ring the continents with their halos, live aircraft cross between them, the collapsed ESP32 box names the SignalSensor v1.5.5 board on a USB cable, and INTEL counts 6,651 entries. | WARDRIVE IDLE waits for a tap, then points, distance, best level, networks and devices heard and what is logged fill in, above the five bins that fill as a drive goes on. |

| ESP32 board details | Sensor board |
| --- | --- |
| ![The ESP32 card open over the globe](docs/screenshots/signal-intelgo-3.png) | ![ESP32 sensor board in a white case with antenna and USB cable](docs/screenshots/esp32-sensor-board.jpg) |
| The ESP32 card opened over the map: the C5 board on the cable, its firmware, the cable link, its own GPS state and position, the scans picked for it and the baud rate. | The board in its case: an ESP32 with a GPS module and an antenna, on a USB cable. It sends its Wi-Fi, BLE and fix to the phone over the wire. |

| Setup: app and devices | Setup: data, satellites and mesh |
| --- | --- |
| ![Setup side by side: app, location, offline mode, MQTT, ESP32 sensors](docs/screenshots/signal-intelgo-4.png) | ![Setup side by side: data folder, satellite groups, Meshtastic, WADAMESH, MeshCore](docs/screenshots/signal-intelgo-5.png) |
| Setup in the side-by-side split. On the left: the community aircraft feed, Phone GPS and offline mode. On the right: the MQTT broker and password, and the switches for ESP32 boards, board GPS fallback, MQTT ingest, USB boards and Sub-GHz. | The other half of Setup: the data folder printed as a plain path so a drive can be copied off, 10,994 CelesTrak element sets with a switch per group, and the switches for Meshtastic MQTT, WADAMESH direct transfer and radio, and the MeshCore observer bridge. |

| Live cyber attacks |
| --- |
| ![Globe with red-pink live cyber attack arcs shooting across it between smaller satellite markers](docs/screenshots/live-cyber-attacks.jpg) |
| The phone's globe with the `CYBER` layer on: red-pink arcs shoot from source to target across the smaller satellite markers, while the golden ISS stays easy to find. INTEL lists the live count. |

| Globe with the INTEL rail | Street map |
| --- | --- |
| ![Globe with the INTEL rail on the left, live counts and green signal halos](docs/screenshots/signal-intelgo-6-globe.jpg) | ![OpenStreetMap street map near Guntersville with the INTEL rail on the left](docs/screenshots/signal-intelgo-7-map.jpg) |
| Build 1.2.116 on a tablet: the globe with the tool ring on the right, and the INTEL rail counting LOGGED and LIVE for each layer. | Zoomed in, the same view is the OpenStreetMap street tiles under the INTEL rail. |

![3D Urban Scanner with a rounded bordered header, real buildings and street names](docs/screenshots/signal-intelgo-8-3d-urban.jpg)

The phone's **3D** tab in build 1.2.116: the rounded bordered header holds the tabs **3D**, **PLAN**, **CSI MAP**, **SCAN**, **TILES** and **GPS**, with the **BUILDINGS** 15 / 30 / 50 / SOLO row under it. Real buildings stand on the drawn street grid, and the selected building is the blue wireframe cutaway.

---

## The colour language

Two colours systems, deliberately separate:

**1. Drive path / RF dots — signal strength (weak → strong)**

| Bin | Colour | Typical RSSI |
| --- | --- | --- |
| Very weak | `#BAE6FD` light blue | < −85 dBm |
| Weak | `#7DD3FC` sky blue | −85…−75 |
| Fair | `#38BDF8` blue | −75…−65 |
| Strong | `#0284C7` deep blue | −65…−55 |
| Very strong | `#0C4A6E` dark blue | > −55 dBm |

Each GPS fix takes the **strongest single** Wi-Fi/BLE signal heard in the last 15 s and
maps it to 0–100 (`(dBm + 95) / 55 × 100`). Segments between fixes are drawn in the bin of
the destination fix, so the path reads light blue where coverage was poor and dark blue where it
was hot. The scale is a 5-class blue ramp, so it stays legible in daylight. Adjacent fixes are
also drawn as dots at street zoom.

**2. Logged entities — violet (`#C084FC`)**

Anything captured *while recording* (or via **LOG CURRENT SKY**) is stored in a persistent
"logged" registry and drawn in violet instead of its layer colour, with a halo ring. The HUD
shows a running `LOGGED n` count, and the Log tab breaks it down per layer. This is how a
satellite or aircraft that has been logged is distinguishable at a glance from one merely
in view.

Layer colours when *not* logged: satellites sky-blue `#38BDF8`, aircraft white `#F8FAFC`,
drones pink `#F472B6`, mesh nodes green `#34D399`, MeshCore repeaters lime `#A3E635`.

Mesh nodes that sit on the same spot - within about ten metres, which no zoom can separate -
are drawn as one dish carrying the number of nodes it stands for (`×50`). Their cards say how
many share the position. Fifty dishes on one pixel used to read as a single node while the
INTEL and Log tables counted fifty.

**Mapped cameras** are the one layer no radio hears. Flock and other ALPR plate readers, and
CCTV cameras, are read from OpenStreetMap through the Overpass API within three kilometres of
the phone, refreshed every ten minutes or after a kilometre of travel. A plate reader keeps the
camera-on-a-bracket glyph in the Flock rose, a CCTV camera gets a grey dome. Tap one for its
card - operator, vendor, housing, facing, mount, zone, distance - and, when the mapping carries
one, an **OPEN LIVE FEED** button that hands the camera's own HLS, MJPEG or web link to whatever
app can play it. The `CAM` row in INTEL switches the layer.

Volunteer mapping is a lower bound: an unmapped camera is not an absent camera, and Flock
publishes no map of its own. Camera positions are © OpenStreetMap contributors, ODbL.

**Public KiwiSDR receivers** are the other layer nothing on this phone hears. The Kiwi project
publishes a directory of HF receivers their owners have put on the internet, keyless, and the app
reads it when the `KIWI` row in INTEL is switched on - one read per half hour at most, because the
mirror that serves the list asks for a request per human action rather than a poll. The nearest
eighty are plotted as an indigo globe-under-a-mast glyph, with the antenna, advertised coverage,
user count and SNR in the card.

Tuning is a link, not a player: a Kiwi streams its spectrum and audio over its own browser
connection, so each band button opens the operator's page already tuned with Kiwi's `?f=` form
(`?f=7100lsb`). The buttons are filtered against the coverage that receiver advertises, so one
that stops at 10 MHz is never offered 15 m. Audio, waterfall and time limits belong to whoever
owns the receiver; this app only points you at it.

---

## Live cyber attacks

**Live cyber attacks** are the third layer no radio hears. The `CYBER` row in INTEL reads the
public event stream behind Check Point's threat map (https://threatmap.checkpoint.com/): each
attack names a source place and a target place, and the app draws a red-pink arc shooting along
the great-circle path between them, lifting over the globe and fading after about four seconds.
The layer is on by default, and the satellite markers are kept small so the arcs stay visible.
The desktop command centre reads the same feed with its own `CYBER` row and draws the same arcs.

![Live cyber attack arcs over the phone's globe](docs/screenshots/live-cyber-attacks.jpg)

*The phone's globe with the `CYBER` layer on: red-pink arcs shoot from source to target across
the smaller satellite markers, while the golden ISS stays easy to find.*

The stream is keyless and opens only while the `CYBER` row is on and the app is online; switching
it off or going offline closes the connection and clears the arcs. The stream uses its own HTTP
client with no call or read timeout, so it stays open instead of reconnecting on a timer. The
endpoint is not a documented product API and its terms are not published, so treat this layer as
personal, non-commercial use and check Check Point's terms before redistributing the data.

---

## Zoom behaviour

Zooming out is not just a fade: the flat map curls into a lit sphere, and the entities rise
off it by their own altitude.

| Zoom | What is drawn |
| --- | --- |
| ≥ 8.5 | everything: satellites, aircraft, drones, mesh nodes, cell towers, path |
| ≥ 4.2 | raster tiles and markers on the flat map |
| < 4.2 | sphere only: graticule, continents, every marker riding the ball, no tiles |

The globe is shaded like a lit ball: radial-gradient ocean, 15° graticule, every continent in
one hue curved by the same light, and an atmospheric rim. Anything on the far hemisphere is
dropped, so the back of the world never shows through. Drag to spin it.

Mesh nodes do not shrink with the zoom: on the ball a dish drawn at street weight is three pixels
on a continent, so a node there becomes a filled core in a ring over a dark backing. Without it a
green node on a green landmass read as a node that had disappeared when the map was zoomed out.

**Height is drawn as height.** Every marker is put on the sphere and then pushed outward along
its radius by its altitude, with a thin tether and a ground dot back to where it really is:

| Entity | Typical altitude | Lift on the globe |
| --- | --- | --- |
| Mesh node | on the ground | none, sits on the surface |
| Drone | 120 m | barely perceptible |
| Airliner | 11 km | clearly airborne, short tether |
| LEO satellite | 400–1 200 km | well clear of the ball, long tether |
| GEO satellite | 35 786 km | capped so it stays on screen |

Altitude is compressed logarithmically — at true scale an airliner at 11 km would be 0.17 % of
Earth's radius, i.e. invisible.

Markers are flat 2-D icons, one shape per kind of thing, drawn with solid colours only (no
shaders — the whole catalogue is on screen at globe zoom):

| Marker | Icon |
| --- | --- |
| Satellite | body with two solar wings |
| Aircraft | arrow along its track |
| Mesh node | satellite dish |
| MeshCore repeater | antenna mast with coverage arcs |
| Cell tower | lattice tower with signal arcs |
| Drone | quadcopter, or a smaller arrow when it reports a heading |
| Your position | GPS reticle labelled `GPS` |

Cell towers come from `TelephonyManager` (LTE, GSM, WCDMA) and get their own `CELL` count and
toggle. Android never exposes mast coordinates, so a tower is pinned where it was first heard
and stays there: the icon marks where you heard it, not a surveyed position. Nothing about the
cellular network leaves the device.

Nothing is hidden by zoom level: every satellite and every aircraft stays on the map, and the
GPS marker stays put whenever location is on. Taps only reach entities on the near side of the
sphere, so you cannot select something drawn behind the globe.

The continent outline is Natural Earth 110m land, simplified to 0.01° and bundled as a
56 KB asset — no network, no mapping SDK.

---

## Data sources

| Layer | Source | Notes |
| --- | --- | --- |
| Satellites | CelesTrak `gp.php` element sets, propagated **on device** | Groups: stations, visual, weather, gps-ops, science, amateur. Cached 6 h on disk, so the map keeps moving offline. The ISS is always plotted, whatever the catalogue sampling does. |
| Aircraft | `api.adsb.lol` point query around the observer | Free community feed, no API key. Radius configurable 10–250 nm. |
| Drones | BLE ASTM F3411 **Remote ID** service data (`0xFFFA`) | Parsed locally: Basic ID, Location/Vector, System (operator position). Also flags Meshtastic advertisers. |
| Mesh | Meshtastic JSON over MQTT (`ssl://mqtt.meshtastic.org:8883`) + BLE advertisers | Off by default; enable in Setup. Broker/topic/credentials are editable. |
| MeshCore | WADAMESH companion radio over Wi-Fi (TCP 5000), observer MQTT bridge (`meshcore/{IATA}/{device}/packets`), and public CoreScope node lists | Off by default, own switch and address in Setup. The direct link reads the radio's contact list (repeaters, room servers, sensors, chat nodes) and its own position. The observer bridge decodes node adverts from hex packets: role and advertised position. Only adverts are decoded — nothing is decrypted and app traffic is ignored. |
| Wi-Fi | `WifiManager` scan table | BSSID/SSID/RSSI/channel/security. |
| BLE | `BluetoothLeScanner` (low latency) | Address/name/RSSI, plus Remote ID payloads. |
| Cyber attacks | Check Point threat map public event stream (`threatmap-api.checkpoint.com`) | Server-sent stream of `attack` records with source and destination latitude/longitude, keyless. Kept four seconds for the shooting-arc animation; 80 attacks at most. Public endpoint, not a documented API: personal, non-commercial use. |
| 3D Urban Scanner buildings | OpenStreetMap Overpass; FEMA USA Structures; LINZ NZ Building Outlines; IGN BD TOPO (France); PDOK BAG (Netherlands); OS OpenMap Local Buildings (Great Britain); LIST Building Footprints (Tasmania); GlobalBuildingAtlas (GBA) LoD1 from the pre-merged Parquet mirror on Source Cooperative (`data.source.coop/tge-labs/globalbuildingatlas-lod1`) | GBA comes from the Source Cooperative Parquet mirror only. The app reads small HTTP byte ranges near the phone. It does not use raw Hugging Face GBA files and does not call the GBA viewer server. GBA LoD1 mixes OSM and Microsoft footprints (ODbL 1.0) with Google Open Buildings and other sources (CC BY-NC 4.0); (c) Technical University of Munich (Zhu lab). Other national layers are keyless public services. |
| 3D Urban Scanner ground height | AWS Open Data Terrain Tiles (`s3.amazonaws.com/elevation-tiles-prod`, Terrarium PNG, zoom 15), Open-Meteo elevation fallback | Keyless. Terrarium RGB decodes to metres as (R x 256 + G + B / 256) - 32768. |

**WADAMESH direct radio link.** WADAMESH runs the MeshCore companion protocol on Wi-Fi
port 5000. Setup -> Mesh -> *WADAMESH radio (MeshCore)* takes the address shown on the
device's Wi-Fi page and links to the radio over TCP. The app sends `APP_START` and
`GET_CONTACTS` in the serial-style frame (`<` or `>` byte, then a 16-bit little-endian length),
re-reads the list every minute, and adds each contact and the radio itself to the mesh layer.
The link is read-only: the app asks for the contact list and changes nothing on the radio.
The link needs no MQTT broker and works on the local Wi-Fi only.

**WADAMESH debug words.** The radio status line in Setup starts with one word. The word shows
the last step the link reached. The mesh card on the map shows the same word while the link is
not live. When you report a problem, write the word you see.

| Word | What it means |
| --- | --- |
| `NO-ADDR` | The address in Setup is empty. Type the Wi-Fi address of the radio. |
| `BAD-ADDR` | The address cannot be read. Use an IP address or a host name, e.g. `192.168.1.42`. |
| `CONNECT` | The app is opening the TCP link to the radio on port 5000. |
| `TCP-FAIL` | The TCP link failed. Check the Wi-Fi, the address and that Wi-Fi companion mode is on. |
| `ASK` | The link is open. The app sent `APP_START` and `GET_CONTACTS` and waits for the radio. |
| `FRAME 0xNN` | The radio sent a frame with response code `NN` for the first time. |
| `SELF` | The app read the radio's own node from `SELF_INFO`. |
| `LIVE` | The contact list ended. The count shows how many contacts arrived. |
| `POLL` | The one-minute wait ended. The app asks for the contact list again. |
| `REFUSED` | The radio answered with an error code. The code is in the line. |
| `CLOSED` | The radio closed the link after it opened. |
| `TIMEOUT` | The radio sent nothing for 15 seconds. |
| `READ-FAIL` | Reading from the link failed. The error text follows the word. |
| `OFF` | The link is switched off, or the app stopped it. |
| `RECONNECT RADIO` | Not a status word: this Setup button stops the link and starts it again at once. |

**WADAMESH direct transfer.** The Transfer app on a WADAMESH device serves its files on
`http://<device>:8765/files` (its web port; some builds listen on 80 or 5000, so an address typed
without a port is probed on all three), behind a six-digit session code shown on the device. The
file list is paged: the device sends one `ENTRY` per `LIST NEXT`, as its own page does, and the
code is sent as `AUTH <code>` immediately followed by the list request — firmware that accepts the
code without announcing it would otherwise leave the app waiting out a socket timeout. Setup -> Mesh ->
*WADAMESH direct transfer* takes the address and that code, lists the screenshots, crash
reports, backups and uploads the device exposes, and pulls one to the system share sheet.
The transfer is read-only: it lists and downloads files and changes nothing on the device. The
code is minted per session and is never written to settings. The session is plain HTTP on your
own LAN, the device allows one file client at a time (a browser page will refuse the app and
vice versa), and only the paths the firmware marks readable are offered.

Signal modelling: aircraft scores come from a 1090 MHz link budget (60 dBm EIRP −
free-space path loss), satellites from elevation above the horizon, mesh nodes from LoRa SNR
(or BLE RSSI when only heard locally).

**Satellite timing without network data files:** Orekit's UTC scale needs an IERS
leap-second table. Instead the TLE epoch and the query time are both read as UTC wall-clock
values in the TAI scale, so leap seconds cancel in `durationFrom` and SGP4 timing stays
correct while the app ships no data files. TEME → ECEF uses IAU-82 GMST, then a WGS-84
geodetic solve; the whole chain is unit-tested against `satellite.js`.

---

## Build

Requires the Android SDK (platform 34) and a JDK 21. This machine has both:

```bash
export JAVA_HOME="$HOME/.jdks/jbr-21.0.11"
export ANDROID_HOME="$LOCALAPPDATA/Android/Sdk"

./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Unit tests (orbit math, Remote ID parser, colour scale, exports):

```bash
./gradlew :app:testDebugUnitTest
```

### Command center on the desk

`desktop/` is the same project as a host: a Compose Desktop application for the machine the
sensor boards are plugged into. It is the main console - the boards are linked here, the sweeps
are assigned here, the session is recorded here - and the phone is what you carry when you leave
the desk.

![Desktop command centre](docs/screenshots/desktop-command-center.png)

**Download the desk build:** every push publishes the desk on the same release as the phone, so
[the latest release](https://github.com/WRLS6H05T/Signal_IntelGo/releases/latest) carries both ends.
The installer carries the same version as the APK - `Signal_IntelGo-Desktop-1.2.0-windows.msi`, or
`...-windows.zip`, the portable bundle, on a run where the MSI could not be built, and
`Signal_IntelGo-Desktop-1.2.0-linux.deb` for Linux. Both ends of a build always carry the same
version. The bundle brings its own runtime:
nothing has to be installed first.

The tabs are the app's own, with the app's own glyphs. **MAP** is the globe turning under its
own momentum (`SPIN OFF` / `1X` / `3X`, the phone's 4.5 degrees per second per step) and, zoomed
past the hand-off, OpenStreetMap street tiles: the ball's radius is derived from the same zoom as
the map's scale and the two meet where they agree on pixels per degree, so the curl into a plane
has nothing to jump. Layers are satellites propagated locally from CelesTrak element sets - the named groups plus
`starlink` and `cubesat`, which is 11,080 objects, with `ALL` for CelesTrak's whole catalogue;
above three thousand markers the shell is sampled in catalogue order and anything off screen is
skipped, so eleven thousand satellites still turn with the globe - aircraft from api.adsb.lol's
30 mile ring, the Wi-Fi and BLE the desk's own boards hear at the fix
the board reported, mesh nodes from the same Meshtastic and MeshCore MQTT brokers the app reads,
and BLE Remote ID drones decoded by the app's own parser, plus the live cyber attacks from
Check Point's public threat map feed shown as shooting arcs. **BOARD** is the console, **LOG** is what
the session caught, and **SETUP** holds the observer, the feeds and the satellite groups.
**3D** is the desktop Urban Scanner: the same shared real building sources as the phone, with
solid prisms, the selected building as a blue wireframe cutaway using real OpenStreetMap indoor
data, **SOLO**, the 15 / 30 / 50 building count, **CSI 3D** view, and **PLAN** with real indoor maps
or a point-to-point sketch that snaps to a 0.25 m grid and can be scaled up. Sketch tools
mark **WALL**, **DOOR**, **WINDOW**, **COUNTER** and **SINK**. The lines extrude in the **3D** and
**CSI 3D** views. Nothing is simulated.

**INTEL** is a dropdown at the top of the sensor rail rather than a panel over the map: a header
line that opens over the boards, so switching a layer never covers the map being read. Each row is
split the way the panel is read: the live count on the left under `LIVE`, and on the right under
`LOGGED` one dot per logged signal, coloured by the layer it belongs to, with a `SOME` / `ALL`
toggle for a sweep too long to draw whole - 27 dots a row, or up to 450 with `ALL`. The logged side
counts the phone's fetched drives as well as the desk's own session, because on a desk with no
board of its own the phone's sweeps are the only recorded traffic there is. Every row still carries
its own glyph and switches its layer when clicked.

```bash
./gradlew :desktop:run          # the window
./gradlew :desktop:test         # identity, band and session-export tests
./gradlew :desktop:packageMsi   # installer (packageDeb / packageDmg on the others)
./gradlew :desktop:createDistributable   # a runnable bundle in desktop/build/compose/binaries/main/app
```

Building the desk fetches one dependency that this licence does not cover: the BLE peer link is
`org.simpleble:simplejavable`, under BUSL-1.1 - free for non-commercial use, each release
becoming GPL-3.0 four years after it ships. That licence covers the desk build alone: the
Android APK, and so the F-Droid listing, links none of it.

| Panel | What it does |
| --- | --- |
| **INTEL** | the layer switches, opened from the header over the rail: `SAT`, `CYBER`, `AIR`, `UAV`, `MESH`, `ESP`, `WIFI`, `BLE`, live and logged counts, the feed's own status line, and the globe spin |
| **SENSORS** | every serial port on the machine; `LINK` opens one at 115200 and keeps it open, so a board that re-enumerates does not lose its banner. The chip, firmware and family are read from the console text only, so a C3 and a C5 are never confused |
| **SCAN** | the board's assignment, as the same plan strings the app writes (`WI-FI 2.4`, `WI-FI 2.4+5`, `BLE`, `WI-FI 2.4+5 + BLE`); 5 GHz is offered only when the banner named a C5 |
| **CONSOLE** | the live transcript, a verb box and the firmware's own quick verbs (`help`, `status`, `scanap`, `blescan`, `gps`, `reboot`) |
| **TELEMETRY** | every reply parsed by the app's parser: fix, satellites, HDOP, position, altitude, and the AP and BLE tables sorted by signal on the app's light blue -> dark blue scale. The **5 GHZ** count is the proof the C5's second pass ran: no single-band radio prints a 5 GHz network |
| **SESSION** | records every sighting with the board it came from and the fix that board had, then exports CSV or JSON through a native save dialog |
| **MAP** | the globe, the INTEL table over it, and a phone drive drawn as one dot per fix on the app's light blue -> dark blue scale. Drag to spin, `+`/`−` to size it, `◎` to reset |
| **LOG** | the phone's drives above every recorded sighting, newest first, each with `SHOW ON MAP`; the per-session counts and the same CSV/JSON exports |
| **SETUP** | the observer (a board's own fix, or a position typed in - the desk has no receiver of its own), the six CelesTrak groups, the two feed statuses, the link to the phone and its drives, and the cable import |

What goes down the cable is not chosen by the desk: the verbs come from the same
`Esp32Console.commandsFor` the handset calls, and the band menu from the same `ScanPlan`. The
parser, the plan model and the colour scale are the app's own code in `:shared`, not a copy, so a
network the desk logs is the same network the phone logs with the same fields. The desk never
flashes a board - that is still `esptool` and `firmware/build.sh`.

### Permissions

- **Precise location** — GPS fixes, and Android only returns Wi-Fi/BLE scan results with it.
- **Nearby Wi-Fi devices** (Android 13+) / **Bluetooth scan** (Android 12+).
- **All files access** (Android 11+) or **Storage** (Android 10 and older) - only for the cable
  folders: the grant that lets a drive another device put in `Documents/SignalIntelGo` be read
  back. It is asked for from the Log tab's USB share card (**ALLOW FILE ACCESS**), not at launch,
  and until it is given the app writes to and reads from its own folder instead.
- Location services must be switched on system-wide for Wi-Fi scanning to return anything.

---

## Using it

1. **Map** — the INTEL box is one table, drawn the same on the map and on the globe, with a row
   per category - **SAT**, **AIR**, **UAV**, **MESH**, **CELL**, **WATCH**, **CAM**, **KIWI**,
   **WIFI**, **BLE**, **SUB**, **PATH**, **SIG**, **PEER**, **ESP** - and two counts on each. **LIVE**, beside the
   label, is what is heard now, read as counts, because the screen is read for "how many" and a
   number is the honest way to say it when one category is in the hundreds and another is two.
   **LOGGED** sits at the right side of the table as its own column: what this phone has caught,
   per layer, from the sky and from every Wi-Fi network, Bluetooth device and sub-GHz hit the
   signal log holds - the same numbers as the Log tab, in the corner already being looked at.
   Tapping a row shows or hides that layer, and the Wi-Fi and BLE rows switch those radios
   (their tables clear, so the count drops to 0). A switched-off row keeps its numbers drawn and
   dims only its label, so "hidden" never looks like "nothing there". Tap any marker for altitude,
   range, RSSI/SNR, squawk, operator ID and so on. The `◎` button re-centres on you;
   `⊙` logs the current sky. Zooming out declutters automatically (see *Zoom behaviour*).
   `MAPS ↗` hands the current view to your phone's own map app (Google Maps and friends, via a
   `geo:` intent) whenever you want real street detail — the app's own tiles stay for the
   tactical view, so nothing is downloaded twice.
2. **Drive** — the record button starts a session. Live counters show fixes, distance,
   peak signal, distinct APs/devices, and the 5-bin histogram. The "Heard now" card carries
   its own Wi-Fi / BLE toggles next to the live radio counts; signal bars use the same
   scale as the path.
3. **Log** — saved drives with distance/peak counts; show one on the map, or export
   **GeoJSON** (track + per-fix points with `score`/`bin`) and **CSV**. The logged-entity
   registry exports too.
4. **Setup** — the top row arranges the screen: **MERGED** (one list, one scroll), **STACKED**
   or **SIDE BY SIDE**; then satellite groups, ADS-B radius, Meshtastic and MeshCore
   broker/topic, WADAMESH radio link (Wi-Fi address on port 5000) and direct transfer
   (address + session code), basemap (dark or streets,
   both keyless OSM), weak-dot filter, logging radius, permission status.

Basemap tiles are cached on disk, so a drive area works again offline.

---

## First responder edition

The responder card at the top of Setup turns the rig into a team tool. Everything is one switch
away, and every switch stays visible after a preset is applied.

### Mission presets

| Preset | What it does |
| --- | --- |
| **INCIDENT** | Fox hunt and team sync: command router on, peer link on, the Watcher set to a 5-minute intel update |
| **SAR RECON** | Full 5-colour wardrive: radios and aircraft on, recording started, weak dots kept |
| **SILENT** | Low-RF and offline: radios, mesh, peer and router off, GPS and cached map only |

Public WiGLE upload is off in all three. A drive stays on the team's own equipment until the
operator turns the upload on in the card.

### Team tag

A team tag (`MEDIC 1`, `A-12`) and a colour are the badge. The colour is on the card's icon and
on the mission notification, and the tag rides every peer and router message, so a desk can
tell whose phone reported a position.

### Encrypted links and the QR key

**GENERATE** makes a 256-bit key on the phone; **NEW KEY** does the same on the desk.
**SHOW QR** draws the key and team tag as one code. **SCAN QR** opens the camera and loads both
in one frame. With **Encrypt links** on, every BLE peer packet and every command-router message
is sealed with AES-256-GCM, and a receiver that holds a key drops unsealed packets. A key that
is wrong fails the tag instead of delivering damaged data.

The key is stored in the app's settings file on the phone. **PURGE MISSION DATA** is the wipe.

### Command router

Set a broker (`tcp://192.168.1.10:1883` on the vehicle or command router) and a topic prefix
(`signalintel/v1`). The phone publishes its position every ten seconds, each watch hit once a
minute and the active fox target, under `prefix/TEAM`. The desk's Setup has the same card: it
subscribes, draws the same key as a QR, and lists the team, the hits and the fox targets.

When the Wi-Fi link is gone the BLE peer link still carries the phone's fix, so a team that
drives out of coverage does not disappear.

### Blue force and targets

Agency equipment - Axon body cameras, TASERs, patrol-car routers and radio access points - is
labelled **BLUE FORCE**. Flock plate readers and Bluetooth trackers are **TARGETS**. The
responder card counts both, and the Watcher reads them in that order. The classification is a
label for the operator, not a claim about the owner of a radio.

### Purge

**PURGE MISSION DATA** stops the router, the peer link and the drive, then removes the drives,
the signal log, the logged entities, shared team intel, WiGLE downloads, SDR captures and the
mission key. Wired copies in `Documents/SignalIntelGo` are not touched.

## 3D Urban Scanner

The **3D** tab turns OpenStreetMap buildings around the phone into an orbitable 3D model.
The selected building is drawn as a blue hologram wireframe, like a cutaway, in both the 3D
view and the CSI 3D map. Every part uses a shade of blue, and the faces are see-through so
the inner lines stay visible. The **SOLO** button shows only the selected building and hides the
other buildings, streets and links. The wireframe shows the real footprint and height from
OpenStreetMap; it does not invent floors, people or furniture. Rooms, corridors, doors, entrances, exits, stairs and parking lots are drawn
only when OpenStreetMap has real public data for that building (`indoor=room|corridor|door|
stairs`, `level=*`, `entrance=*`, `amenity=parking`, or the older `room=*` scheme). Light blue is
doors, entrances and exits, and bright blue is stairs. If no indoor map or site data exists, the
viewer says so and draws only the shell. Nothing is generated. Other nearby buildings are
solid blue prisms. One finger orbits, pinch zooms, a two-finger drag moves the view.
On the PLAN page, **DRAW** opens a metre-grid sketch over the real footprint. The real footprint is squared up to the grid: its longest edge turns flat along an axis and every corner rounds to the 0.25 m grid, so the exterior lines up with the grid and with the drawn walls. The plan fills
the screen, with its rounded header on top. Drawing is point to point: tap a start point, then
each next point, and each line snaps to a 0.25 m grid. **ROTATE** turns the plan by 90
degrees on each tap.
The tools are **WALL**, **DOOR**, **WINDOW**, **COUNTER**, **SINK**, **FRIDGE**, **COUCH**,
**TABLE**, **TOILET**, **BATHTUB**, **BED**, **GARAGE**, **PORCH**, **STEPS**, **TRUSS**,
**CUT**, **METER** and **EDIT**. The tool header is small, with compact buttons.
WALL takes two points, then starts a new wall from the last point; END finishes the wall run;
DOOR, WINDOW, COUNTER, GARAGE, PORCH and STEPS take two taps; SINK, FRIDGE, COUCH,
TABLE, TOILET, BATHTUB, BED and METER take one tap. Furniture marks draw as simple shapes
with real sizes: fridge 0.8 x 0.75 m, couch 2.0 x 0.9 m, table 1.6 x 0.9 m, toilet
0.45 x 0.7 m, bathtub 1.7 x 0.8 m and bed 1.5 x 2.0 m.
**CUT** takes two taps on a drawn wall and removes the part between them, so one wall becomes
two shorter walls; doors and windows inside the cut part are removed too. PORCH and STEPS
snap to a drawn wall or the exterior wall line: PORCH adds a deck 2.4 m deep with 3 steps in
front, and STEPS adds just 3 steps that climb to the FLOOR height. Walls, garages and roof
trusses line up with the grid: each new line snaps flat along x or y, so the building sits
square on the grid and is not crooked. Small gaps and overhangs fix themselves: a wall end
near a crossing wall snaps to that corner, and two wall ends close together meet at one
point. **TRUSS** takes two points and draws a roof truss; the 3D view shows it as a wood
triangle on the wall top, and **EDIT** plus **DEL** removes it.
METER snaps to the outside of the building: it sits on the nearest outer wall, a little
clear of the wall on the outside. DOOR and WINDOW snap onto the nearest drawn wall or
onto the squared exterior wall line of the building, so they stay on the wall plane and sit

on the outer perimeter. Doors and windows keep their place on their wall when the wall

moves, and any small grid offset is pulled back onto the wall. Each wall, counter and garage shows its length in metres, and the
**LEN** row with - 0.25 and + 0.25 changes the last one by 0.25 m steps. **FLOOR** uses -
and + buttons and raises the floor in 0.25 ft steps up to 3.5 ft, like a foundation.
**FRAME** sets WOOD, BRICK or TRAILER for the wall thickness, and **1 STORY** / **2 STORY**
sets the wall height. **ROOF** sets the roof pitch in 5 degree steps from FLAT (0) to 60
degrees; a sloped roof is a gable roof over the drawn walls. **EDIT** picks a drawn wall, door,
window, counter, garage, sink, furniture or meter: drag an end to reshape a line, drag the line to move

it, drag a sink or meter to move it (a meter stays on its wall), and **DEL** removes the pick.

The **TURN** button turns a picked couch, bathtub or bed by 90 degrees on each tap, in 2D and

in 3D. The turn angle is saved with the plan.
When a wall moves, its doors and windows move with it and stay on the wall line. Sink and
meter marks can be picked and removed too. **UNDO** and **REDO** step back and forward through
every change, per building. One finger drags to pan, two fingers pinch to scale; FIT, +
and - change the view scale; CLEAR removes the lines. **SAVE** writes the plan to disk under
its own building file, so it loads again at the next start and shows in the 3D viewer over
that building. Any plan change also saves the plan. The drawn parts show extruded in the 3D view: walls to full
height on a dim blue foundation, doors to 2.1 m, windows above the floor, counters to 0.9 m,
garages to 2.4 m, porches as blue decks with their 3 steps, steps alone as 3 steps, furniture
as simple boxes on the floor, and meters as pale blue boxes high on the outside wall. All
these parts use shades of blue, and their faces are see-through so the lines inside stay
visible. WOOD walls show studs 16 in on centre with plates and headers over doors and
windows; the real exterior walls on the building footprint show the same stud framing;
floor joists show under the floor, 16 in on centre with rim joists around the edge. BRICK
walls show brick courses with staggered joints; TRAILER walls are thin metal. Drawn roof
trusses show as blue triangles at the roof pitch, or a low flat triangle when the roof is
flat.
It is keyless: one Overpass request (`way` and `relation` with `building`/`shop`) finds
candidate footprints with `building`, `building:levels`, `height` and `roof:shape`, and FEMA
USA Structures fills gaps in the US. Other keyless national layers are queried only inside
their coverage: LINZ (New Zealand), IGN BD TOPO (France, with height), PDOK BAG
(Netherlands), OS OpenMap Local Buildings (Great Britain) and LIST Building Footprints
(Tasmania, with height). GlobalBuildingAtlas (GBA) LoD1 comes from the pre-merged Parquet
mirror on Source Cooperative (Taylor Geospatial). The app reads small HTTP byte-range
requests for the row groups near the phone. It does not use raw Hugging Face GBA files and
does not call the GBA viewer server. GBA LoD1 mixes OSM and Microsoft footprints (ODbL
1.0) with Google Open Buildings and other sources (CC BY-NC 4.0); (c) Technical University
of Munich (Zhu lab), for non-commercial use.
The scanner sorts merged buildings by distance and maps the nearest 15 around the phone by
default. The BUILDINGS buttons select 15, 30 or 50 buildings for the next scan.
Ground height comes from AWS Open Data Terrain Tiles (Terrarium PNG, zoom 15), with
Open-Meteo as a fallback. Missing heights are estimated as levels x 3.2 m when levels are
tagged; a building with no height and no levels tag is shown with a 7 m default height and
the status names the source. The app does not query Overture raw files or the standalone
Microsoft and Google Open Buildings layers directly, because they are bulk downloads or
local records without a simple keyless point query. Their footprints still reach the app
through the GBA Parquet mirror. DOE BPD, Census permits and county portals are not fetched.
The scan starts when the phone has a fix and does not
cancel when the GPS updates. It sends a POST request and tries two fallback Overpass servers
if the main server fails or is busy. A request waits up to 150 s in total, because Overpass
queues a request before it scans. A busy or timed-out answer is not taken as an empty map.
While no scan has succeeded, the tab retries every 15 s, and it loads again after moving
more than 60 m. GPS restarts as soon as the first location permission is granted. Tap
`SCAN HERE` to force a new scan. If the map has no footprints within 600 m of the fix, the
search widens from 600 m to 2 km and then 5 km and merges the results until 24 buildings
are found, so homes, shops, schools and other nearby buildings are included. The header
shows the fix position, and the status names the position when no building is mapped
within 5 km.

- **3D**: blue wireframe of the selected building. Floors come from the `building:levels`
  tag only; untagged buildings are one level. Real rooms, stairs, doors, entrances, exits
  and parking lots from OpenStreetMap appear when mapped. One finger orbits, pinch zooms,
  two-finger drag moves. Tap a building in the list to select it.
- **PLAN**: real indoor map and site from OpenStreetMap when mapped: rooms, corridors and
  parking lots blue, doors yellow, stairs bright blue. One finger drags, pinch zooms, `FIT`
  resets the view. When the building has no indoor map or parking lots, the tab says so and
  draws nothing; no layout is generated. OBJ export of the building shell stays.
- **Exports**: OBJ mesh of the building shell through the Android share sheet.

The SIM tab is removed for now. The generated floor plan is no longer shown: rooms, stairs
and doors come only from mapped OpenStreetMap indoor data.

### CSI: channel state information

The **SignalSensor** firmware (ESP-IDF, ESP32-C3/C5, `CONFIG_ESP_WIFI_CSI_ENABLED=y`) turns on
Wi-Fi CSI at boot and streams one summary per received packet at up to four per second:

     CSI <bssid> <ch> <rssi> <variance> <doppler_hz> <subcarrier_b64>

`csioff` and `csion` on the console turn it off and on; `csi` prints frames and lines so far. The
payload is 32 pairs of bytes: amplitude (0-255) and phase (0-255 mapped to -pi..+pi). CSI needs
promiscuous mode, which the firmware enables while CSI is on.

The app parses the lines in `Esp32Console.parseScan` (`CsiParser`), without confusing them with
accurate AP or BLE rows, and folds them into `CsiTracker`:

- **Phase sanitization**: unwrap across subcarriers, remove the best-fit line (CFO and STO).
- **Motion / presence**: rolling amplitude variance across frames plus Doppler; a link is
  `MOTION` at variance >= 16 or |Doppler| >= 8 Hz.
- **Time of flight**: raw phase slope across subcarriers gives delay and one-way path length.
- **Angle of arrival**: ESPRIT on a uniform linear array (needs two or more antenna feeds).

On the **3D** tab a CSI link draws the first Fresnel ellipsoid between the observer and the
selected roof edge. **CSI MAP** draws a local map around the phone, for mapping a building and
its surroundings: loaded OSM footprints with the selected building outlined, a range ring for
each CSI link (ToF path length, or an RSSI estimate when ToF is not available), and a point
with a ray when angle of arrival is present (two or more antenna feeds). Colour follows CSI
variance; an amber ring marks motion. It works with or without loaded building data, needs a
GPS fix to place the map, and is an RF estimate rather than a wall scanner: one antenna gives
range only, AoA is relative to the antenna array, and RSSI range uses a 20 dBm source and an
indoor path-loss model. On **PLAN -> CSI**, rooms on the TX-RX line tint blue to amber to red as
CSI variance rises; the cyan line is the direct ray and amber lines are single-bounce wall
reflections. **SIM** shows the top link, ToF, AoA, Fresnel midpoint radius and the share of
wall crossings that cut into the Fresnel zone. The ATTaky field firmware does not carry CSI.

### ESP-SDR on the sensor boards

The SignalSensor firmware (`main/sdr_mode.cpp`) answers the ESP-SDR USB protocol on its console,
receive only: `SYNC`, `INFO` (`C3SDR`/`C5SDR`), `CAPS`, `RANGE?`, `LIMITS?`, `TRANSPORT?`,
`FREQ <MHz>`, `CAP16 <n> <rate>`, `GAIN`, `CAPPHASE`, `BANDWIDTH` and `RELEASE`. A session runs
until `RELEASE` or 3.5 s idle, pauses normal scans/CSI while it lasts, then returns to the normal
console. `CAPS` does not advertise `SPEC`, so the app captures `CAP16` burst IQ8 and computes the
spectrum on the phone.

- **ESP32-C3**: 2300-2600 MHz, 16 MHz burst capture.
- **ESP32-C5**: 2200-5800 MHz, 40/20/10/8/4 MHz burst capture.

## Known limits

- Remote ID parsing is best-effort: some broadcasters rotate payloads across advertisements,
  so a frame may carry only Basic ID or only Location. Fields are merged per BSSID as they arrive.
- Wi-Fi scanning is throttled by Android (4 scans / 2 min in the foreground); the app always
  reads the freshest table the OS will give and reports the reason when a scan is refused.
- Drone detection is BLE Remote ID only — no SDR/Wi-Fi NAN capture is implemented.
- The Meshtastic public broker is shared and rate-limited; use your own broker for serious work.
- MeshCore repeaters only appear where they advertise a position. WADAMESH has a share-location
  switch and it is off by some owners: those repeaters are listed in the MESH card with their
  role and hop count, but are not pinned anywhere, because this phone's fix is not theirs.
- The MeshCore feed reads only node adverts. Positions in `neighbors` messages are relative
  signal reports, not coordinates, so they add hops rather than placement.
- Recording stops when the app is stopped unless **Keep running** is armed in Setup. The mission service then holds GPS, logging, the peer link and the Watcher while the screen is off, at the cost of an ongoing notification.
- The responder split (blue force against targets) is a label on a watch hit, not proof of who owns a radio. A hit is still a lead.
- `api.adsb.lol`, OpenSky and OSM tiles are community services — respect their rate limits.

---

## Verification performed

- `./gradlew :app:assembleDebug` → **BUILD SUCCESSFUL**, `app/build/outputs/apk/debug/app-debug.apk` (≈19 MB).
- `./gradlew :app:testDebugUnitTest` → **384 tests, 0 failures**:
  - SGP4 (Orekit) + TEME→WGS-84 matches `satellite.js` reference positions within 0.05° / 5 km at TLE epoch, +10 min, +45 min.
  - GMST matches the reference implementation; geodetic round-trip; overhead look-angle.
  - Remote ID single message, message pack, service-data extraction, garbage rejection.
  - 5-bin scale boundaries, light-blue-at-weak / dark-blue-at-strong, dBm mapping, peak-vs-mean, GeoJSON/CSV contents.
  - Wired ESP32 boards: USB id/transport classification for GhostESP, ESP32 Marauder and Biscuit, and the
    console parser - NMEA GGA/RMC with hemisphere signs, labelled lat/lon/sats/HDOP/fix, sweep counts, a
    silent console staying unknown instead of zero, and merge across polls.
  - The cable folders: a delivery file is taken once and renamed, the mirror beside it is read
    without renaming anything, a drive this phone already holds is skipped, a file that cannot be
    taken is left in the folder and counted, and an empty `incoming` is not reported as drives
    already here just because the mirror holds this phone's own. A drive left in the other cable
    tree is taken as well, one dropped on the tree's root or carried in with a whole copied tree
    (`SignalIntelGo/SignalIntelGo`) is taken, and a file two roots both name is read once. A file
    that cannot be taken is left in place with its reason - unreadable, not a drive, newer build,
    store refused - and one moved aside is not reported again. A file in `wardrives` this phone did
    not write is a delivery rather than "this phone's own", a drive in a folder three deep is found,
    and a folder that cannot be listed is reported instead of counted as empty.
- `./gradlew :desktop:test` → **40 tests, 0 failures**: the desk's identity, band and session
  export, and the cable import - an export folder pulled twice without duplicating, a folder with
  no sessions, and adb's own device states and failure line.
- Live feeds reachable at build time: CelesTrak HTTP 200, `api.adsb.lol` HTTP 200.

Not verified: on-device runtime behaviour (no emulator or phone attached to this machine).
Scanning, map rendering, the All-files grant and the public cable tree must be exercised on a real
device.

---

## ESP32 sensor boards

An ESP32 on the dash is a second, independent sensor: it scans Wi-Fi and BLE itself, and with
a GPS module fitted it knows where it is. Boards reach the app two ways, merged into one
`ESP32` layer (mint green `#5BE49B`, chip icon):

**BLE, no pairing.** The board puts its telemetry in manufacturer-specific data under company
id `0xFFFF` (the reserved internal/test value), little-endian:

| bytes | field |
| --- | --- |
| 0-1 | company id `0xFFFF` |
| 2-3 | magic `53 47` ("SG") |
| 4 | version `01` |
| 5-8 | latitude x 1e7 (int32) |
| 9-12 | longitude x 1e7 (int32) |
| 13-14 | altitude metres (int16) |
| 15 | satellites in fix |
| 16 | HDOP x 10 (`0` / `255` = unknown) |
| 17 | battery % (`255` = unknown) |
| 18 | flags: 1 fix, 2 wifi count, 4 ble count, 8 moving |
| 19-20 | Wi-Fi networks in the last sweep (uint16) |
| 21-22 | BLE devices in the last sweep (uint16) |

25 bytes on air including the AD header, so it fits a legacy advertisement alongside a name.
A board with no fix sends flags without bit 0 and is drawn without a position instead of at
Null Island.

**MQTT, over Wi-Fi.** `{"id":"roof","lat":51.5,"lon":-0.12,"alt":32,"sats":9,"hdop":0.9,`
`"batt":82,"wifi":41,"ble":17,"fix":true,"fw":"1.0.3"}` on `skyward/esp32/#` (broker and
topic are editable under Setup → ESP32 sensors).

**USB, one cable.** Plug a board in and it is recognised without pairing: Espressif
native USB (`303a:1001`), CP210x (`10c4:ea60`), CH340 (`1a86:7523`) and FTDI bridges are
all opened at 115200 8N1 and asked who they are. ESP32 Marauder answers with its banner or
`@MARAUDER:{"protocol":1,...}`; GhostESP prints `GhostESP` and its verb list (`scanap`,
`bledetect`, `badble`, `karma`); Biscuit has no serial CLI at all and is identified by its
hardware signature - a Biscuit Pro/Ultra presents the C5 core and the WROOM module as two
serial ports at once. The **CYD** field firmware (the Signal IntelGo field tool for a
Freenove/ESP32 Cheap Yellow Display) prints `Signal IntelGo sensor field vX.Y.Z (Freenove CYD
2.8 ..., ESP32)` and a `CYD 2.8:` boot line; the app lists it as **CYD** with its version,
labels it `CYD` on the board card, and reads its `board:` and `touch:` status lines. The
**Attaky** field firmware (the Signal IntelGo field tool for the Attaky Cyber Deck Plus)
prints `Signal IntelGo sensor field vX.Y.Z (Attaky Cyber Deck Plus, ESP32-S3)` and a `board:
Attaky Cyber Deck Plus (ESP32-S3, 16MB)` status line; both the app and the desktop list it as
**Attaky** with its version and ESP32-S3 chip. The same firmware is ported to the Attaky Mesh
Deck Pager 1W 6X, whose banner names that board and which reports its GNSS fix on `gps` and
`status`. Both field firmwares send the status and sweep
transcript over the USB console only. The Watch is the only BLE peer: it sends live signal
counters to the app for its HUD. A board whose console stays quiet is still listed, as an
ESP32 on the bridge that was detected. Wired boards never age out; they leave the roster when
unplugged.

Recognition is not the end of it: a wired board is polled, not just identified. Every few seconds the
port is reopened, `gps`, `scanap` and the family's BLE verb (`bledetect` on GhostESP, `blescan` on
Marauder) are sent, and the reply is parsed as NMEA or as labelled output, so a board with its own GPS
module places itself on the map and can stand in for a handset with no fix. Anything a board has not
answered yet reads as an em dash, never as a confident zero, and a bridge with no CLI is simply listened
to. The HARDWARE panel shows the live AP and BLE counts, satellite count, HDOP, the board position and
the board's last console line. What a sweep names - BSSIDs, SSIDs, RSSI, channel and BLE
advertisers - joins the same Wi-Fi and BLE tables the handset's radios fill, so a board's
networks count on the map, in the INTEL table and in the drive record like any other
observation, and age out on the same fifteen-second window.

**GPS fallback.** While the phone has no fix of its own, a board reporting four or more
satellites stands in as the observer, so a cold handset still puts the map where you are. The
first real handset fix takes over again, and the behaviour is a switch.

## Freenove CYD 2.8 field firmware

`firmware/CydField` is a standalone touch-screen field build for the **Freenove ESP32 Display
2.8 (FNK0103, classic ESP32-WROOM-32E)**. It keeps the Signal IntelGo look on the built-in
320x240 / 240x320 screen and speaks the same 115200 8N1 USB console to the Android and desktop
apps.

- **Board variants:** FNK0103F uses the ILI9341 display (PlatformIO env
  `freenove_cyd_2_8`); FNK0103B uses the ST7789 (`freenove_cyd_2_8_st7789`).
- **Touch UI:** Wi-Fi 2.4 GHz and BLE sweeps, AP / BLE filter chips, detail pages with `HUNT`,
  `MON` (packet monitor locked to that Wi-Fi signal) and `ENUM` (BLE GATT), eight colour themes
  and landscape/portrait rotation.
- **Recon tools:** channels, probe watch, WPS and security surveys, alerts, Phantom honeypot AP,
  CSV export to microSD, USB PCAP stream, a live on-screen packet monitor and BLE spam (fake
  Apple, Microsoft, Samsung and Google adverts; packet formats adapted from Ghost ESP and the
  Flipper Zero ble_spam app authors).
- **Console:** same sensor verbs (`status`, `gps`, `scanap`, `clientscan`, `blescan`, `dump`
  and the recon verbs), so the existing app and desktop `SensorHost` parsers work without
  changes.

Build and flash with PlatformIO:

```sh
cd firmware/CydField
pio run -e freenove_cyd_2_8 -t upload --upload-port COM8
```

Every build release carries `Signal_IntelGo-CYD-<version>.zip` beside the APK and the desktop
installers. The zip holds both display variants with their bootloader, partition and app bins
and the flash offsets.

Full controls, tools and console notes: [`firmware/CydField/README.md`](firmware/CydField/README.md).

## Attaky Cyber Deck Plus field firmware

**Signal IntelGo Field — a radio scanner and field lab for the Attaky Cyber Deck Plus**

Signal IntelGo Field turns your Attaky Cyber Deck Plus into a handheld radio lab. It sweeps
Wi-Fi 2.4 GHz and Bluetooth Low Energy, shows what it hears on the touch screen, and sends
the same findings to the Signal IntelGo app and desktop over a USB-C cable. It has 19 tools,
two games, and no accounts, ads or internet connection.

### What it does

- A sweep lists nearby Wi-Fi access points, clients and BLE devices. One row is kept per
  address, and a signal leaves the list when it is no longer heard.
- Open a signal for details. **HUNT** repeats sweeps for that one signal and shows its
  strength on screen and on the RGB LED.
- On an access point, **SCAN CLIENTS** starts a client scan. On a BLE device, **ENUM**
  connects and lists its services and values.
- The screen works by touch, Core keys or the Gamepad. Every action on screen also has a
  button path.

### 19 tools in one menu

- **ESP-SDR — Microwave / 2.4 GHz Bands (1.84 GHz – 2.8 GHz via ESP32-S3):**
  a receive-only page with two modes and a footer toggle. The status line, Decoder
  `BAND` row and USB output label the tuned band:
  - **2.4 GHz (2.400–2.4835 GHz) ISM Band:** Wi-Fi, Bluetooth/BLE, Drone Remote ID,
    nRF24L01+ modules, RC controllers, Zigbee, and wireless cameras/audio.
  - **13-Centimeter Amateur Radio (2.30–2.45 GHz):** Ham radio satellites (like
    QO-100), weak-signal modes, and custom data links.
  - **2.5 GHz Band (2.5–2.8 GHz):** Raw spectrum/interference visibility.
  **VISUALIZER** shows the spectrum and waterfall: tune from 2300 to 2600 MHz by tap or
  swipe, zoom to 16, 8, 4 or 2 MHz and hold the view, and use it to see 2.5 GHz cellular
  or microwave energy spikes.   **DECODER** has four profiles. **OOK 250** and **FSK 250** use the narrowband
  250 kS/s path for OOK/AM and slow FSK signals (sensors, simple remotes and slow
  telemetry). They do not decode BLE or wideband links. **FSK 2M** and **FSK 4M** use the
  high-rate 4 MS/s path for BLE advertising, Drone Remote ID (BLE UUID `0xFFFA`), nRF24
  1/2 Mbps and 1/2 Mbps RC. It shows packets as hex and ASCII and sends each decoded
  packet as an `ESP-SDR PKT` line over USB. BLE labels show a device name only when a
  captured packet has a name field. Many devices send their name only in a scan
  response, so their address stays labelled `BLE ADV` until a scan response is captured.
  It can also play AM/NFM audio on the speaker. The app can use the ESP-SDR USB protocol
  for raw IQ. Wi-Fi, cellular LTE/5G and Zigbee OQPSK are not decoded by this decoder.
- **Honeypot AP:** an open bait network with a local captive portal, a hit counter and a
  client list.
- **Channels:** 2.4 GHz frame rate, noise and BLE advert count.
- **Probe watch:** clients that sent probe requests, by count and maker.
- **WPS survey** and **Security survey:** WPS state, auth type and PMF state for each
  access point.
- **Alerts:** passive monitors for deauth and beacon floods, evil twins, open bait APs, BLE
  floods, tool badges, Pwnagotchi and card skimmers.
- **Save CSV:** writes the AP, client and BLE tables to microSD.
- **PCAP stream:** sends a packet capture to the USB host while you run it.
- **Packet monitor:** live 802.11 frames with rate, type, channel and addresses.
- **BLE spam:** fake Apple, Microsoft, Samsung, Google or random adverts.
- **BLE watch:** nearby BLE devices with name, maker, link state and signal strength.
- **Hidden APs**, **Wi-Fi clients**, **Open Wi-Fi** and **SSID twins:** focused lists for each
  kind of finding.
- **BLE Phantom:** advertises as a keyboard, pairs, and runs a keystroke script from microSD.
- **Calculator:** a simple four-function calculator.
- **Arcade:** **GHOAZE**, a cyber server-room maze with four per-run layouts, 6 rooms and
  server racks where the 3 PCs scramble to new corners after each hack round while the
  map and the player stay in place, and **NEON RAID**, a space shooter with a swarm of
  ping bots, spambots and Trojan Horses, heavy Ransomware Nodes, Phishing Hooks that tether
  the ship, Logic Bombs, power-up drops and a DDoS Swarm bonus wave.
  Both save their high score and stop the radio while they run.

Use BLE spam and BLE Phantom only for authorized testing.

### Modules it uses

- **Core (required):** the touch screen, Wi-Fi and Bluetooth radios, Core keys and RGB LED.
  It has no GPS.
- **Media I/O:** the microSD slot for CSV files, the BLE Phantom script and an optional
  portal page, and the speaker for SDR listening and alert beeps.
- **Power module:** the battery level and voltage. USB runs the board without a cell.
- **Gamepad:** the D-pad, A/B/X/Y and shoulder keys work on every screen and in the games.
- **Keyboard:** it may stay attached, but no key on it is read.

It uses only the modules it finds. A missing module removes a feature, not a way to navigate.

### Privacy

Signal IntelGo Field has no accounts and no telemetry, and it never connects to the internet.
Settings stay in flash, and files go to microSD only when you save them. Only these leave the
board:

- the status and sweep text, over the USB-C cable to the app or desktop
- a packet capture, over the same cable while you run it
- radio signals only when you start them: the Honeypot AP, BLE spam, BLE Phantom, and the BLE
  link used by ENUM

There is no Bluetooth link to the app. No data goes to a server.

### Build and install

`firmware/AttakyField` is the field firmware ported to the **Attaky Cyber Deck Plus**
(Core: ESP32 1.0, ESP32-S3-WROOM-1U-N16R8, ST7789 240x320 mounted 180 degrees, FT6636
touch, Core keys, BOOT, Gamepad, RGB LED, Media I/O microSD and the Standard Cell battery
gauge). It keeps the Signal IntelGo rounded look and the same 115200 8N1 USB console and
recon tools as the CYD build, with the link to the app and desktop over USB only.

- **Navigation:** touch, Core buttons (D-pad, SELECT, L1, R2, POWER), BOOT and the
  Gamepad (D-pad, A/B/X/Y, L1/L2/R1/R2) all navigate. D-pad moves, SELECT/BOOT/A
  confirms, L1/X is the context action, R2/B goes back, POWER/Y/R1 sweeps and the
  Gamepad shoulders page.
- **One launcher bin:** the build produces an app-only `firmware.bin` starting at the
  ESP32 app magic `0xE9`. Copy it to the microSD card and install it from the Attaky
  launcher; the launcher writes it to the app partition at `0x10000` and repartitions
  when the app is larger than the current app partition. No bootloader or partition
  table is included.
- **Merged image for USB flashing:** each release also ships
  `SignalIntelGo-Attaky-CyberDeck-Plus-<version>-merged.bin` for flashing at `0x0`.
  It holds the Attaky launcher bootloader, a partition table with a 4 MB app slot and
  the same app at `0x10000`. The firmware is larger than the stock 1.5 MB app slot, so
  this is the file to use with the Attaky store, the browser flasher and esptool. The
  app-only bin at `0x10000` only works from the Attaky launcher.
- **Same field tools:** Wi-Fi and BLE sweeps, filters, detail pages, HUNT, MON, BLE GATT
  enumeration through NimBLE, channels, probes, WPS, security, alerts, Phantom honeypot,
  CSV export, USB PCAP, packet monitor, BLE spam, BLE Phantom, calculator, games, and the
  Visualizer / Decoder 2.4 GHz page.

Build with PlatformIO:

```sh
cd firmware/AttakyField
pio run -e attaky_cyberdeck_plus
```

Every build release carries `Signal_IntelGo-Attaky-<version>.bin` beside the APK, CYD
zip and desktop installers.

Full controls, hardware and console notes: [`firmware/AttakyField/README.md`](firmware/AttakyField/README.md).

## Attaky Mesh Deck Pager 1W 6X field firmware

**Signal IntelGo Field — the same field lab for the Attaky Mesh Deck Pager 1W 6X**

Signal IntelGo Field also runs on the Attaky Mesh Deck Pager 1W 6X: Core: ESP32 1.0 with
Expand: LoRa Pager 1W 1.0, Power: 6X Standard Cell 1.0 (6000 mAh) and Keyboard (Bottom) 1.0.
It has the same field tools, two games and rounded look as the Cyber Deck Plus build, plus
receive-only LoRa RF tools on the E22 radio.

- **GNSS:** the Expand has an ATGM336H receiver (GPS + BeiDou). The board listens on UART1
  at 9600 bps and reports the fix on `gps`, in `status` and on the status page.
- **Storage and feedback:** the microSD slot on the Expand holds the CSV exports and the
  BLE Phantom script. The passive buzzer on GPIO40 plays alert and confirmation tones, and
  the vibration motor on AW9523 `0x59` P14 is the vibration alert.
- **SDR listen:** the buzzer cannot stream NFM audio, so LISTEN shows `NO SOUND`. The
  spectrum and waterfall work as on the Cyber Deck Plus.
- **Controls:** touch and the Core buttons. The QWERTY keyboard may stay attached, but no
  key on it is read. This build has no Gamepad.
- **LoRa RF tools:** Tools row **LORA TOOLS** opens receive-only E22-900M30S tools:
  **SPECTRUM** (850-930 MHz spectrum analyzer with peak hold, span 80/40/16/4 MHz and a
  tap marker), **ACTIVITY** (LoRa CAD channel scan on the 868 or 915 band), **CAPTURE**
  (raw LoRa frames with RSSI, SNR, hex and ASCII payload) and **METER** (live RSSI with
  peak, average and minimum). The radio never transmits. It shares SCK, MOSI and MISO
  with the microSD, so the card is closed before the radio opens; its chip select (GPIO8)
  and reset (GPIO9) are parked from boot until a tool page opens.
- **No data loss:** the firmware writes only its own CSV files on the microSD card
  (`/wg_recon_aps.csv`, `/wg_recon_clients.csv`, `/wg_recon_ble.csv`) and never formats the
  card or deletes other files.
- **One launcher bin:** the build produces an app-only `firmware.bin` starting with the ESP32
  app magic `0xE9`. Copy it to the microSD card and install it from the Attaky launcher at
  `0x10000`.

Build with PlatformIO:

```sh
cd firmware/AttakyPagerField
pio run -e attaky_mesh_pager_1w_6x
```

Full controls, hardware and console notes: [`firmware/AttakyPagerField/README.md`](firmware/AttakyPagerField/README.md).

## Attaky Mesh Deck Junior field firmware

**Signal IntelGo Field — the same field lab for the Attaky Mesh Deck Junior**

Signal IntelGo Field also runs on the Attaky Mesh Deck Junior (the Attaky Mesh Deck build):
Core: ESP32 1.0 with Expand: LoRa / GPS 1.0 (Lora Junior, Ra-01SH SX1262 and ATGM336H
GNSS), Power: Standard Cell 1.0 or 1.1 and Keyboard (Bottom) 1.0. It has the same field
tools, two games and rounded look as the Cyber Deck Plus build, plus receive-only LoRa RF
tools on the Ra-01SH.

- **Gamepad added:** a Control: Gamepad (Bottom) 1.0 can chain on the bottom FPC cable
  beside the keyboard. The firmware reads both TCA9555 expanders (left `0x22`, right
  `0x26`): D-pad moves, A confirms, X or FN_R1 is the context action, B or FN_R2 goes
  back, Y toggles the scan, and L1/L2/FN_L1 and R1/R2/FN_L2 page lists and menus. Touch
  and the Core buttons work as before, and the keyboard stays ignored.
- **GNSS:** the Expand has an ATGM336H receiver (GPS + BeiDou) on UART1 at 9600 bps
  (RX 17, TX 18). The fix shows on `gps`, in `status` and on the status page.
- **LoRa RF tools:** Tools row **LORA TOOLS** opens receive-only Ra-01SH (SX1262) tools:
  **SPECTRUM**, **ACTIVITY**, **CAPTURE** and **METER** from 850 to 930 MHz. The radio
  never transmits. Its pins are NSS 8, reset 9, BUSY 16, DIO1 21 on shared FSPI SCK 5,
  MISO 7, MOSI 6; it is held in reset until a tool page opens.
- **No microSD, buzzer or vibration motor:** Expand LoRa / GPS 1.0 has none of them. Save
  CSV reports `no SD card`, BLE Phantom runs its built-in demo script, SDR LISTEN shows
  `NO SOUND`, and alerts use the screen and RGB LED.
- **One launcher bin:** the build produces an app-only `firmware.bin` starting with the ESP32
  app magic `0xE9`. Install it from the Attaky launcher at `0x10000`.
- **Merged image for USB flashing:** each release also ships
  `SignalIntelGo-Attaky-MeshDeck-Junior-<version>-merged.bin` for flashing at `0x0`.
  It holds the Attaky launcher 3.0.0 bootloader, a partition table with a 4 MB app
  slot and the same app at `0x10000`. The firmware is larger than the stock 1.5 MB app
  slot, so this is the file to use with the Attaky store, the browser flasher and
  esptool. The app-only bin at `0x10000` only works from the Attaky launcher.

Build with PlatformIO:

```sh
cd firmware/AttakyMeshDeckField
pio run -e attaky_mesh_deck_junior
```

Full controls, hardware and console notes: [`firmware/AttakyMeshDeckField/README.md`](firmware/AttakyMeshDeckField/README.md).

## Installing and updating without a cable or an SD card

Each build is published as its own release with its own file name - `Signal_IntelGo-1.2.0.apk`,
then `Signal_IntelGo-1.2.1.apk`, and so on. That is deliberate: one fixed file name per build
means the asset is deleted and re-uploaded on every push, and a download that overlaps a build
then resumes against a file that no longer exists, which is what leaves the phone stuck on the
last megabyte of a download it can never open. Take the APK from the newest release on the page
and the transfer always matches the file. A download that is already stuck will not recover:
cancel it in the browser downloads list before starting the new one.

Every push to `main` builds the app on GitHub Actions and publishes it as the latest release:

    https://github.com/WRLS6H05T/Signal_IntelGo/releases/latest

Open that link on the phone, download it and tap the file: Android installs it over the running
app. The page link never changes, so it can be bookmarked or kept on the home screen, and the
is replaced automatically on each push.

Builds are signed with the key committed in `keystore/signal-intelgo.jks` (settings in
`keystore.properties`) instead of a machine-specific debug key, which is what lets a GitHub
build replace whatever is already installed. The first build signed this way has to replace
the old debug-signed install once - uninstall the app, install this APK, and every update is
in place from then on. The key is committed deliberately: this is a personal side-load app, and
a stable certificate is the only way in-place updates work. Anyone with access to the
repository can sign an APK that Android will accept as this app.

The workflow runs the unit tests before it builds, so a red build never becomes a download.

## F-Droid

The same APK is published as an F-Droid repository as well, so a phone that already runs F-Droid
installs and updates it from the client instead of a browser download:

```
https://raw.githubusercontent.com/WRLS6H05T/Signal_IntelGo/fdroid-repo/repo
```

Add it under **F-Droid -> Settings -> Repositories -> Add** and paste that URL. `.github/workflows/fdroid.yml`
builds and signs the APK, runs `fdroid update` over it, and force-pushes the resulting `repo/`
directory to the `fdroid-repo` branch, which GitHub serves as a plain directory: `index-v1.jar` sits
beside the APK and the icons under `icons/`, so the client's relative paths resolve. That branch is
generated - it holds one commit per build, replacing the last, and nothing reads it but F-Droid. It
is a *simple binary repo*: F-Droid serves the APK that workflow built and never
builds the app itself. That APK is the same `assembleDebug` artifact the GitHub release carries,
signed with the same key and carrying the same `versionCode`, so the two downloads for one commit are
one binary and moving between them is not a reinstall.

The repository is signed with `fdroid/repo-key.jks` (alias `signal-intelgo-repo`). Its SHA-256
fingerprint is

```
84:82:0F:BE:82:69:1E:A8:DB:52:1F:78:AA:9A:6F:38:3F:B9:71:C3:D0:73:90:AE:CC:29:1E:91:D0:EA:D1:C8
```

F-Droid prints that fingerprint under the repository once it is added; if it differs, the index did
not come from this repository and the repo should be removed.

The index jars on that branch are signed with SHA-256, and the fingerprint above is unchanged by
it. fdroidserver signs `index-v1.jar` and `index.jar` with SHA1withRSA whatever the JDK supports -
its `signindex.py` says old clients can verify nothing stronger - while `entry.jar`, the index-v2
entry point a current client reads, is already signed with SHA-256 by apksigner. A JDK 21
`jarsigner` refuses a SHA-1 jar outright ("treated as unsigned"), so `fdroid/resign_index.py`
re-signs the two v1 jars with SHA-256 after `fdroid update`, re-reads the certificate fingerprint
before and after, and fails the run if it moved. Re-signing changes the digest algorithm and not
the certificate, which is what F-Droid pins, so no phone removes and re-adds the repository: the
only clients that lose anything are those too old to verify a SHA-256 jar signature, and those
are older than the Android 8 this app already requires. The key is committed on purpose, for
the same reason the app key is: CI has to sign an index with no human present, and a stable key is
what lets the client keep trusting the repo between builds. It signs only the index of a personal
repo whose app signing key is already in the repository, so write access to this repository already
meant the ability to sign an APK Android accepts as this app. To keep the key out of the repo
instead, generate a fresh keystore, hold it in a repository secret, decode it in the workflow and
point `fdroid/config.yml` at it - the fingerprint changes, so every user removes and re-adds the URL.

`fdroid/` holds the sources (config, `metadata/dev.skyward.rf.yml`, the keystore); `fdroid/repo/` is
generated by `fdroid update` and ignored by git. The listing names the licence the repository
actually carries - GPL-3.0-or-later, in `LICENSE` - because a listing that states something about
the code that the code does not say is the one line F-Droid will not publish.

### Listing it on f-droid.org

What the workflow publishes is a repository, not a listing: the client installs and updates from
that URL, but the app shows up in F-Droid's own search only once it is in the official catalogue.
That catalogue is built from `fdroid/fdroiddata/dev.skyward.rf.yml` here, submitted as
`metadata/dev.skyward.rf.yml` in a merge request against
<https://gitlab.com/fdroid/fdroiddata>. Nothing in this repository can open that request - it needs
an account there, and a reviewer reads the build before it is accepted - and the app is not there
today.

Two consequences worth knowing before opening it:

- f-droid.org builds the app itself and signs it with its own key, so the official listing is a
  different signature from this repository's APK and from the GitHub release. A phone moving
  between them uninstalls and reinstalls once; there is no update path across that boundary.
- Their builders compile the checkout, which contains the keys this repository publishes with
  (`keystore/`, `keystore.properties`, `fdroid/repo-key.jks`). They are no use to that build and a
  scanner flags them, so rotating them first is the cleaner route - at the cost of one reinstall
  for everyone on the current release.

Each new release needs a new `Builds` entry in that recipe: the version comes from the commit
count rather than a tag, so `versionName` is `1.2.<commits after the 1.2.0 anchor>` and `versionCode` is `git rev-list --count HEAD` plus one. Both come from `gradle.properties`.

## WiGLE

The WiGLE panel on the Log tab uses the API in full, with the API name and token from
<https://wigle.net/account>:

| Button | WiGLE endpoint | What it does |
| --- | --- | --- |
| UPLOAD CSV | `POST /api/v2/file/upload` | sends the logged signals as WiGLE's own CSV |
| VERIFY KEY | `GET /api/v2/profile/user` | confirms the key belongs to an account |
| LIST UPLOADS | `GET /api/v2/file/transactions` | every file this account has uploaded, newest first |
| KML / SAVE ALL KML | `GET /api/v2/file/kml/{transid}` | pulls the KML of one upload, or of all of them, into `data/wigle/` |
| SEARCH MINE | `GET /api/v2/network/search`, `/bluetooth/search`, `/cell/search` with `onlymine` | searches the observations this account contributed, paged with `searchAfter` |

The KML files are written into the same folder as the rest of the data, so they are copied off the
phone with it. WiGLE grants each account a daily query allowance; the panel makes one request per
button press, and pagination is a press of its own, so the allowance is never spent on pages
nobody asked for.

## Offline map

The map draws from a tile cache that fills as you pan. The **⇩** button on the map's right-hand
stack saves the ground around the current centre for use with no network: coarse zooms first
down to the zoom you are on, a few kilometres across, capped at a few hundred tiles. It reports
`SAVE 128/377` while it runs and `OFFLINE 377 tiles` when it finishes.

Saved tiles live in the app's `files/tiles_v2`, not `cacheDir`, so Android does not evict them to
reclaim space; **CLEAR TILE CACHE** in Setup removes them. The tiles come from OpenStreetMap's
volunteer servers, which is why the save is a neighbourhood rather than a country.

### Offline mode

Setup -> **Offline** is the switch for when there is no network at all. With it on, the globe and
the map draw the **GPS constellation and nothing else**: no aircraft, drones, mesh nodes, cell
towers, ESP32 boards, watch hits, logged signals or drive path. The element sets are the ones
already cached and the basemap is the tiles already saved, so nothing is downloaded and no feed
is polled - the aircraft, mesh, peer and weather clients are stopped when it goes on and started
again when it goes off. The phone's own GPS keeps running, because the receiver is local.

Only the GPS satellites are drawn, recognised by catalogue name (`GPS BIIR-2 (PRN 13)`,
`NAVSTAR 71` and the rest of the gps-ops group), because the cache stores element sets rather
than the group each one came from. The sky is only as full as that cache: with nothing saved,
offline mode shows no satellites until it is switched off once with a connection. The INTEL
header carries an `OFFLINE` flag so an empty layer is not mistaken for a dead feed, and the
map's **⇩** save button is hidden while it is on, since saving tiles is a download.

## Getting around

The tab bar is not a bar. Folded away nothing is reserved at all: the screen gets its full
height and the only thing left is one square button in the bottom-right corner, the same size
and border as the map's own buttons. Tap it for Map, Drive, Log and Setup; choosing a tab folds
it away again. The map's action stack and the scrolling screens leave that corner clear, so the
button never lands on top of a control.

## Clock and weather

Setup -> **Clock** -> **Live time** puts a running clock in the map's top-right corner. Tapping
it opens the weather at the GPS pin: conditions, temperature and what it feels like, humidity,
cloud, wind and gusts, rain right now, pressure, and the terrain height at the pin - a useful
second opinion on the map's own elevation. It comes from Open-Meteo, which needs no account and
no key, and is read at most every ten minutes (and again after moving two kilometres), so the
drop-down is current without being a fetch per tap. With the clock off, nothing is drawn and the
feed is never asked.

## Units

Setup -> **Units** chooses kilometres or miles, and Celsius or Fahrenheit. Distances are still
stored and computed in kilometres - the GPS, the satellite maths and the peer frames all speak
metric - and converted only where a number is written on screen, so switching units never
rewrites a saved drive or changes what the other phone receives. Wind and rain follow the
distance unit (mph and inches with miles, km/h and millimetres with kilometres), the terrain
height follows it too, and the temperature setting applies to the weather drop-down.

## Clock

The map's clock can show seconds or not - Setup -> Clock -> **Seconds**. With seconds off, the
hour and minute are drawn larger in the same corner, which is the size that reads from a dash
mount.

## Watcher

Setup -> **Watcher** turns on the voice. It listens **only between a tap on the status box and the
end of the command that follows**: nothing holds the microphone on between taps, so there is no
wake-word loop and no battery cost while driving. The box sits directly under the map's clock in
the top-right corner and shows the state - *tap to talk*, *listening*, *speaking* - and the last
phrase heard; the first tap also asks for the microphone if it has not been granted.

Tap, then say *intel report*, *open map*, *drive*, *log*, *setup*, *open menu*, *close menu*,
*start logging*, *stop logging*, *miles*, *kilometres*, *celsius*, *fahrenheit*, *mute*, *unmute*,
*sleep*. The name **"Watcher"** can be said first but is not needed; when it is said, the forms a
recogniser actually returns are accepted - "Watcher", "Wotcher", "Watcha", and the two words
"watch her".

**"Watcher, intel report"** opens as a call and answers in three parts, in this order: the
**connected devices** first - how many Flock cameras, Axon cameras, TASERs, patrol-car routers,
radio access points and trackers matched, and the nearest by name - then the **signal intel**:
Wi-Fi networks, Bluetooth devices, cell towers, mesh nodes, satellites and aircraft in range and
whether a GPS fix is held, and finally the **logged entities** the Log tab is counting -
satellites, aircraft, drones, mesh nodes, cell towers, ESP32 boards, watch hits, Wi-Fi networks
and Bluetooth devices. It closes on *Watcher out*. Whether recording is armed is not part of it:
what has been collected is the report, and "logging is off" three words before the sign-off was
heard as a second goodbye.

### Sub-GHz behind an ESP32

A wired GhostESP or ESP32 Marauder with a CC1101 fitted hears the bands the phone's radios
cannot. When the board's own console mentions the module (`cc1101`, `subghz`) the hardware card
says `Sub-GHz · CC1101`, and with the Setup switch on, the poll appends one configured command
to its sweep cycle - `subghz rx` by default, because the verb differs between firmware builds.

What comes back is parsed off the same transcript: a line needs both a carrier frequency in
300-928 MHz and a level, so a help text that merely lists the band adds nothing. Each carrier
is logged as one entity, keyed by frequency and keeping its strongest hearing, then drawn on
the map where the board was listening, counted in the Log tab as **Sub-GHz hits**, and read out
last in the Watcher's intel report. Carriers stay out of the WiGLE export: WiGLE wants a MAC,
an SSID and a channel, and a keyfob has none of the three.

### RTL-SDR and ESP-SDR

With the Setup switch on, plugging in an RTL-SDR (Realtek `0bda:2832`, or `0bda:2838` with an
R820T/R828D tuner) or an ESP-SDR board drops a spectrum panel open at the top centre of the map;
it folds back to a pill, and is not drawn at all when no receiver is attached or the switch is
off. The panel shows the live trace with its peak, the tuned centre and span, preset bands, and
**REC** / **STOP · SAVE**.

**ESP-SDR** support covers an Attaky Core (ESP32-S3 behind its CH340X USB-UART bridge) and any
ESP32 board running ESP-SDR on native USB. The app identifies the firmware with `INFO` at
2 Mbaud, tunes the 2.4 GHz band with `FREQ`, and reads either on-chip spectra (`SPEC`/SPC1 on
native USB) or `CAP16` burst I/Q over the Attaky bridge and computes the trace on the phone.
ESP-SDR presets are 2400/2412/2437/2462/2484 MHz; an RTL-SDR centre such as 433.92 MHz moves to
2437 MHz when an ESP-SDR board attaches. While the SDR switch is on, the ESP32 board watcher
yields a cable that ESP-SDR claims.

Stopping saves the capture: the averaged trace plus a waterfall strip, the centre, span, peak,
length and the fix it started on. The capture is pinned on the map as a small pennant and stays
there - tapping it opens the trace again without the receiver, which is why the spectrum is what
is stored rather than the raw I/Q. Captures live in `sdr/sdr_v1.json` beside the rest of the data.

The RTL-SDR is detected, opened and read as an I/Q pipe; programming its tuner (demod init and
the R820T/R828D PLL) is not implemented, so on real hardware that path reports that it is waiting
for I/Q instead of drawing an invented spectrum.

### Timed intel updates

Setup -> **Intel updates** has a switch, the interval - **3, 5, 7, 10 or 30 minutes**, the switch
off for never - and **WATCHER READS**: **INTEL**, **ENTITIES** or **BOTH**. **INTEL** is the live
table: the connected devices, the radios' counts and the fix. **ENTITIES** is the entity table:
what has been caught, per layer - satellites, aircraft, drones, mesh nodes, cell towers, ESP32
boards, watch matches, Wi-Fi, Bluetooth and sub-GHz hits. **BOTH** reads them in that order, which
is the default. The same choice decides what the report asked for by voice reads, so the two never
describe different tables. Each transmission opens as a call - *Watcher to operator,
intel update* - then reads the chosen tables, the GPS fix and whether a drive is running. It then
reads the **alert sightings**: how many watch hits appeared since the last update
and the three strongest of them, by family and signal strength. It closes on *Watcher out*, like
every other transmission, with the squelch either side and the tone from the same radio. The
interval is read again at the end of each wait, so moving it in Setup takes effect without a
restart; on a linked pair the larger screen's phone speaks, so the same report is not read out
twice.

There are two machine voices, **WOMAN** and **MAN** - the same Watcher, Watch Dogs' ctOS, one
pitched above the engine's natural voice and one well below it. A phone's text-to-speech engine has
one voice per locale and a pitch and rate dial, so the machine is carried by the pacing instead:
commas, semicolons and dashes become full stops, and a long report is read as a list of findings,
one idea per sentence. That is the honest limit of text-to-speech, not a clone of the performance.

Whichever voice is chosen, the **glitched delivery** stays reserved for the watch list: a Flock
camera, an Axon body camera, a TASER, a patrol-car router, a radio's access point or a tracker is
announced in the broken, slowed-down version
of that voice - once per device per five minutes, so a drive does not become a monologue. Everything uses
the phone's own recogniser and text-to-speech engine: no audio is written to a file and nothing is
sent anywhere. She listens while the app is open and the screen is on; a background listener would
need a microphone foreground service and its permanent notification, which this does not add.

The microphone is requested only when the switch is turned on, not at launch.

## Watch list

Bluetooth trackers - AirTag, Tile, SmartTag, Chipolo and the like - are matched by the name they
broadcast and drawn in violet alongside the cameras. A tracker's name is the only evidence, because
the strong ones rotate their address and encrypt their payload; the Apple and Samsung manufacturer
ids raise confidence but never match on their own, or every phone in the street would be a hit.

The radios also look for surveillance hardware and pin a match where it was heard: **FLOCK**
(Flock Safety ALPR cameras, including their `FS Ext Battery` packs and `Flock-XXXX` names),
**AXON** (body cameras), **TASER** (Axon conducted-energy devices), **ROUTER** and **RADIO**.
Each gets its own glyph and colour, a WATCH row in the INTEL table, and a marker card that says
how the match was made.

**ROUTER** is the car itself: the mobile router a patrol car carries - Cradlepoint, Sierra
Wireless AirLink, WatchGuard, a rugged Toughbook or Getac acting as the MDT - or the department's
own naming, `PD-MDT-7`, `SHERIFF 12`, `MOBILE-NET`. A vendor token marks the hit `router vendor
name` and is the one to trust; a name that only says *police* is `name only`, because anybody can
type SHERIFF into an SSID field.

**RADIO** is the access point a Motorola MOTOTRBO or APX radio raises for programming, matched on
`MOTOTRBO`, `TRBO-` or `APX-`. It is a radio, not a router, so it is announced as one.

The signatures are name-based, plus the XUNTONG Bluetooth manufacturer id (`0x09C8`) that
Flock's camera and battery hardware advertises. That is a lead, not proof: a camera that keeps
its name hidden, and any device whose address rotates, is indistinguishable from an anonymous
MAC. A hit marked `name + manufacturer id` is the one to trust. A handset radio reports no
bearing, so a hit sits at the phone's own fix with a small fixed offset - "somewhere within
radio range", not a triangulated position.

## Two phones, one picture: peer to peer

Setup -> **Two devices** links the phones over BLE. There is no host and no follower, and neither
phone assigns the other a sweep or rewrites its settings: the screen-size split alone decides that
the larger screen shows the globe and the smaller one the wardriving view.

**Sharing with** says whose phone is on the other end. **MY OWN DEVICES** shares the radios, the fix,
board intel, recording status and the entity table with another phone on the same setting.
**A FRIEND** shares the radios, the fix, board intel and the entity table with another phone on the
same setting, and keeps whether a drive is recording private. Drives are not copied automatically
over this link: a drive file still goes over the cable. Any file a person chooses with **SEND FILE**
can cross the link by hand, in either direction.

The choice is announced over the link with every message, and the entity table crosses only
between two devices that made the same one. A phone set to a friend and one set to your own
devices stay linked and still share the radios, fix and board intel; each PEER card then says the
other device is on a different setting, instead of the intel quietly stopping. The desk announces
no choice and still receives the table, matching the phone's setting.

Four things travel, the same way in both directions:

| What | Why |
| --- | --- |
| Wi-Fi and BLE sweeps | each phone's own radios, merged into both tables at the fix they were heard |
| the GPS fix | the other phone's position while this one has none |
| board intel | an ESP32 on one phone's cable is a radio on both |
| logged entities | satellites, aircraft, drones, mesh nodes and watch hits; fixed catches are drawn cyan on the map |
| chosen files | one file sent by hand with **SEND FILE**, up to 512 KB |

On Setup -> **Two devices**, **SEND FILE** opens the file picker on a phone and sends the chosen file
over the link. Snapshots pause while the file moves. A receiving phone saves it to
`Android/data/dev.skyward.rf/files/shared`, and **SHARE RECEIVED** hands the newest saved file to
another app. A desk saves it to `~/.signal-intelgo/shared`. Both ends must speak peer protocol
version 5; an older build drops the file messages.

The **PEER** card names the other phone, its Wi-Fi/BLE totals, its GPS and
cellular state, its board and whether it is recording, and how many entities it has shared. Its
fixed catches join the map and the globe in the layer they belong to, coloured cyan and labelled
`shared by the linked phone`, so the card never claims them as this phone's own. Satellite,
aircraft and drone catches stay in the shared table but are not placed on the map: their stored
position is where the other phone caught them, not where they are now.

A board's sweep is the one thing still assigned by hand: in each board's expanded **ESP32** card a
**SCAN** drop-down picks the band, and **GPS** is a separate switch because it applies to any band.
The choices follow what the board reports: 5 GHz is only offered on dual-band silicon (an
ESP32-C5), BLE only when the firmware has shown it sweeps BLE, and GPS only when a module has
produced a fix or an HDOP. A single-band board says so instead of silently offering a band it
cannot hear.

The **MESH** card now appears only when there is at least one node; with nothing attached the
space goes back to the INTEL table.

Satellite capture is fixed at **150 km** from the observer. The old slider is gone because a
wider radius captured most of the catalogue on every tick rather than anything overhead.

## BIRDS-3

The three BIRDS-3 1U CubeSats - NepaliSat-1 (Nepal), Raavana-1 (Sri Lanka) and Uguisu (Japan) -
were deployed from the ISS on 17 June 2019 and re-entered in October 2021. The app asks CelesTrak
for their catalogue numbers on every element-set refresh and gives them the same satellite glyph
as everything else, with a gold glow when caught, but there are no live elements to propagate, so
nothing is plotted today. They appear automatically if any of them is catalogued again.

## Drives: the cable, both ways

A recorded drive is a file, not an observation, so it is not copied automatically over the peer
link. Drives go over a cable (or by hand with **SEND FILE**), and everything at the end of one reads
it the same way: one JSON file per drive, named
after the drive's own id, so a second copy of the same drive replaces the first instead of
stacking a duplicate beside it.

There is no cable a handset can hold to another handset. An Android phone is a USB *host* to its
own peripherals, and the one device-to-device mode it has - MTP - is what a computer reads it
with; an app cannot be the far end of it from the phone side. So the host between two phones is a
machine: the desk, or any computer a handset is plugged into. What moves between the phones is a
folder.

**Out of the phone.** Every drive is mirrored into
`Documents/SignalIntelGo/wardrives/session_<id>.json` as it closes, and once when the app starts.
The Log tab's **USB share** card names every folder in play - `out · …/wardrives` for this phone's
drives, and one `in · …/incoming` line per folder it reads - with how many drives this phone holds;
**WRITE FILES NOW** rewrites them. `Documents` is public storage: a computer in **File transfer** mode shows the
folder, one handset browsing the other over MTP shows it, and
`adb pull /sdcard/Documents/SignalIntelGo` always works. Until the grant below is given the app
uses its own `Android/data/dev.skyward.rf/files/SignalIntelGo` instead, which Android 11 hides from
MTP and from file managers - the reason a drive written there reached nothing.

**One grant.** Reading a drive back needs it, because the system does not let an app read files
another device put in shared storage without one: **ALLOW FILE ACCESS** on the USB card opens
Android's *All files access* screen on Android 11 and newer, or asks for the storage permission
below that. Without it the card says so, and a drive copied into `Documents` cannot be read.

Both halves are one switch: Setup -> **Two devices** -> **Recorded drives over the USB cable**. On
is the default; off writes nothing into shared storage and imports nothing out of it, and leaves
the files already there alone.

**Into the phone.** Every tree the app owns is read - `Documents/SignalIntelGo` once the grant is
given, and its own `Android/data/<package>/files/SignalIntelGo` either way - and inside each one
the whole tree is walked three folders down, so a drive is found in `incoming`, in the tree's own
root, in a whole tree copied in from the other handset (`SignalIntelGo/SignalIntelGo/...`), in a
folder the copy arrived in (`incoming/<folder>/...`), and in `wardrives` beside the exported ones.
A tree is read even when it has no `incoming`: a tree copied off another handset can arrive with
nothing but `wardrives` in it, and a volume mounted read-only cannot be given one at all. Each is
read when the app starts, and by **TAKE FROM CABLE** on the same card.

That button also looks outside those trees, because a pull, a share or a drag-and-drop does not
always land where the app names: on every volume the phone can see - internal storage, a card, a
stick on the USB port - it looks two folders into the top of the volume, its `Documents` and its
`Download`, and three folders into any `SignalIntelGo` tree it finds there, and takes any file that
reads as a drive. A JSON that is not a drive is left alone and is not counted as a refusal, and the
card says how many files the search read.

A file is dealt with once: in a tree the app owns the drive is imported and the file renamed
`<name>.imported`, so a later pass does not read it again; a drive taken from anywhere else is left
exactly where it was found, because a folder the app does not own is not a folder to tidy. A
file whose drive this handset already holds is renamed the same way, with the drive left exactly as
it is, which is also what keeps a phone's own drive from coming back up the cable wearing somebody
else's name. A file that cannot be taken - a truncated or foreign JSON, or a write the store refused
- is left in the folder and counted instead, so the next pass still finds it. A drive taken in joins
the list under the card, tagged with where it came from, and is shown on the map or exported like
any other.

The card answers with what the delivery folder held, counted apart from the mirror: an `incoming`
nothing has written reads as **nothing waiting**, not as drives already here. Counting the two
together made an empty `incoming` report "no new drives", because `wardrives` is full of this
phone's own export on any handset that has recorded a drive - the card saying another device's
drives had all been taken when not one of them had arrived. Both trees are read, so the folder the desk
filled is looked at whatever the grant says: a tree this handset cannot reach - the public one before
the grant - is passed over, and the card says when All files access is off so a folder it could not
open is not read as an empty one.

The `in ·` lines report the last pass rather than only naming the folders: `… · 3 files`, or
`… · could not be listed` when the folder cannot be opened at all, which is a different answer from
an empty one and used to be reported as empty.

A file that cannot be taken is named for what stopped it, not counted anonymously: **could not be
read**, **not a drive file**, **written by a newer build**, or **the store refused it** (the write did
not land). One file is named outright, several are counted by reason. The newer-build case exists
because every drive carries `"schema"`, and a file whose number is later than this build's is refused
whole - drives are read with unknown keys ignored, so it would otherwise import looking complete and
arrive missing whatever the newer build had added. **MOVE ASIDE** renames the files that could not be
taken to `<name>.aside`, a name no pass reads, so the folder stops reporting a file that failed once
and will fail on every pass. Nothing is deleted: a drive from a newer build is still on the phone, in
the folder, under a name that says what became of it.

A drive dropped beside the exported ones instead of into `incoming` is taken as well. Which file
there is this phone's own is decided by its id, not by the folder: this phone's own export is read in
place and never renamed - the app rewrites those files whenever a drive closes - while a file in
`wardrives` this phone did not write is a delivery like any other, taken and renamed. That matters
because `wardrives` is the folder a person copying a drive off another handset puts it in, and every
file there used to be counted as this phone's own whether it was or not. Deleting a drive in the app drops its file from
every mirror, so it does not come back off the cable on the next pass.

**The desk in between.** Setup -> **USB FILE SHARING** finds a handset with `adb` (the SDK's own,
or whatever is on `PATH`), pulls the two folders above into `~/.signal-intelgo/usb-pull` and
imports what it finds, re-reading a phone that stays plugged in every fifteen seconds; `PULL NOW`
forces a pass. It then pushes every drive it holds into each plugged handset's
`Documents/SignalIntelGo/incoming`, and into the app's own folder as a fallback, skipping a phone
that has been given that drive already; how many it sent is in the pane's line, so a push the phone
refused is visible rather than silent. Two phones plugged into the desk therefore end up with each
other's drives without the link at all, and a drive the desk got from one of them does not come home
as a second copy, because the id is the same.

`adb` is the one USB path a JVM can read on Windows - MTP is a shell namespace, not a drive letter
- so without the SDK the pane says so, and a folder copied by hand still works: drop the session
files into `Documents/SignalIntelGo/incoming` on the phone, or beside the drives in
`Documents/SignalIntelGo/wardrives`.

The link keeps its wire for the live sweeps: nothing here needs Bluetooth, nothing here needs both
apps open, and the files survive the phone being switched off afterwards. The peer protocol is
version 4 - the one without the drive transfer - so a build that still offers or asks for a drive
is refused rather than linked into half a feature, and both ends must be the same build.

### Testing the link across three devices

A phone, a tablet and the desk, the same build on all three, the link switch on in each device's
Setup and Bluetooth on in Windows. The desk is always the central, and the phone and the tablet
both keep advertising while they are linked, so the desk attaches to whichever one answers first -
the card names the one it got.

The link line is `not linked · <note>` when there is no link and `<note> · <name>` when there is:

| The desk card says | What it means |
| --- | --- |
| `not linked · searching · N in range` | the desk hears `N` peripherals and none advertises the peer service: the other end's switch is off, or its app was killed in the background |
| `not linked · connecting to <address>` | one candidate is being probed - ten at most per round, strongest first and above -88 dBm |
| `linked · waiting for a snapshot` | subscribed; a phone that is awake answers within five seconds |
| `linked · subscription refused` | the link came up but the notifications were not accepted |
| `linked · N frames · nothing complete yet` | bytes arrive and do not assemble: the frames and the MTU disagree, which is not a radio fault |
| `linked · the other build does not speak this link` | a whole message arrived and would not parse: the two builds disagree on the protocol |
| `receiving snapshots` | the link carries and decodes; from here on a wrong number is intel, not transport |
| `linked · write refused · <reason>` | the desk's own requests are not being accepted |
| `not linked · link dropped · scanning` | the link died rather than stalled |
| `the other device is not taking the link's messages` | the far end never subscribed, so nothing queued on it can leave |
| `the other device has not sent anything back` | this side writes and hears nothing: half a link |
| `the other device refused the notification subscription` | the descriptor write failed three times |

The PEER card also prints one plain readout per link - `via Pixel · mtu 517 · sub yes` over
`sent 12 · heard 9` - read straight off the link: messages that fully left it, messages that
arrived whole, whether the far end took this phone's notifications (`sub n/a` on the end that
dialled, which waits on none), and the MTU it negotiated. Two phones side by side therefore say
which direction is dead: `sent 11 · heard 0` is a phone that cannot hear, and `sub no` on a
peripheral is one that cannot be heard.

Under it, `sats · wifi · ble · entities N kept of M`: `N` is what this desk holds, and it survives
the link dropping and the desk restarting, while `M` is the far device's total. A snapshot carries
eight entities at most, half its own and half what it was told, so `N` climbing by up to eight
every five seconds is the healthy shape rather than a slow link. `N` stuck at zero with `M` above
it is a device offering nothing; `receiving snapshots` with a frozen `N` while the other device's
own PEER card counts up is the third hop being starved.

### What a shown drive looks like

`SHOW ON MAP`, in the Log tab or in Setup's drives list, switches to the map, fits the camera to
the drive and draws it the way the handset draws it: one dot per fix on the app's five-bin
light blue -> dark blue scale (weak to strong, `SignalScale` in `:shared`), nothing painted between the dots,
and a small ring of dots around each fix for the radios heard there, coloured by their own dBm.
A 715-fix drive is 715 dots; past 900 the track is sampled evenly, as the phone samples it, and
the skipped dots sit under the kept ones. The camera fit inverts the map's own world scale against
the size of the map area, so a sweep recorded elsewhere lands on its streets rather than on a
continent.


## Moving the intel to another phone

Everything the app records is plain files in one folder:

```
Internal storage/Android/data/dev.skyward.rf/files/data
```

| Folder | Contents |
| --- | --- |
| `wardrives/` | one file per drive session |
| `signals/` | the per-signal log, with the fix each signal was heard at |
| `logged/` | the registry of what has already been captured |
| `settings_v1.json` | the settings |

Every drive is also mirrored, as it closes, into `Documents/SignalIntelGo/wardrives` - the same
session JSON, in the folder a cable and the desk's `adb` pull can both reach - or, before the
All-files grant, into the app's own `Android/data/dev.skyward.rf/files/SignalIntelGo/wardrives`,
which no cable can see on Android 11 and newer. It is a copy for sharing, not the recording: the
`data` folder above stays the truth.

To move it: the drives travel, and they are already written to `Documents/SignalIntelGo` - copy
that folder off in **File transfer** mode or with `adb pull /sdcard/Documents/SignalIntelGo`, and
drop the session files into the new phone's `incoming` folder, or beside its `wardrives`. The
`data` folder is app-specific storage, which Android 11 and newer keep out of MTP and out of a
plain `adb pull`, so it is not the folder to carry a drive in.

Uninstalling deletes that folder along with the app, so take the drives out before uninstalling.
Setup -> **Data folder** shows the exact path on the phone in front of you.

---

## Sensor firmware

`firmware/SignalSensor` is the sensor firmware for the two mini boards this project targets,
**ESP32-C3 Mini** and **ESP32-C5 Mini**. One ESP-IDF project, both chips, compiled per target.
The two-chip rig is a C3 host wired to a C5 radio, so the default build makes both images:

```
firmware/build.sh            # the rig: C3 host + C5 radio
firmware/build.sh c3         # the C3 host image
firmware/build.sh c5-radio   # the C5 5 GHz radio image
firmware/build.sh c5         # a standalone C5 (both bands, no host)
```

It needs an ESP-IDF checkout on `IDF_PATH` with `export.sh` sourced, so `idf.py` is on `PATH`. The
project uses `firmware/SignalSensor/partitions.csv` - one 3 MB factory app, because Wi-Fi, BLE and
GPS do not fit the default 1.2 MB OTA slot and updates arrive over the cable - and
`idf.py merge-bin` produces the image, which already places the bootloader at the offset the chip
wants (`0x0` on the C3, `0x2000` on the C5), the partition table at `0x8000` and the application
at `0x10000`. The script writes `firmware/out/esp32c3.bin`, `esp32c5-radio.bin` and a
`firmware.json` manifest (a standalone `c5` build writes `esp32c5.bin`).
`.github/workflows/firmware.yml` does the same in CI and uploads the rig images. Prebuilt 1.5.6
images are kept in `firmware/releases`: `SignalIntelGo-SignalSensor-C3-1.5.6.bin`,
`SignalIntelGo-SignalSensor-C5-radio-1.5.6.bin`, the standalone
`SignalIntelGo-SignalSensor-C5-1.5.6.bin` and the BLE-only
`SignalIntelGo-SignalSensor-C3-ble-1.5.6.bin`.

It was an Arduino sketch, and the port is about the radio: the wrapper only ever scanned the band
it happened to leave the radio in, so a C5 never reported 5 GHz. Under IDF the band is selected
with `esp_wifi_set_band_mode()` between two scans and BLE runs on NimBLE, so the advertisement
payload and the scan window are the numbers written in the firmware. The sketch is kept in
`firmware/SignalSensor/arduino/` as the reference for the wire format and is no longer built.

The app neither bundles nor writes these images: a board arrives already running **Marauder** or
**GhostESP**, and that is what the app talks to. These are for a bare board that has neither, and
one command puts one on it from a PC:

```
esptool --chip esp32c3 -p /dev/ttyACM0 write-flash 0x0 firmware/out/esp32c3.bin
esptool --chip esp32c5 -p /dev/ttyACM1 write-flash 0x0 firmware/out/esp32c5-radio.bin
```

What the firmware does, on the same wire format the app already decodes:

- advertises the telemetry as manufacturer data (company id `0xFFFF`, magic `SG`), refreshed
  every two seconds, with the fix flag only set once the GPS has one;
- sweeps Wi-Fi and BLE every thirty seconds, printing the lines the app's console
  parser reads (address, RSSI, channel, SSID) so a board's networks join the same tables;
- on the **rig**, the **C3 host** sweeps 2.4 GHz Wi-Fi and BLE itself, reads the GPS module and
  prints both radios' networks under its own fix. The **C5 radio** (`c5-radio`) sweeps only
  5 GHz, sends one `A <bssid> <rssi> <ch> <ssid>` line per network down the two link wires and
  heartbeats so the C3's `status` can say whether the wire is alive. A local `scanap` on the C3
  replaces its own 2.4 GHz rows and keeps the C5's 5 GHz rows, so the listing and `APs found:`
  carry both; 5 GHz networks arrive with their own channel numbers (36 and up);
- a standalone **ESP32-C5** (`c5`) sweeps both bands itself: one pass with the radio in 2.4 GHz
  and one in 5 GHz, because a scan only covers the band the radio is currently in. The
  advertisement is parked for those two passes, because a 5 GHz scan start is refused while
  BLE is advertising;
- reads NMEA on the GPS pin (the C3 host only; the C5 radio reports no GPS) and prints `APs
  found:`, `BLE devices:`, `GPS: fix 3D, Sats:`, `HDOP:`, `Lat:`, `Lon:` and `Alt:` in the
  shapes `Esp32Console` parses.

**GPS pin and baud are set from the app.** On the board's console:

```
gpspin 4
gpsbaud 9600
```

Both are written to NVS, so a board keeps its wiring across a reflash of the cable, and both are
also reachable as fields in the terminal panel. The firmware rejects pins that would break the
console on a mini board (the native USB pads) rather than accepting a typo silently.

### Setup -> ESP32 sensors -> SERIAL

One panel, over the USB connection the app already uses to identify boards:

- **CONNECT** takes the port away from the telemetry poller and opens it as a raw console -
  `help`, `status`, `scan`, `gpspin <n>`, `gpsbaud <n>`, `save`, `reboot`, plus anything else the
  firmware might understand. The poller resumes when the session closes.
- **RESET** pulses EN so a board that was already running reprints its boot log; a board on
  its own USB peripheral drops off the bus and is reopened automatically.

Firmware is not written from the app. A board arrives already running **Marauder** or
**GhostESP**, and the panel speaks that firmware's own commands; nothing is erased, flashed
or replaced over the cable.

---

## License

GPL-3.0-or-later. Copyright (c) 2026 WRLS6H05T. The full terms are in [LICENSE](LICENSE).

What that means in practice: you may read, change, build and run this code, and you may pass it on.
If you pass on a changed version, it has to carry this same licence and its source, so no copy of
this work can be taken closed. The licence gives no warranty and no permission to use the author's
name as a mark of the changed product.

One dependency is outside it: the desk's BLE peer link, `org.simpleble:simplejavable`, is under
BUSL-1.1 as noted above, and its own terms govern the desktop build. The Android app links none of
it.


---

<div align="center">
  <sub><b>W1R3L3556H05T</b> &nbsp;·&nbsp; <a href="https://fwstore.attaky.com/en/">Attaky</a> &nbsp;·&nbsp; <a href="https://github.com/WRLS6H05T/Signal_IntelGo">Repository</a> &nbsp;·&nbsp; <a href="https://github.com/WRLS6H05T/Signal_IntelGo/issues">Issues</a></sub>
</div>
