# Mio Terminal 設計說明

ARM64 專用的原生 Android 終端機：透過 Android 11+ 無線偵錯連回本機 adbd，取得 `shell` 身分的互動式
終端，並能安全地更新 App 內的 `adb` 執行檔。`adb` 來自
[ShingWong08/adb-for-arm64](https://github.com/ShingWong08/adb-for-arm64) 的 Release。

本文件是實作前的架構提案，確認後依「13. 實作階段」逐步完成。

---

## 0. 決策摘要

| 項目 | 決定 | 原因 |
|---|---|---|
| applicationId | `dev.shingwong08.mioterminal` | 指定 |
| App 名稱 | Mio Terminal | Start.txt 指定 |
| 授權 | App 程式碼 MIT；內建的 adb 維持 Apache-2.0 | 見 §12 |
| 依賴版本 | 固定在 `libs.versions.toml`，Dependabot 每週開 PR 升到最新穩定版 | 見 §2.1 |
| ABI | 只有 `arm64-v8a` | 需求；adb-for-arm64 也只發佈 arm64 |
| SDK | `minSdk 30`；`compileSdk`、`targetSdk` 跟最新穩定版（目前 37） | 見 §2.2 |
| adb 執行方式 | 經 `/system/bin/linker64` 載入；server 由 App 以 `server nodaemon` 啟動 | targetSdk 29+ 不能直接執行 filesDir 裡的檔案，見 §5.5 |
| UI | Material 3 Views + ViewBinding，無 Fragment、無 Compose、無 androidx.preference | 體積與冷啟動 |
| adb server 位址 | `ADB_SERVER_SOCKET=localfilesystem:<filesDir>/adb.sock` | 見 §5.5，避免其他 App 借用 shell 權限 |
| adb 隨 APK 附帶 | 是：CI 從 adb-for-arm64 最新 Release 取得並驗 SHA-256，放進 `lib/arm64-v8a/libadb.so` | 首次啟動不需網路；「還原內建版本」的來源；系統不允許 linker 方式時的備援 |
| mDNS | App 端用 `NsdManager`；adb 本身不做 | adb-for-arm64 刻意不編 mDNS（`compat/mdns_disabled.cpp`），`adb pair/connect HOST:PORT` 不受影響 |
| 發佈 | 側載 / GitHub Release，不上 Play | Play 不准從 Play 以外下載可執行程式，adb 更新功能本身就不符合 |

## 1. 從 adb-for-arm64 得到的前提

- Release tag 是 AOSP tag（目前 `android-17.0.0_r1`），標題 `adb 37.0.0 (android-17.0.0_r1, adb 9084198a2d4b)`。
- 資產：`adb`（stripped，約 5.4 MiB）、`adb-arm64-v8a.zip`（adb + BUILD-INFO.txt + licenses/）、
  `SHA256SUMS`（`sha256sum` 格式，內含 `adb` 與 zip 兩行）。
- 以 `ANDROID_API=30` 連結，需要 Android 11+，與本 App 的 `minSdk` 一致。
- 沒有 mDNS 與 fastdeploy；`adb pair 127.0.0.1:PORT CODE`、`adb connect 127.0.0.1:PORT` 可用。
- `patches/adb/0001` 讓沒有 `TMPDIR` 時改用 `~/.android`；本 App 仍一律注入 `TMPDIR`。
- AOSP `client/commandline.cpp` 會讀 `ADB_SERVER_SOCKET`，並在自動啟動 server 時沿用同一個 socket
  spec（已對照 android-17.0.0_r1 原始碼）。
- adb 自動啟動 server 時，用 `GetExecutablePath()`（即 `/proc/self/exe`）重新執行自己：
  `execv(path, ["adb", "-L", socket, "fork-server", "server", "--reply-fd", fd])`（`adb.cpp` 約 1066–1100 行）。
  `adb server nodaemon` 則直接在前景當 server，不會重新執行自己。這兩點決定了 §5.5 的做法。

---

## 2. Gradle 設定與依賴

### 2.1 版本（實作時再以 Google Maven / Maven Central 確認一次）

| 類別 | 依賴 | 版本 |
|---|---|---|
| Build | Gradle | 9.9.3（wrapper 固定 `distributionSha256Sum`） |
| Build | Android Gradle Plugin | 9.5.3（內建 Kotlin 支援，不另套 `kotlin-android`） |
| Build | Kotlin | 2.4.21 |
| Build | SDK / NDK / CMake | platform `android-37.2`、build-tools 37.0.0、NDK r30 `30.0.16248370`（與 adb-for-arm64 相同）、CMake 4.1.2 |
| Runtime | `androidx.core:core-ktx` | 1.19.1 |
| Runtime | `androidx.appcompat:appcompat` | 1.8.0 |
| Runtime | `androidx.activity:activity-ktx` | 1.13.0 |
| Runtime | `com.google.android.material:material` | 1.14.0 |
| Runtime | `org.jetbrains.kotlinx:kotlinx-coroutines-android` | 1.11.0 |
| Test only | `junit:junit` 4.13.2、`org.json:json` | JVM 單元測試；`android.jar` 的 `org.json` 在 JVM 上是 stub，測試需要真的實作。不會進 APK |

不使用 `fragment-ktx`：每個畫面是一個 Activity，對話框用 `MaterialAlertDialogBuilder` /
`BottomSheetDialog`。

**版本更新策略**
- 所有版本只寫在 `gradle/libs.versions.toml` 與 `gradle-wrapper.properties`，同一個 commit 永遠建出同樣的結果。
- `.github/dependabot.yml`：每週檢查 Gradle 依賴、Gradle wrapper 與 GitHub Actions，有新的穩定版就開 PR；
  CI 通過後合併即可升級。大版本（例如 AGP 10）若需要改程式碼，CI 會失敗，PR 留著等處理，不會弄壞 main。
- Dependabot 不管 `compileSdk` / `targetSdk`：另有每週的 sdk-bump workflow，Google 發佈新的穩定版 platform 就開
  PR（§11）。每次升 targetSdk 都可能改變系統行為，合併後要在實機上試一次。NDK 跟 adb-for-arm64 固定的版本走。
- 內建的 adb 不經過 Dependabot：CI 每次建置都抓 adb-for-arm64 當下最新的 Release（§11）。

### 2.2 SDK 設定（`app/build.gradle.kts` 會附上同樣的註解）

```kotlin
android {
    compileSdk = 37            // 實際用 android-37.2（AGP 的 minor API level 寫法）
    defaultConfig {
        minSdk = 30            // Android 11：無線偵錯 + adb 本身的 API 30
        targetSdk = 37         // 跟最新穩定版；sdk-bump workflow 每週檢查（§11）
        ndk { abiFilters += "arm64-v8a" }
    }
    buildTypes.release { isMinifyEnabled = true; isShrinkResources = true }
    // 安裝時把 lib*.so 解壓到 nativeLibraryDir：啟動器與內建 adb 要從那裡執行（APK 內仍是壓縮的）
    packaging.jniLibs.useLegacyPackaging = true
    buildFeatures { viewBinding = true; buildConfig = true }
}
```

targetSdk 跟最新版的連帶影響（都已納入設計）：
- **W^X（targetSdk 29+）**：不能 `execve()` filesDir 裡的檔案 → adb 經 linker 載入（§5.5）。
- **通知權限（targetSdk 33+）**：使用者按「開始配對」時，先說明用途再 `requestPermissions(POST_NOTIFICATIONS)`。
  被拒絕時提供「開啟通知設定」與不靠通知的配對方式（§5.6）。沒有通知權限時前景服務仍會執行，只是通知不顯示。
- **前景服務類型（targetSdk 34+）**：兩個服務都宣告 `specialUse`，附 `PROPERTY_SPECIAL_USE_FGS_SUBTYPE` 說明，
  權限 `FOREGROUND_SERVICE_SPECIAL_USE`。`specialUse` 沒有 Android 15 對 `dataSync` 的 6 小時上限。
- **Edge-to-Edge 強制（targetSdk 35+）、預測返回手勢（targetSdk 36+）**：所有畫面自行處理 insets，返回鍵用
  `OnBackPressedDispatcher`。
- **PendingIntent mutability、`android:exported`（targetSdk 31+）**：全部明寫。
- **16 KB 分頁**：NDK r30 預設以 16 KB 對齊；CI 用 `llvm-readelf` 檢查 `libpty.so`、`libadbexec.so` 與內建 adb，
  安裝 adb 時也檢查 LOAD 對齊不小於裝置的分頁大小（§5.7）。

---

## 3. 原始碼結構

```
adb-shell/
├─ settings.gradle.kts / build.gradle.kts / gradle.properties
├─ gradle/libs.versions.toml, gradle/wrapper/*
├─ scripts/
│  ├─ setup-android-sdk.sh       CI：從 dl.google.com 安裝 cmdline-tools/platform/NDK/CMake（驗 SHA-1）
│  └─ fetch-bundled-adb.sh       CI：抓 adb-for-arm64 最新 Release、驗 SHA256SUMS 與 ELF，放進 jniLibs
├─ .github/workflows/android.yml、.github/dependabot.yml
├─ docs/DESIGN.md（本文件）、README.md、LICENSE（MIT）
└─ app/
   ├─ build.gradle.kts、proguard-rules.pro、lint.xml
   └─ src/
      ├─ main/
      │  ├─ AndroidManifest.xml
      │  ├─ cpp/
      │  │  ├─ CMakeLists.txt          產生 libpty.so 與 libadbexec.so
      │  │  ├─ pty.c                   JNI PTY（§5.1）
      │  │  └─ adbexec.c               adb 啟動器（§5.5）：獨立執行檔，命名成 .so 才會被打包到 nativeLibraryDir
      │  ├─ java/dev/shingwong08/mioterminal/
      │  │  ├─ App.kt                  DynamicColors、通知頻道、全域單例
      │  │  ├─ core/
      │  │  │  ├─ AppPaths.kt          filesDir/cacheDir 佈局（§4）
      │  │  │  ├─ ProcessEnv.kt        組 HOME/TMPDIR/PATH/TERM/ADB_SERVER_SOCKET
      │  │  │  └─ JsonStore.kt         AtomicFile + org.json 讀寫
      │  │  ├─ pty/
      │  │  │  ├─ Pty.kt               external fun 宣告
      │  │  │  └─ PtyProcess.kt        fd 包成 stream、resize、signal、waitFor
      │  │  ├─ terminal/               純 Kotlin，不依賴 android.view（可在 JVM 測試）
      │  │  │  ├─ TerminalEmulator.kt  VT/xterm 狀態機與指令實作
      │  │  │  ├─ ScreenBuffer.kt      ring buffer + reflow
      │  │  │  ├─ Row.kt               IntArray 碼位 + LongArray 樣式
      │  │  │  ├─ Style.kt             樣式打包（§5.2）
      │  │  │  ├─ Utf8Decoder.kt       可跨 read() 邊界的 UTF-8 解碼
      │  │  │  ├─ CharWidth.kt         East Asian Width / 零寬字元表
      │  │  │  ├─ KeyEncoder.kt        按鍵 → 位元組（DECCKM、修飾鍵、F1–F12）
      │  │  │  └─ ColorScheme.kt       16 色 + 預設前景/背景/游標
      │  │  ├─ view/
      │  │  │  ├─ TerminalView.kt      自訂 View：繪製、手勢、輸入
      │  │  │  ├─ TerminalRenderer.kt  依樣式分段批次 drawRect / drawText
      │  │  │  ├─ TerminalInputConnection.kt
      │  │  │  ├─ SelectionController.kt  長按選取、拖曳把手、浮動 ActionMode
      │  │  │  └─ ExtraKeysView.kt     鍵盤上方快捷鍵列（含 CTRL/ALT 黏滯鍵）
      │  │  ├─ session/
      │  │  │  ├─ TerminalSession.kt   PtyProcess + TerminalEmulator + 讀寫執行緒
      │  │  │  ├─ SessionManager.kt    分頁清單、StateFlow
      │  │  │  └─ SessionService.kt    前景服務，讓 Session 不隨 Activity 結束
      │  │  ├─ adb/
      │  │  │  ├─ AdbServer.kt         確保 server 在跑、監看、需要時重啟
      │  │  │  ├─ AdbRunner.kt         非互動 adb 指令（ProcessBuilder + timeout，經啟動器）
      │  │  │  ├─ DeviceTracker.kt     `adb track-devices -l` 長連線 → 裝置狀態 StateFlow
      │  │  │  ├─ WirelessDiscovery.kt NsdManager 探索與解析（§5.6）
      │  │  │  ├─ PairingService.kt    配對助手前景服務 + RemoteInput 通知
      │  │  │  ├─ PairingInput.kt      解析「配對碼 / 埠號 配對碼」
      │  │  │  └─ ConnectionController.kt  配對、連線、自動連線、server 啟停的狀態機
      │  │  ├─ binary/
      │  │  │  ├─ ElfInspector.kt      ELF header 驗證
      │  │  │  ├─ Sha256Sums.kt        SHA256SUMS 解析
      │  │  │  ├─ ReleaseClient.kt     HttpsURLConnection + JSONObject、ETag 快取
      │  │  │  ├─ BinaryInstaller.kt   暫存 → 驗證 → 試跑 → 原子替換 → 回滾（§5.7）
      │  │  │  └─ BinaryInfo.kt        adb/adb.json：版本、來源、SHA-256、安裝時間
      │  │  ├─ settings/
      │  │  │  ├─ AppSettings.kt       SharedPreferences 包裝 + 變更 Flow
      │  │  │  ├─ ColorPresets.kt      內建配色
      │  │  │  ├─ KeyLayout.kt         快捷鍵列格式
      │  │  │  └─ Macro.kt             指令巨集
      │  │  └─ ui/
      │  │     ├─ MainActivity.kt      終端機（§6.1）
      │  │     ├─ DeviceActivity.kt    無線偵錯（§6.2）
      │  │     ├─ BinaryActivity.kt    adb 執行檔（§6.3）
      │  │     ├─ SettingsActivity.kt  設定（§6.4）
      │  │     ├─ sheets/              新分頁、顏色、快捷鍵、巨集編輯器
      │  │     └─ ThemeHelper.kt       深淺色 / AMOLED / 動態取色
      │  └─ res/  layout/ values/ values-night/ values-b+zh+Hant/ drawable/（向量圖示）xml/
      ├─ test/  …  JVM 單元測試（§10）
      └─ (jniLibs/arm64-v8a/libadb.so 由 scripts/fetch-bundled-adb.sh 產生，不進 git)
```

## 4. 執行期檔案佈局

```
filesDir/
├─ adb/
│  ├─ adb            目前使用的版本（0500 唯讀，經 linker 載入）
│  ├─ adb.bak        上一版，供回滾
│  ├─ adb.new        暫存（驗證中；成功即改名，失敗即刪除）
│  └─ adb.json       BinaryInfo：版本字串、release tag、來源、SHA-256、時間
├─ bin/              終端機 PATH 的第一個目錄
│  └─ adb → <nativeLibraryDir>/libadbexec.so（符號連結，每次啟動重建）
├─ home/             $HOME
│  ├─ .android/adbkey(.pub)   adb 自己產生
│  └─ .mkshrc        使用者可自訂（$ENV 指向它）
├─ adb.sock          adb server 的 unix socket（目錄權限只有本 App 的 uid）
├─ fonts/            匯入的 .ttf/.otf
└─ profiles/         keys.json、macros.json、colors.json（AtomicFile）
cacheDir/
├─ tmp/              $TMPDIR（adb.<uid>.log 在這裡）
└─ download/         下載中的檔案
```

---

## 5. 模組設計

### 5.1 JNI PTY（`app/src/main/cpp/pty.c`，約 250 行 C）

```kotlin
object Pty {
    external fun createSession(cmd: String, args: Array<String>, cwd: String,
                               env: Array<String>, rows: Int, cols: Int): IntArray // [masterFd, pid]
    external fun setWindowSize(fd: Int, rows: Int, cols: Int, cellW: Int, cellH: Int)
    external fun waitFor(pid: Int): Int          // 正常結束回傳 exit code，被訊號殺掉回傳 -signal
    external fun sendSignal(pid: Int, sig: Int)  // 對 process group 送：kill(-pid, sig)
    external fun close(fd: Int)
}
```

`createSession` 流程：
1. **fork 之前**把 Java 字串全部轉成 C 的 `argv` / `envp`。
2. `posix_openpt(O_RDWR | O_NOCTTY | O_CLOEXEC)` → `grantpt` → `unlockpt` → `ptsname_r`。
3. master 端 termios：開 `IUTF8`、關 `IXON`（避免 Ctrl+S 凍結畫面）；`TIOCSWINSZ` 設定初始大小。
4. 建立啟動回報 pipe（`O_CLOEXEC`），然後 `fork()`。
5. 子行程**只用原始系統呼叫**（`syscall(__NR_...)`），不經過 libc 包裝：
   - 啟動 pipe 移到 fd 3，每完成一步寫一個位元組；
   - `rt_sigprocmask` 清空遮罩、`rt_sigaction` 把所有訊號恢復預設（繞過 ART 的 libsigchain）；
   - `setsid` → 開 slave → `ioctl(TIOCSCTTY)` → `dup3` 到 0/1/2；
   - 關閉 fd 4 以上：kernel 5.9+ 用 `close_range`，舊 kernel 讀 `/proc/self/fd` 逐一 `close`；
   - `chdir(cwd)` → `execve`；失敗時把 errno 寫進 pipe 與終端機，`exit_group(127)`。
   `execve` 成功時 pipe 因 `O_CLOEXEC` 自動關閉，父行程讀到 EOF 就知道程式已啟動。
6. 父行程回傳 `[masterFd, pid, startupFd]`；錯誤時丟 `IOException`。

> 實機教訓（POCO X3 GT，kernel 4.14）：子行程是多執行緒 ART 行程只剩一條執行緒的複製品。
> 舊 kernel 沒有 `close_range`，改用 libc 的 `close()` 逐一關檔時，bionic 的 fdsan 發現在關閉
> Java 擁有的 fd，觸發錯誤處理而卡死，shell 永遠沒有執行。所以 fork 之後一律用原始系統呼叫。
> 啟動超過 5 秒沒有完成時，終端機會顯示停在第幾步，「診斷資訊」也會列出。

Kotlin 端 `PtyProcess`：
- `ParcelFileDescriptor.adoptFd(masterFd)` 包成 `FileInputStream` / `FileOutputStream`（公開 API，不用反射）。
- **讀取執行緒**（每個 Session 一條平台執行緒）：`read(ByteArray(16384))` → 持鎖餵給 emulator → 要求重繪。
  模擬器處理不及時，讀取執行緒自然停在處理上，PTY 核心緩衝區滿了寫入端（例如 `logcat`）就會被擋住，
  形成背壓，不會無限堆積記憶體。
- **寫入**：單執行緒 dispatcher（`Dispatchers.IO.limitedParallelism(1)`），大量貼上不會卡 UI。
- **等待執行緒**：`waitFor` 回來後標記 Session 結束，顯示 `[程序已結束，代碼 N]`。

### 5.2 終端模擬器（`terminal/`，純 Kotlin）

**資料模型**
- `Row`：`IntArray codepoints` + `LongArray styles`（長度 = 欄數）+ `wrapped` 旗標 + 稀疏的組合字元表
  （只有出現組合字元的列才配置）。整個畫面不為每個字元配置物件。
- `ScreenBuffer`：容量 `rows + scrollback` 的 `Row` ring buffer。整頁上捲只移動 head（O(1)），被擠出的最舊列
  清空後重用。有捲動區域（DECSTBM）時只在區域內搬移列參照。
- 主畫面 + 替代畫面（alternate screen，沒有 scrollback，給 `top`/`less`/`vim`）。
- 調整大小時主畫面依 `wrapped` 旗標重排（reflow），游標位置一併換算；替代畫面直接裁切/補空白。
- 記憶體：每格 12 bytes。5,000 行 × 100 欄 ≈ 6 MB；上限 20,000 行 ≈ 24 MB（設定頁會顯示估算值）。

**樣式打包（一個 Long）**

| bits | 內容 |
|---|---|
| 0–24 | 前景：bit 24 = TrueColor，其下 24 bits 為 RGB；否則 0–255 為調色盤索引，256 = 預設前景，257 = 預設背景 |
| 25–49 | 背景，同上編碼 |
| 50–63 | 粗體、淡色、斜體、底線、雙底線、閃爍、反白、隱藏、刪除線、寬字元前半、寬字元後半 |

**解析器**：依 vt100.net 的 DEC 狀態機（GROUND / ESCAPE / CSI / OSC / DCS / 忽略狀態），CSI 參數支援 `:` 子參數
（`38:2::R:G:B`）。

| 類別 | 支援 |
|---|---|
| C0 | BEL、BS、HT、LF/VT/FF、CR、SO/SI |
| ESC | `7 8`（存/取游標）、`D E M`、`c`（RIS）、`= >`、`( ) * +` 字集（含 DEC 畫線字元）、`# 8` |
| CSI 游標/編輯 | `@ A B C D E F G H f I J K L M P S T X Z \` a b d e g`、`r`（DECSTBM）、`s u` |
| CSI 模式 | `h l`：IRM、LNM；DEC 私有 1 DECCKM、5、6 DECOM、7 DECAWM、12、25 DECTCEM、47/1047/1049、1000/1002/1003/1006 滑鼠、2004 bracketed paste |
| SGR | 0–9、21–29、30–37/90–97、40–47/100–107、38/48 的 `;5;n` 與 `;2;r;g;b`、39/49 |
| 回報 | DA1/DA2（`c`、`>c`）、DSR `5n` / `6n`、DECRQM 常用模式 |
| 其他 | DECSCUSR 游標樣式、DECSTR、REP、OSC 0/1/2 標題、OSC 10/11 顏色查詢 |

- 延遲換行（最後一欄的 pending wrap）照 xterm 行為處理，`vim`、`top` 才會對齊。
- **寬字元**：內建 Unicode East Asian Width（W/F）與 emoji 範圍表，CJK 佔兩格；零寬字元（Mn/Me/Cf）附加到前一格。
  ASCII 走快速路徑。
- 回應（DSR、DA）經 callback 寫回 PTY。

### 5.3 `TerminalView`

**繪製**
- 讀取執行緒處理完一批位元組後設定 dirty 旗標，由 `Choreographer.postFrameCallback` 每個 vsync 最多重繪一次；
  `logcat` 每秒上萬行也只是每幀畫一次畫面，不會每行觸發一次。
- `onDraw` 持鎖讀取可見列：同樣式的連續格子合併成一段，先 `drawRect` 背景段，再 `drawText(char[], …)` 文字段；
  寬字元或字型 advance 與格寬不符時改成逐字定位。
- 格寬 = `measureText("M")`，行高 = 字型高度 × 行距倍數；游標（方塊/底線/豎線）與閃爍由 `Handler` 計時，
  輸入時暫停閃爍。
- 字型：預設 `Typeface.MONOSPACE`（不額外打包字型，省體積）；匯入的 `.ttf/.otf` 用 `Typeface.createFromFile`，
  缺字（例如中文）仍走系統 fallback。

**輸入**
- 兩種 IME 模式（設定可切換）：
  - *相容中文輸入法*（預設）：`TYPE_CLASS_TEXT | TYPE_TEXT_FLAG_NO_SUGGESTIONS`，處理 `setComposingText`
    （在游標位置顯示組字中文字，不送出）、`commitText`（UTF-8 送出）、`deleteSurroundingText`（送 DEL）。
    拼音、倉頡、注音都需要這條路徑。
  - *原始按鍵*：`TYPE_NULL`，Gboard 直接送 KeyEvent，適合只打英文指令的人。
- 實體鍵盤：方向鍵依 DECCKM 送 `ESC [ A` 或 `ESC O A`，修飾鍵用 xterm 格式（`ESC [1;5A`），Home/End/PgUp/PgDn/
  Ins/Del/F1–F12，`Ctrl+字母` → 控制碼，`Alt` → 前綴 ESC，`Shift+Tab` → `ESC [ Z`，Enter → `\r`，Backspace → `0x7F`。
- 貼上：開啟 bracketed paste 時包上 `ESC[200~ … ESC[201~`；多行貼上前可選擇確認。

**手勢**
- 單指拖曳 / fling：捲動 scrollback（`OverScroller`）。在替代畫面時：程式開了滑鼠追蹤就送 SGR 滾輪事件，
  否則轉成方向鍵（`less`、`vim` 可以直接用手指捲）。
- 雙指縮放：調整字體大小（放開後才送 `TIOCSWINSZ`，避免一路縮放一路觸發 SIGWINCH）。
- 長按：選取一個詞並出現兩個可拖曳把手，浮動 `ActionMode` 提供複製 / 貼上 / 全選 / 分享。
- 輕觸：顯示鍵盤。
- 輸入法高度變化用 `WindowInsetsCompat.Type.ime()` 調整底部 padding，只在動畫結束後 resize PTY。

**快捷鍵列 `ExtraKeysView`**
- Material 3 文字按鈕排成 1–3 列，預設：
  `ESC TAB CTRL ALT - / | UP` 與 `HOME END PGUP PGDN LEFT DOWN RIGHT ~`。
- `CTRL`、`ALT` 是黏滯鍵（按一下作用於下一個按鍵，長按鎖定），也套用在軟鍵盤輸入的字元上。
- 版面格式：每列一行、以空白分隔的按鍵代號，`M:<巨集名稱>` 代表巨集按鈕。編輯器可驗證並重設為預設值。
- 可開關觸覺回饋。

### 5.4 Session 與前景服務

- `SessionService`：第一個 Session 建立時以前景服務啟動，最後一個關閉時停止。常駐通知顯示「N 個工作階段 ·
  已連線 127.0.0.1:41213」與「結束全部」動作。Activity 以 bind 取得 `SessionManager`，旋轉螢幕或回到背景都
  不影響執行中的 shell。
- Session 類型（「＋」新分頁的選項）：

| 類型 | 執行內容 |
|---|---|
| 本機 shell | `/system/bin/sh -l`（App 的 uid，可直接打 `adb`） |
| adb shell | `adb -s <serial> shell`（經啟動器；adb 會向遠端要 PTY，視窗大小變更經 shell protocol 同步） |
| adb logcat | `adb -s <serial> logcat -v color` |
| 自訂指令 / 巨集 | 使用者設定的指令 |

- 每個 Session 的環境變數（`ProcessEnv`）：`HOME`、`TMPDIR`、`PATH=<filesDir>/bin:/system/bin:/system/xbin:…`、
  `ADB_SERVER_SOCKET`、`MIO_ADB=<filesDir>/adb/adb`、`TERM=xterm-256color`、`COLORTERM=truecolor`、`LANG=en_US.UTF-8`、`ENV=$HOME/.mkshrc`、
  `ANDROID_DATA`、`ANDROID_ROOT` 等系統原有變數保留。
- 分頁標題：OSC 0/2 設定的標題優先，否則用類型名稱；程序結束後分頁保留輸出，按任意鍵關閉（可設定成自動關閉）。

### 5.5 adb 的執行方式與安全

**為什麼經過 linker**：targetSdk 29+ 的 App 不能 `execve()` 自己資料夾裡的檔案（SELinux 拒絕 `execute_no_trans`），
但仍可以把那些檔案以可執行的方式載入記憶體。所以不直接執行 adb，而是執行系統的動態連結器：
`execve("/system/bin/linker64", ["linker64", "<filesDir>/adb/adb", 參數…])`。linker 載入 adb 後把參數左移，adb
看到的 argv 跟直接執行時一樣。APK 內的檔案（`nativeLibraryDir`）不受這個限制，可以直接執行。

**linker 方式的副作用與處理**
- `/proc/self/exe` 會指向 linker64。adb 自動啟動 server 時用這個路徑重新執行自己（§1），所以一定失敗
  → server 改由啟動器以 `adb -L <socket> server nodaemon` 啟動，不靠 adb 自己。
- `adb version` 的 `Installed as` 會顯示 linker64，只影響顯示。
- adb 必須是 PIE（`ET_DYN`），安裝前檢查（§5.7）。

**啟動器 `libadbexec.so`**（`cpp/adbexec.c`，約 150 行，APK 內的獨立執行檔）
1. 從環境變數 `MIO_ADB` 取得實際的 adb 路徑，從 `ADB_SERVER_SOCKET` 取得 server 位址。
2. 指令需要 server 時（`version`、`help`、`keygen`、`kill-server`、`server`/`nodaemon` 以外都需要），先試連 server
   socket；連不上就 `fork` → `setsid` → stdin 接 `/dev/null`、stdout/stderr 寫到 `$TMPDIR/adb.<uid>.log` →
   `execve(linker64, [linker64, adb, -L, socket, server, nodaemon])`，最多等 5 秒到 socket 可以連線。
3. `execve(linker64, [linker64, adb, 原本的參數…])`，stdin/stdout/stderr（例如 PTY）原封不動交給 adb。
4. linker 無法載入 filesDir 裡的 adb 時（日後 Android 封掉這條路，或檔案損壞），改為直接執行 APK 內建的
   `nativeLibraryDir/libadb.so`，並讓 App 顯示「目前使用內建版本」。直接執行時 adb 自己的自動啟動也正常。

- App 的 `AdbRunner`、`AdbServer` 與終端機都經過同一個啟動器呼叫 adb，只有一條執行路徑。
- 終端機 `PATH` 的第一個目錄是 `filesDir/bin/`，裡面的 `adb` 是指向 `nativeLibraryDir/libadbexec.so` 的符號連結。
  App 更新後 `nativeLibraryDir` 的路徑會變，所以每次啟動都重建。打 `adb devices` 就跟在電腦上一樣。
- 這不是 Google 文件建議的做法，P1 先在實機上驗證（§13）。

- **私有 server socket**：預設 `ADB_SERVER_SOCKET=localfilesystem:<filesDir>/adb.sock`。adb server 預設聽
  `tcp:localhost:5037`，任何有網路權限的 App 都能連上去，一旦我們已連到本機 adbd，等於把 `shell` 權限讓給所有
  App。改用 App 私有目錄裡的 unix socket，只有本 App 的 uid 能連。設定中保留「TCP 連接埠」選項（預設 5038，
  避開其他 App 的 5037）作為相容模式，切換時會提醒風險。若實機測試發現 socket 模式有問題，退回 TCP 並記錄於此。
- `AdbRunner`：非互動指令用 `ProcessBuilder` 執行啟動器，注入同一組環境變數，
  逾時（預設 15 秒）就 `destroy()`；回傳 exit code、stdout、stderr。
- `DeviceTracker`：維持一條 `adb track-devices -l`，解析「4 位十六進位長度 + 裝置清單」的串流，推送
  `List<Device(serial, state, model)>`。不需要輪詢 `adb devices`。
- `AdbServer`：第一次需要 adb 時經啟動器確保 server 在跑；`track-devices` 串流中斷代表 server 已結束，下次需要時再
  啟動。server 跟著 App 的 process 群組；有 Session 或已連線時，前景服務讓它不被系統回收。

### 5.6 無線偵錯（`NsdManager` + 通知配對）

**探索**
- `WirelessDiscovery` 同時探索 `_adb-tls-pairing._tcp` 與 `_adb-tls-connect._tcp`，以 `Flow` 輸出結果。
- 同一個 Wi-Fi 上其他手機也會廣播同樣的服務，所以只接受解析出的位址屬於本機網路介面
  （`NetworkInterface.getNetworkInterfaces()`）的結果，然後一律連 `127.0.0.1:<port>`。
- API 30–33 的 `resolveService` 同時只能解析一個（否則 `FAILURE_ALREADY_ACTIVE`），用佇列依序解析；
  API 34+ 改用 `registerServiceInfoCallback`，埠號變動時即時更新。
- 任何時候都可以手動輸入 `host:port`（多播被擋、或要連別台裝置時）。

**通知配對（不離開系統配對畫面）**
1. 使用者在 App 按「開始配對」→（沒有通知權限時先說明用途並詢問）→ 啟動 `PairingService`（前景服務；App 在背景時一般行程會被凍結，收不到 NSD
   回呼，所以必須是前景服務）。通知內容：步驟說明 +「開啟開發人員選項」動作（`ACTION_APPLICATION_DEVELOPMENT_SETTINGS`，
   帶 `:settings:fragment_args_key=toggle_adb_wireless` 讓系統標示無線偵錯項目）。
2. 使用者在系統點「使用配對碼配對裝置」，對話框開著時 adbd 會廣播 `_adb-tls-pairing._tcp`。
3. App 解析到本機的配對埠後更新通知：「找到配對服務（埠 37xxx），請輸入配對碼」，附 `RemoteInput` 直接回覆欄位。
   找不到時同一個欄位也接受「埠號 配對碼」兩段輸入。
4. 使用者拉下通知、輸入 6 位數配對碼 → 服務執行 `adb pair 127.0.0.1:<pairPort> <code>` → 通知顯示成功或錯誤原因
   （配對碼錯誤、逾時、對話框已關閉）。
5. 成功後等 `_adb-tls-connect._tcp` 出現 → `adb connect 127.0.0.1:<connectPort>` → 通知「已連線」，
   提供「開啟 adb shell」動作，數秒後服務結束。
- 通知權限被拒或某些 ROM 拉下通知就會關掉配對對話框時：App 內的「配對碼」欄位 + 提示使用分割畫面（系統設定與
  本 App 並排，對話框不會關閉）。
- `PendingIntent` 一律指定本 App 元件、不 export；`RemoteInput` 用的 PendingIntent 在 API 31+ 帶 `FLAG_MUTABLE`。

**連線狀態機（`ConnectionController`）**

```
NoBinary → ServerStopped → Disconnected ⇄ Connecting → Connected(serial)
                                              ↘ Unauthorized / Offline / Failed(reason)
```
- 一鍵動作：連線、重新連線、中斷、開啟 adb shell 分頁、啟動 / 關閉 server，以及顯示 `adb devices -l` 結果。
- 啟動時自動連線（可關）：等 `_adb-tls-connect._tcp` 解析到埠號就連；失敗只顯示狀態，不跳對話框。
- 已連線後提供的工具：
  - **解除子行程限制**（Android 12+ phantom process killer 會在全系統子行程超過 32 個時砍掉 shell）：
    透過自己的 adb 連線執行 `device_config set_sync_disabled_for_tests persistent` 與
    `device_config put activity_manager max_phantom_processes 2147483647`；Android 14+ 則開啟系統的
    「停用子行程限制」設定。執行前顯示會改動什麼。
  - （第二版再做）`pm grant` 本 App `WRITE_SECURE_SETTINGS`，之後可在 Wi-Fi 連上時自動開啟無線偵錯並連線。

### 5.7 adb 執行檔管理（`binary/`）

**來源**
- 線上：可設定的 GitHub Releases API（預設 `https://api.github.com/repos/ShingWong08/adb-for-arm64/releases/latest`，
  只接受 `https://`）。解析 `tag_name`、`name`、`assets[]`，找名稱為 `adb` 與 `SHA256SUMS` 的資產；帶
  `If-None-Match`（ETag）減少未登入 60 次/小時的配額消耗。
- 本機：SAF `OpenDocument` 匯入 `adb` 執行檔，或 `adb-arm64-v8a.zip`（用 `ZipInputStream` 取出 `adb`）。
- 內建：APK 裡的 `libadb.so`（`applicationInfo.nativeLibraryDir`）。`adb/adb` 不存在時自動安裝它。

**安裝流程（全部來源共用 `BinaryInstaller`，每一步顯示在 UI 上）**
1. 串流寫入 `cacheDir/download/`，同時用 `MessageDigest` 計算 SHA-256（不需要再讀一次）。
2. 線上來源：SHA-256 必須等於 `SHA256SUMS` 中 `adb` 那一行，否則中止。本機來源：顯示 SHA-256 讓使用者自行比對。
3. ELF 檢查：`7F 45 4C 46`、`EI_CLASS = 2`（64-bit）、`EI_DATA = 1`（little-endian）、`e_type = ET_DYN`（PIE，
   linker 方式需要）、`e_machine = 0xB7`（EM_AARCH64）、每個 `PT_LOAD` 的對齊不小於裝置分頁大小（16 KB 分頁的裝置
   才不會載入失敗）。任何一項不符立即拒絕並說明原因。
4. 移到 `adb/adb.new`，`Os.chmod(0500)`，經 linker 執行 `adb.new version`（10 秒逾時），必須 exit 0 且輸出含
   `Android Debug Bridge version`，順便取得版本字串。
5. 提示會中斷現有的 adb shell 分頁 → 以目前的 adb 執行 `kill-server` 並等 server 結束。
6. `Os.rename(adb → adb.bak)`、`Os.rename(adb.new → adb)`（同一檔案系統，原子操作）。
7. 再跑一次 `adb version`；失敗就把 `adb.bak` 改回 `adb`（回滾），並回報錯誤。
8. 寫入 `adb.json`；原本已連線的話重新啟動 server 並重新連線。
- 另提供「回到上一版（adb.bak）」與「還原內建版本」，同樣走第 3–8 步。

### 5.8 設定與自訂

- 純量設定放 `SharedPreferences`；快捷鍵、巨集、自訂配色放 `profiles/*.json`（`AtomicFile`，寫入一半當機也不會損毀）。
- 設定變更經 `Flow` 通知，終端機即時套用（字體、配色、游標），不需要重開分頁。
- 內建配色：Material Dynamic（依桌布動態取色產生前景/背景/游標，ANSI 16 色經 `MaterialColors.harmonize`
  調和）、Monokai、One Dark、Solarized Dark、Gruvbox Dark、Pure Black；可再覆寫前景/背景/游標與 16 色的 hex 值。

---

## 6. Material 3 頁面結構

全部使用 `Theme.Material3.DayNight.NoActionBar`。`App.onCreate` 依設定呼叫
`DynamicColors.applyToActivitiesIfAvailable`；AMOLED 模式在深色時再套一層把 surface/background 設成 `#000000`
的 theme overlay。

### 6.1 `MainActivity`（終端機）

```
┌ MaterialToolbar ────────────────────────────────────────────┐
│ Mio Terminal          (● 已連線 127.0.0.1:41213)     [＋] [⋮]    │  ← 狀態 Chip，點擊開 DeviceActivity
├ TabLayout（可捲動，每個分頁有關閉鈕）─────────────────────────┤
│ [本機 ×] [adb shell ×] [logcat ×]                            │
├ TerminalView ───────────────────────────────────────────────┤
│ $ adb shell                                                 │
│ shell@device:/ $ █                                          │
├ ExtraKeysView ──────────────────────────────────────────────┤
│ ESC  TAB  CTRL  ALT   -   /   |   ↑                         │
│ HOME END  PGUP  PGDN  ←   ↓   →   ~                         │
└ 輸入法 ─────────────────────────────────────────────────────┘
```
- `＋` → `BottomSheetDialog`：本機 shell / adb shell（未連線時停用並說明）/ adb logcat / 自訂指令 / 巨集清單。
- `⋮`：無線偵錯、adb 執行檔、設定、複製全部輸出、重設終端機、關閉分頁。
- 首次啟動沒有任何連線時，終端機上方顯示一張 `MaterialCardView`：「設定無線偵錯」→ DeviceActivity。

### 6.2 `DeviceActivity`（無線偵錯）

- **狀態卡**：狀態（顏色 + 文字）、目前 serial、adb 版本、server socket。
- **首次設定卡**（未配對時）：① 開啟無線偵錯（按鈕：開發人員選項）② 開始配對（啟動通知助手）③ 連線。
- **偵測到的服務**：配對埠 / 連線埠即時顯示；手動輸入 `TextInputLayout`（主機、埠號、配對碼）與「配對」「連線」按鈕。
- **動作列**：連線 / 中斷 / 重新連線 / 開啟 adb shell / 啟動 server / 關閉 server。
- **裝置清單**：`track-devices` 結果，每列附狀態 Chip，點選設為新分頁的預設裝置。
- **工具卡**：解除子行程限制（附說明對話框）。

### 6.3 `BinaryActivity`（adb 執行檔）

- **目前版本卡**：版本、release tag、來源（內建 / 線上 / 本機匯入）、SHA-256（可複製）、安裝時間。
- **線上更新卡**：來源網址（點擊到設定修改）、「檢查更新」→ 最新 tag 與大小 →「下載並安裝」，
  `LinearProgressIndicator` 顯示下載進度，下方列出各步驟（下載 → SHA-256 → ELF → 試跑 → 替換）的完成狀態。
- **本機匯入卡**：「選擇檔案（adb 或 zip）」→ 對話框顯示 ELF 資訊與 SHA-256 → 確認後安裝。
- **回滾卡**：回到上一版、還原內建版本。

### 6.4 `SettingsActivity`

不使用 androidx.preference：一個 `NestedScrollView` 內分段的 `MaterialCardView`，每列是 Material 元件。

| 區段 | 項目 |
|---|---|
| 外觀 | 主題（`MaterialButtonToggleGroup`：系統 / 淺色 / 深色）、AMOLED 純黑（`MaterialSwitch`）、動態取色 |
| 終端機 | 配色（附預覽的清單）、自訂前景/背景/游標/16 色（hex 輸入對話框）、字型（系統 / 已匯入 / 匯入…）、字體大小與行距（`Slider`）、游標樣式（方塊 / 底線 / 豎線）與閃爍、Scrollback 行數（附記憶體估算）、提示音（震動 / 閃爍 / 無）、保持螢幕常亮 |
| 輸入 | IME 模式（相容中文輸入法 / 原始按鍵）、快捷鍵列編輯器、觸覺回饋、多行貼上確認 |
| 巨集 | 清單 + 新增/編輯（名稱、指令、是否自動送出 Enter、在目前分頁輸入 / 開新分頁執行） |
| ADB | 啟動時自動連線、新分頁預設類型、server socket 模式（私有 socket / TCP 埠）、更新來源網址 |
| 關於 | App 與 adb 版本、開放原始碼授權（含 adb 的 licenses/） |

---

## 7. Manifest 與權限

| 權限 | 用途 |
|---|---|
| `INTERNET` | `adb connect 127.0.0.1`、NSD、下載更新 |
| `ACCESS_NETWORK_STATE`、`ACCESS_WIFI_STATE` | 判斷 Wi-Fi 狀態（無線偵錯需要 Wi-Fi） |
| `FOREGROUND_SERVICE`、`FOREGROUND_SERVICE_SPECIAL_USE` | `SessionService`、`PairingService`（類型 `specialUse`） |
| `POST_NOTIFICATIONS` | 按「開始配對」時詢問（§2.2） |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | 請使用者把本 App 設成不受電池最佳化限制（§9.1） |
| `VIBRATE` | 觸覺回饋、提示音震動 |
| `WAKE_LOCK` | 長時間指令時可選擇保持 CPU 喚醒（通知中的開關） |

元件：4 個 Activity（只有 `MainActivity` exported）、2 個 Service（不 export）。

## 8. 體積與效能預算

| 項目 | 目標 |
|---|---|
| APK（不含 adb） | ≤ 2.5 MB（R8 + 資源縮減後，Material Components 佔大部分） |
| APK（含 adb） | ≤ 5.5 MB（`libadb.so` 在 APK 內壓縮後約 2.6 MB） |
| `libpty.so` | ≤ 20 KB |
| 冷啟動到終端機可輸入 | 中階機 ≤ 400 ms |
| 高速輸出 | `logcat` 持續輸出時維持 60/120 fps，UI 執行緒每幀工作 < 8 ms |
| GC | 輸出路徑上不為每個字元或每一行配置物件 |

## 9. 已知平台限制與對策

| 限制 | 對策 |
|---|---|
| 無線偵錯需要 Wi-Fi；關閉 Wi-Fi 或重開機後會關掉 | 狀態卡說明；自動連線在 Wi-Fi 恢復後重試；第二版的 `WRITE_SECURE_SETTINGS` 可自動重開 |
| 每次開關無線偵錯，連線埠都會改變 | NSD 即時取得；手動輸入為備援 |
| 某些 ROM 拉下通知會關掉配對對話框 | App 內配對欄位 + 分割畫面說明 |
| Android 12+ phantom process killer | §5.6 的一鍵解除 + 前景服務 |
| 快取中的 App 會被凍結，收不到 NSD 回呼 | 配對與連線期間使用前景服務 |
| 將來 Android 可能禁止以 linker 載入 App 資料夾裡的檔案 | 啟動器自動改用 APK 內建的 adb；adb 改成跟著 App 更新（CI 在 adb-for-arm64 出新版時重新打包），這時無法匯入自編譯的 adb |
| 不能上 Google Play（不准從 Play 以外下載可執行程式） | 側載 / GitHub Release；README 說明 |
| USB OTG 連其他裝置需要 `UsbManager` 授權並傳 fd 給 adb | 不在範圍內；只支援 TCP（本機與網路上的其他裝置） |

### 9.1 Samsung Galaxy S26 Ultra（主要測試機）

選單名稱依 One UI 語言版本略有不同，App 內的說明會同時寫出英文名稱。

- **自動封鎖程式（Auto Blocker）**：會擋下 Play / Galaxy Store 以外來源的 APK。安裝前到「設定 → 安全性與私隱 →
  自動封鎖程式」關閉。
- **電池限制**：Samsung 會讓背景 App 進入睡眠或深度睡眠，即使有前景服務也可能被結束。`DeviceActivity` 的工具卡用
  `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` 請求設為不受限制，並寫出手動路徑（設定 → 應用程式 → Mio Terminal →
  電池 → 不受限制）。
- **開啟開發人員選項**：設定 → 關於手機 → 軟件資訊 → 連按「版本編號」7 次；無線偵錯在「開發人員選項」裡。One UI 不一定
  支援 `:settings:fragment_args_key` 的項目標示，所以通知文字會寫出完整路徑。
- **配對對話框的備援**：One UI 的彈出式畫面或分割畫面可以讓本 App 浮在系統設定上方，配對碼對話框不會關閉。
- **系統版本**：S26 Ultra 之後的 One UI 更新會帶來新的 Android 版本，正好由「targetSdk 跟最新版」的策略涵蓋；
  每次大版本更新後重跑一次 §10 的實機檢查。

## 10. 測試

**JVM 單元測試（`testDebugUnitTest`）**
- `TerminalEmulator`：游標移動、清除、捲動區域、延遲換行、替代畫面切換、SGR（16/256/TrueColor/子參數）、
  CJK 寬字元與組合字元、reflow、DSR/DA 回應、DEC 畫線字元。
- `Utf8Decoder`：跨邊界的多位元組序列、非法序列 → U+FFFD。
- `KeyEncoder`：DECCKM 開關、修飾鍵組合、F 鍵。
- `ElfInspector`：正確的 arm64、x86_64、32-bit、big-endian、截斷檔案。
- `Sha256Sums`、`ReleaseClient` 的 JSON 解析（用錄好的 GitHub API 回應）、`PairingInput`、`KeyLayout`、`Macro`。

**實機檢查（Android 11+，主要是 S26 Ultra）**：linker 方式執行 filesDir 裡的 adb、`PATH` 中的 `adb` 符號連結、
server 由啟動器啟動、通知 `RemoteInput` 配對、NSD 取得埠號、`adb connect 127.0.0.1:<port>`、互動式
`adb shell`（`top`、`Ctrl+C`、顏色、中文輸入）、私有 socket 模式、線上更新 / 本機匯入 / 回滾、旋轉與背景後
Session 仍在。

## 11. GitHub Actions（`.github/workflows/android.yml`）

沿用 adb-for-arm64 的原則：只用官方 `actions/*`，不用 runner 預裝的 SDK/NDK，工具從 `dl.google.com` 下載並驗證。

| 觸發 | 動作 |
|---|---|
| push / pull_request | 建置 debug、`lintRelease`、`testDebugUnitTest`、`assembleRelease`，上傳 APK artifact |
| tag `v*` | 以上全部 + 簽章 + 建立 GitHub Release（APK、`SHA256SUMS`、內建 adb 版本寫進 release notes） |
| workflow_dispatch | 手動建置，可指定內建 adb 的 release tag |
| 每週排程（`sdk-bump.yml`） | 讀 Google 的 SDK 清單（`repository2-3.xml`），有新的穩定版 platform 就開 PR 更新 `compileSdk` / `targetSdk` |
| Dependabot | 每週為 Gradle 依賴、Gradle wrapper、GitHub Actions 開升級 PR |

步驟：`actions/checkout` → `actions/setup-java`（Temurin 21）→ `scripts/setup-android-sdk.sh`（cmdline-tools
SHA-1 固定，`actions/cache` 快取）→ `scripts/fetch-bundled-adb.sh`（GitHub API → 下載 `adb`、`SHA256SUMS`、
zip → `sha256sum -c` → `llvm-readelf` 檢查 AArch64、PIE、LOAD 對齊 ≥ 16 KB → 放到 `jniLibs`，licenses 放到 `assets/licenses/adb/`）→
`./gradlew`（wrapper 驗 `distributionSha256Sum`）→ 上傳。

簽章用 repository secrets：`KEYSTORE_BASE64`、`KEYSTORE_PASSWORD`、`KEY_ALIAS`、`KEY_PASSWORD`。沒有設定時
release APK 改用 debug key 簽章並在檔名標示 `-debugsigned`，避免產出無法安裝的檔案。

## 12. 授權

- 本 App 程式碼：MIT，原創（PTY、終端模擬器、UI 皆不複製其他專案）。repo 根目錄放 `LICENSE`。
- 內建的 adb：仍是 Apache-2.0 與其依賴的授權。adb 是獨立執行檔，跟 MIT 的 App 一起打包沒有衝突，條件是附上它的
  授權文字：CI 從 `adb-arm64-v8a.zip` 取出 `licenses/` 一併打包，「關於」頁可檢視。

## 13. 實作階段

| 階段 | 內容 | 完成時可驗證的結果 |
|---|---|---|
| P1 骨架 | Gradle、Manifest、主題、`pty.c`、`adbexec.c`、內建 adb 安裝、`PtyProcess`、最小可用的模擬器與 `TerminalView`、本機 shell 分頁 | 在 S26 Ultra 上開本機 shell，`adb version`、`adb start-server` 經 linker 方式成功（B 方案的關鍵驗證；失敗就退回 targetSdk 28） |
| P2 終端機 | 完整 VT/xterm、TrueColor、替代畫面、CJK、reflow、IME 兩種模式、實體鍵盤、快捷鍵列、選取複製、縮放、多分頁、`SessionService` | `top`、`vi`、`less` 正常；單元測試通過 |
| P3 adb 管理 | `ProcessEnv`、私有 socket、內建 adb 安裝、線上更新、本機匯入、回滾、`BinaryActivity` | 能更新並回滾 adb |
| P4 無線偵錯 | NSD、`PairingService` 通知配對、連線狀態機、`track-devices`、adb shell / logcat 分頁、解除子行程限制、`DeviceActivity` | 實機自我配對並開 adb shell |
| P5 自訂 | `SettingsActivity`、配色、字型匯入、游標、快捷鍵與巨集編輯器、AMOLED、繁中字串 | 所有設定即時生效 |
| P6 發佈 | GitHub Actions、README、release 簽章 | tag 推上去自動產出 Release APK |
