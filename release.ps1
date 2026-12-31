# Builds the app for a release, and looks whether it can go over the versions before it.
#
#   .\release.ps1 -Sdk <Android SDK> [-Out <folder>]
#
# Android refuses an update that was signed with another key. Version 0.2.0 was signed with
# another one than 0.1.0, and everybody had to remove Kelpline first. So this stops unless the
# signature is the one that all versions since 0.2.0 have. The number below is no secret: it
# is in every app that was released.
param(
    [string] $Sdk = $(if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { "$env:LOCALAPPDATA\Android\Sdk" }),
    [string] $Out = "$PSScriptRoot\release",
    [string[]] $Gradle = @()
)
$ErrorActionPreference = 'Stop'
$key = 'd24b13a2bf885c0fb6ad6e23778f7905e28f499b997f4745b17f12d2ef3d418d'

& "$PSScriptRoot\rust.ps1" -Sdk $Sdk
if ($LASTEXITCODE) { throw "The Rust part couldn't be built." }
$env:ANDROID_HOME = $Sdk
& "$PSScriptRoot\gradlew.bat" -p $PSScriptRoot assembleRelease --console=plain @Gradle
if ($LASTEXITCODE) { throw "The app couldn't be built." }

$folder = $Gradle | Where-Object { $_ -like '-Pout=*' } | ForEach-Object { "$($_.Substring(6))\app" }
if (-not $folder) { $folder = "$PSScriptRoot\app\build" }
$app = "$folder\outputs\apk\release\app-release.apk"
$tools = Get-ChildItem "$Sdk\build-tools" | Sort-Object { [version]$_.Name } | Select-Object -Last 1
$java = if ($env:JAVA_HOME) { "$env:JAVA_HOME\bin\java.exe" } else { 'java' }
$signed = & $java -jar "$($tools.FullName)\lib\apksigner.jar" verify --print-certs $app
if ($LASTEXITCODE) { throw "The app isn't signed." }
$found = [regex]::Matches(($signed -join "`n"), 'SHA-256 digest: ([0-9a-f]{64})') | ForEach-Object { $_.Groups[1].Value } | Select-Object -Unique
if ($found -ne $key) { throw "This app is signed with another key ($found), so nobody could update to it. Sign it with the key of the versions before." }

New-Item -ItemType Directory -Force $Out | Out-Null
Copy-Item $app "$Out\Kelpline.apk" -Force
$hash = (Get-FileHash "$Out\Kelpline.apk" -Algorithm SHA256).Hash
$hash | Out-File "$Out\Kelpline.apk.sha256" -Encoding ascii
$about = & "$($tools.FullName)\aapt2.exe" dump badging $app | Select-Object -First 1
"$about"
"Signed with the right key. $hash"
