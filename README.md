# BubbleMap

**A live, Android Auto-style map for the OPPO Bubble (VBG01) magnetic screen, on any Android phone, no root.**

[🇻🇳 Đọc bằng tiếng Việt](README.vi.md)

BubbleMap draws a heading-up map with your route on the Bubble, shows Google Maps' turn banner on it, and keeps
going with the phone locked in your pocket or on the handlebar mount.

<!-- screenshots coming soon
| Main screen | Main screen (scrolled) | Patcher |
|---|---|---|
| ![Main screen](docs/images/en_main1.png) | ![Route, turns, style](docs/images/en_main2.png) | ![Patcher](docs/images/en_patch.png) |
-->

## What it does

- **Map + route on the Bubble.** Heading-up OpenStreetMap map that follows your GPS, with your route as a blue line
  and the distance left. It keeps running with the screen off.
- **Google Maps turns.** The next turn (arrow, distance, street) from Google Maps' navigation is shown on the Bubble.
- **One-tap destination.** Share any place from Google Maps to BubbleMap: it computes a motorbike route and starts
  Google Maps two-wheeler navigation for voice guidance.
- **Mirror mode.** Or mirror a square of your phone screen instead.
- **Built-in patcher (like Magisk).** Patches your own copy of the OPPO Bubble app on the phone. No PC needed.

## How it works

OPPO's own app already streams the phone screen to the Bubble (H.264 over Wi-Fi Direct) for its "live preview".
BubbleMap patches *your* copy of that app so the preview shows frames drawn by BubbleMap instead of your screen.
Pairing, the connection and the encoder stay OPPO's. The patch also keeps the preview alive when the screen is
locked, and keeps the picture centred when a camera is open.

## Requirements

- An **OPPO Bubble** (model VBG01).
- An **Android 12 or newer** phone (arm64). Root is **not** needed.
- The **"OPPO Bubble"** app from Google Play, installed. The patcher starts from it.
- **Google Maps** for voice and the turn banner (optional, but recommended).
- Mobile data for map tiles and routing.

## Install

1. **Install BubbleMap.** Download `BubbleMap-x.y.z.apk` from [Releases](../../releases) and open it. Allow
   installing from your browser or file manager if Android asks.
2. **Open BubbleMap** and allow *location* and *notifications*.
3. **Patch the OPPO app.** On the **OPPO Bubble app** card tap **Patch OPPO Bubble app…**, then:
   1. **Patch the installed app**. It takes about 10 seconds. (Or **Choose APK / APKS / XAPK file…** if you have one.)
   2. **Install patched app**. Allow BubbleMap to install apps if asked, confirm **removing the Play Store copy**
      (the signatures differ), then confirm the install.
4. **Open the patched OPPO Bubble app and pair your Bubble again** (removing the Play copy also removed the pairing).
5. **Turn banner:** in BubbleMap, card **Google Maps turns** → **Allow reading Google Maps turns** → enable BubbleMap.
   Also make sure **Google Maps' own notifications are on** (Settings → Apps → Maps → Notifications).
6. *(Optional)* If BubbleMap shows **Allow location "all the time"**, allow it. Then the map can start by itself even
   when BubbleMap wasn't open.

## Your first ride

1. **Pick the destination in Google Maps.** Search it, open the place, tap **Share → BubbleMap**. BubbleMap finds
   the coordinates, gets a motorbike route and starts Google Maps navigation to the same place.
2. **Start the Bubble.** With **Show the map automatically…** on (the default), just start the **live preview** in
   the OPPO Bubble app. Or tap **Send to Bubble**, which opens the OPPO app for you. Accept Android's screen-capture
   prompt: OPPO's app needs it, even though in map mode your screen is never recorded.
3. **Lock the phone and ride.** The Bubble keeps showing the map, the blue route, the next turn and the distance left.
   If you leave the route, BubbleMap finds a new one. It clears itself when you arrive.

## The screens

**Main screen** (top to bottom):

| # | What it is |
|---|---|
| 1 | State of the OPPO Bubble app: not installed / original (needs patching) / ✓ patched. |
| 2 | Mode: **Map + route**, or **Mirror screen** (a square of your screen; needs the screen on). |
| 3 | **Send to Bubble**: gets BubbleMap ready and opens the OPPO app, where you start the live preview. |
| 4 | **Show the map automatically**: the map takes over whenever the OPPO live preview starts. |
| 5 | Current destination and route (distance, time). **Clear route** removes it. |
| 6 | Also start Google Maps navigation when you share a place (voice + turn banner). |
| 7 | Reading Google Maps turns: on/off, and the next turn. |
| 8 | Map style. **Dark** saves the Bubble's battery; **Liberty** is easiest to read in sunlight. |

**Patcher:** (1) patch the installed OPPO app, (2) or patch an APK/APKS/XAPK file, (3) install the result,
(4) or save it to `Download/BubbleMap`.

## Troubleshooting

- **The Bubble shows the camera preview, not the map:** check the OPPO card says **✓ Patched**, and that BubbleMap is
  *Ready* (or that automatic mode is on).
- **The map doesn't move indoors:** that's normal; wait for a GPS fix outside.
- **No turn banner:** notification access for BubbleMap must be on, Google Maps notifications must be on, and Google
  Maps navigation must be running.
- **No route:** you need mobile data. The *Route* card shows what went wrong.
- **"This OPPO app version isn't supported yet":** OPPO changed its app. Please open an issue with the version
  (Settings → Apps → OPPO Bubble).
- **Google Play wants to update the OPPO app:** it can't update the patched copy (different signature). To move to a
  new OPPO version: remove the patched app, install the new one from Play, and patch again.

## Patching on a PC (advanced)

`patch/patch.ps1` does the same as the in-app patcher with apktool on Windows: it pulls the app from your phone over
adb, patches it, and signs it with the key from `BubbleMapApp/keystore.properties`. That has to be the key your
BubbleMap build is signed with. See the comments at the top of the script.

## Building

Open `BubbleMapApp/` in Android Studio, or run `gradlew assembleRelease` (JDK 17+). To sign with your own key, create
`BubbleMapApp/keystore.properties` with `storeFile`, `storePassword`, `keyAlias` and `keyPassword`.

## Privacy

BubbleMap has no accounts, ads or analytics. It contacts:

- **OpenFreeMap** for map tiles (the area you're looking at);
- **Valhalla (FOSSGIS)** for routes (your position and the destination);
- **Google's link service**, to read the coordinates of a place you share;
- **Nominatim (OpenStreetMap)**, only when a shared place has no coordinates.

The patch-signing key is created in the Android Keystore and never leaves your phone.

## ⚠️ Disclaimer

- **BubbleMap is not affiliated with OPPO or Google.** "OPPO" and "Bubble" are trademarks of their owners.
- **BubbleMap contains no OPPO software.** You patch your own copy of the OPPO Bubble app on your own device, for
  interoperability. **Please don't share patched APKs.**
- **If you get lost, it's on you, not us. 🙂** The maps and routes come from free, community-made data. They can be
  wrong, outdated or simply weird. If BubbleMap sends you down a dead-end alley, into a rice field or the long way
  round, we're sorry, but **we're not responsible**.
- **Ride safely.** Always follow traffic signs and the law. Don't stare at the Bubble while riding: glance, or pull
  over to check.
- Provided **as is**, without any warranty (see [LICENSE](LICENSE)). **No commercial use**: see the license below.

## Credits & licenses

**License: [PolyForm Noncommercial 1.0.0](LICENSE).** You may use, change and share BubbleMap for any
**noncommercial** purpose (personal use, hobby, study, nonprofits). **Selling it, or using it in a commercial
product or service, is not allowed.** If you share it or a modified version, keep the `Required Notice` line.

BubbleMap uses [MapLibre Native](https://github.com/maplibre/maplibre-native)
(BSD-2-Clause), map data © [OpenStreetMap](https://www.openstreetmap.org/copyright) contributors (ODbL) via
[OpenFreeMap](https://openfreemap.org), routing by [Valhalla](https://github.com/valhalla/valhalla) on the
[FOSSGIS](https://fossgis.de) server, [ARSCLib](https://github.com/REAndroid/ARSCLib) (Apache-2.0),
[smali/dexlib2](https://github.com/google/smali) (BSD-3-Clause), apksig (Apache-2.0), and AndroidX / Material
Components (Apache-2.0).
