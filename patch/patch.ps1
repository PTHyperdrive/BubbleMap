<#
.SYNOPSIS
  Builds YOUR OWN patched copy of the OPPO Bubble app (com.oplus.ebadge) so it shows BubbleMap on the Bubble.

.DESCRIPTION
  Nothing from OPPO is shipped with BubbleMap. This script takes the app that is installed on your own phone
  (pulled over adb) or APK files you supply, applies the patches in apply_patches.py, adds the small BubbleHook,
  and signs the result with the same key as your BubbleMap build (keystore.properties), so the two apps trust
  each other. For personal use on your own device only - do not redistribute the output.

.EXAMPLE
  .\patch.ps1                      # pull from the single phone connected over adb
  .\patch.ps1 -Serial 192.168.1.5:40000
  .\patch.ps1 -ApkDir C:\apks\ebadge   # base.apk + split_*.apk you already have
#>
param(
    [string] $ApkDir,
    [string] $Serial,
    [string] $Keystore = "$PSScriptRoot\..\BubbleMapApp\keystore.properties",
    [string] $Out = "$PSScriptRoot\out\ebadge_bubblemap.apk",
    [string] $Python = 'python',
    [string] $Sdk = $(if ($env:ANDROID_HOME) { $env:ANDROID_HOME } elseif ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } else { "$env:LOCALAPPDATA\Android\Sdk" })
)
$ErrorActionPreference = 'Stop'
$here = $PSScriptRoot
$work = Join-Path $here 'work'
$tools = Join-Path $here 'tools'
New-Item -ItemType Directory -Force $work, $tools, (Split-Path -Parent $Out) | Out-Null

function Step($msg) { Write-Host "==> $msg" -ForegroundColor Cyan }
function Need($ok, $msg) { if (-not $ok) { throw $msg } }
function Run($exe) {
    & $exe @args
    if ($LASTEXITCODE) { throw "$exe failed ($LASTEXITCODE)" }
}

# ---- tools ---------------------------------------------------------------------------------------------------
$java = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin\java.exe' } else { 'java' }
$javac = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin\javac.exe' } else { 'javac' }
$bt = Get-ChildItem (Join-Path $Sdk 'build-tools') -Directory -ErrorAction SilentlyContinue | Sort-Object { [version]($_.Name -replace '[^\d.]', '') } -Descending | Select-Object -First 1
Need $bt "Android SDK build-tools not found under $Sdk (set ANDROID_HOME)"
$androidJar = Get-ChildItem (Join-Path $Sdk 'platforms') -Directory | Sort-Object { [int](($_.Name -replace '\D', '') + '0') } -Descending |
    ForEach-Object { Join-Path $_.FullName 'android.jar' } | Where-Object { Test-Path $_ } | Select-Object -First 1
Need $androidJar "No android.jar under $Sdk\platforms (install an SDK platform, 34+)"
$adb = Join-Path $Sdk 'platform-tools\adb.exe'
if (-not (Test-Path $adb)) { $adb = 'adb' }
$adbArgs = @(); if ($Serial) { $adbArgs = @('-s', $Serial) }

$apktool = Join-Path $tools 'apktool_2.11.1.jar'
$apkeditor = Join-Path $tools 'APKEditor-1.4.3.jar'
if (-not (Test-Path $apktool)) {
    Step 'Downloading apktool 2.11.1'
    Invoke-WebRequest 'https://github.com/iBotPeaches/Apktool/releases/download/v2.11.1/apktool_2.11.1.jar' -OutFile $apktool
}
if (-not (Test-Path $apkeditor)) {
    Step 'Downloading APKEditor 1.4.3'
    Invoke-WebRequest 'https://github.com/REAndroid/APKEditor/releases/download/V1.4.3/APKEditor-1.4.3.jar' -OutFile $apkeditor
}

# ---- signing key (shared with BubbleMap) ------------------------------------------------------------------------
Need (Test-Path $Keystore) "Missing $Keystore - create it as described in the README (same key as BubbleMap)"
$kp = @{}
Get-Content $Keystore | Where-Object { $_ -match '^\s*([^#=]+?)\s*=\s*(.*)$' } | ForEach-Object { $kp[$Matches[1]] = $Matches[2] }
$ksFile = $kp['storeFile']
if (-not [System.IO.Path]::IsPathRooted($ksFile)) { $ksFile = Join-Path (Split-Path -Parent (Resolve-Path $Keystore)) $ksFile }
Need (Test-Path $ksFile) "Keystore file not found: $ksFile"

# ---- 1. the OPPO app + this phone's framework --------------------------------------------------------------------
$splits = Join-Path $work 'apk'
Remove-Item -Recurse -Force $splits -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force $splits | Out-Null
$framework = Join-Path $work 'framework-res.apk'
if ($ApkDir) {
    Step "Using APKs from $ApkDir"
    Copy-Item (Join-Path $ApkDir '*.apk') $splits
} else {
    Step 'Pulling com.oplus.ebadge from the phone'
    $paths = & $adb @adbArgs shell pm path com.oplus.ebadge
    Need ($LASTEXITCODE -eq 0 -and $paths) 'OPPO Bubble app not found on the phone (install it from Google Play first)'
    foreach ($l in $paths) { $p = ($l -replace '^package:', '').Trim(); Run $adb @adbArgs pull $p (Join-Path $splits (Split-Path $p -Leaf)) }
}
if (-not (Test-Path $framework)) {
    Step 'Pulling framework-res.apk (resource IDs of your Android version)'
    Run $adb @adbArgs pull /system/framework/framework-res.apk $framework
}

# ---- 2. merge, decode, patch ----------------------------------------------------------------------------------------
$merged = Join-Path $work 'merged.apk'
$src = Join-Path $work 'src'
Step 'Merging split APKs'
Run $java -jar $apkeditor m -i $splits -o $merged -f
Step 'Decoding'
Run $java -jar $apktool if -t bubblemap $framework
Remove-Item -Recurse -Force $src -ErrorAction SilentlyContinue
Run $java -jar $apktool d -f -t bubblemap -o $src $merged
Step 'Applying patches'
Run $Python -I (Join-Path $here 'apply_patches.py') $src

# ---- 3. BubbleHook -------------------------------------------------------------------------------------------------
Step 'Compiling BubbleHook'
$hookOut = Join-Path $work 'hook'
Remove-Item -Recurse -Force $hookOut -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force "$hookOut\classes", "$hookOut\dex" | Out-Null
Run $javac -Xlint:-options --release 17 -encoding UTF-8 -cp $androidJar -d "$hookOut\classes" (Join-Path $here '..\BubbleMapApp\app\src\main\java\dev\bubblemap\hook\BubbleHook.java')
$classes = Get-ChildItem -Recurse "$hookOut\classes" -Filter *.class | ForEach-Object FullName
Run (Join-Path $bt.FullName 'd8.bat') --release --min-api 31 --lib $androidJar --output "$hookOut\dex" @classes

# ---- 4. build, add hook, align, sign ----------------------------------------------------------------------------------
$unsigned = Join-Path $work 'unsigned.apk'
$aligned = Join-Path $work 'aligned.apk'
Step 'Rebuilding'
Run $java -jar $apktool b -f -o $unsigned $src
Run $Python -I (Join-Path $here 'add_dex.py') $unsigned "$hookOut\dex\classes.dex"
Run (Join-Path $bt.FullName 'zipalign.exe') -P 16 -f 4 $unsigned $aligned
Step 'Signing with your BubbleMap key'
Run (Join-Path $bt.FullName 'apksigner.bat') sign --ks $ksFile --ks-pass "pass:$($kp['storePassword'])" `
    --key-pass "pass:$($kp['keyPassword'])" --ks-key-alias $kp['keyAlias'] --out $Out $aligned

Write-Host ''
Write-Host "Done: $Out" -ForegroundColor Green
Write-Host 'Install: uninstall the Play Store copy of OPPO Bubble first (different signature), then:'
Write-Host "  adb install `"$Out`""
