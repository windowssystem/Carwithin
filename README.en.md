![CarWithin · iOS / Android](docs/images/carwithin-banner.webp)

**English** · [简体中文](README.md) · [Website](https://www.carwithin.top/) · [Download](#download-and-install) · [Check compatibility](#dashboard-compatibility) · [Quick start](#quick-start) · [Report an issue](https://github.com/xmz28/CarWithin/issues)

[![Platform: iOS 16.0+](https://img.shields.io/badge/iOS-16.0%2B-blue)](#download-and-install) [![Android 8.0+](https://img.shields.io/badge/Android-8.0%2B-3d9966)](#download-and-install) [![Status: released](https://img.shields.io/badge/status-released-brightgreen)](#quick-start) [![iOS 1.4.0](https://img.shields.io/badge/iOS-v1.4.0-3366cc)](https://github.com/xmz28/CarWithin/releases/tag/v1.4.0) [![Android 1.4.0](https://img.shields.io/badge/Android-v1.4.0-278461)](https://github.com/xmz28/CarWithin/releases/tag/android-v1.4.0) [![AGPL-3.0](https://img.shields.io/badge/license-AGPL--3.0-7357ac)](LICENSE)

**CarWithin brings navigation and music to your phone or a compatible dashboard.** Run CarPlay on your iPhone, in a browser or on a wireless CarLife head unit. Android receives CarLife on the same phone and supports touch input and Wi-Fi Direct dashboard streaming.

## Download and install

> **If you use on-device CarPlay, hold off on upgrading to iOS 27.4.** On-device CarPlay support is pending. On iOS 27.4, browser and supported Wi-Fi dashboard outputs switch to Compatibility mode with the GPS speedometer by default.

| Platform | Package | Release notes | Source |
| --- | --- | --- | --- |
| iOS / iPadOS 16+ | [IPA](https://github.com/xmz28/CarWithin/releases/download/v1.4.0/CarWithin-1.4.0-unsigned.ipa) | [1.4.0 (32)](https://github.com/xmz28/CarWithin/releases/tag/v1.4.0) | [tar.gz](https://github.com/xmz28/CarWithin/releases/download/v1.4.0/CarWithin-1.4.0-source.tar.gz) |
| Android 8+ | [APK](https://github.com/xmz28/CarWithin/releases/download/android-v1.4.0/CarWithin-Android-1.4.0.apk) | [1.4.0 (15)](https://github.com/xmz28/CarWithin/releases/tag/android-v1.4.0) | [ZIP](https://github.com/xmz28/CarWithin/releases/download/android-v1.4.0/CarWithin-Android-1.4.0-source.zip) |

**iOS** requires signing. Reuse your bundle ID and compatible signing credentials for upgrades. **Android** needs a compatible provider such as Xiaomi CarWith or Baidu CarLife+.

[Download page](https://www.carwithin.top/#download) · [Quark download](https://pan.quark.cn/s/4672153beb39) · [All releases](https://github.com/xmz28/CarWithin/releases)

<details>
<summary>Installation, upgrades and changes</summary>

### iPhone / iPad

- Download `CarWithin-1.4.0-unsigned.ipa` under Assets, then sign and install it with your sideloading tool. **When updating, reuse the same bundle ID and a compatible signing setup** so saved Wi-Fi presets and vehicle pairings are preserved.
- Requires iOS/iPadOS 16.0+ on arm64. On-device CarPlay, audio, and background behavior are not fully tested on iOS 16.x. CarWithin uses private iOS interfaces, so compatibility may need re-verification after an OS update.

### Android

- Requires Android 8.0+. Running CarLife on the same phone requires a compatible CarLife component. Existing users can update under Settings → About → Check for updates.

**Android 1.4.0** adds experimental presets for the 2026 SYM Husky 150, Likemoto Gobi 250 and NIU NX Wind Pro. Swipe left from the right edge to open the fullscreen menu. You can now copy a connection summary and use Quark Drive when GitHub is slow. [Android guide](android/README.en.md)

[![Release](https://img.shields.io/github/v/release/xmz28/CarWithin?label=release)](https://github.com/xmz28/CarWithin/releases/latest)

**iOS 1.4.0 (32)**

- Browser projection can start immediately when Wi-Fi already has an address at launch. The app still waits for the address to settle after network changes.
- Open http://c.local/ in a browser. The alias is on by default and can be renamed. The old default port 9888 migrates to 80. Custom ports are retained.
- Choose Compatibility mode for a GPS speedometer or animated test pattern. Experimental split view pairs the CarPlay home screen or secondary map with the speedometer.
- Improved handling of calls and audio interruptions. Export logs or draft an email from Feedback. Logs include the app version, device model and OS version.
- Adjusted the Shouqu 4.3-inch display area and added presets including the CFMOTO 800NK Standard 5-inch, SYM Husky 150 and SYM Cruisym 250.
- [Version history](CHANGELOG.en.md)

</details>

## Does the map update when Wi-Fi returns?

We fixed a freeze on some dashboards when switching apps. A dashboard can acknowledge a connection while still showing the last intersection. **iOS 1.3.0** checks for fresh CarPlay frames. Enable background keep-alive and let the iPhone rejoin the dashboard’s Wi-Fi when you return.

We projected from a real iPhone to a Mac emulating the dashboard. With the app in the background, we interrupted the connection and froze the old video source. The Mac decoded both streams to check whether a page change appeared on the dashboard.

| Development build test | Result |
| --- | --- |
| 69 built-in presets | All 69 showed changing pictures again. We confirmed 135 of 138 page changes in the first pass. Three lacked a reference frame. |
| Six presets, 12 min 15 s each | All 18 simulated outages of 8, 35 and 60 seconds recovered in the background. |
| Wi-Fi switched off and on in iPhone Settings | One retest each with CFMOTO 500SR, Ninebot 7-inch and ZEEHO AE2 Pro recovered without reopening the app. |

The receiver was a Mac. Dashboard firmware, Bluetooth wake-up and network conditions can affect real vehicles. [Methods and results (Chinese)](docs/ios-1.3.0-recovery.md)

![CarWithin connection diagram showing playback on iPhone and output to a browser, wireless CarLife, compatible dashboards, or experimental AirPlay.](docs/images/carwithin-connections-en.png)

## Dashboard compatibility

**[Search by brand and model](https://www.carwithin.top/#compatibility)** · [iOS dashboard setup](docs/dashboards/README.en.md) · [Android compatibility](android/README.en.md)

Presets cover selected Ninebot, TAILG, ZEEHO, KOVE, Honda and CFMOTO models, among others. Check the phone platform, screen size and firmware. **Experimental presets still need vehicle or stability testing.**

<details>
<summary>Full compatibility table, test results and custom presets</summary>

For step-by-step connection instructions, startup order, and port details per brand, see **[Dashboard Connection Steps & Road-Test Notes](docs/dashboards/README.en.md)**. You can also import external `.cwprofile` presets under Settings → Vehicle Presets (see [vehicle preset specification](docs/vehicle-presets.md) and [`Examples/VehiclePresets`](Examples/VehiclePresets)).

> Entries marked **Experimental** still need on-dashboard video verification or extended stability testing. Both the table below and the [website compatibility search](https://www.carwithin.top/#compatibility) are generated from [`docs/data/vehicles.json`](docs/data/vehicles.json).

<!-- BEGIN VEHICLE_TABLE -->
| Brand / Dashboard | Status | Connection & Default IP | Official App Requirement | Min Version | Notes & Guide |
| --- | --- | --- | --- | --- | --- |
| **Ninebot** · 4.3-inch & 5-inch dashboards | Road-tested | Dashboard Wi-Fi (UDP) + optional BLE wake (IP: 5": 192.168.1.1 / 4.3": 192.168.169.1) | Optional BLE auto-wake; or start CarWithin before Ninebot app | `v1.0.9+` | Verified lock-screen playback and automatic recovery after returning to the vehicle; separate pairing per size and BMS card overlay. [Setup guide](docs/dashboards/README.en.md#ninebot-43-inch-5-inch-and-7-inch-dashboards) |
| **Ninebot** · 7-inch dashboard | Video confirmed | Dashboard Wi-Fi (KCP/UDP 5012) (IP: 192.168.1.1) | Start CarWithin first, then enable casting in Ninebot app (keep in background) | `v1.0.5+` | Confirmed video on one 7-inch unit; reconnect improved in 1.0.11, supports BMS overlay. [Setup guide](docs/dashboards/README.en.md#ninebot-43-inch-5-inch-and-7-inch-dashboards) |
| **TAILG** · 4.3-inch (TL-DASH-V2) | Road-tested | Dashboard Wi-Fi (PXC JPEG) (IP: 192.168.1.1) | None (close other casting apps) | `v1.0.5+` | 480×272 up to 20 FPS; confirmed on-vehicle video, lock-screen recovery, and auto-start. [Setup guide](docs/dashboards/README.en.md#tailg-43-inch-and-7-inch-dashboards) |
| **TAILG** · 7-inch dashboard | Experimental | Dashboard Wi-Fi (PXC) (IP: Auto-discover / 192.168.1.1) | None (close other casting apps) | `v1.0.11+` | Added in 1.0.11 as an experimental preset; awaiting on-vehicle verification. [Setup guide](docs/dashboards/README.en.md#tailg-43-inch-and-7-inch-dashboards) |
| **ZEEHO** · AE4 MAX2+ 6.2-inch | Road-tested | Dashboard Wi-Fi (legacy PXC H.264) (IP: Auto-discover (manual optional)) | None (use ZEEHO app briefly to wake if needed) | `v1.0.4+` | 1024×480 up to 25 FPS; verified on-vehicle video, lock-screen updates, and BMS card overlay. [Setup guide](docs/dashboards/README.en.md#zeeho-dashboards) |
| **ZEEHO** · AE6 Pro, AE4i Pro+, AE5i / AE5i Pro (6.2-inch) | Adapted | Dashboard Wi-Fi (PXC H.264 negotiated) (IP: Auto-discover (manual optional)) | None (exit ZEEHO app casting) | `v1.0.10+` | AE6 Pro supports handlebar button passthrough; AE4i Pro+ handshake and AE5i Pro canvas refined in 1.0.8–1.0.11. [Setup guide](docs/dashboards/README.en.md#zeeho-dashboards) |
| **ZEEHO** · AE2 Pro 5-inch, SE+ 5/5.5-inch | Video confirmed | Dashboard Wi-Fi (PXC H.264) (IP: Auto-discover / 192.168.0.1) | None (exit ZEEHO app casting) | `v1.0.5+` | Contributor confirmed video on AE2 Pro and SE+; SE+ offers 1600×770 or 800×480 canvas. [Scope notes](docs/zeeho-seplus-experimental.md) |
| **ZEEHO** · AE3 / AE3i 5-inch | Experimental | Dashboard Wi-Fi (PXC H.264) (IP: Auto-discover) | None (exit ZEEHO app casting) | `v1.0.11+` | Experimental 5-inch profile added in 1.0.11; awaiting extended vehicle testing. [Setup guide](docs/dashboards/README.en.md#zeeho-dashboards) |
| **KOVE** · 800X Hard, 625X | Video confirmed | Dashboard Wi-Fi (800X Hard H.264 / 625X Yunmo JPEG) (IP: 800X Hard: 192.168.13.1 / 625X: 192.168.4.1) | None (press dashboard ESC on 800X Hard after starting) | `v1.0.9+` | Both 800X Hard (592×800 portrait) and 625X (640×480 without QR scan) have on-vehicle video confirmation. [Test notes](docs/dashboards/README.en.md#kove-dashboards) |
| **KOVE** · 450RR Isle of Man II (H.264) | Video confirmed | Dashboard Wi-Fi (TCP 11111 / 11113) (IP: 192.168.13.1) | None (force-quit official KOVE app first) | `v1.0.10+` | 640×352 H.264 verified on-vehicle; automatic disconnect recovery improved in 1.0.10. [Test guide](docs/dashboards/README.en.md#kove-dashboards) |
| **KOVE** · 450 Rally, 450R Gen 1, 800X Travel (23/24), 450RR HP, 650 | Experimental | ThinkerRide (BLE + Wi-Fi) / EasyConn / Erya (IP: Subnet .1 (per preset)) | None (hold UP key on 450 Rally / 450R when pairing) | `v1.0.8+` | Separate experimental presets per OEM dashboard supplier; awaiting hardware verification. [Setup notes](docs/dashboards/README.en.md#kove-dashboards) |
| **Honda** · NS150LA, NS150GX (2025), NS125LA ABS 5-inch TFT | Video confirmed | Dashboard AP Wi-Fi (EasyConn / PXC H.264) (IP: NS125LA: 192.168.13.1 / others: subnet .1) | None (force-quit Sundiro Honda app to free TCP ports) | `v1.0.8+` | All three verified on-vehicle by contributors; NS125LA requires the ABS 5-inch TFT edition. [Adaptation doc](docs/ns125la-adaptation.md) |
| **Wuyang Honda** · NWG150 | Experimental | Dashboard AP Wi-Fi (NWG150-*, PXC H.264) (IP: Subnet .1) | None (stop Wuyang Honda app casting first) | `v1.0.10+` | 1024×600 source canvas. Version 1.1.2 fixes a reconnect loop caused by a missing channel acknowledgement. [Setup guide](docs/dashboards/README.en.md#honda-cyclone-and-other-motorcycles) |
| **Wuyang Honda** · NWT150 Pro (2025), 7-inch | Experimental | Dashboard Wi-Fi (EasyConn / PXC H.264) (IP: Auto-discover) | None (stop Wuyang Honda app casting first) | `v1.1.2+` | 1024×608 source canvas, with control acknowledgement, time replies, and a keyframe request after reconnect. [Setup guide](docs/dashboards/README.en.md#honda-cyclone-and-other-motorcycles) |
| **Cyclone** · RT150E (5-inch portrait TFT) | Video confirmed | Dashboard AP Wi-Fi (ZS_*, PXC 480×720 portrait) (IP: Subnet .1 / mDNS) | None (force-quit Cyclone app; stay on QR page ~10s) | `v1.0.8+` | 480×720@24 portrait preset added in 1.0.8 with contributor confirmation. [Setup guide](docs/dashboards/README.en.md#honda-cyclone-and-other-motorcycles) |
| **ZXMOTO** · 820R (Adapted), 500RR 25/26 (Experimental) | Adapted | Dashboard AP Wi-Fi (EYLink TCP 11111/11113) (IP: 820R: 192.168.43.1 / 500RR: 192.168.13.1 or 21.1) | None (join iteAP hotspot and start) | `v1.0.10+` | 820R preset added in 1.0.10 with contributor vehicle testing; 500RR presets remain experimental. [Protocol doc](docs/ZXMOTO-EYLINK-PROTOCOL.md) |
| **CFMOTO** · 5-inch & 6.2-inch dashboards | Adapted | Dashboard Wi-Fi (PXC TCP 10920–10922 + 10930 probe) (IP: Subnet .1 (enter actual IP if needed)) | None (exit official CFMOTO casting) | `v1.0.5+` | Supports negotiated dimensions, reconnect retries, and auto-start. [Setup guide](docs/dashboards/README.en.md#cfmoto-dashboards) |
| **CFMOTO** · 450MT, 450NK, 675NK, 800NK Advanced | Experimental | MotoPlay dashboard Wi-Fi | Stop official casting | `v1.1.3+` | Dashboard hotspot required. Use the iPhone for control. |
| **Wuyang Honda** · NWF150 smart armrest edition | Experimental | Dashboard Wi-Fi | Stop official casting | `v1.1.3+` | 600×726 portrait canvas. |
| **GK** · STORR500 | Experimental | Dashboard Wi-Fi | Open casting page | `v1.1.3+` | 480×624 portrait output. |
| **Voge** · DS625X (2026) | Experimental | Dashboard Wi-Fi | Stop official casting | `v1.1.3+` | Clock synchronization and negotiated resolution. |
| **CFMOTO** · 800MT-X (portrait), 700MT-ADV, 800MT, 675SRR, 500SR | Experimental | Dashboard Wi-Fi (EasyConn / PXC H.264) (IP: 800MT-X: 192.168.49.1 / others: mDNS or .1) | None (quit CFMOTO app; 800MT-X supports dashboard Wi-Fi QR import) | `v1.1.0+` | Version 1.1.2 uses a 672×1104 source canvas on the 800MT-X and scales to the negotiated dashboard size. Some 675SRR firmware uses Wi-Fi Direct. [800MT-X doc](docs/cfmoto-800mtx-adaptation.md) |
| **QJMOTOR** · 2026 SRK 600RS (confirmed), SRT550, SRK 450 / SVT 650 (exp.) | Video confirmed | Dashboard Wi-Fi (EasyConn / PXC H.264) (IP: mDNS / subnet .1) | None (quit official QJMOTOR app) | `v1.0.8+` | 2026 SRK 600RS confirmed; SRT550 and SRK 450 / SVT 650 remain experimental. [Setup guide](docs/dashboards/README.en.md#other-motorcycle-presets) |
| **Haojue** · UFR150 VVL | Experimental | Dashboard Wi-Fi (PXC H.264 800×384) (IP: mDNS / subnet .1) | None (quit official app) | `v1.0.10+` | 800×384 preset added in 1.0.10; awaiting extended navigation and recovery testing. [Adaptation doc](docs/ufr150vvl-adaptation.md) |
| **Voge** · 250RR, DS800X, SR150C | Experimental | Dashboard Wi-Fi (EasyConn / PXC H.264) (IP: Auto-discover / subnet .1) | None (select Apple mode on 250RR dashboard) | `v1.1.0+` | Video has been reported on the 250RR. Version 1.1.2 addresses frame request backlog and repeated video frames. [Setup guide](docs/dashboards/README.en.md#other-motorcycle-presets) |
| **Benelli** · 552X (2024–2026 presets), TRK 502/702/702X | Experimental | Dashboard Wi-Fi (EasyConn / Legacy PXC H.264) (IP: 552X: 192.168.0.1 / TRK: subnet .1) | None (quit official app) | `v1.0.11+` | Four 552X presets refined in 1.0.11 alongside TRK; awaiting vehicle re-verification. [552X notes](docs/benelli-552x.md) |
| **Zontes / Moto Morini** · Zontes 150D, 368E, 368G, 703RR; Moto Morini X-Cape 1200 | Experimental | Dashboard Wi-Fi (Zontes EasyConn / Morini Yunmo JPEG) (IP: 150D: 192.168.13.1 / Morini: 192.168.4.1 / others: .1) | None (close official casting app) | `v1.0.11+` | Zontes 150D added in 1.0.11; awaiting on-vehicle verification. [Setup guide](docs/dashboards/README.en.md#other-motorcycle-presets) |
| **Shouqu** · 4.3-inch, 5-inch (H.264 / JPEG), 6.2-inch | Experimental | Dashboard AP Wi-Fi (DIRECT-WJMT_ / SQ_, TCP 10710/10920) (IP: Subnet .1 (enter actual IP if needed)) | None | `v1.0.9+` | 480×208 tested on one unit; 5-inch offers H.264 and JPEG presets, disconnect handling improved in 1.0.11. [Setup notes](docs/dashboards/README.en.md#zxmoto-and-shouqu-dashboards) |
| **Custom Preset** · Third-party .cwprofile packages | Extensible | Built-in engines or declarative TCP/UDP templates (IP: Defined by preset) | Depends on preset | `v1.1.1+` | Import via file, GitHub URL, or QR code under Settings → Vehicle Presets without rebuilding the app. [Preset spec](docs/vehicle-presets.md) |
<!-- END VEHICLE_TABLE -->

</details>

## Quick start

**iPhone**

1. Join Wi-Fi. Internet access is optional. For a dashboard, usually join its hotspot.
2. Save the network under Wi-Fi & Network and tap Start CarPlay.
3. Use touch controls on the phone or choose a destination under Settings → Current Output and follow its setup guide.

**Android** · [Setup and compatibility](android/README.en.md)

1. Turn on Wi-Fi and put the dashboard in projection mode.
2. Choose the dashboard type under Current Output, scan and connect to your own display.
3. Tap Start Local CarLife, follow the provider’s prompts and return to CarWithin to see the picture.

<details>
<summary>iPhone outputs, full screen, Picture in Picture and lock screen</summary>

| Goal | Select under Current Output | Success indicator | Section |
| --- | --- | --- | --- |
| Use directly on iPhone | No change needed | Main screen shows CarPlay video | [Quick start](#quick-start) |
| Cast to tablet, PC, or car browser | Browser | Page displays CarPlay with touch | [Browser playback and audio](#browser-playback-and-audio) |
| Cast to wireless CarLife head unit | CarLife | Head unit displays CarPlay with touch | [Other output methods](#other-output-methods) |
| Cast to scooter / motorcycle dash | Matching vehicle preset | Dashboard shows video; card shows active | [Dashboard compatibility](#dashboard-compatibility) |

1. **Use CarPlay on the iPhone:** Open CarWithin, save your current Wi-Fi SSID and password under Wi-Fi & Network (enable open-network if passwordless; manage multiple networks under Wi-Fi Presets), and tap **Start CarPlay**. Use touch controls directly or enter fullscreen.
2. **Receive on another device’s browser:** Under Settings → Current Output, choose **Browser** and enable the local receiver page under Output Settings. Connect both devices to the same Wi-Fi, start CarPlay, and open the HTTP URL shown in the app on the receiving browser.
3. **Background & lock-screen playback:** Enable **Allow CarPlay While Locked** under iOS **Settings → General → CarPlay → CarWithin**. Picture in Picture starts when leaving the app by default; Apple Shortcuts actions are also available to start or stop sessions.

</details>

## In use

**iPhone · CarPlay navigation and media**

<img src="docs/images/carplay-navigation.jpg" width="540" alt="Navigation on the left, trip and media controls on the right">

<details>
<summary>Android photos · Xiaomi 15 and KOVE 625X</summary>

These privacy-masked photos show an Android 1.1.0 test build with a modified frame rate. [Test setup and limitations (Chinese)](docs/625X-test-report-2026-12.md)

<img src="docs/625X-test-images/phone-carlife-848x480-masked.jpg" height="270" alt="Phone preview"> <img src="docs/625X-test-images/instrument-carlife-masked.jpg" height="270" alt="Dashboard photo">

</details>

## Browser playback and audio

Connect the iPhone and receiver to the same Wi-Fi. Select Browser, enable the LAN receiver and start CarPlay. Open the full HTTP address shown in the app on the receiver to see and control CarPlay.

> **Stop sharing when finished:** The local receiver page has no sign-in—any device on the network that reaches its URL can view and control CarPlay. Use a trusted network and stop CarPlay when done.

<details>
<summary>Ports, HTTPS certificates, audio and resolution</summary>

| Mode | When to use it | Default port |
| --- | --- | --- |
| HTTP | First connection, network troubleshooting, or MSE compatibility playback | `80` |
| HTTPS | Lower-latency playback in browsers supporting WebCodecs | `9889` |

- Browser output enables the local alias by default. On the same Wi-Fi, open `http://c.local/` or customize the name (e.g. `ride.local`). The old default port 9888 migrates once to 80 with the alias enabled. Custom ports are preserved. Include nonstandard ports, e.g. `http://c.local:9888/`. Use the displayed IP address if mDNS is unavailable.

- **Set up HTTPS:** Open the HTTP receiver page on the **receiving device** first, tap HTTPS setup, verify the certificate fingerprint against the iPhone log, and install/trust the local root CA (on iOS, enable full trust under Certificate Trust Settings; on Android, install as a CA certificate). For `sslip.io` or `DuckDNS` with imported P12 certificates, see [HTTPS-SETUP.md](HTTPS-SETUP.md).
- **Audio routing:** **iPhone output** (default) uses the active speaker or paired Bluetooth audio route; **Wi-Fi audio** sends sound to the browser after restarting CarPlay (tap Enable Audio on the page if autoplay is blocked; phone calls and Siri stay on the iPhone).
- **Display & vehicle button:** **Follow receiving display** matches the first connected browser viewport automatically. If a head unit stretches, stutters, or shows a black screen, switch to a fixed resolution, 30 FPS, and H.264 under Display settings, or adjust per-output margins under **CarPlay display area**. Customize the home-screen vehicle button under **Vehicle name & button**.

</details>

## Other output methods

- **Wireless CarLife:** Connect head unit and iPhone to the same Wi-Fi → select `CarLife` in CarWithin (leave IP blank for auto-discovery) → open CarLife on the head unit → start CarPlay. Supports video (H.264 up to 1080p@30) and touch; audio uses Bluetooth.
- **Scooter and motorcycle dashboards** Follow the [startup order for your model](docs/dashboards/README.en.md).

<details>
<summary>Experimental CarLink and AirPlay, optional BMS battery cards</summary>

- **CarLink (experimental):** Direct output for head units exposing an ICCOA CarLink session on the current Wi-Fi; enter the 6-digit PIN shown on the head unit. See [docs/carlink-direct.md](docs/carlink-direct.md).
- **AirPlay (experimental):** Choose `AirPlay`, wait for video on the phone, then pick a receiver via the AirPlay icon on the connection card (video is buffered; touch and audio stay on the iPhone).
- **Multi-brand BMS battery cards (optional):** Off by default and strictly read-only. Enable under Settings → Battery & BMS to query telemetry (values expire after 5 seconds without fresh data) and composite cards into local preview, Ninebot 4.3/5/7-inch, and supported ZEEHO outputs, or show in Live Activities. See [ANT BMS display](docs/ant-bms-display.md) and [multi-brand BMS notes](docs/multibrand-bms.md).

</details>

## Troubleshooting and updates

[Troubleshooting (Chinese)](https://www.carwithin.top/#troubleshoot) · [Report an issue](https://github.com/xmz28/CarWithin/issues)

<details>
<summary>Stuck on Connecting CarPlay</summary>

Check that the iPhone is connected to the saved Wi-Fi with matching credentials, toggle iPhone Wi-Fi off and on, and ensure Local Network permission is enabled under iOS **Settings → Privacy & Security → Local Network → CarWithin**.

</details>

<details>
<summary>Browser page won’t open or shows a black screen</summary>

Confirm CarPlay is running, the local receiver page is enabled, and devices aren’t isolated by public Wi-Fi; test HTTP first. For black screens or stutter, try H.264, a lower fixed resolution, 30 FPS, or another browser.

</details>

<details>
<summary>Video plays without sound in browser</summary>

Select **Wi-Fi audio** under Audio settings, restart CarPlay, tap Enable Audio on the page, and check receiver volume.

</details>

<details>
<summary>Dashboard shows no picture</summary>

Verify the iPhone joined the dashboard’s Wi-Fi, the matching preset is selected, official companion casting apps are closed, and follow the brand’s startup order in [docs/dashboards/README.en.md](docs/dashboards/README.en.md).

</details>

<details>
<summary>bind …:5012 failed: Address already in use (errno 48)</summary>

A local port is occupied. Stop CarWithin, quit Ninebot navigation casting and other casting apps, then start CarWithin before opening the companion app.

</details>

<details>
<summary>Updates & bug reports</summary>

Check for updates under **Settings → About → Check for updates** (verifies downloaded IPAs and opens the share sheet for your signing tool; auto-checks every 24h while idle).

**iOS feedback** — After reproducing the problem, open **Settings → Feedback & Suggestions**. Use **Export logs** to save or share the file, or **Email logs to the developer** to review the attachment and add your vehicle model, the time and steps before sending. If Mail is unavailable, copy the address and choose another email app. You can also use the [survey](https://v.wjx.cn/vm/e5IX6eZ.aspx) or [GitHub Issues](https://github.com/xmz28/CarWithin/issues).

Basic logs are saved by default. For longer tests, enable debug mode under **Diagnostics & Experiments → Manage logs** before reproducing the problem. Exports include the app version, build number, hardware model, OS version and connection history. Redact personal information before posting publicly.

</details>

## How it works, contributors and license

[Build from source](SOURCE-BUILD.md) · [Vehicle presets](docs/vehicle-presets.md) · [Update protocol](UPDATE-PROTOCOL.md)

<details>
<summary>How CarPlay works on iPhone</summary>

A virtual accessory lets the iPhone connect to its local CarPlay receiver; CarWithin renders iOS-generated audio/video, forwards touch and button input back, and streams fMP4 (MSE) or raw frames (WebCodecs) over WebSocket. For building from source, see [SOURCE-BUILD.md](SOURCE-BUILD.md).

</details>

CarWithin is based on `tds-car-kit` and distributed under **AGPL-3.0-only**; underlying GPL-3.0-or-later code and third-party components retain their respective licenses—see [LICENSE](LICENSE) and [THIRD_PARTY_NOTICES.txt](THIRD_PARTY_NOTICES.txt). CarLife is adapted from [OpenXPlay-Stream](https://github.com/OpenXPlay/OpenXPlay-Stream) (AGPL-3.0-only); protocol work draws on [PlayPort](https://github.com/youcci/playport), [DiPlay](https://github.com/shihabal3amri/DiPlay), and [xcertplay](https://github.com/shilapi/xcertplay), using MIT-licensed [BigInt](https://github.com/attaswift/BigInt). CarWithin is an independent project with no official affiliation with Apple.

<details>
<summary>Development and testing contributors</summary>

Development and testing contributions: [yiquchangge1](https://github.com/yiquchangge1) (SE+), [武汉 / yuliang-shuji](https://github.com/yuliang-shuji) (AE2 Pro), [Boos4721](https://github.com/Boos4721) (multi-brand BMS, card layouts, Dianling and Xiaoha), [扫毒单位 / SDDW007](https://github.com/SDDW007) (CFMOTO), [ranchen-love](https://github.com/ranchen-love) (CFMOTO 5-inch), [飞扬大大 / F31C-73BD](https://github.com/F31C-73BD) (ZEEHO AE4i Pro+).

[ZaNgVVB](https://github.com/ZaNgVVB) (Ninebot 4.3-inch BLE pairing and auto-wake), [Margele](https://github.com/Margele) (Original Ninebot pairing and navigation auto-start), [chang797](https://github.com/chang797) (Ninebot 4.3-inch heartbeat, disconnect handling, low-latency video pacing, first-frame retries, ANT channel and telemetry compatibility, ANT reconnection, and the vehicle Bluetooth shortcut), [idkdnsnsjs](https://github.com/idkdnsnsjs) (Custom CarPlay display area), [windinvade](https://github.com/windinvade) (2025/2026 ZXMOTO 500RR experimental profiles), [ajian862813451](https://github.com/ajian862813451) (ANT BMS capacity display and ZEEHO vehicle testing), [yin8086](https://github.com/yin8086) (Honda NS150LA support and vehicle testing), [gan-jibamao](https://github.com/gan-jibamao) (Honda NS125LA iOS support and vehicle testing), [zs1211](https://github.com/zs1211) (Honda NS125LA protocol documentation), [DavidPisces](https://github.com/DavidPisces) (Picture in Picture reopening and recovery), 圖圖🚗📱 (Shouqu instrument adaptation and vehicle testing).

[lnuygah](https://github.com/lnuygah) (Honda NS150GX 2025 adaptation and vehicle testing), [CoolTian20](https://github.com/CoolTian20) (Cyclone RT150E portrait preset), [shado1111w](https://github.com/shado1111w) (ZEEHO AE5i Pro 6.2-inch preset), [xxjtong](https://github.com/xxjtong) (KOVE 800X Hard dashboard source and vehicle testing), [qwer2y](https://github.com/qwer2y) (KOVE 450RR Isle of Man II H.264 adaptation, reconnect recovery, and vehicle testing), [jm9h5z47tm-dev](https://github.com/jm9h5z47tm-dev) (ZEEHO AE4i Pro+ handshake fix and AE6 Pro handlebar controls with vehicle testing).

Leon (adaptation source code for 10 experimental dashboard presets), [XiAn-JackMa](https://github.com/XiAn-JackMa) (volume-button mapping, automatic volume restore, and CFMOTO 150SCF vehicle testing), [JerryFake](https://github.com/JerryFake) (ZXMOTO 820R dashboard adaptation and vehicle testing), [nfx3636245877-dotcom](https://github.com/nfx3636245877-dotcom) (background BMS overlay rendering and vehicle feedback, ANT reconnect on foreground).

[kanen321](https://github.com/kanen321) (CFMOTO 800MT-X instrument support, dual-channel keepalive and portrait layout), [silas-zones](https://github.com/silas-zones) (Voge 250RR instrument support and on-bike test-pattern verification), [FANpingan](https://github.com/FANpingan) (Android Honor CarLife adapter connection fix).

Thanks to 阿荣 for SYM protocol and test notes for the 2026 Husky 150 Standard and Cruisym 250, and to 8乘9等于六十几 for the KOVE 800X Cross Android test build and reference material on sharing the Amap window.

[Yont502](https://github.com/Yont502) (ZEEHO AE3/AE3i five-inch profiles and protocol validation), [zhanxin-xu](https://github.com/zhanxin-xu) (Android KOVE 450RR Man Island first generation, EasyConn Bluetooth and full Amap layout), [lzmdps](https://github.com/lzmdps) (Full Amap layout for OPPO Car+ on Android), [zzw757026112-oss](https://github.com/zzw757026112-oss) (iOS 16 startup sequencing reference from CarWithinPro).

</details>

## Author and support

### ☕ Buy me a coffee

CarWithin started as a small side project. Thank you to everyone who shared their experience and helped me spot device compatibility and display issues. If CarWithin has been useful to you, you're welcome to buy me a coffee to support ongoing development, testing, and maintenance.

| Alipay QR code | WeChat appreciation code | Douyin QR code |
| :---: | :---: | :---: |
| <img src="docs/support/alipay.png" alt="Alipay QR code" width="200"> | <img src="docs/support/wechat.png" alt="WeChat appreciation code" width="200"> | <img src="docs/support/douyin.png" alt="Douyin QR code" width="200"> |
| [Open the Alipay link](https://qr.alipay.com/fkx16608y1puemmltuocze0) | [View the full-size WeChat code](docs/support/wechat.png) | [Follow on Douyin](https://v.douyin.com/x64M2NbYj0A/) |

Contributions are entirely optional. Downloads, features, and updates are available to everyone. Starring the project, sharing it, and reporting issues are also ways to help.

Copyright © 2026 xmz28

---

## Star History

Thank you to everyone who has starred CarWithin!

<a href="https://www.star-history.com/?repos=xmz28%2FCarWithin&amp;type=date&amp;legend=top-left">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="https://api.star-history.com/svg?repos=xmz28/CarWithin&amp;type=Date&amp;theme=dark&amp;legend=top-left">
    <source media="(prefers-color-scheme: light)" srcset="https://api.star-history.com/svg?repos=xmz28/CarWithin&amp;type=Date&amp;legend=top-left">
    <img alt="CarWithin Star History Chart" src="https://api.star-history.com/svg?repos=xmz28/CarWithin&amp;type=Date&amp;legend=top-left" width="100%">
  </picture>
</a>
