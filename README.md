# Car TV

Australian free-to-air TV on the Android Auto screen while parked, plus live home cameras from a Frigate NVR.

Shown here at a car-display size (1920×720):

![Channel grid with what's on now](screenshot-channels.png)

![Sport on now](screenshot-sport.png)

- All 8 capital cities' free-to-air channels (7, 9, 10, ABC and SBS networks and more), with logos and what's on now.
- **⚽ Sport** shows only the channels currently showing sport, from the programme guide.
- **📷 Cameras**: enter your [Frigate](https://frigate.video) address in ⚙ settings and its cameras appear, live.
- **My channels**: add your own stream addresses (http, https or rtsp). Saved on the phone only.
- Loading and error messages, and the channel list and guide are cached so it still opens offline.

## Where the channels come from

Matt Huisman's free-to-air lists at [i.mjh.nz](https://i.mjh.nz/au/). Each channel link redirects to the broadcaster's
own free stream and is kept current by that project. Each time the app opens it downloads the 8 city lists (keeping
the numbered TV channels, not radio or FAST channels), plus the selected city's XMLTV guide, cached for 6 hours.
No server of your own is needed. Streams need an Australian internet connection.

## Install

1. Download `car-tv-au-<version>.apk` from [Releases](../../releases/latest) (or build it, below) and install it on your phone.
2. In the Android Auto settings on the phone, tap **Version** 10 times, then ⋮ → **Developer settings** →
   tick **Unknown sources**.
3. Reconnect to the car. Car TV appears in the Android Auto launcher and plays while parked.

## How it gets onto the car screen

Android Auto 18 and later can show an ordinary phone screen full-screen on the car display when parked. The app
declares this in `AndroidManifest.xml`: the `CAR_LAUNCHER` and navigation categories, `distractionOptimized`,
`<uses name="media"/>` and `android:appCategory="game"`. Android Auto refuses parked apps with no category or with
`video` (logged as "Not allowed native app -1"). Google Play wouldn't accept that declaration, so this is for
sideloading only.

## Build

`android/` is a plain Gradle project (Kotlin, Media3, Android Gradle Plugin 8.7, JDK 17).

```bash
cd android && ./gradlew testReleaseUnitTest assembleRelease
```

Optional git-ignored files:

- `android/local-config.properties`: `frigateUrl=http://<frigate-host>:5000` as the default camera setting
- `android/keystore.properties`: `storeFile`, `storePassword`, `keyAlias`, `keyPassword` for release signing

## Authors

[dazcarter](https://github.com/dazcarter), built with Claude (Anthropic). MIT licence.
