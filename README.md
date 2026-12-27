<p align="center">
  <img src="docs/icon.png" alt="RP Duo Sec StatusBar Icon" width="128" />
</p>

<h1 align="center">RP Duo Sec StatusBar</h1>

<p align="center">
  <strong>Native Android 16 Split Notification Shade & Quick Settings for the Retroid Pocket Duo's Bottom Screen (Display 2)</strong>
</p>

<p align="center">
  <a href="https://github.com/aziib/RetroidPocketDuoSecondScreenStatusBar/releases/latest">
    <img src="https://img.shields.io/github/v/release/aziib/RetroidPocketDuoSecondScreenStatusBar?style=for-the-badge&color=1E6AE1" alt="Latest Release" />
  </a>
  <img src="https://img.shields.io/badge/Android-16%20(SDK%2036)-3DDC84?style=for-the-badge&logo=android&logoColor=white" alt="Android 16" />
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

**RP Duo Sec StatusBar** solves this by adding a native-feeling, 120fps **Android 16 Material You 4:3 Split Shade** directly on Display 2 — complete with swipeable circled Quick Settings icons, a dedicated Media Player card with album art, independent Top & Bottom screen brightness sliders, interactive notifications, and an auto-hiding top bar that stays completely out of your way while gaming.

---

## Screenshots

| Split Shade — Quick Settings (Page 1) & Media Player | Quick Settings — Swipe Right (Page 2) |
| :---: | :---: |
| ![Split Shade Page 1](docs/screenshots/shade_page1.png) | ![Split Shade Page 2](docs/screenshots/shade_page2.png) |

| Auto-Hidden Top Bar (Zero Clutter While Gaming) | 1-Tap Setup Screen |
| :---: | :---: |
| ![Auto-Hidden Bar](docs/screenshots/display2_hidden.png) | ![App Setup](docs/screenshots/app_setup.png) |

---

## Features

- **Native Android 16 4:3 Split Shade** — Purpose-built 2-column layout optimized for the Retroid Pocket Duo's `1280×960` (`640dp × 480dp`) bottom screen with frosted glass blur (`FLAG_BLUR_BEHIND`).
- **Dynamic Material You Theme** — Automatically follows your Android 16 system palette (Monochromatic, Dynamic Wallpaper Color, Dark Mode, and Light Mode).
- **2-Page Swipeable Circled Quick Settings** — Swipe left/right across 16 Retroid & Android toggles with animated pill page indicators:
  - **Page 1:** Wi-Fi, Bluetooth, Refresh Rate (`120Hz`/`60Hz`), Fan Mode (`Off`/`Quiet`/`Smart`/`Sport`), Performance Mode (`Std`/`Perf`/`High`), Auto-Rotate, Do Not Disturb, Sound/Mute.
  - **Page 2:** Keep Screen On, Night Light, Battery Saver, Airplane Mode, Screen Focus Lock, Capture (Display 2 Screenshot), Top Bar (System Shade), Handheld Settings.
- **Dedicated Upper-Right Media Player Card** — Positioned on the upper right above Notifications (matching Android 16's top screen shade), displaying album cover art with a subtle tinted backdrop, song title, artist name, and **Previous / Play-Pause / Next** controls. Automatically hides when nothing is playing so Notifications slide up to fill the right column.
- **Dual-Panel Brightness & Dual-Screen Volume Sliders** — Iconic Android 16 capsule sliders stacked on the left column for independent **Top Screen** / **Bottom Screen** brightness and **Top Volume** (`STREAM_MUSIC`) / **Bottom Volume** (`secondary_screen_volume_level`).
- **Rich Interactive Notifications** — Circular app icon badges, relative timestamps, expandable text, large thumbnails, Android 16 BAL-safe tap & action button launching, crimson left/right swipe-to-dismiss reveal, and inline **long-press (hold) options** (**Top Screen**, **App Info**, **Dismiss**, **Done**).
- **Auto-Hiding Top Horizontal Bar** — Completely disappears when closed so launchers (like CocoonShell) and games remain 100% unobstructed; smoothly reveals only when pulling down from the top edge.
- **120fps Velocity-Tracked Animations** — Hardware-layered 1:1 pull-down & pull-up tracking with Material 3 Emphasized Decelerate physics.
- **No Magisk / `su` Required** — Embeds a root helper script designed for Retroid's built-in **Handheld Settings → Advanced → Run script as Root** feature, starting an allowlisted localhost root bridge (`127.0.0.1:47291`) and `fts_ts_sec` top-edge swipe watcher.

---

## Installation & Usage

### 1. Download & Install the APK
1. Download the latest signed APK from [**Releases**](https://github.com/aziib/RetroidPocketDuoSecondScreenStatusBar/releases/latest).
2. Install the APK on your Retroid Pocket Duo (or via ADB: `adb install -r RP-Duo-Sec-StatusBar-v1.0.3.apk`).

### 2. Recommended 1-Tap Setup (via Retroid Handheld Settings)
Stock Retroid firmware does not ship a `su` binary, so this app integrates directly with Retroid's built-in **Run script as Root**:

1. Launch **RP Duo Sec StatusBar**.
2. Tap **1. Save Script & Open Handheld Settings (Run as Root)**.
   - This automatically exports the embedded `rpduo_sec_statusbar.sh` script to `Download/rpduo_sec_statusbar.sh` and opens **Handheld Settings**.
3. In Handheld Settings, navigate to **Advanced → Run script as Root** and pick **`Download/rpduo_sec_statusbar.sh`**.
4. The script will automatically:
   - Grant `SYSTEM_ALERT_WINDOW`, `WRITE_SETTINGS`, `POST_NOTIFICATIONS`, `BLUETOOTH_CONNECT`, and safely append `SecNotificationListener` (preserving existing listeners like CocoonShell).
   - Start the allowlisted root bridge daemon (`127.0.0.1:47291`) for per-panel brightness and hardware Quick Settings toggles.
   - Start the `fts_ts_sec` Display 2 top-edge swipe watcher (works even over fullscreen games).
   - Launch the Display 2 status bar service automatically.

> **Tip:** After a reboot, re-run `Download/rpduo_sec_statusbar.sh` via **Handheld Settings → Advanced → Run script as Root** to reconnect the root bridge and top-edge hardware swipe watcher (the overlay itself auto-starts on boot via `BootReceiver`).

### 3. Manual Setup (Without Root Script)
If you prefer not to run the root script:
1. Tap **Overlay Permission** and **Notification Access** in the app and grant both manually.
2. Tap **Start Bar**.
3. Most UI features (pull-down shade, notifications, media player card, sound mute) work without root; per-panel sysfs brightness and privileged toggles (Wi-Fi/BT/DND/Battery Saver/Screenshot) require the root bridge.

### 4. Gestures
- **Open Shade:** Swipe down from the top edge of the bottom screen (Display 2).
- **More Quick Settings:** Swipe left/right on the circled Quick Settings icons to switch between Page 1 and Page 2.
- **Dismiss Notification:** Swipe any clearable notification card left or right.
- **Notification Options (Hold):** Press and hold any notification card to open inline **Top Screen**, **App Info**, and **Dismiss** options.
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
