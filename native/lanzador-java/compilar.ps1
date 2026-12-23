<#
.SYNOPSIS
Compila el lanzador de Java de los servidores con mods (libjscjava.so) para ARM64 y para el emulador x86_64.

.DESCRIPTION
Solo necesita el NDK de Android. Deja cada uno donde lo busca Gradle, junto a libc++_shared.so, que sale del propio NDK:
  app\src\main\jniLibs\arm64-v8a   el de la APK
  native\emulador\x86_64           el de las pruebas en el emulador (-PengineTestLibs)

.PARAMETER Ndk
Carpeta del NDK o versión instalada en el SDK. Si no se pasa: ANDROID_NDK_HOME, ANDROID_NDK_ROOT y la más nueva del SDK.

.EXAMPLE
powershell -NoProfile -ExecutionPolicy Bypass -File native/lanzador-java/compilar.ps1
#>
[CmdletBinding()]
param([string]$Ndk)

# Este archivo lleva BOM: sin él, Windows PowerShell 5.1 estropea las tildes de los mensajes.
$ErrorActionPreference = 'Stop'
$proj = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$minApi = 29

function Find-Ndk {
    $sdks = @($env:ANDROID_HOME, $env:ANDROID_SDK_ROOT)
    $props = Join-Path $proj 'local.properties'
    if (Test-Path -LiteralPath $props) {
        $line = Get-Content -LiteralPath $props | Where-Object { $_ -match '^\s*sdk\.dir\s*=' } | Select-Object -First 1
        # En un .properties, C:\Users se escribe C\:\\Users.
        if ($line) { $sdks += ($line -replace '^[^=]*=\s*', '').Trim() -replace '\\(.)', '$1' }
    }
    if ($env:LOCALAPPDATA) { $sdks += Join-Path $env:LOCALAPPDATA 'Android\Sdk' }
    $sdks = @($sdks | Where-Object { $_ -and (Test-Path -LiteralPath $_) })
    $dirs = if ($Ndk) { @($Ndk) + @($sdks | ForEach-Object { Join-Path $_ "ndk\$Ndk" }) } else {
        @($env:ANDROID_NDK_HOME, $env:ANDROID_NDK_ROOT) + @($sdks | ForEach-Object { Join-Path $_ 'ndk' } |
            Where-Object { Test-Path -LiteralPath $_ } | ForEach-Object { Get-ChildItem -LiteralPath $_ -Directory } |
            Where-Object { $_.Name -match '^\d+(\.\d+)+$' } | Sort-Object { [version]$_.Name } -Descending | ForEach-Object { $_.FullName })
    }
    $found = $dirs | Where-Object { $_ -and (Test-Path -LiteralPath $_) } |
        Where-Object { Test-Path -LiteralPath (Join-Path $_ 'toolchains\llvm\prebuilt\windows-x86_64\bin\clang.exe') } | Select-Object -First 1
    if (-not $found) { throw 'NDK: no se encuentra. Instálalo en Android Studio (SDK Manager > SDK Tools > NDK) o indica su carpeta con -Ndk.' }
    return $found
}

$llvm = Join-Path (Find-Ndk) 'toolchains\llvm\prebuilt\windows-x86_64'
$bin = Join-Path $llvm 'bin'
$targets = @(
    @{ Triple = 'aarch64-linux-android'; Out = 'app\src\main\jniLibs\arm64-v8a' },
    @{ Triple = 'x86_64-linux-android'; Out = 'native\emulador\x86_64' }
)
foreach ($t in $targets) {
    $out = Join-Path $proj $t.Out
    New-Item -ItemType Directory -Force -Path $out | Out-Null
    $so = Join-Path $out 'libjscjava.so'
    # 16384: hay móviles nuevos con páginas de memoria de 16 KB.
    & (Join-Path $bin 'clang.exe') "--target=$($t.Triple)$minApi" -O2 -Wall -Wextra -Werror -fPIE -pie '-Wl,-z,max-page-size=16384' -s `
        -o $so (Join-Path $PSScriptRoot 'lanzador.c')
    if ($LASTEXITCODE -ne 0) { throw "Falló la compilación para $($t.Triple)" }
    $cxx = Join-Path $out 'libc++_shared.so'
    & (Join-Path $bin 'llvm-strip.exe') -o $cxx (Join-Path $llvm "sysroot\usr\lib\$($t.Triple)\libc++_shared.so")
    if ($LASTEXITCODE -ne 0) { throw 'No se pudo copiar libc++_shared.so del NDK' }
    foreach ($file in $so, $cxx) {
        $loads = & (Join-Path $bin 'llvm-readelf.exe') -lW $file | Where-Object { $_ -match '^\s*LOAD' }
        if (-not $loads -or ($loads | Where-Object { $_ -notmatch '0x(4|10)000\s*$' })) { throw "$file no está alineado a 16 KB" }
    }
    Write-Host ('{0}: {1:N0} bytes, y libc++_shared.so de {2:N0} KB' -f $so, (Get-Item $so).Length, ((Get-Item $cxx).Length / 1KB))
}
