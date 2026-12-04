# Future: family phone companion (deferred)

Not built yet; recorded so the TV app's structure leaves room for it.

## Goal
A family-only phone PWA that can: draw on a shared pad shown on the TV, trigger lighting presets (if lights are
ever added), and accept voice commands typed or spoken on the phone ("open Netflix", "make the room darker").

## Shape
- **TV side:** a small LAN listener inside TV Home (foreground only), or a pull model where the TV polls a
  tiny relay. Commands map to the existing `Apps.launch()` and future light providers; nothing new is exposed
  until pairing exists.
- **Pairing:** the TV shows a QR with a single-use code; the phone exchanges it for a per-device token stored by
  the TV. Tokens are listed and revocable from TV Home → More. LAN only by default.
- **Drawing:** the phone sends strokes; the TV persists the latest drawing locally so it survives the phone being
  offline and shows it as an overlay/background.
- **Voice:** phone microphone + on-phone speech recognition; only the recognised text is sent. The TV remote's
  microphone is not assumed to be available.
- **Hosting:** none needed for LAN use. A hosted relay (e.g. Fly.io) only if remote access is wanted, and only
  with the owner's approval of any cost.
- **Lights:** provider interface (`power`, `brightness`, `rgb`, `whiteTemp`, `scene`), showing only what a device
  supports; any cloud credentials stay on a bridge, never in the TV app.
