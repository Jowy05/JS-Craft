package dev.jowy05.jscraft.bridge;

import static dev.jowy05.jscraft.bridge.Pruebas.cierto;
import static dev.jowy05.jscraft.bridge.Pruebas.igual;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import java.util.zip.InflaterInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;

/**
 * El puente dentro de un servidor de verdad, con jugadores falsos. Se lanza con
 * `java native/puente/Compilar.java --servidor=<carpeta con Fabric instalado> --jugadores=<loadbot>`.
 * Trabaja sobre una copia: la carpeta que se le da no se toca. Los mods que tenga dentro se cargan también.
 */
public final class ServidorReal {
    private static final int JUGADORES = 6;
    private static Path original;
    private static Path puente;
    private static Path bots;

    public static void main(String[] args) throws Exception {
        original = Path.of(args[0]).toAbsolutePath();
        puente = Path.of(args[1]).toAbsolutePath();
        bots = args[2].isEmpty() ? null : Path.of(args[2]).toAbsolutePath();
        boolean largo = Boolean.parseBoolean(args[3]);
        String solo = args.length > 4 ? args[4] : "";
        try {
            if (toca(solo, "principal")) abrirLaCopia(todoEnUno(conCaducado(nueva("uno", null))));
            if (toca(solo, "arranque")) {
                puertoOcupado();
                pararMientrasArranca();
                sinPropiedades();
                // En Windows no hay señales: `destroy` mata el proceso sin más.
                if (!System.getProperty("os.name").startsWith("Windows")) conSigterm();
            }
            if (toca(solo, "portero")) portero();
            if (toca(solo, "malos")) modsQueSePortanMal();
            if (largo && toca(solo, "paradas")) pararEnCualquierMomento();
            if (largo && bots != null && toca(solo, "automaticas")) automaticas();
            System.out.println("Todo bien");
        } catch (Throwable t) {
            t.printStackTrace(System.out);
            System.exit(1);
        }
        System.exit(0);
    }

    private static boolean toca(String solo, String parte) {
        return solo.isEmpty() || solo.equals(parte);
    }

    private static void paso(String nombre) {
        System.out.printf("%tT  %s%n", System.currentTimeMillis(), nombre);
    }

    private static void dato(String formato, Object... valores) {
        System.out.println("          · " + String.format(formato, valores));
    }

    /** Sin cuentas, la identidad sale del nombre exacto: apuntar, corregir y quitar nombres tiene que dar siempre con la que va a entrar. */
    private static void nombresSinCuenta(Conexion app, Servidor servidor) throws Exception {
        Path lista = servidor.carpeta.resolve("whitelist.json");
        app.pide("run", "line", "whitelist add pepito");
        app.pide("run", "line", "whitelist remove pepito");
        app.pide("run", "line", "whitelist add Pepito");
        cierto(Files.readString(lista).contains(sinCuenta("Pepito")) && !Files.readString(lista).contains(sinCuenta("pepito")), "corregir las mayúsculas: " + Files.readString(lista));
        // Uno mal escrito en una lista y bien en otra: se quita de la que se dice, y solo ese.
        app.pide("run", "line", "op Marta");
        app.pide("run", "line", "whitelist add marta");
        app.pide("run", "line", "whitelist remove marta");
        cierto(!Files.readString(lista).contains(sinCuenta("marta")), "sigue en la lista blanca: " + Files.readString(lista));
        cierto(app.pide("query", "what", "ops").get("data").toString().contains("Marta"), "y a la operadora no se la toca");
        // Dos con el mismo nombre, uno de cuando se comprobaban las cuentas: se quita el que entra ahora.
        app.pide("run", "line", "deop Marta");
        cierto(!app.pide("query", "what", "ops").get("data").toString().contains("Marta"), "ya no es operadora");
        // Jugó hace más de un mes: Minecraft lo da por olvidado y preguntaría a Mojang.
        app.pide("run", "line", "whitelist add caducado");
        cierto(Files.readString(lista).contains(sinCuenta("Caducado")), "uno que ya ha jugado, aunque se escriba en minúsculas: " + Files.readString(lista));
        for (String nombre : List.of("Pepito", "Caducado")) app.pide("run", "line", "whitelist remove " + nombre);
        Files.delete(servidor.carpeta.resolve("world/players/data/" + sinCuenta("Caducado") + ".dat"));
    }

    private static String sinCuenta(String nombre) {
        return java.util.UUID.nameUUIDFromBytes(("OfflinePlayer:" + nombre).getBytes(StandardCharsets.UTF_8)).toString();
    }

    /** Hay un tope de los que están entrando a la vez, y al que no acaba de entrar se le echa: así siempre queda sitio para los amigos. */
    private static void portero() throws Exception {
        paso("El portero");
        Path carpeta = nueva("portero", null);
        Servidor servidor = new Servidor(carpeta);
        servidor.esperaListo();
        List<Socket> llamadas = new ArrayList<>();
        for (int i = 0; i < 70; i++) llamadas.add(new Socket(InetAddress.getLoopbackAddress(), puerto(carpeta)));
        Thread.sleep(1500);
        long abiertas = llamadas.stream().filter(ServidorReal::sigueAbierta).count();
        igual(64L, abiertas, "de setenta que llaman y se callan, a los que atiende");
        long antes = System.nanoTime();
        for (int i = 0; i < 80 && llamadas.stream().anyMatch(ServidorReal::sigueAbierta); i++) Thread.sleep(500);
        cierto(llamadas.stream().noneMatch(ServidorReal::sigueAbierta), "al que no entra se le acaba echando");
        dato("a los que no decían nada los ha echado en %d s", (System.nanoTime() - antes) / 1_000_000_000L);
        for (Socket llamada : llamadas) llamada.close();
        try (Socket pesado = new Socket(InetAddress.getLoopbackAddress(), puerto(carpeta))) {
            // El principio de un paquete enorme que no se acaba nunca.
            byte[] trozo = new byte[64 * 1024];
            Arrays.fill(trozo, (byte) 1);
            boolean cortado = false;
            for (int i = 0; i < 40 && !cortado; i++) {
                try {
                    pesado.getOutputStream().write(trozo);
                    Thread.sleep(50);
                    cortado = !sigueAbierta(pesado);
                } catch (IOException e) {
                    cortado = true;
                }
            }
            cierto(cortado, "quien manda de más sin haber entrado se queda fuera");
        }
        if (bots != null) {
            // Con todo el sitio ocupado por gente que se calla.
            List<Socket> pesados = new ArrayList<>();
            for (int i = 0; i < 64; i++) pesados.add(new Socket(InetAddress.getLoopbackAddress(), puerto(carpeta)));
            Thread.sleep(2500);
            Conexion app = servidor.conecta();
            servidor.jugadores("target " + JUGADORES);
            app.espera(() -> app.pide("state").get("players").getAsInt() == JUGADORES, 90, "y los amigos entran");
            for (Socket llamada : pesados) llamada.close();
        }
        servidor.conecta().pide("stop");
        igual(0, servidor.codigo(90), "código de salida");
    }

    static boolean sigueAbierta(Socket llamada) {
        try {
            llamada.setSoTimeout(1);
            return llamada.getInputStream().read() >= 0;
        } catch (SocketTimeoutException e) {
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /** Alguien que jugó hace tiempo. */
    private static Path conCaducado(Path carpeta) throws IOException {
        Files.writeString(carpeta.resolve("usercache.json"), "[{\"name\":\"Caducado\",\"uuid\":\"" + sinCuenta("Caducado") + "\",\"expiresOn\":\"2025-01-01 00:00:00 +0000\"}]");
        NbtIo.writeCompressed(new CompoundTag(), Files.createDirectories(carpeta.resolve("world/players/data")).resolve(sinCuenta("Caducado") + ".dat"));
        return carpeta;
    }

    // ------------------------------------------------------------------ el recorrido principal

    private static Path todoEnUno(Path carpeta) throws Exception {
        paso("Arranque");
        int mods = cuantosMods(carpeta);
        Servidor servidor = new Servidor(carpeta);
        Conexion app = servidor.conecta();
        igual("starting", app.pide("state").get("state").getAsString(), "mientras carga");
        igual(0, app.pide("suggest", "line", "gamerule ").getAsJsonArray("suggestions").size(), "sin sugerencias todavía");
        Conexion impaciente = servidor.conecta();
        long antes = impaciente.manda("run", "line", "list");
        servidor.esperaListo();
        cierto(impaciente.espera(antes, 30).get("ok").getAsBoolean(), "la orden mandada antes de tiempo se hace al arrancar");
        app.espera(() -> app.pide("state").get("state").getAsString().equals("awake"), 10, "state awake");

        paso("Operaciones");
        JsonObject state = app.pide("state");
        for (String campo : List.of("players", "max_players", "version", "mc_version", "tps", "mspt_ms", "tick_p95_ms", "chunks", "entities", "mods")) {
            cierto(state.has(campo), "falta " + campo + " en " + state);
        }
        igual(mods, state.get("mods").getAsInt(), "cuántos mods");
        operaciones(app, servidor);

        paso("Muchas a la vez y clientes que se van");
        muchas(servidor);
        fugaces(servidor);

        if (bots != null) {
            paso("Jugadores");
            jugadores(app, servidor);
        }

        paso("Copias");
        Path buena = copias(app, servidor);

        paso("Parón");
        paron(servidor);

        paso("Parada a media copia");
        app.pide("run", "line", "scoreboard players set marca copia 3");
        app.pide("run", "line", "setblock 1 200 0 minecraft:gold_block");
        app.avisos.clear();
        long copia = servidor.conecta().manda("backup", "name", "cortada");
        cierto(copia > 0 && app.pide("stop").get("ok").getAsBoolean(), "stop");
        igual(0, servidor.codigo(90), "código de salida");
        cierto(app.avisos.stream().anyMatch(aviso -> aviso.contains("\"stopping\"")), "avisa de que se para");
        cierto(Files.notExists(servidor.socket), "borra el socket");
        cierto(restos(carpeta).isEmpty(), "no deja nada a medias: " + restos(carpeta));

        // Una copia deja el mundo sin guardar un rato: si la parada la pilla en medio, no se puede perder nada.
        Servidor otraVez = new Servidor(carpeta);
        otraVez.esperaListo();
        Conexion vuelta = otraVez.conecta();
        cierto(textos(vuelta.pide("run", "line", "scoreboard players get marca copia")).contains("marca has 3 "), "se perdió el marcador");
        vuelta.espera(() -> textos(vuelta.pide("run", "line", "execute if block 1 200 0 minecraft:gold_block")).contains("passed"), 20, "se perdió el bloque");
        vuelta.pide("stop");
        igual(0, otraVez.codigo(90), "código de salida");
        return buena;
    }

    private static void operaciones(Conexion app, Servidor servidor) throws Exception {
        JsonObject lista = app.pide("run", "line", "list uuids", "source", "admin");
        cierto(lista.getAsJsonArray("feedback").get(0).getAsString().startsWith("There are 0 of a max of "), "list: " + lista);
        cierto(textos(app.pide("run", "line", "/gamerule keep_inventory true")).contains("keep_inventory"), "con barra delante");
        cierto(app.pide("query", "what", "gamerules").getAsJsonObject("data").get("keep_inventory").getAsBoolean(), "gamerules");
        JsonArray mala = app.pide("run", "line", "gamerule noexiste").getAsJsonArray("feedback");
        cierto(mala.size() == 2 && mala.get(1).getAsString().endsWith("<--[HERE]"), "una orden mala, un mensaje por línea: " + mala);
        cierto(textos(app.pide("run", "line", "noexiste", "colors", true)).startsWith("§r§c"), "con colores");
        igual("empty command", error(app.pide("run", "line", "  ")), "vacía");

        JsonObject sugerencias = app.pide("suggest", "line", "gamerule keep");
        igual(9, sugerencias.get("start").getAsInt(), "dónde empieza");
        igual("[\"keep_inventory\"]", sugerencias.get("suggestions").toString(), "qué sugiere");
        cierto(app.pide("suggest", "line", "gamerule ").getAsJsonArray("suggestions").size() > 30, "con un espacio al final, la lista entera");
        JsonObject emoji = app.pide("suggest", "line", "tag @e[name=\"😀\"] ");
        igual(17, emoji.get("start").getAsInt(), "cuenta caracteres, no mitades de emoji");
        igual("[\"add\",\"list\",\"remove\"]", emoji.get("suggestions").toString(), "después del emoji");

        app.pide("run", "line", "whitelist add Alguien");
        app.pide("run", "line", "op Alguien");
        app.pide("run", "line", "ban Otro");
        igual("[{\"name\":\"Alguien\",\"level\":4}]", app.pide("query", "what", "ops").get("data").toString(), "ops");
        igual("{\"enabled\":false,\"names\":[\"Alguien\"]}", app.pide("query", "what", "whitelist").get("data").toString(), "whitelist");
        igual("[\"Otro\"]", app.pide("query", "what", "bans").get("data").toString(), "bans");
        // Existe una cuenta de Mojang que se llama Alguien. Con «online-mode=false» el que entre con ese nombre es otro.
        String alguien = java.util.UUID.nameUUIDFromBytes("OfflinePlayer:Alguien".getBytes(StandardCharsets.UTF_8)).toString();
        for (String archivo : List.of("whitelist.json", "ops.json")) {
            String apuntados = Files.readString(servidor.carpeta.resolve(archivo));
            cierto(apuntados.contains(alguien), archivo + " tiene al que no es: " + apuntados);
        }
        app.pide("run", "line", "deop alguien");
        igual("[]", app.pide("query", "what", "ops").get("data").toString(), "deop, aunque se escriba de otra manera");
        nombresSinCuenta(app, servidor);
        cierto(servidor.linea("find profile with name") == null && servidor.linea("PROFILES/getByName") == null, "sin preguntar a Mojang");
        app.pide("run", "line", "difficulty hard");
        igual("hard", app.pide("query", "what", "difficulty").get("data").getAsString(), "difficulty");
        igual("[]", app.pide("query", "what", "players").get("data").toString(), "players");

        String propiedades = Files.readString(servidor.carpeta.resolve("server.properties"));
        igual("{\"ok\":true,\"view\":4,\"simulation\":3", sinId(app.pide("distances", "view", 4, "simulation", 3)), "distances");
        igual("{\"ok\":true,\"view\":5,\"simulation\":3", sinId(app.pide("distances", "view", 5)), "solo una");
        cierto(error(app.pide("distances", "view", 99)).contains("from 2 to 32"), "fuera de rango");
        igual("{\"ok\":true,\"view\":8,\"simulation\":6", sinId(app.pide("distances")), "sin números, las de siempre");
        igual(propiedades, Files.readString(servidor.carpeta.resolve("server.properties")), "server.properties sin tocar");

        cierto(app.pide("save").get("ok").getAsBoolean(), "save");
        cierto(app.pide("log_tail", "lines", 5000).getAsJsonArray("lines").size() > 20, "log_tail");
        igual(2, app.pide("log_tail", "lines", 2).getAsJsonArray("lines").size(), "log_tail con un número");
        cierto(app.pide("log_tail", "lines", 1000).toString().contains("Loading Minecraft"), "también lo de antes de cargar los mods");

        // Tipos cambiados, cosas que faltan y tonterías: siempre hay respuesta y el servidor sigue.
        for (Object op : new Object[] {"nada", 7, null, true}) cierto(error(app.pide(op, "x", 1)).startsWith("unknown op"), "op " + op);
        cierto(error(app.pide("query")).equals("unknown query \"\""), "query sin what");
        cierto(error(app.pide("backup", "name", "../fuera")).startsWith("invalid backup name \"../fuera\""), "nombre malo");
        for (Object ruta : new Object[] {"suelta.zip", null, 3, "\u0000"}) igual("export needs an absolute path", error(app.pide("export", "path", ruta)), "ruta " + ruta);
        for (Object valor : new Object[] {"4", new JsonArray(), true}) cierto(app.pide("distances", "view", valor).has("ok"), "tipo raro");
    }

    private static void muchas(Servidor servidor) throws Exception {
        List<Conexion> conexiones = new ArrayList<>();
        for (int i = 0; i < 25; i++) conexiones.add(servidor.conecta());
        List<long[]> pedidas = new ArrayList<>();
        long inicio = System.nanoTime();
        for (int vuelta = 0; vuelta < 2; vuelta++) {
            for (int i = 0; i < 25; i++) {
                String[] que = {"state", "query", "run", "suggest", "log_tail"};
                pedidas.add(new long[] {i, conexiones.get(i).manda(que[i % 5], "what", "gamerules", "line", "list")});
            }
        }
        for (long[] una : pedidas) cierto(conexiones.get((int) una[0]).espera(una[1], 20).get("ok").getAsBoolean(), "las 50");
        dato("50 peticiones de 25 clientes en %d ms", (System.nanoTime() - inicio) / 1_000_000);
        Conexion una = conexiones.getFirst();
        List<Long> seguidas = IntStream.range(0, 200).mapToObj(i -> una.manda("run", "line", "say " + i)).toList();
        inicio = System.nanoTime();
        for (long id : seguidas) cierto(una.espera(id, 30).get("ok").getAsBoolean(), "200 seguidas por la misma");
        dato("200 seguidas por la misma conexión en %d ms", (System.nanoTime() - inicio) / 1_000_000);
        conexiones.forEach(Conexion::cierra);
    }

    private static void fugaces(Servidor servidor) throws Exception {
        for (int i = 0; i < 60; i++) {
            Cliente cliente = new Cliente(servidor.socket);
            switch (i % 5) {
                case 0 -> cliente.manda("{\"op\":\"sta");
                case 1 -> cliente.manda("{\"op\":\"query\",\"what\":\"gamerules\"}\n".repeat(300));
                case 2 -> cliente.manda("{\"op\":\"run\",\"line\":\"say adiós\"}\n");
                case 3 -> cliente.manda("\u0000".repeat(500) + "\n[[[[");
                default -> cliente.manda("x".repeat(60_000));
            }
            cliente.cierra();
        }
        Conexion despues = servidor.conecta();
        igual("awake", despues.pide("state").get("state").getAsString(), "después de 60 que se van a mitad");
        cierto(servidor.linea("Fallo atendiendo") == null, "sin fallos apuntados");
        despues.cierra();
    }

    private static void jugadores(Conexion app, Servidor servidor) throws Exception {
        // Con la lista blanca puesta: solo pueden entrar si se ha apuntado a quien de verdad va a entrar.
        app.pide("run", "line", "whitelist on");
        for (int i = 0; i < JUGADORES; i++) app.pide("run", "line", "whitelist add JugaDor0000" + i);
        servidor.jugadores("target " + JUGADORES);
        app.espera(() -> app.pide("query", "what", "players").getAsJsonArray("data").size() == JUGADORES, 60, "entran los jugadores");
        app.espera(() -> app.avisos.contains("{\"event\":\"players\",\"count\":" + JUGADORES + "}"), 5, "aviso de jugadores");
        igual(JUGADORES, app.pide("state").get("players").getAsInt(), "state.players");
        app.pide("run", "line", "whitelist off");
        JsonObject uno = app.pide("query", "what", "players").getAsJsonArray("data").get(0).getAsJsonObject();
        dato("%s", uno);
        igual("[name, uuid, ping, dimension, x, y, z, gamemode, op]", uno.keySet().toString(), "campos");
        igual("overworld", uno.get("dimension").getAsString(), "dimensión");
        cierto(uno.get("uuid").getAsString().length() == 36 && !uno.get("op").getAsBoolean(), "uuid y op");
        String nombre = uno.get("name").getAsString();
        cierto(textos(app.pide("run", "line", "list uuids")).contains(nombre + " (" + uno.get("uuid").getAsString() + ")"), "list uuids");
        app.pide("run", "line", "op " + nombre);
        app.pide("run", "line", "gamemode creative " + nombre);
        app.pide("run", "line", "execute in minecraft:the_nether run tp " + nombre + " 10.5 100 -20.25");
        app.espera(() -> {
            for (JsonElement alguien : app.pide("query", "what", "players").getAsJsonArray("data")) {
                JsonObject el = alguien.getAsJsonObject();
                if (el.get("name").getAsString().equals(nombre)) {
                    return el.get("op").getAsBoolean() && el.get("gamemode").getAsString().equals("creative") && el.get("dimension").getAsString().equals("the_nether");
                }
            }
            return false;
        }, 10, "op, modo y dimensión al día");
        app.pide("run", "line", "gamemode survival " + nombre);
        cierto(app.pide("suggest", "line", "tp " + nombre.substring(0, 2)).toString().contains(nombre), "sugiere a los jugadores");

        // Quietos, para que lo que se cargue dependa solo de la distancia.
        servidor.jugadores("movement still");
        int lejos = trozosEstables(app);
        app.pide("distances", "view", 3, "simulation", 2);
        app.espera(() -> app.pide("state").get("chunks").getAsInt() < lejos * 0.7, 120, "con menos distancia, menos trozos");
        dato("trozos cargados: %d con distancia 8 y %d con 3", lejos, trozosEstables(app));
        app.pide("distances");

        // Y a volar, para que durante las copias se carguen y se descarguen trozos sin parar.
        servidor.jugadores("movement zigzag:20:4");
        Thread.sleep(8000);
    }

    private static int trozosEstables(Conexion app) throws InterruptedException {
        for (int antes = -1, iguales = 0, i = 0; ; i++) {
            int ahora = app.pide("state").get("chunks").getAsInt();
            iguales = ahora == antes ? iguales + 1 : 0;
            if (iguales >= 4 || i > 180) return ahora;
            antes = ahora;
            Thread.sleep(1000);
        }
    }

    private static Path copias(Conexion app, Servidor servidor) throws Exception {
        app.pide("run", "line", "scoreboard objectives add copia dummy");
        app.pide("run", "line", "scoreboard players set marca copia 1");
        app.pide("run", "line", "forceload add 0 0");
        app.espera(() -> textos(app.pide("run", "line", "setblock 0 200 0 minecraft:diamond_block")).contains("Changed"), 30, "el bloque de la marca");

        // Mientras se copia, otra conexión pregunta sin parar: lo que tarde en contestar es lo que se para el juego.
        AtomicBoolean sigue = new AtomicBoolean(true);
        AtomicLong peor = new AtomicLong();
        Conexion sondeo = servidor.conecta();
        Thread vigia = new Thread(() -> {
            while (sigue.get()) {
                long inicio = System.nanoTime();
                sondeo.pide("state");
                peor.accumulateAndGet((System.nanoTime() - inicio) / 1_000_000, Math::max);
            }
        });
        vigia.start();
        Path buena = null;
        for (int i = 0; i < 4; i++) {
            long inicio = System.nanoTime();
            JsonObject respuesta = app.pide("backup", "name", "con-gente-" + i);
            cierto(respuesta.get("ok").getAsBoolean(), "copia: " + respuesta);
            Path zip = Path.of(respuesta.get("path").getAsString());
            cierto(zip.getFileName().toString().matches("world-\\d{4}-\\d\\d-\\d\\d_\\d\\d-\\d\\d-\\d\\d-con-gente-" + i + "\\.zip"), "nombre " + zip);
            cierto(zip.getParent().equals(servidor.carpeta.resolve("backups")), "carpeta " + zip);
            dato("copia de %d jugadores volando: %.1f s, %.1f MB, %s", app.pide("state").get("players").getAsInt(),
                (System.nanoTime() - inicio) / 1e9, Files.size(zip) / 1e6, revisa(zip));
            if (i == 1) {
                buena = zip;
                app.pide("run", "line", "scoreboard players set marca copia 2");
                app.pide("run", "line", "setblock 0 200 0 minecraft:air");
            }
            Thread.sleep(1500);
        }
        sigue.set(false);
        vigia.join();
        dato("lo que más ha tardado «state» durante las copias: %d ms", peor.get());
        // A los 15 segundos sin noticias, Minecraft echa a los jugadores.
        cierto(peor.get() < 15_000, "la copia para el juego");
        cierto(textos(app.pide("run", "line", "save-off")).contains("now disabled"), "el autoguardado había vuelto");

        // Si alguien lo tenía quitado a mano, la copia no se lo pone.
        cierto(app.pide("backup", "name", "sin-guardado").get("ok").getAsBoolean(), "copia con save-off puesto");
        cierto(textos(app.pide("run", "line", "save-on")).contains("now enabled"), "seguía quitado");

        List<Conexion> dos = List.of(servidor.conecta(), servidor.conecta());
        long primera = dos.get(0).manda("backup", "name", "a-la-vez");
        long segunda = dos.get(1).manda("backup", "name", "a-la-vez");
        List<String> resultados = Stream.of(dos.get(0).espera(primera, 400), dos.get(1).espera(segunda, 400))
            .map(r -> r.has("error") ? r.get("error").getAsString() : "bien").sorted().toList();
        cierto(resultados.contains("bien") && (resultados.contains(Backups.BUSY) || resultados.equals(List.of("bien", "bien"))), "dos a la vez: " + resultados);
        dato("dos copias a la vez: %s", resultados);

        long copia = dos.get(0).manda("backup", "name", "y-guardar");
        cierto(dos.get(1).pide("save").get("ok").getAsBoolean(), "guardar a media copia espera y se hace");
        cierto(dos.get(0).espera(copia, 400).get("ok").getAsBoolean(), "y no la estropea");
        // C2ME escribe el terreno aunque el autoguardado esté parado: con él, repetir es lo normal.
        cierto(nombres(servidor.carpeta.resolve("mods")).stream().anyMatch(n -> n.startsWith("c2me")) || servidor.linea("vuelve a empezar") == null, "sin repetir ninguna");

        for (int i = 0; i < 3; i++) cierto(app.pide("backup", "keep", 2).get("ok").getAsBoolean(), "sin nombre");
        List<String> quedan = nombres(servidor.carpeta.resolve("backups"));
        igual(2L, quedan.stream().filter(n -> n.matches("world-[\\d_-]{19}\\.zip")).count(), "quedan dos sin nombre");
        cierto(quedan.stream().filter(n -> n.contains("con-gente")).count() == 4, "y todas las que lo tienen: " + quedan);

        Path destino = servidor.carpeta.resolve("fuera/de aquí/mundo ñ.zip");
        JsonObject exportado = app.pide("export", "path", destino.toString());
        igual(destino.toString(), exportado.get("path").getAsString(), "export");
        dato("exportado: %s", revisa(destino));
        cierto(error(app.pide("export", "path", servidor.carpeta.resolve("world/dentro.zip").toString())).contains("dentro de sí mismo"), "dentro del mundo no");
        cierto(restos(servidor.carpeta).isEmpty(), "sin restos: " + restos(servidor.carpeta));
        if (bots != null) app.pide("run", "line", "tellraw @a \"hola\"");
        return buena;
    }

    private static void paron(Servidor servidor) throws Exception {
        Conexion app = servidor.conecta();
        Conexion otra = servidor.conecta();
        app.manda("run", "line", "locate biome minecraft:mushroom_fields");
        Thread.sleep(30);
        long inicio = System.nanoTime();
        otra.espera(otra.manda("state"), 60);
        dato("con el juego ocupado, «state» ha esperado %d ms", (System.nanoTime() - inicio) / 1_000_000);
        app.cierra();
        otra.cierra();
    }

    // ------------------------------------------------------------------ otros arranques

    private static void abrirLaCopia(Path copia) throws Exception {
        paso("La copia se abre en otro servidor");
        Path carpeta = nueva("copia", copia);
        Servidor servidor = new Servidor(carpeta);
        servidor.esperaListo();
        Conexion app = servidor.conecta();
        app.espera(() -> app.pide("state").get("state").getAsString().equals("awake"), 10, "en marcha");
        cierto(textos(app.pide("run", "line", "scoreboard players get marca copia")).contains("marca has 1 "), "la marca es la de entonces");
        app.espera(() -> textos(app.pide("run", "line", "execute if block 0 200 0 minecraft:diamond_block")).contains("passed"), 20, "el bloque también");
        cierto(app.pide("run", "line", "stop").get("ok").getAsBoolean(), "parada con la orden de siempre");
        app.espera(() -> app.avisos.contains("{\"event\":\"stopping\"}"), 20, "también avisa");
        igual(0, servidor.codigo(90), "código de salida");
        for (String malo : List.of("Failed to load", "Failed to read", "Error loading saved data", "corrupt", "wrong location", "truncated")) {
            cierto(servidor.linea(malo) == null, "al abrirla dice: " + servidor.linea(malo));
        }
    }

    private static void puertoOcupado() throws Exception {
        paso("Si no puede arrancar, sale con 1");
        Path carpeta = nueva("puerto", null);
        try (ServerSocket ocupado = new ServerSocket(puerto(carpeta), 1)) {
            cierto(ocupado.isBound(), "ocupado");
            Servidor servidor = new Servidor(carpeta);
            igual(1, servidor.codigo(240), "código de salida");
            cierto(servidor.linea("FAILED TO BIND TO PORT") != null, "por el puerto");
        }
        Files.writeString(carpeta.resolve("eula.txt"), "eula=false\n");
        igual(1, new Servidor(carpeta).codigo(240), "sin aceptar el EULA tampoco es una parada normal");
    }

    private static void pararMientrasArranca() throws Exception {
        paso("Parar mientras arranca");
        Path carpeta = nueva("deprisa", null);
        Servidor servidor = new Servidor(carpeta);
        Conexion app = servidor.conecta();
        cierto(app.pide("stop").get("ok").getAsBoolean(), "stop");
        igual(0, servidor.codigo(300), "código de salida");
        cierto(app.avisos.contains("{\"event\":\"stopping\"}"), "avisa");
        cierto(Files.exists(carpeta.resolve("world/level.dat")), "con el mundo guardado");
        cierto(servidor.linea("Encountered an unexpected exception") == null, "y sin caerse");
    }

    private static void modsQueSePortanMal() throws Exception {
        paso("Con mods que se portan mal: tirar el servidor, dejar un hilo abierto, parar un ciclo, guardar sin parar y atascar el disco");
        Path carpeta = nueva("malo", null);
        try (var zip = new java.util.zip.ZipOutputStream(Files.newOutputStream(Files.createDirectories(carpeta.resolve("mods")).resolve("malo.jar")))) {
            zip.putNextEntry(new ZipEntry("fabric.mod.json"));
            zip.write("""
                {"schemaVersion":1,"id":"malo","version":"1","environment":"server","entrypoints":{"server":["dev.jowy05.jscraft.bridge.ModMalo"]}}
                """.getBytes(StandardCharsets.UTF_8));
            zip.putNextEntry(new ZipEntry("dev/jowy05/jscraft/bridge/ModMalo.class"));
            try (InputStream clase = ServidorReal.class.getResourceAsStream("ModMalo.class")) {
                clase.transferTo(zip);
            }
        }
        Servidor seCae = new Servidor(carpeta, true, "-Dmalo=cae");
        Conexion app = seCae.conecta();
        igual(1, seCae.codigo(300), "si se cae, no sale con 0 como hace Minecraft");
        cierto(app.avisos.contains("{\"event\":\"stopping\"}") && Files.notExists(seCae.socket), "avisa y recoge el socket");

        Servidor conHilo = new Servidor(carpeta, true, "-Dmalo=hilo");
        conHilo.esperaListo();
        conHilo.conecta().pide("stop");
        long inicio = System.nanoTime();
        igual(0, conHilo.codigo(120), "se cierra aunque quede un hilo");
        dato("con un hilo olvidado ha tardado %d s en cerrarse", (System.nanoTime() - inicio) / 1_000_000_000);

        Servidor seAtasca = new Servidor(carpeta, true, "-Dmalo=espera");
        seAtasca.esperaListo();
        Conexion sonda = seAtasca.conecta();
        sonda.espera(() -> seAtasca.linea("ciclo parado") != null, 60, "el ciclo parado");
        inicio = System.nanoTime();
        sonda.pide("state");
        long espera = (System.nanoTime() - inicio) / 1_000_000;
        cierto(espera > 2000, "con el ciclo parado no puede contestar, y ha contestado en " + espera + " ms");
        cierto(sonda.pide("state").get("tps").getAsDouble() < 19, "y después se nota en los TPS");
        sonda.pide("stop");
        igual(0, seAtasca.codigo(90), "código de salida");

        Servidor guarda = new Servidor(carpeta, true, "-Dmalo=guarda");
        guarda.esperaListo();
        Conexion otra = guarda.conecta();
        JsonObject copia = otra.pide("backup");
        cierto(copia.get("ok").getAsBoolean(), "copia con un mod que guarda sin parar: " + copia);
        dato("copia con un mod que guarda sin parar: %s, %s", revisa(Path.of(copia.get("path").getAsString())),
            guarda.linea("vuelve a empezar") == null ? "a la primera" : "repitiendo");
        otra.pide("stop");
        igual(0, guarda.codigo(90), "código de salida");

        Servidor atascado = new Servidor(carpeta, true, "-Dmalo=atasca");
        atascado.esperaListo();
        Conexion otraMas = atascado.conecta();
        otraMas.espera(() -> atascado.linea("disco atascado") != null, 60, "el disco atascado");
        inicio = System.nanoTime();
        long pedida = atascado.conecta().manda("backup");
        long peor = 0;
        while (atascado.linea("Backup saved to ") == null && System.nanoTime() - inicio < 85_000_000_000L) {
            long antes = System.nanoTime();
            otraMas.pide("state");
            peor = Math.max(peor, (System.nanoTime() - antes) / 1_000_000);
            Thread.sleep(100);
        }
        dato("con el disco atascado la copia ha tardado %d s, y «state», como mucho %d ms", (System.nanoTime() - inicio) / 1_000_000_000, peor);
        cierto(pedida > 0 && atascado.linea("lleva lo que ya está en el disco") != null, "avisa de que falta lo último");
        cierto(atascado.linea("Backup saved to ") != null && restos(carpeta).isEmpty(), "la copia sale sin esperar más");
        cierto(peor < 15_000, "y sin parar el juego");
        otraMas.pide("stop");
        igual(0, atascado.codigo(200), "código de salida");
    }

    private static void sinPropiedades() throws Exception {
        paso("Sin -Djsc.socket el servidor funciona igual");
        Path carpeta = nueva("suelto", null);
        Servidor servidor = new Servidor(carpeta, false);
        servidor.esperaListo();
        servidor.escribe("stop");
        igual(0, servidor.codigo(90), "código de salida");
        cierto(servidor.linea("falta -Djsc.socket") != null, "lo dice");
    }

    private static void conSigterm() throws Exception {
        paso("Con SIGTERM también se guarda");
        Path carpeta = nueva("senal", null);
        Servidor servidor = new Servidor(carpeta);
        servidor.esperaListo();
        Conexion app = servidor.conecta();
        app.pide("run", "line", "scoreboard objectives add senal dummy");
        app.pide("run", "line", "scoreboard players set marca senal 7");
        servidor.proceso.destroy();
        igual(143, servidor.codigo(120), "código de salida");
        cierto(app.avisos.contains("{\"event\":\"stopping\"}") && Files.notExists(servidor.socket), "avisa y recoge el socket");
        Servidor otraVez = new Servidor(carpeta);
        otraVez.esperaListo();
        Conexion vuelta = otraVez.conecta();
        cierto(textos(vuelta.pide("run", "line", "scoreboard players get marca senal")).contains("marca has 7 "), "se perdió el marcador");
        vuelta.pide("stop");
        igual(0, otraVez.codigo(120), "código de salida");
    }

    /** En una copia hay un rato en que el mundo no se guarda. Se pare cuando se pare, tiene que quedar todo en el disco. */
    private static void pararEnCualquierMomento() throws Exception {
        paso("Parar en cualquier momento de una copia");
        Path carpeta = nueva("paradas", null);
        int enteras = 0;
        for (int i = 0; i <= 6; i++) {
            Servidor servidor = new Servidor(carpeta);
            servidor.esperaListo();
            Conexion app = servidor.conecta();
            if (i == 0) {
                app.pide("run", "line", "scoreboard objectives add paradas dummy");
                app.pide("run", "line", "forceload add 0 0 100 100");
            } else {
                cierto(textos(app.pide("run", "line", "scoreboard players get marca paradas")).contains("marca has " + i + " "), "marcador de la parada " + i);
                String bloque = "execute if block " + i + " 200 0 minecraft:gold_block";
                app.espera(() -> textos(app.pide("run", "line", bloque)).contains("passed"), 20, "bloque de la parada " + i);
            }
            int siguiente = i + 1;
            app.espera(() -> textos(app.pide("run", "line", "setblock " + siguiente + " 200 0 minecraft:gold_block")).contains("Changed"), 60, "el bloque nuevo");
            app.pide("run", "line", "scoreboard players set marca paradas " + siguiente);
            // Por otra conexión: en la misma, el «stop» esperaría a que acabara la copia.
            servidor.conecta().manda("backup", "name", "parada");
            Thread.sleep(i * 130L);
            app.pide("stop");
            igual(0, servidor.codigo(120), "código de salida");
            cierto(restos(carpeta).isEmpty(), "restos: " + restos(carpeta));
        }
        for (String zip : nombres(carpeta.resolve("backups"))) {
            revisa(carpeta.resolve("backups").resolve(zip));
            enteras++;
        }
        dato("7 paradas; dio tiempo a acabar %d copias y están bien", enteras);
    }

    private static void automaticas() throws Exception {
        paso("Copias automáticas (unos cinco minutos)");
        Path carpeta = nueva("automaticas", null);
        Path copias = carpeta.resolve("backups");
        Files.createDirectories(copias);
        Files.write(copias.resolve("world-2026-01-01_00-00-00.zip.tmp"), new byte[9]);
        Files.write(copias.resolve("world-2026-01-01_00-00-00.zip.tmp.region0"), new byte[9]);
        Servidor servidor = new Servidor(carpeta, true, "-Djsc.backup.minutes=1", "-Djsc.backup.keep=2");
        servidor.esperaListo();
        Conexion app = servidor.conecta();
        Thread.sleep(75_000);
        igual(List.of(), nombres(copias), "sin nadie dentro no hace ninguna, y quita lo que quedó a medias");
        servidor.jugadores("target 1");
        app.espera(() -> nombres(copias).size() == 1 && !nombres(copias).getFirst().endsWith(".tmp"), 80, "con alguien, sí");
        cierto(servidor.linea("Backup saved to ") != null, "lo apunta como el motor");
        String primera = nombres(copias).getFirst();
        app.espera(() -> nombres(copias).size() == 2, 80, "otra al minuto");
        app.espera(() -> nombres(copias).size() == 2 && !nombres(copias).contains(primera), 80, "guarda dos: la primera se borra");
        servidor.jugadores("quit");
        app.espera(() -> app.pide("state").get("players").getAsInt() == 0, 20, "se va");
        // La de lo que jugó hasta irse, y ninguna más.
        Thread.sleep(65_000);
        List<String> despues = nombres(copias);
        Thread.sleep(65_000);
        igual(despues, nombres(copias), "sin nadie, el mundo es el de la última copia");
        app.pide("stop");
        igual(0, servidor.codigo(60), "código de salida");
    }

    // ------------------------------------------------------------------ revisar una copia

    /** Abre cada trozo de cada región y mira que esté entero y en su sitio. */
    private static String revisa(Path zip) throws IOException {
        Map<String, Integer> trozos = new TreeMap<>();
        boolean nivel = false;
        int jugadores = 0;
        try (ZipInputStream entrada = new ZipInputStream(Files.newInputStream(zip))) {
            for (ZipEntry archivo; (archivo = entrada.getNextEntry()) != null; ) {
                String nombre = archivo.getName();
                cierto(nombre.startsWith("world/") && !nombre.contains("..") && !nombre.endsWith("session.lock") && !nombre.endsWith(".tmp"), "sobra " + nombre);
                byte[] datos = entrada.readAllBytes();
                if (nombre.equals("world/level.dat")) nivel = NbtIo.readCompressed(new ByteArrayInputStream(datos), net.minecraft.nbt.NbtAccounter.unlimitedHeap()).contains("Data");
                if (nombre.startsWith("world/players/data/") && nombre.endsWith(".dat")) {
                    jugadores++;
                    cierto(NbtIo.readCompressed(new ByteArrayInputStream(datos), net.minecraft.nbt.NbtAccounter.unlimitedHeap()).contains("Pos"), "jugador roto " + nombre);
                }
                if (nombre.endsWith(".mca")) {
                    String tipo = nombre.replaceAll(".*/(\\w+)/r\\.[^/]+$", "$1");
                    trozos.merge(tipo, revisaRegion(nombre, tipo, datos), Integer::sum);
                }
            }
        }
        cierto(nivel, "level.dat");
        return trozos + ", " + jugadores + " jugadores";
    }

    private static int revisaRegion(String nombre, String tipo, byte[] region) throws IOException {
        if (region.length == 0) return 0;
        String[] partes = nombre.replaceAll(".*/r\\.(-?\\d+)\\.(-?\\d+)\\.mca", "$1 $2").split(" ");
        int rx = Integer.parseInt(partes[0]);
        int rz = Integer.parseInt(partes[1]);
        ByteBuffer datos = ByteBuffer.wrap(region);
        int buenos = 0;
        for (int i = 0; i < 1024; i++) {
            int donde = datos.getInt(i * 4);
            if (donde == 0) continue;
            int inicio = (donde >>> 8) * 4096;
            int largo = datos.getInt(inicio);
            igual(2, (int) datos.get(inicio + 4), "compresión en " + nombre);
            cierto(largo > 1 && largo + 4 <= (donde & 255) * 4096, "largo de un trozo en " + nombre);
            CompoundTag trozo;
            try (DataInputStream lector = new DataInputStream(new InflaterInputStream(new ByteArrayInputStream(region, inicio + 5, largo - 1)))) {
                trozo = NbtIo.read(lector);
            }
            int x = rx * 32 + i % 32;
            int z = rz * 32 + i / 32;
            if (tipo.equals("region")) {
                cierto(trozo.getIntOr("xPos", 1 << 30) == x && trozo.getIntOr("zPos", 1 << 30) == z, "trozo de otro sitio en " + nombre);
            } else if (tipo.equals("entities")) {
                int[] posicion = trozo.getIntArray("Position").orElseThrow();
                cierto(posicion[0] == x && posicion[1] == z, "criaturas de otro sitio en " + nombre);
            }
            buenos++;
        }
        return buenos;
    }

    // ------------------------------------------------------------------ preparar carpetas

    private static Path nueva(String nombre, Path mundo) throws Exception {
        Path carpeta = Path.of(nombre).toAbsolutePath();
        try (Stream<Path> archivos = Files.walk(original)) {
            for (Path archivo : archivos.toList()) {
                String dentro = original.relativize(archivo).toString().replace('\\', '/');
                if (dentro.matches("(world|backups|logs|crash-reports|prebake)(/.*)?|.*\\.(json|sock|log)|server\\.properties|eula\\.txt")) continue;
                Path destino = carpeta.resolve(dentro);
                if (Files.isDirectory(archivo)) {
                    Files.createDirectories(destino);
                    continue;
                }
                try {
                    // Los jars no cambian: un enlace ahorra casi 200 MB por carpeta.
                    if (dentro.endsWith(".jar")) Files.createLink(destino, archivo);
                    else Files.copy(archivo, destino);
                } catch (IOException | UnsupportedOperationException e) {
                    Files.copy(archivo, destino);
                }
            }
        }
        int puerto;
        try (ServerSocket libre = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            puerto = libre.getLocalPort();
        }
        Files.writeString(carpeta.resolve("eula.txt"), "eula=true\n");
        // Lo de los últimos tres renglones lo pone también la app.
        Files.writeString(carpeta.resolve("server.properties"), "server-port=" + puerto + """

            online-mode=false
            white-list=false
            view-distance=8
            simulation-distance=6
            level-seed=2612
            spawn-protection=0
            allow-flight=true
            max-players=20
            sync-chunk-writes=false
            use-native-transport=false
            max-tick-time=-1
            """.stripIndent());
        if (mundo != null) {
            try (ZipInputStream entrada = new ZipInputStream(Files.newInputStream(mundo))) {
                for (ZipEntry archivo; (archivo = entrada.getNextEntry()) != null; ) {
                    Path destino = carpeta.resolve(archivo.getName()).normalize();
                    cierto(destino.startsWith(carpeta), "ruta que se sale: " + archivo.getName());
                    Files.createDirectories(destino.getParent());
                    Files.copy(entrada, destino);
                }
            }
        }
        return carpeta;
    }

    private static int puerto(Path carpeta) throws IOException {
        for (String linea : Files.readAllLines(carpeta.resolve("server.properties"))) {
            if (linea.startsWith("server-port=")) return Integer.parseInt(linea.substring("server-port=".length()).trim());
        }
        throw new IOException("sin server-port");
    }

    private static int cuantosMods(Path carpeta) throws IOException {
        Path mods = carpeta.resolve("mods");
        return Files.isDirectory(mods) ? (int) nombres(mods).stream().filter(n -> n.endsWith(".jar")).count() : 0;
    }

    private static List<String> nombres(Path carpeta) {
        if (!Files.isDirectory(carpeta)) return List.of();
        try (Stream<Path> archivos = Files.list(carpeta)) {
            return archivos.map(a -> a.getFileName().toString()).sorted().toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static List<String> restos(Path carpeta) {
        return nombres(carpeta.resolve("backups")).stream().filter(n -> !n.endsWith(".zip")).toList();
    }

    // ------------------------------------------------------------------ leer respuestas

    private static String textos(JsonObject respuesta) {
        cierto(respuesta.get("ok").getAsBoolean(), "ha fallado: " + respuesta);
        StringBuilder todo = new StringBuilder();
        for (JsonElement linea : respuesta.getAsJsonArray("feedback")) todo.append(linea.getAsString()).append('\n');
        return todo.toString();
    }

    private static String error(JsonObject respuesta) {
        cierto(!respuesta.get("ok").getAsBoolean(), "tenía que fallar: " + respuesta);
        return respuesta.get("error").getAsString();
    }

    private static String sinId(JsonObject respuesta) {
        return respuesta.toString().replaceAll(",\"id\":\\d+}$", "");
    }

    /** Una conexión como las de la app: manda peticiones numeradas y va apartando los avisos. */
    private static final class Conexion {
        final List<String> avisos = new CopyOnWriteArrayList<>();
        private final Cliente cliente;
        private final Map<Long, JsonObject> respuestas = Collections.synchronizedMap(new TreeMap<>());
        private final AtomicLong siguiente = new AtomicLong();
        private volatile boolean cerrada;

        Conexion(Path socket) {
            cliente = new Cliente(socket);
            Thread lector = new Thread(() -> {
                for (JsonObject linea; (linea = cliente.lee()) != null; ) {
                    if (linea.has("event")) {
                        if (!linea.get("event").getAsString().equals("log")) avisos.add(linea.toString());
                    } else {
                        synchronized (respuestas) {
                            respuestas.put(linea.has("id") ? linea.get("id").getAsLong() : -1, linea);
                            respuestas.notifyAll();
                        }
                    }
                }
                cerrada = true;
            });
            lector.setDaemon(true);
            lector.start();
        }

        long manda(Object op, Object... campos) {
            JsonObject peticion = new JsonObject();
            long id = siguiente.incrementAndGet();
            peticion.addProperty("id", id);
            pon(peticion, "op", op);
            for (int i = 0; i < campos.length; i += 2) pon(peticion, (String) campos[i], campos[i + 1]);
            cliente.manda(peticion + "\n");
            return id;
        }

        private static void pon(JsonObject donde, String clave, Object valor) {
            switch (valor) {
                case null -> donde.add(clave, null);
                case String texto -> donde.addProperty(clave, texto);
                case Number numero -> donde.addProperty(clave, numero);
                case Boolean bandera -> donde.addProperty(clave, bandera);
                default -> donde.add(clave, (JsonElement) valor);
            }
        }

        JsonObject espera(long id, int segundos) {
            long fin = System.nanoTime() + TimeUnit.SECONDS.toNanos(segundos);
            synchronized (respuestas) {
                while (!respuestas.containsKey(id)) {
                    long queda = TimeUnit.NANOSECONDS.toMillis(fin - System.nanoTime());
                    if (queda <= 0 || cerrada) throw new AssertionError(cerrada ? "conexión cerrada" : "sin respuesta en " + segundos + " s");
                    try {
                        respuestas.wait(Math.min(queda, 200));
                    } catch (InterruptedException e) {
                        throw new IllegalStateException(e);
                    }
                }
                return respuestas.remove(id);
            }
        }

        JsonObject pide(Object op, Object... campos) {
            return espera(manda(op, campos), 400);
        }

        void espera(BooleanSupplier que, int segundos, String nombre) {
            for (long fin = System.nanoTime() + TimeUnit.SECONDS.toNanos(segundos); !que.getAsBoolean(); ) {
                if (System.nanoTime() > fin) throw new AssertionError("no llega: " + nombre);
                try {
                    Thread.sleep(200);
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
            }
        }

        void cierra() {
            cliente.cierra();
        }
    }

    /** Un servidor encendido y, si hacen falta, sus jugadores falsos. */
    private static final class Servidor {
        final Path carpeta;
        final Path socket;
        private final Process proceso;
        private final List<String> salida = new CopyOnWriteArrayList<>();
        private final Thread lector;
        private Process jugadores;

        Servidor(Path carpeta) throws IOException {
            this(carpeta, true);
        }

        Servidor(Path carpeta, boolean conSocket, String... opciones) throws IOException {
            this.carpeta = carpeta;
            // La ruta de un socket no puede pasar de unos cien caracteres: aquí, relativa a la carpeta de las pruebas.
            socket = Path.of("").toAbsolutePath().relativize(carpeta).resolve("puente.sock");
            // En un móvil no hay `java` que ejecutar: allí, `-Dlanzador=<guion>` lo arranca como la app, con estas opciones detrás.
            String lanzador = System.getProperty("lanzador");
            List<String> orden = new ArrayList<>(lanzador != null ? List.of("sh", lanzador)
                : List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-Xmx1g", "-XX:+UseSerialGC"));
            orden.add("-Dfabric.addMods=" + puente);
            if (conSocket) orden.add("-Djsc.socket=puente.sock");
            orden.addAll(List.of(opciones));
            if (lanzador == null) orden.addAll(List.of("-jar", "fabric-server-launch.jar", "nogui"));
            Files.deleteIfExists(carpeta.resolve("puente.sock"));
            proceso = new ProcessBuilder(orden).directory(carpeta.toFile()).redirectErrorStream(true).start();
            Runtime.getRuntime().addShutdownHook(new Thread(this::mata));
            lector = new Thread(() -> {
                try (BufferedReader lineas = new BufferedReader(new InputStreamReader(proceso.getInputStream(), StandardCharsets.UTF_8));
                     var registro = Files.newBufferedWriter(Path.of(carpeta.getFileName() + ".log"))) {
                    for (String linea; (linea = lineas.readLine()) != null; ) {
                        salida.add(linea);
                        registro.write(linea);
                        registro.newLine();
                        registro.flush();
                    }
                } catch (IOException e) {
                    // Se ha cerrado.
                }
            });
            lector.setDaemon(true);
            lector.start();
        }

        String linea(String que) {
            return salida.stream().filter(linea -> linea.contains(que)).findFirst().orElse(null);
        }

        void esperaListo() throws InterruptedException {
            for (int i = 0; i < 1200; i++) {
                if (linea("Done (") != null) return;
                if (!proceso.isAlive()) break;
                Thread.sleep(250);
            }
            throw new AssertionError("no arranca: " + salida.subList(Math.max(0, salida.size() - 20), salida.size()));
        }

        Conexion conecta() throws InterruptedException {
            for (int i = 0; ; i++) {
                try {
                    return new Conexion(socket);
                } catch (UncheckedIOException e) {
                    if (i > 1200 || !proceso.isAlive()) throw e;
                    Thread.sleep(100);
                }
            }
        }

        void escribe(String linea) throws IOException {
            proceso.getOutputStream().write((linea + "\n").getBytes(StandardCharsets.UTF_8));
            proceso.getOutputStream().flush();
        }

        void jugadores(String orden) throws IOException {
            if (jugadores == null) {
                jugadores = new ProcessBuilder(bots.toString(), "--host", "127.0.0.1", "--port", String.valueOf(puerto(carpeta)), "--prefix", "JugaDor", "--view-distance", "8", "--radius", "40")
                    .redirectOutput(Path.of(carpeta.getFileName() + "-jugadores.log").toFile()).redirectErrorStream(true).start();
            }
            jugadores.getOutputStream().write((orden + "\n").getBytes(StandardCharsets.UTF_8));
            jugadores.getOutputStream().flush();
        }

        int codigo(int segundos) throws InterruptedException {
            if (!proceso.waitFor(segundos, TimeUnit.SECONDS)) {
                mata();
                throw new AssertionError("no termina en " + segundos + " s");
            }
            lector.join(3000);
            mata();
            return proceso.exitValue();
        }

        void mata() {
            proceso.destroyForcibly();
            if (jugadores != null) jugadores.destroyForcibly();
        }
    }
}
