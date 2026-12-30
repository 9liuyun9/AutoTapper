# Local one-click build (no Android Studio, no GitHub needed)
#
# Usage:
#   powershell -ExecutionPolicy Bypass -File .\build-local.ps1
#
# Expects:
#   - JDK 17    (JAVA_HOME, or ..\.toolchain\jdk)
#   - Android SDK (ANDROID_HOME, or ..\.toolchain\sdk)
#   - Gradle    (..\.toolchain\gradle or .\gradlew.bat)
#   - keystore.properties in project root for signed release
#
# Output:
#   dist\AutoTapper-<version>.apk
#   dist\AutoTapper-<version>-local.zip

$ErrorActionPreference = 'Stop'
$proj = Split-Path -Parent $MyInvocation.MyCommand.Path
$parent = Split-Path -Parent $proj
$tool = Join-Path $parent ".toolchain"

function FirstExisting($candidates) {
    foreach ($c in $candidates) { if ($c -and (Test-Path $c)) { return $c } }
    return $null
}

$jdk = if ($env:JAVA_HOME) { $env:JAVA_HOME } else { FirstExisting @("$tool\jdk") }
$sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { FirstExisting @("$tool\sdk") }
$gradleBat = FirstExisting @("$tool\gradle\bin\gradle.bat", "$proj\gradlew.bat")

if (-not $jdk) { throw "JDK 17 not found: set JAVA_HOME or put JDK in $tool\jdk" }
if (-not $sdk) { throw "Android SDK not found: set ANDROID_HOME or put SDK in $tool\sdk" }
if (-not $gradleBat) { throw "gradle not found: put it in $tool\gradle" }

$env:JAVA_HOME = $jdk
$env:ANDROID_HOME = $sdk
$env:ANDROID_SDK_ROOT = $sdk
$env:PATH = "$jdk\bin;$tool\gradle\bin;$env:PATH"

if (-not (Test-Path (Join-Path $proj "keystore.properties"))) {
    Write-Warning "keystore.properties missing: release APK will be unsigned."
}

Push-Location $proj
try {
    Write-Output "== assembleRelease =="
    & $gradleBat assembleRelease --no-daemon
    if ($LASTEXITCODE -ne 0) { throw "build failed" }

    $apk = Get-ChildItem "$proj\app\build\outputs\apk\release\*.apk" |
        Where-Object { $_.Name -notmatch 'unsigned' } | Select-Object -First 1
    if (-not $apk) { throw "no signed release APK found" }

    # read versionName from app/build.gradle so the artifact name always matches
    $gradleTxt = Get-Content (Join-Path $proj "app\build.gradle") -Raw
    if ($gradleTxt -match 'versionName\s+"([^"]+)"') { $version = $Matches[1] } else { $version = "1.2.0" }
    $dist = Join-Path $proj "dist"
    if (Test-Path $dist) { Remove-Item $dist -Recurse -Force }
    New-Item -ItemType Directory -Force -Path $dist | Out-Null

    $apkOut = Join-Path $dist "AutoTapper-$version.apk"
    Copy-Item $apk.FullName $apkOut
    foreach ($doc in @("INSTALL.md", "README.md", "PRIVACY.md", "LICENSE", "CHANGELOG.md")) {
        $p = Join-Path $proj $doc
        if (Test-Path $p) { Copy-Item $p $dist }
    }

    $stage = Join-Path $dist "stage"
    New-Item -ItemType Directory -Force -Path $stage | Out-Null
    Get-ChildItem $dist -File | Where-Object { $_.Extension -ne '.zip' } | Copy-Item -Destination $stage
    $zip = Join-Path $dist "AutoTapper-$version-local.zip"
    Compress-Archive -Path "$stage\*" -DestinationPath $zip -CompressionLevel Optimal -Force
    Remove-Item $stage -Recurse -Force

    Write-Output ""
    Write-Output "== artifacts =="
    Get-ChildItem $dist | ForEach-Object { "{0,10:N1} KB  {1}" -f ($_.Length / 1KB), $_.Name }
    Write-Output ("SHA256: " + (Get-FileHash $apkOut -Algorithm SHA256).Hash)
}
finally {
    Pop-Location
}
