<p align="center">
  <img src="docs/icon.png" alt="RP Duo Sec StatusBar Icon" width="128" />
</p>

<h1 align="center">RP Duo Sec StatusBar</h1>

<p align="center">
  <strong>100% Rootless Android 16 Split Notification Shade & Quick Settings for the Retroid Pocket Duo's Bottom Screen (Display 2)</strong>
</p>

<p align="center">
  <a href="https://github.com/aziib/RetroidPocketDuoSecondScreenStatusBar/releases/latest">
    <img src="https://img.shields.io/github/v/release/aziib/RetroidPocketDuoSecondScreenStatusBar?style=for-the-badge&color=1E6AE1" alt="Latest Release" />
  </a>
  <img src="https://img.shields.io/badge/Android-16%20(SDK%2036)-3DDC84?style=for-the-badge&logo=android&logoColor=white" alt="Android 16" />
  <img src="https://img.shields.io/badge/Root-Not%20Required-2E7D32?style=for-the-badge" alt="100% Rootless" />
  <a href="https://github.com/sponsors/aziib">
    <img src="https://img.shields.io/badge/Sponsor-GitHub%20Sponsors-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white" alt="GitHub Sponsors" />
  </a>
  <a href="https://ko-fi.com/megaaziib">
    <img src="https://img.shields.io/badge/Donate-Ko--fi-FF5E5B?style=for-the-badge&logo=ko-fi&logoColor=white" alt="Support on Ko-fi" />
  </a>
</p>

---

## Why This App Exists

Stock Android 16 SystemUI on the **Retroid Pocket Duo** only creates a single status bar and pull-down notification shade on the top display (`displayId = 0`). The bottom 4:3 screen (`displayId = 2`, `1280×960 @ 320dpi`) has a navigation bar, but **no status bar and no pull-down Quick Settings or Notifications shade**.

**RP Duo Sec StatusBar v2.1.1** adds a native-feeling, 120fps, **100% rootless Android 16 Material You 4:3 Split Shade** directly on Display 2 — complete with dynamic Per-App Audio Volume sliders (`DUMP` + `DynamicsProcessing`), working reliably even over fullscreen immersive games and dual-screen apps (`PPSSPP Duo`, `melonDS`, `Eden Duo`, `Balatro`), with zero root scripts and zero tampering with Display 0 notifications.

---

## Screenshots

| Split Shade — Quick Settings (Page 1) & Sliders | Quick Settings — Swipe Right (Page 2) & Media Player |
| :---: | :---: |
| ![Split Shade Page 1](docs/screenshots/shade_page1.png) | ![Split Shade Page 2](docs/screenshots/shade_page2.png) |

| Rootless Wi-Fi Mini Panel on Display 2 | Retroid-Style Screenshot Selector (Upper / Bottom / Both) |
| :---: | :---: |
| ![Wi-Fi Mini Panel](docs/screenshots/wifi_panel.png) | ![Capture Selector](docs/screenshots/capture_selector.png) |

| Hold Notification: Minimize / Hide / Hide App | Dynamic Per-App Audio Volume (Scroll Left Side) |
| :---: | :---: |
| ![Hold Notification Options](docs/screenshots/notif_hold.png) | ![Per-App Audio Volume](docs/screenshots/app_volume.png) |

| 100% Rootless Setup Checklist |
| :---: |
| ![App Setup](docs/screenshots/app_setup.png) |

---

## Features

- **100% Rootless — No Root Script Needed** — Works purely with standard Android permissions and APIs. Never touches Display 0 (`displayId = 0`) windows or system notifications.
- **Native Android 16 4:3 Split Shade** — Purpose-built 2-column layout optimized for the Retroid Pocket Duo's `1280×960` (`640dp × 480dp`) bottom screen with frosted glass blur (`FLAG_BLUR_BEHIND`).
- **Dynamic Material You Theme** — Automatically follows your Android 16 system palette (Monochromatic, Dynamic Wallpaper Color, Dark Mode, and Light Mode).
- **Wi-Fi & Bluetooth In-Shade Mini Panels** — Tapping **Wi-Fi** or **Bluetooth** opens a sleek Material You mini panel right inside the bottom shade showing live connection/paired-device info, with 1-tap buttons to open Android's native Internet Panel / Bluetooth Settings directly on Display 2.
- **Retroid-Style Rootless Screenshot Selector** — Tapping **Capture** lets you choose **Upper Screen** (`Display 0`), **Bottom Screen** (`Display 2`), or **Both Screens** (stitched vertically just like Retroid's native dual-screen screenshot) via a minimal on-demand `AccessibilityService.takeScreenshot()` — saved directly to `Pictures/Screenshots/`.
- **2-Page Swipeable Circled Quick Settings** — Swipe left/right across 16 circled icons:
  - **Page 1:** Wi-Fi (Mini Panel), Bluetooth (Mini Panel), Refresh Rate (`120Hz`/`60Hz`), Fan Mode (`Off`/`Quiet`/`Smart`/`Sport`), Performance Mode (`Std`/`Perf`/`High`), **Triggers** (L2/R2 Mode: `Analog`/`Digital`/`Both`), Do Not Disturb, **Controller** (`Xbox`/`Retro`/`Disconnected`).
  - **Page 2:** Keep Screen On, Night Light, Battery Saver, Airplane Mode (opens Airplane Settings on Display 2), Screen Focus Lock, Capture (Upper / Bottom / Both Selector), Auto-Rotate, Handheld Settings.
- **Dedicated Upper-Right Media Player Card** — Positioned on the upper right above Notifications, displaying album cover art with a subtle tinted backdrop, song title, artist name, and **Previous / Play-Pause / Next** controls. Automatically hides when nothing is playing so Notifications slide up to fill the column.
- **Dual-Panel Brightness & Dual-Screen Volume Sliders** — Iconic Android 16 capsule sliders stacked on the left column for independent **Top Screen** / **Bottom Screen** brightness (both 100% rootless!) and **Top Volume** (`STREAM_MUSIC`) / **Bottom Volume** (`secondary_screen_volume_level`).
- **Dynamic Per-App Audio Volume Mixer (`DUMP` + `DynamicsProcessing`)** — Scroll down on the left column below **Bottom Volume** to independently adjust the audio volume (`0%–100%`) of any app currently playing sound. Each slider displays the app's real icon, attenuates audio cleanly via Android's `DynamicsProcessing` DSP effect (`0 dB` down to `-100 dB`), dynamically appears **only** while an app is actively making sound, and disappears automatically the moment playback stops or pauses.
- **Rich Interactive Notifications (Display 2 Local Safe)** — Circular app icon badges, relative timestamps, expandable text, large thumbnails, Android 16 BAL-safe tap & action launching, crimson **left/right swipe-to-dismiss** (rootless), and **long-press (hold) inline options**:
  - **Minimize / Expand** — Collapse noisy cards to a compact 1-line strip on Display 2.
  - **Hide** — Hide a single notification on Display 2 only (Display 0 stays completely untouched).
  - **Hide App** — Mute an app's notifications on Display 2 only (persisted locally; restore anytime via the **`Hidden (N)`** button in the header).
  - **App Info** & **Dismiss**.
- **Fullscreen & Dual-Screen App Swipe-Down Everywhere** — Automatically upgrades to `TYPE_ACCESSIBILITY_OVERLAY` (immune to `HIDE_NON_SYSTEM_OVERLAY_WINDOWS` and above `TYPE_PRESENTATION` / fullscreen games), handles Android 16's `[Gesture Monitor] edge-swipe` touch pilfering cleanly, and includes a rootless `uid=2000` hardware `fts_ts_sec` top-edge swipe watcher so you can pull down notifications over any fullscreen or dual-screen game.
- **Auto-Hiding Top Horizontal Bar** — Completely invisible when closed so launchers and games remain 100% unobstructed; smoothly reveals only when pulling down from the top edge.
- **120fps Velocity-Tracked Animations** — Hardware-layered 1:1 pull-down & pull-up tracking with Material 3 Emphasized Decelerate physics.

---

## Installation & Usage

### 1. Download & Install the APK
1. Download the latest signed APK from [**Releases**](https://github.com/aziib/RetroidPocketDuoSecondScreenStatusBar/releases/latest).
2. Install the APK on your Retroid Pocket Duo (or via ADB: `adb install -r RP-Duo-Sec-StatusBar-v2.1.1.apk`).

### 2. Rootless Setup (No Root Script!)
1. Launch **RP Duo Sec StatusBar**.
2. Grant the standard permissions using the buttons in the app:
   - **1. Overlay Permission** (required to draw the status bar and shade on Display 2)
   - **2. Notification Access** (required to mirror notifications, swipe-to-dismiss, and Media Player controls)
   - **3. Modify Settings** (for Top Screen brightness & Auto-Rotate)
3. *(Optional)* Grant **DND Access** for 1-tap Do Not Disturb, and tap **Enable Screenshot Capture Service** → turn on **RP Duo Sec Screenshot** in Accessibility Settings to unlock rootless **Upper / Bottom / Both** screenshots.
4. Tap **Start Bar** — swipe down from the top edge of Display 2 anytime!

> **Rootless Hardware Bridge (for Bottom Volume, Fan, Perf, 120Hz, Awake & Focus Lock):**  
> On Android 16, `SettingsProvider` blocks third-party apps from directly writing custom OEM `Settings.System` keys (`secondary_screen_volume_level`, `fan_mode`, `performance_mode`, `min/peak_refresh_rate`, `keep_screen_on`, `screen_focus_lock`) unless called as `uid=2000` (`shell`), while `Night Light` and `Battery Saver` work directly once `WRITE_SECURE_SETTINGS` is granted.  
> Choose **either** 100% rootless option to unlock all 8 controls directly inside the shade:
> - **Option A — Shizuku (Zero Root, Zero PC):** Start [Shizuku](https://shizuku.rikka.app/) on-device via **Developer Options → Wireless Debugging**, then tap **Connect Shizuku** in RP Duo Sec StatusBar.
> - **Option B — 1-Line Rootless ADB Shell Helper (Zero Root, No Shizuku App Needed):** Run once from a PC (or tap the command box inside the app to copy it — grants `WRITE_SECURE_SETTINGS` + `DUMP` for Per-App Volume and starts the rootless `uid=2000` helper):
>   ```bash
>   adb shell pm grant com.rpduo.secstatusbar android.permission.WRITE_SECURE_SETTINGS && adb shell pm grant com.rpduo.secstatusbar android.permission.DUMP && adb shell 'APK=$(pm path com.rpduo.secstatusbar | head -n1 | cut -d: -f2); nohup app_process -Djava.class.path="$APK" /system/bin com.rpduo.secstatusbar.ShellSettingsHelper >/dev/null 2>&1 &'
>   ```
> Without either option, those OEM tiles still work gracefully by opening the corresponding Android / Handheld Settings screen directly on Display 2.

### 3. Gestures
- **Open Shade:** Swipe down from the top edge of the bottom screen (Display 2).
- **More Quick Settings:** Swipe left/right on the circled Quick Settings icons to switch between Page 1 and Page 2.
- **Dismiss Notification:** Swipe any clearable notification card left or right.
- **Minimize / Hide / Hide App (Hold):** Press and hold any notification card to open inline **Minimize**, **Hide**, **Hide App**, **App Info**, and **Dismiss** controls. Tap **Hidden (N)** in the header anytime to restore hidden items.
- **Close Shade:** Swipe up on the bottom drag handle pill, or tap the dimmed area below the shade.

---

## Building from Source

Requirements: **JDK 17**, **Android SDK Platform 36** (`compileSdk = 36`, `minSdk = 31`), **Gradle 8.13** (wrapper included).

```bash
git clone https://github.com/aziib/RetroidPocketDuoSecondScreenStatusBar.git
cd RetroidPocketDuoSecondScreenStatusBar
./gradlew assembleDebug
```

The APK will be generated at `app/build/outputs/apk/debug/app-debug.apk`.

To sign a release build with your own keystore, create a gitignored `keystore.properties` in the project root:
```properties
storeFile=release.keystore
storePassword=your_store_password
keyAlias=your_alias
keyPassword=your_key_password
```
Then run `./gradlew assembleRelease`.

---

## Support the Project

If **RP Duo Sec StatusBar** makes your Retroid Pocket Duo dual-screen experience better, consider supporting development:

- 💖 **Become a GitHub Sponsor:** [https://github.com/sponsors/aziib](https://github.com/sponsors/aziib)
- ☕ **Donate on Ko-fi:** [https://ko-fi.com/megaaziib](https://ko-fi.com/megaaziib)

<p align="center">
  <a href="https://github.com/sponsors/aziib">
    <img src="https://img.shields.io/badge/Become%20a%20GitHub%20Sponsor-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white" alt="Become a GitHub Sponsor" />
  </a>
  &nbsp;
  <a href="https://ko-fi.com/megaaziib">
    <img src="https://img.shields.io/badge/Buy%20Me%20a%20Coffee%20on%20Ko--fi-FF5E5B?style=for-the-badge&logo=ko-fi&logoColor=white" alt="Donate on Ko-fi" />
  </a>
</p>

---

## License

This project is licensed under the terms of the [LICENSE](LICENSE) file in this repository.
