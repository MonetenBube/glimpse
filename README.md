# Glimpse

Glimpse is an Android app that shows what your phone quietly exposes to every app you install. It reads real values from public Android APIs and explains how those values can add up to a fingerprint.

It is an Android port of [Loupe](https://github.com/mysk-research/loupe), an iOS app by Mysk. Loupe's source code is MIT licensed; see `LICENSE-loupe`. The Loupe name, logo and icon belong to Mysk and are not used here.

Glimpse's code was written by Claude, an AI model made by Anthropic.

<p>
  <img src="docs/images/phone-1.png" alt="Main list with the passive categories" width="200">
  <img src="docs/images/phone-2.png" alt="Highlights, with a guess at the owner's name" width="200">
  <img src="docs/images/phone-3.png" alt="Categories that need a permission" width="200">
  <img src="docs/images/phone-4.png" alt="What the other apps on the phone are allowed to do" width="200">
</p>

The screenshots come from a virtual Android phone with a made-up name and no personal data.

## Download

Get the APK from the [latest release](https://github.com/MonetenBube/glimpse/releases/latest) and open it on your phone. Glimpse needs Android 8.0 or later. The release page has the install steps and checksums.

## What it covers

39 categories in three tiers:

- **Passive** (no permission): device identity, advertising ID, right now (calls, camera and microphone use, screen, unlock, charger, headphone, and screenshot events, live, plus connected keyboards, mice, and controllers), system info, origin and age, system settings (including your next alarm, wallpaper and theme colors, and Advanced Protection on Android 16), work profiles and device management (including the apps in a work profile and the apps that can read your notifications), certificates, battery, storage, display, audio, locale, accessibility, clipboard (description only, never the content), sensors, network, carrier, cameras, graphics, fonts, voices, default apps, and app info.
- **Permissioned** (Android asks first): activity, screen time (with Usage access, switched on in Settings: daily use, most used apps, unlocks, and likely sleep times), location (including the Wi-Fi networks and cell towers around you), Bluetooth, Google account (your sign-in email, readable by any app with Contacts access), contacts, photos (including the places saved in them, rounded to about a kilometer), calendar, phone and SIM, and music.
- **Advanced** (techniques beyond simple API calls): installed app detection, the permissions your other apps hold (including special access, such as displaying over other apps or seeing your app usage, which old versions such as Android 8 keep to themselves), WebView fingerprint, reinstall tracking (including the Google device ID that every app shares), and local network discovery (mDNS and UPnP, including device names, models, serial numbers, and your router).

Several of these have no iOS equivalent, because iOS either blocks them or asks first: the advertising ID, UPnP discovery, live camera, microphone, and call detection, installed certificates, work profile detection and its app list, notification access, screen time, other apps' permissions, nearby Wi-Fi networks and cell towers, and factory region details.

Each category ends with a tip on what you can do about it, with a button to the matching settings page where Android has one.

It also has a Highlights screen that turns the readings into plain-English observations, a six-page introduction, live updates for battery, sensors, activity, and the Right Now category, and a JSON export through the share sheet.

It is available in English, German, Spanish, French, and Italian. It follows your phone's language, and on Android 13 and later you can pick a different one for Glimpse alone under Settings > Apps > Glimpse > Language. All text lives in `app/src/main/res/values*/strings_*.xml`, so adding a language means adding one more `values-xx` folder.

Glimpse doesn't upload anything. It uses the network only to talk to devices on your own Wi-Fi and for the WebView fingerprint, which loads nothing from the internet. WebView's own usage statistics are turned off. One small file can leave the phone: if Android backup is on, the backup includes `install_log.xml`, a list of the dates Glimpse was installed, which Reinstall Tracking uses to show how an app recognizes a reinstall. Right Now events are kept in memory only and are gone when Android closes the app.

## Build

Requirements: JDK 17 and the Android SDK (platform 36). The path to this folder must not contain a colon, because Java uses it to separate paths and the build then can't start.

```bash
./gradlew assembleRelease
```

The APK is written to `app/build/outputs/apk/release/app-release-unsigned.apk`. The release build is optimized and shrunk, and it scrolls much more smoothly than the debug build (`./gradlew assembleDebug`), which is meant for development only.

The release build is unsigned, so that F-Droid can build Glimpse from this source and sign it. Glimpse isn't on F-Droid yet. To install your own build, sign it first. With the local debug key:

```bash
apksigner sign --ks ~/.android/debug.keystore --ks-pass pass:android --out glimpse.apk app/build/outputs/apk/release/app-release-unsigned.apk
```

For APKs you publish yourself, sign with your own release key instead, and keep that key safe.

The store listing, prepared for F-Droid in all five languages, is in `fastlane/metadata/android/`.

## Install your own build

With USB debugging on:

```bash
adb install -r glimpse.apk
```

Or copy the APK to the phone and open it. Android will ask you to allow installs from that source.

On Android 15 and later, Android grays out the Usage access switch for apps installed from a file, so Screen Time stays locked at first. To unlock it, tap the grayed-out switch once and close the message. Then open Settings > Apps > Glimpse, tap the three dots at the top, choose "Allow restricted settings", and turn the switch on.

The APK carries a performance profile. Android applies it in the background after the first launch, usually the next time the phone is idle and charging. With USB debugging you can apply it right away: open Glimpse once, wait about 10 seconds, then run

```bash
adb shell cmd package compile -f -m speed-profile io.github.monetenbube.glimpse
```

and restart the app.

Minimum Android version: 8.0 (API 26).

## License

Glimpse is released under the MIT license; see `LICENSE`. It includes code ported from Loupe by Mysk, which is also MIT licensed; see `LICENSE-loupe`.
