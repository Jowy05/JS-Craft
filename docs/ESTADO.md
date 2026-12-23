# Estado de JS-Craft (`v0.7.0`, en pruebas)

- **Última actualización**: 23-12-2026
- **Repositorio**: https://github.com/Jowy05/JS-Craft (cómo compilarla: [COMPILAR.md](COMPILAR.md))
- **Candidata 0.7.0**: `JS-Craft-0.7.0.apk` (`versionCode = 16`, `28,03 MB`, `classes.dex` único, `zipalign -P 16` OK, firma `ec5b568e…8320d6`, SHA-256 `78aeedac49bc321cef4a4f16906de211b870bab833582c82267bcf757ffaf3a5`). Sin publicar hasta que se pruebe en un móvil.
- **Para descargar**: [`JS-Craft-0.6.2.apk`](https://github.com/Jowy05/JS-Craft/releases/tag/v0.6.2) (`versionCode = 14`, `27,27 MB`, `classes.dex` único, `zipalign -P 16` OK, firma `ec5b568e…8320d6`, SHA-256 `90841a07f7a9d7e4de15ccf2bf374f278d0767eb2313d5d87b32a420376250eb`).
- **Motor embebido**: Soulshale `v0.1.0-beta.35+mc26.4.1` (commit `aacfa73`, Apache-2.0) con el parche de `native/` y nada más (SHA-256 `9a1fb197dceb5fbacd98d34833ab6d67c8a1409b8ff1cd3f9e704a47e5bba216`).
- **Pruebas en vivo**: ver `tools/pruebas-en-vivo/LEEME.md`. **Mods**: ver `docs/SOPORTE-MODS.md` y, sobre todo, `docs/TRADUCTOR-MODS.md` (Fabric sin Java aparte y con la mitad de RAM; prototipo en `native/experimentos/traductor`).

## Novedades de `v0.7.0` (tres tipos de servidor y tu propia dirección; sin publicar)
Trae también todo lo de la 0.6.3, que se queda sin publicar.

- **Los servidores empiezan vacíos.** Al crear uno se elige **Vanilla**, **Datapacks** o **Mods**, y cada cual trae sus archivos. Fuera el catálogo de diez datapacks.
  - Se eligen varios a la vez. La app mira cada archivo por dentro, no por su nombre, y dice en español por qué uno no vale: es de Forge, es para otra versión, es un pack de texturas,
    está a medio descargar…
  - Un datapack con todo metido en una carpeta (como los ZIP de GitHub) entraba, pero el motor no lo veía. Ahora se arregla solo al añadirlo; los que ya estaban puestos se marcan.
  - Los datapacks siguen puestos al importar otro mundo o al clonar sin mundo. Antes se perdían sin avisar, porque viven dentro de la carpeta del mundo.
- **Servidores con mods de Fabric**, para Minecraft 26.4.1. Valen `.jar`, un `.zip` con varios y paquetes `.mrpack` de Modrinth.
  - Es el servidor original de Minecraft con Fabric y Java 25. La app los descarga de sus sitios oficiales la primera vez, comprueba sus huellas y los comparte entre servidores.
  - Avisa antes de arrancar si falta un mod que otro necesita, y si uno falla dice cuál. Se apagan sin borrarlos.
  - Con mods, «En línea» sale cuando el servidor contesta de verdad a quien llama: Minecraft dice que ha terminado unos segundos antes, y mientras tanto echa a quien entra.
  - Dentro va un mod nuestro muy pequeño, el puente ([`native/puente`](../native/puente)), que habla con la app igual que Soulshale. Por eso funcionan igual la consola, los jugadores, el radar,
    las copias, el pánico, el calor y el modo noche. No tienen detector de lag, pregeneración ni tareas programadas, que son de Soulshale.
  - En un móvil de 4 GB salen con visión 6 y simulación 4, que es con lo que se ha medido.
- **Se elige cómo entran los amigos**, al crear el servidor y en Conexión:
  - **Directa**, la que viene puesta: `lobo-azul.88-12-34-56.sslip.io`. Sin pasar por nadie: se abre a mano en el router un solo puerto, hacia el móvil. La app dice qué poner, comprueba si se
    llega desde fuera y avisa si cambia la IP de casa. No usa UPnP a propósito: con él encendido, cualquier aparato de la casa puede abrir puertos. No sirve con datos móviles ni si la operadora
    comparte la IP entre varios clientes.
  - **Solo en casa**.
  - **Por el túnel de Soulshale**, la última y solo en los servidores Vanilla: es una máquina gratuita que paga otra persona. Los servidores de antes de la 0.7.0 cuentan como Vanilla y siguen
    con su dirección.
- **Lista blanca puesta** al abrir un servidor a internet, con un hueco para apuntar los nombres al crearlo. Hay programas que recorren internet buscando servidores de Minecraft abiertos.
- **Por el puerto abierto solo se puede jugar.** Se ha revisado qué podría hacer alguien de fuera, y esto es lo que ha cambiado:
  - **El servidor arranca cerrado a los de fuera** y solo lo abre la entrada directa, cuando ya está en línea, con la lista blanca puesta y las cuentas comprobadas (o el riesgo aceptado).
    «Solo en casa» lo cumple el propio servidor, aunque el router siga teniendo el puerto abierto: cuelga a quien no llame desde una red privada, y se echa a los de fuera
    que ya estuvieran dentro. La app recuerda además que hay que quitar esa regla, y mira desde fuera si todavía se entra: hay routers que ponen su propia dirección a lo que reenvían, y con
    esos el servidor no puede saber quién es de fuera.
  - **El servidor de otra persona** se importa sin sus operadores, listas, tareas ni ajustes del servidor escritos a mano: en un ZIP se podía esconder uno que se saltaba la comprobación de las
    cuentas. Sus mods sí entran, con los ajustes de cada uno; la app avisa de que un mod es un programa.
  - **Con mods**, un tope de conexiones, de datos y de tiempo para quien todavía no ha entrado: Minecraft no lo pone, y cualquiera podía dejarlo sin memoria sin tener cuenta. El registro tiene
    también un tope, y ya no apunta cada intento de entrar.
  - **Un operador** ya no puede cambiar los ajustes del motor desde el chat, ni nadie llamarse «@a» para que una orden les caiga a todos.
  - **El panel web** solo contesta a la red de casa y por la IP del móvil, y el tope de intentos del PIN es para todos a la vez.
  - **La regla del router se recuerda** hasta que uno diga que ya la ha borrado. Que desde fuera no se entre no quiere decir que no esté: puede ser el servidor quien cuelga.
  - Queda para cuando se suba de versión: en Soulshale beta.35, un jugador **ya admitido** puede dejar el servidor sin contestar con un objeto preparado.
- **El nombre del túnel ya no hay que probarlo a ciegas**: la app mira si está libre antes de crear el servidor. Lo pregunta al servidor de nombres del túnel, porque el servicio solo deja estrenar
  unos pocos al día desde cada red. Si hoy no quedan, sale con la dirección que da el servicio y lo dice. La de un servidor borrado se puede volver a usar.
- **Mundos anteriores**: se puede volver a uno (Almacenamiento), y queda guardado el que había. Hasta ahora solo se podían borrar. Ahí va también el de antes de restaurar una copia de un servidor con mods.
- **Archivos raros o malintencionados**: un ZIP hecho en Windows con una ñ ya no da error en Android 10 a 14; uno preparado para llenar el móvil o para cerrar la app se rechaza.
- **Quien acaba de entrar**: el motor lo anuncia antes de que esté en el mundo (en un móvil lento, varios segundos antes), y lo que se le mandaba hasta entonces se perdía: el saludo, el
  modo pánico y la vuelta a su modo de juego. Ahora se espera a que esté.
- **Bedrock**: no podían entrar los de nombre largo o con acentos, porque el motor los rechazaba por el nombre que él mismo les pone. Arreglado en nuestro parche. El prefijo lleva «.», «+» o «-»:
  con otros símbolos no se podía echar, vetar ni congelar a esa persona desde la app.
- **Modo Online**: al encenderlo o apagarlo, cada jugador pasa a ser otra persona para el servidor y pierde lo que llevaba, su sitio y si era operador. Es así en Minecraft, pero ahora se avisa antes. Y la
  lista blanca y los vetos se pasan solos, por nombre: antes se quedaban apuntando a quien ya no iba a entrar, y no se podía volver a apuntar a nadie. Al encenderlo, a quien nunca ha entrado con su
  cuenta la busca el servidor al arrancar; hasta que la encuentra sigue esperando, y no se pierde. Al volver a apagarlo, cada uno recupera su nombre tal como estaba: sin cuentas, «luna» y «Luna» son
  dos personas.
- **Entrada y salida**: al crear un servidor con otro encendido se pregunta si apagar el primero, porque se reparten la memoria. Y al salir de Conexión o de Acceso sin guardar, se avisa.
- **Copias**: si falla una automática se avisa, en Actividad y con una notificación; hasta ahora solo quedaba escrito en la consola. Con mods, la copia lleva también sus bases de datos, enteras si pesan menos de 128 MB; una mayor puede cambiar mientras se lee, y se apunta en la consola.
- **Memoria en pausa**: si alguien preguntaba al servidor vacío (lo hacen esos programas que recorren internet), el motor ya no soltaba memoria hasta que entrara y saliera un jugador. Arreglo de
  Soulshale beta.36, metido en nuestro parche.
- **Pruebas**: 140 JUnit, 0 errores de Lint y la batería en vivo entera en Android 10 y 16 virtuales (34 escenarios; 438 comprobaciones en el primero, que incluye actualizar desde la 0.6.3, y 409 en el
  segundo). En un Redmi Note 8T, los nueve escenarios de lo nuevo, 182 comprobaciones. Falta probar la entrada directa desde fuera de una casa de verdad: en el emulador se simula con una IP de internet.

## Novedades de `v0.6.3` (parones, calor y memoria; sin publicar)
Sale de la [incidencia 10](https://github.com/Jowy05/JS-Craft/issues/10): hasta 166 jugadores falsos en un Galaxy S25+, con parones de 8 s que la app no enseñaba.

- **Parones**
  - **La causa**: cuando el juego necesitaba un trozo de mundo que no estaba hecho, se ponía a la cola detrás de lo que miraba cada jugador. Ahora va el primero.
    Con 20 jugadores a velocidad de élitros y los diez datapacks (Android virtual), pasa de 18 s parado a 2 s y de 30 a 15 ms por ciclo.
  - **Quién lo provocaba**: From The Fog, que obliga al servidor a esperar terreno. Sin él no hay ni una espera. La app lo avisa al añadirlo.
  - **La app los enseña**: «Sin respuesta desde hace 6 s» mientras duran (antes se quedaban puestos los 20 TPS), una línea en Actividad, el último en Rendimiento, los
    de la semana en Histórico y un aviso si se repiten con gente dentro. Los cuenta aunque el motor se los calle: solo apunta uno cada 15 s.
- **La RAM ya no crece sin parar al explorar.** Con datapacks de edificios subía hasta que Android cerraba la app. En un Redmi Note 11 Pro 5G, con nueve datapacks y 10 jugadores
  volando a velocidad de élitros más de 2 minutos, pasa de 2.140 a 779 MB, igual de fluido. Eran dos cosas del motor:
  - Lo que estaba por guardar esperaba a que no hubiera terreno que generar. Con gente explorando siempre lo hay, y se quedaba entero en la memoria.
  - Cada edificio generado se quedaba en la memoria para siempre. Ahora se va con su terreno y, si vuelve a hacer falta, se rehace igual.
- **Calor y modo noche no bajaban la visión.** El motor contestaba «aplicado» y no cambiaba nada hasta reiniciar. Ahora descarga mundo al momento (de 413 a 169 trozos con un
  jugador) y lo recupera después.
- **Memoria según el móvil**: a los de 6 GB o más les daba muy poca y el motor recortaba visión con 2 GB libres. Ahora son hasta 900 MB en uno de 4 GB, 1,6 GB en uno de 6, 2,4 en
  uno de 8 y 3 en uno de 12. Es un tope, no lo que gasta. Con el servidor encendido baja solo si al móvil le queda poca.
- **Los hilos que generan terreno ceden el paso al juego.** En Android esa parte del motor no se compilaba.
- **Pregeneración**: avance y tiempo restante en español, comprueba que cabe antes de empezar y una pausa pedida se respeta, también tras reiniciar. El espacio que pide está
  medido en un móvil: un radio de 1.000 bloques son 133 MB (el motor dice 61) y se hace en 76 segundos.
- **El terreno se carga en círculo** (`full-ring-shape = "circle"`), sin las esquinas que nadie ve. Lo que se mueve (animales, cultivos, redstone) es lo mismo. En el Note 11 Pro 5G, con
  30 jugadores corriendo y visión 12, tres vueltas de cada: un 6 % menos de tiempo y un 8 % menos de RAM. Volando con élitros tarda un 4 % más. No se toca en el perfil Vanilla ni si
  ya se había cambiado a mano. Idea de Elgeryy1.
- **Ahorro de energía**: si está puesto, sale un aviso en la pantalla del servidor y en el Test de salud, porque el procesador va más lento. Idea de Elgeryy1.
- **Seguridad**: quien hubiera pasado por modo creativo podía colar en el registro, con el nombre de un arma, un aviso falso o una dirección de túnel falsa.
- **Modo pánico**: al acabar la copia repasa que todos han quedado en Aventura. Con el servidor muy cargado se podía escapar quien estaba entrando.
- Un mismo tope de 100 jugadores en todas las pantallas.
- **Medido en móviles reales**: gráfica con el Note 8T, el Note 11 Pro 5G y el Galaxy S25+ en `tools/grafica`.
- **Pruebas**: 98 JUnit, 0 errores de Lint y la batería en vivo entera en Android 10 y 16 virtuales (28 escenarios, 271 comprobaciones en cada uno). El guardado del mundo, aparte:
  unas 9.800 partidas al azar contra un modelo y 310 apagados, sin perder nada.
- **Apuntado para cuando se suba a Soulshale beta.36** (salió el 22-12): ya trae parte del arreglo de la RAM. Quedan dos fallos raros del motor original, que solo saltan si no se puede
  comprimir un trozo: puede volver una versión vieja, y se pierden camas y puestos de aldeano.

## Novedades de `v0.6.2` (primera versión para descargar)
- **Un servidor nuevo con los datapacks marcados de fábrica no arrancaba.** La última versión de Towns and Towers trae una errata (`Snowy` en vez de `snowy`) y el motor se cerraba. Ahora ignora la propiedad desconocida, como hace Minecraft. Si otro datapack impide generar el mundo, la app dice cuál es. Arreglo de Elgeryy1 (PR #9).
- **El motor ya no lleva rutas del PC**: Rust dejaba escritas dentro del archivo las carpetas donde se compila, con el nombre de usuario. `build-soulshale-android.ps1` las cambia por `cargo` y `soulshale`.
- **Pruebas**: 83 JUnit, 0 errores de Lint y la batería en vivo entera en un Redmi Note 8T real con el motor nuevo: 26 escenarios, 247 comprobaciones, sin fallos. El escenario nuevo, `packs`, crea un servidor con los datapacks de fábrica y otro con los diez.
- **Medido en el Redmi Note 8T** (visión 8, simulación 6, bots volando 1 min): 8 jugadores, 20 TPS (20,6 ms por ciclo, 601 MB); 10 jugadores, 20 TPS (20,8 ms, 666 MB).

## Novedades de `v0.6.1` (probada a mano en un móvil real)
Se ha usado en un Redmi Note 8T tocando la pantalla, con un Minecraft de PC conectado por el Wi-Fi. Salieron tres cosas que las pruebas automáticas no veían:

- **«Atrás» con el servidor encendido** solo ofrecía apagarlo: sin kiosco no había forma de volver a la lista. Ahora vuelve y el servidor sigue encendido. Con la pantalla fijada, sigue pidiendo mantener pulsado.
- **Actividad**: cada copia salía dos veces, una en inglés y con la ruta interna de la app. Ahora sale una, con el nombre del archivo.
- **Copias fuera de la app**: si se elige Descargas en Android 10, pone «Descargas» y no «downloads».
- **Pruebas**: 83 JUnit y un escenario en vivo nuevo, `back`. Batería en vivo de 25 escenarios, dos vueltas sin fallos en Android 10 y 16 virtuales (222 comprobaciones cada una).
- **A mano en el Redmi Note 8T**: crear un servidor, entrar con Minecraft, mandar órdenes desde la app, kiosco puesto y quitado, panel web desde el PC, copia en Descargas, borrar el servidor, recuperarlo (el jugador aparece en el mismo sitio y sigue siendo operador) y las 22 pantallas. Sin cierres.
- **Túnel público**: responde desde Internet con su dirección de `soulshale.org`. Falta entrar con una cuenta verificada.

## Novedades de `v0.6.0` (ajuste al móvil, protecciones y copias fuera de la app)
- **Firma nueva**: la release lleva una clave propia y ya no la de depuración, así que **no se instala encima de la `0.5.3` ni de las anteriores**. Para conservar los mundos: «Exportar servidor completo», sacar el `.zip` del móvil, desinstalar, instalar e «Importar servidor completo». Comprobado: el mundo llega idéntico, fichero a fichero. Detalle en [FIRMA.md](FIRMA.md).
- **Rendimiento según el móvil** (`DeviceTuning`): los servidores nuevos usan visión 12 y simulación 8 en gama alta, y 8/6 en el resto, siempre con 3 hilos. Los que ya existen no cambian; en Recursos hay un botón «Ajustar a este móvil».
- **Protecciones**
  - Motor colgado: si deja de contestar, se cierra con `SIGKILL` y se reinicia solo, con el límite de reintentos de siempre. Antes el servidor seguía «en línea» y congelado.
  - En Android 10 la app se quedaba bloqueada con él (`LocalSocket.flush()` espera a que el motor lea). Ahora escribe sin `flush()` y con un límite de 2 s.
  - Calor: reduce la visión también cuando Android avisa de que el chip está muy caliente, sin esperar a la batería.
  - Batería: guarda y apaga también enchufado si el cargador no da abasto, y no se reanuda sin cargador por debajo del 15 %.
- **Copias**: automáticas cada 6 h en los servidores nuevos (guarda 5) y, en «Copias y migración», copia del servidor completo en una carpeta del móvil que sobrevive a desinstalar la app.
- **Datapacks de Modrinth**: solo se instalan si su SHA-512 es el que publica Modrinth.
- **Modo kiosco**: apagado de fábrica si el móvil no es Device Owner. Se respeta lo que ya se hubiera elegido.
- **Herramientas**: GitHub Actions pasa los tests, Lint y la compilación; el guion del motor detecta NDK, CMake, JDK y Rust.
- **Pruebas**: 82 JUnit (1 omitida en Windows por los enlaces simbólicos), 0 errores de Lint y las 22 pantallas recorridas con el servidor encendido. Batería en vivo de 24 escenarios: dos vueltas sin fallos en Android 10 y 16 virtuales, con los papeles cambiados, y una en un Redmi Note 8T real. Ahí salieron dos fallos, ya corregidos y repetidos:
  - Panel web: al rechazar una petición demasiado grande, a veces cerraba antes de que el otro lado leyera el motivo.
  - La prueba del modo noche no esperaba al saludo de bienvenida (fallo de la prueba, no de la app).
- **Medido en el Redmi Note 8T** (4 GB, Android 10, visión 8, bots volando sin parar 1 min): 20 TPS con 2 jugadores (28 ms por ciclo, 289 MB) y con 4 (19 ms, 644 MB). Batería a 28 °C.
- **Textos**: la app ya no nombra móviles concretos.

## Novedades de `v0.5.3` (revisión con el motor real encendido)
**Por qué salieron tantos fallos**: las pruebas en emulador de `0.2.0`–`0.5.2` usaban una APK sin `libsoulshale.so`; nada de lo que habla con el motor se había ejecutado desde `0.1.x`. Ahora el motor se compila también para x86_64 y las pruebas corren dentro de la app, con jugadores-bot.

- **Pérdida de datos**
  - «Limpiar copias antiguas» borraba `backups/objects/`, donde están los datos de TODAS las copias incrementales: ninguna se podía restaurar. Ahora solo cuenta `.manifest`/`.zip` y limpia únicamente lo que no usa ninguna copia.
  - Eliminar un servidor vaciaba la caché Vanilla común (`cache` es un enlace simbólico): los demás no arrancaban sin internet.
  - Se podía iniciar el servidor mientras se importaba un mundo. Ahora hay una reserva en exclusiva (`acquireStopped`) para importar, exportar, restaurar, clonar y borrar.
  - Descargar una copia desde el panel web daba un índice de texto, no la copia.
  - «Exportar a Vanilla» daba una carpeta o un mundo `.vwr`; ahora, un ZIP Anvil de verdad.
  - El paquete de migración metía 10 000 ficheros de caché y el otro móvil lo rechazaba por tamaño.
  - `jscraft.json`, `waypoints.json`… se escriben de forma atómica.
- **Seguridad**
  - Un jugador sin permisos podía falsear con `/me` o `/msg` la dirección del túnel y abrir un QR falso en el móvil.
  - Pánico y lista blanca se perdían al reiniciar. Ahora sobreviven, y cada jugador recupera su modo de juego.
  - Quitar «Modo Online» con el túnel puesto dejaba el servidor abierto a internet sin avisar.
  - Cualquiera en el Wi-Fi podía cerrar la app (y el servidor) con un JSON anidado, sin PIN.
- **Funcionamiento**
  - Órdenes de más de 5 s (y las lanzadas durante una copia) se ejecutaban dos veces.
  - Saludo, aviso de entrada y pánico se saltaban si el sondeo veía al jugador antes que el registro.
  - Títulos, barras y saludos con «/» no salían, aunque la app dijera que sí.
  - El reinicio automático no saltaba si el motor avisaba antes de caerse; «Detener» no cancelaba uno pendiente; un ajuste imposible entraba en bucle (ahora explica el motivo).
  - Ajustes hechos por consola (`soulshale config set`, `setidletimeout`) se borraban en cada arranque.
  - Modo noche: la pantalla se volvía a apagar cada 2,5 s y no dejaba ni desactivarlo.
  - La alerta «bloqueado por whitelist» no podía saltar nunca (el motor no lo registra): retirada.
  - Android 13+: nunca se pedía el permiso de notificaciones. Android 12+: la app se cerraba al reanudar en segundo plano.
- **Interfaz**: listas y consola ya no saltan al refrescar; los formularios no se borran al salir un momento; confirmación en lo destructivo; trabajo pesado fuera del hilo principal; la tecla MENÚ dejaba muerta la pantalla en Android 10; botón para quitar Device Owner.
- **Ficheros nuevos**: `core/SafeFiles.kt`, `core/EngineConfigFiles.kt` (fusiona `server.properties` y `soulshale.toml` sin pisar lo ajeno), `core/EngineLog.kt` (plantillas exactas del log), `ui/BaseActivity.kt`.
- **Pruebas**: 56 JUnit (1 omitida en Windows por los enlaces simbólicos; comprobada en Android), 0 errores de Lint, **192/192 comprobaciones en vivo × 2 pasadas** en Android 10 y 16 con los papeles cambiados, release con R8 instalada encima de una `0.5.2` con datos y Monkey de 1000 eventos en cada Android sin cierres.
- **Sin probar en móvil real**: consumo, calor, kiosco con Device Owner y túnel público.

## Novedades de `v0.5.2` (ronda 2 de pruebas destructivas, vistas custom y compatibilidad Android 13–15)
- **10 fallos adicionales detectados y corregidos**:
  - **Crash por `abs(Int.MIN_VALUE)` en avatares** ([PlayerAvatarView.kt](../app/src/main/java/dev/jowy05/jscraft/ui/views/PlayerAvatarView.kt)): cualquier nombre de jugador cuyo `hashCode()` sea `Int.MIN_VALUE` (ej. `"polygenelubricants"`) lanzaba `ArrayIndexOutOfBoundsException` al calcular `abs(hash) % 5`. Corregido con `hashCode() and 0x7FFFFFFF` y verificado en vivo en Android 10.
  - **`HoldToConfirmButton` roto si el usuario desactiva animaciones (`ANIMATOR_DURATION_SCALE == 0`)** ([HoldToConfirmButton.kt](../app/src/main/java/dev/jowy05/jscraft/ui/views/HoldToConfirmButton.kt)): `ValueAnimator` completaba en 0 ms con animaciones desactivadas, saliendo del modo kiosco al mínimo roce. Reescrito con bucle monotónico `SystemClock.uptimeMillis()` + `postOnAnimation` y curva `ease-in-out`.
  - **`SO_REUSEADDR` aplicado tarde en `ServerSocket`** ([LocalWebPanelServer.kt](../app/src/main/java/dev/jowy05/jscraft/core/LocalWebPanelServer.kt)): se configuraba tras hacer `bind()`, pudiendo fallar con `BindException` al reiniciar rápido con clientes en `TIME_WAIT`. Ahora hace `ServerSocket()` → `reuseAddress = true` → `bind(..., 64)`.
  - **Protección CSRF / DNS-rebinding, cabeceras de seguridad y límites de API** ([LocalWebPanelServer.kt](../app/src/main/java/dev/jowy05/jscraft/core/LocalWebPanelServer.kt)): validación de cabecera `Origin` frente a `Host` en todos los `POST` (`403`), cabeceras `X-Content-Type-Options: nosniff` y `X-Frame-Options: DENY`, validación `isValidServerId` en `start`/`stop`/`save`/`backup`, bloqueo de `tp @e` en waypoints, límite de `100` waypoints por servidor y saneado de puntos iniciales `.hidden.zip` en datapacks.
  - **Migración de Resource Pack local entre teléfonos** ([ServerRepository.kt](../app/src/main/java/dev/jowy05/jscraft/core/ServerRepository.kt), [ServerSettingsPanels.kt](../app/src/main/java/dev/jowy05/jscraft/ui/ServerSettingsPanels.kt)): al importar un servidor completo se reescribe automáticamente el slug `/rp/<newId>/<file>` y en **Pack de recursos** aparece el botón 1-toque **Actualizar URL a la IP actual** si cambió la IP de la red o de móvil.
  - **Compatibilidad Android 13/14+ y cero churn de RAM 24/7** ([ServerService.kt](../app/src/main/java/dev/jowy05/jscraft/core/ServerService.kt), [AdminAlertNotifier.kt](../app/src/main/java/dev/jowy05/jscraft/core/AdminAlertNotifier.kt), [JsCraftApp.kt](../app/src/main/java/dev/jowy05/jscraft/JsCraftApp.kt)): `ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE` en API 34+, `Context.RECEIVER_NOT_EXPORTED` en API 33+, caché única del bitmap del logo (evita decodificar `ic_app_logo` cada 2 s = `4,4 MB/min` menos de GC), saneado `NaN` en [HistoryChartView.kt](../app/src/main/java/dev/jowy05/jscraft/ui/views/HistoryChartView.kt) y [TpsSparklineView.kt](../app/src/main/java/dev/jowy05/jscraft/ui/views/TpsSparklineView.kt), parser más estricto en `parseSoulshalePlayersOutput` y filas `Ui.switchRow` pulsables en todo el ancho ([UiHelpers.kt](../app/src/main/java/dev/jowy05/jscraft/ui/UiHelpers.kt)).
- **Pruebas masivas (ronda 2)**: **40/40 tests JUnit** (`CoreLogicTest` 22 + `StressAndSecurityTest` 18: incluye QR versiones 1–10 + 450 B + emojis, CSRF, `Int.MIN_VALUE`, migración `/rp/`, límites exactos ZIP, notación científica, 24 h modo noche), **0 errores en Android Lint (`lintDebug`)**, **`node --check` 0 errores** en el JS del Panel Web, **`apksigner` + `zipalign -P 16` OK**, **Dalvik Heap `3,8 MB`** tras recorrer las 22 subpáginas y **35/35 ataques en vivo × 2 pasadas consecutivas** en Android 10 (recorrido completo de **22/22 pantallas de Ajustes** + **2 000 eventos Monkey UI** con dos semillas distintas `2026` y `9001`, **0 crashes**).

## Novedades de `v0.5.1` (auditoría destructiva y endurecimiento)
- **16 fallos reales detectados en ataque en vivo sobre Android 10 y corregidos de raíz**:
  - **ZIP-Bomb e inode exhaustion** ([ServerRepository.kt](../app/src/main/java/dev/jowy05/jscraft/core/ServerRepository.kt)): un `.zip` de `1,1 MB` descomprimía `1,1 GB` al importar mundo/servidor. Ahora `extractZipSafely` impone topes estrictos (`768 MB` descomprimidos, `25 000` archivos, anti Zip-Slip previo) y `importResourcePackZip` limita a `150 MB` con validación `http/https` en descarga remota.
  - **Path traversal y mutación silenciosa por `serverId`** ([ServerRepository.kt](../app/src/main/java/dev/jowy05/jscraft/core/ServerRepository.kt), [LocalWebPanelServer.kt](../app/src/main/java/dev/jowy05/jscraft/core/LocalWebPanelServer.kt)): validación estricta `isValidServerId` (`^[a-z0-9][a-z0-9_-]{0,40}$`) y eliminación del fallback silencioso en `resolveServerId` cuando llega un `serverId` explícito inválido.
  - **Inyección de comandos y suplantación por chat (chat spoofing)** ([ServerManager.kt](../app/src/main/java/dev/jowy05/jscraft/core/ServerManager.kt), [AdminAlertNotifier.kt](../app/src/main/java/dev/jowy05/jscraft/core/AdminAlertNotifier.kt)): bloqueo de `\r`/`\n`/espacios en objetivos de `/api/server/quick`, `ban-ip`, `pardon-ip`, `tp` y `runCommand`; las líneas de chat `<Jugador> ...` ya no pueden falsificar entradas, salidas, alertas de whitelist ni URLs de captcha.
  - **XSS en Panel Web Local** ([LocalWebPanelServer.kt](../app/src/main/java/dev/jowy05/jscraft/core/LocalWebPanelServer.kt)): `esc()` escapa comillas simples (`&#39;`), nuevo `escJs()` en manejadores `onclick` y escape completo de `p.dimension` / `p.since`.
  - **Resiliencia HTTP, Slowloris y carrera de archivos temporales** ([LocalWebPanelServer.kt](../app/src/main/java/dev/jowy05/jscraft/core/LocalWebPanelServer.kt)): cabeceras gigantes sin `\r\n\r\n` → `431`, `Content-Length` negativo → `400`, cuerpo JSON excesivo → `413`, `%ZZ` malformado → `400`, soporte `HEAD /rp/...` para clientes Minecraft, `ThreadPoolExecutor(16, 16)` con `allowCoreThreadTimeOut` + timeout de cabecera `2,5 s` + backlog `64` (responde en `5–6 ms` bajo 6 sockets Slowloris colgados), tope en mapas `sessions`/`failTracker` y temporales con `UUID` para eliminar colisiones en descargas paralelas (`20/20` simultáneas).
  - **Escape de `server.properties` y `soulshale.toml` + clamping** ([ServerRepository.kt](../app/src/main/java/dev/jowy05/jscraft/core/ServerRepository.kt)): bloqueo de inyección CRLF (`\r\n`) en `motd`/semilla y escape real de `\` y `"` en TOML (`bedrockPrefix`, `tunnelName`, `multiversion`), más clamping seguro en `loadServer`.
  - **Seguridad `NaN`/`Infinity`, overflows y concurrencia** ([TelemetryHistoryStore.kt](../app/src/main/java/dev/jowy05/jscraft/core/TelemetryHistoryStore.kt), [WorldStatsReader.kt](../app/src/main/java/dev/jowy05/jscraft/core/WorldStatsReader.kt), [ServerManager.kt](../app/src/main/java/dev/jowy05/jscraft/core/ServerManager.kt), [ServerDetailActivity.kt](../app/src/main/java/dev/jowy05/jscraft/ui/ServerDetailActivity.kt)): rechazo de filas CSV con `NaN`/`Infinity` (evita crash `JSONException` en `/api/history`), `NaN` ya no dispara falsas alertas ni envenena el coste eléctrico, `ThreadLocal<SimpleDateFormat>` en `ServerManager`, sumas saturadas y límite 4 MB en `WorldStatsReader`, `onNewIntent` y guardas `isFinishing`/`isDestroyed` en `ServerDetailActivity` y diálogos asíncronos.
- **Pruebas destructivas**: **32/32 tests JUnit** (`CoreLogicTest` 22 + [StressAndSecurityTest.kt](../app/src/test/java/dev/jowy05/jscraft/StressAndSecurityTest.kt) 10 con fuzzing de 500 casos de batería y martilleo de 8 hilos × 80 lecturas/escrituras) + **22/22 ataques en vivo en 2 pasadas consecutivas** en Android 10 (incluidos ZIP-bomb `1,1 GB`, Slowloris, tormenta de `20` peticiones HTTP paralelas, intents malformados y `300` eventos Monkey UI por pasada con **0 crashes**).

## Novedades de `v0.5.0`
- **Ban por IP (`ban-ip` / `pardon-ip`)** ([ServerDetailActivity.kt](../app/src/main/java/dev/jowy05/jscraft/ui/ServerDetailActivity.kt), [ServerManager.kt](../app/src/main/java/dev/jowy05/jscraft/core/ServerManager.kt), [LocalWebPanelServer.kt](../app/src/main/java/dev/jowy05/jscraft/core/LocalWebPanelServer.kt)):
  - Sección **IPs baneadas** dentro de **Jugadores → Baneados** (lee `banned-ips.json` y desbanea con `/pardon-ip` en 1 toque), botón **`+ Banear IP (o jugador conectado)`**, botón **`Ban IP`** directo en la ficha del jugador y acción rápida **`Ban IP`** en el Panel Web Local.
- **Barra superior de anuncios en pantalla (`/bossbar`)** ([ServerAdminPanels.kt](../app/src/main/java/dev/jowy05/jscraft/ui/ServerAdminPanels.kt), [ServerManager.kt](../app/src/main/java/dev/jowy05/jscraft/core/ServerManager.kt)):
  - Gestiona una BossBar persistente (`jscraft:announce`) con texto, presets rápidos, 6 colores, 4 estilos (`Continua / 6 / 10 / 20`) y progreso `0–100 %`; se reasigna automáticamente a `@a` cuando entra cualquier jugador nuevo. Accesible desde **Actividad → BossBar**, **Ajustes → Barra superior (BossBar)** y el **Panel Web Local** (`POST /api/bossbar`).
- **Gestor de Resource Pack del servidor (`resource-pack` en `server.properties`)** ([ServerSettingsPanels.kt](../app/src/main/java/dev/jowy05/jscraft/ui/ServerSettingsPanels.kt), [ServerRepository.kt](../app/src/main/java/dev/jowy05/jscraft/core/ServerRepository.kt), [LocalWebPanelServer.kt](../app/src/main/java/dev/jowy05/jscraft/core/LocalWebPanelServer.kt)):
  - Configura URL pública HTTPS o sube un `.zip` local servido directo desde el teléfono en `GET /rp/<serverId>/<archivo>` (solo lectura, sin PIN para Minecraft, con validación exacta del archivo configurado y protección anti path-traversal), cálculo automático de **SHA-1** (local o remoto), interruptor **Obligatorio al entrar**, mensaje de aviso (`resource-pack-prompt`) y escape correcto de `server.properties` (`http\://...`).
- **Migración completa de servidor en 1 archivo (de un móvil a otro)** ([ServerRepository.kt](../app/src/main/java/dev/jowy05/jscraft/core/ServerRepository.kt), [AppSettingsActivity.kt](../app/src/main/java/dev/jowy05/jscraft/ui/AppSettingsActivity.kt)):
  - **Exportar servidor completo (.zip)** desde **Ajustes → Copias y migración** o sin cables desde el **Panel Web Local** (`GET /api/files/download?kind=bundle`): empaqueta `jscraft-bundle.json`, `world/`, `jscraft.json`, datapacks, waypoints, ops/whitelist/bans, `server-icon.png` y `resourcepacks/` omitiendo `cache/`, `logs/` y `backups/`.
  - **Importar servidor completo (.zip)** en 1 toque en **Ajustes de JS-Craft** (anti Zip-Slip, resuelve colisiones de slug/puerto y reenlaza `shared_cache`). Selectores `.zip` ajustados con `EXTRA_MIME_TYPES` ampliado para compatibilidad total con el explorador de MIUI.
- **Notificaciones inteligentes en el móvil (alertas de admin)** ([AdminAlertNotifier.kt](../app/src/main/java/dev/jowy05/jscraft/core/AdminAlertNotifier.kt), [ServerAdminPanels.kt](../app/src/main/java/dev/jowy05/jscraft/ui/ServerAdminPanels.kt)):
  - Canal Android dedicado `jscraft_admin_alerts` independiente del servicio en primer plano para: entrada/salida de jugadores, TPS bajos (`< 15 TPS`, 30 s de cortesía inicial, cooldown 5 min), temperatura alta (`>= 42 °C`, cooldown 10 min) y bloqueados por lista blanca (cooldown 30 s por jugador), con botón de prueba inmediata.
- **Pruebas**: **22/22 tests unitarios** (`CoreLogicTest`), **8/8 pruebas HTTP reales** en ambas pasadas (incluido `/rp/` sin PIN + SHA-1 exacto, bloqueo `404`/`400` de archivos no configurados y path traversal, descarga del paquete completo de migración `.zip` y `POST /api/bossbar`), verificación de notificación real en `jscraft_admin_alerts`, escape real en `server.properties` y **2 pasadas visuales** en Android 10 (0 crashes).

## Novedades de `v0.4.1`
- **Nuevo icono oficial de la app (`JS-Server.png`)**: integrado como icono adaptativo sin costuras (`#0C0B13` + capa frontal difuminada escalada al 72 % para encuadre limpio tanto en cuadrados redondeados MIUI como en círculos Android en todas las densidades `mdpi`–`xxxhdpi`), iconos legacy y logotipo grande en la notificación persistente de [ServerService.kt](../app/src/main/java/dev/jowy05/jscraft/core/ServerService.kt).

## Novedades de `v0.4.0`
- **Salón de la Fama (ranking de jugadores sin plugins)** ([WorldStatsReader.kt](../app/src/main/java/dev/jowy05/jscraft/core/WorldStatsReader.kt)):
  - Lee directamente `world/players/stats/<uuid>.json` y `world/stats/<uuid>.json` (más `usercache.json`, `ops.json`, `whitelist.json` y `known_players.json`) sin consumir RAM del servidor.
  - Ordenable por **Tiempo jugado**, **Bloques picados**, **Diamantes**, **Mobs derrotados** y **Distancia recorrida**, visible tanto en la app (**Ajustes → Salón de la Fama** / chip **Fama**) como en el **Panel Web Local** (`GET /api/stats`).
- **Dormir 1 solo jugador (`players_sleeping_percentage`)** ([ServerSettingsPanels.kt](../app/src/main/java/dev/jowy05/jscraft/ui/ServerSettingsPanels.kt)):
  - Selector directo en **Ajustes → Reglas** con **`1 jugador (1 %)`**, **`Mitad (50 %)`** y **`Todos (100 %)`** aplicado en vivo sin reiniciar.
- **Gestor de Waypoints / Puntos de interés + pines en el Radar 2D** ([ServerAdminPanels.kt](../app/src/main/java/dev/jowy05/jscraft/ui/ServerAdminPanels.kt), [LocalWebPanelServer.kt](../app/src/main/java/dev/jowy05/jscraft/core/LocalWebPanelServer.kt)):
  - Captura en 1 toque la posición `(X, Y, Z)` y dimensión actual de cualquier jugador conectado (o añade coordenadas manuales) en `waypoints.json`, teletransporte cruzado entre dimensiones (`execute in minecraft:<dim> run tp`), y renderizado con marcadores `◆` + botón `TP @a` en el **Radar 2D** del Panel Web.
- **Saludo automático de bienvenida (sin kit)** ([ServerManager.kt](../app/src/main/java/dev/jowy05/jscraft/core/ServerManager.kt)):
  - Mensaje por defecto **`"Bienvenido al server gracias por confiar en JS-Servers"`** con `/title`, chat dorado `/tellraw` y sonido `/playsound` (configurable en **Ajustes → Acceso**: 1.ª entrada o cada entrada, texto editable y botón **Probar saludo ahora**).
- **Transferencia de archivos sin cables en el Panel Web Local** ([LocalWebPanelServer.kt](../app/src/main/java/dev/jowy05/jscraft/core/LocalWebPanelServer.kt)):
  - Descarga directa en streaming de `latest.log`, copias de seguridad (`.zip`) y el mundo completo (`.zip`), más subida por streaming (~16 KB RAM) de **datapacks `.zip`** (hasta 64 MB, con `/reload` automático si está en línea) y **mundos `.zip`** (hasta 256 MB, con anti-Zip-Slip y respaldo previo `world_prev_*`).
- **Invitación lista para WhatsApp / Discord** ([ServerRepository.kt](../app/src/main/java/dev/jowy05/jscraft/core/ServerRepository.kt)):
  - Tarjeta formateada con dirección del túnel, puerto Bedrock si está activo, versiones (`Java 1.20 – 26.4.1`), modo/dificultad y packs activos; accesible desde **Actividad → Invitar**, **Conexión → Compartir invitación** y el botón **Copiar invitación** del Panel Web.
- **Temporizador de apagado y apagado por inactividad (desactivados por defecto)** ([ServerManager.kt](../app/src/main/java/dev/jowy05/jscraft/core/ServerManager.kt), [ServerAdminPanels.kt](../app/src/main/java/dev/jowy05/jscraft/ui/ServerAdminPanels.kt)):
  - Activables bajo demanda en **Mantenimiento y Pánico** (`30m / 1h / 2h / 3h / Off` con avisos en chat a `15 / 5 / 1 min`, más *«Apagar cuando se vayan todos»* `15 / 30 / 60 min / Off`, siempre `Off` por defecto).
- **Modo Noche / Ahorro silencioso por horario** ([ServerManager.kt](../app/src/main/java/dev/jowy05/jscraft/core/ServerManager.kt), [ServerSettingsPanels.kt](../app/src/main/java/dev/jowy05/jscraft/ui/ServerSettingsPanels.kt)):
  - Configurable en **Modo kiosco** y **Ajustes de JS-Craft** (ej. `02:00 – 10:00`): cuando no hay nadie conectado reduce la distancia de visión/simulación y atenúa la pantalla; **en el instante en que entra cualquier jugador restaura todo a la normalidad**.
- **Histórico 24 h / 7 días con batería y consumo eléctrico** ([TelemetryHistoryStore.kt](../app/src/main/java/dev/jowy05/jscraft/core/TelemetryHistoryStore.kt), [HistoryChartView.kt](../app/src/main/java/dev/jowy05/jscraft/ui/views/HistoryChartView.kt)):
  - Registra cada 5 min en `telemetry_history.csv` (máx. 7 días) TPS, RAM, jugadores, temperatura, batería `%`, estado enchufado, corriente `mA` y potencia real en enchufe `W`, con gráficas nativas en Android y en el Panel Web (`GET /api/history`) más energía (`Wh`) y coste estimado (`€`) del período.
- **Pruebas**: **20/20 tests unitarios** (`CoreLogicTest`), **10/10 pruebas HTTP reales** contra el Panel Web (incluyendo subida real de datapack `.zip`, descarga de `latest.log` y backup `.zip`, `/api/radar` con waypoints, `/api/stats`, `/api/history` y `/api/invite`) y **2 pasadas visuales** en Android 10 (0 crashes).

## Novedades de `v0.3.0`
- **Red externa activada por defecto en todos los servidores**:
  - `ServerConfig` y `CreateServerActivity` activan ahora el túnel oficial de Soulshale (`*.tunnel.soulshale.org`) por defecto (sin abrir puertos en el router).
  - Migración automática única al arrancar (`migrateEnableTunnelByDefault` en `ServerRepository.kt`) que activa `tunnelEnabled = true` (y `tunnelConfirmOffline = true` si `onlineMode = false`) en servidores ya existentes, respetando después si el usuario lo desactiva manualmente.
- **Selector Vanilla / Modpack (Top 10 Modrinth) y semillas curadas al crear servidor** ([CreateServerActivity.kt](../app/src/main/java/dev/jowy05/jscraft/ui/CreateServerActivity.kt), [ModrinthCatalog.kt](../app/src/main/java/dev/jowy05/jscraft/core/ModrinthCatalog.kt)):
  - Selector de 2 modos (**Vanilla** vs **Modpack (Top 10)**) con los **10 datapacks más descargados de Modrinth verificados para `26.4 / 26.4.1`** (`Dungeons and Taverns`, `Towns and Towers`, `Trek`, `Structory: Towers`, `Structory`, `Spawn Animations`, `From The Fog`, `Nullscape`, `Hopo Better Underwater Ruins`, `Amplified Nether`), 100 % compatibles con Soulshale Vanilla (cero mods requeridos en el cliente), con presets rápidos (*Aventura (5)* / *Los 10* / *Ninguno*), consulta en vivo a la API de Modrinth + CDN fallback verificado y validación de cabecera ZIP al descargar en `world/datapacks/`.
  - Instalador **Catálogo Top 10 Modrinth** + botón **Recargar (`/reload`)** también disponible para servidores existentes en **Ajustes → Datapacks**.
  - Botón **Elegir semilla recomendada (26.4.1)** con 6 semillas curadas (aldea en spawn, cerezos, isla survival, picos nevados, biomas variados…).
- **Radar 2D en vivo en el Panel Web Local** ([LocalWebPanelServer.kt](../app/src/main/java/dev/jowy05/jscraft/core/LocalWebPanelServer.kt)):
  - Nuevo endpoint `GET /api/radar` protegido por PIN que consulta `data get entity <jugador> Pos` + `soulshale players` y dibuja un radar 2D `<canvas>` en tiempo real (coordenadas `(X, Z)`, caras de Minecraft, filtro por dimensión Overworld/Nether/End, zoom `+/-`/`Auto`, marca de spawn `(0, 0)` y píldoras con `(X, Y, Z)`), más botones rápidos de **Modo Pánico** y **Limpiar ítems** desde el navegador.
- **Mantenimiento, Escudo Anti-Grief (Modo Pánico), Limpieza segura y WorldBorder** ([ServerAdminPanels.kt](../app/src/main/java/dev/jowy05/jscraft/ui/ServerAdminPanels.kt), [ServerManager.kt](../app/src/main/java/dev/jowy05/jscraft/core/ServerManager.kt)):
  - **Modo Pánico** en 1 toque: activa `whitelist on`, cambia a los jugadores no-OP a `gamemode adventure`, guarda el mundo, crea una copia de seguridad `panic-*` y avisa en rojo en el chat; botón de desactivación con opción de mantener o abrir la whitelist.
  - **Limpieza segura de lag**: limpiar ítems del suelo con aviso previo de 10 s en el chat (`kill @e[type=minecraft:item]`), limpiar solo mobs hostiles (respetando aldeanos y mascotas) y curar/alimentar a todos.
  - **Borde del mundo (`/worldborder`)**: consultar tamaño actual, presets `1000 / 2000 / 4000 / 10k / Libre` y centrar en `(0, 0)`.
- **Rotar servidor en 1 toque**: cambia limpiamente de un servidor encendido a otro (guarda y detiene el actual y arranca el elegido automáticamente), desde **Inicio**, la barra rápida de **Actividad**, **Mantenimiento** y **Ajustes**.
- **Auto-reanudación inteligente al volver la luz o el Wi-Fi (solo si ya estaba encendido)**:
  - `AppPrefs.wasServerRunningServerId` solo se borra al detener manualmente; si hubo corte de corriente, apagado de emergencia por batería crítica o caída de Wi-Fi, `PowerAndNetworkReceiver`, `BootReceiver` y el `NetworkCallback` Wi-Fi de `JsCraftApp` relanzan automáticamente ese servidor cuando vuelve la corriente o el Wi-Fi (configurable en **Modo kiosco** y **Ajustes de JS-Craft**).
- **Test de salud en 1 toque**: semáforo verde/ámbar/rojo con señal Wi-Fi (`dBm` y `Mbps`), latencia TCP real a internet, estado del túnel, RAM libre, almacenamiento libre, batería/temperatura y estabilidad Android/MIUI (con accesos directos para corregir avisos).
- **Pruebas**: **16/16 tests unitarios** (`CoreLogicTest`), **6/6 pruebas HTTP reales** contra el Panel Web + Radar 2D (`/`, `/api/radar` 401 sin PIN, 403 PIN erróneo, login 200, `/api/overview`, `/api/radar` 200), descarga real en vivo desde Modrinth (`amplified-nether.zip`, 87 KB), migración automática de túnel verificada en discos de servidores existentes y **2 pasadas visuales** en Android 10 (0 crashes).

## Novedades de `v0.2.0`
- **Herramientas avanzadas de Soulshale con interfaz nativa** ([ServerAdminPanels.kt](../app/src/main/java/dev/jowy05/jscraft/ui/ServerAdminPanels.kt)):
  - **Pregenerador de mundo (`soulshale pregen`)**: dimensión, radio en bloques (`500`–`10000`), forma (`circle`/`square`), cálculo de coste, confirmación 1-toque, estado, pausar/reanudar/cancelar e interruptor `pregen.idle` en reposo.
  - **Detector de lag (`soulshale lag`)**: análisis de `15 s` / `30 s` y rankings en vivo por `Chunks`, `Entidades`, `Bloques` y `Mundos`, más `soulshale status`.
  - **Tareas programadas (`soulshale schedule`) y reinicios con cuenta atrás**: crear/ejecutar/pausar/eliminar tareas (reinicio diario, copia periódica, anuncio o comando), preservando `[schedule]` y `[pregen]` en `soulshale.toml` al editar otros ajustes; soporte nativo al código de salida `75` (`soulshale restart`) para rearranque automático.
- **Ping de jugadores y acciones rápidas de admin**:
  - Lectura de ping en `ms`, versión de cliente y dimensión vía `soulshale players`, visible en **Jugadores** y en la ficha de cada jugador.
  - Ficha de jugador ampliada con **Creativo / Survival / Espectador**, **TP a jugador o coordenadas** y **Dar objeto** (presets + personalizado).
  - Barra horizontal de **Acciones rápidas** en **Actividad** (`Día`, `Despejar`, `Anuncio /title`, `Lag`, `Pregen`, `Panel Web`).
- **Supervivencia 24/7 del móvil**:
  - **Apagado limpio de emergencia por batería crítica** (`4 %` por defecto, configurable `3/4/5 %` u `Off`): avisa en rojo por el chat, guarda el mundo y detiene Soulshale limpiamente antes de que Android corte corriente.
  - **Protección térmica automática** (`44 °C` por defecto, histéresis de `4 °C`): reduce en caliente `performance.distances.view-distance` a `4` y `simulation-distance` a `3`, pausa pregen y restaura automáticamente al enfriarse a `<= 40 °C`.
  - **Watchdog ante crash**: relanza automáticamente tras `5 s` si Soulshale muere con error inesperado (máx. 3 reintentos en 10 min; respeta detención manual y apagado de emergencia).
- **Panel web local en el Wi-Fi con PIN** ([LocalWebPanelServer.kt](../app/src/main/java/dev/jowy05/jscraft/core/LocalWebPanelServer.kt)):
  - Servidor HTTP puro `java.net.ServerSocket` (~0,5 MB RAM, cero librerías externas), login por PIN en tiempo constante con anti fuerza bruta, cookie `HttpOnly; SameSite=Strict`, código QR en la app, dashboard en vivo (TPS, RAM, batería, gasto eléctrico, jugadores con cara y ping + OP/Creativo/Survival/Expulsar, acciones rápidas y consola interactiva).
- **Gestión de mundos, icono y espacio**:
  - **Importar mundo `.zip` de PC / Vanilla** (anti Zip-Slip, detección automática de `level.dat`, respaldo previo `world_prev_*` y detección automática Anvil vs `.vwr`).
  - **Clonar servidor** (solo configuración o con mundo completo, asignando puerto libre).
  - **Editor de `server-icon.png`** desde la galería (recorte cuadrado centrado + escalado limpio `64×64 PNG`).
  - **Almacenamiento**: desglose real en MB/GB (Mundo, Copias, Logs, Caché Vanilla, Libre del móvil) + botones para limpiar logs antiguos y podar copias antiguas.
- **Pruebas**: **11/11 tests unitarios** en `CoreLogicTest`, **5/5 pruebas HTTP reales** contra el Panel Web Local (`200`, `401`, `403`, login `200`, `overview` JSON en vivo) y **2 pasadas visuales** en Android 10 (API 29) con 0 crashes.

## Novedades de `v0.1.2`
- **Permisos de Operador (OP / comandos) y gamerules `26.4.1` corregidos**:
  - En la ficha de jugador (`Jugadores → <jugador>`), los interruptores **Operador** y **Lista blanca** aplican ahora el comando al instante contra Soulshale, esperan su respuesta real, muestran el resultado traducido al español y actualizan la lista al terminar (ya no fallan silenciosamente si se vuelve atrás ni hacen race condition con `refreshPlayersList()`).
  - En **Operadores / Lista blanca / Baneados → `+ Añadir jugador`**, comprueba que el servidor esté en línea, auto-resuelve las mayúsculas/minúsculas exactas si el jugador está conectado y muestra la respuesta real de Soulshale.
  - Detección explícita de desajuste de mayúsculas en **modo sin verificar (`online-mode=false`)**: si `ops.json` tenía `"jugador..."` pero el jugador entró como `"JugaDor..."`, JS-Craft ya no muestra un falso positivo de Operador — avisa del distinto UUID y lo corrige al pulsar Operador.
  - Escrito explícitamente `op-permission-level=4` y `function-permission-level=2` en `server.properties`.
  - Corregido **Ajustes → Reglas** para usar los nombres reales `snake_case` de Minecraft `26.4.1` (`keep_inventory`, `advance_time`, `advance_weather`, `spawn_mobs`, `mob_griefing`, `pvp`, `command_blocks_work`, `send_command_feedback`, `immediate_respawn`, `natural_health_regeneration`, `tnt_explodes`, `show_death_messages`).
- **Cálculos de batería reales corregidos para Xiaomi / Qualcomm (`pmi632`)**:
  - Detectado en vivo en el Redmi Note 8T que `BATTERY_PROPERTY_CHARGE_COUNTER` queda fijo en la capacidad total aprendida (`3963 mAh` tanto al 90 % como al 95 % y 96 %). Ahora se lee la capacidad de diseño vía `PowerProfile`, se detecta cuando el contador reporta capacidad total y se calcula `remainingMah = fullMah * pct / 100`.
  - Detector fijo de microamperios (`>= 15 000`) para evitar que lecturas bajas en goteo (p. ej. `5000 µA`) se interpreten como `5000 mA`, media recortada de 60 muestras (~2,5 min), ventana de estabilización de 10 s tras desenchufar, calibración persistida en `AppPrefs` y contraste con caída real de `%`.
  - Fila `Consumo / carga` de **Rendimiento** rediseñada para mostrar `Descarga / Cargando · X / Y mAh` sin recortes ni saltos de línea.
- **Nuevo apartado `Ajustes → Gasto eléctrico` (y acceso desde `Rendimiento`)**:
  - Calcula consumo del teléfono (`W`), consumo real en enchufe (eficiencia ~80 % + 0,2 W del cargador de 67 W en baja carga), kWh y coste diario/mensual/anual usando por defecto la media PVPC España 2026 con impuestos (`0,204 €/kWh`), editable junto a horas/día (`1–24 h`) y modo de pantalla (`Pantalla` vs brillo normal), o usando la corriente real calibrada del propio móvil.
- **Protección automática por batería baja (`< 10 %`)**:
  - Activada por defecto (configurable en **Gasto eléctrico**, **Modo kiosco** y **Ajustes de JS-Craft**): cuando el móvil baja del 10 % sin enchufar y el servidor está en línea, auto-guarda el mundo inmediatamente y cada 10 minutos mientras siga por debajo del 10 %, avisando en rojo por el chat de Minecraft (`tellraw @a` con fallback a `say`) del `%` restante.
- **Pruebas**: 7 tests unitarios en `CoreLogicTest` (`testDebugUnitTest` 100 % verde) + 2 pasadas visuales en emulador Android 10 (API 29) con 0 crashes.

## Novedades de `v0.1.1`
- **Jugadores conectados en vivo + caras reales de skin**:
  - Corregida la detección de entrada/salida con el formato real de Soulshale (`<nombre>[<ip>] logged in` y `<nombre> lost connection:`), más sincronización silenciosa vía `/list uuids` por socket de control `@jscraft-<id>` para que la pestaña **Jugadores** y la cabecera muestren siempre los conectados en vivo.
  - Nuevo `SkinAvatarCache` ligero (sin dependencias externas, caché en disco en `cache/avatars/` ~300 B por skin + `LruCache` en RAM) que descarga la cabeza real de Minecraft con capa de sombrero (`mc-heads.net` + fallback directo a API oficial de Mojang) y la dibuja con píxeles 100 % nítidos (`isFilterBitmap = false`).
- **Batería y autonomía estimada sin enchufar**:
  - Lectura real de `BatteryManager` (`CHARGE_COUNTER` en mAh, `CURRENT_NOW`/`CURRENT_AVERAGE` en mA con media móvil de 16 muestras y fallback por caída real de `%` / perfil de carga).
  - Visible en tarjeta rápida de **Actividad**, en **Rendimiento** (*Batería*, *Autonomía sin enchufar*, *Consumo / carga*, *Temperatura*), en la pantalla negra **Pantalla** y en **Ajustes de JS-Craft**.

## Arquitectura y decisiones clave

- **UI ultraligera 100 % nativa Android Framework + Kotlin + XML Views** (cero Jetpack Compose, cero Material3, cero AndroidX pesados) para dejar toda la RAM posible al servidor.
- **Port limpio de Soulshale a Android ARM64** (`native/android-port.patch`, 44 archivos, +902/-108 líneas; script reproducible `native/build-soulshale-android.ps1`). Además de los arreglos de cada versión:
  - Registro del target `aarch64-linux-android` en `soulshale-abi`.
  - Habilitación de lectura de CPU/RAM (`/proc/meminfo`, afinidad) y defaults de `mimalloc` para `target_os = "android"`.
  - Sustitución de `fs::hard_link` (bloqueado por SELinux `neverallow` en Android 10+) por `rename`/copia segura en `soulshale-storage` (`vwr.rs`, `format/journal.rs`, `files.rs`).
  - Soporte de socket Unix en espacio abstracto (`@jscraft-<id>`) con comprobación obligatoria de mismo UID por `SO_PEERCRED` en `soulshale/src/control.rs` y `main.rs`, eliminando cualquier bloqueo SELinux de `sock_file` en disco.
- **Caché Vanilla compartida**: `filesDir/servers/<id>/cache` enlaza simbólicamente a `filesDir/shared_cache` para que Mojang Vanilla `26.4.1` y `hardware.toml` solo se descarguen/calibren una vez para todos los servidores del teléfono.
- **Modo kiosco + ForegroundService**: `KioskManager` (Lock Task Mode, `setSustainedPerformanceMode`, suspensión opcional de apps con Device Owner), `ServerService` (`PARTIAL_WAKE_LOCK` + `WifiLock`), pantalla negra AMOLED `Pantalla` con anti-burn-in y cierre seguro por pulsación de 3 s (`Detener y salir`).

## Resultados medidos y verificación (dos pasadas)

### Motor Soulshale nativo en Redmi Note 8T (Android 10 / MIUI 12, 4 GB RAM)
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

## Cómo recompilar

Paso a paso, en [COMPILAR.md](COMPILAR.md): el motor, el lanzador de Java de los servidores con mods y la APK, firmada con la clave de `keystore.properties` ([FIRMA.md](FIRMA.md)).

Para el modo kiosco sin el aviso de Android hace falta que la app mande en el móvil: en uno vacío y dedicado al servidor,
`adb -s <serie> shell dpm set-device-owner dev.jowy05.jscraft/.kiosk.JsCraftDeviceAdminReceiver`. En MIUI hay que activar antes *Depuración USB (Ajustes de seguridad)*.
