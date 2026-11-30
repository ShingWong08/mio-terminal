<div align="center">

<img src="docs/images/readme/icon.svg" alt="Mio Terminal" width="160">

# Mio Terminal

A terminal for ARM64 Android phones that connects to the phone's own adbd over Wireless debugging, so the shell
runs with adb's `shell` permissions. It needs neither a computer nor root.

**English** · [繁體中文](README_zh_Hant.md)

[![Release](https://img.shields.io/badge/Release-FF8FC4?style=for-the-badge)](https://github.com/ShingWong08/mio-terminal/releases/latest)
[![Downloads](https://img.shields.io/badge/Downloads-7CC4FF?style=for-the-badge)](https://github.com/ShingWong08/mio-terminal/releases)
[![MIT License](https://img.shields.io/badge/MIT%20License-FFD166?style=for-the-badge)](LICENSE)
[![Android 11+, ARM64](https://img.shields.io/badge/Android%2011%2B%20%C2%B7%20ARM64-7BE0B0?style=for-the-badge)](#download)

[Download](#download) · [Usage](#usage) · [Build from source](#build-from-source) · [Design notes](docs/DESIGN.md)

</div>

## Features

- **adb shell on the phone itself.** The app runs its own adb server and connects to `127.0.0.1` over Wireless
  debugging (Android 11+), so commands like `dumpsys`, `pm` and `settings` work from the phone.
- **A native ARM64 adb in the APK**, built from AOSP by [ShingWong08/adb-for-arm64](https://github.com/ShingWong08/adb-for-arm64)
  and checked against the release's `SHA256SUMS` at build time.
- **Tabs for a local shell, adb shell and colored adb logcat.** Sessions keep running in the background; a
  notification shows how many are open and has an **Exit all** button.
- **Pairing without leaving the pairing dialog.** Type the 6-digit code into the app's notification while
  Android's "Pair device with pairing code" dialog stays open. The connect and pairing ports are found over mDNS.
- **A one-tap connection lamp**: green when connected, amber while working, red when offline. Tap the red lamp
  to connect.
- **An xterm-compatible terminal** with 256 and 24-bit colors, wide CJK characters, the alternate screen,
  bracketed paste, line drawing and up to 100,000 lines of history. Keyboards that compose, such as Pinyin,
  Cangjie and Zhuyin, work.
- **kitty.conf-style configuration** in `~/.config/mio-terminal/terminal.conf`, edited in Settings, in the
  built-in editor or from any shell: 13 themes, single-color overrides, imported fonts, cursor, padding and an
  extra keys row with macros.
- **App colors that follow the terminal theme** (or Material You), with their own interface font and text size.
- **Quiet when idle**: nothing animates, the cursor stops blinking after 15 seconds without typing, and output
  is drawn at most once per frame. Close all and exit stops the adb server and the process.
- **Open source**, licensed under MIT.

## Download

Releases go to [GitHub Releases](https://github.com/ShingWong08/mio-terminal/releases). Mio Terminal is not on
Google Play.

> [!NOTE]
> No release has been published yet. Until then, [build the APK from source](#build-from-source) and install it
> with `adb install -r app-release.apk`, or copy it to the phone and open it.

| Requirement | Why |
| --- | --- |
| Android 11 or later | Wireless debugging was added in Android 11. |
| ARM64 phone (`arm64-v8a`) | The bundled adb and the terminal's native code are built for ARM64 only. |
| Wi-Fi | Android only offers Wireless debugging while the phone is on Wi-Fi. |
| Developer options | Wireless debugging and pairing are switched on there. |

**First connection**

Turn on Developer options, then tap the red lamp at the top right. The Wireless debugging panel opens: turn
Wireless debugging on, choose **Pair with a notification**, open **Pair device with pairing code** in Developer
options, and type the code into the Mio Terminal notification. Once paired, the lamp turns green and an adb shell
tab opens. Later connections need only a tap on the lamp.

**Wireless debugging after a reboot**

Android turns Wireless debugging off after a reboot or a Wi-Fi change. Under Settings > Connection, **Turn
Wireless debugging on by itself** grants the app `WRITE_SECURE_SETTINGS` through the current adb connection, so it
can switch it back on before connecting.

**Coming from Self-ADB Terminal**

> [!IMPORTANT]
> Mio Terminal was called Self-ADB Terminal and now has a new application ID, `dev.shingwong08.mioterminal`.
> Android installs it as a separate app: pair again, and uninstall the old one when you no longer need it.

## Usage

**Run adb from the local shell.** `adb` is on the `PATH` of every tab and talks to the app's own server, so
after connecting it works like on a computer:

```sh
adb devices
adb shell dumpsys battery
```

> [!WARNING]
> Commands run with adb's `shell` permissions. They can disable or remove system apps for your user
> (`pm disable-user`, `pm uninstall --user 0`) and change system settings (`settings put`). Check what a command
> does before you run it.

**Configure in the text file.** Settings and `~/.config/mio-terminal/terminal.conf` are the same thing; the file
lists every option with a comment. An edit made from a shell applies when you return to the terminal.

```conf
theme dracula
font_size 14
cursor_shape block
ui_colors terminal
show_extra_keys yes
extra_keys ESC TAB CTRL ALT UP DOWN
extra_keys "git status\n" PASTE KEYBOARD
```

**Take the auto-enable permission back** at any time:

```sh
adb shell pm revoke dev.shingwong08.mioterminal android.permission.WRITE_SECURE_SETTINGS
```

## Build from source

You need JDK 17 or later and the Android SDK with these exact packages: `platforms;android-37.2`,
`build-tools;37.0.0`, `ndk;30.0.16248370` and `cmake;4.1.2`. Point Gradle at the SDK with `ANDROID_HOME`, or with
`sdk.dir` in a `local.properties` file in the project folder.

```powershell
git clone https://github.com/ShingWong08/mio-terminal.git
cd mio-terminal
powershell -ExecutionPolicy Bypass -File scripts\fetch-bundled-adb.ps1
.\gradlew.bat testDebugUnitTest assembleRelease
```

`fetch-bundled-adb.ps1` downloads the latest adb-for-arm64 release (`-Tag android-17.0.0_r1` picks another one),
verifies it, and puts it in `app/src/main/jniLibs/` and `app/src/main/assets/`. Without it the APK still builds,
but contains no adb. On Linux and macOS use `scripts/fetch-bundled-adb.sh` (needs `curl`, `jq`, `sha256sum` and
`unzip`) and `./gradlew`.

| Task | Output |
| --- | --- |
| `assembleRelease` | `app/build/outputs/apk/release/app-release.apk`, minified. Signed with the debug key for now. |
| `assembleDebug` | `app/build/outputs/apk/debug/app-debug.apk` |
| `testDebugUnitTest` | Unit test report in `app/build/reports/tests/` |

`Cleanup.bat` deletes the build output and the project's caches; the next build recreates them. Add `/all` to also
delete the downloaded adb.

## Support

Bugs and feature requests go to [GitHub Issues](https://github.com/ShingWong08/mio-terminal/issues). For a
terminal problem, attach the report from the menu: **Diagnostics**, then **Copy**. It lists the device, adb, the
session's processes and its last output.

<a href="https://star-history.com/#ShingWong08/mio-terminal&Date">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="https://api.star-history.com/svg?repos=ShingWong08/mio-terminal&type=Date&theme=dark">
    <img alt="Star history" src="https://api.star-history.com/svg?repos=ShingWong08/mio-terminal&type=Date" width="640">
  </picture>
</a>

## License

Mio Terminal is released under the [MIT License](LICENSE). The bundled adb is licensed under the Apache License 2.0
and the licenses of its dependencies; their full texts are in the APK under `assets/licenses/adb/`.
