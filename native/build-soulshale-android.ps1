$ErrorActionPreference = 'Stop'
$proj = Split-Path -Parent $PSScriptRoot
$soulshaleDir = Join-Path $proj 'native\soulshale'
$ndk = Join-Path $env:LOCALAPPDATA 'Android\Sdk\ndk\28.2.13676358'
$ndkBin = Join-Path $ndk 'toolchains\llvm\prebuilt\windows-x86_64\bin'
$cmakeBin = Join-Path $env:LOCALAPPDATA 'Android\Sdk\cmake\4.4.5\bin'

$env:PATH = "$cmakeBin;$ndkBin;$env:PATH"
$env:ANDROID_NDK_HOME = $ndk
$env:ANDROID_NDK_ROOT = $ndk
$env:CC_aarch64_linux_android = Join-Path $ndkBin 'aarch64-linux-android29-clang.cmd'
$env:CXX_aarch64_linux_android = Join-Path $ndkBin 'aarch64-linux-android29-clang++.cmd'
$env:AR_aarch64_linux_android = Join-Path $ndkBin 'llvm-ar.exe'
$env:RANLIB_aarch64_linux_android = Join-Path $ndkBin 'llvm-ranlib.exe'
$env:CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER = Join-Path $ndkBin 'aarch64-linux-android29-clang.cmd'
$env:CARGO_TARGET_AARCH64_LINUX_ANDROID_AR = Join-Path $ndkBin 'llvm-ar.exe'
$env:CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS = '-C link-arg=-Wl,-z,max-page-size=16384'
$env:CMAKE_GENERATOR = 'Ninja'
$env:CARGO_PROFILE_RELEASE_LTO = 'thin'
$env:CARGO_PROFILE_RELEASE_CODEGEN_UNITS = '8'
$env:JAVA_HOME = 'C:\Program Files\Java\jdk-21'

Set-Location $soulshaleDir
cargo +stable-x86_64-pc-windows-gnullvm build --release --target aarch64-linux-android --features release-allocator --bin soulshale
if ($LASTEXITCODE -ne 0) { throw "Cargo build failed with code $LASTEXITCODE" }

$src = Join-Path $soulshaleDir 'target\aarch64-linux-android\release\soulshale'
$dst = Join-Path $proj 'app\src\main\jniLibs\arm64-v8a\libsoulshale.so'
New-Item -ItemType Directory -Force -Path (Split-Path -Parent $dst) | Out-Null
Copy-Item $src $dst -Force
$sizeMb = [math]::Round((Get-Item $dst).Length / 1MB, 2)
Write-Host "Copied $dst ($sizeMb MB)"
