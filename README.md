<p align="center">
  <img src="docs/img/portada.jpg" alt="JS-Craft: convierte un móvil Android en un servidor de Minecraft. Diez jugadores en un Redmi Note 8T, a 20 TPS y con 666 MB de RAM.">
</p>

<p align="center">
  <a href="https://github.com/Jowy05/JS-Craft/releases/latest"><img src="docs/img/descargar.png" width="270" alt="Descargar la APK"></a>
</p>

JS-Craft crea un servidor de Minecraft dentro de un móvil, lo enciende y lo administra. Tus amigos entran desde su casa y tú no abres puertos en el router.

Por dentro lleva [Soulshale](https://github.com/hthoene/soulshale), un servidor para Minecraft 26.4.1 escrito en Rust que gasta mucho menos que el oficial.

**Está en beta (0.6.2).** La hemos probado en un Redmi Note 8T (Android 10), un Redmi Note 11 Pro 5G (Android 13), un Galaxy S25+ (Android 17) y emuladores con Android 10 y 16.

## Descargarla

Necesitas Android 10 o más nuevo y un móvil ARM de 64 bits. La descarga son 28 MB.

1. [Descarga el archivo `.apk`](https://github.com/Jowy05/JS-Craft/releases/latest) en el móvil y ábrelo. Si Android pide permiso para instalar apps desde el navegador, acéptalo.
2. Crea un servidor y enciéndelo.
3. Pasa a tus amigos la dirección que aparece en pantalla.

## Así es la app

![Cuatro pantallas de la app: crear un servidor, la lista de servidores con uno encendido, los jugadores conectados y los ajustes.](docs/img/pantallas.jpg)

- **Servidores**: vanilla o con datapacks de Modrinth. Se pueden clonar, y también importar mundos que ya tengas.
- **Jugadores**: lista blanca, operadores, baneos y reglas del mundo.
- **Copias de seguridad** cada 6 horas, y otra completa en una carpeta fuera de la app si quieres.
- **Todo a la vista**: TPS, RAM, temperatura, batería y lo que gasta de luz.
- **Día y noche**: guarda y apaga si queda poca batería, baja el ritmo si el móvil se calienta, y tiene modo noche y modo kiosco.

También se maneja desde el navegador del PC, con PIN y solo dentro de tu Wi-Fi:

![El panel web: TPS, RAM, batería y gasto arriba, los botones de control y un radar con la posición de cada jugador.](docs/img/panel-web.jpg)

*Las capturas son de un emulador con jugadores de prueba.*

## Qué rinde

![Tres móviles con 2, 4, 8 y 10 jugadores. Sin mods, los tres van a 20 TPS. Con 12 mods ligeros y 10 jugadores, un Redmi Note 8T baja a 15 TPS y un Redmi Note 11 Pro 5G sigue a 20. Con 270 mods, el primero va de 14 a 8 TPS y el segundo, de 20 a 17.](docs/img/limites.png)

- **10 jugadores a 20 TPS, el máximo, con 666 MB de RAM** en un móvil de 4 GB. La batería no pasó de 30 °C. Son pruebas de un minuto: con partidas largas gastará más.
- **Frente al servidor oficial**, con 10 jugadores en el mismo PC, gasta 3 veces menos RAM y 5 veces menos procesador. Vacío, 14 veces menos RAM.
- **Al límite**, con jugadores falsos: 55 a la vez en un Redmi Note 11 Pro 5G y unos 120 en un Galaxy S25+ ([así fue la prueba](https://github.com/Jowy05/JS-Craft/issues/10)), a 19-20 TPS.
- ¿Lo has medido en otro móvil? [Añádelo a la gráfica](tools/grafica/LEEME.md).

## Cómo está construida

![Tus amigos entran por el túnel, que llega al motor. Dentro del móvil, la app manda en el motor y el motor guarda el mundo. Desde el PC se maneja la app.](docs/img/como-funciona.png)

- **El motor y la app son dos programas.** Se hablan por un socket local, así que un fallo del servidor no cierra la app. Si el motor deja de contestar, la app lo cierra y lo vuelve a encender.
- **La app va ligera a propósito**: Kotlin con las vistas de Android de siempre, sin Compose ni AndroidX. La RAM es para el servidor.
- **El motor es Soulshale con un parche pequeño** para que funcione en Android: [`native/android-port.patch`](native/android-port.patch).
- **El túnel es el de Soulshale.** Da una dirección pública sin tocar el router.

| Carpeta | Qué hay |
|---|---|
| `app/` | La app |
| `native/` | El parche de Soulshale y los guiones que lo compilan |
| `native/experimentos/` | El prototipo para mods. No forma parte de la app |
| `tools/pruebas-en-vivo/` | Pruebas con el motor encendido y jugadores falsos |
| `tools/grafica/` | La gráfica de arriba |
| `docs/` | [Qué cambió en cada versión](docs/ESTADO.md), [cómo compilarla](docs/COMPILAR.md), [la firma](docs/FIRMA.md) y [los mods](docs/TRADUCTOR-MODS.md) |

## ¿Y los mods?

**La app todavía no carga mods.** Lo que hay es un prototipo aparte que traduce el servidor oficial, con Fabric y sus mods, al formato de Android. Ya funciona en un móvil de verdad:

![Tres capturas jugando en un servidor dentro de un Redmi Note 8T: monstruos mutantes y máquinas de Create y Tech Reborn, un campo de lavanda de Biomes O' Plenty y un zombi mutante.](docs/img/mods.jpg)

| Qué se ha probado | Mods | Cómo fue |
|---|---|---|
| **12 ligeros** | Lithium, FerriteCore, Collective, Jade, Chunky, FallingTree, No Chat Reports, AppleSkin, Simple Voice Chat, Healing Campfire, Village Spawn Point y Fabric API | 20 TPS con 8 jugadores y 15 con 10. En el Note 11 Pro 5G, 20 con 10 |
| **8 que añaden mundo** | Biomes O' Plenty, Enderscape, Mutant Monsters, Farmer's Delight, Waystones, Traveler's Backpack, Ecologics y Advanced Netherite | Va bien con 1 o 2 jugadores. Lo que más cuesta es estrenar terreno |
| **Un paquete de 270** | [The Solar Apocalypse](https://modrinth.com/modpack/the-solar-apocalypse), con Create y Tech Reborn | Cargan todos, pero no va fluido: 14 TPS con 2 jugadores y 8 con 10. En el Note 11 Pro 5G, 20 y 17 |
| **Solo ver si arrancan** | 297 mods de Fabric, en un Android virtual | Arrancan 286 |

Los tres primeros, en un Redmi Note 8T; el de 12 y el de 270, también en un Redmi Note 11 Pro 5G. De NeoForge y Forge no hay nada hecho.

En este repositorio no hay ningún mod: son de sus autores y se bajan de sus páginas. Cómo funciona el prototipo y qué le falta, en [docs/TRADUCTOR-MODS.md](docs/TRADUCTOR-MODS.md); lo último, en la [PR 8](https://github.com/Jowy05/JS-Craft/pull/8).

## Compilarla

Hace falta Windows, el SDK de Android y Rust. Está paso a paso en [docs/COMPILAR.md](docs/COMPILAR.md).

## ¿Puedo usarla, copiarla o cambiarla?

Sí. Puedes usar JS-Craft, hacer forks, cambiar el código y compartirlo, **siempre que dejes el aviso de autoría y la licencia**. Lo que **no se puede es venderla** ni usarla para ganar dinero. Así lo dice la licencia [PolyForm Noncommercial 1.0.0](LICENSE).

## Código de otros

Estas partes conservan su propia licencia:

- **Soulshale** (Apache-2.0, © 2026 Hannes Thöne): el motor y el código suyo que aparece en `native/android-port.patch`. [Licencia](app/src/main/assets/licenses/SOULSHALE-LICENSE.txt) y [avisos](app/src/main/assets/licenses/SOULSHALE-NOTICE.txt).
- **Feather** (MIT, © 2013-2023 Cole Bemis): varios iconos. [Licencia](app/src/main/assets/licenses/FEATHER-LICENSE.txt).
- **Prebake** (Apache-2.0, © 2026 TheLinuxSeal): un fichero del prototipo de mods, `Bucle.java`.
- **Jersey 20** (SIL Open Font License 1.1, © 2023 The Soft Type Project Authors): la letra de la gráfica. [Licencia](tools/grafica/letra-jersey-20-OFL.txt).
- **Gradle Wrapper** (Apache-2.0): `gradlew`, `gradlew.bat` y `gradle/wrapper/`.

JS-Craft no es un producto oficial de Minecraft. Mojang y Microsoft no lo han aprobado ni tienen relación con él. Para crear un servidor hay que aceptar el [EULA de Minecraft](https://aka.ms/MinecraftEULA).
