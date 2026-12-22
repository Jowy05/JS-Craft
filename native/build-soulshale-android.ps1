<#
.SYNOPSIS
Compila el motor Soulshale para Android ARM64 y lo copia en app\src\main\jniLibs\arm64-v8a\libsoulshale.so.

.DESCRIPTION
Busca solo el NDK, CMake con Ninja, el JDK y Rust. Si falta algo, dice qué es y cómo instalarlo, sin compilar nada.
Lo que se pasa como parámetro manda sobre lo que encuentre.
Con -Plugins compila los cuatro plugins oficiales (voz, terreno lejano, tabulador y recorte) en vez del motor.

.PARAMETER AndroidSdk
Carpeta del SDK de Android. Si no se pasa: ANDROID_HOME, ANDROID_SDK_ROOT, local.properties y %LOCALAPPDATA%\Android\Sdk.

.PARAMETER Ndk
Versión instalada en el SDK (27.2.12479018) o carpeta del NDK. Si no se pasa: ANDROID_NDK_HOME, ANDROID_NDK_ROOT y la
versión más nueva del SDK.

.PARAMETER CMake
Versión instalada en el SDK (3.22.1) o carpeta bin con cmake.exe. Si no se pasa: la más nueva del SDK y la del PATH.

.PARAMETER JavaHome
Carpeta de un JDK 21 o superior. Si no se pasa: JAVA_HOME, el del PATH y las carpetas habituales.

.PARAMETER RustToolchain
Toolchain de rustup. Si no se pasa: la estable gnullvm o la estable msvc, la primera que tenga enlazador.

.PARAMETER Plugins
Compila los plugins oficiales en vez del motor. Baja a native\plugins el código que fija plugins.lock, los enlaza con el
SDK de native\soulshale (con su parche de Android) y deja las bibliotecas en jniLibs y sus plugin.toml en assets\plugins.

.PARAMETER Soulshale
Carpeta con el código del motor. Si no se pasa: native\soulshale.

.PARAMETER TargetDir
Carpeta para lo que genera cargo. Si no se pasa: target, dentro del código. Pon una ruta corta si Windows se queja de
rutas demasiado largas.

.PARAMETER Comprobar
Solo enseña qué herramientas usaría, sin compilar.

.EXAMPLE
powershell -NoProfile -ExecutionPolicy Bypass -File native/build-soulshale-android.ps1 -Ndk 27.2.12479018 -CMake 3.22.1

.EXAMPLE
powershell -NoProfile -ExecutionPolicy Bypass -File native/build-soulshale-android.ps1 -Plugins
#>
[CmdletBinding()]
param(
    [string]$AndroidSdk,
    [string]$Ndk,
    [string]$CMake,
    [string]$JavaHome,
    [string]$RustToolchain,
    [switch]$Plugins,
    [string]$Soulshale,
    [string]$TargetDir,
    [switch]$Comprobar
)

# Este archivo lleva BOM: sin él, Windows PowerShell 5.1 estropea las tildes de los mensajes.
$ErrorActionPreference = 'Stop'
$proj = Split-Path -Parent $PSScriptRoot
$soulshaleDir = if ($Soulshale) { $Soulshale } else { Join-Path $proj 'native\soulshale' }
$target = 'aarch64-linux-android'
$clang = 'aarch64-linux-android29-clang'
$minJdk = 21
$problems = New-Object System.Collections.Generic.List[string]

function Test-File([string]$dir, [string]$rel) {
    # Primero la carpeta: Join-Path falla si la unidad ya no existe.
    if (-not $dir -or -not (Test-Path -LiteralPath $dir -PathType Container)) { return $false }
    return Test-Path -LiteralPath (Join-Path $dir $rel) -PathType Leaf
}

# Subcarpetas con nombre de versión, de la más nueva a la más vieja.
function Get-VersionDir([string]$dir) {
    if (-not $dir -or -not (Test-Path -LiteralPath $dir)) { return }
    Get-ChildItem -LiteralPath $dir -Directory | Where-Object { $_.Name -match '^\d+(\.\d+){1,3}$' } |
        Sort-Object { [version]$_.Name } -Descending | ForEach-Object { $_.FullName }
}

# Carpeta del programa si está en el PATH.
function Get-PathDir([string]$name) {
    $cmd = Get-Command $name -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($cmd) { return Split-Path -Parent $cmd.Source }
}

function Find-Sdk {
    if ($AndroidSdk) {
        if (Test-Path -LiteralPath $AndroidSdk -PathType Container) { return (Resolve-Path -LiteralPath $AndroidSdk).ProviderPath }
        $problems.Add("SDK de Android: no existe la carpeta '$AndroidSdk' (-AndroidSdk).")
        return
    }
    $candidates = @($env:ANDROID_HOME, $env:ANDROID_SDK_ROOT)
    $props = Join-Path $proj 'local.properties'
    if (Test-Path -LiteralPath $props) {
        $line = Get-Content -LiteralPath $props | Where-Object { $_ -match '^\s*sdk\.dir\s*=' } | Select-Object -First 1
        # En un .properties, C:\Users se escribe C\:\\Users.
        if ($line) { $candidates += ($line -replace '^[^=]*=\s*', '').Trim() -replace '\\(.)', '$1' }
    }
    if ($env:LOCALAPPDATA) { $candidates += Join-Path $env:LOCALAPPDATA 'Android\Sdk' }
    # Sin SDK no se para aquí: el NDK y CMake pueden estar en otro sitio.
    $candidates | Where-Object { $_ -and (Test-Path -LiteralPath $_ -PathType Container) } | Select-Object -First 1
}

function Find-Ndk([string]$sdk) {
    $rel = "toolchains\llvm\prebuilt\windows-x86_64\bin\$clang.cmd"
    if ($Ndk) {
        $dir = $Ndk
        if ($Ndk -match '^\d+(\.\d+)+$' -and $sdk) { $dir = Join-Path $sdk "ndk\$Ndk" }
        if (Test-File $dir $rel) { return (Resolve-Path -LiteralPath $dir).ProviderPath }
        $problems.Add("NDK: '$Ndk' (-Ndk) no es una versión instalada en el SDK ni la carpeta de un NDK para Windows con $clang.")
        return
    }
    $candidates = @($env:ANDROID_NDK_HOME, $env:ANDROID_NDK_ROOT)
    if ($sdk) { $candidates += @(Get-VersionDir (Join-Path $sdk 'ndk')) }
    $found = $candidates | Where-Object { Test-File $_ $rel } | Select-Object -First 1
    if ($found) { return $found }
    $problems.Add('NDK: no se encuentra. Instálalo en Android Studio (SDK Manager > SDK Tools > NDK) o indica su carpeta con -Ndk.')
}

function Find-CMake([string]$sdk) {
    $ninjaDir = Get-PathDir 'ninja'
    if ($CMake) {
        $dir = $CMake
        if ($CMake -match '^\d+(\.\d+)+$' -and $sdk) { $dir = Join-Path $sdk "cmake\$CMake\bin" }
        if (-not (Test-File $dir 'cmake.exe')) {
            $problems.Add("CMake: '$CMake' (-CMake) no es una versión instalada en el SDK ni una carpeta bin con cmake.exe.")
            return
        }
        if ((Test-File $dir 'ninja.exe') -or $ninjaDir) { return (Resolve-Path -LiteralPath $dir).ProviderPath }
        $problems.Add("Ninja: no está junto al CMake de '$CMake' ni en el PATH. El CMake del SDK de Android ya lo trae.")
        return
    }
    $candidates = @()
    if ($sdk) { $candidates += @(Get-VersionDir (Join-Path $sdk 'cmake') | ForEach-Object { Join-Path $_ 'bin' }) }
    $candidates += Get-PathDir 'cmake'
    $found = $candidates | Where-Object { (Test-File $_ 'cmake.exe') -and ((Test-File $_ 'ninja.exe') -or $ninjaDir) } |
        Select-Object -First 1
    if ($found) { return $found }
    $problems.Add('CMake con Ninja: no se encuentra. Instálalo en Android Studio (SDK Manager > SDK Tools > CMake) o indica su carpeta bin con -CMake.')
}

# Versión mayor de un JDK, o 0 si la carpeta no es un JDK.
function Get-JdkMajor([string]$dir) {
    if (-not (Test-File $dir 'bin\javac.exe') -or -not (Test-File $dir 'release')) { return 0 }
    $text = [IO.File]::ReadAllText((Join-Path $dir 'release'))
    if ($text -match 'JAVA_VERSION="(?:1\.)?(\d+)') { return [int]$Matches[1] }
    return 0
}

function Find-Jdk {
    if ($JavaHome) {
        if ((Get-JdkMajor $JavaHome) -ge $minJdk) { return (Resolve-Path -LiteralPath $JavaHome).ProviderPath }
        $problems.Add("JDK: '$JavaHome' (-JavaHome) no es la carpeta de un JDK $minJdk o superior.")
        return
    }
    $candidates = @($env:JAVA_HOME)
    $javacDir = Get-PathDir 'javac'
    if ($javacDir) { $candidates += Split-Path -Parent $javacDir }
    $found = $candidates | Where-Object { (Get-JdkMajor $_) -ge $minJdk } | Select-Object -First 1
    if ($found) { return $found }

    $roots = @()
    if ($env:ProgramFiles) {
        $roots += 'Java', 'Eclipse Adoptium', 'Microsoft', 'Amazon Corretto', 'Zulu', 'BellSoft' |
            ForEach-Object { Join-Path $env:ProgramFiles $_ }
    }
    if ($env:USERPROFILE) { $roots += Join-Path $env:USERPROFILE '.jdks' }
    $dirs = @($roots | Where-Object { Test-Path -LiteralPath $_ } |
        ForEach-Object { Get-ChildItem -LiteralPath $_ -Directory } | ForEach-Object { $_.FullName })
    if ($env:ProgramFiles) { $dirs += Join-Path $env:ProgramFiles 'Android\Android Studio\jbr' }
    # La más cercana a la 21, que es la que se ha probado.
    $found = $dirs | Where-Object { (Get-JdkMajor $_) -ge $minJdk } | Sort-Object { Get-JdkMajor $_ } | Select-Object -First 1
    if ($found) { return $found }
    $problems.Add("JDK: no se encuentra ninguno de la versión $minJdk o superior. Instálalo (winget install EclipseAdoptium.Temurin.21.JDK) o indica su carpeta con -JavaHome.")
}

# Rust compila para Windows sus programas auxiliares: cada toolchain necesita su propio enlazador.
function Test-Linker([string]$toolchain) {
    if ($toolchain -like '*-gnullvm') {
        $arch = if ($toolchain -like '*aarch64*') { 'aarch64' } else { 'x86_64' }
        return [bool](Get-PathDir "$arch-w64-mingw32-clang")
    }
    if ($toolchain -like '*-msvc') {
        if (Get-PathDir 'cl') { return $true }
        $pf86 = ${env:ProgramFiles(x86)}
        if (-not (Test-File $pf86 'Microsoft Visual Studio\Installer\vswhere.exe')) { return $false }
        $vswhere = Join-Path $pf86 'Microsoft Visual Studio\Installer\vswhere.exe'
        return [bool](& $vswhere -products '*' -latest -property installationPath -requiresAny -requires `
            Microsoft.VisualStudio.Component.VC.Tools.x86.x64 Microsoft.VisualStudio.Component.VC.Tools.ARM64)
    }
    return $true
}

function Find-Rust {
    if (-not (Get-PathDir 'rustup') -and $env:USERPROFILE) {
        # Recién instalado, rustup aún no está en el PATH de las ventanas que ya estaban abiertas.
        $cargoBin = Join-Path $env:USERPROFILE '.cargo\bin'
        if (Test-File $cargoBin 'rustup.exe') { $env:PATH = $cargoBin + [IO.Path]::PathSeparator + $env:PATH }
    }
    if (-not (Get-PathDir 'rustup') -or -not (Get-PathDir 'cargo')) {
        $problems.Add('Rust: no se encuentran rustup y cargo. Instálalos desde https://rustup.rs')
        return
    }
    $installed = @(& rustup toolchain list | ForEach-Object { ($_ -split '\s+')[0] })
    if ($RustToolchain) {
        $chosen = $installed | Where-Object { $_ -eq $RustToolchain -or $_ -like "$RustToolchain-*" } | Select-Object -First 1
        if (-not $chosen) {
            $problems.Add("Rust: la toolchain '$RustToolchain' (-RustToolchain) no está instalada. Instálala con: rustup toolchain install $RustToolchain")
            return
        }
        if (-not (Test-Linker $chosen)) { Write-Warning "No se encuentra el enlazador de $chosen. Se intenta igualmente." }
    } else {
        $stable = @($installed | Where-Object { $_ -like 'stable-*-windows-gnullvm' }) +
            @($installed | Where-Object { $_ -like 'stable-*-windows-msvc' })
        if (-not $stable) {
            $problems.Add('Rust: falta una toolchain estable. Instálala con: rustup toolchain install stable-x86_64-pc-windows-msvc (o stable-x86_64-pc-windows-gnullvm)')
            return
        }
        $chosen = $stable | Where-Object { Test-Linker $_ } | Select-Object -First 1
        if (-not $chosen) {
            $problems.Add("Enlazador de Rust: no se encuentra el de $($stable -join ' ni el de '). Para msvc, instala Visual Studio Build Tools con 'Desarrollo para el escritorio con C++'; para gnullvm, winget install MartinStorsjo.LLVM-MinGW.UCRT")
            return
        }
    }
    if (@(& rustup target list --installed --toolchain $chosen) -notcontains $target) {
        $problems.Add("Rust: a $chosen le falta Android ARM64. Añádelo con: rustup target add $target --toolchain $chosen")
        return
    }
    return $chosen
}

function Test-Source {
    $file = Join-Path $soulshaleDir 'crates\soulshale-abi\src\target.rs'
    if (-not (Test-File $soulshaleDir 'Cargo.toml')) {
        $problems.Add('Soulshale: falta su código en native\soulshale. En el README están las órdenes para bajarlo.')
    } elseif (-not (Test-Path -LiteralPath $file) -or -not [IO.File]::ReadAllText($file).Contains($target)) {
        $problems.Add('Soulshale: falta aplicar el parche de Android. Hazlo con: git -C native/soulshale apply ../android-port.patch')
    }
    if ($Plugins -and -not (Get-PathDir 'git')) {
        $problems.Add('Git: no se encuentra y hace falta para bajar los plugins. Instálalo con: winget install Git.Git')
    }
}

# Compila los plugins oficiales y los deja donde los busca la app.
function Build-Plugins {
    $srcRoot = Join-Path $proj 'native\plugins'
    $outDir = if ($TargetDir) { $TargetDir } else { Join-Path $srcRoot 'target' }
    $libs = Join-Path $proj 'app\src\main\jniLibs\arm64-v8a'
    $assets = Join-Path $proj 'app\src\main\assets\plugins'
    New-Item -ItemType Directory -Force -Path $srcRoot, $outDir, $libs, $assets | Out-Null

    # Cada plugin fija el SDK a un commit de Soulshale que no conoce Android: se usa el del motor, ya parcheado.
    $sdk = (Resolve-Path -LiteralPath $soulshaleDir).ProviderPath -replace '\\', '/'
    $patch = Join-Path $outDir 'sdk-del-motor.toml'
    $lines = @('[patch."https://github.com/hthoene/soulshale"]')
    foreach ($crate in 'soulshale-plugin', 'soulshale-nbt', 'soulshale-protocol') { $lines += "$crate = { path = '$sdk/crates/$crate' }" }
    $lines += "microbench = { path = '$sdk/tools/microbench' }"
    [IO.File]::WriteAllLines($patch, $lines)

    $lock = Get-Content -Raw -LiteralPath (Join-Path $soulshaleDir 'plugins.lock') | ConvertFrom-Json
    foreach ($name in 'voice', 'distant', 'tablist', 'trim') {
        $pin = $lock.$name
        $dir = Join-Path $srcRoot $name
        if (-not (Test-Path -LiteralPath (Join-Path $dir '.git'))) { git init -q $dir }
        $head = if (Test-File $dir 'Cargo.toml') { git -C $dir rev-parse HEAD }
        if ($head -ne $pin.rev) {
            git -C $dir fetch -q --depth 1 $pin.repo $pin.rev
            if ($LASTEXITCODE -ne 0) { throw "No se pudo bajar el plugin $name de $($pin.repo)" }
            # --force: compilar cambia su Cargo.lock.
            git -C $dir checkout -q --force --detach $pin.rev
            if ($LASTEXITCODE -ne 0) { throw "No se pudo preparar el código del plugin $name" }
        }
        Push-Location $dir
        try {
            cargo "+$toolchain" build --release --lib --target $target --target-dir $outDir --config $patch
            if ($LASTEXITCODE -ne 0) { throw "Falló la compilación del plugin $name (cargo terminó con el código $LASTEXITCODE)" }
        } finally {
            Pop-Location
        }
        $file = "libsoulshale_$name.so"
        Copy-Item (Join-Path $outDir "$target\release\$file") (Join-Path $libs $file) -Force
        Copy-Item (Join-Path $dir 'plugin.toml') (Join-Path $assets "soulshale-$name.toml") -Force
        $sizeKb = [math]::Round((Get-Item (Join-Path $libs $file)).Length / 1KB)
        Write-Host "Plugin copiado en $(Join-Path $libs $file) ($sizeKb KB)"
    }
}

Test-Source
$sdkDir = Find-Sdk
$ndkDir = Find-Ndk $sdkDir
$cmakeBin = Find-CMake $sdkDir
$jdkDir = Find-Jdk
$toolchain = Find-Rust

Write-Host 'Herramientas:'
foreach ($tool in @(('NDK', $ndkDir), ('CMake', $cmakeBin), ('JDK', $jdkDir), ('Rust', $toolchain))) {
    $value = if ($tool[1]) { $tool[1] } else { 'no disponible' }
    Write-Host ('  {0,-6} {1}' -f $tool[0], $value)
}
if ($problems.Count) {
    Write-Host "`nNo se puede compilar:" -ForegroundColor Red
    foreach ($problem in $problems) { Write-Host "  - $problem" -ForegroundColor Red }
    exit 1
}
if ($Comprobar) {
    Write-Host "`nEstá todo. Para compilar, repite la orden sin -Comprobar."
    exit 0
}

$ndkBin = Join-Path $ndkDir 'toolchains\llvm\prebuilt\windows-x86_64\bin'
$env:PATH = ($cmakeBin, $ndkBin, $env:PATH) -join [IO.Path]::PathSeparator
$env:ANDROID_NDK_HOME = $ndkDir
$env:ANDROID_NDK_ROOT = $ndkDir
$env:CC_aarch64_linux_android = Join-Path $ndkBin "$clang.cmd"
$env:CXX_aarch64_linux_android = Join-Path $ndkBin "$clang++.cmd"
$env:AR_aarch64_linux_android = Join-Path $ndkBin 'llvm-ar.exe'
$env:RANLIB_aarch64_linux_android = Join-Path $ndkBin 'llvm-ranlib.exe'
$env:CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER = Join-Path $ndkBin "$clang.cmd"
$env:CARGO_TARGET_AARCH64_LINUX_ANDROID_AR = Join-Path $ndkBin 'llvm-ar.exe'
$env:CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS = '-C link-arg=-Wl,-z,max-page-size=16384'
$env:CMAKE_GENERATOR = 'Ninja'
$env:JAVA_HOME = $jdkDir

if ($Plugins) {
    Build-Plugins
    exit 0
}

$env:CARGO_PROFILE_RELEASE_LTO = 'thin'
$env:CARGO_PROFILE_RELEASE_CODEGEN_UNITS = '8'
if (-not $TargetDir) { $TargetDir = Join-Path $soulshaleDir 'target' }
Push-Location $soulshaleDir
try {
    cargo "+$toolchain" build --release --target $target --target-dir $TargetDir --features release-allocator --bin soulshale
    if ($LASTEXITCODE -ne 0) { throw "Falló la compilación del motor (cargo terminó con el código $LASTEXITCODE)" }
} finally {
    Pop-Location
}

$src = Join-Path $TargetDir "$target\release\soulshale"
$dst = Join-Path $proj 'app\src\main\jniLibs\arm64-v8a\libsoulshale.so'
New-Item -ItemType Directory -Force -Path (Split-Path -Parent $dst) | Out-Null
Copy-Item $src $dst -Force
$sizeMb = [math]::Round((Get-Item $dst).Length / 1MB, 2)
Write-Host "Motor copiado en $dst ($sizeMb MB)"
