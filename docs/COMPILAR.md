# Compilar JS-Craft

Para usar la app no hace falta nada de esto: [descarga la APK](https://github.com/Jowy05/JS-Craft/releases/latest).

El motor se compila en Windows. El guion busca solo estas herramientas y, si falta alguna, dice cuál es y cómo instalarla:

| Qué | Cuál |
|---|---|
| JDK | 21. El motor también acepta uno más nuevo |
| Android SDK | Plataforma 34, NDK y CMake, desde el SDK Manager de Android Studio. Probado con NDK 27.2.12479018 y CMake 3.22.1, y con NDK 28.2.13676358 y CMake 4.4.5. Gradle lo encuentra con `ANDROID_HOME` o `local.properties` |
| Rust estable | Con uno de estos dos enlazadores:<br>**MSVC**: Visual Studio Build Tools, con «Desarrollo para el escritorio con C++», y `rustup toolchain install stable-x86_64-pc-windows-msvc`<br>**LLVM-MinGW**: `winget install MartinStorsjo.LLVM-MinGW.UCRT` y `rustup toolchain install stable-x86_64-pc-windows-gnullvm` |
| Rust para Android | `rustup target add aarch64-linux-android --toolchain <la toolchain de arriba>` |

```powershell
git clone https://github.com/Jowy05/JS-Craft.git
cd JS-Craft

# 1. El motor. No va en el repositorio y solo hay que compilarlo la primera vez
git clone https://github.com/hthoene/soulshale.git native/soulshale
git -C native/soulshale checkout aacfa73
git -C native/soulshale apply ../android-port.patch
powershell -NoProfile -ExecutionPolicy Bypass -File native/build-soulshale-android.ps1

# 2. El lanzador de Java de los servidores con mods. Tarda unos segundos y solo usa el NDK
powershell -NoProfile -ExecutionPolicy Bypass -File native/lanzador-java/compilar.ps1

# 3. La app. Sale en app/build/outputs/apk/release/
$env:JAVA_HOME = 'C:\Program Files\Java\jdk-21'
.\gradlew.bat assembleRelease
```

- Sin el paso 1 la app también compila, pero ningún servidor arranca. Sin el 2, no arrancan los servidores con mods.
- Para ver qué herramientas usaría el guion del motor sin compilar, añade `-Comprobar`. Para elegirlas tú: `-AndroidSdk`, `-Ndk`, `-CMake`, `-JavaHome` y `-RustToolchain`. `-Ndk` y `-CMake` aceptan una versión instalada (`-Ndk 27.2.12479018`) o una carpeta.
- El guion del emulador (`native/build-soulshale-emulator.ps1`), que solo hace falta para las pruebas en vivo, sigue pidiendo versiones y rutas fijas: NDK 28.2.13676358, CMake 4.4.5, JDK en `C:\Program Files\Java\jdk-21` y Rust con LLVM-MinGW.
- La APK se firma con tu propia clave: créala una vez siguiendo [docs/FIRMA.md](FIRMA.md). Sin clave sale sin firmar y no se puede instalar; para probar, usa `.\gradlew.bat assembleDebug`.
- **Si ya tenías la app con otra firma, no la desinstales sin leer antes [cómo salvar tus mundos](FIRMA.md#si-ya-tienes-la-app-instalada).**
- Las pruebas unitarias se pasan con `.\gradlew.bat testDebugUnitTest`. Las que encienden el motor y meten jugadores-bot están en [tools/pruebas-en-vivo](../tools/pruebas-en-vivo/LEEME.md).
- Cada pull request y cada cambio en `master` pasan solos los tests, Lint y la compilación en GitHub Actions. La APK que sale de ahí va **sin motor**: sirve para comprobar que compila, no para jugar.
