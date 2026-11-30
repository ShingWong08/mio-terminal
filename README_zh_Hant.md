<div align="center">

<img src="docs/images/readme/icon.svg" alt="Mio Terminal" width="120">

# Mio Terminal

ARM64 Android 手機用的終端機。它透過「無線偵錯」連回手機自己的 adbd，所以 shell 有 adb 的 `shell` 權限，不需要電腦，也不需要 root。

[English](README.md) · **繁體中文**

[![Release](https://img.shields.io/badge/Release-FF8FC4?style=for-the-badge)](https://github.com/ShingWong08/mio-terminal/releases/latest)
[![Downloads](https://img.shields.io/badge/Downloads-7CC4FF?style=for-the-badge)](https://github.com/ShingWong08/mio-terminal/releases)
[![MIT License](https://img.shields.io/badge/MIT%20License-FFD166?style=for-the-badge)](LICENSE)
[![Android 11+, ARM64](https://img.shields.io/badge/Android%2011%2B%20%C2%B7%20ARM64-7BE0B0?style=for-the-badge)](#下載)

[下載](#下載) · [使用](#使用) · [從原始碼編譯](#從原始碼編譯) · [設計說明](docs/DESIGN.md)

</div>

## 功能

- **在手機本身執行 adb shell。** App 有自己的 adb server，透過無線偵錯（Android 11 或以上）連去 `127.0.0.1`，所以 `dumpsys`、`pm`、`settings` 這類指令可以直接在手機上用。
- **APK 內建原生 ARM64 adb**，由 [ShingWong08/adb-for-arm64](https://github.com/ShingWong08/adb-for-arm64) 從 AOSP 原始碼編譯，編譯 App 時會用 Release 的 `SHA256SUMS` 核對。
- **本機 shell、adb shell、彩色 adb logcat 分頁。** 切到其他 App 後程式繼續執行；通知會顯示開了幾個分頁，並有「全部結束」按鈕。
- **配對時不用離開配對視窗。** Android 的「使用配對碼配對裝置」視窗保持打開，直接在 App 的通知輸入 6 位配對碼。連線和配對用的 port 透過 mDNS 自動找到。
- **一按即連的狀態燈**：綠色已連線，橙色處理中，紅色離線。按紅燈就開始連線。
- **相容 xterm 的終端機**：256 色和 24-bit 色彩、中日韓全形字、alternate screen、bracketed paste、框線字元，最多 100,000 行歷史紀錄。拼音、倉頡、注音這類要組字的輸入法都可以用。
- **kitty.conf 風格的設定檔** `~/.config/mio-terminal/terminal.conf`，可以在「設定」、內置編輯器或任何 shell 修改：13 個主題、單一顏色覆寫、匯入字型、游標、留白，以及可放巨集的快捷鍵列。
- **介面顏色跟隨終端機主題**（或 Material You），介面字型和文字大小可以另外設定。
- **閒置時不耗電**：沒有任何動畫，停止打字 15 秒後游標停止閃爍，有新輸出時每一幀最多重畫一次。「全部關閉並離開」會停止 adb server 和整個程序。
- **開放原始碼**，採用 MIT 授權。

## 下載

正式版會放在 [GitHub Releases](https://github.com/ShingWong08/mio-terminal/releases)。Mio Terminal 沒有上架 Google Play。

> [!NOTE]
> 目前仍未發佈任何版本。在此之前，請先[從原始碼編譯 APK](#從原始碼編譯)，再用 `adb install -r app-release.apk` 安裝，或者把檔案複製到手機直接打開。

| 需要 | 原因 |
| --- | --- |
| Android 11 或以上 | 無線偵錯由 Android 11 開始才有。 |
| ARM64 手機（`arm64-v8a`） | 內建的 adb 和終端機的原生程式只為 ARM64 編譯。 |
| Wi-Fi | Android 只在連上 Wi-Fi 時提供無線偵錯。 |
| 開發人員選項 | 無線偵錯和配對都在這裏開啟。 |

**第一次連線**

先開啟「開發人員選項」，再按右上角的紅燈，App 會打開「無線偵錯」面板：開啟無線偵錯，選「用通知配對」，在開發人員選項打開「使用配對碼配對裝置」，然後在 Mio Terminal 的通知輸入配對碼。配對成功後狀態燈變綠，並自動開一個 adb shell 分頁。之後再連線，按一下燈就可以。

**重新開機後的無線偵錯**

Android 重新開機或轉換 Wi-Fi 後會關掉無線偵錯。在「設定 → 連線」按「自動開啟無線偵錯」，App 會透過現有的 adb 連線取得 `WRITE_SECURE_SETTINGS` 權限，之後連線前會自己重新開啟無線偵錯。

**從 Self-ADB Terminal 轉過來**

> [!IMPORTANT]
> Mio Terminal 以前叫 Self-ADB Terminal，現在換了新的 application ID `dev.shingwong08.mioterminal`。Android 會把它當成另一個 App 安裝：要重新配對一次，舊版不再需要時可以自行解除安裝。

## 使用

**在本機 shell 執行 adb。** 每個分頁的 `PATH` 都有 `adb`，而且連到 App 自己的 server，所以連線後用法和在電腦上一樣：

```sh
adb devices
adb shell dumpsys battery
```

> [!WARNING]
> 指令以 adb 的 `shell` 權限執行，可以停用或移除你帳戶裏的系統 App（`pm disable-user`、`pm uninstall --user 0`），也可以修改系統設定（`settings put`）。執行前請先確定指令的作用。

**用文字檔設定。** 「設定」頁和 `~/.config/mio-terminal/terminal.conf` 是同一份設定，檔案裏每個選項都附有說明。在 shell 修改後，回到終端機畫面就會生效。

```conf
theme dracula
font_size 14
cursor_shape block
ui_colors terminal
show_extra_keys yes
extra_keys ESC TAB CTRL ALT UP DOWN
extra_keys "git status\n" PASTE KEYBOARD
```

**隨時收回自動開啟的權限：**

```sh
adb shell pm revoke dev.shingwong08.mioterminal android.permission.WRITE_SECURE_SETTINGS
```

## 從原始碼編譯

需要 JDK 17 或以上，以及 Android SDK 和以下套件，版本要完全一樣：`platforms;android-37.2`、`build-tools;37.0.0`、`ndk;30.0.16248370`、`cmake;4.1.2`。用環境變數 `ANDROID_HOME`，或者在專案資料夾的 `local.properties` 寫 `sdk.dir`，告訴 Gradle SDK 在哪裏。

```powershell
git clone https://github.com/ShingWong08/mio-terminal.git
cd mio-terminal
powershell -ExecutionPolicy Bypass -File scripts\fetch-bundled-adb.ps1
.\gradlew.bat testDebugUnitTest assembleRelease
```

`fetch-bundled-adb.ps1` 會下載 adb-for-arm64 最新的 Release（加 `-Tag android-17.0.0_r1` 可指定版本），核對後放到 `app/src/main/jniLibs/` 和 `app/src/main/assets/`。不執行它也能編譯，只是 APK 裏沒有 adb。Linux 和 macOS 用 `scripts/fetch-bundled-adb.sh`（需要 `curl`、`jq`、`sha256sum`、`unzip`）和 `./gradlew`。

| 指令 | 輸出 |
| --- | --- |
| `assembleRelease` | `app/build/outputs/apk/release/app-release.apk`，已縮小。暫時用 debug 金鑰簽署。 |
| `assembleDebug` | `app/build/outputs/apk/debug/app-debug.apk` |
| `testDebugUnitTest` | 單元測試報告在 `app/build/reports/tests/` |

`Cleanup.bat` 會刪除編譯輸出和專案的快取，下次編譯會自動重建。加上 `/all` 會連下載回來的 adb 也刪除。

## 支援

錯誤報告和功能建議請到 [GitHub Issues](https://github.com/ShingWong08/mio-terminal/issues)。終端機出問題時，請附上選單裏「診斷資訊」→「複製」的報告，內容包括裝置、adb、分頁的程序和最後的輸出。

<a href="https://star-history.com/#ShingWong08/mio-terminal&Date">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="https://api.star-history.com/svg?repos=ShingWong08/mio-terminal&type=Date&theme=dark">
    <img alt="Star history" src="https://api.star-history.com/svg?repos=ShingWong08/mio-terminal&type=Date" width="640">
  </picture>
</a>

## 授權

Mio Terminal 採用 [MIT 授權](LICENSE)。內建的 adb 採用 Apache License 2.0 及其依賴的授權，全文放在 APK 的 `assets/licenses/adb/`。
