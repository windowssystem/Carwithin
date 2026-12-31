# Release Changelog

**English** · [简体中文](CHANGELOG.md) · [Back to Project Home](README.en.md)

For release packages, checksums, and full release assets, see [GitHub Releases](https://github.com/xmz28/CarWithin/releases).

## iOS 1.5.0 (34)

- Enable Auto Full Screen on Start in your projection settings to enter full screen on the first frame. This iPhone option is off by default. Reconnecting after you exit will not reopen full screen.
- Try Extra Large (Experimental) for CarPlay icons. The system and screen aspect ratio determine the final layout.
- Improved background projection recovery after audio interruptions, reduced unnecessary speaker overrides, and added audio route and recovery diagnostics.

## iOS 1.4.1 (33)

**If you use on-device CarPlay, hold off on upgrading to iOS 27.4. If you have already upgraded, use Compatibility mode with browsers and supported Wi-Fi dashboards while support is pending.**

- Settings now has five groups. Add and select networks in Wi-Fi & Network. CarPlay Screen and Display & Layout have separate controls.
- For Wi-Fi dashboards on iPhone, open Background & Automation → Vehicle automation to allow automatic locking after video starts or stop projection 5, 10, 30 or 60 seconds after power loss. Restoring power before the deadline cancels the stop.
- The Stop CarPlay shortcut can run in the background and cancel a pending start.
- Browser projection tries an alternate HTTP port when port 80 is busy. Use the full address shown in the app.
- Logs exported from Feedback & Suggestions include the latest projection stage, audio interruptions and output changes. Individual historical logs omit the latest session summary.

## iOS 1.4.0 (32)

**If you use on-device CarPlay, hold off on upgrading to iOS 27.4.** On-device CarPlay support is pending. On iOS 27.4, browser and supported Wi-Fi dashboard outputs switch to Compatibility mode with the GPS speedometer by default.

- Browser projection can start immediately when Wi-Fi already has an address at launch. The app still waits for the address to settle after network changes.
- Open http://c.local/ in a browser. The alias is on by default and can be renamed. The old default port 9888 migrates to 80. Custom ports are retained.
- Choose Compatibility mode for a GPS speedometer or animated test pattern. Experimental split view pairs the CarPlay home screen or secondary map with the speedometer.
- Improved handling of calls and audio interruptions. Export logs or draft an email from Feedback. Logs include the app version, device model and OS version.
- Adjusted the Shouqu 4.3-inch display area and added presets including the CFMOTO 800NK Standard 5-inch, SYM Husky 150 and SYM Cruisym 250.

## iOS 1.3.0 (31)

- Improved recovery when a dashboard freezes after returning to the Home Screen or locking the phone. If Wi-Fi returns without new CarPlay frames, the app attempts to restore the video source.
- Improved reconnection for the CFMOTO 500SR, Ninebot 4.3-inch and ZEEHO AE2. The ZXMOTO 820R now renegotiates the video format and starts with a keyframe.
- Fixed a stall at the buffer edge in the browser compatibility player. Added Traditional Chinese, Japanese and Italian interfaces.
- [Methods and results (Chinese)](docs/ios-1.3.0-recovery.md)

## 1.2.2 Updates

- Improves Wi-Fi address stabilization, startup recovery after network changes, and bounded control connection retry.
- Adds automatic dashboard suggestions, preset QR import from Photos, negotiated source canvas and screen recovery improvements.
- Updates selected Kove and Wuyang-Honda dashboards, adds experimental NWZ150 and optional touch return.
- Experimental factory CarLink setup supports BLE network negotiation and Wi-Fi preset selection or updates. Vehicle video and reconnection require verification.
- Version 1.2.1 (29) remains a prerelease. Initial startup after changing Wi-Fi can still require retry.

## 1.2.0 Updates

- To show the navigation map on the external screen, stop projection and turn on Map only on secondary display below Display in CarPlay settings. The phone keeps the full touch interface. The main screen appears while waiting for the map or after the secondary stream disconnects.
- BMS adds a vertical layout and a Ninebot bottom-right shortcut. The map can show battery data in the browser and on dashboards that already support the overlay.
- Improved video recovery and streaming on 4.3, 5 and 7 inch Ninebot displays and memory use on ZEEHO AE6 Pro. Honda NS125LA users can restore the projection page manually.
- Added experimental read-only Daly / 100Balance and TianPower profiles, improved LuXing reconnection and adjusted local CarPlay clock sync on iOS 16.

## 1.1.3 Updates

- Added seven experimental dashboard presets for the CFMOTO 450MT, 450NK, 675NK and 800NK Advanced, Wuyang Honda NWF150 smart armrest edition, GK STORR500 and 2026 Voge DS625X.
- Improved Ninebot video startup and decoder recovery, ZEEHO discovery and memory handling, and reduced video buffer copies during browser streaming.
- Updated keepalives or frame replies for the QJMotor 600RS, Zontes 368G, CFMOTO 500SR and Haojue UFR150 VVL. Corrected the 2025 Benelli 552X display area.
- Local CarPlay on iOS 16 now identifies the startup stage that timed out and retries keyframe requests when only video configuration arrives.

### Dashboard setup and recovery

- The four new CFMOTO presets require a MotoPlay dashboard that provides a Wi-Fi hotspot. Open the dashboard connection page while parked, join its Wi-Fi, stop casting in the official app and start CarPlay. The 800NK Advanced reserves space at the top. Touch and handlebar controls still need testing.
- The portrait canvases are 600×726 for the NWF150 and 480×624 for the STORR500. The 2026 DS625X responds to clock synchronization requests. Compatibility varies by model year and firmware.
- The 2025 Benelli 552X now uses 800×368 for the source, capture reply and encoder. Other years retain their previous settings.
- Ninebot retains a recovery keyframe during decoder interruptions. ZEEHO supports Bonjour discovery and saves confirmed addresses. The app releases rebuildable rendering caches on memory warnings.
- On iOS 16, cases where the system never requests a video stream still require investigation on the affected device.

## 1.1.2 Updates

- Added an experimental preset for the 2025 Wuyang Honda NWT150 Pro 7-inch dashboard.
- Fixed reconnect loops on the NWG150, improved frame pacing on the Voge 250RR, and adjusted the CFMOTO 800MT-X portrait layout.
- Added Debug Mode for viewing, exporting, and clearing diagnostic logs. Fixed stale primary data after an auxiliary read times out on YanYang BMS.

## 1.1.1 Updates

- **Importable vehicle presets:** Import `.cwprofile` packages from files, GitHub links, or QR codes under Settings → Vehicle Presets, with single or grouped menus, swipe-to-delete, and automatic GitHub Release update checks.
- **Declarative protocol engine:** Describe bounded TCP/UDP control handshakes, heartbeats, length-framed replies, UDP video packetization (H.264 or JPEG), and an independent CarPlay source canvas. See the [vehicle preset specification](docs/vehicle-presets.md).
- Verified on-vehicle video output with a declarative preset on a Ninebot 5-inch dashboard. Reconnection, extended sessions, and other models and display sizes still need testing.

## 1.1.0 Updates

- Start or stop CarPlay directly from Shortcuts. Fixed the overlay left behind when closing Picture in Picture.
- Added experimental CFMOTO 800MT-X, Voge 250RR, and direct CarLink output. Expanded dashboard auto-start.
- Improved CarPlay startup and ANT reconnection, and reduced the download size.

## What’s new in iOS 1.0.11

- Added experimental presets for TAILG 7-inch, Zontes 150D, and ZEEHO AE3 / AE3i 5-inch dashboards.
- Corrected the initial canvas for ZEEHO AE5i Pro and the generic 2024 Benelli 552X preset.
- Improved reconnects for Ninebot 5- and 7-inch dashboards, handling of Shouqu connection loss, and auto-start after CFMoto and ZEEHO 6.2-inch recovery timeouts.
- Live Activities are off by default on new installations. Existing preferences are retained.

See [source builds and MFi identity](SOURCE-BUILD.md#ios) for development.

## What’s new in iOS 1.0.10

- Added ZXMOTO 820R and ZEEHO AE6 Pro, plus experimental presets for Wuyang Honda NWG150 and Haojue UFR150 VVL. The two experimental presets still need extended vehicle testing.
- Improved reconnection on KOVE 450RR Isle of Man II (H.264), ZEEHO 6.2-inch, and CFMOTO 5- and 6.2-inch dashboards.
- Added Shortcuts and Live Activities, independent BMS display options, and customizable volume-button controls.
- Stabilized the order of Bluetooth scan results and extended support for legacy ANT battery telemetry.

## What’s new in 1.0.9

- **Ninebot auto-start and reconnect:** Once auto-start is enabled, return to the vehicle, connect your iPhone to the dashboard Wi-Fi, and open CarWithin to start CarPlay automatically. Pair the vehicle first if it requires Bluetooth wake-up. Automatic recovery after returning to the vehicle was tested on 4.3-inch and 5-inch dashboards. The 4.3-inch, 5-inch, and 7-inch profiles save paired vehicles separately and select them automatically after pairing.
- The browser receiver retries unresponsive connections and requests fresh video on reconnect. Repeated background reconnects were tested.
- **Dashboard auto-start:** Available on supported ZEEHO, CFMOTO, and Ninebot models, plus 4.3-inch Tailing and Shouqu dashboards. Turn it on in Connection Settings or Diagnostics & Experiments. It is off by default.
- Added a KOVE 800X Hard profile with 592×800 portrait H.264 output. The contributor confirmed projection on a vehicle with the public iOS release.
- Updated Shouqu recovery and experimental profiles. Vehicle testing is still pending.
- Improved first-frame recovery and ANT data reconnection. First-frame compatibility passed on a newer iPhone. Older iPhones and ANT hardware still need testing.

## What’s new in 1.0.8

- Shouqu 4.3-inch resends static JPEG frames. Experimental 5-inch and 6.2-inch profiles are available. The 6.2-inch profile accepts 1024×512 or 1024×544 as reported by the dashboard. Sustained projection still needs vehicle testing.
- Reduced frame scheduling delay on Ninebot 4.3-inch, verified on a vehicle.
- Fixed an early disconnect on dashboards using the ZEEHO AE4i Pro+ preset. Added ZEEHO AE5i Pro, Honda NS150GX (2025), Cyclone RT150E, ten experimental dashboard presets contributed by Leon, and a separate KOVE 450RR Isle of Man II H.264 preset.
- Renamed the vehicle settings page and updated contributor credits.

## What’s new in 1.0.7

- Fixed the KOVE 625X dashboard handshake. Projection was confirmed on one bike.
- Ninebot 4.3-inch adds BLE pairing and auto-wake. Video starts after a valid dashboard heartbeat and stops if contact is lost.
- Set per-output margins in Settings → Display → CarPlay display area.
- Added experimental dashboard profiles for Honda NS150LA, NS125LA ABS with the 5-inch TFT, and 2025/2026 ZXMOTO 500RR.
- BMS cards add large-value and draggable layouts and remaining/total capacity. Added read-only Dianling support and Xiaoha battery-level broadcasts.
- Fixed a case where Picture in Picture could not reopen after being closed.

Contributors reported successful projection on both Honda models. Long-running Ninebot black screens, ZXMOTO variants, and the new BMS devices still require hardware follow-up.

## What’s new in 1.0.6

- Added support for Shouqu 480×208 instrument projection.
- Added a ZEEHO AE4i Pro+ profile and improved CFMOTO dimension negotiation, connection retries and encoder recovery.
- Expanded optional BMS cards and access for multiple battery brands. New models still require hardware validation.
- Added more motorcycle instrument profiles and improved connection diagnostics.

The Shouqu report covers the tested instrument only. Other models, firmware, lock-screen behavior and extended use need separate testing.

## What is new in 1.0.5

- Added output profiles for ZEEHO SE+ 5/5.5-inch, AE2 Pro 5-inch, and CFMOTO 5/6.2-inch dashboards, with a reorganized output menu.
- Added optional ANT BMS telemetry and battery cards, disabled by default.
- Added English app and browser-receiver interfaces; some new dashboard messages still fall back to Chinese.
- Improved saved Wi-Fi passwords, CarLife discovery and AirPlay recovery, and added supporter and contributor views.
- Added Feedback & Suggestions between Diagnostics and experiments and About.

The maintainer checked existing functionality for regressions. The new ZEEHO, CFMOTO and ANT BMS paths still need corresponding hardware testing by the maintainer; builds and simulated protocol tests do not establish compatibility with every model.
