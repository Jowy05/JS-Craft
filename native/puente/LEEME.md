# El puente

Mod de Fabric, solo de servidor, que deja que la app maneje un servidor con mods igual que maneja a Soulshale: contesta en
un socket Unix con **el mismo protocolo** (`native/soulshale/docs/control-socket.md`). Va en la APK (`assets/puente.jar`) y se
carga aparte de los mods del usuario:

```
-Dfabric.addMods=<ruta>/puente.jar -Djsc.socket=<ruta>/puente.sock
```

No usa Fabric API ni mixins: no cambia ni una clase del juego, así que no puede chocar con otro mod. Si algo suyo falla, el
servidor arranca y sigue; solo se pierde que la app pueda manejarlo o, si es el portero lo que falla, sus topes y «Solo en casa».

## Compilar y probar
Solo hace falta un JDK 25. Los jars oficiales se descargan una vez a `trabajo/` (fuera de git) y se comprueba su huella.
```
java native/puente/Compilar.java                 # deja app/src/main/assets/puente.jar
java native/puente/Compilar.java --comprobar     # ¿el de los assets sale de este código?
java native/puente/Compilar.java --pruebas       # lo que no necesita un servidor
java native/puente/Compilar.java --servidor=<carpeta> --jugadores=native/emulador/loadbot.exe [--largo] [--solo=<parte>]
```
La última lo prueba dentro de un servidor de verdad: `<carpeta>` es una con Fabric ya instalado
(`java -jar fabric-installer.jar server -dir <carpeta> -mcversion 26.4.1 -downloadMinecraft`) y, si se quiere, mods en
`mods/`. Trabaja sobre una copia. Tarda unos diez minutos; `--largo` añade las copias automáticas y parar a mitad de siete copias, y
tarda el doble. También se puede correr dentro de Android con `-Dlanzador=<guion>`, que dice cómo se arranca allí el servidor.

Con el mismo JDK, el mismo código da siempre el mismo jar, byte a byte (comprobado en Windows).

Probado sin mods, con 12 ligeros, con esos y C2ME, y con 27 de los más usados a la vez (C2ME, VMP, ScalableLux, ServerCore, Carpet, Ledger,
BlueMap, Polymer, ViaFabric, Waystones, Farmer's Delight...). **C2ME es el que más cambia el guardado**: si se toca `Backups`, `WorldSaver` o
`WorldZip`, hay que volver a pasar las pruebas con él puesto.

## Opciones
| Propiedad | Qué hace |
|---|---|
| `jsc.socket` | Ruta del socket. Se crea al cargar los mods, solo para el dueño (0600), y se borra al acabar. Sin ella no habla con nadie: quedan el portero y el código de salida |
| `jsc.home` | Ruta de un archivo. Mientras exista, el servidor solo abre a la red de casa. Se mira en cada llamada, así que vale con él encendido |
| `jsc.backup.minutes` | Copia automática cada tantos minutos, si ha habido alguien dentro desde la última. 0 o nada: no |
| `jsc.backup.keep` | Cuántas copias sin nombre se conservan al hacer una automática. Por defecto 5; 0, todas |

## Qué contesta
Lo mismo que el motor: `state`, `run`, `suggest`, `query` (`ops`, `whitelist`, `bans`, `difficulty`, `gamerules`), `save`,
`backup`, `export`, `stop` y `log_tail`, y avisa con `log`, `players` y `stopping`. Además:

| Petición | Respuesta |
|---|---|
| `state` | lleva también `mods`: los que ha puesto el usuario, sin contar el puente, Fabric ni los que vienen dentro de otro |
| `{"op":"query","what":"players"}` | `data`: `[{"name","uuid","ping","dimension","x","y","z","gamemode","op"}]`. `dimension` sin `minecraft:` (`overworld`, `the_nether`, `aether:the_aether`) |
| `{"op":"distances","view":4,"simulation":3}` | cambia las distancias en marcha, de 2 a 32, sin tocar `server.properties`. Con una sola, la otra no cambia; sin ninguna, vuelven las de `server.properties`. Contesta con las que quedan |
| `{"op":"backup","keep":5}` | con `keep`, borra las copias sin nombre más viejas y deja esas. Las que tienen nombre no se borran nunca |

Diferencias con el motor:
- No hay `move_out` (Minecraft no guarda la dirección con la que entró cada uno) ni `sleep`/`wake`: sin nadie dentro, Minecraft
  se queda en pausa él solo y sigue contestando. En pausa, `state` da 20 TPS y 0 ms.
- `source` da igual: solo puede conectarse el dueño del archivo, y todo se ejecuta con el nivel de la consola.
- Admite 64 clientes en vez de 16.
- Los errores son los del motor. Los que él no tiene (falta de sitio, por ejemplo) van en español y se pueden enseñar.

Todo lo que toca el juego se hace en el hilo del servidor y **entre dos ciclos**. Si el juego se para, `state` no contesta (a los
30 s, «no answer in time»), y así la app detecta los parones. No basta con `server.execute`: Minecraft atiende esos recados también
a mitad de un ciclo, mientras espera terreno, y contestaría como si nada (`ServerThread`).

**Sin cuentas verificadas** (`online-mode=false`), `op`, `ban` y `whitelist add` apuntan el nombre tal como se escribe, como el
motor. Minecraft se lo pregunta a Mojang, parando el juego mientras, y apunta la cuenta de otro que se llama igual o el nombre en
minúsculas: el amigo que aún no ha entrado se quedaba fuera estando en la lista blanca (`OfflineNames`). Solo vale para las órdenes
que da la app; las que escriba un operador dentro del juego siguen haciendo lo de siempre. Al encender o apagar el Modo Online, la app pasa
las listas y `usercache.json` de unas identidades a otras (`PlayerIdentities`): con las viejas se volvía a apuntar a quien ya no va a entrar. A quien no conoce lo
apunta al arrancar, con `ban` y `whitelist add`.

## El portero
`Doorman` está en la puerta: decide a quién atiende Minecraft, que no pone límites a quien llama. Con el puerto abierto a internet, cualquiera podía
dejarlo sin memoria sin llegar a entrar.
- **Solo en casa**: mientras exista el archivo de `jsc.home`, cuelga a quien no llame desde una red privada o desde 100.64.0.0/10 (Tailscale y otras VPN).
- **Los que están entrando** son como mucho 64, y 8 por dirección de fuera. Tienen 30 segundos y 128 KB para pasar la cuenta y la lista blanca.
  Con las 64 plazas ocupadas, sale el que más lleva esperando de la dirección que más tiene: con llamar y callarse no se deja fuera a nadie.
- **Llamadas seguidas**: 40 cada diez segundos por dirección de fuera, contando a quien solo pregunta desde la lista de servidores.

A quien ya ha entrado no se le mira nada más. Tampoco a la conexión que se queda un mod: Polymer, por ejemplo, reparte su paquete de recursos por el
mismo puerto. Se pone delante de los demás manejadores de Netty del puerto, que saca por reflexión de
`ServerConnectionListener.channels`: si una versión de Minecraft lo cambia, lo dice en el registro y el servidor sigue sin portero.

## Copias
`backups/world-<aaaa-MM-dd_HH-mm-ss>[-nombre].zip`, en hora universal como el motor, con entradas `world/...`.
1. Entre dos ciclos: `save-off` y una foto de todo lo que falta por guardar. Es lo único que nota quien juega.
2. En otro hilo: se espera a que la foto esté escrita y se lee el mundo. Primero jugadores, `level.dat` y criaturas, que pueden
   cambiar; después el terreno, que está quieto. De cada región se mira la cabecera antes y después de leerla, y otra vez al acabar.
3. `save-on` en cuanto está todo leído, pase lo que pase. El ZIP se acaba, se asegura en disco y solo entonces toma su nombre.

**Si algo escribe el terreno a media copia** (un `save-all`, o C2ME, que lo hace siempre que hay gente moviéndose), se empieza otra
vez y ya no se exige que esté quieto, solo que cada región esté entera: más vale una copia con segundos de diferencia entre zonas que
ninguna. Y si en un minuto no ha acabado de escribirse la foto, porque el procesador no da más de sí, se copia lo que haya en el disco.

**Los archivos grandes de otros mods**, como las bases de datos SQLite, no saben que hay una copia y siguen escribiéndose. Se copian aparte hasta
que no hayan cambiado en ese rato, la base y después su diario (`-wal` o `-journal`). A la tercera van como estén, y se dice en el registro.
Las de más de 128 MB no se copian aparte: se leen una vez, mientras se escriben.

Si alguien había puesto `save-off` a mano, se queda puesto. Un `save` que llega a media copia espera a que acabe.

**Por qué no `save-all flush`.** Para el juego hasta que acaba el terreno que esté generándose y el disco lo confirma todo, y a los
15 s Minecraft echa a los jugadores. Lo que se para, en un PC muy cargado y con 6 jugadores volando sobre terreno nuevo:

| | `save-all flush` | La foto |
|---|---|---|
| Con 12 mods ligeros | 13,5 s | 0,3-0,8 s |
| Con esos y C2ME | 10-40 s | 0,1-0,7 s |

Para que sea tan corta, antes se va guardando un poco en cada ciclo (hasta 10 s). `save` hace la misma foto y contesta cuando el disco
lo ha confirmado. `WorldSaver` llega a campos privados de Minecraft; si en otra versión no los encuentra, lo dice en el registro y usa
`save-all flush`.

**Por qué casi no se comprime.** Los trozos ya vienen comprimidos; lo que sobra en una región son los ceros que rellenan sus
sectores, más de un tercio. `ZeroSqueezer` guarda lo demás tal cual y encoge solo esos ceros. Con un mundo de 70 MB:

| | Procesador | Tamaño |
|---|---|---|
| Comprimir lo mínimo (nivel 1) | 3,3 s | 45,4 MB |
| Solo los ceros | 0,22 s | 46,8 MB |

Así el autoguardado está parado mucho menos tiempo. Con `region-file-compression` en `none` o `lz4` se comprime de verdad.

## Al acabar
- **Código de salida**: Minecraft acaba con 0 aunque se caiga o no pueda arrancar. El puente lo cambia por **1** si el servidor termina
  sin que nadie se lo pida (caída, puerto ocupado, datapack roto, EULA sin aceptar), para que la app sepa si tiene que volver a
  encenderlo.
- **Hilos olvidados**: hay mods que se dejan hilos abiertos y Java no termina nunca. A los 30 s de acabar el servidor, con el mundo ya
  guardado, se cierra igual.
- SIGTERM guarda el mundo y para, como siempre. El socket sigue contestando hasta el final y se borra.

## Al cambiar de versión de Minecraft
Cambiar las dos descargas de `Compilar.java` y pasar las pruebas, también con un servidor. Lo que más se mueve entre versiones es lo de
`Game`, `CommandOutput`, `ConsoleSuggestions` y `WorldSaver`; `WorldZip`, `ZeroSqueezer` y `ControlSocket` no saben nada de Minecraft.
Si una operación falla por eso, contesta con el error y lo demás sigue: con el jar de la 26.4.1 en un servidor 26.2 solo fallan `run` y
`suggest`.
