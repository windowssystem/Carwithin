# CarWithin for Android

**English** · [简体中文](README.md) · [CarWithin project home](../README.en.md)

CarWithin receives the system CarLife interface on the same Android phone and provides local preview, touch input, and Wi-Fi Direct projection to compatible dashboards.

## Getting started with 1.5.0

[APK](https://github.com/xmz28/CarWithin/releases/download/android-v1.5.0/CarWithin-Android-1.5.0.apk) · [Source ZIP](https://github.com/xmz28/CarWithin/releases/download/android-v1.5.0/CarWithin-Android-1.5.0-source.zip) · [Release notes](https://github.com/xmz28/CarWithin/releases/tag/android-v1.5.0)

- Open Projection target to search by brand or model, pick a recent vehicle, or import presets from the bottom of the list.
- Under Settings, open Dashboard connection for pairing and tests, or Picture and layout for resolution, frame rate and supported display areas.
- Select browser resolution on the home screen or in Picture and layout. Automatic mode starts at 720p on first use and follows the receiving window. Fixed 480p, 720p, 1080p and experimental 2K modes apply only to the browser.
- Tap the size above the preview to save for next time or reconnect immediately on supported hosts. The negotiated size may differ from the request. The MJPEG fallback limits the longer edge to 960 pixels.
- Open Connection details to check local video, the receiver and sound. Sending video confirms that data was written to the network. Check the receiving screen for actual playback. The survey and log export are under Settings → Feedback and diagnostics.
- Experimental presets include the 2024 Rong 250 Deluxe and a 1280×656 CFMOTO 800MT landscape option with the MT-X handshake. Keep the original profile if it works. Choose 800MT-X for portrait. Never use the 820R street bike profile on an 820RR.
- The Voge SR250GT preset skips clock synchronization pending firmware verification.


## Changes in 1.4.1

- Added experimental presets for the 2025 Wuyang Honda NWT150 Pro (compatibility mode), the 5-inch CFMOTO 800NK Standard and the 2026 Zontes 175V.
- Added experimental profiles for the Kove 650 (ITY H.264), 450RR Man Island II (Erya JPEG) and 2024 800X Touring.
- The Zontes 703RR has an experimental active heartbeat preset. If the original profile stays on the QR screen or disconnects, try the new preset and copy the diagnostics.
- If no compatible CarLife host is installed, the app offers to open the app store for Baidu CarLife+.
- Reduced projection delay after the screen turns off on affected phones. Huawei and HONOR users can open instructions for allowing background activity.
- Fixed some short navigation prompts failing to play on Android 8–11.

## Changes in 1.4.0

- Copy a summary from Settings → Feedback and diagnostics → Connection log to see the connection stage, handshake, first CarLife frame, dashboard response, frame submission and most recent media and navigation outputs. Check the dashboard itself to confirm the picture. Shared protocol errors no longer name an unrelated brand.
- Manual and automatic checks start with GitHub. After five seconds the app also checks the Android folder on Quark Drive while GitHub continues. Network errors start the fallback immediately. The total wait is capped at 12 seconds.
- Manual checks can show the Quark listing first and fill in GitHub release notes on the same screen. The backup link stays if the version and build match. Quark downloads open externally and may require sign-in. In-app installation keeps its existing verification checks.
- Automatic checks only prompt on an idle home screen. If GitHub times out or has a network error, Quark can prompt for a newer build that has not been ignored. If neither service responds, the check stays silent.

- [2026 SYM Husky 150 (experimental)](https://github.com/xmz28/CarWithin/pull/401) uses an 800×352 canvas. Open the dashboard connection screen, read its QR code, join your SmartWF- hotspot in system Wi-Fi settings and confirm it in the app.
- [Likemoto Gobi 250 (experimental)](https://github.com/xmz28/CarWithin/pull/405) requires P2P pairing on first use. Exit MotoFUN, open the dashboard connection screen, scan for your EASYCONN_5G- device in Dashboard connection and connect before starting CarLife.
- Swipe left from the middle of the right edge to open the [fullscreen menu](https://github.com/xmz28/CarWithin/pull/371). It offers exit, picture-in-picture on supported devices and stop controls.
- Experimental NIU NX Wind Pro output uses 800×480 H.264 video based on [#326](https://github.com/xmz28/CarWithin/pull/326). Connect to the vehicle network first. The preset does not provide Wi-Fi passwords, Bluetooth wake-up or factory account pairing. Verify the full name and address before selecting a P2P peer manually.
- On the Voge SR250GT 2nd Gen Pro 7-inch preset, stop projection and open Settings → Display area to reserve space for dashboard icons at the left and bottom. Adjust the margins or restore defaults as needed. Vehicle warnings remain visible.
- AMap now recognizes the standalone Baidu CarLife+ presentation display when Android makes it accessible. Check diagnostics for display visibility and app launch restrictions.

- The CFMOTO 800MT-X remembers its own canvas size. Stop projection to try the native 448×736 portrait option under Settings → Picture and layout → Canvas resolution. Switch back to the default 672×1104 Smooth option if the host rejects the size or text is difficult to read.
- When full AMap is enabled, the home screen shows progress and explains why the map could not launch on the dashboard display.

## Importing presets and sharing logs

Stop projection and open Projection target → Import and manage presets. Import a file or GitHub link, scan a QR code or select an image. Check the source before saving. Select the dashboard hotspot and follow the password hint if provided. Confirm the network in Android. Open Diagnostics to copy recent messages or export retained logs. Review device details before sharing.

## Changes in 1.3.0

- After a brief CarLife decoder input timeout, the app keeps the dashboard connected while it restarts the decoder and requests a keyframe. Persistent timeouts may still end projection.
- OPPO Car+ preserves non-16:9 aspect ratios. Zeeho supports extra zero bytes during negotiation and improves 1024×484 output.

- Kymco H150 (2025, experimental): use the 1600×700 EasyConn profile and select the dashboard network matching the EASYCONN_5G- family, as reported in [#373](https://github.com/xmz28/CarWithin/pull/373).
- SYM Cruisym 250 (2026, 7-inch, experimental): join the dashboard's SmartWF- hotspot in Android Wi-Fi settings and confirm it in CarWithin. Uses Yunmo JPEG at 800×352. The documented 192.168.4.1 fallback is used only on a matching hotspot without a default route and on the same subnet. See [#378](https://github.com/xmz28/CarWithin/pull/378).
- Scanning APs only discovers networks. Stopping an app-requested hotspot projection releases its network request. Phones without concurrent station support may still switch Wi-Fi while connected.

## Download and install

The current public version is **1.5.0 (build 17)**. Download and open the APK, then follow the Android installation prompts. The minimum installation target is Android 8.0 (API 26). Same-phone CarLife can use OPPO Car+, Xiaomi CarWith, vivo Jovi InCar, or standalone Baidu CarLife+. Projection, music playback, and restart recovery were previously tested with a Redmi K30 5G on Android 13, standalone Baidu CarLife+ 8.9.5, and a standard 5-inch Ninebot dashboard. Other combinations require device testing. [Download the APK](https://github.com/xmz28/CarWithin/releases/download/android-v1.5.0/CarWithin-Android-1.5.0.apk) · [Release notes](https://github.com/xmz28/CarWithin/releases/tag/android-v1.5.0)

On Huawei or HONOR phones, if the dashboard stops refreshing with the app in the background or the screen off, open the instructions on the home screen. In App launch settings, allow background activity for CarWithin and the CarLife host.

On the HONOR 50 running MagicOS 8.0, the development build worked with HONOR Car Connect and CarLife+ Enhanced 8.5.2. With a mainland Chinese SIM inserted, this phone offered one-tap installation of the add-on. Return to CarWithin, start local CarLife, connect Bluetooth, then select Wireless WLAN and confirm Start Connection. The PC received 720p video and responded to page changes with the phone screen off for two minutes. The 5-inch Ninebot test also reused an existing Wi-Fi Direct group. HONOR may still ask for confirmation after automatic startup. If the preview stays on the HONOR logo, stop CarLife, check Bluetooth, restart projection and confirm Wireless WLAN as above.

If a public version is installed, open Settings → About → Check for updates or install this APK over it. The app checks both standalone Android releases and shared releases with Android update metadata. Download and install verifies the package before Android asks for confirmation. Quark downloads open externally.

Use **Settings → Feedback and diagnostics** to report your phone, CarLife host, dashboard firmware and test results.

## Quick start

1. Park first. Select a dashboard or phone preview and browser. For browser access, join the same network and open the address on the home screen.
2. For a dashboard, choose the model and size and enable the vehicle’s projection mode. Allow nearby devices or location when prompted. A Ninebot name alone cannot identify screen size.
3. Confirm the correct Wi-Fi Direct device, or join the vehicle hotspot in system settings and return to the app. Follow the prompts from the selected CarLife host.
4. Check Connection details and the dashboard itself. Swipe left from the right edge in fullscreen. Stop CarLife before changing profiles.

After opening the app once, you can long-press the CarWithin launcher icon and select Start CarLife or Stop CarLife.

Settings offers 20, 30, and 60 FPS for local CarLife. Actual rates depend on the phone and dashboard. Other profiles use their own presets.

Under Settings → Picture and layout → Display area, adjust and preview the margins for each dashboard model or restore the defaults.

### Picture, audio and connection settings

#### MotoPlay and legacy Benelli dashboards

Park first, open the dashboard connection page and stop the original projection app. Join the dashboard hotspot in Android settings. Select the experimental profile, verify the hotspot IPv4 gateway in output settings and use the current hotspot. Check the gateway in Wi-Fi details and avoid entering the phone's own address.

| Model | Initial canvas | Notes |
| --- | --- | --- |
| CFMOTO 450MT | 800×384 | MotoPlay hotspot variant |
| CFMOTO 450NK and 675NK | 800×400 | Each profile saves its own gateway |
| CFMOTO 800NK Advanced | 720×712 | Separate capabilities. A 720×712 request uses 720×704 video after alignment |
| Benelli 552X 2024 Test 2 and 2026 | 800×480 | The standard 2024 profile remains available. Default gateway 192.168.0.1 |
| Benelli 552X 2025 | 800×368 | Fixed video size. Default gateway 192.168.0.1 |

These legacy EasyConn profiles were tested against simulated dashboards. Use the phone for input. On-vehicle video, handlebar buttons and touch feedback are unverified.

#### Battery and browser

- Experimental read-only support for Daly / 100Balance (D2, 81 and A5) and TianPower. Battery reading is off by default. Compare live readings with the original app before saving a new device. JBD and TianPower may share FF00. Choose the actual board type.
- Browser H.264 playback speeds up temporarily when delayed and seeks to the latest continuous range for large backlogs. A stalled decoder triggers a fresh keyframe through reconnection. Repeated failures fall back to JPEG.

### Experimental dashboard profiles

Park first and exit the manufacturer's projection app. These experimental profiles have been tested on an Android phone with simulated dashboards. Vehicle testing is pending.

- **Wuyang Honda NWT150 Pro (2025)** — Try the original preset first. If it fails, stop casting and select the compatibility preset. Verify your own `NWT150-xxxxxx` or `DIRECT-go-NWT150-xxxxxx` device. The preset uses the NWG150 handshake, starts at 1024×600 and stores its own connection.
- **CFMOTO 800NK Standard, 5-inch** — Open phone connectivity on the non-touch dashboard and join its CFMOTO network. Negotiation starts at 800×480. Use the phone for input. The Advanced model has a separate preset.
- **Zontes 175V (2026)** — Open the dashboard connectivity page, stop the factory casting session and join the dashboard hotspot. Negotiation starts at 800×368. The default 32-pixel bottom margin keeps content above the tachometer. Adjust it in the display area settings. If casting stops, record the time since the first frame and whether it resumes.
- **Kove 650 and 450RR Man Island II** — Choose ITY H.264 for the 650. On the 450RR, select Erya JPEG or the original H.264 preset according to the dashboard firmware. The 650 and JPEG presets each store their own video and control ports, defaulting to 11111 and 11113 respectively. Check the preset if the dashboard reports a different codec.
- **Kove 800X Touring (2024)** — Open dashboard connectivity and complete any required factory activation. Scan for your own dashboard, select its Bluetooth device and join its Wi-Fi. The preset stores the Bluetooth address separately. The 600×1024 stream reserves 112 pixels at the top and 128 at the bottom for a 600×784 content area. The 2023 Touring, Hard and generic 800X presets remain separate.
- **Zontes 703RR** — If the QR page stays visible or the connection drops after a few seconds, copy the diagnostic summary, stop casting and try the active heartbeat preset with the same network and canvas settings. Record display behavior, duration and the summary for each trial. Sent frames alone cannot confirm decoding on the display.
- **Wuyang Honda NWZ150, 7-inch** starts at 1024×600. Check for an SSID or Wi-Fi Direct name starting with `NWZ150-` or `DIRECT-go-NWZ150-`. The NWG150 has its own profile.
- **Gaokin STORR500** uses a 480×624 portrait video area on the 480×638 display. Join the dashboard hotspot and enter its IPv4 gateway in output settings.
- **Voge DS625X (2026)** uses the dashboard hotspot. Exit the original projection app and check the gateway, which defaults to `192.168.13.1`. The Kove 625X has a separate profile.
- **QJMotor Xiao 600 (2024)** starts at 800×480. Open the dashboard connection screen and scan for `qj-5G-XXXX`. Verify the name and MAC address before selecting it.
- **Haojue UFR150 VVL, QJMotor 600RS Competition and Kove 800X Touring (2023)** support manual P2P selection and a dashboard hotspot with an explicitly entered gateway. Each profile saves its own gateway.

### Adaptive canvas in Android 1.2.0

Select your dashboard before starting CarLife. The default canvas follows the usable panel area and rotation. Full-map Amap and CFMOTO 800MT-X retain their resolution settings.

With standalone Baidu CarLife+, resize the primary browser window or switch to full screen and let the window settle. A significant change restarts the local CarLife session and may briefly interrupt video or audio. Other hosts can use the saved size at the next launch. The development build also supports manual reconnection with OPPO Car+. The host may adjust the requested size.

### New experimental profiles in Android 1.1.5

- **Voge SR250GT Gen 2 Pro, 7-inch**. Select the profile and open the dashboard pairing screen. Scan via Wi-Fi Direct and verify the name (e.g. `VOGE-3AA3`) and MAC address. The default canvas is 1024×608. A rider reported disconnects after roughly two and a half minutes. Long sessions still need testing on the actual dashboard.
- **ZXMOTO 500RR**. Exit the manufacturer's projection app and join the dashboard Wi-Fi. Select 2025 (default gateway `192.168.13.1`) or 2026 (`192.168.21.1`). Verify the gateway before connecting with the current hotspot. Each model year saves its own gateway. The 820R profile is for the street bike only. Avoid this profile and its test pattern on the 820RR. A rider reported a dashboard freeze.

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

On first launch, choose a dashboard or preview on the phone or in a browser. Change your selection later from the home screen. Open Nearby Devices to check Wi-Fi Direct and your current Wi-Fi connection. Some dashboards switch from hotspot to Direct when you select Android on the dashboard. Search again after switching. Verify the name, address and model before connecting.

CarWithin checks for an existing Wi-Fi Direct connection first. Disconnect it before switching vehicles. Tap the Wi-Fi card to join or switch networks in Android settings without granting location access to CarWithin. Android 13 and later use the Nearby devices permission for Direct. Older systems require precise location. Reading a hotspot name or manually scanning for hotspots can require precise location access and system location services. For browser output, the viewing device can join the phone hotspot or the same trusted Wi-Fi network. Reopen the address shown on the home screen when the network changes.

The app also includes experimental Voge 250RR support based on [#143](https://github.com/xmz28/CarWithin/pull/143), a separate 1024×600 Tailing 7-inch profile, and local .cwprofile packages under Projection target. Auto-start, dashboard input and volume key mappings are opt-in.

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

Automatic mode first requests 1280×720 and remembers the last valid size reported by the main browser. Standalone Baidu CarLife+ reconnects automatically after a substantial resize. With OPPO Car+, keep CarWithin in the foreground and tap “应用新尺寸并重连” on the phone to apply the new size. Video and audio may pause briefly. The host determines the final size. Dashboard presets use separate sizing rules.

**Bluetooth connected but no music?** Select phone or Bluetooth in Sound settings. On the OnePlus Ace 3, OPPO Car+ 16.27.2 may turn off Bluetooth media audio at startup while calls stay connected. Once video appears, open the paired device in system Bluetooth settings and enable media audio. If it switches off again, wait a few seconds and retry. Resume playback and check the last media output in Sound settings.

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

To reproduce the public APK, get the source from the `android-v1.5.0` tag and open its `android/` directory in Android Studio with JDK 21 and Android SDK 37. On the first build, the Gradle Wrapper downloads its configured Gradle version and dependencies. [Tagged source](https://github.com/xmz28/CarWithin/tree/android-v1.5.0/android) · [Source ZIP](https://github.com/xmz28/CarWithin/releases/download/android-v1.5.0/CarWithin-Android-1.5.0-source.zip)

```sh
./gradlew testDebugUnitTest lintDebug assembleDebug
```

Use gradlew.bat on Windows. The Debug APK is under app/build/outputs/apk/debug/. Sign distributable builds with your own release key. Version name and build number are defined in app/build.gradle.kts.

The project is distributed under the repository's [AGPL-3.0](../LICENSE). See the [Android third-party notices](https://github.com/xmz28/CarWithin/blob/android-v1.5.0/android/THIRD_PARTY_NOTICES.md).
