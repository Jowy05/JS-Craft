# Un «Wine» para los mods: qué es posible

*22-12-2026. Minecraft 26.4.1. Probado en Android virtual (x86) con jugadores-bot y también en un **Redmi Note 8T de verdad***
*(Snapdragon 665, 4 GB, Android 10). Cada tabla dice dónde.*

## En corto
**Sí se puede, pero no imitando Minecraft, sino traduciéndolo.** He convertido el servidor oficial de Mojang, con Fabric y
mods reales, al formato de las apps de Android. Lo ejecuta el Java que ya trae el teléfono, sin instalar otro.

- **También con un paquete de 270 mods y 10 jugadores** en ese mismo móvil, aunque lento: 8-10 TPS. Con 2 jugadores, 14-18.
- **Funciona en un móvil viejo**: el Note 8T mueve 12 mods ligeros con 8 jugadores a 20 TPS. Va justo de procesador, y con mods que
  añaden mucho terreno, para 1 o 2 jugadores.
- **286 de 297 mods probados cargan (96 %)**, 180 de ellos de los que parchean Minecraft por dentro.
- **Gasta la mitad de RAM que Fabric con Java normal**: 425 MB frente a 816 MB con 12 mods y 3 jugadores.
- **No es «casi nada»**: Soulshale solo se queda en 80-220 MB. Esos 425 MB son Minecraft de verdad funcionando.
- Fabric, hoy. NeoForge y Forge necesitan una pieza más, sin hacer. En los tres casos, lo nativo o lo que genera código no va.

## Las dos formas de hacer un «Wine»
| | Imitar Minecraft sobre Soulshale | Traducir Minecraft a Android (la probada) |
|---|---|---|
| Cómo | El mod cree que habla con Minecraft y le contesta Soulshale | El mod corre con el Minecraft original, convertido |
| RAM | Unos 15 MB más que Soulshale solo (medido con un plugin mínimo) | 425 MB en total con 12 mods y 3 jugadores |
| Mods que valdrían | Como mucho el 14 % | 96 % de los probados |
| Trabajo | Imitar unas 1.000 funciones para ese 14 %, y rehacerlo en cada versión | Bastante, pero acotado: el prototipo ya arranca |

**Por qué no vale imitar.** Wine funciona porque los programas *llaman* a Windows. Los mods de Minecraft, en cambio,
*reescriben* su código por dentro (Mixins). De los 306 mods de Fabric más descargados con parte de servidor, 263 (86 %)
parchean Minecraft, ellos o la biblioteca que usan, en 2.974 funciones distintas. Con Soulshale ese código no existe.
Otros ya lo han intentado: [Decaf](https://github.com/Beehtrix/decaf-1) lleva 300.000 líneas y engancha 18 de 2.475 parches;
[moddedMC-rust](https://github.com/devmogged/moddedMC-rust) calcula que solo 17 de 500 mods servirían.

## En un Redmi Note 8T real
12 mods (los de abajo), 3 jugadores-bot andando, distancia de visión 8 y siempre el mismo mapa.

| | Arranque | RAM vacío | RAM con 3 jugadores | ms por ciclo | CPU (de 800 %) |
|---|---|---|---|---|---|
| Soulshale, sin mods | 4 s | 100 MB | 190 MB | 24 | 61 % |
| **Fabric traducido, 12 mods** | 34 s | 292 MB | **342 MB** (picos de 398) | **40** | 223 % |
| Lo mismo, precompilado | 26 s | 417 MB | 420 MB | 72 | 209 % |

- El límite para ir fluido son 50 ms. La media lo cumple, pero 1 de cada 20 ciclos pasa de 70 ms: algún tirón se nota.
- El primer minuto va a 60-90 ms, mientras Android compila lo que más se usa. Luego baja solo: 40 a los 3 minutos y 32 a
  partir del quinto.
- **En Android 10 no hay que precompilar**: va casi el doble de lento, porque Android ya no optimiza ese código al vuelo.
- **18 minutos seguidos con 3 jugadores**: sin cierres y con la RAM quieta en 341 MB. La batería no se calentó: de 30,6 a
  27,4 °C. La temperatura del procesador no se puede leer sin root.

### Los mismos 12 mods con hasta 10 jugadores
| Jugadores | ms por ciclo | TPS | RAM (máximo) |
|---|---|---|---|
| 2 | 43 | 20 | 604 MB |
| 4 | 45 | 20 | 507 MB |
| 8 | 51 | 20 | 551 MB |
| 10 | 65 | 15 | 471 MB |

Visión 8 y simulación 6, un minuto por fila. La RAM sube y baja con las limpiezas de memoria: aquí Android tiene más margen que en la
tabla de arriba, y a cambio limpia menos veces.

### Con mods que añaden muchas cosas
![Criaturas de Mutant Monsters, Ecologics y Enderscape en el servidor del Note 8T](img/8t-mods-criaturas.jpg)

Biomes O' Plenty, Enderscape, Mutant Monsters, Farmer's Delight, Waystones, Traveler's Backpack, Ecologics y Advanced
Netherite: unos 1.086 bloques, 320 objetos y 79 biomas nuevos. Un Minecraft normal de PC, con los mismos mods, entra y lo ve todo.

| 1 jugador real | RAM | ms por ciclo |
|---|---|---|
| Recién arrancado (35-46 s) | 323 MB | |
| Explorando el mundo normal | 574-680 MB | 43-59 |
| En el End, ya generado | 630-750 MB | 24-29 |
| Peleando con 9 mutantes | 1.092 MB | 61 |

- **Lo malo es generar terreno**: aparecer en una zona nueva para el servidor 18 s, y en el End, 36-62 s cada vez. Minecraft
  echa al jugador a los 30 s; al volver a entrar ya está generado. Conviene traer el mundo hecho o pregenerarlo.
- Con los 512 MB de memoria que da Android de serie, el End de Enderscape y Biomes O' Plenty juntos no cabe. Con 900 MB sí.
- **Mowzie's Mobs** (Forge/NeoForge hasta 1.21.1) e **Ice and Fire** (hasta 1.20.1) no existen para Fabric 26.4.1. Alex's Mobs
  llega a Fabric 26.2 y no vale: usa partes de Minecraft que ya no están.

### Con un paquete gigante y 10 jugadores
![Mutantes, máquinas de Create y Tech Reborn y otros jugadores en el servidor del Note 8T](img/8t-mods-270.jpg)

[The Solar Apocalypse](https://modrinth.com/modpack/the-solar-apocalypse) (Minecraft 26.2): Create, Tech Reborn, Biomes O' Plenty, Mutant
Monsters y así hasta 270 mods contando sus bibliotecas. Son 6.396 bloques, 6.111 objetos, 91 biomas y 482 estructuras. **Cargan todos.**

| Jugadores | Visión 8, simulación 6 | Visión 6, simulación 4 | RAM |
|---|---|---|---|
| 2 | 70 ms (14 TPS) | 55 ms (18 TPS) | 1,1 GB |
| 4 | 84 ms (12 TPS) | 75 ms (13 TPS) | 1,1 GB |
| 8 | 116 ms (9 TPS) | 92 ms (11 TPS) | 1,2 GB |
| 10 | 131 ms (8 TPS) | 104 ms (10 TPS) | 1,1 GB |

*Media de un minuto en cada caso, tras calentar el servidor dos minutos y medio con 10 jugadores.*

- Con 8 y 10 jugadores **funciona, pero no va fluido**: el límite son 50 ms. No se cae, y la batería se queda en unos 30 °C.
- Cada jugador que entra para el servidor alrededor de un segundo; si entran varios a la vez, se junta en parones de hasta 5.
- Comprobado dentro: los ejes, prensas y taladros de Create giran, y la electricidad de Tech Reborn llega por los cables al horno.
- El tiempo se va en las criaturas (44 %) y en el terreno (23 %). El procesador ya va al máximo: hace falta un móvil más potente.
- **Lo que más lo mejoró fue convertir antes los edificios.** Los mods traen 5.316 guardados con versiones viejas de Minecraft, y el servidor
  los convertía sobre la marcha. Con ellos ya convertidos, entrar baja de más de un minuto a 4-9 segundos y la memoria viva, de 801 a 606 MB (medida en un PC).
- El mismo paquete, con 10 jugadores en un PC con Java normal, ocupa 2,6 GB.
- El mapa se generó antes en un PC (500 bloques a la redonda). Los jugadores: un Minecraft real con el paquete puesto y el resto, bots que
  contestan igual que él a la comprobación de mods.

## Lo medido en Android virtual
Los mismos 12 mods, 3 jugadores andando, distancia de visión 8, móviles virtuales de 4 GB. Media de dos pasadas.

| | Arranque | RAM vacío | RAM con 3 jugadores | …de la que es «propia» | ms por ciclo | CPU |
|---|---|---|---|---|---|---|
| **Traducido, Android 16** (precompilado) | 6 s | 370 MB | **425 MB** | 253 MB | 11 | 61 % |
| **Traducido, Android 10** (sin precompilar) | 23 s | 263 MB | **339 MB** (picos de 470) | 320 MB | 14 | 117 % |
| Java normal, Android 16 | 18 s | 524 MB | 816 MB | 796 MB | 4 | 20 % |
| Java con la memoria apretada al máximo | 12 s | 492 MB | 633 MB | 616 MB | 7 | 23 % |

- La RAM «propia» es la que Android no puede recuperar. El resto es código guardado en disco, que suelta si le hace falta.
- **La CPU es lo peor**: trabaja unas 3 veces más que Java normal. El límite para ir fluido son 50 ms por ciclo.
- En los dos Android, una app normal lo lanza sin permisos especiales ni root.
- Diez minutos seguidos con 3 jugadores (Android 16): sin cierres, 424 MB, 10 ms por ciclo.
- Los 12 mods: Lithium, FerriteCore, Collective, Jade, Chunky, FallingTree, No Chat Reports, AppleSkin, Simple Voice Chat,
  Healing Campfire, Village Spawn Point y Fabric API.
- **Comprobados jugando**: FallingTree (se corta el tronco de abajo y cae el árbol entero), Healing Campfire (la hoguera da
  regeneración), Village Spawn Point (busca una aldea al crear el mundo) y Chunky (pregenera). El de voz abre su puerto.

### Mods que cargan y mods que no
Cuatro lotes a la vez (61, 83, 92 y 109 mods): arrancan y generan el mundo. **No he jugado con cada uno**, y los que añaden
bloques no se pueden probar con los bots. RAM de esos lotes, recién arrancados y sin jugadores:
730-900 MB.

No funcionan 11: C2ME, ServerCore, WorldEdit, AutoModpack, LambDynamicLights, SkinShuffle, Lovely Snails, Carpet (parte),
Carpet Org Addition, BlueMap y Floodgate. Casi todos generan código al vuelo o usan partes de Java que Android no tiene;
varios se podrían arreglar uno a uno.

## Cómo funcionaría en la app
1. El usuario elige mods. La app baja el servidor de Mojang y los mods de sus sitios oficiales.
2. **Traduce una vez**, y otra solo si cambian los mods. Probado entero dentro de Android: unos 3 min 40 s en este PC, de los
   que más de la mitad son las librerías y no se repiten. Pico de 870 MB de RAM. En un móvil tardará bastante más.
3. **Precompilar** (12-22 s aquí; solo hace falta en Android 16). Una app no puede ordenarlo. Probado: hacerlo con `adb` desde
   el PC y que la app use el resultado. Android también precompila solo, por la noche y cargando; eso no lo he comprobado.
4. Se lanza como proceso hijo, igual que Soulshale. Probado desde una app normal en Android 10 y 16, sin root.

## Riesgos y lo que falta
- Falta medirlo en un móvil con Android 13 o más y con el modo online activado.
- En Android 16, sin precompilar, **se cae** al entrar jugadores (fallo del compilador de Android). Precompilado aguanta.
- Traducir en el móvil necesita un Java normal, solo para ese paso (160 MB de disco, descargable).
- Cada versión de Minecraft hay que revisarla: en 26.4.1 he tenido que sustituir unas 80 piezas de Java, y unas 90 más para Android 10.
- Es un servidor Fabric: **sin el túnel de Soulshale** ni sus herramientas (lag, pregenerador, copias incrementales).
- No se puede repartir nada ya traducido (lleva código de Mojang): cada móvil traduce lo suyo.
- Se apoya en [Prebake](https://github.com/TheLinuxSeal/Prebake), publicado el 16-12-2026, para aplicar los parches.
- NeoForge y Forge: hay que escribir ese paso para cada uno. NeoForge parece más accesible: su cargador ya no usa el
  sistema antiguo (ModLauncher) y comparte los parches de Fabric. Forge sí lo usa todavía. Sin probar.

## Propuesta
1. **Prueba en el móvil**: hecha en un Redmi Note 8T, y merece la pena con mods ligeros. Falta un móvil más potente, que debería ir más suelto.
2. **0.7.0 «Servidor con mods» (Fabric)**: crear servidor → tipo Fabric, buscar mods en Modrinth, traducir y lanzar.
3. Después, ampliar mods compatibles y mirar NeoForge.

Los plugins de Soulshale de `SOPORTE-MODS.md` siguen siendo lo más barato y encajan antes o a la vez.

*Prototipo y cómo repetirlo: `native/experimentos/traductor/LEEME.md`.*
