# Phone remote for the launcher (PWA)

A remote that opens in the phone's browser, served by the launcher itself. Nothing to install on the phone.

## Why the launcher sits in the middle

A browser page can't open a raw TLS socket with a client certificate, so a PWA can't speak the Google TV
remote protocol (TLS on 6466, pairing on 6467) itself. The launcher can. So the phone has one channel, to
the launcher, and the launcher has two:

```
phone browser --HTTP--> com.gathin.tvhome --TLS, 127.0.0.1:6466--> Android TV Remote Service (keys, text, volume, power)
                                 \--> launcher's own code (themes, fx, visualizer, app list)
```

Going through the remote service for keys matters: the launcher can't inject D-pad presses into other apps
(no INJECT_EVENTS, and an accessibility service on Android 9 can't send keys). The remote service can.

The official Google TV app keeps working next to this, as the fallback when the launcher is down.

## Phase 0: spike, no TV code

Does the remote service accept a client that connects from the TV itself?

1. Check the service is there and listening: `pm list packages | grep -i remote`, then
   `cat /proc/net/tcp6 /proc/net/tcp` for ports 6466/6467 (0x1942/0x1943).
2. `adb forward tcp:6466 tcp:6466` and `tcp:6467 tcp:6467`, then pair and send keys from the laptop with
   `androidtvremote2` against `127.0.0.1`. Through the forward, the TV sees the connection come from
   loopback, which is what the launcher will do.
3. Put the TV in standby and see whether the launcher process stays alive and the network stays up
   (`dumpsys activity processes | grep tvhome`, ping). That decides whether the PWA can wake the TV or
   whether waking stays with the Google app.

If 2 fails on loopback, retry against the TV's own LAN address from the launcher. If both fail, the plan
is dead and the fallback is a native phone app speaking the Google protocol directly.

## Phase 1: launcher serves a page

- `RemoteServer`: a `ServerSocket` thread on one port, started from the launcher, off by default behind a
  `config.xml` switch. Plain HTTP: `GET /` serves the PWA from `assets/remote/`, `POST /cmd` takes a JSON
  command, `GET /events` is a server-sent events stream for state going back to the phone. No WebSocket
  framing and no new dependency.
- Phone pairing with the launcher: the launcher shows a QR code with `http://<tv ip>:<port>/#<token>` on
  screen; every request carries the token. Without it, anyone on the Wi-Fi could drive the TV.
- First commands that need no Google protocol: open app (existing `LaunchActions`), list apps for the
  launcher grid, switch theme (`ThemeLibrary`), play an fx sound (`ThemeFx`), visualizer on/off.

## Phase 2: Google protocol client in the launcher

- Java client for the pairing and remote messages: TLS with a self-signed client cert kept in the app's
  private storage, protobuf messages encoded by hand (only a handful are needed: pairing request,
  options, configuration, secret; then configure, set active, key inject, IME text, app link, volume, ping).
  Port from `androidtvremote2`'s `.proto` files.
- Pairing once: the PWA asks for it, the launcher starts pairing with 127.0.0.1, the TV shows the code,
  the user types it into the PWA.
- Commands: D-pad, back, home, play/pause, volume, power, text input.

## Phase 3: the PWA

- Static HTML/JS in `assets/remote/`, no build step. D-pad and swipe pad, keyboard field, app grid with
  icons served by the launcher, then the MLG panel (themes, sounds, visualizer).
- Manifest plus "Add to Home screen" for an icon. Over plain `http://` on the LAN it's not a secure
  context, so no service worker or offline support; that's fine for a remote that only works at home.

## Open points

- APK size gate (576 KB) from upstream CI: the PWA assets and TLS/protobuf code count toward it.
- Standby behaviour from phase 0 step 3.
- Upstream's "no network in the launcher" rule: this stays in the fork, like the updater.
