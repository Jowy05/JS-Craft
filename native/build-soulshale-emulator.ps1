# Compila el mismo Soulshale (mismo commit y mismo port) para el emulador x86_64 de Android, y el jugador-bot.
# Trabaja sobre una copia: no toca native\soulshale. Solo para pruebas; la APK que se publica lleva el ARM64.
# Con -Ndk, -CMake, -JavaHome y -RustToolchain se usan otras versiones instaladas.
param(
    [string]$Ndk = '28.2.13676358',
    [string]$CMake = '4.4.5',
    [string]$JavaHome = 'C:\Program Files\Java\jdk-21',
    [string]$RustToolchain = 'stable-x86_64-pc-windows-gnullvm'
)
$ErrorActionPreference = 'Stop'
$native = $PSScriptRoot
$out = Join-Path $native 'emulador'
$src = Join-Path $out 'src'
robocopy (Join-Path $native 'soulshale') $src /MIR /XD target .git /NFL /NDL /NJH /NJS | Out-Null
if ($LASTEXITCODE -ge 8) { throw "No se pudo copiar el código ($LASTEXITCODE)" }

function Edit-File([string]$rel, [string]$from, [string]$to) {
    $p = Join-Path $src $rel
    $t = [IO.File]::ReadAllText($p)
    if (-not $t.Contains($from)) { throw "Ha cambiado $rel en esta versión de Soulshale: revisa el script" }
    [IO.File]::WriteAllText($p, $t.Replace($from, $to))
}
Edit-File 'crates\soulshale-abi\src\target.rs' '"aarch64-linux-android": "aarch64", "android", "";' '"aarch64-linux-android": "aarch64", "android", ""; "x86_64-linux-android": "x86_64", "android", "";'
# En x86_64 usa jemalloc, que no compila aquí: mimalloc, igual que en el ARM64 de la app.
Edit-File 'crates\soulshale\Cargo.toml' "cfg(all(unix, target_arch = `"x86_64`"))" "cfg(all(unix, target_arch = `"x86_64`", not(target_os = `"android`")))"
Edit-File 'crates\soulshale\Cargo.toml' "cfg(all(unix, not(target_arch = `"x86_64`")))" "cfg(all(unix, any(not(target_arch = `"x86_64`"), target_os = `"android`")))"
Edit-File 'crates\soulshale\build.rs' 'if var("CARGO_CFG_TARGET_ARCH") == "x86_64" {' 'if var("CARGO_CFG_TARGET_ARCH") == "x86_64" && var("CARGO_CFG_TARGET_OS") != "android" {'

$ndk = Join-Path $env:LOCALAPPDATA "Android\Sdk\ndk\$Ndk"
$b = Join-Path $ndk 'toolchains\llvm\prebuilt\windows-x86_64\bin'
$env:PATH = (Join-Path $env:LOCALAPPDATA "Android\Sdk\cmake\$CMake\bin") + ";$b;$env:PATH"
$env:ANDROID_NDK_HOME = $ndk
$env:ANDROID_NDK_ROOT = $ndk
$env:CC_x86_64_linux_android = "$b\x86_64-linux-android29-clang.cmd"
$env:CXX_x86_64_linux_android = "$b\x86_64-linux-android29-clang++.cmd"
$env:AR_x86_64_linux_android = "$b\llvm-ar.exe"
$env:RANLIB_x86_64_linux_android = "$b\llvm-ranlib.exe"
$env:CARGO_TARGET_X86_64_LINUX_ANDROID_LINKER = "$b\x86_64-linux-android29-clang.cmd"
$env:CARGO_TARGET_X86_64_LINUX_ANDROID_RUSTFLAGS = '-C link-arg=-Wl,-z,max-page-size=16384'
$env:CMAKE_GENERATOR = 'Ninja'
$env:CARGO_PROFILE_RELEASE_LTO = 'off'
$env:CARGO_PROFILE_RELEASE_CODEGEN_UNITS = '16'
$env:JAVA_HOME = $JavaHome

rustup target add x86_64-linux-android --toolchain $RustToolchain
Set-Location $src
cargo "+$RustToolchain" build --release --target x86_64-linux-android --features release-allocator --bin soulshale
if ($LASTEXITCODE -ne 0) { throw "Falló la compilación del motor ($LASTEXITCODE)" }
cargo "+$RustToolchain" build --release -p loadbot
if ($LASTEXITCODE -ne 0) { throw "Falló la compilación del bot ($LASTEXITCODE)" }
New-Item -ItemType Directory -Force (Join-Path $out 'x86_64') | Out-Null
& "$b\llvm-strip.exe" -o (Join-Path $out 'x86_64\libsoulshale.so') 'target\x86_64-linux-android\release\soulshale'
Copy-Item 'target\release\loadbot.exe' (Join-Path $out 'loadbot.exe') -Force
Write-Host "Listo en $out (se puede borrar $src)"
