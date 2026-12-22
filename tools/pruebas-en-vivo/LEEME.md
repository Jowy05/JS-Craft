# Pruebas en vivo con el motor real

Las pruebas antiguas en emulador usaban una APK **sin** `libsoulshale.so` (`-PuiTestAllAbis`), así que todo lo que
habla con el motor se quedaba sin probar. Estas corren **dentro del proceso de la app**, con Soulshale de verdad
(compilado para x86_64) y jugadores-bot de Minecraft.

## Preparar (una vez, o al cambiar de versión de Soulshale)
1. `powershell -File native/build-soulshale-emulator.ps1` → deja `native/emulador/x86_64/libsoulshale.so` y
   `native/emulador/loadbot.exe` (ignorados por git).
   Con otras versiones instaladas: `-Ndk`, `-CMake`, `-JavaHome` y `-RustToolchain`. Con `-Plugins` compila también los plugins
   oficiales; antes hay que haber lanzado `native/build-soulshale-android.ps1 -Plugins`, que baja su código. Después copia
   `native/emulador/x86_64` dentro de `native/emulador/libs` y usa esa carpeta en `-PengineTestLibs`.
2. Dos emuladores x86_64 arrancados; lo ideal, Android 10 y Android 16.

## Compilar e instalar
```
gradlew assembleDebug assembleDebugAndroidTest -PengineTestLibs=<repo>/native/emulador
adb -s <serial> install -r app/build/outputs/apk/debug/app-debug.apk
adb -s <serial> install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
```

## Ejecutar
- Todo: `bash pasada.sh emulator-5554 emulator-5556 P1` (unos 3 min). Repetir intercambiando los seriales.
- Un caso: `python -I drive.py <serial> <escenario> [segundos]`.
- Consumo en reposo: `python -I reposo.py <serial> [segundos] [bots] [on]`. Apaga la pantalla (salvo con `on`) y necesita haber pasado antes el escenario `reposo`.
- `medir` acepta `perfil=vanilla` o `perfil=balanced` para comparar los dos.
- `pantallas` abre todas las de un servidor, parado y en marcha; `plugins`, `opciones`, `sleep` y `copiaauto` cubren lo que dice su nombre.
- Pantallas con el servidor encendido: `python ui.py <serial> <prefijo> "<nombre del servidor>" 0 22`.

Los escenarios están en `app/src/androidTest/java/dev/jowy05/jscraft/live/EngineLiveRunner.kt`.

## En un móvil de verdad (ARM64)
Compilar sin `-PengineTestLibs`, con `libsoulshale.so` en `app/src/main/jniLibs/arm64-v8a`. Para comparar rendimiento:
`python -I drive.py <serial> medir 260 view=12 sim=8 threads=3 bots=4 secs=60 ui=1` (sin `view`/`sim`/`threads` usa los que elige la app).
- Todos los escenarios borran los ajustes de la app: no pasarlos en un móvil con servidores que importen.
- `external` necesita antes `adb shell mkdir -p /sdcard/Documents/JSCraft-prueba` (bórrala al acabar) y maneja solo el selector de carpetas (tarda unos 6 min: espera a la copia automática); `modrinth` necesita Internet.
- `heat` y `battery` falsean la batería de todo el sistema: no usarlos en el móvil personal de nadie.

## Trampas ya pisadas
- No lanzar dos tandas a la vez contra el mismo emulador: las dos atienden las peticiones y entran bots de más.
- Si `external` se corta con el selector abierto, la siguiente vez se queda esperando: `adb shell am force-stop com.google.android.documentsui`.
- Con el servidor vacío y nadie mirando, la app consulta el motor cada 15 s: las esperas de las pruebas tienen que ser mayores.
- El Monkey cambia interruptores de la app; el arnés restaura los ajustes de fábrica al empezar cada escenario.
- El motor captura `SIGABRT` enviado desde fuera y no muere: para simular una caída, `SIGKILL`.
