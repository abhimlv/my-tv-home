# Progress

Private device details (IP, serials, accounts) live in `private/` and are not committed.

## Status: Phase 1 complete (2026-12-04)

### Decisions
- **Platform:** the TV itself runs Android TV 11 (API 30) — not an HDMI box. Path: native Android TV app.
  (The owner believed it was Android 9; `getprop` reports 11.)
- **Stack:** Kotlin + Compose for TV (tv-material 1.0.0), R8 release build. Chosen over FLauncher (Flutter)
  and a WebView UI for start-up time and memory on a ~1 GB, 32-bit device. No image/network libraries.
- **Glass:** RenderEffect blur needs API 31, so panels draw a 160×90 box-blurred copy of the background.
- **Home button:** default-HOME selection is supported by the settings UI but not honoured on Home press
  (see below) → accessibility-service redirect, per the owner's instruction.
- **Weather:** Open-Meteo (no key, < 10k calls/day non-commercial; we make ~48/day), city-level Mumbai.
- **Photos:** Wikimedia Commons featured pictures via the en.wikipedia API (commons.wikimedia.org is reset by
  this network); free licenses only, credits generated.
- **Camera watcher:** iPhone → needs HTTPS → temporary Cloudflare quick tunnel to a 127.0.0.1-only server.
  Single-use 10-min pairing secret in the URL fragment, HttpOnly/Secure/SameSite=Strict session, custom-header
  CSRF check, no endpoint to read frames over the network, freshness by server epochs (no clock sync).

### Verified on the real TV (camera frames and/or ADB evidence)
1. Watcher: frame inspected, Back pressed, newer frame captured after the action showed the changed screen.
2. Smoke-test app installed, launched (seen on camera), uninstalled; Home then returned to stock launcher.
3. TV Home renders: clock, date, Mumbai weather + 3-day forecast, glass panels, credits, installed-app dock.
4. D-pad: dock → chips → Backgrounds overlay → apply photo → Back returns focus to opener. Same for All apps,
   More, Arrange (move with focus following the tile; hide/show; order persists across reinstall).
5. Focus ring visible on white banners (two-tone ring added after a camera check showed it vanishing).
6. Default HOME: system *Default home app* screen lists TV Home; selecting it set the HOME role to our app, but
   a real Home press still started `com.google.android.tvlauncher` (its HOME filter priority 2 wins). Reverted
   the role to Android TV Home and removed our HOME alias.
7. Accessibility redirect (physical remote): Home → TV Home (from Settings and from Netflix);
   hold Home → Google TV home; Home again → TV Home.
8. Standby: stock launcher starts its `LAUNCH_BOOT_HELPER_EMPTY_ACTIVITY` on sleep, so the TV woke onto Google TV.
   Fixed by arming on screen-off and redirecting when the stock launcher comes to the front after waking.
   Final test: woke straight to TV Home, no visible flash.
9. Full restart (`adb reboot`): service reconnects and opens TV Home; accessibility setting persists.
10. Launch YouTube / Netflix from the dock; Back from YouTube returns to TV Home.
11. Measurements (release, screen awake): cold start 0.82 / 0.92 / 1.07 s; hot resume reported 0 ms
    (activity already alive, estimate only); idle after 20 s: ~21 MB PSS, 0.0 % CPU. The very first launch right
    after install, behind the screensaver, took 14 s and is not representative.

12. Regression found by the owner: Home from Netflix opened Google TV. Cause: the cold-start measurements
    used `am force-stop`, which killed the accessibility service; Android marked it crashed and disabled it.
    Fixes: service moved to its own process, on-screen "Home button is off · Fix" chip, re-enabled.
13. Second regression (owner): from Netflix, first Home press showed Google TV. Log: our TV Home start, then
    0.25 s later the system's own HOME start. Cause: startActivity ran inside onKeyEvent and took ~0.5 s under
    memory pressure, exceeding Android's ~500 ms key-claim timeout, so the key also reached the system.
    Fix: onKeyEvent returns immediately and posts the launch; plus a 2 s recovery redirect if the stock home
    still appears after a short press.
14. Overlay focus bugs (owner): Up in Backgrounds and Down in More landed on invisible home-screen chips.
    Fixed by making overlays closed focus groups; verified with screenshots. All apps panel widened so no
    home-screen edge shows.
15. Owner asked to remove Google TV home. Added a HOME intent filter, then `pm disable-user --user 0
    com.google.android.tvlauncher` (disable, not uninstall). HOME candidates now: TV Home and
    tv.settings FallbackHome; HOME role holder com.mytvhome; a system Home press from Settings opened TV Home.
    Restore page verified: Settings › Apps › Android TV Home shows *Enable*.
16. v0.2 features (owner approved all): HDMI tiles, screensaver, weather extras (sunrise/sunset, rain alert,
    India AQI estimate), Now playing card, sleep timer, bedtime dim, LAN phone remote with QR pairing, family photos.
    Verified on the TV: HDMI 1 tile opened `tvcenter` on HW5 and Home returned; weather card shows AQI 86
    Satisfactory and sunrise/sunset; QR decoded from a screenshot; pairing OK; wrong code / missing header /
    hostname Host / no token / code reuse all refused (403/403/403/401/403); message card over TV Home; portrait
    photo shown with blurred fill; phone "use as background" applied (after fixing a background-load race);
    volume up/down changed STREAM_MUSIC 37→38→37; notification access granted via Settings; sleep timer 1-min
    test showed the warning card and "Sleep in 1 min" chip, then the TV went to standby (ADB dropped).
    Not verified: Now playing card content (YouTube and YouTube Music on this TV release their media session when
    left, so nothing was playing in the background to show).
17. After waking: log confirms `sleep timer: standby requested (accepted=true)`; owner confirmed it woke onto TV
    Home. Screensaver set (`screensaver_components` was `com.google.android.backdrop/.Backdrop`, now
    `com.mytvhome/com.mytvhome.TvDream`), started via Somnambulator: photo, clock, "Mumbai 33° Overcast · AQI 86".
    Test data removed (test photo deleted, test phone unpaired → 401), Rotate daily restored.
    Memory (fresh start, idle 25 s): UI process 69 MB PSS (25 MB of it GPU graphics, 16 MB native heap);
    `:homekey` (service + phone server) 9 MB PSS; MemAvailable 280 MB (294 MB in v0.1). The earlier "~21 MB"
    figure was taken differently and is not directly comparable; trimming UI memory is a follow-up.
18. Memory + phone D-pad (owner approved debugging access; More menu made minimal, toggles open On/Off dialogs).
    Memory breakdown at "critical": kernel+drivers ~230 MB, Android ~250 MB, Google services ~170 MB, Netflix as
    previous app 121 MB, TV Home ~84 MB. `killBackgroundProcesses` fails on this firmware for every package
    ("Invalid packageName", also with QUERY_ALL_PACKAGES) while shell `am kill` works -> TV Home uses its own ADB
    key over 127.0.0.1:5555. Verified: Allow prompt shown and accepted; Free up memory 294 -> 426 MB; phone Right x2
    moved dock focus (~170 ms round trip); auto-clean at screensaver inside YouTube kept YouTube, closed Netflix
    (+73 MB); on TV Home closed both (+125 MB). TV Home in background: ~51 MB PSS, graphics released; the full-size
    photo is now also released on memory pressure. Disabled "Android TV Core Services"
    (com.google.android.tvrecommendations), which crashed 4x after Google TV home was disabled.

### Not done / limitations
- Smart lights: owner has none.
- Weather city is a code constant; no in-app city picker.
- Remote occasionally fails to wake the TV from standby — pre-existing Bluetooth-remote behaviour, unrelated
  to this app (owner reports it predates the project).
- The stock screensaver still appears after 5 min idle (left unchanged).

### Next actions (future)
- Optional city picker and a second city.
- Phone PWA / drawing pad / voice per `docs/FUTURE.md` (deferred by design).
