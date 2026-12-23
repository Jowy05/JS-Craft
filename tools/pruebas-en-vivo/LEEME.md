# Pruebas en vivo con el motor real

Las pruebas antiguas en emulador usaban una APK **sin** `libsoulshale.so` (`-PuiTestAllAbis`), así que todo lo que
habla con el motor se quedaba sin probar. Estas corren **dentro del proceso de la app**, con Soulshale de verdad
(compilado para x86_64) y jugadores-bot de Minecraft.

## Preparar (una vez, o al cambiar de versión de Soulshale)
1. `powershell -File native/build-soulshale-emulator.ps1` → deja `native/emulador/x86_64/libsoulshale.so` y
   `native/emulador/loadbot.exe` (ignorados por git).
2. `powershell -File native/lanzador-java/compilar.ps1` → deja ahí también el lanzador de Java. Sin él fallan los escenarios con mods.
3. Dos emuladores x86_64 arrancados; lo ideal, Android 10 y Android 16.

## Compilar e instalar
```
gradlew assembleDebug assembleDebugAndroidTest -PengineTestLibs=<repo>/native/emulador
adb -s <serial> install -r app/build/outputs/apk/debug/app-debug.apk
adb -s <serial> install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
```

## Ejecutar
- Lo general: `bash pasada.sh emulator-5554 emulator-5556 P1` (de 10 a 20 min). Repetir intercambiando los seriales. No pasa los escenarios de la 0.7.0, que tardan más o necesitan algo:
  `mods`, `movidas`, `fabric`, `directa`, `direccion`, `identidad`, `guarda`, `antes` y `despues` van de uno en uno.
- Un caso: `python -I drive.py <serial> <escenario> [segundos]`.
- Pantallas con el servidor encendido: `python ui.py <serial> <prefijo> "<nombre del servidor>" 0 22`.

Los escenarios están en `app/src/androidTest/java/dev/jowy05/jscraft/live/EngineLiveRunner.kt`.

## En un móvil de verdad (ARM64)
Compilar sin `-PengineTestLibs`, con `libsoulshale.so` en `app/src/main/jniLibs/arm64-v8a`. Para comparar rendimiento:
`python -I drive.py <serial> medir 260 view=12 sim=8 threads=3 bots=4 secs=60 ui=1` (sin `view`/`sim`/`threads` usa los que elige la app).
- La línea `PARONES` es la que cuenta los tirones: los TPS no los enseñan. `move=straight:elytra` es el peor caso, porque pide terreno nuevo sin parar.
- `packs=all` pone los diez datapacks de prueba (`TestPacks.kt`; la app no trae ninguno) y `packs=all-from-the-fog`, todos menos ese. `pregen=2500` genera ese radio antes de que entren.
- En un Xiaomi, cada instalación por USB saca un aviso en la pantalla que dura 10 segundos. Con `gradlew assembleDebug -PpruebasDentro` las
  pruebas van dentro de la app y basta con aceptar uno.
- Todos los escenarios borran los ajustes de la app: no pasarlos en un móvil con servidores que importen.
- `external` crea `Documents/JSCraft-prueba`, la borra al acabar y maneja solo el selector de carpetas; `datapacks` necesita Internet.
- La pantalla tiene que estar encendida y desbloqueada: `external` maneja el selector de carpetas de Android. En un Xiaomi boca abajo sale «No cubrir la zona del auricular» y lo tapa todo; se quita con subir volumen.
- `mods` monta un servidor con cinco mods de Fabric de principio a fin. La primera vez descarga Java y Minecraft (unos minutos): darle 1.500 segundos.
- `fabric` prueba Java y Fabric sin la app de por medio y mide: con `keep=1` no los descarga otra vez, y `bots=8 secs=240` son ocho jugadores moviéndose cuatro minutos.
- `movidas` sube mods por el panel web, clona, exporta e importa ese servidor y prueba qué pasa con el puerto cogido.
- `direccion` usa el servicio del túnel de verdad, que **solo deja estrenar unos pocos nombres al día desde cada red**. Por eso usa uno ya reservado: hay que dejar su clave en
  `files/tunnel_keys/<nombre>/tunnel.key` y pasar `uno=<nombre>`. Con `nuevo=1` intenta estrenar otro.
- `directa` prueba la entrada directa. La parte de «se llega desde fuera» la simula, porque el router de un emulador no se puede abrir.
  Si el emulador deja ser root (los que no llevan Play Store), le pone una IP de internet y comprueba que el servidor cierra a quien llama por ella; `mods` también. Un bot entra
  además por esa IP, en Vanilla y con mods, y tiene que acabar fuera al pasar a «Solo en casa».
- `identidad` apaga y enciende el Modo Online con gente ya apuntada, operadores y vetados. Con mods también, si antes ha pasado `mods`.
- `guarda` mira que un jugador siga donde estaba y con lo suyo al volver, seis veces seguidas y con prisas (`veces=` para más).
- `antes` y `despues` prueban una actualización: `antes` con la versión vieja instalada, se instala la nueva encima sin borrar datos, y `despues` mira que los servidores sigan igual (ajustes,
  mundo, jugadores, listas, copias y dirección). Para que el primero salga por el túnel, dejar una clave en `files/antes/tunnel.key` y pasar `uno=<nombre>` a `despues`.
- `heat`, `battery` e `idlepregen` falsean la batería de todo el sistema: no usarlos en el móvil personal de nadie. Si uno se corta a medias, `adb shell dumpsys battery reset`.

## Trampas ya pisadas
- Un jugador sale en la lista antes de estar en el mundo; en un emulador lento, segundos antes. Lo que se le haga mientras tanto (moverlo, darle algo) contesta que sí y se pierde.
- Un Android 11 o posterior de x86_64 con servicios de Google ejecuta también programas ARM64, así que ahí se puede probar la APK que se publica. Va lento, y Java necesita
  `-XX:-UseBlockZeroing`.
- No lanzar dos tandas a la vez contra el mismo emulador: las dos atienden las peticiones y entran bots de más.
- El Monkey cambia interruptores de la app; el arnés restaura los ajustes de fábrica al empezar cada escenario.
- El motor captura `SIGABRT` enviado desde fuera y no muere: para simular una caída, `SIGKILL`.
