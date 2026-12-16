# The companion on a Pixel Watch

A Wear OS app that shows a running game's companion page on a watch paired with the phone, while the game keeps the
phone's whole screen. It needs a phone app built with `-PnxWatch=true`; the release APK does not have the link.

| Where | What |
|---|---|
| `android/watch` | the watch app: its own Gradle build, run with `android/app`'s wrapper |
| `android/watch/src/shared/java` | `WatchProto`, the messages and the page's placement, built into both apps |
| `android/app/src/watch` | the phone's side, `dev.peanuts.watch.WatchLink`, in the game's process (added by `-PnxWatch=true`) |
| `android/app/src/main/java/dev/peanuts/PageTap.java` | the page's one reader of the host, shared by the phone's views and the watch |
| `android/app/src/main/java/dev/peanuts/WatchHook.java` | how the launcher reaches `WatchLink` by name, and does nothing in a build without it |

## Build and install

The two apps talk over the Wear OS Data Layer (Google Play services), which only joins apps with **the same
application ID and the same signing key**. Build both on the same computer, with the same `-PnxApp` / `-PnxAppId`:

```sh
# the phone app, as android/README.md builds it, with the watch link (the Data Layer needs AndroidX on)
cd android/app && ./gradlew -PnxApp=peanuts -PnxWatch=true -Pandroid.useAndroidX=true -PnxPackStage=<work dir>/stage apk
# the watch app, same ID, signed with the same debug key
cd ../watch && ../app/gradlew -PnxApp=peanuts assembleDebug   # → build/outputs/apk/debug/peanuts-watch-debug.apk
```

A build of your own is signed with your key, not the release's, so it does not install over the Peanuts Native
release. `-PnxAppId=<suffix>` on both commands installs them beside it, with their own data. With `-PnxRelease=true`
both take the release key from `NX_SIGN_STORE`, `NX_SIGN_ALIAS` and `NX_SIGN_PASS`.

Install the watch app over Wi-Fi debugging (watch: Settings › Developer options › Wireless debugging):

```sh
adb connect <watch ip>:<port>
adb -s <watch ip>:<port> install build/outputs/apk/debug/peanuts-watch-debug.apk
```

## How it works

- `Companion.decide` starts the link once the companion has loaded (`WatchHook.start`): the phone tells every reachable
  watch with the app (`STATE`), and the watch app, or its "Companion ready" notification, answers `HELLO` with its
  screen's size and shape.
- The link reads the page through `PageTap`, draws it for the watch's screen at the watch's zoom and place
  (`WatchProto.place`, the same function on both sides) and sends it as a JPEG. The next frame goes only after the
  watch's `ACK` (one more may be on its way on the direct link), so the rate follows the link; the JPEG's quality
  follows how long the answers take.
- **Two links.** The Data Layer first: Bluetooth while the watch is near the phone, a JPEG of at most 90 KB a message,
  a few frames a second for a page that moves. When the phone has an IPv4 address on Wi-Fi (`wlan*`, or its own
  hotspot, `ap*` / `swlan*`), it listens on that address alone and sends the watch, over the Data Layer, the address, the
  port and a one-time 16-byte key (`WIFI`). The watch asks Android for Wi-Fi (`requestNetwork`, which turns the
  watch's Wi-Fi on), connects, and sends the key first (`AUTH`). From then on the same messages go both ways over that
  TCP connection, up to 30 frames a second. A connection without the key is closed; a link that drops falls back to
  the Data Layer and is offered again 10 s later. The watch lets its Wi-Fi go when the view closes. The frames are not
  encrypted on the Wi-Fi network; the key keeps anything else on it from touching the page.
- The watch's finger comes back in page pixels. `PageTap` turns it into the runtime's panel pixels (the inverse of
  the runtime's own fitted mapping) and hands it to the runtime as finger 30. The pulses it raises go to the watch;
  the phone's views keep theirs (`PageTap.haptic`, the place touched last).
- `PageTap` is why the two can run at once: the host hands each frame and each pulse out once, so two readers of
  `Bridge` would take turns missing them. It also keeps the runtime's "shown" flag on while either shows the page.
- While a watch shows the page, `Companion.besideFree` is false: the page beside the game gives way.
- The game in the background pauses the watch's view; the game's end sends `ENDED`. The phone forgets a watch it has
  not heard from for 7 s (the watch sends `PING` every 2 s).

## What is checked

- `peanuts/tests/test_watch_link.py`: `WatchProtoJvmTest` (placement, round-screen zoom, message shapes, the direct
  link's framing), the direct link's key check, the hooks'
  names against `WatchLink`, the capability names, the same application ID and Play services version in both builds,
  and that the launcher's own code reads the page only through `PageTap`.
- Both builds compile: the phone's Java with and without `-PnxWatch`, and the watch APK.
- **Not run on a device yet**: no game, phone or watch has run this. Check on a phone and a Pixel Watch before relying
  on it: the companion shows and updates, touches land where the finger is at each zoom, haptics, the game in the
  background and back, the game's end, a phone view (over the game, beside it) at the same time as the watch, and the
  Wi-Fi link coming up, dropping and coming back.

## Limits

- Over Bluetooth a page that changes every frame shows a few times a second. The Wi-Fi link needs the phone and the
  watch on the same network (or the watch on the phone's hotspot), and the watch to know that network.
- The Wi-Fi link costs the watch battery while it is up.
- One finger from the watch; no pinch. The crown zooms instead.
- The watch's screen stays on while it shows the page, which costs battery.
- The runtime's panel is the page's own size when only the watch shows it: a package that picks its canvas by the
  screen's size sees the second screen it was made for, not the watch's.
