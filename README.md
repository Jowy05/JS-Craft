<img src="app/src/main/res/mipmap-xxxhdpi/ic_launcher.png" width="96" alt="">

# JS-Craft

**Un servidor de Minecraft en un móvil Android.** La app crea el servidor, lo enciende y lo administra. Tus amigos pueden entrar desde fuera de casa sin que abras puertos en el router.

El servidor es [Soulshale](https://github.com/hthoene/soulshale), escrito en Rust y compatible con Minecraft 26.4.1.

**Estado: beta (0.6.2).** Está probada en un Redmi Note 8T con Android 10 y en emuladores con Android 10 y 16.

## Descargarla

**[Descargar la última versión](https://github.com/Jowy05/JS-Craft/releases/latest)** (28 MB). Necesita Android 10 o más nuevo y un móvil ARM de 64 bits.

1. Descarga el archivo `.apk` en el móvil y ábrelo. Si Android pide permiso para instalar apps desde el navegador, acéptalo.
2. Abre JS-Craft, crea un servidor y enciéndelo.
3. Pasa a tus amigos la dirección que aparece en pantalla.

También puedes [compilarla tú](#compilarla).

## Qué rinde

![Un Redmi Note 8T mantiene 20 TPS con 10 jugadores sin mods. Con 12 mods ligeros, 20 TPS con 8 jugadores y 15 con 10. Con 270 mods, de 14 a 8 TPS.](docs/img/limites.png)

- **Sin mods, 20 TPS (el máximo) con 10 jugadores y 666 MB de RAM** en un Redmi Note 8T, un móvil de 4 GB. La batería no pasó de 30 °C. Son pruebas de un minuto: con partidas largas gastará más.
- **Frente al servidor oficial** con 10 jugadores en el mismo PC, el motor gasta 3 veces menos RAM y 5 veces menos procesador. Vacío, 14 veces menos RAM.
- Las filas con mods son de un [prototipo aparte](docs/TRADUCTOR-MODS.md): la app todavía no carga mods.
- ¿Lo has medido en otro móvil? [Así se añade a la gráfica](tools/grafica/LEEME.md).

## Qué puedes hacer

- Crear servidores vanilla o con datapacks de Modrinth, clonarlos, importar mundos y hacer copias de seguridad, también en una carpeta fuera de la app.
- Administrar jugadores, lista blanca, operadores, baneos y reglas desde la app o desde un panel web en tu Wi-Fi, protegido con PIN.
- Ver en directo los TPS, la RAM, la temperatura, la batería y el gasto eléctrico.
- Dejar el móvil encendido día y noche: apagado limpio con poca batería, protección por temperatura, modo noche y modo kiosco.

No carga mods de Fabric, Forge ni NeoForge. Hay un prototipo aparte que ejecuta mods de Fabric: [qué se puede hacer y qué falta](docs/TRADUCTOR-MODS.md).

## ¿Puedo usarla, copiarla o cambiarla?

Sí. Puedes usar JS-Craft, hacer forks, cambiar el código y compartirlo, **siempre que dejes el aviso de autoría y la licencia**. Lo que **no se puede es venderla** ni usarla para ganar dinero. Así lo dice la licencia [PolyForm Noncommercial 1.0.0](LICENSE).

## Compilarla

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

# 2. La app. Sale en app/build/outputs/apk/release/
$env:JAVA_HOME = 'C:\Program Files\Java\jdk-21'
.\gradlew.bat assembleRelease
```

- Sin el paso 1 la app también compila, pero ningún servidor arranca.
- Para ver qué herramientas usaría el guion del motor sin compilar, añade `-Comprobar`. Para elegirlas tú: `-AndroidSdk`, `-Ndk`, `-CMake`, `-JavaHome` y `-RustToolchain`. `-Ndk` y `-CMake` aceptan una versión instalada (`-Ndk 27.2.12479018`) o una carpeta.
- El guion del emulador (`native/build-soulshale-emulator.ps1`), que solo hace falta para las pruebas en vivo, sigue pidiendo versiones y rutas fijas: NDK 28.2.13676358, CMake 4.4.5, JDK en `C:\Program Files\Java\jdk-21` y Rust con LLVM-MinGW.
- La APK se firma con tu propia clave: créala una vez siguiendo [docs/FIRMA.md](docs/FIRMA.md). Sin clave sale sin firmar y no se puede instalar; para probar, usa `.\gradlew.bat assembleDebug`.
- **Si ya tenías la app con otra firma, no la desinstales sin leer antes [cómo salvar tus mundos](docs/FIRMA.md#si-ya-tienes-la-app-instalada).**
- Las pruebas unitarias se pasan con `.\gradlew.bat testDebugUnitTest`. Las que encienden el motor y meten jugadores-bot están en [tools/pruebas-en-vivo](tools/pruebas-en-vivo/LEEME.md).
- Cada pull request y cada cambio en `master` pasan solos los tests, Lint y la compilación en GitHub Actions. La APK que sale de ahí va **sin motor**: sirve para comprobar que compila, no para jugar.

## Qué hay en cada carpeta

| Carpeta | Qué hay |
|---|---|
| `app/` | La app, en Kotlin y con las vistas nativas de Android: sin Compose ni AndroidX, para gastar poca RAM |
| `native/` | El parche que adapta Soulshale a Android y los guiones que lo compilan |
| `native/experimentos/` | El prototipo para mods de Fabric. No forma parte de la app |
| `tools/pruebas-en-vivo/` | Las pruebas con el motor encendido |
| `tools/grafica/` | La gráfica de arriba y cómo añadirle otro aparato |
| `docs/ESTADO.md` | Qué cambió en cada versión, las medidas y lo que falta |

## Código de otros

Estas partes conservan su propia licencia:

- **Soulshale** (Apache-2.0, © 2026 Hannes Thöne): el motor y el código suyo que aparece en `native/android-port.patch`. [Licencia](app/src/main/assets/licenses/SOULSHALE-LICENSE.txt) y [avisos](app/src/main/assets/licenses/SOULSHALE-NOTICE.txt).
- **Feather** (MIT, © 2013-2023 Cole Bemis): varios iconos. [Licencia](app/src/main/assets/licenses/FEATHER-LICENSE.txt).
- **Prebake** (Apache-2.0, © 2026 TheLinuxSeal): un fichero del prototipo de mods, `Bucle.java`.
- **Jersey 20** (SIL Open Font License 1.1, © 2023 The Soft Type Project Authors): la letra de la gráfica. [Licencia](tools/grafica/letra-jersey-20-OFL.txt).
- **Gradle Wrapper** (Apache-2.0): `gradlew`, `gradlew.bat` y `gradle/wrapper/`.

JS-Craft no es un producto oficial de Minecraft. Mojang y Microsoft no lo han aprobado ni tienen relación con él. Para crear un servidor hay que aceptar el [EULA de Minecraft](https://aka.ms/MinecraftEULA).
