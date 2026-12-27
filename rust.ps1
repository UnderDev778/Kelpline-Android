# Builds the part of Kelpline that is written in Rust for Android, where Gradle finds it.
# Needs the NDK: `sdkmanager "ndk;28.2.13676358"`, and `rustup target add aarch64-linux-android`.
param(
    [string] $Sdk = $(if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { "$env:LOCALAPPDATA\Android\Sdk" }),
    [string] $Out = "$PSScriptRoot\rust-libs",
    [string] $Toolchain = '1.100.1'
)
$ErrorActionPreference = 'Stop'
$tools = "$Sdk\ndk\28.2.13676358\toolchains\llvm\prebuilt\windows-x86_64\bin"
if (-not (Test-Path $tools)) { throw "The NDK isn't in $Sdk." }
$env:CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER = "$tools\aarch64-linux-android26-clang.cmd"
$env:CC_aarch64_linux_android = "$tools\aarch64-linux-android26-clang.cmd"
$env:AR_aarch64_linux_android = "$tools\llvm-ar.exe"
# Nobody needs to see where it was built.
$home_ = $env:USERPROFILE; $here = $PSScriptRoot
$env:CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS = "--remap-path-prefix=$home_=home --remap-path-prefix=$here=kelpline"
$env:CFLAGS_aarch64_linux_android = "-ffile-prefix-map=$($home_ -replace '\\','/')=home -ffile-prefix-map=$home_=home"
$target = if ($env:CARGO_TARGET_DIR) { $env:CARGO_TARGET_DIR } else { "$PSScriptRoot\rust\target" }
& cargo "+$Toolchain" build --release --locked -p kelp-phone --target aarch64-linux-android --manifest-path "$PSScriptRoot\rust\Cargo.toml"
if ($LASTEXITCODE) { exit $LASTEXITCODE }
New-Item -ItemType Directory -Force "$Out\arm64-v8a" | Out-Null
Copy-Item "$target\aarch64-linux-android\release\libkelp_phone.so" "$Out\arm64-v8a\" -Force
