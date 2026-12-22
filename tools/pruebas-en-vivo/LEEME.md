# Pruebas en vivo con el motor real

Las pruebas antiguas en emulador usaban una APK **sin** `libsoulshale.so` (`-PuiTestAllAbis`), así que todo lo que
habla con el motor se quedaba sin probar. Estas corren **dentro del proceso de la app**, con Soulshale de verdad
(compilado para x86_64) y jugadores-bot de Minecraft.

## Preparar (una vez, o al cambiar de versión de Soulshale)
1. `powershell -File native/build-soulshale-emulator.ps1` → deja `native/emulador/x86_64/libsoulshale.so` y
   `native/emulador/loadbot.exe` (ignorados por git).
2. Dos emuladores x86_64 arrancados; lo ideal, Android 10 y Android 16.

## Compilar e instalar
```
gradlew assembleDebug assembleDebugAndroidTest -PengineTestLibs=<repo>/native/emulador
adb -s <serial> install -r app/build/outputs/apk/debug/app-debug.apk
adb -s <serial> install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
```

## Ejecutar
- Todo: `bash pasada.sh emulator-5554 emulator-5556 P1` (unos 6 min). Repetir intercambiando los seriales.
- Un caso: `python -I drive.py <serial> <escenario> [segundos]`.
- Pantallas con el servidor encendido: `python ui.py <serial> <prefijo> "<nombre del servidor>" 0 22`.

Los escenarios están en `app/src/androidTest/java/dev/jowy05/jscraft/live/EngineLiveRunner.kt`.

## En un móvil de verdad (ARM64)
Compilar sin `-PengineTestLibs`, con `libsoulshale.so` en `app/src/main/jniLibs/arm64-v8a`. Para comparar rendimiento:
`python -I drive.py <serial> medir 260 view=12 sim=8 threads=3 bots=4 secs=60 ui=1` (sin `view`/`sim`/`threads` usa los que elige la app).
- La línea `PARONES` es la que cuenta los tirones: los TPS no los enseñan. `move=straight:elytra` es el peor caso, porque pide terreno nuevo sin parar.
- `packs=all` pone los diez datapacks del catálogo y `packs=all-from-the-fog`, todos menos ese. `pregen=2500` genera ese radio antes de que entren.
- En un Xiaomi, cada instalación por USB saca un aviso en la pantalla que dura 10 segundos. Con `gradlew assembleDebug -PpruebasDentro` las
  pruebas van dentro de la app y basta con aceptar uno.
- Todos los escenarios borran los ajustes de la app: no pasarlos en un móvil con servidores que importen.
- `external` crea `Documents/JSCraft-prueba`, la borra al acabar y maneja solo el selector de carpetas; `modrinth` necesita Internet.
- La pantalla tiene que estar encendida y desbloqueada: `external` maneja el selector de carpetas de Android. En un Xiaomi boca abajo sale «No cubrir la zona del auricular» y lo tapa todo; se quita con subir volumen.
- `heat` y `battery` falsean la batería de todo el sistema: no usarlos en el móvil personal de nadie.

## Trampas ya pisadas
- No lanzar dos tandas a la vez contra el mismo emulador: las dos atienden las peticiones y entran bots de más.
- El Monkey cambia interruptores de la app; el arnés restaura los ajustes de fábrica al empezar cada escenario.
- El motor captura `SIGABRT` enviado desde fuera y no muere: para simular una caída, `SIGKILL`.
