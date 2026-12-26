<#
.SYNOPSIS
  Turnkey physical-hardware acceptance runner for AliceIsWatching v2.2.0-rc.1 on pla-al10.
.DESCRIPTION
  Automates APK installation, version/SHA-256 verification, display refresh-rate capture,
  120Hz gfxinfo framestats timing (vs 8.33ms budget), and interactive checklists for
  Camera2 optical QR scan, .ts.net Wi-Fi<->5G handoff, and 30-minute screen-off battery soak.
#>
[CmdletBinding()]
param(
    [string]$ApkPath = "",
    [string]$Serial = "",
    [string]$OutReport = "pla_al10_acceptance_report.md"
)

$ErrorActionPreference = "Stop"
$RepoRoot = Split-Path -Parent $PSScriptRoot
if ([string]::IsNullOrWhiteSpace($ApkPath)) {
    $ApkPath = Join-Path $RepoRoot "dist\AliceIsWatching.apk"
}
$Pkg = "studio.prism.deck"
$Activity = "$Pkg/.Main"

function Invoke-Adb {
    param([Parameter(ValueFromRemainingArguments = $true)][string[]]$Args)
    $full = @()
    if (-not [string]::IsNullOrWhiteSpace($Serial)) { $full += @("-s", $Serial) }
    $full += $Args
    $out = & adb @full 2>&1
    if ($LASTEXITCODE -ne 0) {
        throw "adb $($full -join ' ') failed (exit $LASTEXITCODE): $($out -join ' ')"
    }
    return ($out -join "`n")
}

Write-Host "=== AliceIsWatching v2.2.0-rc.1 Physical Acceptance Kit ===" -ForegroundColor Cyan

if (-not (Get-Command adb -ErrorAction SilentlyContinue)) {
    Write-Error "adb not found in PATH. Install Android Platform-Tools or connect pla-al10 over USB / Tailscale wireless debugging."
    exit 1
}

if (-not (Test-Path -LiteralPath $ApkPath -PathType Leaf)) {
    Write-Error "APK not found: $ApkPath. Run 'python build.py --repro-check' first."
    exit 1
}

$devicesRaw = (& adb devices -l 2>&1) -join "`n"
Write-Host "`n[adb devices]`n$devicesRaw"
$onlineLines = ($devicesRaw -split "`r?`n") | Where-Object { $_ -match "\sdevice(\s|$)" }
if (-not $onlineLines -or $onlineLines.Count -eq 0) {
    Write-Host "`nNo online adb device detected." -ForegroundColor Yellow
    Write-Host "Hints:"
    Write-Host "  1. Plug pla-al10 via USB and enable USB debugging."
    Write-Host "  2. Or enable Wireless Debugging and run: adb connect <pla-al10-ip>:<port>"
    Write-Host "  3. Tailscale status check: tailscale status"
    exit 2
}

if ([string]::IsNullOrWhiteSpace($Serial)) {
    $first = ($onlineLines | Select-Object -First 1) -split "\s+"
    $Serial = $first[0]
}
Write-Host "`nTarget device serial: $Serial" -ForegroundColor Green

$apkSha = (Get-FileHash -LiteralPath $ApkPath -Algorithm SHA256).Hash.ToLowerInvariant()
$apkLen = (Get-Item -LiteralPath $ApkPath).Length
Write-Host "APK: $ApkPath ($apkLen bytes, SHA-256: $apkSha)"

Write-Host "`n[1/5] Installing APK (adb install -r)..." -ForegroundColor Cyan
$installOut = Invoke-Adb install -r $ApkPath
Write-Host $installOut

$pkgDump = Invoke-Adb shell dumpsys package $Pkg
$verName = if ($pkgDump -match "versionName=([^\s]+)") { $Matches[1] } else { "UNKNOWN" }
$verCode = if ($pkgDump -match "versionCode=(\d+)") { $Matches[1] } else { "UNKNOWN" }
$model = (Invoke-Adb shell getprop ro.product.model).Trim()
$sdk = (Invoke-Adb shell getprop ro.build.version.sdk).Trim()
Write-Host "Installed: $model (API $sdk) | $Pkg versionName=$verName versionCode=$verCode"
if ($verName -ne "2.2.0" -or $verCode -ne "22") {
    Write-Warning "Expected versionName=2.2.0 & versionCode=22, got versionName=$verName versionCode=$verCode!"
}

Write-Host "`n[2/5] Capturing display refresh rate & launching app..." -ForegroundColor Cyan
$displayInfo = Invoke-Adb shell dumpsys display
$refreshMatches = [regex]::Matches($displayInfo, "(renderFrameRate|refreshRate)=[0-9.]+") | Select-Object -First 8 | ForEach-Object { $_.Value }
$refreshSummary = if ($refreshMatches.Count -gt 0) { ($refreshMatches -join ", ") } else { "not reported" }
Write-Host "Display refresh hints: $refreshSummary"

Invoke-Adb shell am force-stop $Pkg | Out-Null
Invoke-Adb shell dumpsys gfxinfo $Pkg reset | Out-Null
Invoke-Adb shell am start -W -n $Activity | Out-Host

Write-Host "`n[3/5] 120Hz Scroll Frame Timing Gate (budget <= 8.33ms P99)" -ForegroundColor Cyan
Read-Host "Please scroll continuously across Home / Fleet / Codex / Antigravity / DSH for 15-30s, then press Enter"
$gfx = Invoke-Adb shell dumpsys gfxinfo $Pkg framestats
$totalFrames = if ($gfx -match "Total frames rendered:\s*(\d+)") { $Matches[1] } else { "N/A" }
$jankyFrames = if ($gfx -match "Janky frames:\s*([^\r\n]+)") { $Matches[1].Trim() } else { "N/A" }
$p50 = if ($gfx -match "50th percentile:\s*([^\r\n]+)") { $Matches[1].Trim() } else { "N/A" }
$p90 = if ($gfx -match "90th percentile:\s*([^\r\n]+)") { $Matches[1].Trim() } else { "N/A" }
$p95 = if ($gfx -match "95th percentile:\s*([^\r\n]+)") { $Matches[1].Trim() } else { "N/A" }
$p99 = if ($gfx -match "99th percentile:\s*([^\r\n]+)") { $Matches[1].Trim() } else { "N/A" }
Write-Host "Total frames: $totalFrames | Janky: $jankyFrames | P50: $p50 | P90: $p90 | P95: $p95 | P99: $p99"

Write-Host "`n[4/5] Interactive Physical Acceptance Checklist" -ForegroundColor Cyan
$qrRes = Read-Host "Camera2 optical QR scan (>=98/100, P95 <=5s) [PASS/FAIL/SKIP + notes]"
$netRes = Read-Host ".ts.net Wi-Fi <-> 5G handoff continuity [PASS/FAIL/SKIP + notes]"
$batPrompt = Read-Host "Run 30-min screen-off batterystats snapshot now? [y/N]"
$batSummary = "SKIPPED (run 'adb shell dumpsys batterystats $Pkg' and 'adb shell dumpsys alarm' after 30-min screen-off soak)"
if ($batPrompt -match "^[yY]") {
    Write-Host "Recording current batterystats & alarm baseline for $Pkg..."
    $bs = Invoke-Adb shell dumpsys batterystats $Pkg
    $al = Invoke-Adb shell dumpsys alarm
    $alHits = ($al -split "`r?`n") | Where-Object { $_ -match [regex]::Escape($Pkg) }
    $bsLine = (($bs -split "`r?`n") | Where-Object { $_ -match "Uid|Wake|Screen|Foreground|Computed" } | Select-Object -First 12) -join "`n"
    $batSummary = "Alarm hits for ${Pkg}: $($alHits.Count)`n`n``````text`n$bsLine`n``````"
}
$humanBlind = Read-Host "Human-panel decolored blind test (accuracy / RT) [PASS/FAIL/PENDING + notes]"

Write-Host "`n[5/5] Writing sign-off report: $OutReport" -ForegroundColor Cyan
$ts = (Get-Date).ToString("yyyy-MM-dd HH:mm:ss zzz")
$report = @"
# AliceIsWatching v2.2.0-rc.1 — Physical Device Acceptance Report

- **Timestamp**: $ts
- **Device**: ``$model`` (serial ``$Serial``, Android API ``$sdk``)
- **Package**: ``$Pkg`` (``versionName=$verName``, ``versionCode=$verCode``)
- **APK**: ``$ApkPath`` (``$apkLen`` B)
- **APK SHA-256**: ``$apkSha``
- **Display Refresh Hints**: ``$refreshSummary``

## 1. 120Hz Hardware Frame Timing (``dumpsys gfxinfo framestats`` vs 8.33ms budget)

| Metric | Value |
| --- | --- |
| Total frames rendered | $totalFrames |
| Janky frames | $jankyFrames |
| 50th percentile | $p50 |
| 90th percentile | $p90 |
| 95th percentile | $p95 |
| 99th percentile | $p99 |

## 2. Physical Gates Sign-off

- **Camera2 Optical QR Scan (>=98/100, P95 <=5s)**: $qrRes
- **Tailscale ``.ts.net`` Wi-Fi<->5G Handoff**: $netRes
- **Human-Panel Decolored Blind Test**: $humanBlind

## 3. Battery & Wakeup Snapshot

$batSummary
"@
Set-Content -LiteralPath $OutReport -Value $report -Encoding UTF8
Write-Host "Done! Report saved to: $OutReport" -ForegroundColor Green
