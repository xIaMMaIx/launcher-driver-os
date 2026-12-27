<#
Fast Windows dev loop: build one ABI, sign, install over the existing app and open it.

  .\dev.ps1                    build, install and launch on the connected device
  .\dev.ps1 -NoInstall         build only
  .\dev.ps1 -Serial <id>       choose a device when several are connected
  .\dev.ps1 -Log               follow the app's log after launch (Ctrl+C to stop)

Release APKs (all 4 ABIs) are still built by build_apk.sh. This script never uninstalls the app.
#>
param(
    [string]$Serial,
    [ValidateSet('arm64-v8a', 'armeabi-v7a', 'x86', 'x86_64')]
    [string]$Abi,
    [switch]$NoInstall,
    [switch]$Log
)
$ErrorActionPreference = 'Stop'

function Invoke-Native([string]$Exe, [string[]]$Arguments) {
    & $Exe @Arguments
    if ($LASTEXITCODE -ne 0) { throw "$(Split-Path $Exe -Leaf) failed (exit $LASTEXITCODE)" }
}

$Root = $PSScriptRoot
$Main = "$Root\android-app\app\src\main"
$Out = "$Root\build\dev"
$Package = 'com.rustcar.launcher'

$Sdk = @($env:ANDROID_HOME, "$env:LOCALAPPDATA\Android\Sdk") | Where-Object { $_ -and (Test-Path $_) } | Select-Object -First 1
if (-not $Sdk) { throw 'Android SDK not found. Set ANDROID_HOME.' }
$Tools = "$Sdk\build-tools\35.0.0"
$Jar = "$Sdk\platforms\android-35\android.jar"
$Adb = "$Sdk\platform-tools\adb.exe"
$Ndk = Get-ChildItem "$Sdk\ndk" -Directory | Sort-Object { [version]$_.Name } | Select-Object -Last 1
if (-not $Ndk) { throw 'Android NDK not found.' }
foreach ($p in $Tools, $Jar) { if (-not (Test-Path $p)) { throw "Missing: $p" } }

if (-not $NoInstall) {
    if (-not $Serial) {
        $devices = @(& $Adb devices | Select-String '^(\S+)\s+device$' | ForEach-Object { $_.Matches[0].Groups[1].Value })
        if ($devices.Count -ne 1) { throw "Expected 1 connected device, found $($devices.Count): $($devices -join ', '). Use -Serial." }
        $Serial = $devices[0]
    }
    if (-not $Abi) { $Abi = "$(& $Adb -s $Serial shell getprop ro.product.cpu.abi)".Trim() }
}
if (-not $Abi) { $Abi = 'arm64-v8a' }

$Target, $Clang = switch ($Abi) {
    'arm64-v8a'   { 'aarch64-linux-android', 'aarch64-linux-android25-clang.cmd' }
    'armeabi-v7a' { 'armv7-linux-androideabi', 'armv7a-linux-androideabi25-clang.cmd' }
    'x86'         { 'i686-linux-android', 'i686-linux-android25-clang.cmd' }
    'x86_64'      { 'x86_64-linux-android', 'x86_64-linux-android25-clang.cmd' }
    default       { throw "Unsupported ABI: $Abi" }
}

Write-Host "==> Rust core ($Abi)"
$envName = 'CARGO_TARGET_' + $Target.ToUpper().Replace('-', '_')
Set-Item "env:${envName}_LINKER" "$($Ndk.FullName)\toolchains\llvm\prebuilt\windows-x86_64\bin\$Clang"
Set-Item "env:${envName}_RUSTFLAGS" '-C link-arg=-Wl,-z,max-page-size=16384'
Invoke-Native 'cargo' @('build', '--manifest-path', "$Root\rust-core\Cargo.toml", '--release', '--target', $Target)

Write-Host '==> APK'
if (Test-Path $Out) { Remove-Item $Out -Recurse -Force }
foreach ($d in 'gen', 'classes', 'dex', "stage\lib\$Abi") { New-Item -ItemType Directory -Force "$Out\$d" | Out-Null }

$buildScript = Get-Content "$Root\build_apk.sh" -Raw
$versionCode = [regex]::Match($buildScript, '--version-code (\d+)').Groups[1].Value
$versionName = [regex]::Match($buildScript, '--version-name "([^"]+)"').Groups[1].Value

Invoke-Native "$Tools\aapt2.exe" @('compile', '--dir', "$Main\res", '-o', "$Out\res.zip")
Invoke-Native "$Tools\aapt2.exe" @('link', '-o', "$Out\unaligned.apk", '-I', $Jar,
    '-A', "$Main\assets", '--manifest', "$Main\AndroidManifest.xml", '--java', "$Out\gen",
    '--min-sdk-version', '25', '--target-sdk-version', '34',
    '--version-code', $versionCode, '--version-name', "$versionName-dev",
    '--debug-mode', '--auto-add-overlay', "$Out\res.zip")

$sources = Get-ChildItem "$Main\java", "$Out\gen" -Recurse -Filter *.java | ForEach-Object { '"' + $_.FullName.Replace('\', '/') + '"' }
[IO.File]::WriteAllLines("$Out\sources.txt", [string[]]$sources)
Invoke-Native 'javac' @('--release', '8', '-nowarn', '-encoding', 'UTF-8', '-classpath', $Jar, '-d', "$Out\classes", "@$Out\sources.txt")
Invoke-Native 'jar' @('--create', '--file', "$Out\classes.jar", '-C', "$Out\classes", '.')
Invoke-Native "$Tools\d8.bat" @('--debug', '--min-api', '25', '--lib', $Jar, '--output', "$Out\dex", "$Out\classes.jar")

Copy-Item "$Out\dex\classes.dex" "$Out\stage"
Copy-Item "$Root\rust-core\target\$Target\release\libcarlauncher.so" "$Out\stage\lib\$Abi"
# Stored, not compressed: Android maps the .so straight from the APK
Invoke-Native 'jar' @('--update', '--no-compress', '--no-manifest', '--file', "$Out\unaligned.apk",
    '-C', "$Out\stage", 'classes.dex', '-C', "$Out\stage", 'lib')
Invoke-Native "$Tools\zipalign.exe" @('-P', '16', '-f', '4', "$Out\unaligned.apk", "$Out\aligned.apk")

# Same local, git-ignored keystore as build_apk.sh, so both builds can update each other
$Keystore = "$Root\driveos-release.keystore"
if (-not (Test-Path $Keystore)) {
    Invoke-Native 'keytool' @('-genkeypair', '-keystore', $Keystore, '-alias', 'driveos',
        '-keyalg', 'RSA', '-keysize', '2048', '-validity', '10000', '-storepass', 'driveos123', '-keypass', 'driveos123',
        '-dname', 'CN=DriveOS Launcher, OU=Automotive, O=RustCar, L=Bangkok, C=TH')
}
$Apk = "$Out\driveos-dev.apk"
Invoke-Native "$Tools\apksigner.bat" @('sign', '--ks', $Keystore, '--ks-key-alias', 'driveos',
    '--ks-pass', 'pass:driveos123', '--key-pass', 'pass:driveos123', '--out', $Apk, "$Out\aligned.apk")
Invoke-Native "$Tools\zipalign.exe" @('-c', '-P', '16', '4', $Apk)
Write-Host "    $Apk"
if ($NoInstall) { return }

Write-Host "==> Install on $Serial"
Invoke-Native $Adb @('-s', $Serial, 'install', '-r', $Apk)
Invoke-Native $Adb @('-s', $Serial, 'shell', 'am', 'start', '-n', "$Package/.MainActivity")

if ($Log) {
    Start-Sleep -Seconds 1
    $appPid = "$(& $Adb -s $Serial shell pidof $Package)".Trim()
    if (-not $appPid) { throw 'The app is not running. Check: adb logcat -b crash -d' }
    & $Adb -s $Serial logcat "--pid=$appPid"
}
