# Peanuts Pad

The phone as the controller and second screen while a game is on a monitor or Samsung DeX. An app of its own, opened by the player on the phone, beside an app
built with `-PnxDex=true` and signed with the same key.

- The pad asks the running game for a picture (`PadProto.HELLO`); the game answers with a surface of its own controls and companion (`dev.peanuts.PadLink`,
  `SurfaceControlViewHost`). Touches go straight to the game's process. Nothing of the game's app has to open a window on the phone.
- With `-PnxWatch=true` too, one app serves a Pixel Watch and the pad: the watch shows the companion until the pad opens, and again once it closes.
- For a game on the phone's own screen the pad shows nothing but where to start it.

```sh
cd android/app && ./gradlew -PnxApp=peanuts -PnxAppId=peanutsdex -PnxDex=true -PnxWatch=true -Pandroid.useAndroidX=true -PnxPackStage=<work dir>/stage apk
cd ../pad && ../app/gradlew -PnxAppId=peanutsdex assembleRelease   # sign both with one key
```

Checked on the Android 14 emulator with a simulated second display and a stand-in game: the picture, touches, Back, a turn of the phone, the game's end.
Not run with a real game on DeX yet.
