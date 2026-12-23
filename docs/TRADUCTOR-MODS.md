# Un «Wine» para los mods: qué es posible

*22-12-2026. Minecraft 26.4.1. «Probado» = ejecutado en Android virtual (x86) con jugadores-bot. Después se probó en dos móviles, un Redmi Note 8T y un Redmi Note 11 Pro 5G: lo que salió está en la
[PR 8](https://github.com/Jowy05/JS-Craft/pull/8), y un resumen en el [README](../README.md).*

## En corto
**Sí se puede, pero no imitando Minecraft, sino traduciéndolo.** He convertido el servidor oficial de Mojang, con Fabric y
mods reales, al formato de las apps de Android. Lo ejecuta el Java que ya trae el teléfono, sin instalar otro.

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

## Lo medido
Los mismos 12 mods, 3 jugadores andando, distancia de visión 8, móviles virtuales de 4 GB. Media de dos pasadas.

| | Arranque | RAM vacío | RAM con 3 jugadores | …de la que es «propia» | ms por ciclo | CPU |
|---|---|---|---|---|---|---|
| **Traducido, Android 16** (precompilado) | 6 s | 370 MB | **425 MB** | 253 MB | 11 | 61 % |
| **Traducido, Android 10** (sin precompilar) | 23 s | 263 MB | **339 MB** (picos de 470) | 320 MB | 14 | 117 % |
| Java normal, Android 16 | 18 s | 524 MB | 816 MB | 796 MB | 4 | 20 % |
| Java con la memoria apretada al máximo | 12 s | 492 MB | 633 MB | 616 MB | 7 | 23 % |

- La RAM «propia» es la que Android no puede recuperar. El resto es código guardado en disco, que suelta si le hace falta.
- **La CPU es lo peor**: trabaja unas 3 veces más que Java normal. El límite para ir fluido son 50 ms por ciclo.
- Android 10 es el del Note 8T. En los dos Android, una app normal lo lanza sin permisos especiales ni root.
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
- **Probarlo en un móvil real.** Es lo primero: el procesador del 8T es muchísimo más lento que este PC.
- En Android 16, sin precompilar, **se cae** al entrar jugadores (fallo del compilador de Android). Precompilado aguanta.
- Traducir en el móvil necesita un Java normal, solo para ese paso (160 MB de disco, descargable).
- Cada versión de Minecraft hay que revisarla: en 26.4.1 he tenido que sustituir unas 80 piezas de Java, y unas 90 más para Android 10.
- Es un servidor Fabric: **sin el túnel de Soulshale** ni sus herramientas (lag, pregenerador, copias incrementales).
- No se puede repartir nada ya traducido (lleva código de Mojang): cada móvil traduce lo suyo.
- Se apoya en [Prebake](https://github.com/TheLinuxSeal/Prebake), publicado el 16-12-2026, para aplicar los parches.
- NeoForge y Forge: hay que escribir ese paso para cada uno. NeoForge parece más accesible: su cargador ya no usa el
  sistema antiguo (ModLauncher) y comparte los parches de Fabric. Forge sí lo usa todavía. Sin probar.

## Propuesta
1. **Prueba en el móvil** (corta): pasar el prototipo por `adb` a un móvil con 4 GB y a otro más potente y medir RAM, ms por ciclo y temperatura con
   1 y 3 jugadores. Decide si merece la pena en cada uno.
2. **Meterlo en la app**: los servidores con mods de la 0.7.0 usan Java aparte; este sería otra forma de encender esos mismos servidores.
3. Después, ampliar mods compatibles y mirar NeoForge.

Los plugins de Soulshale de `SOPORTE-MODS.md` siguen siendo lo más barato y encajan antes o a la vez.

*Prototipo y cómo repetirlo: `native/experimentos/traductor/LEEME.md`.*
