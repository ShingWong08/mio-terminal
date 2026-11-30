# Mio Terminal 設計說明

ARM64 專用的原生 Android 終端機：透過 Android 11+ 的無線偵錯連回本機 adbd，取得 `shell` 身分的互動式
終端。App 內附一個原生 ARM64 `adb`，來自
[ShingWong08/adb-for-arm64](https://github.com/ShingWong08/adb-for-arm64) 的 Release。

本文件描述目前程式碼的實際做法（`versionName` 0.1.0），以及背後的理由。原本實作前提案裏有、但沒有做出來的
功能，集中列在「13. 實作狀況」，正文只在相關段落簡短註明「未實作」。

---

## 0. 決策摘要

| 項目 | 決定 | 原因 |
|---|---|---|
| applicationId | `dev.shingwong08.mioterminal` | 指定 |
| App 名稱 | Mio Terminal | 指定 |
| 授權 | App 程式碼 MIT；內建的 adb 維持 Apache-2.0 及其依賴的授權 | 見 §12 |
| 依賴版本 | 全部固定在 `gradle/libs.versions.toml` 與 `gradle-wrapper.properties` | 同一個 commit 永遠建出同樣的結果；見 §2.1 |
| ABI | 只有 `arm64-v8a` | 需求；adb-for-arm64 也只發佈 arm64 |
| SDK | `minSdk 30`；`compileSdk` 37（`android-37.2`）、`targetSdk 37` | 見 §2.2 |
| adb 執行方式 | 經啟動器 `libadbexec.so` → `/system/bin/linker64` 載入 `filesDir/adb/adb`；server 由啟動器以 `server nodaemon` 啟動；linker 不行時直接執行 APK 內的 `libadb.so` | targetSdk 29+ 不能直接執行 filesDir 裏的檔案，見 §5.5 |
| UI | Material 3 Views + ViewBinding，無 Fragment、無 Compose、無 androidx.preference | 體積與冷啟動 |
| 設定 | kitty.conf 風格的純文字檔 `~/.config/mio-terminal/terminal.conf`，設定頁逐行修改同一個檔案 | 可以在 shell 裏直接改；GUI 與手改永遠一致；見 §5.8 |
| adb server 位址 | `ADB_SERVER_SOCKET=localfilesystem:<filesDir>/adb.sock` | 見 §5.5，避免其他 App 借用 shell 權限 |
| adb 隨 APK 附帶 | 是：建置前用 `scripts/fetch-bundled-adb.*` 從 adb-for-arm64 取得並驗 SHA-256，放進 `lib/arm64-v8a/libadb.so`；首次啟動複製到 `filesDir/adb/adb` | 不需要網路；linker 方式失效時的備援 |
| mDNS | App 端用 `NsdManager`；adb 本身不做 | adb-for-arm64 刻意不編 mDNS，`adb pair/connect HOST:PORT` 不受影響 |
| 發佈 | 側載 / GitHub Release，不上 Play | Play 不准從 Play 以外下載可執行程式；目前仍未發佈任何 Release |

## 1. 從 adb-for-arm64 得到的前提

- Release tag 是 AOSP tag。目前內建的是 `android-17.0.0_r1`，標題 `adb 37.0.0 (android-17.0.0_r1, adb 9084198a2d4b)`
  （`assets/bundled-adb.json`、`assets/licenses/adb/BUILD-INFO.txt`）。
- 資產：`adb`（stripped，約 5.4 MiB）、`adb-arm64-v8a.zip`（adb + `BUILD-INFO.txt` + `licenses/`）、
  `SHA256SUMS`（`sha256sum` 格式，內含 `adb` 與 zip 兩行）。
- 以 NDK r30、`ANDROID_PLATFORM=android-30` 連結，需要 Android 11+，與本 App 的 `minSdk` 一致。
- 沒有 mDNS 與 fastdeploy；`adb pair 127.0.0.1:PORT CODE`、`adb connect 127.0.0.1:PORT` 可用。
- 以下是實作前對照 AOSP android-17.0.0_r1 原始碼確認的行為，決定了 §5.5 的做法：
  - adb-for-arm64 的 `patches/adb/0001` 讓沒有 `TMPDIR` 時改用 `~/.android`；本 App 仍一律注入 `TMPDIR`。
  - `client/commandline.cpp` 會讀 `ADB_SERVER_SOCKET`，自動啟動 server 時沿用同一個 socket spec。
  - adb 自動啟動 server 時，用 `GetExecutablePath()`（即 `/proc/self/exe`）重新執行自己：
    `execv(path, ["adb", "-L", socket, "fork-server", "server", "--reply-fd", fd])`。
    `adb server nodaemon` 則直接在前景當 server，不會重新執行自己。

---

## 2. Gradle 設定與依賴

### 2.1 版本

| 類別 | 依賴 | 版本 |
|---|---|---|
| Build | Gradle | 9.9.3（wrapper 固定 `distributionSha256Sum`） |
| Build | Android Gradle Plugin | 9.5.3（內建 Kotlin 支援，不套用 `kotlin-android`） |
| Build | Kotlin | 2.4.21（`kotlin-android` plugin 只宣告不套用，用來固定編譯器版本） |
| Build | SDK / NDK / CMake | platform `android-37.2`、build-tools 37.0.0、NDK r30 `30.0.16248370`（與 adb-for-arm64 相同）、CMake 4.1.2 |
| Build | JDK | 17 或以上；`sourceCompatibility` / `targetCompatibility` 17 |
| Runtime | `androidx.core:core-ktx` | 1.19.1 |
| Runtime | `androidx.appcompat:appcompat` | 1.8.0 |
| Runtime | `androidx.activity:activity-ktx` | 1.13.0 |
| Runtime | `com.google.android.material:material` | 1.14.0 |
| Runtime | `org.jetbrains.kotlinx:kotlinx-coroutines-android` | 1.11.0 |
| Test only | `junit:junit` 4.13.2、`org.json:json` 20260814 | JVM 單元測試；`android.jar` 的 `org.json` 在 JVM 上是 stub。不會進 APK |

不使用 `fragment-ktx`：每個畫面是一個 Activity，其餘用 `BottomSheetDialog`、`MaterialAlertDialogBuilder` 與
自繪的 `PopupWindow` 選單。`lifecycleScope` / `repeatOnLifecycle` 由 appcompat / activity 間接帶入。

`gradle.properties` 開了 build cache、configuration cache，並用 `kotlin.compiler.execution.strategy=in-process`，
建置後不會留下獨立的 Kotlin daemon。

**版本更新**：目前只靠手動修改 `libs.versions.toml` 與 `gradle-wrapper.properties`。原本計劃的 Dependabot 與
每週 sdk-bump workflow 沒有建立（toml 開頭的註解仍提到 Dependabot，但 repo 裏沒有 `.github/`）。每次升
targetSdk 都可能改變系統行為，升級後要在實機上試一次。NDK 跟 adb-for-arm64 固定的版本走。

### 2.2 SDK 設定（節錄 `app/build.gradle.kts`）

```kotlin
android {
    compileSdk { version = release(37) { minorApiLevel = 2 } }   // android-37.2
    buildToolsVersion = "37.0.0"
    ndkVersion = "30.0.16248370"
    defaultConfig {
        minSdk = 30            // Android 11：無線偵錯 + adb 本身的 API 30
        targetSdk = 37
        ndk { abiFilters += "arm64-v8a" }
        externalNativeBuild { cmake { arguments += "-DANDROID_STL=none" } }
    }
    buildTypes.release {
        isMinifyEnabled = true; isShrinkResources = true
        signingConfig = signingConfigs.getByName("debug")   // 暫時：還沒有 release 金鑰
    }
    // 安裝時把 lib*.so 解壓到 nativeLibraryDir：啟動器與內建 adb 要從那裏執行（APK 內仍是壓縮的）
    packaging.jniLibs.useLegacyPackaging = true
    buildFeatures { viewBinding = true; buildConfig = true }
    testOptions { unitTests.isReturnDefaultValues = true }
}
```

`proguard-rules.pro` 只保留 `Pty` 的 native 方法（JNI 以類別與方法名稱綁定）。

targetSdk 跟最新版的連帶影響：
- **W^X（targetSdk 29+）**：不能 `execve()` filesDir 裏的檔案 → adb 經 linker 載入（§5.5）。
- **通知權限（targetSdk 33+）**：使用者啟動配對助手時才 `POST_NOTIFICATIONS` 詢問。被拒絕時顯示提示，改用連線面板
  的手動欄位配對（§5.6）。
- **前景服務類型（targetSdk 34+）**：兩個服務都宣告 `specialUse`，附 `PROPERTY_SPECIAL_USE_FGS_SUBTYPE` 說明，
  權限 `FOREGROUND_SERVICE_SPECIAL_USE`。`specialUse` 沒有 Android 15 對 `dataSync` 的 6 小時上限。
- **Edge-to-Edge（targetSdk 35+）**：每個畫面在 `ThemedActivity` 呼叫 `enableEdgeToEdge`，自行處理 system bar、
  cutout 與輸入法的 insets。設定檔編輯器的返回鍵經 `OnBackPressedCallback`（有未儲存的修改時先問）。
- **PendingIntent mutability、`android:exported`（targetSdk 31+）**：全部明寫；只有 `RemoteInput` 用的
  PendingIntent 是 `FLAG_MUTABLE`。
- **16 KB 分頁**：`CMakeLists.txt` 以 `-Wl,-z,max-page-size=16384` 連結 `libpty.so`、`libadbexec.so`；
  安裝內建 adb 時檢查每個 `PT_LOAD` 的對齊不小於裝置的分頁大小（§5.7）。

---

## 3. 原始碼結構

```
mio-terminal/
├─ settings.gradle.kts / build.gradle.kts / gradle.properties
├─ gradle/libs.versions.toml, gradle/wrapper/*, gradlew, gradlew.bat
├─ scripts/
│  ├─ fetch-bundled-adb.ps1      Windows：抓 adb-for-arm64 的 Release、驗 SHA256SUMS 與 ELF header，放進 jniLibs / assets
│  └─ fetch-bundled-adb.sh       Linux / macOS 版本（需要 curl、jq、sha256sum、unzip、od）
├─ Cleanup.bat                   刪除建置輸出與快取；/all 連下載的 adb 一併刪除
├─ docs/DESIGN.md（本文件）、docs/images/
├─ README.md、README_zh_Hant.md、LICENSE（MIT）
└─ app/
   ├─ build.gradle.kts、proguard-rules.pro
   └─ src/
      ├─ main/
      │  ├─ AndroidManifest.xml
      │  ├─ assets/default-mkshrc       預設的 ~/.mkshrc（短提示字元）
      │  ├─ cpp/
      │  │  ├─ CMakeLists.txt          產生 libpty.so 與 libadbexec.so
      │  │  ├─ pty.c                   JNI PTY（§5.1）
      │  │  └─ adbexec.c               adb 啟動器（§5.5）：獨立執行檔，命名成 .so 才會被解壓到 nativeLibraryDir
      │  ├─ java/dev/shingwong08/mioterminal/
      │  │  ├─ App.kt                  行程層級的單例：設定、Session、adb 連線；提早準備 adb 與自動連線；記錄當機
      │  │  ├─ core/
      │  │  │  ├─ AppPaths.kt          filesDir / cacheDir 佈局（§4）
      │  │  │  ├─ ProcessEnv.kt        組 PATH、HOME、TMPDIR、TERM、ADB_SERVER_SOCKET、MIO_ADB 等環境變數
      │  │  │  ├─ Prefs.kt             SharedPreferences：上次成功的連線埠、是否配對過
      │  │  │  └─ Notifications.kt     通知頻道、開啟 App 與開發人員選項的 Intent
      │  │  ├─ pty/
      │  │  │  ├─ Pty.kt               external fun 宣告、啟動步驟名稱
      │  │  │  └─ PtyProcess.kt        fd 包成 stream、讀啟動回報、resize、SIGHUP / SIGKILL、waitFor
      │  │  ├─ terminal/               純 Kotlin，不依賴 android.view（可在 JVM 測試）
      │  │  │  ├─ TerminalEmulator.kt  VT/xterm 狀態機與指令實作
      │  │  │  ├─ ScreenBuffer.kt      畫面 + scrollback 的 ring buffer
      │  │  │  ├─ Row.kt               IntArray 碼位 + LongArray 樣式 + 組合字元
      │  │  │  ├─ Style.kt             樣式打包（§5.2）
      │  │  │  ├─ Utf8Decoder.kt       可跨 read() 邊界的 UTF-8 解碼
      │  │  │  ├─ CharWidth.kt         East Asian Width / 零寬字元表
      │  │  │  ├─ KeyEncoder.kt        按鍵 → 位元組（DECCKM、修飾鍵、F1–F12）
      │  │  │  └─ ColorScheme.kt       預設前景 / 背景 / 游標 / 選取 + 16 色，推導 256 色調色盤
      │  │  ├─ view/
      │  │  │  ├─ TerminalView.kt      自訂 View：繪製排程、手勢、選取、鍵盤與輸入法
      │  │  │  ├─ TerminalRenderer.kt  依樣式分段批次 drawRect / drawText
      │  │  │  ├─ TerminalInputConnection.kt  輸入法橋接（組字處理）
      │  │  │  └─ ExtraKeysView.kt     快捷鍵列（CTRL / ALT 黏滯鍵、長按連發）
      │  │  ├─ session/
      │  │  │  ├─ TerminalSession.kt   PtyProcess + TerminalEmulator + 讀 / 寫 / 等待執行緒
      │  │  │  └─ SessionManager.kt    分頁清單（StateFlow），建立三種 Session
      │  │  ├─ service/
      │  │  │  ├─ SessionService.kt    前景服務，讓 Session 不隨 Activity 結束
      │  │  │  └─ PairingService.kt    配對助手前景服務 + RemoteInput 通知
      │  │  ├─ adb/
      │  │  │  ├─ AdbBinary.kt         安裝內建 adb、建 bin/adb 連結、試跑並決定 linker / direct 模式
      │  │  │  ├─ AdbRunner.kt         非互動 adb 指令（ProcessBuilder + 逾時，經啟動器）
      │  │  │  ├─ AdbConnection.kt     連線狀態機：連線、配對、自動開啟無線偵錯、kill-server
      │  │  │  ├─ AdbOutput.kt         解析 adb 輸出；PairingInput 解析「配對碼 / 埠號 配對碼」
      │  │  │  └─ WirelessDiscovery.kt NsdManager 探索與解析（§5.6）
      │  │  ├─ binary/
      │  │  │  └─ ElfInspector.kt      ELF header 與 PT_LOAD 對齊檢查
      │  │  ├─ settings/
      │  │  │  ├─ TerminalConfig.kt    全部選項（解析後的形式）與預設值
      │  │  │  ├─ ConfigFile.kt        terminal.conf 的解析、範本、逐行修改、v1 → v2 升級
      │  │  │  ├─ ConfigStore.kt       設定檔的擁有者：AtomicFile 寫入、StateFlow、偵測外部修改
      │  │  │  ├─ Themes.kt            13 個內建配色、Material You 配色、單色覆寫
      │  │  │  ├─ Fonts.kt             系統等寬字型、匯入字型、等寬檢查
      │  │  │  └─ KeyLayout.kt         快捷鍵列格式（按鍵代號、引號巨集）
      │  │  └─ ui/
      │  │     ├─ ThemedActivity.kt    所有畫面的基底：介面配色、介面字型與文字大小、edge-to-edge
      │  │     ├─ MainActivity.kt      終端機畫面（§6.1）
      │  │     ├─ ConnectionSheet.kt   無線偵錯面板（BottomSheetDialog，§6.2）
      │  │     ├─ MenuPopup.kt         自繪的分組選單（PopupWindow）
      │  │     ├─ Diagnostics.kt       「診斷資訊」報告（§6.3）
      │  │     ├─ SettingsActivity.kt  設定（§6.4）
      │  │     ├─ SettingsUi.kt        SettingsBuilder、配色預覽、取色器
      │  │     ├─ ConfigEditorActivity.kt  terminal.conf 的純文字編輯器
      │  │     ├─ UiTheme.kt           由終端機配色推導 Material 色彩角色
      │  │     └─ UiFont.kt            把介面字型套到標籤、選單、對話框
      │  └─ res/  layout/ menu/ values/ values-night/ values-b+zh+Hant/ drawable/（向量圖示） mipmap-anydpi/
      ├─ test/  …  JVM 單元測試（§10）
      └─ (jniLibs/arm64-v8a/libadb.so、assets/licenses/adb/、assets/bundled-adb.json
          由 scripts/fetch-bundled-adb.* 產生，不進 git)
```

`res/menu/main.xml` 與 `new_tab.xml` 只提供選單項目的 id；選單本身由 `MenuPopup` 在程式裏建立。

## 4. 執行期檔案佈局

```
filesDir/            （取 canonical 路徑，$HOME 與 shell 的 $PWD 才一致，提示字元可以顯示 ~）
├─ adb/
│  ├─ adb            目前使用的 adb（從 APK 內建版本複製，0500，經 linker 載入）
│  └─ adb.new        安裝中的暫存檔（驗證後改名成 adb，失敗即刪除）
├─ bin/              終端機 PATH 的第一個目錄
│  └─ adb → <nativeLibraryDir>/libadbexec.so（符號連結，每次啟動重建）
├─ home/             $HOME，也是每個 Session 的工作目錄
│  ├─ .android/adbkey(.pub)                adb 自己產生的金鑰（配對的身分）
│  ├─ .mkshrc                               $ENV；預設內容來自 assets/default-mkshrc
│  └─ .config/mio-terminal/terminal.conf   所有使用者設定（§5.8）
├─ adb.sock          adb server 的 unix socket（在 App 私有目錄，只有本 App 的 uid 能連）
├─ fonts/            匯入的 .ttf / .otf
└─ last-crash.txt    最後一次未處理的例外（「診斷資訊」會附上）
shared_prefs/settings.xml   Prefs：last_connect_port、paired（不是使用者設定）
cacheDir/
└─ tmp/              $TMPDIR：adb.<uid>.log（server 的輸出）、adbexec.lock（啟動 server 的鎖）
nativeLibraryDir/    libpty.so、libadbexec.so、libadb.so（安裝時從 APK 解壓）
```

- `.mkshrc` 只在不存在、或內容仍是 0.1.0 舊版預設時寫入；使用者改過的檔案永遠不覆寫。
- `AppPaths` 另外定義了 `adb/adb.bak` 與 `adb/adb.json`，是給原本的回滾與版本紀錄預留的，目前沒有程式寫入（§13）。

---

## 5. 模組設計

### 5.1 JNI PTY（`app/src/main/cpp/pty.c`）

```kotlin
object Pty {
    external fun createSession(command: String, argv: Array<String>, cwd: String,
                               env: Array<String>, rows: Int, cols: Int): IntArray  // [masterFd, pid, startupFd]
    external fun setWindowSize(fd: Int, rows: Int, cols: Int, widthPx: Int, heightPx: Int)
    external fun waitFor(pid: Int): Int              // 正常結束回傳 exit code，被訊號殺掉回傳 -signal
    external fun signalGroup(pid: Int, signal: Int)  // kill(-pid, sig)，失敗時改送給 pid 本身
}
```

`createSession` 流程：
1. **fork 之前**把 Java 字串全部轉成 C 的 `argv` / `envp`。
2. `posix_openpt(O_RDWR | O_NOCTTY | O_CLOEXEC)` → `grantpt` → `unlockpt` → `ptsname_r`。
3. master 端 termios：開 `IUTF8`、關 `IXON` / `IXOFF`（避免 Ctrl+S 凍結畫面）；`TIOCSWINSZ` 設定初始大小。
4. 建立啟動回報 pipe（`pipe2(O_CLOEXEC)`），然後 `fork()`。
5. 子行程**只用原始系統呼叫**（`syscall(__NR_...)`），不經過 libc 包裝，每完成一步就在 pipe 寫一個位元組：

   | 步驟 | 內容 |
   |---|---|
   | 1 | pipe 移到 fd 3（`dup3(..., O_CLOEXEC)`） |
   | 2 | `rt_sigprocmask` 清空遮罩、`rt_sigaction` 把所有訊號恢復預設（直接用 kernel 的 `struct sigaction`，繞過 ART 的 libsigchain） |
   | 3 | `setsid` |
   | 4 | 開 slave |
   | 5 | `ioctl(TIOCSCTTY)` |
   | 6 | `dup3` 到 0/1/2 |
   | 7 | 關閉 fd 4 以上：kernel 5.9+ 用 `close_range`；舊 kernel 用 `getdents64` 讀 `/proc/self/fd` 逐一 `close`；連 `/proc` 都讀不到時才依 `RLIMIT_NOFILE` 逐號關（最多 65536） |
   | 8 | `chdir(cwd)`，失敗就 `chdir("/")` |
   | 9 | `execve` |

   `execve` 失敗時寫入 `255` + errno 到 pipe，並把 `execve failed, errno N` 印到終端機，然後 `exit_group(127)`。
   `execve` 成功時 pipe 因 `O_CLOEXEC` 自動關閉，父行程讀到 EOF 就知道程式已啟動。
6. 父行程回傳 `[masterFd, pid, startupFd]`；錯誤時丟 `IOException`。

> 實機教訓（POCO X3 GT，kernel 4.14）：子行程是多執行緒 ART 行程只剩一條執行緒的複製品。
> 舊 kernel 沒有 `close_range`，改用 libc 的 `close()` 逐一關檔時，bionic 的 fdsan 發現在關閉
> Java 擁有的 fd，觸發錯誤處理而卡死，shell 永遠沒有執行。所以 fork 之後一律用原始系統呼叫。
> 啟動超過 5 秒沒有完成時，終端機會印出 `[啟動已卡住 5 秒，停在第 N／9 步（…）]`，「診斷資訊」也會列出。

Kotlin 端 `PtyProcess` 用 `ParcelFileDescriptor.adoptFd` 把 master 與 startup fd 包成 `FileInputStream` /
`FileOutputStream`（公開 API，不用反射）。`TerminalSession` 為每個 Session 開這些平台執行緒：

- **pty-startup**：讀啟動 pipe，記錄目前步驟；失敗時把 `[啟動失敗，停在第 N 步（…），errno E]` 寫進畫面。
- **pty-watchdog**：5 秒後還沒成功就寫入「啟動已卡住」提示。
- **pty-reader**：`read(ByteArray(16384))` → 持 emulator 的鎖餵給模擬器 → 要求重繪。模擬器處理不及時，讀取
  執行緒自然停在處理上，PTY 核心緩衝區滿了寫入端（例如 `logcat`）就會被擋住，形成背壓，不會無限堆積記憶體。
  最後 600 個原始位元組另外保留，給「診斷資訊」用。
- **pty-writer**：單執行緒 `ExecutorService`，大量貼上不會卡 UI；程式結束後的輸入直接丟棄。
- **pty-waiter**：`waitFor` 回來後最多等讀取執行緒 1 秒把最後的輸出讀完（背景程式仍開著終端機也不會卡住），
  然後寫入 `[程序已結束，代碼 N]` 或 `[程序被訊號 N 結束]`，再加 `[按任意鍵重新開始；長按分頁可關閉]`。
- 關閉分頁時先對 process group 送 `SIGHUP`，3 秒後仍未結束就送 `SIGKILL`。

### 5.2 終端模擬器（`terminal/`，純 Kotlin）

**資料模型**
- `Row`：`IntArray` 碼位 + `LongArray` 樣式（長度 = 欄數）+ `wrapped` 旗標 + 稀疏的組合字元表（只有出現組合字元
  的列才配置）。碼位 0 是空格，寬字元的右半格放 `WIDE_TAIL`（-1）。整個畫面不為每個字元配置物件。
- `ScreenBuffer`：容量 `rows + scrollback` 的 `Row` ring buffer，列在第一次用到時才建立。整頁上捲只移動起點
  （O(1)），被擠出的最舊列清空後重用；有捲動區域（DECSTBM）時只在區域內搬移列參照。
- 主畫面 + 替代畫面（alternate screen，沒有 scrollback，給 `top` / `less` / `vim`）。
- **調整大小不做 reflow**：每列在右邊裁切或補空白。變矮時游標以上的列移進 scrollback，游標所在列保持可見；
  變高時把 scrollback 的列拉回畫面。捲動區域與 tab stop 重設。`wrapped` 旗標只在複製時用來把折行接回同一行。
- 記憶體：每格 12 bytes。手機寬度（約 60 欄）每 1,000 行約 0.7 MB；預設 5,000 行。

**樣式打包（一個 Long）**

| bits | 內容 |
|---|---|
| 0–24 | 前景：bit 24 = TrueColor，其下 24 bits 為 RGB；否則 0–255 為調色盤索引，256 = 預設前景，257 = 預設背景 |
| 25–49 | 背景，同上編碼 |
| 50–58 | 由 bit 50 起依序：粗體、淡色、斜體、底線、閃爍、反白、隱藏、刪除線、雙底線 |

**解析器**：DEC 風格的狀態機（GROUND / ESCAPE / ESCAPE_INTERMEDIATE / CSI / CSI_IGNORE / OSC_STRING /
IGNORE_STRING），CSI 最多 32 個參數，支援 `:` 子參數（`38:2::R:G:B`）。UTF-8 模式下 8-bit C1 控制碼忽略；
DCS、SOS、PM、APC 字串略過直到 ST。

| 類別 | 支援 |
|---|---|
| C0 | BEL、BS、HT、LF/VT/FF、CR、SO/SI、CAN/SUB |
| ESC | `7 8`（存 / 取游標）、`D E H M`、`c`（RIS）、`= >`、`Z`（回 DA1）、`( )` 字集（`0` = DEC 畫線字元）、`# 8`（DECALN） |
| CSI 游標 / 編輯 | `@ A B C D E F G H I J K L M P S T X Z \` a b d e f g`、`r`（DECSTBM）、`s u`、`18 t`（回報文字區大小）；`J 3` 清除 scrollback |
| CSI 模式 | `h l`：IRM（4）、LNM（20）；DEC 私有 1 DECCKM、5 DECSCNM、6 DECOM、7 DECAWM、12、25 DECTCEM、47 / 1047 / 1048 / 1049、2004 bracketed paste；1000 / 1002 / 1003 / 1006 滑鼠模式只記錄狀態（見 §5.3） |
| SGR | 0–9、`4:0` / `4:2` 子參數、21–29、30–37 / 90–97、40–47 / 100–107、38 / 48 的 `;5;n`、`;2;r;g;b` 與冒號寫法（含色彩空間 id）、39 / 49；58（底線顏色）解析後忽略 |
| 回報 | DA1（`ESC[?62;22c`）、DA2（`ESC[>1;10;0c`）、DSR `5n` / `6n`、`?6n`、DECRQM（ANSI 與 DEC 私有模式） |
| 其他 | DECSCUSR 游標樣式、DECSTR（`CSI ! p`）、REP（`b`）、OSC 0 / 2 標題 |

- 延遲換行（最後一欄的 pending wrap）照 xterm 行為處理，`vim`、`top` 才會對齊。
- **寬字元**：`CharWidth` 依 Unicode 16 `EastAsianWidth.txt` 的 W / F 與 emoji 範圍，CJK 佔兩格；零寬字元
  （組合字元、格式字元、韓文字母的中聲 / 終聲）附加到前一格。U+0300 以下走快速路徑。
- 回應（DSR、DA、DECRQM）經 `Client.writeToProgram` 寫回 PTY。
- OSC 10 / 11 / 12 的顏色查詢會被解析，但 `TerminalSession` 沒有實作 `Client.colorFor`，所以目前不回覆。

### 5.3 `TerminalView`

**繪製**
- 讀取執行緒處理完一批位元組後呼叫 `requestFrame()`：用 `AtomicBoolean` 保證同時最多只有一個
  `postInvalidateOnAnimation()` 等著，`logcat` 每秒上萬行也只是每幀畫一次。
- `onDraw` 持鎖讀取可見列，交給 `TerminalRenderer`：同樣式的連續格子合併成一段，每段一個 `drawRect` 背景；段內
  可列印的 ASCII 合成一次 `drawText(char[], …)`，其他字元（CJK、符號，由 fallback 字型畫，advance 不等於格寬）
  逐格定位。畫的時候不配置物件。
- 格寬 = `measureText("M")`（壞掉的字型量到 0 時改用字級 × 0.6），行高 = 字型高度 × `line_spacing` 取整。
- 游標：方塊 / 豎線 / 底線，沒有焦點時畫空心；程式用 DECSCUSR 指定的形狀優先於設定。閃爍間隔 530 ms，只在有焦點
  時閃，**最後一次輸入 15 秒後停止閃爍**，閒置時不會每秒喚醒 UI。視覺提示音是 120 ms 的整頁閃爍。
- 字型：預設 `Typeface.MONOSPACE`（不額外打包字型）；匯入的 `.ttf` / `.otf` 用 `Typeface.createFromFile`，
  缺字（例如中文）仍走系統 fallback。`bold_is_bright` 開啟時，粗體的 0–7 色改用 8–15 亮色。

**輸入**
- 只有一種輸入法模式：`TYPE_CLASS_TEXT | TYPE_TEXT_FLAG_NO_SUGGESTIONS`，加 `IME_FLAG_NO_EXTRACT_UI` /
  `IME_FLAG_NO_FULLSCREEN`。拼音、倉頡、注音都需要文字欄位，`TYPE_NULL` 的「原始按鍵」模式沒有做。
- `TerminalInputConnection`：編輯緩衝區只放目前的組字內容，送出後立即清空，輸入法不會改到舊文字。
  - 純 ASCII 的組字（Samsung Keyboard / Gboard 的英文預測、拼音字母）立即送給程式；輸入法改動組字（自動修正、
    選了漢字）時，送出差異：先退格，再送新文字。
  - 非 ASCII 的組字（倉頡、注音的字根）留在本地，選好字才送出。
  - 緩衝區是空的時候收到 `deleteSurroundingText`，就送出同樣次數的 Backspace（最多 256）。
- 實體鍵盤（`KeyEncoder`）：方向鍵依 DECCKM 送 `ESC [ A` 或 `ESC O A`，修飾鍵用 xterm 格式（`ESC [1;5A`），
  Home / End / PgUp / PgDn / Ins / Del / F1–F12，`Ctrl+字母` 與常見符號 → 控制碼，`Alt` → 前綴 ESC，
  `Shift+Tab` → `ESC [ Z`，Enter → `\r`，Backspace → `0x7F`（Ctrl+Backspace → `0x08`）。
- 貼上（選單或 `PASTE` 鍵）：換行一律轉成 `\r`；程式開了 bracketed paste 就包上 `ESC[200~ … ESC[201~`。
  沒有多行貼上確認。
- 任何輸入都會結束選取並跳回最新畫面。程式已結束的分頁收到按鍵時，改為在同一個分頁重新開始（§5.4）。

**手勢**
- 單指拖曳 / fling：捲動 scrollback（`OverScroller`）。在替代畫面時沒有 scrollback，拖曳改送方向鍵
  （`less`、`vim` 可以直接用手指捲）。即使程式開了滑鼠追蹤，目前也不送滑鼠事件。
- 雙指縮放：字級每變化 8% 就重建字型並立即重算行列數（每一步都會 `TIOCSWINSZ`）；手勢結束時把 `font_size`
  寫回設定檔。
- 長按：選取手指下的詞（連續的非空白字元，寬字元算在一起）並震動；繼續拖曳延伸選取。放開後出現浮動
  `ActionMode`：複製 / 貼上 / 全選（全選包含 scrollback）。`copy_on_select` 開啟時放開就複製。沒有拖曳把手，也
  沒有分享。
- 輕觸：有選取時取消選取，否則顯示鍵盤。再點目前的分頁也會顯示鍵盤。
- 輸入法高度：`MainActivity` 把 system bars 與 `WindowInsetsCompat.Type.ime()` 中較大的底部 inset 設成根畫面
  的 padding，`TerminalView` 在 `onSizeChanged` 時把新的行列數交給 Session。

**快捷鍵列 `ExtraKeysView`**
- 一個 View 自己畫所有按鍵（沒有子 View），排版與繪製幾乎不花時間。預設關閉（`show_extra_keys no`）。
- 預設兩列：`ESC / - HOME UP END PGUP` 與 `TAB CTRL ALT LEFT DOWN RIGHT PGDN`。
- `CTRL`、`ALT` 是黏滯鍵：按一下作用於下一個按鍵，再按一下鎖定，第三下放開；也套用在軟鍵盤輸入的單個字元上。
- 方向、翻頁、Del、Backspace 長按連發（400 ms 後每 50 ms 一次）。觸覺回饋可開關。
- 版面格式見 §5.8 的 `extra_keys`。顏色跟隨終端機配色或 Material You（`ui_colors`）。

### 5.4 Session 與前景服務

- `SessionManager` 放在 `App`（行程層級），Activity 直接取用，不 bind 服務；旋轉螢幕或回到背景都不影響執行中的
  shell。`MainActivity` 宣告了 `configChanges`，旋轉時不會重建。
- `SessionService`：建立 Session 時以 `startForegroundService` 啟動（Android 12+ 從背景啟動會被拒絕，下次在前景
  建立 Session 時再試），最後一個 Session 關閉時停止。常駐通知（低重要性、靜音）顯示「N 個工作階段 · adb 已連線」
  或「未連線」，點擊開啟 App，附「全部結束」動作。`START_NOT_STICKY`：Session 本來就不會在行程死後存活。
- Session 類型（「＋」選單）：

| 類型 | 執行內容 |
|---|---|
| 本機 shell | `/system/bin/sh`（App 的 uid；stdin 是終端機所以是互動式，會讀 `$ENV`；可直接打 `adb`） |
| adb shell | `libadbexec.so -s <serial> shell`（adb 會向遠端要 PTY，視窗大小變更經 shell protocol 同步） |
| adb logcat | `libadbexec.so -s <serial> logcat -v color` |

  原本計劃的「自訂指令 / 巨集」分頁沒有做；巨集改成快捷鍵列上的引號按鍵（§5.8）。
- 每個 Session 的環境變數（`ProcessEnv`）：保留 App 本身的環境（`ANDROID_DATA`、`ANDROID_ROOT` 等），再設定
  `PATH=<filesDir>/bin:<系統 PATH>`、`HOME`、`TMPDIR`、`TERM=xterm-256color`、`COLORTERM=truecolor`、
  `LANG=en_US.UTF-8`、`SHELL=/system/bin/sh`、`ENV=$HOME/.mkshrc`、`ADB_SERVER_SOCKET`、`MIO_ADB=<adb 路徑>`、
  `MIO_ADB_MODE=linker|direct`。工作目錄是 `$HOME`。
- 分頁標題：OSC 0 / 2 設定的標題優先，否則用類型名稱。程序結束後分頁保留輸出；按任意鍵在同一個分頁重新開始
  同類型的 Session（adb 類型會先連線），長按分頁或選單「關閉分頁」才關閉。最後一個分頁關閉時，已連線就開
  adb shell，否則開本機 shell。
- 啟動流程：已有 Session（例如畫面被重建）就直接顯示。`auto_connect` 關閉時開本機 shell。開啟時 `App.onCreate`
  一開始就啟動連線，畫面最多等 2.5 秒；連上就直接開 adb shell，否則先給本機 shell，連上後再切到 adb shell。
- 「全部關閉並離開」：結束所有 Session、停止配對助手、`adb kill-server`（最多等 1.5 秒）、`finishAndRemoveTask`，
  然後結束行程，離開後沒有任何東西在背景執行。`confirm_exit` 開啟且有程式在跑時先確認。

### 5.5 adb 的執行方式與安全

**為什麼經過 linker**：targetSdk 29+ 的 App 不能 `execve()` 自己資料夾裏的檔案（SELinux 拒絕 `execute_no_trans`），
但仍可以把那些檔案以可執行的方式載入記憶體。所以不直接執行 adb，而是執行系統的動態連結器：
`execve("/system/bin/linker64", ["linker64", "<filesDir>/adb/adb", 參數…])`。linker 載入 adb 後把參數左移，adb
看到的 argv 跟直接執行時一樣。APK 內的檔案（`nativeLibraryDir`）不受這個限制，可以直接執行。

**linker 方式的副作用與處理**
- `/proc/self/exe` 會指向 linker64。adb 自動啟動 server 時用這個路徑重新執行自己（§1），所以一定失敗
  → server 改由啟動器以 `adb server nodaemon` 啟動，不靠 adb 自己。
- `adb version` 的 `Installed as` 會顯示 linker64，只影響顯示。
- adb 必須是 PIE（`ET_DYN`），安裝前檢查（§5.7）。

**啟動器 `libadbexec.so`**（`cpp/adbexec.c`，APK 內的獨立執行檔）
1. 從 `MIO_ADB` 取得實際的 adb 路徑（沒有就報錯結束），從 `MIO_ADB_MODE` 決定 `linker`（預設）或 `direct`。
2. 判斷指令是否需要 server：`version`、`help`、`keygen`、`kill-server`、`server`、`nodaemon`、`fork-server`、
   `--version` / `--help` / `-h`、沒有指令，以及明確指定 server 位址（`-P`、`-H`、`-L`）的都不需要；`-s`、`-t`、
   `--one-device` 會跳過它們的值。
3. 需要 server 而連不上（`ADB_SERVER_SOCKET` 的 `localfilesystem:` 或 `tcp:`，否則 `ANDROID_ADB_SERVER_PORT`
   或 5037）時：先以 `flock` 鎖 `$TMPDIR/adbexec.lock`，避免兩個 server 搶同一個 socket 檔（libcutils 在 `bind()`
   前會 unlink 路徑）；拿到鎖後再確認一次，仍沒有才 `fork` → `setsid` → stdin 接 `/dev/null`、stdout / stderr
   寫到 `$TMPDIR/adb.<uid>.log`（0600）→ `execve(linker64, [linker64, adb, server, nodaemon])`，每 50 ms 試連一次，
   最多等 5 秒。server 提早結束或逾時就不再等，印出 log 的位置，然後照樣執行原本的指令。
4. `execve(linker64, [linker64, adb, 原本的參數…])`（direct 模式則直接執行 adb），stdin / stdout / stderr（例如
   PTY）原封不動交給 adb。

**linker 不能用時**：`AdbBinary.prepare()` 每個行程只跑一次，先以 `linker64 filesDir/adb/adb version` 試跑
（10 秒逾時，必須 exit 0 且輸出含 `Android Debug Bridge`）。失敗時改試直接執行 APK 內的 `libadb.so`；成功就以
`direct` 模式執行，並保留 linker 的錯誤訊息。選單「adb 狀態」顯示模式、版本、路徑、連線與 linker 錯誤。direct
模式下 adb 自己的自動啟動也正常，但啟動器一樣會先幫它啟動 server。

- App 的 `AdbRunner`、`AdbConnection` 與終端機都經過同一個啟動器呼叫 adb，只有一條執行路徑。
- 終端機 `PATH` 的第一個目錄是 `filesDir/bin/`，裏面的 `adb` 是指向 `nativeLibraryDir/libadbexec.so` 的符號連結。
  App 更新後 `nativeLibraryDir` 的路徑會變，所以每次啟動都重建。打 `adb devices` 就跟在電腦上一樣。
- 這不是 Google 文件建議的做法，所以保留 direct 模式作為保險，並在「adb 狀態」與「診斷資訊」顯示目前用哪一種。

**私有 server socket**：`ADB_SERVER_SOCKET=localfilesystem:<filesDir>/adb.sock`。adb server 預設聽
`tcp:localhost:5037`，任何有網路權限的 App 都能連上去，一旦我們已連到本機 adbd，等於把 `shell` 權限讓給所有
App。改用 App 私有目錄裏的 unix socket，只有本 App 的 uid 能連。原本計劃的「TCP 連接埠」相容模式沒有做：
啟動器看得懂 `tcp:`，但 App 一律設定 `localfilesystem:`。

**`AdbRunner`**：非互動指令用 `ProcessBuilder` 執行啟動器，注入同一組環境變數，stdout 與 stderr 合併，另開執行緒
讀取（輸出超過 pipe 緩衝區也不會卡住）；逾時（預設 15 秒）就 `destroyForcibly()`，exit code 記為 -1。

**server 的生命週期**：第一次需要 server 的 adb 指令由啟動器啟動，之後一直在跑；前景服務讓 App 行程（與它啟動的
server）在背景不被回收。連線狀態不用長連線監看：每次連線前、以及回到 App（`onResume`）時跑一次 `adb devices`
確認。原本計劃的 `AdbServer`、`DeviceTracker`（`adb track-devices -l`）沒有做。「全部關閉並離開」時
`adb kill-server`。

### 5.6 無線偵錯（`NsdManager` + 通知配對）

**探索（`WirelessDiscovery`）**
- `_adb-tls-connect._tcp` 與 `_adb-tls-pairing._tcp` 各有一個 `Watch`，以 `StateFlow<Endpoint?>` 輸出結果；
  以引用計數共用（連線、配對助手、連線面板可以同時需要），最後一個使用者停止時才 `stopServiceDiscovery`。
- 同一個 Wi-Fi 上其他手機也會廣播同樣的服務，所以只接受解析出的位址屬於本機網路介面
  （`NetworkInterface.getNetworkInterfaces()`，IPv6 去掉 zone）的結果；API 34+ 用 `getHostAddresses()` 檢查全部
  位址。然後一律連 `127.0.0.1:<port>`。
- `resolveService` 舊版同時只能解析一個（否則 `FAILURE_ALREADY_ACTIVE`），所以一律用佇列依序解析。
  `registerServiceInfoCallback` 沒有用。
- 連線面板可以手動輸入配對埠與配對碼（多播被擋時）。手動輸入 `host:port` 連線、連別台裝置沒有做；不過終端機裏的
  `adb` 是完整的 client，可以自行 `adb pair` / `adb connect` 其他裝置，只是燈號與面板只處理 `127.0.0.1`。

**通知配對（不離開系統配對畫面）**
1. 使用者在連線面板按「用通知配對」，或連線發現未配對且 `auto_pair` 開啟 →（API 33+ 沒有通知權限時先詢問）→ 啟動
   `PairingService`（前景服務；App 在背景時一般行程會被凍結，收不到 NSD 回呼），同時開啟開發人員選項
   （`ACTION_APPLICATION_DEVELOPMENT_SETTINGS`，帶 `:settings:fragment_args_key=toggle_adb_wireless`，系統支援的話會
   標示無線偵錯項目）。
2. 通知頻道是高重要性，通知以 heads-up 浮在系統配對對話框上方，不用拉下通知欄。動作：「輸入配對碼」
   （`RemoteInput`）、「開發人員選項」、「停止」；找到配對埠後只留「輸入配對碼」與「停止」。
3. 使用者在系統點「使用配對碼配對裝置」，對話框開著時 adbd 會廣播 `_adb-tls-pairing._tcp`。App 解析到本機的配對埠
   後更新通知：「找到配對服務（埠 N），請輸入 6 位數配對碼」。找不到時同一個欄位也接受「埠號 配對碼」或
   「127.0.0.1:埠號 配對碼」（`PairingInput`）。
4. 服務執行 `adb pair 127.0.0.1:<pairPort> <code>`（20 秒逾時），失敗時通知顯示 adb 最後一行輸出，可以再輸入。
5. 成功後停止配對探索，`AdbConnection.connect()`（會等 `_adb-tls-connect._tcp`）→ 通知「已配對並連線」（可滑走），
   服務結束。`MainActivity` 看到狀態變成已連線時自動開 adb shell 分頁（App 在背景時，回到前景才開）。
- 服務 10 分鐘後自動結束，忘了的通知不會一直留著。
- 通知權限被拒、或某些 ROM 會關掉配對對話框時：連線面板的配對埠 / 配對碼欄位 + 提示使用分割畫面（系統設定與本 App
  並排，對話框不會關閉）。面板開著時偵測到的配對埠會自動填入。
- `PendingIntent` 一律指定本 App 元件、不 export；`RemoteInput` 用的 PendingIntent 帶 `FLAG_MUTABLE`，其餘
  `FLAG_IMMUTABLE`。

**連線狀態機（`AdbConnection`）**

```
Idle ─connect()→ Working(STARTING) ─→ [ENABLING_WIRELESS] ─→ [CONNECTING 上次的埠] ─→ SEARCHING ─→ CONNECTING
                                                                          ├→ Connected(serial)
                                                                          └→ Offline(NO_ADB / NO_WIFI / WIRELESS_OFF / NOT_PAIRED / FAILED)
pair() ─→ Working(PAIRING) ─→ Idle | Offline(NOT_PAIRED)
```

- 一次只跑一個連線嘗試（`Mutex`），第二個呼叫者等著拿同一個結果。
- `STARTING`：等 adb 準備好；`adb devices` 已有 `127.0.0.1:*` 且狀態為 `device` 就直接 `Connected`（server 比
  Activity 活得久）。
- `ENABLING_WIRELESS`：在 Wi-Fi 上、已有 `WRITE_SECURE_SETTINGS` 且無線偵錯關著時，寫
  `Settings.Global.adb_wifi_enabled = 1`。
- 先試 `Prefs` 記住的上次成功埠（埠只在無線偵錯重開時改變）；不行再 `SEARCHING` 最多 6 秒等 NSD 給連線埠。
- `CONNECTING`：`adb connect 127.0.0.1:<port>`（6 秒），解析輸出：connected → `adb -s <serial> wait-for-device`
  （5 秒）成功才算 `Connected` 並記住埠，否則 `disconnect` 並視為 `NOT_PAIRED`；`refused` → `WIRELESS_OFF`；其他失敗
  → `NOT_PAIRED`。找不到連線埠時，上次的埠回應「未配對」就回報 `NOT_PAIRED`；否則不在 Wi-Fi 上是 `NO_WIFI`，
  在 Wi-Fi 上是 `WIRELESS_OFF`。
- 燈號（`MainActivity`）：綠色已連線、琥珀色連線中（透明度呼吸動畫，只在這時候動）、紅色未連線；長按 / 無障礙
  說明顯示原因。點紅燈 = 連線並開 adb shell；點綠燈或琥珀燈 = 開連線面板。
- 啟動時自動連線失敗只讓燈號變紅，不跳對話框；使用者自己觸發（燈號、新分頁、重新開始）的失敗才開連線面板
  （`NO_ADB` 則顯示 Snackbar）。`auto_pair` 開啟時，`NOT_PAIRED` / `WIRELESS_OFF` 會直接啟動配對助手。
- **自動開啟無線偵錯**：連線後可以透過自己的 adb 連線執行
  `adb -s <serial> shell pm grant dev.shingwong08.mioterminal android.permission.WRITE_SECURE_SETTINGS`
  （連線面板的按鈕，或「設定 → 連線 → 自動開啟無線偵錯」）。之後重開機或換 Wi-Fi，連線時 App 會自己打開無線偵錯。
  可以隨時用 `pm revoke` 收回。
- 原本計劃的「解除子行程限制」（phantom process killer）工具沒有做（§13）。

### 5.7 adb 執行檔（只有 APK 內建版本）

**建置時（`scripts/fetch-bundled-adb.ps1` / `.sh`）**
1. 呼叫 GitHub API 取得 adb-for-arm64 的 Release（預設 latest；`-Tag` / 第一個參數指定 tag；`.sh` 另可用
   `REPO`、`GH_TOKEN`）。
2. 在新建的空暫存目錄下載 `adb`、`adb-arm64-v8a.zip`、`SHA256SUMS`，兩個檔案的 SHA-256 都必須符合。
3. ELF header 檢查：`7F 45 4C 46`、64-bit、little-endian、`ET_DYN`（PIE）、`EM_AARCH64`。（PT_LOAD 對齊在
   App 安裝時才檢查。）
4. 輸出（都在 `.gitignore`，`Cleanup.bat /all` 會刪除）：
   - `app/src/main/jniLibs/arm64-v8a/libadb.so`
   - `app/src/main/assets/licenses/adb/`（zip 裏的 `licenses/` 與 `BUILD-INFO.txt`）
   - `app/src/main/assets/bundled-adb.json`（repo、tag、title、sha256；App 目前沒有讀它）
   沒有執行這個腳本時 APK 照樣建得出來，只是沒有 adb（連線狀態 `NO_ADB`）。

**執行時（`AdbBinary.prepare()`）**
1. 建立資料夾、重建 `bin/adb` 連結、寫入預設 `.mkshrc`。
2. `filesDir/adb/adb` 不存在而 APK 有 `libadb.so` 時安裝：複製到 `adb/adb.new` → `ElfInspector.check`（讀前
   64 KiB）：ELF magic、`EI_CLASS = 2`、`EI_DATA = 1`、`e_type = ET_DYN`（`ET_EXEC` 另報「不是 PIE」）、
   `e_machine = 0xB7`、program header 在範圍內、每個 `PT_LOAD` 的對齊不小於 `_SC_PAGESIZE`（16 KB 分頁的裝置才不會
   載入失敗）→ `Os.chmod(0500)` → `Os.rename(adb.new → adb)`（同一檔案系統，原子操作，寫了一半的檔案不會頂替）。
   任何一項不符就刪掉暫存檔並記錄原因。
3. 試跑並決定模式（§5.5）。

**沒有做的部分**：線上更新（GitHub Releases API、ETag、下載進度）、SAF 匯入 `adb` 或 zip、回到上一版、
還原內建版本，以及對應的 `ReleaseClient`、`Sha256Sums`、`BinaryInstaller`、`BinaryActivity`。目前換 adb 的唯一
方式是重新打包 APK。注意：`prepare()` 只在 `adb/adb` 不存在時複製，所以 App 更新帶來較新的內建 adb 時，
已安裝的 filesDir 副本**不會**跟著更新（§9）。

### 5.8 設定與自訂

**設定檔是唯一的來源**：`~/.config/mio-terminal/terminal.conf`（即 `filesDir/home/.config/mio-terminal/terminal.conf`），
kitty.conf 風格：一行一個 `key value`，`#` 開始註解，同一個 key 出現兩次取最後一個（`extra_keys` 例外：每行一列）。

- `ConfigFile`：
  - `parse`：未知選項與不合法的值逐行產生警告（例如 `line 4: invalid value for font_size: abc`），該項維持預設。
    布林值接受 `yes/true/on/1` 與 `no/false/off/0`，顏色接受 `#rgb`、`#rrggbb`（可省略 `#`）。
  - `template` / `render`：第一次啟動寫入完整的範本，每個選項都附註解；未設定的單色覆寫以註解範例出現。
  - `setValue` / `setLines`：設定頁只改動對應的那一行（沒有啟用的行時，把註解範例那行變成啟用的行，否則加在最後），
    使用者手寫的註解與順序都保留。
  - `migrate`：沒有 `# mio-terminal-config 2` 標記的檔案視為第 1 版，保留使用者的值、套用第 2 版的新預設
    （豎線游標、12 px 留白、不顯示快捷鍵列、靜音、不震動、不確認離開、不自動連線 / 配對）、移除
    `background_opacity`（透出桌布在 Android 上會閃爍），並重寫成新的版面。重跑不會再改動。
- `ConfigStore`：開檔時沒有就寫範本、有就升級一次；以 `AtomicFile` 寫入（讀者只會看到舊的或新的全文）；解析結果用
  `StateFlow` 推送，終端機即時套用（字型、配色、游標、快捷鍵列、留白），不需要重開分頁。`MainActivity.onStart`
  呼叫 `reloadIfChanged()`：只比對 `lastModified()`，在 shell 裏改的設定回到終端機就生效。
- `ConfigEditorActivity`：等寬字型的純文字編輯器，「儲存」後套用並列出警告；有未儲存修改時離開先確認。
- `Prefs`（SharedPreferences）只放 App 自己記住的值：上次成功的連線埠、是否配對過。

| 選項 | 預設 | 值 |
|---|---|---|
| `theme` | `default` | 13 個內建配色之一（見下） |
| `foreground`、`background`、`cursor`、`selection_background` | 跟隨主題 | `#rrggbb` |
| `color0` … `color15` | 跟隨主題 | `#rrggbb` |
| `bold_is_bright` | `no` | 布林 |
| `ui_colors` | `terminal` | `terminal`（跟隨終端機配色）、`material`（Material You） |
| `font_family` | `monospace` | `monospace`、匯入的字型檔名；舊版的 `serif-monospace` 手寫仍有效 |
| `font_size` | `13` | 6–40 sp（設定頁滑桿 6–32） |
| `line_spacing` | `1` | 0.7–2（滑桿 0.8–1.6） |
| `ui_font_family` | `default` | `default`（系統字型）、`terminal`（同 `font_family`）、匯入的字型檔名 |
| `ui_font_scale` | `1` | 0.8–1.4，相對於 Android 的字型大小 |
| `cursor_shape` | `beam` | `block`、`beam`、`underline` |
| `cursor_blink` | `no` | 布林；閒置 15 秒後停止 |
| `tab_bar_edge` | `top` | `top`、`bottom`（放在終端機與快捷鍵列之間） |
| `window_padding_width` | `12` | 0–64 px，四邊相同（滑桿 0–48） |
| `show_extra_keys` | `no` | 布林 |
| `extra_keys` | 兩列預設 | 每行一列，最多 3 列，每列最多 12 鍵 |
| `scrollback_lines` | `5000` | 100–100,000（滑桿 1,000–50,000），只套用到新分頁 |
| `copy_on_select` | `no` | 布林 |
| `bell` | `none` | `none`、`vibrate`（`EFFECT_TICK`）、`visual`；300 ms 內連續的 BEL 只算一次 |
| `haptic_feedback` | `no` | 布林（快捷鍵列） |
| `keep_screen_on` | `no` | 布林（`FLAG_KEEP_SCREEN_ON`） |
| `confirm_exit` | `no` | 布林 |
| `auto_connect` | `no` | 布林 |
| `auto_pair` | `no` | 布林 |

**配色（`Themes`）**：`default`、`material`、`amoled`、`catppuccin-mocha`、`tokyo-night`、`dracula`、`nord`、
`gruvbox-dark`、`one-dark`、`monokai`、`rose-pine`、`solarized-dark`、`solarized-light`，色值依照上游的 kitty 配色檔。
`material` 在 Android 12+ 依桌布動態取色（深色版本）：前景 `colorOnSurface`、背景 `colorSurfaceContainerLowest`、
游標 `colorPrimary`、選取 `colorPrimaryContainer`，ANSI 16 色以 `MaterialColors.harmonize` 向主色調和；Android 11
沒有動態取色，改用內建的固定值。單色覆寫與 `color0`–`color15` 疊在主題上面。

**字型（`Fonts`）**：匯入時用 SAF `OpenDocument` 選檔，檔名只保留 `[A-Za-z0-9._-]`，先寫暫存檔再改名，
`Typeface.createFromFile` 讀不到就拒絕；比較 `iiii` 與 `WWWW` 的寬度（差距 3% 以內）判斷是否等寬，不等寬仍可用但會
提醒欄位可能對不齊。

**快捷鍵列（`KeyLayout`）**：每列以空白分隔的按鍵代號：`ESC TAB CTRL ALT UP DOWN LEFT RIGHT HOME END PGUP PGDN INS
DEL BKSP ENTER SPACE F1–F12 PASTE KEYBOARD MENU`（不分大小寫）。其他內容直接當文字輸入；`"引號文字"` 可以含空白與
`\n \r \t \e \" \\`，`\n` 與 `\r` 都送 CR（終端機的 Enter），這就是巨集，例如 `"git status\n"`。巨集按鍵的標籤取
可見文字的前 8 個字元。

---

## 6. 畫面結構

全部基於 `Theme.MioTerminal`（`Theme.Material3.DayNight.NoActionBar`），`App.onCreate` 固定深色模式
（`MODE_NIGHT_YES`）。每個畫面繼承 `ThemedActivity`：
- `ui_font_scale` 在 `attachBaseContext` 以 `fontScale` 套用（只能在建立畫面時設定，改了就重建畫面）。
- `UiTheme.apply`：`ui_colors terminal` 時用 Material 的 `ColorResourcesOverride`（Android 11+ 的
  `ResourcesLoader`）替換整組色彩資源，所有 Material 元件（設定列、開關、滑桿、對話框、底部面板、Snackbar）都由
  終端機配色推導：主色取 ANSI 藍（對背景對比度不足 3:1 時改用亮藍，再不行用前景色），tertiary 與 error 同理取
  洋紅與紅。替換失敗或 `ui_colors material` 時用 `DynamicColors`。淺色的終端機配色也會得到淺色介面，因為所有色彩
  角色都被替換。同一個畫面換色 16 次後改為重建，丟掉累積的色表。
- `UiFont`：Android 沒有全 App 的字型設定，所以介面字型逐一套到每個畫面、選單、對話框的標籤上；等寬欄位
  （設定檔編輯器、色碼、快捷鍵版面）維持等寬。
- 不提供淺色 / 深色 / AMOLED 的切換：AMOLED 純黑是一個終端機配色（`amoled`），介面跟著它走。

### 6.1 `MainActivity`（終端機）

```
┌ topBar ─────────────────────────────────────────────────────┐
│ [本機 shell] [adb shell] [adb logcat]  …（可捲動）  ●  ＋  ⋮ │  ← ● 是連線燈號
├ TerminalView ───────────────────────────────────────────────┤
│ ~ $ adb shell                                               │
│ device:/ $ █                                                │
├ ExtraKeysView（show_extra_keys yes 時）──────────────────────┤
│ ESC  /   -  HOME  ↑  END  PGUP                              │
│ TAB CTRL ALT  ←   ↓   →   PGDN                              │
└ 輸入法 ─────────────────────────────────────────────────────┘
```
- `tab_bar_edge bottom` 時 topBar 移到終端機與快捷鍵列之間，靠近鍵盤。status bar 的 inset 交給在最上面的那個 View。
- `＋`：adb shell / 本機 shell / adb logcat。adb 類型未連線時先連線，失敗則開連線面板。
- `⋮`（`MenuPopup`，分組）：貼上、重設終端機、關閉分頁｜無線偵錯、adb 狀態｜設定、診斷資訊｜全部關閉並離開。
  快捷鍵列的 `MENU` 鍵開同一個選單。長按分頁 → 關閉分頁。
- 頂列、選單、快捷鍵與 system bar 的顏色跟 `ui_colors` 走；視窗背景設成同一個顏色，啟動或從設定返回時不會閃。
- 沒有首次啟動的引導卡片：未連線時燈號是紅的，點一下就開始連線或打開連線面板。

### 6.2 `ConnectionSheet`（無線偵錯面板）

`BottomSheetDialog`，從紅燈、綠燈或選單「無線偵錯」打開。取代原本計劃的 `DeviceActivity`。
- **狀態列**：目前狀態文字，失敗時附 adb 的輸出。
- **1 開啟無線偵錯**：說明（含「設定 → 關於手機 → 軟件資訊 → 連按『版本編號』7 次」的完整路徑），按鈕開啟開發人員選項。
- **2 配對（只需一次）**：「用通知配對」啟動配對助手；或在分割畫面下手動輸入配對埠（偵測到會自動填）與 6 位數
  配對碼，按「配對」，成功後直接連線。
- **3 連線**：「連線並開啟 adb shell」。成功時面板關閉並開 adb shell 分頁。
- 已連線但尚未授權時顯示「允許自動開啟無線偵錯」。
- 原本計劃的裝置清單、server 啟停按鈕、adb 版本與 socket 顯示、工具卡都沒有做。

### 6.3 對話框

- **adb 狀態**：模式（經 linker 載入的可更新版本 / APK 內建版本）、版本、路徑、連線狀態、linker 錯誤。
- **診斷資訊**（`Diagnostics.report`，可複製）：裝置、Android / API、kernel；adb 模式、版本、路徑與 linker 錯誤；
  App 行程的 `/proc/<pid>/stat`；終端機大小、游標、是否替代畫面、scrollback 行數；Session 的 pid、是否執行中、
  exit code、讀到的位元組數、啟動步驟；程序樹（最多 3 層）每個行程的 cmdline、stat、`wchan`、`syscall`、
  `/proc/<pid>/status` 的訊號遮罩與最多 12 個 fd；最後 600 個輸出位元組（控制字元轉成可見的 `\e`、`\r`、`\xNN`）；
  最後一次當機的 stack trace。
- 原本計劃的 `BinaryActivity`（adb 執行檔管理畫面）沒有做（§5.7）。

### 6.4 `SettingsActivity`

不使用 androidx.preference：`SettingsBuilder` 在程式裏建立分段的 Material 3 列（選項、開關、滑桿、動作）。每個控制項
都經 `ConfigStore` 只改設定檔的一行，所以 GUI 與手改永遠一致；回到設定頁時若檔案不同就整頁重建（保留捲動位置）。

| 區段 | 項目 |
|---|---|
| 外觀 | 配色（橫向捲動的迷你終端機預覽，點選切換）、介面配色（跟隨終端機 / Material You）、介面字型、介面文字大小、粗體使用亮色 |
| 自訂顏色 | 文字、背景、游標、選取（十六進位 + 色相 / 飽和度 / 亮度滑桿，可設回跟隨主題）、ANSI 16 色格、清除自訂顏色 |
| 文字 | 字型（系統等寬 / 匯入 .ttf、.otf）、字體大小、行距 |
| 游標 | 形狀（方塊 / 豎線 / 底線）、閃爍 |
| 版面 | 分頁列（上方 / 下方）、留白、快捷鍵列開關、編輯快捷鍵（可重設為預設） |
| 行為 | 歷史行數（附記憶體用量說明）、選取即複製、提示音（無 / 震動 / 閃爍）、按鍵震動回饋、保持螢幕常亮、離開前確認 |
| 連線 | 啟動時自動連線 adb、自動配對、自動開啟無線偵錯（顯示是否已授予 `WRITE_SECURE_SETTINGS`，點一下授權） |
| 進階 | 編輯設定檔（開 `ConfigEditorActivity`）、重設所有設定（重寫範本） |
| 關於 | App 版本與 adb 版本、開放原始碼授權（說明文字，指向 APK 內的 `assets/licenses/adb/`） |

---

## 7. Manifest 與權限

| 權限 | 用途 |
|---|---|
| `INTERNET` | `adb connect 127.0.0.1`、mDNS 探索 |
| `ACCESS_NETWORK_STATE` | 判斷目前網絡是否 Wi-Fi（無線偵錯需要 Wi-Fi） |
| `FOREGROUND_SERVICE`、`FOREGROUND_SERVICE_SPECIAL_USE` | `SessionService`、`PairingService`（類型 `specialUse`） |
| `POST_NOTIFICATIONS` | 啟動配對助手時詢問（§2.2） |
| `VIBRATE` | 震動提示音 |
| `WRITE_SECURE_SETTINGS` | 選用：使用者經 adb `pm grant` 授予後，App 可以自己打開無線偵錯（§5.6）。一般 App 不能自行取得，所以加了 `tools:ignore="ProtectedPermissions"` |

- 原本計劃的 `ACCESS_WIFI_STATE`、`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`、`WAKE_LOCK` 沒有加（功能沒有做）。
  `INTERNET` 旁的 manifest 註解仍寫著「update downloads」，是舊計劃留下的。
- `android:allowBackup="false"`：filesDir 裏的 adb 私鑰不能離開裝置。
- 元件：3 個 Activity：`MainActivity`（唯一 exported；`singleTask`、`adjustResize`，自行處理旋轉等
  `configChanges`）、`SettingsActivity`、`ConfigEditorActivity`；2 個 Service（`SessionService`、`PairingService`，
  都不 export）。

## 8. 體積與效能

以下是設計目標；體積與幀時間還沒有在 release 建置上量度過。

| 項目 | 目標 / 現況 |
|---|---|
| APK（不含 adb） | 目標 ≤ 2.5 MB（R8 + 資源縮減，Material Components 佔大部分） |
| 內建 adb | `libadb.so` 未壓縮 5,673,880 bytes（約 5.4 MiB）；APK 內為壓縮存放 |
| `libpty.so` | 目標 ≤ 20 KB（無 STL：`-DANDROID_STL=none`、`--gc-sections`） |
| 冷啟動到終端機可輸入 | 目標中階機 ≤ 400 ms；設定檔同步讀取（只有數 KB），第一幀就有正確配色 |
| 高速輸出 | 每幀最多重繪一次（§5.3）；PTY 背壓限制記憶體（§5.1） |
| GC | 輸出與繪製路徑上不為每個字元或每一行配置物件 |
| 閒置耗電 | 沒有動畫；游標 15 秒後停止閃爍；燈號只在連線中呼吸；「全部關閉並離開」連 adb server 一起結束 |

## 9. 已知平台限制與對策

| 限制 | 對策 |
|---|---|
| 無線偵錯需要 Wi-Fi；重開機或換 Wi-Fi 後會關掉 | 燈號顯示原因；授予 `WRITE_SECURE_SETTINGS` 後連線時自動打開。沒有監看網絡變化，Wi-Fi 恢復後要再點一次燈號（或重開 App 配合 `auto_connect`） |
| 每次開關無線偵錯，連線埠都會改變 | 先試上次成功的埠，再用 NSD 取得 |
| 某些 ROM 拉下通知會關掉配對對話框 | 高重要性通知（heads-up）；連線面板的手動欄位 + 分割畫面說明 |
| Android 12+ phantom process killer | 只有前景服務；一鍵解除未實作（§13） |
| 快取中的 App 會被凍結，收不到 NSD 回呼 | 配對期間使用前景服務 |
| 將來 Android 可能禁止以 linker 載入 App 資料夾裏的檔案 | 自動改用 APK 內建的 adb（direct 模式） |
| App 更新後 filesDir 的 adb 不會換成新的內建版本 | 目前沒有對策：`prepare()` 只在 `adb/adb` 不存在時複製（§5.7） |
| 不能上 Google Play（不准從 Play 以外下載可執行程式） | 側載 / GitHub Release；README 說明 |
| USB OTG 連其他裝置需要 `UsbManager` 授權並傳 fd 給 adb | 不在範圍內；只支援 TCP |

### 9.1 Samsung Galaxy S26 Ultra（主要測試機）

選單名稱依 One UI 語言版本略有不同。

- **自動封鎖程式（Auto Blocker）**：會擋下 Play / Galaxy Store 以外來源的 APK。安裝前到「設定 → 安全性與私隱 →
  自動封鎖程式」關閉。App 本身不處理這一步。
- **電池限制**：Samsung 會讓背景 App 進入睡眠或深度睡眠，即使有前景服務也可能被結束。App 沒有請求忽略電池最佳化
  （原本計劃的工具卡沒有做），需要時請手動設定：設定 → 應用程式 → Mio Terminal → 電池 → 不受限制。
- **開啟開發人員選項**：設定 → 關於手機 → 軟件資訊 → 連按「版本編號」7 次；無線偵錯在「開發人員選項」裏。One UI 不一定
  支援 `:settings:fragment_args_key` 的項目標示，所以連線面板寫出完整路徑。
- **配對對話框的備援**：One UI 的彈出式畫面或分割畫面可以讓本 App 與系統設定並排，配對碼對話框不會關閉。
- **系統版本**：每次 One UI 大版本更新帶來新的 Android 版本後，重跑一次 §10 的實機檢查。

## 10. 測試

**JVM 單元測試（`testDebugUnitTest`，`app/src/test/`）**
- `TerminalEmulatorTest`：列印與折行、延遲換行、游標定位與清除、上捲進 scrollback、scrollback 上限與列重用、
  捲動區域、SGR 顏色、替代畫面還原主畫面與游標、CJK 寬字元整個折行、覆寫寬字元一半時清除另一半、組合字元、
  跨 read 的 UTF-8、游標位置回報、DEC 畫線字元、OSC 標題、插入 / 刪除字元、REP、縮小時游標列保持可見、
  不正常的序列不會弄壞解析器。
- `Utf8DecoderTest`：多位元組序列、截斷的序列 → U+FFFD 且下一個位元組不受影響、非法位元組。
- `KeyEncoderTest`：DECCKM 開關、編輯鍵與 F 鍵、Ctrl / Alt 字元。
- `ElfInspectorTest`：接受 4 KB 與 16 KB 裝置上的 arm64 PIE；拒絕太短、不是 ELF、32-bit、big-endian、非 PIE
  （`ET_EXEC`）、不是可執行檔、x86_64；16 KB 裝置拒絕 4 KB 對齊的 PT_LOAD；program header 超出讀到的範圍。
- `AdbOutputTest`：`adb connect` / `adb pair` / `adb devices` 的輸出解析、`PairingInput`。
- `ConfigFileTest`：範本解析回預設值、預設值是安靜且只用本機的、選項解析與警告、v1 升級、render 來回、`setValue`
  原地修改並保留註解、`setLines`、顏色與數字格式。
- `KeyLayoutTest`：預設版面、巨集與文字按鍵、列數與鍵數上限。

**實機檢查（Android 11+，主要是 S26 Ultra；手動）**：linker 方式執行 filesDir 裏的 adb、`PATH` 中的 `adb`
符號連結、server 由啟動器啟動並使用私有 socket、通知 `RemoteInput` 配對、NSD 取得埠號、
`adb connect 127.0.0.1:<port>`、互動式 `adb shell`（`top`、`Ctrl+C`、顏色、中文輸入法）、`WRITE_SECURE_SETTINGS`
自動開啟無線偵錯、在 shell 裏修改 `terminal.conf` 後回到終端機生效、旋轉與背景後 Session 仍在、「全部關閉並離開」
後沒有殘留行程。

## 11. 建置（目前沒有 CI）

repo 裏沒有 `.github/`：沒有 GitHub Actions、沒有 Dependabot，也沒有原本計劃的 `scripts/setup-android-sdk.sh`
與 `lint.xml`。目前在本機建置：

1. 安裝 JDK 17+ 與 SDK 套件 `platforms;android-37.2`、`build-tools;37.0.0`、`ndk;30.0.16248370`、
   `cmake;4.1.2`，以 `ANDROID_HOME` 或 `local.properties` 的 `sdk.dir` 指向 SDK。
2. `scripts/fetch-bundled-adb.ps1`（Windows）或 `scripts/fetch-bundled-adb.sh`（Linux / macOS）放入內建 adb（§5.7）。
3. `gradlew testDebugUnitTest assembleRelease`；wrapper 會驗證 `distributionSha256Sum`。
4. `Cleanup.bat` 刪除建置輸出與快取（`.gradle`、`.kotlin`、`build`、`app/.cxx` 等），`/all` 連下載的 adb 一併刪除；
   不動原始碼、`local.properties` 與共用的 Gradle 下載快取。

release APK 目前用 debug key 簽章。原本計劃的 CI（push / PR 建置與測試、tag `v*` 簽章並建立 Release、每週
sdk-bump、repository secrets 簽章、CI 端的 `llvm-readelf` 16 KB 檢查）都還沒有做（§13）。

## 12. 授權

- 本 App 程式碼：MIT，原創（PTY、終端模擬器、UI 皆不複製其他專案）。repo 根目錄放 `LICENSE`。
- 內建的 adb：仍是 Apache-2.0 與其依賴的授權。adb 是獨立執行檔，跟 MIT 的 App 一起打包沒有衝突，條件是附上它的
  授權文字：`fetch-bundled-adb.*` 從 `adb-arm64-v8a.zip` 取出 `licenses/` 與 `BUILD-INFO.txt`，放進 APK 的
  `assets/licenses/adb/`。設定 →「關於 → 開放原始碼授權」顯示說明文字並指向這個位置，App 內沒有逐一檢視這些檔案。
- 圖示：Material Icons（Apache-2.0）。

## 13. 實作狀況

| 原計劃階段 | 現況 |
|---|---|
| P1 骨架：Gradle、Manifest、主題、`pty.c`、`adbexec.c`、內建 adb 安裝、本機 shell | 完成；linker 方式是預設，不行時自動改用 direct 模式，沒有退回 targetSdk 28 |
| P2 終端機：VT/xterm、TrueColor、替代畫面、CJK、輸入法、實體鍵盤、快捷鍵列、選取複製、縮放、多分頁、`SessionService` | 完成，但沒有 reflow、只有一種輸入法模式、沒有選取把手（見下） |
| P3 adb 管理：私有 socket、內建 adb、線上更新、本機匯入、回滾、`BinaryActivity` | 只完成私有 socket 與內建 adb |
| P4 無線偵錯：NSD、通知配對、連線狀態機、adb shell / logcat 分頁、`DeviceActivity` | 完成，改用燈號 + `ConnectionSheet`；另外提前做了 `WRITE_SECURE_SETTINGS` 自動開啟 |
| P5 自訂：設定、配色、字型匯入、游標、快捷鍵、繁中字串 | 完成，改成 kitty.conf 風格的設定檔與 13 個配色；另有介面配色、介面字型與文字大小 |
| P6 發佈：GitHub Actions、README、release 簽章 | 只完成 README |

**沒有實作（或已改用其他做法）**
- adb：線上更新、SAF 匯入、回滾、還原內建版本（`ReleaseClient`、`Sha256Sums`、`BinaryInstaller`、`BinaryActivity`、
  `adb.bak`、`adb.json`）；App 更新時替換 filesDir 裏的 adb；`AdbServer`、`DeviceTracker`（`track-devices`）；TCP
  server 相容模式。
- 連線：手動輸入 `host:port`、裝置清單與預設裝置、server 啟停按鈕、解除子行程限制（`device_config` /
  `max_phantom_processes`）、請求忽略電池最佳化、`WAKE_LOCK`、Wi-Fi 恢復時自動重試。
- 終端機：reflow、「原始按鍵」輸入法模式、多行貼上確認、選取把手與分享、滑鼠事件回報、OSC 10 / 11 / 12 回覆。
- 自訂：`SharedPreferences` + `profiles/*.json` 的設定方式（改成 `terminal.conf`）、獨立的巨集清單與「自訂指令」分頁
  （改成 `extra_keys` 的引號巨集）、新分頁預設類型、淺色 / 深色 / AMOLED 介面切換（AMOLED 改成配色）、
  關於頁檢視 adb 授權檔。
- 建置與發佈：GitHub Actions、Dependabot、sdk-bump、release 簽章、`scripts/setup-android-sdk.sh`、`lint.xml`。
