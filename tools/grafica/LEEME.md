# Gráfica: cuánta gente aguanta cada aparato

![La gráfica](../../docs/img/limites.png)

En Minecraft la vida son 20 puntos, como los 20 TPS de un servidor que va perfecto: por eso cada corazón son 2 TPS.

## Añadir tu móvil o tu PC
1. En `datos.json`, copia el bloque de un aparato entero dentro de `aparatos` y cambia sus números.
2. `python tools/grafica/hacer-grafica.py` (Python 3 y Chrome, Edge o Brave; no hay que instalar nada más).
3. Mira `tools/grafica/limites.html` o la imagen, que queda en `docs/img/limites.png`.

| Dato | Qué es |
|---|---|
| `libre` | MB de RAM libres antes de encender el servidor (`adb shell grep MemAvailable /proc/meminfo`) |
| `j` | Jugadores |
| `ms` | Milisegundos por ciclo. Los TPS los calcula solo |
| `ram` | MB que llega a gastar el servidor |
| `cpu` | Procesador, en % de un núcleo. Se puede quitar |
| `dibujo` | `hierba`, `llave` o `sol` |
| `nota` | Una frase debajo de sus casillas. Se puede quitar |
| `jugadores` | Solo si no se ha medido con 2, 4, 8 y 10: sus propias columnas |

Un aparato sin medir se puede dejar anunciado con `"pendiente": "Próximamente"` y sin `filas`.

## De dónde salen los números
- **Sin mods**, con la app: `python -I tools/pruebas-en-vivo/drive.py <serie> medir 260 bots=8 secs=60`. Usa la línea `RESUMEN`
  (ver [pruebas en vivo](../pruebas-en-vivo/LEEME.md); borra los ajustes de la app).
- **Con mods**: `medir-mods.py`, en `native/experimentos/traductor` ([PR #8](https://github.com/Jowy05/JS-Craft/pull/8)).
- Para poder comparar: visión 8, simulación 6 y un minuto por casilla, después de un par de minutos con gente dentro.

La letra es [Jersey 20](https://github.com/scfried/soft-type-jersey), con licencia SIL Open Font License 1.1 (`letra-jersey-20-OFL.txt`).
