# Traductor de mods: Minecraft con Fabric sobre el Java de Android

Prototipo del 22-12-2026. Resultados y plan en `docs/TRADUCTOR-MODS.md`. No forma parte de la app.

**Idea:** no imita Minecraft. Coge el servidor oficial de Mojang con los mods, lo convierte al formato de Android (DEX) y
lo ejecuta el Java que ya trae el teléfono (ART). No hace falta otra máquina de Java para jugar.

## Usar
```
export JDK25=<jdk 25>  PREBAKE=<prebake.jar>          # https://github.com/TheLinuxSeal/Prebake (Apache-2.0)
java -jar fabric-installer.jar server -dir srv -mcversion 26.4.1 -downloadMinecraft   # y copiar los mods en srv/mods
./traducir.sh srv prueba 36                            # 36 = Android 16, 29 = Android 10 (1-2 min)
EULA=true ./enviar.sh <serie-adb> prueba
adb shell sh /data/local/tmp/jstrad/precompilar.sh prueba            # 12-22 s; imprescindible en Android 16
adb shell sh /data/local/tmp/jstrad/servidor.sh prueba 600 512m -Xusejit:false
python bots.py <serie-adb> 25701 3 60                  # 3 jugadores-bot (native/emulador/loadbot.exe)
```
`medir.py` compara RAM, CPU y ms por ciclo. `comparar-java.sh` arranca lo mismo sin traducir. `en-el-movil.sh` hace la
traducción entera dentro del teléfono. `app-prueba/` lanza el servidor desde una app normal.

En este PC, `trabajo/` guarda ya traducidos los 12 mods de las pruebas (`prueba29` y `prueba36`), listos para un móvil:
`EULA=true ./enviar.sh <serie-adb> prueba29` y después `servidor.sh prueba29 600 512m`. Vale para ARM64 sin rehacer nada.

## Piezas
| Fichero | Qué hace |
|---|---|
| `Trad.java` | Reescribe las clases: cambia lo que Android no tiene por lo de `src/jsc` |
| `src/jsc` | Sustitutos de Java 25 (zips como carpeta, HTTP, registros, expresiones regulares…) |
| `src-fabric` | Eventos de Fabric sin generar código, y de qué jar sale cada clase |
| `src-android10` | Lo que además falta por debajo de Android 13 |
| `analisis/` | Censo de mods de Modrinth: qué usan y cuántos parchean Minecraft |

## Trampas ya pisadas
- **Un solo paquete.** Con los mods, el juego y las librerías en zips separados, cada llamada entre ellos da un rodeo:
  66 ms por ciclo en vez de 12.
- **Android 16 sin precompilar se cae** a los ~10 s de entrar jugadores (`Jit thread pool`, `corrupted chunk header`): fallo
  de su compilador al vuelo. Precompilado y con `-Xusejit:false` no pasa. En Android 10 no lo he visto.
- **Una app no puede lanzar `dex2oat`** (SELinux), y en Android 10 `adb` tampoco. En Android 16 sí puede `adb`, y el `.odex`
  sigue valiendo al copiarlo a la carpeta de la app (`dex/oat/<isa>/todo.odex`).
- Si la app abre antes el paquete con un `PathClassLoader`, Android lo apunta como «secondary dex» y
  `cmd package compile -m speed -f --secondary-dex <app>` lo precompila; el proceso hijo (`dalvikvm64`) lo aprovecha. Probado en
  Android 10 con root; sin root esa orden falla por permisos. La precompilación nocturna del sistema está sin comprobar.
- El zip del código tiene que ser de **solo lectura** y las rutas, `/data/data/...` (no `/data/user/0/...`).
- Dentro del proceso de la app las rutas relativas van a `/`: lanzarlo como **proceso hijo**, igual que Soulshale.
- Un mixin puede añadir campos a un `record`, y D8 no lo admite: `Trad` lo convierte en clase normal.
- No separar la memoria de fichero de la propia engaña: el código precompilado son ~150 MB que Android puede soltar.

## Licencias
`src-fabric/jsc/Bucle.java` sale de Prebake (Apache-2.0, © 2026 TheLinuxSeal; el texto de la licencia es el mismo que el de
`app/src/main/assets/licenses/SOULSHALE-LICENSE.txt`). `Trad` copia del JDK `jdk.zipfs` y algunas interfaces (GPLv2 con
Classpath Exception): para una versión publicada, escribirlas de cero. **Nunca repartir lo traducido**: lleva código de
Mojang y de los mods. `trabajo/` está en `.gitignore`.
