# Servidor Fabric: qué falta para arrancarlo en un móvil

*22-12-2026. Pensado para un Galaxy S25+ (Snapdragon 8 Elite, 11 GB de RAM útiles, Android 17). Las medidas son las de
[`SOPORTE-MODS.md`](SOPORTE-MODS.md) y [`TRADUCTOR-MODS.md`](TRADUCTOR-MODS.md): Android virtual en un PC. Lo que sigue se escribió antes de ver la PR #8.***

> **Novedad (PR #8, de Joel):** la vía traducida ya funciona en un móvil real, un Redmi Note 8T con Android 10: 12 mods ligeros y
> 3 jugadores con 342 MB y 40 ms por ciclo. En Android 16 y posteriores sigue haciendo falta precompilar por `adb`. Java dentro de la
> app no se ha probado en ningún móvil. Antes de elegir hay que medir las dos en el S25+.

## En corto
- **Recomendación para el S25+: Java 25 dentro de la app.** La traducción, después y para móviles con poca RAM.
- Hecho: buscar mods, resolver dependencias, instalarlos y saber qué archivos necesita el servidor (`core/mods/`). Sirve para las dos vías.
- Falta: un Java para Android que se pueda repartir, la parte de la app que lo lanza y **probarlo en el móvil**.

## Las dos vías
Mismos 12 mods y 3 jugadores en Android 16 virtual:

| | Java 25 en la app | Traducido al formato de Android |
|---|---|---|
| RAM | 816 MB (633 apretando) | **425 MB** |
| Tiempo por ciclo (límite 50 ms) | **4 ms** | 11 ms |
| CPU | **20 %** | 61 % |
| Arranque | 18 s | 6 s, ya precompilado |
| Antes del primer arranque | Descargar Java (160 MB) | Descargar **el mismo Java**, traducir (3 min 40 s en el PC, pico de 870 MB) y precompilar |
| Al cambiar un mod | Nada | Volver a traducir |
| Mods | Los que admita Fabric en Android | 286 de 297 cargan |
| Riesgo principal | De dónde sale ese Java y su licencia | Sin precompilar **se cae** en Android 16, y una app no puede precompilar |

**Por qué Java 25.** La ventaja de traducir es la RAM, y al S25+ le sobra. A cambio gasta el triple de CPU, que es calor y
batería. Y para cualquier usuario tiene un bloqueo: precompilar pide un PC con `adb`. En Android 17 sigue prohibido que lo haga la
app (comprobado en las reglas de AOSP); no sé si allí sigue el fallo que obliga a hacerlo.

## Android 17 y las páginas de 16 KB
**Comprobado** en la documentación oficial, el código de AOSP (`android17-release`) o compilando:

| Tema | Qué pasa | Qué hacer |
|---|---|---|
| Ejecutar desde la carpeta de datos | Sigue prohibido, pero cargar bibliotecas (`dlopen`) y generar código en memoria sigue permitido ([reglas](https://android.googlesource.com/platform/system/sepolicy/+/refs/heads/android17-release/private/untrusted_app_all.te)) | El diseño del lanzador vale: él va en la APK y Java en la carpeta de datos |
| Bibliotecas de solo lectura | [Obligatorio](https://developer.android.com/about/versions/17/behavior-changes-17) solo si la app apunta a la API 37 (hoy, 34) y solo en `System.load` de Android; el lanzador usa `dlopen` | No afecta. Aun así, dejar Java en solo lectura al instalarlo |
| Límite de memoria por app | [Nuevo](https://source.android.com/docs/core/perf/memory-limiter). Con 12 GB y en segundo plano: 4 GB más 4 GB de swap, **sumando todos los procesos de la app** | Sobra para 816 MB. No ofrecer más de 3 GB en total |
| Páginas de 16 KB: lanzador | Con el NDK 27 instalado sale alineado a **4 KB**; con `-Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384`, a 16 KB | Compilar siempre con esas opciones |
| Páginas de 16 KB: Java | El paquete probado está a 4 KB (`SOPORTE-MODS.md`) y sus guiones de compilación no piden otra cosa | Recompilarlo a 16 KB o comprobar el móvil antes de descargarlo |

La traducción no se libra: sus DEX no dependen del tamaño de página, pero traducir en el móvil usa ese mismo Java.

**Supuesto, por confirmar en el S25+:**
- Que usa páginas de 4 KB. No he encontrado un dato oficial de Samsung: `adb shell getconf PAGE_SIZE` (4096 o 16384).
- Que Samsung aplica el límite de memoria con los valores estándar: `adb shell am memory-limiter status`.
- Que el modo de compatibilidad de 16 KB no salvaría a Java: Android lo decide mirando la APK, y Java se descarga aparte.
- Que 2 GB de memoria para Java (`-Xmx2g`) es un buen punto de partida.

## Qué falta, por orden
1. **Medir en el S25+** con `comparar-java.sh`: arranque, RAM, ms por ciclo y temperatura con 1, 3 y 5 jugadores durante 30 min.
   Decide si se sigue.
2. **Java para Android**: compilarlo nosotros a 16 KB y publicarlo con su hash y su licencia. El de AngelAuraMC no declara la suya.
3. **Lanzador en la APK** (ARM64). Antes, corregir que `lanzador-java.c` no limita las opciones a las 64 que caben.
4. **EULA**: pantalla para que lo acepte el usuario, antes de descargar nada de Mojang. La app nunca lo acepta sola.
5. **Tipo de servidor «Fabric»**: arrancar, consola, parada con `stop`, copias y jugadores. No sirve lo que depende de Soulshale
   (socket de control, túnel, lag, pregenerador).
6. **Pantalla de mods** sobre `ModCatalog` y `ModInstaller`, con la lista de los que deben instalar también los amigos.

## Lo que ya hay
| Pieza | Qué hace |
|---|---|
| `ModCatalog` | Busca en Modrinth y calcula un plan con dependencias, incompatibles y ciclos |
| `ModInstaller` | Instala el plan, quita mods avisando de quién los necesita y busca versiones nuevas. Lista en `jscraft-mods.json` |
| `FabricServerFiles` | Lista los archivos del servidor con su hash y los descarga. Para 26.4.1: 7 librerías y `server.jar` (unos 68 MB) |

Se arrancaría con las librerías en el classpath, la clase `mainClass` del plan y `-Dfabric.gameJarPath=server.jar`: Fabric llama al
extractor del propio `server.jar` (visto en su código; con estos archivos no lo he ejecutado).

*Repetir la comprobación contra las API reales: `JSCRAFT_MODS_EN_VIVO=26.4.1 ./gradlew.bat testDebugUnitTest --tests '*ModsLiveTest' --rerun -i`.*
