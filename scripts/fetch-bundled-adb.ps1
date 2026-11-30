# Downloads the adb that ships inside the APK from an adb-for-arm64 GitHub release, verifies it
# against the release's SHA256SUMS and checks the ELF header, then installs:
#   app/src/main/jniLibs/arm64-v8a/libadb.so   the executable (named lib*.so so Android extracts it)
#   app/src/main/assets/licenses/adb/          license texts from adb-arm64-v8a.zip
#   app/src/main/assets/bundled-adb.json       release tag, title and SHA-256
#
#   powershell -ExecutionPolicy Bypass -File scripts/fetch-bundled-adb.ps1 [-Tag android-17.0.0_r1]
#
# Windows counterpart of scripts/fetch-bundled-adb.sh (used by CI).
param(
    [string]$Repo = 'ShingWong08/adb-for-arm64',
    [string]$Tag = 'latest'
)
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'

$projectDir = Split-Path -Parent $PSScriptRoot
$jniDir = Join-Path $projectDir 'app/src/main/jniLibs/arm64-v8a'
$assetsDir = Join-Path $projectDir 'app/src/main/assets'
$headers = @{ 'User-Agent' = 'mio-terminal-build'; 'Accept' = 'application/vnd.github+json' }

$api = if ($Tag -eq 'latest') { "https://api.github.com/repos/$Repo/releases/latest" } else { "https://api.github.com/repos/$Repo/releases/tags/$Tag" }
$release = Invoke-RestMethod -Uri $api -Headers $headers -TimeoutSec 30
function Get-AssetUrl([string]$name) {
    $asset = $release.assets | Where-Object { $_.name -eq $name } | Select-Object -First 1
    if (-not $asset) { throw "release $($release.tag_name) has no asset named '$name'" }
    $asset.browser_download_url
}

# Download into a fresh, empty directory.
$work = Join-Path ([IO.Path]::GetTempPath()) ("adb-fetch-" + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $work | Out-Null
try {
    foreach ($name in 'adb', 'adb-arm64-v8a.zip', 'SHA256SUMS') {
        & curl.exe -sS -L --fail -o (Join-Path $work $name) (Get-AssetUrl $name)
        if ($LASTEXITCODE -ne 0) { throw "download of $name failed" }
    }

    $sums = @{}
    foreach ($line in Get-Content (Join-Path $work 'SHA256SUMS')) {
        if ($line -match '^([0-9a-fA-F]{64})\s+\*?(\S+)$') { $sums[$Matches[2]] = $Matches[1].ToLower() }
    }
    foreach ($name in 'adb', 'adb-arm64-v8a.zip') {
        $actual = (Get-FileHash -Algorithm SHA256 (Join-Path $work $name)).Hash.ToLower()
        if (-not $sums.ContainsKey($name)) { throw "SHA256SUMS has no entry for $name" }
        if ($sums[$name] -ne $actual) { throw "SHA-256 mismatch for ${name}: expected $($sums[$name]), got $actual" }
    }

    # ELF64, little-endian, ET_DYN (PIE, required for loading through the linker), EM_AARCH64.
    $h = [IO.File]::ReadAllBytes((Join-Path $work 'adb'))
    if ($h.Length -lt 64 -or $h[0] -ne 0x7F -or $h[1] -ne 0x45 -or $h[2] -ne 0x4C -or $h[3] -ne 0x46) { throw 'adb is not an ELF file' }
    if ($h[4] -ne 2) { throw 'adb is not 64-bit' }
    if ($h[5] -ne 1) { throw 'adb is not little-endian' }
    if (([int]$h[16] -bor ([int]$h[17] -shl 8)) -ne 3) { throw 'adb is not a position-independent executable (ET_DYN)' }
    if (([int]$h[18] -bor ([int]$h[19] -shl 8)) -ne 0xB7) { throw 'adb is not an AArch64 binary' }

    New-Item -ItemType Directory -Force $jniDir | Out-Null
    Copy-Item (Join-Path $work 'adb') (Join-Path $jniDir 'libadb.so') -Force

    $licenseDir = Join-Path $assetsDir 'licenses/adb'
    if (Test-Path $licenseDir) { Remove-Item -Recurse -Force $licenseDir }
    $unzipped = Join-Path $work 'zip'
    Expand-Archive -Path (Join-Path $work 'adb-arm64-v8a.zip') -DestinationPath $unzipped
    New-Item -ItemType Directory -Force (Split-Path $licenseDir) | Out-Null
    Copy-Item (Join-Path $unzipped 'licenses') $licenseDir -Recurse
    Copy-Item (Join-Path $unzipped 'BUILD-INFO.txt') (Join-Path $licenseDir 'BUILD-INFO.txt')

    $info = [ordered]@{ repo = $Repo; tag = $release.tag_name; title = $release.name; sha256 = $sums['adb'] }
    $json = $info | ConvertTo-Json
    [IO.File]::WriteAllText((Join-Path $assetsDir 'bundled-adb.json'), $json + "`n", (New-Object Text.UTF8Encoding($false)))

    Write-Host "Bundled adb: $($release.name)"
    Write-Host "  sha256 $($sums['adb'])"
} finally {
    Remove-Item -Recurse -Force $work -ErrorAction SilentlyContinue
}
