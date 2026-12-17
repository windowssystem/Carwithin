# CarWithin for Android

**English** · [简体中文](README.md) · [CarWithin project home](../README.en.md)

CarWithin receives the system CarLife interface on the same Android phone and provides local preview, touch input, and Wi-Fi Direct projection to compatible dashboards.

## Download and install

The current public version is **1.2.0 (build 12)**. Download and open the APK, then follow the Android installation prompts. The minimum installation target is Android 8.0 (API 26). Same-phone CarLife can use OPPO Car+, Xiaomi CarWith, vivo Jovi InCar, or standalone Baidu CarLife+. Projection, music playback, and restart recovery were previously tested with a Redmi K30 5G on Android 13, standalone Baidu CarLife+ 8.9.5, and a standard 5-inch Ninebot dashboard. Other combinations require device testing. [Download the APK](https://github.com/xmz28/CarWithin/releases/download/android-v1.2.0/CarWithin-Android-1.2.0.apk) · [Release notes](https://github.com/xmz28/CarWithin/releases/tag/android-v1.2.0)

If a public version is installed, open Settings → About → Check for updates or install this APK over it. The app checks both standalone Android releases and shared releases with Android update metadata. Download APK opens a browser, and Android prompts you to confirm installation.

This release improves dashboard and browser aspect ratios. Use **Settings → Feedback** to report your phone, CarLife host, dashboard firmware and test results.

## Quick start

1. Enable Wi-Fi on the phone and put the dashboard into its projection or connected navigation mode.
2. From CarWithin's home screen, open Current output, select the dashboard profile, scan, and connect to your dashboard. Grant Android's nearby-device or location permission when prompted.
3. Return home and tap Start local CarLife. Under Settings → CarLife, keep automatic host selection or select an installed host. Follow its connection prompts, then return to CarWithin to view the interface or enter full screen. The app sends video to the connected dashboard and tries to reconnect to the last verified dashboard on a later launch.
4. If the dashboard stays blank, try the moving test pattern in Current output. Stop CarLife from the home screen when finished.

After opening the app once, you can long-press the CarWithin launcher icon and select Start CarLife or Stop CarLife.

Settings offers 20, 30, and 60 FPS for local CarLife. Actual rates depend on the phone and dashboard. Other profiles use their own presets.

Under Output settings → Display area, adjust and preview the margins for each dashboard model or restore the defaults.

### Adaptive canvas in Android 1.2.0

Select your dashboard before starting CarLife. The default canvas follows the usable panel area and rotation. Full-map Amap and CFMOTO 800MT-X retain their resolution settings.

With standalone Baidu CarLife+, resize the primary browser window or switch to full screen and let the window settle. A significant change restarts the local CarLife session and may briefly interrupt video or audio. Other hosts use the saved browser size at the next launch. The host may adjust the requested size.

### New experimental profiles in Android 1.1.5

- **Voge SR250GT Gen 2 Pro, 7-inch**. Select the profile and open the dashboard pairing screen. Scan via Wi-Fi Direct and verify the name (e.g. `VOGE-3AA3`) and MAC address. The default canvas is 1024×608. A rider reported disconnects after roughly two and a half minutes. Long sessions still need testing on the actual dashboard.
- **ZXMOTO 500RR**. Exit the manufacturer's projection app and join the dashboard Wi-Fi. Select 2025 (default gateway `192.168.13.1`) or 2026 (`192.168.21.1`). Verify the gateway before connecting with the current hotspot. Each model year saves its own gateway. Keep using the existing profile for the 820R.

After a successful CarLife video transfer, these new profiles can retry a dropped session once on the same network route. Test patterns and manual stops do not trigger retries. Please report the model year, dashboard firmware, time to first disconnect and whether projection recovered.

### New experimental profiles in Android 1.0.11

- Honda NWG150 7-inch, Zeeho AE3/AE3i 5-inch (1600×770), and CFMOTO 800MT-X portrait.
- Kove 450RR Man Island first generation (EasyConn BLE) and Kove 450R Man Island first generation (ThinkerRide). Select the profile for your exact model and dashboard protocol.

Full-map mode for Amap is optional under Settings → CarLife. Projection and touch controls depend on the phone host and dashboard firmware.

### New experimental profiles in Android 1.0.10

- Honda NS150LA, NS150GX (2025), NS125LA 5-inch TFT, Zongshen RT150E, and experimental Cyclone RT250 and RC401 profiles. For the RT250, connect to the dashboard Wi-Fi or use Wi-Fi Direct. For the RC401, let the dashboard join the phone hotspot and enter its IPv4 address from the hotspot client list in Output Settings.
- Kaiyue 800X Hard and 450RR High Performance, and Shouqu 5-inch JPEG. The Shouqu 5-inch H.264 profile remains available separately.
- CFMOTO 5-inch, 6.2-inch, 700MT-ADV, 800MT, 675SRR, and 500SR, plus Benelli TRK 502/702/702X.
- Voge DS800X and SR150C, Zontes 368E, 368G, and 703RR, and QJMotor SRT550.

Select the matching dashboard profile first. For dashboard hotspots, join your dashboard in Android Wi-Fi settings, then use the current Wi-Fi hotspot option in CarWithin when available. For Wi-Fi Direct, open the dashboard's projection mode, scan, and verify its name and MAC address before connecting. Compatibility depends on the dashboard firmware and connection mode.

BMS access remains read-only. Version 1.0.10 adds protection, alarm, and MOS information on supported hardware, improves older JBD device support, and adds voltage CSV export from ride history.

### Pair a Ninebot 4.3-inch dashboard

1. In Connection settings, select Ninebot 4.3-inch, then scan under Ninebot vehicle pairing and choose your vehicle.
2. Wait for the app to say the vehicle is ready, then briefly press the P button once.
3. Start local CarLife. After navigation opens, scan for and select the vehicle’s Wi-Fi dashboard the first time. Later sessions try to wake the dashboard and use the saved association. If the dashboard is already connected, stop CarLife to associate it manually.
4. If returning to the official Ninebot app invalidates the saved key, use Re-pair (P button).

The 4.3-inch profile starts sending video after a valid heartbeat reply for the current session. Projection ends if an established session receives no valid reply for four seconds.

## LAN browser and BMS

Choose LAN browser output and start CarLife. Open the address shown on the home screen from a receiver on the same network. Select Wi-Fi audio in Sound settings to play sound on the receiver.

In Settings → Battery & BMS, scan for a device, configure the battery card, or start recording ride voltage. The new ZEEHO, Shouqu, Kove, and Moto Morini profiles are experimental. New BMS devices still need hardware verification.

## Compatibility

| Device or feature | Verification |
|---|---|
| OPPO PHB110, Android 16 | Local CarLife display and touch input verified |
| Ninebot KZ110 5-inch | CarLife display verified through the OPPO phone |
| Ninebot 4.3-inch | Pairing, automatic navigation startup, and projection verified on a Redmi K30 5G (Android 13) and one dashboard |
| Ninebot 7-inch | Experimental profile, hardware verification pending |
| Tailing 4.3-inch and ZEEHO 6.2-inch | Protocol presets included, CarWithin hardware verification pending |

## Build from source

To reproduce the public APK, get the source from the `android-v1.2.0` tag and open its `android/` directory in Android Studio with JDK 21 and Android SDK 37. On the first build, the Gradle Wrapper downloads its configured Gradle version and dependencies. [Tagged source](https://github.com/xmz28/CarWithin/tree/android-v1.2.0/android) · [Source ZIP](https://github.com/xmz28/CarWithin/releases/download/android-v1.2.0/CarWithin-Android-1.2.0-source.zip)

```sh
./gradlew testDebugUnitTest lintDebug assembleDebug
```

Use gradlew.bat on Windows. The Debug APK is under app/build/outputs/apk/debug/. Sign distributable builds with your own release key. Version name and build number are defined in app/build.gradle.kts.

The project is distributed under the repository's [AGPL-3.0](../LICENSE). See the [Android third-party notices](https://github.com/xmz28/CarWithin/blob/android-v1.2.0/android/THIRD_PARTY_NOTICES.md).
