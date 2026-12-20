# Estado de JS-Craft (`v0.1.1`)

- **Última actualización**: 20-12-2026
- **Proyecto**: `js-craft`
- **APK Release**: `apk/JS-Craft-0.1.1.apk` (`versionCode = 2`, actualiza en caliente sobre `0.1.0` conservando mundos y caché Vanilla)
- **Motor embebido**: Soulshale `v0.1.0-beta.35+mc26.4.1` (commit `aacfa73`, licencia Apache-2.0) compilado nativamente en Rust para `aarch64-linux-android` con asignador `mimalloc` (`release-allocator`) y alineación de páginas 16 KB.

## Novedades de `v0.1.1`
- **Jugadores conectados en vivo + caras reales de skin**:
  - Corregida la detección de entrada/salida con el formato real de Soulshale (`<nombre>[<ip>] logged in` y `<nombre> lost connection:`), más sincronización silenciosa vía `/list uuids` por socket de control `@jscraft-<id>` para que la pestaña **Jugadores** y la cabecera muestren siempre los conectados en vivo.
  - Nuevo `SkinAvatarCache` ligero (sin dependencias externas, caché en disco en `cache/avatars/` ~300 B por skin + `LruCache` en RAM) que descarga la cabeza real de Minecraft con capa de sombrero (`mc-heads.net` + fallback directo a API oficial de Mojang) y la dibuja con píxeles 100 % nítidos (`isFilterBitmap = false`).
- **Batería y autonomía estimada sin enchufar**:
  - Lectura real de `BatteryManager` (`CHARGE_COUNTER` en mAh, `CURRENT_NOW`/`CURRENT_AVERAGE` en mA con media móvil de 16 muestras y fallback por caída real de `%` / perfil de carga).
  - Visible en tarjeta rápida de **Actividad**, en **Rendimiento** (*Batería*, *Autonomía sin enchufar*, *Consumo / carga*, *Temperatura*), en la pantalla negra **Pantalla** y en **Ajustes de JS-Craft**.

## Arquitectura y decisiones clave

- **UI ultraligera 100 % nativa Android Framework + Kotlin + XML Views** (cero Jetpack Compose, cero Material3, cero AndroidX pesados) para dejar toda la RAM posible al servidor.
- **Port limpio de Soulshale a Android ARM64** (`native/android-port.patch`, 9 archivos, +70/-15 líneas; script reproducible `native/build-soulshale-android.ps1`):
  - Registro del target `aarch64-linux-android` en `soulshale-abi`.
  - Habilitación de lectura de CPU/RAM (`/proc/meminfo`, afinidad) y defaults de `mimalloc` para `target_os = "android"`.
  - Sustitución de `fs::hard_link` (bloqueado por SELinux `neverallow` en Android 10+) por `rename`/copia segura en `soulshale-storage` (`vwr.rs`, `format/journal.rs`, `files.rs`).
  - Soporte de socket Unix en espacio abstracto (`@jscraft-<id>`) con comprobación obligatoria de mismo UID por `SO_PEERCRED` en `soulshale/src/control.rs` y `main.rs`, eliminando cualquier bloqueo SELinux de `sock_file` en disco.
- **Caché Vanilla compartida**: `filesDir/servers/<id>/cache` enlaza simbólicamente a `filesDir/shared_cache` para que Mojang Vanilla `26.4.1` y `hardware.toml` solo se descarguen/calibren una vez para todos los servidores del teléfono.
- **Modo kiosco + ForegroundService**: `KioskManager` (Lock Task Mode, `setSustainedPerformanceMode`, suspensión opcional de apps con Device Owner), `ServerService` (`PARTIAL_WAKE_LOCK` + `WifiLock`), pantalla negra AMOLED `Pantalla` con anti-burn-in y cierre seguro por pulsación de 3 s (`Detener y salir`).

## Resultados medidos y verificación (dos pasadas)

### Motor Soulshale nativo en Redmi Note 8T (`<serie>`, Android 10 / MIUI 12, 4 GB RAM)
- **Pasada 1 (mundo nuevo + 2 jugadores activos `TestBot` + 575 chunks + 179 entidades)**:
  - Arranque completo: **`1,92 s`** (`Done (1.919s)!`).
  - Rendimiento real: **`20,0 TPS`**, `MSPT medio 30,82 ms` durante generación inicial de chunks.
  - RAM del servidor (`VmRSS`): **`220 MB`** (`225 412 kB`, pico `222 MB`), dejando **`1,73 GB` libres** en el 8T.
  - Socket JSON-RPC `@jscraft-test`: `state`, `suggest`, `query ops/whitelist`, `save` (4 archivos `.vwr`, `6,8 MB`), `backup` incremental (`0,3 s`, `5,3 MB`) y `stop` limpio (`2 s`) todos `ok: true` con **0 errores** y **0 denegaciones SELinux**.
- **Pasada 2 (recarga en caliente del mundo guardado, 0 jugadores)**:
  - Arranque completo: **`1,25 s`** (`Done (1.245s)!`).
  - RAM en reposo (`VmRSS`): **`80 MB`** (`82 092 kB`), **`20,0 TPS`**, `MSPT 2,89 ms` (`P95 4,07 ms`).

### Interfaz completa en Android 10 (API 29, 1080×2280, 440 dpi)
- **Pasada 1**: verificadas las 20 pantallas (Inicio vacío y con servidores 1:1 respecto al diseño, Crear servidor, Ajustes de app, Actividad, Jugadores, Operadores/Lista blanca/Baneados, Ficha jugador, Ajustes, Mundo, Acceso, Conexión, hoja Túnel sin modo online, Rendimiento, Recursos, Memoria y reposo, Reglas, Copias de seguridad, Datapacks, Modo kiosco).
- **Correcciones aplicadas tras Pasada 1**: espaciado derecho antes de switches/etiquetas, tipografía sans-serif para subtítulos descriptivos y monospace solo para valores técnicos, icono `ic_link` en la fila del túnel, color rojo suave en «Eliminar servidor», aviso claro si el móvil está sin Wi-Fi en el primer arranque y curvas `ease-in-out` en animaciones de ventana.
- **Pasada 2**: re-verificadas todas las correcciones en Android 10 sin fallos ni recortes (`Dalvik Heap` inicial `0,9 MB`).

## Pendiente en el móvil (requiere acción manual por bloqueo de MIUI 12)

MIUI 12 tiene desactivados por defecto *Instalar vía USB* y *Depuración USB (Ajustes de seguridad)*, por lo que `adb install` devolvió `INSTALL_FAILED_USER_RESTRICTED` y `dpm set-device-owner` devolvió `SecurityException`.

1. Instalar manualmente `/sdcard/Download/JS-Craft-0.1.0.apk` desde **Gestor de archivos → Descargas** en el Redmi Note 8T (o activar *Instalar vía USB* en Opciones de desarrollador).
2. Conectar el 8T al Wi-Fi antes de arrancar el primer servidor para que Soulshale descargue los datos Vanilla `26.4.1` una sola vez.
3. Opcional para modo kiosco total sin diálogo del sistema: activar *Depuración USB (Ajustes de seguridad)* en el 8T y ejecutar `adb -s <serie> shell dpm set-device-owner dev.jowy05.jscraft/.kiosk.JsCraftDeviceAdminReceiver` (sin él, la app funciona igualmente con fijación de pantalla estándar).

## Cómo recompilar

1. Motor nativo (solo si se actualiza Soulshale):
   `powershell -NoProfile -ExecutionPolicy Bypass -File native/build-soulshale-android.ps1`
2. APK Release ARM64:
   `.\gradlew.bat assembleRelease --no-daemon`
