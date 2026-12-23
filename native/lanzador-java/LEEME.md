# Java y Fabric en el móvil

Los servidores con mods son el servidor oficial de Minecraft con el cargador de Fabric, sobre un Java 25 de verdad. Aquí está cómo se
arranca; la descarga y la orden de arranque están en `core/ModsRuntime.kt`, y las direcciones y huellas, en `core/RuntimeParts.kt`.

## El lanzador (`libjscjava.so`)
Android solo deja ejecutar lo que va dentro de la APK. `lanzador.c` son 10 KB que se instalan como una biblioteca más, abren la
`libjvm.so` descargada y llaman al `main` de una clase:
```
libjscjava.so <carpeta de Java> [opciones de la JVM...] -- <paquete/Clase> [argumentos...]
```
Se compila con `compilar.ps1`, que solo necesita el NDK y tarda unos segundos. Al lado deja `libc++_shared.so`, también del NDK: el Java
descargado la pide y Android no la trae.

Lo que resuelve, que no se ve a simple vista:
- **`LD_LIBRARY_PATH`**: las bibliotecas de Java se piden unas a otras sin decir dónde están. Android solo lee esa variable al empezar,
  así que el lanzador la pone y se vuelve a ejecutar a sí mismo.
- **Punteros con marca** (Android 11 y posteriores, ARM64): `malloc` mete un número en la parte alta de cada puntero, Java la usa para otra
  cosa y Android cierra el proceso. Se apaga antes de abrir Java.
- **SIGTERM**: si la app la tiene bloqueada o ignorada, los hijos lo heredan y Minecraft no guardaría al apagarse. Se restablece.
- **Si muere la app**, se cierra el otro extremo de su entrada estándar: el lanzador lo ve, guarda el mundo y se para. A los 60 s, si se
  ha atascado, se mata. No vale `PR_SET_PDEATHSIG`: Android lo dispara al acabar el *hilo* que creó el proceso.
- **`TMPDIR`**: Java usaría `/tmp`, que en Android no existe.

| Sale con | Qué ha pasado |
|---|---|
| el código del programa | terminó solo |
| 143 | lo paró SIGTERM, o se cerró la app; el mundo está guardado |
| 70 | no llegó a arrancar; el motivo va por la salida de errores, en una línea que empieza por `jscjava:` |

## Qué Java
OpenJDK 25.0.5 de [AngelAuraMC](https://github.com/AngelAuraMC/angelauramc-openjdk-build), el de los lanzadores de Minecraft Java para Android.

| | Descarga | ARM64 y x86_64 | Dirección fija | Páginas de 16 KB |
|---|---|---|---|---|
| **AngelAuraMC** | 38 MB | sí | sí, pero cambian el archivo sin avisar (la última vez, en agosto) | no |
| Termux | 117 MB, más media docena de paquetes | sí | no: borra las versiones viejas | sí |
| WMCL | 29 MB | solo ARM64 | sí | no |
| BambooJDK | 43 MB | sí en 0.1.2, después solo ARM64 | sí | sí |

Se elige el que más gente usa (medio millón de descargas) y está para las dos arquitecturas. Si cambian el archivo, la huella no casa y la app prueba
la copia del propio proyecto: **la etiqueta `java25` de sus versiones, con los dos archivos tal cual**. Mientras no exista esa copia, un cambio suyo
dejaría sin instalar los servidores con mods hasta la siguiente versión de la app.

**Es de agosto de 2026** y le faltan los arreglos de octubre y noviembre. Lo que importa aquí es que nadie pueda hacerse pasar por Mojang cuando se comprueba una cuenta, y
eso lo tapa la app al arrancarlo: la lista de autoridades de 25.0.5.1 (`assets/java-cacerts`, con `javax.net.ssl.trustStore`) y solo TLS 1.3 (`jdk.tls.client.protocols`), que es lo
que hablan los servidores de Mojang. WMCL ya tiene la 25.0.5.1, pero solo para ARM64: falta probarlo en un móvil.

De los 165 MB que ocupa se quedan 147: fuera las herramientas de programar, las letras y lo que dibuja en pantalla.

**Móviles con páginas de memoria de 16 KB** (algunos desde Android 15): este Java no se puede abrir en ellos. La app lo dice antes de descargar nada.

## Qué se cambia de Minecraft
Nada de su código. Las librerías vienen dentro del `server.jar` oficial; se sacan una vez, comprobando la huella de cada una, y las comparten todos los
servidores. En 26.x el juego no viene ofuscado: no hay que traducir nombres ni guardar una segunda copia.

Se quita **el índice de la firma** del jar del juego (`META-INF/MANIFEST.MF` y `MOJANGCS.*`). Viene firmado archivo por archivo, y Java leía esos 5,7 MB
y comprobaba cada clase en cada arranque. La huella ya se ha comprobado al instalar.

| 12 mods, sin nadie | Con firma | Sin firma |
|---|---|---|
| Procesador al arrancar | 224 s | 183 s |
| Memoria viva de Java | 148 MB | 136 MB |
| Memoria del proceso | 487 MB | 447 MB |

## Opciones de Java, con números
Están en `ModsRuntime.memoryOptions`. Medidas en un Android 16 virtual (4 núcleos), con doce mods ligeros, visión 8, simulación 6 y tres jugadores-bot andando y
volando, siempre desde la misma copia del mundo. El emulador iba frenado y compartiendo PC: **sirven para comparar unas con otras, no para saber cómo irá un
móvil**. Por eso el trabajo se cuenta en ciclos de procesador y no en segundos.

**Recolector**, con 400 MB de montón y tres minutos con gente dentro:

| | Pausas completas | La peor | Tiempo parado | Memoria máxima |
|---|---|---|---|---|
| **G1** | ninguna | 0,18 s | 1,7 % | 720 MB |
| Serial | 8 | 1,6 s | 6,5 % | 736 MB |
| Parallel | 2 | 5 s | 4,8 % | 728 MB |
| Shenandoah | ninguna | 0,8 s | 0,5 % | 706 MB, y 640 ya sin nadie (los demás, 450-510) |

Shenandoah no daba abasto: el juego se fue a 474 ms por ciclo. Serial, el que se recomienda para gastar poco, no ahorra nada aquí y se para un segundo cada poco.

**Compilador**, G1 con 448 MB y diez minutos con tres jugadores (millones de ciclos de procesador por ciclo de juego, de minuto y medio en minuto y medio):

| | Arrancar | Por ciclo de juego | Memoria |
|---|---|---|---|
| Solo el rápido (`TieredStopAtLevel=1`) | 357.000 | 332, 461, 373, 416 | 585-638 MB |
| **Los dos** | 587.000 | 578, 264, 264, 230 | 533-645 MB |

El rápido arranca antes, pero a los tres minutos ya sale perdiendo, y un servidor está encendido horas.

**Lo demás**
- `UseCompactObjectHeaders`: 122 MB vivos en vez de 134, sin coste al arrancar.
- `UseStringDeduplication`: 217 en vez de 222. No compensa.
- `MetaspaceSize=192m`: evita cuatro limpiezas completas mientras carga las clases.
- Netty con sus partes nativas y las librerías de escritorio de JNA u oshi no se pueden cargar en Android. Las primeras no se instalan; las segundas solo leen datos del
  procesador, y `log4j2.xml` calla las cien líneas de error que daba.

**Sin memoria**: no se usa `ExitOnOutOfMemoryError`. Cerraría sin guardar; Minecraft, en cambio, intenta guardar el mundo antes de acabar. Si se queda
colgado, la app lo ve y lo vuelve a encender. Provocarlo a propósito quedó sin comprobar.

**Cuánto montón**: `recommendedHeapMb`. Java ocupa además, aparte del montón, unos 250 MB y 2 más por mod: medidos 273 con doce mods y unos 345 con 63.
Un servidor con 63 mods de los más descargados tiene 222 MB vivos sin nadie dentro, y uno con doce, 122.
