# Soporte de mods en JS-Craft: qué se puede hacer

*22-12-2026. Investigado sobre Soulshale beta.35 y Minecraft 26.4.1. «Probado» = ejecutado dentro de la app en un
emulador Android 16 de 4 GB; todavía nada en un móvil.*

> **Novedad del mismo día:** el servidor Fabric puede ir **sin Java aparte y con la mitad de RAM**, traduciendo Minecraft al
> formato de Android. Probado con 286 mods en Android virtual: ver [`TRADUCTOR-MODS.md`](TRADUCTOR-MODS.md). Cambia la vía 2.

## En corto
Soulshale **no** carga mods de Fabric, Forge ni NeoForge, y su autor lo deja fuera del proyecto
([issue 60](https://github.com/hthoene/soulshale/issues/60)). Hay dos caminos buenos y se complementan:

1. **Plugins nativos de Soulshale** en los servidores de siempre. Barato y sirve en los dos móviles.
2. **Un segundo tipo de servidor, «Fabric»**, con Java dentro de la app. Mods de verdad; pensado para el 11 Pro 5G.

| Vía | Qué da | ¿Instala algo el jugador? | RAM | Note 8T | 11 Pro 5G | Trabajo |
|---|---|---|---|---|---|---|
| **1. Plugins Soulshale** | Voz por proximidad, terreno lejano, recorte de mundo, datos en el tabulador | Solo para voz o terreno lejano | +5 MB (probado con 2) | Sí | Sí | Poco |
| **2. Servidor Fabric** | Unos 3.800 mods de Modrinth marcados para 26.4.1 | No, si el mod es solo de servidor; sí, si añade bloques o criaturas | 460 MB vacío, 740 MB con 3 jugadores (probado) | Muy justo | Sí | Bastante |
| 3. Plugins Paper/Spigot (Open Bukkit Layer) | EssentialsX, LuckPerms… | No | 300-700 MB (estimado) | Justo | Sí | Bastante; es beta y sin Android |
| 4. Plugins WASM | Hoy no hay ninguno publicado | No | Poca | Sí | Sí | Esperar |
| 5. NeoForge / Forge | Sus mods | Casi siempre | Más que Fabric | No | Pocos mods | Después de Fabric |

## Lo que he probado
**Plugins nativos.** Compilé `tablist` y `trim` (oficiales, Apache-2.0) y los cargué en el mismo motor de la app: arrancan,
`/plugins` los lista y un jugador-bot recibe el pie del tabulador. Motor: 197 → 202 MB. Las cuatro oficiales
(`voice`, `distant`, `tablist`, `trim`) compilan también para ARM64.

**Servidor Fabric.** Fabric Loader 0.20.1 + Fabric API, Lithium y FerriteCore, con Java 25 para Android:
- Funciona con las reglas actuales de Android (targetSdk 34): un lanzador nativo de 8 KB (`native/experimentos/lanzador-java.c`) va en la APK y abre la máquina
  virtual de Java desde la carpeta de datos.
- Primer arranque 75 s (descarga Minecraft); los siguientes, 30 s. Parada limpia.
- 3 jugadores-bot andando: 739 MB de RAM (heap de 900 MB) y 8,6 ms por tick.
- **Esos tiempos son del procesador del PC.** El del 8T es muchísimo más lento: falta medirlo en el móvil.
- En disco: 160 MB de Java + 155 MB de servidor. No va en la APK: se descarga al crear el primer servidor Fabric.

## Avisos importantes
- **La voz no pasa por el túnel de Soulshale** (solo lleva TCP). Con amigos de fuera hace falta abrir el puerto UDP 24454.
- Un servidor Fabric **no tiene el túnel de Soulshale**: para jugar desde fuera hay que abrir puerto o usar otro túnel.
- Tampoco sirven para él las funciones que dependen de Soulshale (detector de lag, pregenerador, tareas, copias
  incrementales, socket de control). La consola, los jugadores y las copias habría que hacerlas aparte.
- Los mundos no se comparten: Soulshale guarda en `.vwr` y Fabric en Anvil. Se puede pasar exportando a Vanilla.
- Java para Android: el paquete usado (AngelAuraMC, 25.0.5) está alineado a 4 KB; no valdrá en móviles con páginas de
  16 KB. Su repositorio no declara licencia propia (OpenJDK es GPLv2 + Classpath Exception): revisarlo antes de publicar.
- Hay apps parecidas de código abierto (MCmobileserver, Minexa), pero son AGPL/GPL: sirven de referencia, no para copiar.

## Propuesta por fases
### 0.6.0 · Plugins de Soulshale
> Programado (`core/EnginePlugins.kt`, `ui/PluginsPanel.kt`); falta probarlo en un móvil.

- **Ajustes → Plugins** (nueva): lista con interruptor, descripción, qué necesita el jugador y RAM. «Se aplica al reiniciar».
- Vienen incluidos en la APK, compilados para ARM64: *Datos en el tabulador*, *Recortar mundo*, *Voz por proximidad*,
  *Terreno lejano*.
- *Voz*: aviso claro de que con el túnel no se oye a los de fuera, y el puerto UDP a abrir.
- *Terreno lejano*: límite de radio, porque puede ocupar 1-2 GB por jugador.
- Seguridad: solo los incluidos. Un plugin ajeno se ejecuta con los permisos de la app.

### 0.7.0 · Servidor Fabric (experimental)
- **Crear servidor → tipo**: *Vanilla (Soulshale)*, *Modpack de datapacks*, *Fabric (mods de verdad)*.
- **Comprobación previa** según el móvil: RAM libre, espacio y aviso «en este móvil: hasta 2 jugadores y mods ligeros».
- **Ajustes → Mods**: buscar en Modrinth filtrando 26.4.1 + Fabric, instalar, quitar y ver dependencias. Etiqueta clara:
  *solo servidor* o *todos deben instalarlo*, y lista para compartir con los amigos.
- **RAM**: deslizador de memoria de Java con el máximo recomendado de ese móvil.
- Antes de empezar: medir en el 8T y en el 11 Pro 5G (arranque, RAM y TPS con 1, 3 y 5 jugadores).

### Más adelante
Plugins de Paper, si la capa madura o publica versión para Android. NeoForge, si Fabric va bien.

## Qué necesito que decidas
1. ¿Empezamos por la 0.6.0 (plugins) o vamos directos a Fabric?
2. ¿Qué mods concretos queréis usar? Cambia mucho si son solo de servidor o si añaden contenido.
3. ¿En qué móvil va a correr el servidor con mods?
