# my-tv-home

A calm, full-screen home screen for an Android TV: clock, local weather, a dock of the streaming apps
actually installed on the TV, and bundled landscape/architecture photography with frosted-glass panels.
Native Kotlin + Compose for TV, built for a low-end panel (32-bit ARM, ~1 GB RAM, 1280×720, Android TV 11).

It is an app that is also registered as a Home app. On this TV the owner chose to **disable** (not uninstall)
the stock *Android TV Home* launcher so TV Home is the real system Home; re-enabling it is one setting away
(see *Recovery and rollback*).

## What works (verified on the real TV — see PROGRESS.md for evidence)

| Feature | Notes |
|---|---|
| Clock & date | System timezone/locale, 12/24 h from system setting, works offline |
| Weather | One city (Mumbai), current + 3-day forecast from Open-Meteo; cached, refreshed every 30 min while visible; shows "Offline · last updated …" honestly |
| Dock | Apps discovered from `LEANBACK_LAUNCHER` on the device (no guessed IDs); streaming apps first; reorder / hide via **Arrange**; **All apps** shows everything incl. hidden |
| Backgrounds | 5 bundled CC BY-SA photos (works offline), picker, optional daily rotation, transitions on/off (also off when system animations are off) |
| Glass | Frosted panels without RenderEffect (API 31+): a 160×90 pre-blurred copy of the photo is drawn under each panel |
| Remote | D-pad everywhere, visible two-tone focus ring, Back closes overlays and returns focus to the button that opened them, no touch needed |
| Home button | With the stock launcher disabled, TV Home *is* the system Home. The accessibility service remains as a backup for when the stock launcher is enabled (Home → TV Home, hold → Google TV home) |
| HDMI inputs | HDMI ports appear as dock tiles (names from the TV's input settings, HDMI-CEC device names when present); opens the TV's own input app |
| Screensaver | *TV Home* screensaver: slideshow of backgrounds + family photos, drifting clock, weather, AQI, rain alert; dimmed at bedtime |
| Weather extras | Sunrise/sunset, rain alert (≥ 50 % within 6 h), air quality on India's AQI scale (estimate from modelled 24-h PM2.5/PM10) |
| Now playing | Card under the clock with play/pause/next/open, for apps that keep a media session in the background (needs Notification access; notifications are never read) |
| Sleep timer | More › Sleep timer (15/30/60/90 min) or from the phone; warning card 1 min before over any app; any button cancels; standby via the accessibility "lock screen" action |
| Bedtime | 22:00–06:00 the home screen and screensaver are dimmed (Backgrounds › Bedtime dim) |
| Phone remote | LAN-only web page served by the TV: open apps/inputs, Back/Home, volume, play/pause, sleep timer, messages on the TV, family photos (show now / set as background / delete). Paired by QR code |
| Memory | More › *Free up memory* closes background apps (shows MB available / freed). *Auto-clean* at standby & screensaver: on TV Home closes all background apps; inside an app keeps that app and closes the rest |
| Phone D-pad | Arrows / OK on the phone page (hold to repeat), via TV Home's debugging access; typing via Google's *Google TV* app |
| Lights | Not applicable (no smart lights) |

Measured on the TV (release build): cold start 0.8–1.1 s; idle ~21 MB PSS, 0 % CPU.

## Repository layout

```
android/            Android TV app (Gradle, Kotlin, Compose for TV)
  app/src/main/java/com/mytvhome/
    MainActivity.kt   state, lifecycle, weather refresh, package-change receiver
    Apps.kt           launchable-app discovery, ordering, launching
    Weather.kt        Open-Meteo client + WMO code labels (city list lives here)
    Backgrounds.kt    asset loading + cheap box blur for glass panels
    HomeKeyService.kt accessibility Home-button redirect
    ui/               Home screen, glass modifier, overlays
  app/src/main/assets/bg/   bundled photos + manifest.json
tools/
  phonecam/         temporary private phone-camera watcher (dev only)
  tvctl.py          ADB screenshot / key helper (dev only)
  backgrounds.py    fetch + crop freely licensed photos, write credits
  backgrounds.json  the curated list
docs/               credits, future architecture
private/            git-ignored: signing key, device inventory, logs, camera frames
```

## Setup (Windows, PowerShell)

Requirements: JDK 17, Python 3.12, `adb`, git. The Android SDK is installed by the new `android` CLI
(the cmdline-tools `sdkmanager` now forwards to it):

```powershell
$sdk = "$env:LOCALAPPDATA\Android\Sdk"
# after unzipping cmdline-tools into $sdk\cmdline-tools\latest
& "$sdk\cmdline-tools\latest\bin\android.exe" --sdk=$sdk sdk install platforms/android-35 build-tools/35.0.0
"sdk.dir=$($sdk -replace '\\','/')" | Set-Content android\local.properties
```

Gradle note: on this network Java timed out over IPv6, so `android/gradle.properties` sets
`-Djava.net.preferIPv4Stack=true`. For the very first wrapper download also set
`$env:JAVA_OPTS='-Djava.net.preferIPv4Stack=true'`.

Signing: create a key once, **outside Git**, and keep it — updates must be signed with the same key.

```powershell
keytool -genkeypair -keystore private\tvhome-release.jks -alias tvhome -keyalg RSA -keysize 3072 -validity 10000 -dname "CN=my-tv-home"
# then private\keystore.properties:  storeFile=tvhome-release.jks / storePassword=… / keyAlias=tvhome / keyPassword=…
```

Without it the release build falls back to the debug key.

## Build and install

```powershell
cd android
.\gradlew.bat :app:assembleRelease
adb -s <TV_IP>:5555 install -r app\build\outputs\apk\release\app-release.apk
adb -s <TV_IP>:5555 shell am start -n com.mytvhome/.MainActivity
```

Use the release build on the TV: the debug build of Compose is several times slower on this hardware.

## Make the Home button open TV Home

On this firmware the stock launcher always wins the HOME intent (it declares a higher priority), even after
choosing TV Home in the system's *Default home app* screen — tested and documented in PROGRESS.md. So TV Home
uses an accessibility service instead:

**Settings → Device Preferences → Accessibility → Services → TV Home – Home button → Enable → OK.**

Android shows its generic warning for any key-filtering service. This one only acts on the Home key and on
which app's window comes to the front (package name only; it cannot read screen content). Source:
`HomeKeyService.kt`.

Behaviour once enabled:
- Home (short press) → TV Home
- Home (hold ~1 s) → Google TV home
- Wake from standby → TV Home (the stock launcher starts itself on standby; the service replaces it only if it is
  what comes to the front after waking — an HDMI input or live TV is left alone)
- Cold boot → TV Home once the service connects
- Back from a streaming app's root → TV Home

## Using it

- **Dock**: Left/Right, OK to open. Long-press OK on a tile (if the remote supports it) or **Arrange** to move/hide.
- **Arrange**: OK on a tile → Move (Left/Right, OK to drop) / Hide / Show. Back or **Done** to finish.
- **Backgrounds**: pick a photo; toggle *Rotate daily* and *Transitions*.
- **All apps**: every launchable app, including hidden ones.
- **More**: Android settings, *Open Google TV home*, Home-button status (opens Accessibility), credits.

### Change the backgrounds

Edit `tools/backgrounds.json` (Commons/Wikipedia file titles with a free license), then:

```powershell
tools\.venv\Scripts\python.exe -I tools\backgrounds.py build   # writes assets/bg + docs/BACKGROUND-CREDITS.md
```

Only CC0 / public-domain / CC BY / CC BY-SA files are accepted; author and license are recorded automatically.
Keep the set small (each 1280×720 JPEG is ~250–350 KB in the APK and ~3.7 MB decoded).

### Change the weather city

Edit `CITIES` in `Weather.kt` (city-level coordinates only).

## Current Home setup on this TV

The stock launcher `com.google.android.tvlauncher` ("Android TV Home") was disabled for user 0 at the owner's
request: `adb shell pm disable-user --user 0 com.google.android.tvlauncher`. It is not uninstalled; its data and
updates are kept. HOME then resolves to `com.mytvhome/.MainActivity` (HOME role holder: `com.mytvhome`).

## Phone remote (security notes)

- TV Home › More › *Phone remote & family photos* shows a QR code: `http://<TV-IP>:8642/#p=<code>`. The code is
  single-use, expires in 10 min, and is in the URL fragment (not sent with the page request).
- Pairing returns a random per-phone token; the TV stores only its SHA-256. *Forget all phones* revokes all.
- The server runs in the `:homekey` process, answers home-network addresses only, requires the Host header to
  be an IP (DNS-rebinding guard), a custom `X-TVHome` header on every API call (cross-site requests can't send it
  without a CORS pre-flight, which is never granted), and a strict CSP on the page. Bodies are size-limited.
- It is plain HTTP on the LAN (no TLS): someone already on your Wi-Fi could observe traffic. Do not port-forward 8642.
- Arrow keys / OK go through TV Home's debugging access (below); the server only maps fixed names
  (up/down/left/right/ok/back/home) to key codes. Typing: Google's *Google TV* phone app (works with Google TV
  home disabled; it uses the separate Android TV Remote Service).
- Photos are re-encoded on the TV to 1280×720 (no EXIF/location), max 30, stored only in the app's private storage.

## TV debugging access (memory clean + phone arrow keys)

This TV rejects Android's app-level "close background apps" call for every package (logged as
`Invalid packageName`, also with `QUERY_ALL_PACKAGES`), while the same call from the debugging shell works, and
normal apps cannot press keys in other apps. So, with the owner's approval, TV Home's background service
(`:homekey`) connects to the TV's own debugging port (`127.0.0.1:5555`) with its own RSA key:

- First use shows **Allow USB debugging?** on the TV (tick *Always allow*). The key lives in TV Home's private storage.
- Only two things are sent: `cmd activity kill --user 0 <app>` for user-launchable apps (never TV Home, voice
  search, the remote service, `com.android.*`, `com.mediatek.*`) followed by `cmd activity kill-all` (idle cached
  processes); and a small key helper (`app_process` running `KeyInjector` from TV Home's APK) that accepts only
  remote keys (arrows, OK, Back, Home, play/pause).
- Requires Developer options › **Network debugging** to stay on (it already was). Android 11 forgets debugging
  approvals unused for 7 days; the prompt then appears again on next use.
- Revoke: Developer options › **Revoke USB debugging authorisations** (also removes the laptop's).

Measured: *Free up memory* 294 → 426 MB available (Netflix closed). Auto-clean inside YouTube with Netflix in the
background: YouTube kept, Netflix closed, +73 MB. Auto-clean on TV Home: Netflix and YouTube closed, +125 MB.

## Recovery and rollback

To go fully back to stock:

0. **Re-enable Google TV home:** Settings → Apps → See all apps → Show system apps → **Android TV Home → Enable**
   (also reachable from TV Home → More → Android settings), or `adb shell pm enable com.google.android.tvlauncher`.
   Once enabled it outranks TV Home again for the HOME intent.
1. **Quick escape (only while the stock launcher is enabled):** hold Home ~1 s, or More → *Open Google TV home*.
2. **Restore the normal Home button:** Settings → Device Preferences → Accessibility → TV Home – Home button → Off.
3. **Remove the app:** Settings → Apps → TV Home → Uninstall, or `adb shell pm uninstall com.mytvhome`
   (verified: after uninstall Home opens Google TV home).
- **Android TV Core Services** (`com.google.android.tvrecommendations`, builds Google TV home's recommendation rows;
  disabled at the owner's request after it crashed repeatedly with Google TV home off): Settings › Apps › See all
  apps › Show system apps › Android TV Core Services › Enable, or `adb shell pm enable com.google.android.tvrecommendations`.
  Re-enable it together with Google TV home.
- **Screensaver:** Settings › Device Preferences › Screen saver › choose *Backdrop* again (it was
  `com.google.android.backdrop/.Backdrop`).
- **Notification access:** Settings › Apps › Special app access › Notification access › TV Home › Off.
4. The *Default home app* setting was tested and put back to **Android TV Home**; if you ever change it, it is at
   `adb shell am start -a android.settings.HOME_SETTINGS`.

If the app ever crashes on launch while the service is on, the service falls back to the stock home automatically.

**Don't force-stop TV Home** (Settings → Apps → Force stop, `am force-stop`, or "memory cleaner" apps). Android
treats a force-stopped accessibility service as crashed and turns it off until it is re-enabled; Home then opens
Google TV again. The service runs in its own process (`:homekey`) so ordinary memory reclaim of the UI does not
affect it, and TV Home shows a **"Home button is off · Fix"** chip whenever the service is off.

## Limitations

- Default-HOME selection alone is not honoured by this firmware (the stock launcher's HOME priority wins), so
  TV Home only becomes the real Home while the stock launcher is disabled. With it enabled, the accessibility
  service is the workaround.
- With the stock launcher disabled, Google TV's own home rows (recommendations, Continue Watching) are gone, and
  anything that deep-links into it (e.g. a "Home" shortcut inside some apps) opens TV Home instead.
- After standby the stock launcher is started by the system; TV Home replaces it (no visible flash in the last test,
  ~1 s in an earlier variant).
- The weather is one city; there is no settings UI for the city yet.
- Banners come from each app; apps without a TV banner get their icon on a plain tile.
- The TV's own screensaver (Google Backdrop, 5 min) still runs on top of TV Home; unchanged on purpose.

## Credits

- Photos: Wikimedia Commons authors, see `docs/BACKGROUND-CREDITS.md` (CC BY-SA).
- Weather: [Open-Meteo](https://open-meteo.com/) (free non-commercial API, data CC BY 4.0).
- Concept: the TV-makeover prompt and [victaphu/glass-home-samsung-tv](https://github.com/victaphu/glass-home-samsung-tv)
  (camera-watcher idea). No third-party source code was copied into this repository.
