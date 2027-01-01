# AMRI OS — modern EV-style system for the K2501 car head unit

<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="app/src/main/res/drawable-nodpi/logo_amri_en.png">
    <img alt="AMRI OS" src="app/src/main/res/drawable-nodpi/logo_amri_en_ink.png" width="360">
  </picture>
</p>

**AMRI** = **A**utomotive **M**odern **R**esponsive **I**nterface (Arabic: **عمري**). Formerly called *Aura*.

An EV-inspired home screen with **the owner's own car in 3D**, **built-in maps with turn-by-turn navigation**, a **music
player** that also shows and controls **Bluetooth music from the phone**, light / dark / automatic themes, app drawer,
settings, a boot animation (the car, then the AMRI OS logo; the app installs it into the firmware's own "dynamic logo"
file, so it comes with updates from the screen) and an **in-app updater that pulls releases from GitHub**, packaged as a minimal ROM patch for the
**K2501** head unit (NWD firmware, Allwinner T507, Android 10, 1024×600). Arabic-first docs: [README.ar.md](README.ar.md).

![Home, dark](docs/screenshots/home-dark.png)
![Home, light](docs/screenshots/home-light.png)

| | |
|---|---|
| ![Arabic](docs/screenshots/home-ar.png) | ![Controls](docs/screenshots/controls.png) |
| ![Navigation](docs/screenshots/maps-ar.png) | ![Music](docs/screenshots/music-ar.png) |

* `app/` — the AMRI OS launcher (package `com.abdllh.aura`; Kotlin; the only library is [MapLibre Native](https://github.com/maplibre/maplibre-native)
  for the map). The car is a pre-rendered turntable (180 frames, one every 2°, kept in the GPU and drawn by it) that you
  can turn with a finger; see [docs/DEV.md](docs/DEV.md) for how it is made (`tools/car3d`). **A voice
  assistant**: say its name ("سندباد" or "غرندايزر", chosen in Settings; heard on the unit itself, nothing to record first), then ask in Arabic: cooler, more fan, change the song,
  volume 20, take me home, call somebody, when is the next prayer; two things in one sentence too. Long-press an app in the app list to uninstall apps a
  dealer installed on the unit (even ones that made themselves device administrators).
* AMRI Maps: search, route preview, turn-by-turn guidance with Arabic/English voice prompts and rerouting, on free
  OpenStreetMap services (OpenFreeMap tiles, Photon search, OSRM routing), and **offline in Jubail, Dammam and Khobar**: one
  download (*Settings → Navigation → Offline map*, ~35 MB) brings the map with its streets and places, search (indexed
  on the unit) and routing (BRouter running on the unit) without internet. **The owner's own additions** — street
  speed limits, speed cameras, traffic signals and bumps — are drawn in a small map editor on the PC
  (`tools/map-editor/map-editor.bat`), published with one button, and picked up by every unit (*Settings → Navigation →
  Map additions → Update*): the limit shows as its sign while driving, a camera or a bump ahead is announced. A camera
  can also be marked from the car: one press of the camera button on the map while passing it (kept on that unit;
  the button can be hidden in *Settings → Navigation*). The Wi-Fi is on as soon as the car starts, also after the unit
  powered off (the firmware leaves airplane mode on then). AMRI Music: the unit's storage
  and USB sticks, plus the phone's Bluetooth music through the firmware's own Bluetooth module (covers looked up online by
  title and artist, YouTube Music's catalogue first, which also gives the song's length; with **Naghm**, the owner's own iPhone player, the song's real time, its cover and seeking from the screen; the lyrics follow the car's speakers once the **Bluetooth sound delay** is set, in Settings or by holding a line the moment it is heard; the lyrics the phone found show on the screen too, and a tap on a line moves the song there), **YouTube Music as a third
  source**: its catalogue is searched from AMRI Music and the song is played by the YouTube Music app on the unit,
  with its real time and position, synced lyrics that can take the whole screen; the steering wheel's music button opens it (and,
  pressed again inside it, goes back to the home screen). A phone call shows as AMRI's own card over any screen (who,
  decline and answer, then the time and hang up) in place of the stock window, and rings with AMRI's own ringtone
  (*Settings → Display & sound → Calls*). The volume controls drive the unit's real (MCU) volume,
  and AMRI's own volume display replaces the stock bar for the wheel and panel buttons (none for changes made on the
  screen). The dock holds the apps you pin to it, and the home screen shows the gear (P R N D: R from the reverse wire,
  the rest from the car's CAN box when it reports it). ZLink (CarPlay) stays off until it is opened, and the Wi-Fi is
  kept out of power saving, reconnected within about half a minute when it loses its internet (an iPhone hotspot stops
  passing traffic until the client reconnects), and logged (*Settings → Vehicle & system → Internet*: every drop with
  its cause and a short technical snapshot). *Settings → Vehicle & system → Power*
  turns the unit fully off now, or at every ignition-off instead of sleeping, through its own power controller.
* `rom/` — the ROM tooling: overlay files, boot script, workshop that builds the image inside an Android emulator,
  block-patch generator, and the installers (`rom/flash`): **`install-linux.sh` / `aura-install.py` for Ubuntu/Linux**
  (finds the unit on the network by itself, needs only Python 3) and `aura-rom.ps1` + `.bat` files for Windows.
* Releases contain `aura-<ver>.apk` (used by the in-app updater) and `aura-rom-<ver>.zip` (the installer pack, Linux and Windows).

### Installing from an Ubuntu laptop

```
unzip aura-rom-1.5.0.zip -d aura && cd aura
# laptop and unit on the same network, e.g. the laptop's own Wi-Fi hotspot
./install-linux.sh            # finds the K2501, shows its state, asks for YES, installs, restarts, checks
./install-linux.sh status     # only look
./install-linux.sh restore    # put the stock firmware back
./install-linux.sh rollback   # back to the previous AMRI version, keeping its data (1.19.1 and newer; no pack needed)
```

It only ever touches a unit that reports itself as a K2501, writes nothing unless the system partition is exactly the stock
image (or an interrupted run of this patch), writes in a crash-consistent order, and verifies the result. A unit that already
runs an older pack is updated from the screen (*Settings → Software update*); to move it to a newer *pack*, run `restore`
with the old pack first. Not tested on a real unit yet: see the notes in [README.ar.md](README.ar.md) and [docs/DEV.md](docs/DEV.md).

AMRI OS is an independent design inspired by modern EV interfaces; it is not affiliated with any car maker.
See [NOTICE](NOTICE) for third-party notices.
