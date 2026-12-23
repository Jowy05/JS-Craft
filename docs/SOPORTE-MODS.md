# Mods en JS-Craft

Desde la 0.7.0, al crear un servidor se elige **Mods** y se traen los archivos. Son mods de **Fabric para Minecraft 26.4.1**.

## Qué se puede traer
- **`.jar`** de Fabric, uno o varios a la vez, o un **`.zip`** con varios dentro.
- **Un paquete `.mrpack`** de Modrinth. La app descarga lo que lleva en su lista, solo la parte de servidor, y comprueba cada archivo con su huella.
- **Datapacks** `.zip`, que también valen aquí.

La app mira cada archivo por dentro y, si no vale, dice por qué: es de Forge o NeoForge, es para otra versión, es un plugin de Paper, está a medio descargar… También avisa si a un mod le
falta otro. Desde el PC se suben con el panel web.

Los de Forge, NeoForge y Quilt no funcionan. Los paquetes de CurseForge tampoco, porque no deja descargar sus mods desde otra app.

**Un mod es un programa**: puede leer todo lo que hay en JS-Craft y hablar con los aparatos de tu Wi-Fi, y Android no permite separarlo del resto de la app. Trae solo los que conozcas, de
Modrinth o de la página de su autor. La app lo dice la primera vez.

**¿Tienen que instalarlos tus amigos?** Los que solo cambian el servidor (rendimiento, terreno, órdenes), no. Los que añaden bloques, objetos o criaturas, sí: con Fabric y el mismo mod en su PC. La
invitación que se comparte desde la app lleva la lista, hasta doce.

## Cómo está hecho
| Pieza | Qué es |
|---|---|
| **Minecraft con Fabric** | El servidor original de Mojang con el cargador de Fabric. La app los descarga de sus sitios oficiales la primera vez y los comparte entre servidores |
| **Java 25** | También se descarga. Android trae otro Java que no sirve para esto. Cómo se arranca y con qué opciones, en [`native/lanzador-java`](../native/lanzador-java/LEEME.md) |
| **El puente** ([`native/puente`](../native/puente)) | Un mod nuestro muy pequeño que va dentro de la app. Habla con ella por el mismo socket y con las mismas palabras que Soulshale |

Son unos 110 MB de descarga y 230 ya instalados, una vez para todos los servidores con mods. Se pueden borrar en los ajustes de la app. Ni en la app ni en este repositorio hay código
de Mojang ni mods de nadie.

## Qué cambia respecto a un servidor sin mods
- **Gasta más procesador y tarda más en encenderse.** Soulshale está hecho para gastar poco; con mods hace falta el Minecraft original. Medido en un Redmi Note 8T, que tiene 4 GB, con 5 mods ligeros,
  visión 6 y simulación 4 (lo que pone la app en uno así): un minuto para encenderse y unos 560 MB de RAM, igual con 4 que con 8 jugadores moviéndose. El primer minuto con gente va a tirones, mientras Java coge ritmo y se genera el terreno; después
  se queda en 20-30 ms por ciclo, y el límite para ir a 20 TPS son 50.
- **No funciona en móviles con páginas de memoria de 16 KB** (algunos con Android 15 o posterior): el Java que hay para Android no se puede abrir en ellos. La app lo dice antes de descargar nada.
- **No tiene** detector de lag, pregeneración, tareas programadas ni Bedrock: son herramientas de Soulshale.
- El mundo se guarda en el formato normal de Minecraft, así que se abre tal cual en un PC. Uno de Soulshale hay que exportarlo antes a Vanilla.
- **No tiene túnel**: para que entren desde fuera hay que abrir un puerto en el router («Directa»). El túnel es de Soulshale y se deja para lo que es Soulshale tal cual.
- **En la puerta está el puente**: si el servidor es «Solo en casa», no abre a nadie de fuera, y pone límites a quien todavía no ha entrado, que Minecraft no los tiene.
- **El Java que hay para Android es de agosto de 2026.** Para que nadie pueda hacerse pasar por Mojang al comprobar las cuentas, la app le pone la lista de autoridades de noviembre y solo le deja
  usar TLS 1.3. Cuando haya uno más nuevo para ARM64 y x86_64, se cambia.
- El chat de voz (Simple Voice Chat) va por otro puerto, UDP: con gente de fuera hay que abrirlo también en el router.

## Lo siguiente: gastar la mitad
Hay un prototipo que traduce Minecraft y los mods al Java que ya trae Android: con los mismos 12 mods baja de 816 a 425 MB. Está probado en móviles, pero no metido en la app. Sigue necesitando el Java
descargado para traducir, y en Android 16 falla un paso. Todo está en [`TRADUCTOR-MODS.md`](TRADUCTOR-MODS.md).

## Lo que se descartó
- **Mods sobre Soulshale**: no los carga, y su autor lo deja fuera del proyecto ([issue 60](https://github.com/hthoene/soulshale/issues/60)). Imitar Minecraft solo valdría para un 14 % de los mods.
- **Plugins de Paper**: hay una capa en pruebas (Open Bukkit Layer), todavía sin Android.
- **Plugins de Soulshale** (voz por proximidad, terreno lejano…): funcionan y gastan muy poco, 5 MB más los dos probados. Quedan pendientes para los servidores sin mods.
