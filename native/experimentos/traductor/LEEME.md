# Traductor de mods: Minecraft con Fabric sobre el Java de Android

Prototipo del 22-12-2026. Resultados y plan en `docs/TRADUCTOR-MODS.md`. No forma parte de la app.

**Idea:** no imita Minecraft. Coge el servidor oficial de Mojang con los mods, lo convierte al formato de Android (DEX) y
lo ejecuta el Java que ya trae el teléfono (ART). No hace falta otra máquina de Java para jugar.

## Qué hace falta (Windows)
- Git Bash, Python 3 y un JDK 25.
- Del SDK de Android: `platform-tools`, `build-tools;36.1.0` y `platforms;android-36.1`.
- [`prebake.jar`](https://github.com/TheLinuxSeal/Prebake/releases) (probado con la v0.1.2) y [`fabric-installer.jar`](https://fabricmc.net/use/server/).
- Un móvil ARM64 con la depuración USB activada. No hace falta root.

## Usar
Cada uno traduce lo suyo: el resultado lleva código de Mojang y no se puede repartir.
```
export JDK25=<jdk 25>  PREBAKE=<prebake.jar>
java -jar fabric-installer.jar server -dir srv -mcversion 26.4.1 -downloadMinecraft   # y copiar los mods en srv/mods
./traducir.sh srv prueba 36                 # nivel de API del móvil: 36 = Android 16, 29 = Android 10 (1-2 min)
EULA=true ./enviar.sh <serie-adb> prueba    # con EULA=true aceptas https://aka.ms/MinecraftEULA
```
Arrancar, con 600 segundos de límite y 512 MB:
```
# Android 16: hay que precompilar antes (12-22 s en un PC)
adb shell sh /data/local/tmp/jstrad/precompilar.sh prueba
adb shell sh /data/local/tmp/jstrad/servidor.sh prueba 600 512m -Xusejit:false

# Android 10: sin precompilar, que va casi el doble de rápido
adb shell sh /data/local/tmp/jstrad/servidor.sh prueba 600 512m
```
El registro queda en `/data/local/tmp/jstrad/prueba/out.log`. Se entra con un Minecraft normal a la IP del móvil, con los
mismos mods si añaden contenido. El servidor queda sin verificar cuentas (`online-mode=false`): solo para la red de casa.

- `bots.py <serie-adb> 25701 3 60` mete 3 jugadores-bot durante 60 s. Necesita `native/emulador/loadbot.exe`, que sale de
  `native/build-soulshale-emulator.ps1`.
- **Con mods que añaden contenido** los bots normales no entran. `espia.py` apunta una vez lo que contesta un Minecraft con el paquete
  puesto y `bots-mods.py` lo repite con los jugadores que se quiera. `medir-mods.py` mide así un servidor ya encendido y pregunta en cada
  muestra cuántos jugadores hay de verdad.
- `medir-movil.py` mide en un teléfono real y aguanta que se suelte el cable; `medir.py`, en emuladores.
- `comparar-java.sh` arranca lo mismo sin traducir. `en-el-movil.sh` hace la traducción entera dentro del teléfono.
  `app-prueba/` lanza el servidor desde una app normal.

## Piezas
| Fichero | Qué hace |
|---|---|
| `Trad.java` | Reescribe las clases: cambia lo que Android no tiene por lo de `src/jsc` |
| `src/jsc` | Sustitutos de Java 25 (zips como carpeta, HTTP, registros, expresiones regulares…) |
| `src-fabric` | Eventos de Fabric sin generar código, de qué jar sale cada clase y los contenedores de Cardinal Components (`Cca.java`) |
| `Estructuras.java` | Pasa a la versión actual los edificios guardados con versiones viejas de Minecraft. Lo llama `traducir.sh` |
| `src-android10` | Lo que además falta por debajo de Android 13 |
| `analisis/` | Censo de mods de Modrinth: qué usan y cuántos parchean Minecraft |
| `analisis/faltan_dex.py` | Compara un paquete ya traducido con el Java de un móvil concreto y dice qué le falta, sin arrancarlo |

## Trampas ya pisadas
- **Edificios de versiones viejas.** Los mods de estructuras los traen guardados con versiones anteriores y el servidor los convierte al
  aparecer cada uno. En un móvil son paradas de decenas de segundos y unos 200 MB más. `Estructuras.java` los deja convertidos.
- **Memoria con paquetes grandes.** De serie, Android limpia cada vez que la memoria crece 2 MB: con 600 MB vivos no hace otra cosa.
  Arrancar con `-Xms400m -XX:HeapMinFree=48m -XX:HeapMaxFree=112m -XX:HeapTargetUtilization=0.85` (y `VM=dalvikvm64`).
- **C2ME** funciona si se le quita, antes de traducir, lo que genera código o es nativo. En `config/c2me.toml`:
  `useDensityFunctionCompiler`, `enableBuiltinDFCIntegrations` y `enabled` de `nativeAcceleration` a `false`, y `threadPoolPriorityPreset` a `"UNSET"`.
- **Traer el mundo hecho.** Crear un mundo nuevo con un paquete de muchos biomas tarda minutos. Mejor generarlo en el PC con Chunky.
- D8 no admite `state::getValue` donde se espera un sí o no, y se cae sin decir por qué: `Trad` mete un método puente.
- Android trae su propio `org.json`, más viejo: si un mod usa la librería, `Trad` le cambia el nombre.
- TypeResolver (GlitchCore) mira por dentro las lambdas, y en Android no hay dónde mirar: `Trad` apunta el tipo al crearlas (`Tipos.java`).
- **Un solo paquete.** Con los mods, el juego y las librerías en zips separados, cada llamada entre ellos da un rodeo:
  66 ms por ciclo en vez de 12.
- **Android 16 sin precompilar se cae** a los ~10 s de entrar jugadores (`Jit thread pool`, `corrupted chunk header`): fallo
  de su compilador al vuelo. Precompilado y con `-Xusejit:false` no pasa. En Android 10 no lo he visto.
- **Una app no puede lanzar `dex2oat`** (SELinux), y en Android 10 `adb` tampoco. En Android 16 sí puede `adb`, y el `.odex`
  sigue valiendo al copiarlo a la carpeta de la app (`dex/oat/<isa>/todo.odex`).
- Si la app abre antes el paquete con un `PathClassLoader`, Android lo apunta como «secondary dex» y
  `cmd package compile -m speed -f --secondary-dex <app>` lo precompila; el proceso hijo (`dalvikvm64`) lo aprovecha. Probado en
  Android 10 con root; sin root esa orden falla por permisos. La precompilación nocturna del sistema está sin comprobar.
- **Un mod que falla al cargar**: pasar primero `faltan_dex.py`. Con Biomes O' Plenty y Enderscape dijo de golpe todo lo que
  faltaba (`java.awt.Color`, `LinkedHashSet.getFirst`…).
- **Memoria en Android 10**: `app_process` no pasa de 512 MB aunque se le pida más. Con `VM=dalvikvm64` llega a 900; más no,
  porque reserva el doble y en un solo bloque. Si se queda corta no da error: el recolector se come la CPU y el servidor se para.
- Precompilar en Android 10 se puede, con una copia del `dex2oat` de la imagen oficial de Android 10 (el del sistema no deja
  usarlo), y tarda 1 minuto. Pero va peor: 72 ms por ciclo frente a 40.
- Con mods de contenido, los bots no entran: hace falta un Minecraft de verdad con los mismos mods.
- El zip del código tiene que ser de **solo lectura** y las rutas, `/data/data/...` (no `/data/user/0/...`).
- Dentro del proceso de la app las rutas relativas van a `/`: lanzarlo como **proceso hijo**, igual que Soulshale.
- Un mixin puede añadir campos a un `record`, y D8 no lo admite: `Trad` lo convierte en clase normal.
- No separar la memoria de fichero de la propia engaña: el código precompilado son ~150 MB que Android puede soltar.

## Licencias
`src-fabric/jsc/Bucle.java` sale de Prebake (Apache-2.0, © 2026 TheLinuxSeal; el texto de la licencia es el mismo que el de
`app/src/main/assets/licenses/SOULSHALE-LICENSE.txt`). `Trad` copia del JDK `jdk.zipfs` y algunas interfaces (GPLv2 con
Classpath Exception): para una versión publicada, escribirlas de cero. **Nunca repartir lo traducido**: lleva código de
Mojang y de los mods. `trabajo/` está en `.gitignore`.
