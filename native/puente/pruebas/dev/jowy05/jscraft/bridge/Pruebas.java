package dev.jowy05.jscraft.bridge;

import com.google.gson.JsonObject;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import java.util.zip.CRC32;
import java.util.zip.InflaterInputStream;
import java.util.zip.Inflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import net.minecraft.server.players.NameAndId;

/** Lo que se puede probar sin un servidor. Se lanza con `java native/puente/Compilar.java --pruebas`. */
public final class Pruebas {
    private interface Prueba {
        void run() throws Exception;
    }

    private static int fallos;

    public static void main(String[] args) throws Exception {
        prueba("El compresor propio da deflate normal con cualquier dato", Pruebas::compresor);
        prueba("La copia lleva el mundo entero y nada más", Pruebas::copiaEntera);
        prueba("Si el terreno cambia a media copia, no vale", Pruebas::terrenoQueCambia);
        prueba("Una región que se está escribiendo se copia entera", Pruebas::regionEnMarcha);
        prueba("Un .dat a medio escribir no se cuela", Pruebas::datAMedias);
        prueba("La base de datos de un mod sale entera y con su diario", Pruebas::baseDeDatos);
        prueba("Un .dat grande a medio escribir tampoco se cuela", Pruebas::datGrandeAMedias);
        prueba("Un archivo que crece sin parar no alarga la copia", Pruebas::archivoQueCrece);
        prueba("Se puede cancelar y no acepta una carpeta que no es un mundo", Pruebas::cancelar);
        prueba("Solo se comprime lo que no viene comprimido", Pruebas::yaComprimido);
        prueba("Ritmo: 20 por segundo, parones y pausas", Pruebas::ritmo);
        prueba("Un mensaje no se hace pasar por varias líneas", Pruebas::lineas);
        prueba("Órdenes de una línea y nombres de copia", Pruebas::textos);
        prueba("Entre dos que solo cambian en las mayúsculas, el que se ha escrito", Pruebas::mayusculas);
        prueba("Quién llama desde casa y quién desde fuera", Pruebas::deCasa);
        prueba("En la puerta: prisa a quien se calla, y sitio aunque llamen muchos", Pruebas::enLaPuerta);
        prueba("El socket contesta en orden y a varios a la vez", Pruebas::socketEnOrden);
        prueba("Peticiones partidas, sin salto final, enormes o que no son JSON", Pruebas::socketPeticionesRaras);
        prueba("Quien no lee no estorba y acaba fuera", Pruebas::socketSinLeer);
        prueba("Sin respuesta a tiempo se dice, y la tardía no cuenta", Pruebas::socketTarde);
        prueba("Demasiados clientes", Pruebas::socketLleno);
        prueba("Al cerrar llega lo último que se ha dicho", Pruebas::socketDespedida);
        prueba("Sustituye el socket viejo, pero no un archivo cualquiera", Pruebas::socketViejo);
        System.out.println(fallos == 0 ? "Todo bien" : "FALLAN " + fallos);
        System.exit(fallos == 0 ? 0 : 1);
    }

    private static void prueba(String nombre, Prueba prueba) throws InterruptedException {
        long inicio = System.nanoTime();
        Throwable[] fallo = {new AssertionError("se ha quedado colgada")};
        Thread hilo = new Thread(() -> {
            try {
                prueba.run();
                fallo[0] = null;
            } catch (Throwable t) {
                fallo[0] = t;
            }
        });
        hilo.setDaemon(true);
        hilo.start();
        hilo.join(120_000);
        if (fallo[0] == null) {
            System.out.printf("  bien   %s (%d ms)%n", nombre, (System.nanoTime() - inicio) / 1_000_000);
            return;
        }
        fallos++;
        System.out.println("  FALLA  " + nombre);
        fallo[0].printStackTrace(System.out);
    }

    static void cierto(boolean condicion, String que) {
        if (!condicion) throw new AssertionError(que);
    }

    static void igual(Object esperado, Object hay, String que) {
        cierto(esperado.equals(hay), que + ": se esperaba «" + esperado + "» y hay «" + hay + "»");
    }

    // ------------------------------------------------------------------ copia

    private static void compresor() throws Exception {
        Random azar = new Random(7);
        ZeroSqueezer squeezer = new ZeroSqueezer();
        for (int vuelta = 0; vuelta < 400; vuelta++) {
            ByteArrayOutputStream datos = new ByteArrayOutputStream();
            for (int i = azar.nextInt(12); i > 0; i--) {
                byte[] trozo = new byte[azar.nextInt(azar.nextBoolean() ? 120 : 150_000)];
                // Ceros sueltos, rachas justo en el límite y rachas largas, mezclados con datos.
                if (azar.nextInt(3) > 0) azar.nextBytes(trozo);
                datos.write(trozo);
                datos.write(new byte[44 + azar.nextInt(9)]);
            }
            byte[] original = datos.toByteArray();
            squeezer.reset();
            ByteArrayOutputStream salida = new ByteArrayOutputStream();
            byte[] cubo = new byte[300 + azar.nextInt(70_000)];
            int pos = 0;
            while (pos < original.length) {
                int n = Math.min(original.length - pos, 1 + azar.nextInt(130_000));
                squeezer.setInput(original, pos, n);
                while (!squeezer.needsInput()) salida.write(cubo, 0, squeezer.deflate(cubo, 0, cubo.length));
                pos += n;
            }
            squeezer.finish();
            while (!squeezer.finished()) salida.write(cubo, 0, squeezer.deflate(cubo, 0, cubo.length));
            byte[] vuelto = new InflaterInputStream(new ByteArrayInputStream(salida.toByteArray()), new Inflater(true)).readAllBytes();
            cierto(Arrays.equals(original, vuelto), "no se recupera lo mismo en la vuelta " + vuelta);
            igual((long) original.length, squeezer.getBytesRead(), "bytes leídos");
            igual((long) salida.size(), squeezer.getBytesWritten(), "bytes escritos");
        }
        squeezer.reset();
        squeezer.setInput(new byte[1_000_000], 0, 1_000_000);
        squeezer.finish();
        cierto(squeezer.deflate(new byte[100_000], 0, 100_000) < 8000, "un millón de ceros tiene que quedarse en nada");
    }

    /** Un mundo de mentira, con regiones que siguen el formato de verdad. */
    private static Path mundo() throws Exception {
        Path mundo = Files.createTempDirectory(Path.of("").toAbsolutePath(), "mundo-");
        Random azar = new Random(3);
        Files.write(mundo.resolve("session.lock"), new byte[3]);
        Files.write(mundo.resolve("level123.tmp"), new byte[3]);
        Files.write(mundo.resolve("level.dat"), new byte[400]);
        for (String carpeta : List.of("region", "entities", "poi")) {
            Path dir = Files.createDirectories(mundo.resolve("dimensions/minecraft/overworld/" + carpeta));
            for (int i = 0; i < 3; i++) new Region(dir.resolve("r." + i + ".0.mca")).llena(200, azar);
        }
        Files.createDirectories(mundo.resolve("players/data"));
        Files.write(mundo.resolve("players/data/ñandú.dat"), new byte[900]);
        Files.writeString(mundo.resolve("players/data/estadísticas.json"), "{\"a\":1}".repeat(3000));
        byte[] grande = new byte[3 << 20];
        azar.nextBytes(grande);
        Files.write(Files.createDirectories(mundo.resolve("datapacks")).resolve("grande.zip"), grande);
        Files.write(mundo.resolve("vacío.txt"), new byte[0]);
        return mundo;
    }

    /** Escribe trozos como `RegionFile`: primero el dato en sectores libres, luego la cabecera, y solo entonces suelta los viejos. */
    private static final class Region {
        private final Path archivo;
        private final int[] sectores = new int[1024];
        private final int[] cuantos = new int[1024];
        private final java.util.BitSet usados = new java.util.BitSet();

        Region(Path archivo) {
            this.archivo = archivo;
            usados.set(0, 2);
        }

        void llena(int trozos, Random azar) throws IOException {
            try (RandomAccessFile f = new RandomAccessFile(archivo.toFile(), "rw")) {
                for (int i = 0; i < trozos; i++) escribe(f, i, azar);
            }
        }

        void escribe(RandomAccessFile f, int trozo, Random azar) throws IOException {
            byte[] cuerpo = new byte[1000 + azar.nextInt(20_000)];
            azar.nextBytes(cuerpo);
            CRC32 crc = new CRC32();
            crc.update(cuerpo);
            // Largo, tipo 2 (zlib), qué trozo es, su suma y los datos.
            ByteBuffer dato = ByteBuffer.allocate(13 + cuerpo.length);
            dato.putInt(9 + cuerpo.length).put((byte) 2).putInt(trozo).putInt((int) crc.getValue()).put(cuerpo);
            int hacen = Math.ceilDiv(dato.capacity(), 4096);
            int libre = 2;
            while (usados.nextSetBit(libre) >= 0 && usados.nextSetBit(libre) < libre + hacen) libre = usados.nextClearBit(usados.nextSetBit(libre));
            f.seek(libre * 4096L);
            f.write(dato.array());
            usados.set(libre, libre + hacen);
            if (cuantos[trozo] > 0) usados.clear(sectores[trozo], sectores[trozo] + cuantos[trozo]);
            sectores[trozo] = libre;
            cuantos[trozo] = hacen;
            ByteBuffer cabecera = ByteBuffer.allocate(8192);
            for (int i = 0; i < 1024; i++) cabecera.putInt(i * 4, sectores[i] << 8 | cuantos[i]);
            cabecera.putInt(4096 + trozo * 4, (int) System.nanoTime());
            f.seek(0);
            f.write(cabecera.array());
        }

        static int comprueba(byte[] region) {
            ByteBuffer datos = ByteBuffer.wrap(region);
            int buenos = 0;
            for (int i = 0; i < 1024; i++) {
                int donde = datos.getInt(i * 4);
                if (donde == 0) continue;
                int inicio = (donde >>> 8) * 4096;
                int largo = datos.getInt(inicio);
                igual(i, datos.getInt(inicio + 5), "trozo cambiado de sitio");
                CRC32 crc = new CRC32();
                crc.update(region, inicio + 13, largo - 9);
                igual(datos.getInt(inicio + 9), (int) crc.getValue(), "trozo " + i + " roto");
                buenos++;
            }
            return buenos;
        }
    }

    private static Map<String, byte[]> leeZip(Path zip) throws IOException {
        Map<String, byte[]> todo = new LinkedHashMap<>();
        try (ZipInputStream in = new ZipInputStream(Files.newInputStream(zip))) {
            for (ZipEntry entrada; (entrada = in.getNextEntry()) != null; ) todo.put(entrada.getName(), in.readAllBytes());
        }
        return todo;
    }

    private static Path copia(Path mundo, boolean estricta) throws IOException {
        Path zip = mundo.resolveSibling(mundo.getFileName() + ".zip");
        try (WorldZip copia = new WorldZip(mundo, zip, estricta, () -> false)) {
            copia.copy();
            copia.finish();
        }
        return zip;
    }

    private static void copiaEntera() throws Exception {
        Path mundo = mundo();
        for (boolean estricta : new boolean[] {true, false}) {
            Path zip = copia(mundo, estricta);
            Map<String, byte[]> dentro = leeZip(zip);
            igual("world/level.dat", dentro.keySet().iterator().next(), "el primero");
            int archivos = 0;
            try (var todos = Files.walk(mundo)) {
                for (Path archivo : todos.filter(Files::isRegularFile).toList()) {
                    String nombre = "world/" + mundo.relativize(archivo).toString().replace('\\', '/');
                    boolean sobra = nombre.endsWith("session.lock") || nombre.endsWith(".tmp");
                    if (sobra) cierto(!dentro.containsKey(nombre), "no tiene que estar " + nombre);
                    else {
                        archivos++;
                        cierto(Arrays.equals(Files.readAllBytes(archivo), dentro.get(nombre)), "distinto " + nombre);
                    }
                }
            }
            igual(archivos, dentro.size(), "cuántos archivos");
            try (var lector = new java.util.zip.ZipFile(zip.toFile())) {
                igual(archivos, lector.size(), "con el índice del ZIP");
            }
            cierto(Files.notExists(Path.of(zip + ".region")), "queda el archivo de paso");
            // Un tercio de cada región es relleno: tiene que notarse.
            cierto(Files.size(zip) < dentro.values().stream().mapToLong(b -> b.length).sum() * 0.93, "no ha encogido");
        }
    }

    private static void terrenoQueCambia() throws Exception {
        Path mundo = mundo();
        Path zip = mundo.resolveSibling(mundo.getFileName() + ".zip");
        Path archivo = mundo.resolve("dimensions/minecraft/overworld/region/r.2.0.mca");
        Files.delete(archivo);
        Region region = new Region(archivo);
        region.llena(100, new Random(2));
        // Lo que no es guardar un trozo no cuenta: Minecraft rellena el último sector al cerrar una región.
        try (WorldZip copia = new WorldZip(mundo, zip, true, () -> false)) {
            Files.write(archivo, new byte[77], StandardOpenOption.APPEND);
            copia.copy();
            copia.finish();
        }
        igual(100, Region.comprueba(leeZip(zip).get("world/dimensions/minecraft/overworld/region/r.2.0.mca")), "con el relleno");
        for (String cambio : List.of("un trozo", "borrado")) {
            try (WorldZip copia = new WorldZip(mundo, zip, true, () -> false)) {
                if (cambio.equals("borrado")) Files.delete(archivo);
                else try (RandomAccessFile f = new RandomAccessFile(archivo.toFile(), "rw")) {
                    region.escribe(f, 41, new Random(9));
                }
                copia.copy();
                throw new AssertionError("ha dado por buena una copia con el terreno cambiado: " + cambio);
            } catch (WorldZip.WorldChanged e) {
                cierto(e.getMessage().endsWith("r.2.0.mca"), "dice cuál: " + e.getMessage());
            }
        }
        // Y si alguien llega tarde a una región que ya se había copiado, tampoco: se escribe en la primera con la última a medias.
        Path primera = mundo.resolve("dimensions/minecraft/overworld/region/r.0.0.mca");
        AtomicInteger miradas = new AtomicInteger();
        try (WorldZip ensayo = new WorldZip(mundo, zip, true, () -> miradas.incrementAndGet() < 0)) {
            ensayo.copy();
        }
        int ultima = miradas.getAndSet(0);
        try (WorldZip copia = new WorldZip(mundo, zip, true, () -> {
            if (miradas.incrementAndGet() == ultima) {
                try (RandomAccessFile f = new RandomAccessFile(primera.toFile(), "rw")) {
                    f.seek(4096);
                    f.writeInt(12345);
                } catch (IOException e) {
                    throw new java.io.UncheckedIOException(e);
                }
            }
            return false;
        })) {
            copia.copy();
            throw new AssertionError("no ha visto que han escrito en una región ya copiada");
        } catch (WorldZip.WorldChanged e) {
            cierto(e.getMessage().endsWith("r.0.0.mca"), "dice cuál: " + e.getMessage());
        }
    }

    private static void regionEnMarcha() throws Exception {
        Path mundo = mundo();
        Path archivo = mundo.resolve("dimensions/minecraft/overworld/entities/r.1.0.mca");
        Files.delete(archivo);
        Region region = new Region(archivo);
        region.llena(300, new Random(5));
        AtomicBoolean sigue = new AtomicBoolean(true);
        AtomicInteger escritos = new AtomicInteger();
        Thread escritor = new Thread(() -> {
            Random azar = new Random(11);
            try (RandomAccessFile f = new RandomAccessFile(archivo.toFile(), "rw")) {
                while (sigue.get()) {
                    // A rachas, como el juego: varios trozos seguidos y un respiro.
                    for (int i = 0; i < 6; i++, escritos.incrementAndGet()) region.escribe(f, azar.nextInt(300), azar);
                    Thread.sleep(azar.nextInt(60));
                }
            } catch (Exception e) {
                e.printStackTrace(System.out);
            }
        });
        escritor.start();
        try {
            long fin = System.nanoTime() + 3_000_000_000L;
            for (int copias = 0; copias < 6 || System.nanoTime() < fin; copias++) {
                Path zip = copia(mundo, true);
                igual(300, Region.comprueba(leeZip(zip).get("world/dimensions/minecraft/overworld/entities/r.1.0.mca")), "trozos enteros");
            }
            cierto(escritos.get() > 50, "casi no se ha escrito: " + escritos);
        } finally {
            sigue.set(false);
            escritor.join();
        }
    }

    private static void datAMedias() throws Exception {
        Path mundo = mundo();
        Path marcador = mundo.resolve("data/minecraft/scoreboard.dat");
        Files.createDirectories(marcador.getParent());
        ByteArrayOutputStream entero = new ByteArrayOutputStream();
        byte[] dentro = new byte[60_000];
        new Random(1).nextBytes(dentro);
        try (var gzip = new java.util.zip.GZIPOutputStream(entero)) {
            gzip.write(dentro);
        }
        Files.write(marcador, entero.toByteArray());
        AtomicBoolean sigue = new AtomicBoolean(true);
        Thread escritor = new Thread(() -> {
            // Como `NbtIo.writeCompressed`: vacía el archivo y lo va llenando. Está a medias la mitad del tiempo.
            while (sigue.get()) {
                try (var out = Files.newOutputStream(marcador)) {
                    Thread.sleep(8);
                    out.write(entero.toByteArray(), 0, 30_000);
                    Thread.sleep(8);
                    out.write(entero.toByteArray(), 30_000, entero.size() - 30_000);
                } catch (IOException | InterruptedException e) {
                    e.printStackTrace(System.out);
                }
                pausa(30);
            }
        });
        escritor.start();
        try {
            for (int i = 0; i < 12; i++) {
                byte[] copiado = leeZip(copia(mundo, true)).get("world/data/minecraft/scoreboard.dat");
                cierto(Arrays.equals(entero.toByteArray(), copiado), "copiado a medias: " + copiado.length + " de " + entero.size());
            }
        } finally {
            sigue.set(false);
            escritor.join();
        }
    }

    private static void baseDeDatos() throws Exception {
        Path mundo = mundo();
        Path base = mundo.resolve("ledger.sqlite");
        Path diario = mundo.resolve("ledger.sqlite-wal");
        AtomicBoolean sigue = new AtomicBoolean(true);
        AtomicInteger vueltas = new AtomicInteger();
        Thread escritor = new Thread(() -> {
            // Un mod que no se entera de que hay una copia: reescribe la base a trozos y después su diario, y descansa un rato.
            for (byte n = 1; sigue.get(); n++) {
                byte[] trozo = new byte[256 << 10];
                Arrays.fill(trozo, n);
                try (var out = java.nio.channels.FileChannel.open(base, StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
                    for (int i = 0; i < 8; i++) {
                        out.write(ByteBuffer.wrap(trozo));
                        pausa(10);
                    }
                    Files.write(diario, new byte[] {n});
                } catch (IOException e) {
                    e.printStackTrace(System.out);
                }
                vueltas.incrementAndGet();
                pausa(400);
            }
        });
        escritor.start();
        try {
            while (vueltas.get() == 0) pausa(20);
            for (int i = 0; i < 8; i++) {
                Map<String, byte[]> copiado = leeZip(copia(mundo, true));
                byte[] datos = copiado.get("world/ledger.sqlite");
                igual(2 << 20, datos.length, "la base, entera");
                byte primero = datos[0];
                cierto(IntStream.range(0, datos.length).allMatch(b -> datos[b] == primero), "la base mezcla dos momentos");
                int diferencia = primero - copiado.get("world/ledger.sqlite-wal")[0];
                cierto(diferencia == 0 || diferencia == 1, "el diario es de otro momento que la base: " + diferencia);
            }
        } finally {
            sigue.set(false);
            escritor.join();
        }
        // El diario suelto, sin su base, también va.
        Files.delete(base);
        cierto(leeZip(copia(mundo, true)).containsKey("world/ledger.sqlite-wal"), "un diario sin base");
    }

    private static void datGrandeAMedias() throws Exception {
        Path mundo = mundo();
        Path datos = mundo.resolve("data/mod.dat");
        Files.createDirectories(datos.getParent());
        ByteArrayOutputStream entero = new ByteArrayOutputStream();
        byte[] dentro = new byte[3 << 20];
        new Random(2).nextBytes(dentro);
        try (var gzip = new java.util.zip.GZIPOutputStream(entero)) {
            gzip.write(dentro);
        }
        int mitad = entero.size() / 2;
        Files.write(datos, entero.toByteArray());
        AtomicBoolean sigue = new AtomicBoolean(true);
        Thread escritor = new Thread(() -> {
            while (sigue.get()) {
                try (var out = Files.newOutputStream(datos)) {
                    out.write(entero.toByteArray(), 0, mitad);
                    Thread.sleep(60);
                    out.write(entero.toByteArray(), mitad, entero.size() - mitad);
                } catch (IOException | InterruptedException e) {
                    e.printStackTrace(System.out);
                }
                pausa(300);
            }
        });
        escritor.start();
        try {
            for (int i = 0; i < 8; i++) {
                byte[] copiado = leeZip(copia(mundo, true)).get("world/data/mod.dat");
                cierto(Arrays.equals(entero.toByteArray(), copiado), "copiado a medias: " + copiado.length + " de " + entero.size());
            }
        } finally {
            sigue.set(false);
            escritor.join();
        }
    }

    private static void archivoQueCrece() throws Exception {
        Path mundo = mundo();
        Path registro = mundo.resolve("registro.txt");
        Files.write(registro, new byte[2 << 20]);
        AtomicInteger lecturas = new AtomicInteger();
        Path zip = mundo.resolveSibling(mundo.getFileName() + ".zip");
        // Cada vez que se lee un poco, crece más de lo leído: sin límite no acabaría nunca.
        try (WorldZip copia = new WorldZip(mundo, zip, true, () -> {
            try {
                Files.write(registro, new byte[200 << 10], StandardOpenOption.APPEND);
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
            return lecturas.incrementAndGet() > 1500;
        })) {
            copia.copy();
            copia.finish();
        }
        cierto(leeZip(zip).get("world/registro.txt").length >= 2 << 20, "está lo que había");
    }

    private static void cancelar() throws Exception {
        Path mundo = mundo();
        Path zip = mundo.resolveSibling(mundo.getFileName() + ".zip");
        AtomicInteger miradas = new AtomicInteger();
        try (WorldZip copia = new WorldZip(mundo, zip, true, () -> miradas.incrementAndGet() > 5)) {
            copia.copy();
            throw new AssertionError("no se ha cancelado");
        } catch (WorldZip.Cancelled e) {
            // Es lo que se espera.
        }
        Files.delete(zip);
        Files.delete(mundo.resolve("level.dat"));
        try (WorldZip copia = new WorldZip(mundo, zip, true, () -> false)) {
            throw new AssertionError("ha aceptado una carpeta sin level.dat: " + copia);
        } catch (java.nio.file.NoSuchFileException e) {
            cierto(e.getMessage().endsWith("level.dat"), "dice qué falta: " + e.getMessage());
        }
    }

    private static void yaComprimido() {
        for (int tipo : new int[] {1, 2, 3, 4, 0x82}) {
            ByteBuffer region = ByteBuffer.allocate(20_000);
            region.putInt(4 * 7, 3 << 8 | 1);
            region.putInt(3 * 4096, 500).put(3 * 4096 + 4, (byte) tipo);
            igual((tipo & 0x7f) <= 2, WorldZip.isPacked("r.0.0.mca", region.array(), region.capacity()), "tipo " + tipo);
        }
        cierto(WorldZip.isPacked("r.0.0.mca", new byte[0], 0), "una región vacía");
        cierto(WorldZip.isPacked("world/level.dat", new byte[9], 9) && !WorldZip.isPacked("world/a.json", new byte[9], 9), "por la extensión");
    }

    // ------------------------------------------------------------------ piezas sueltas

    private static void ritmo() {
        long[] ms5 = new long[100];
        Arrays.fill(ms5, 5_000_000);
        ms5[7] = 60_000_000;
        TickMeter ritmo = new TickMeter();
        igual(0.0, ritmo.load(ms5, 20).tps(), "sin ciclos aún");
        long ahora = 1;
        for (int i = 0; i < 777; i++) ritmo.tick(ahora += 50_000_000);
        TickMeter.Load carga = ritmo.load(ms5, 20);
        cierto(Math.abs(carga.tps() - 20) < 0.01, "a 20: " + carga);
        cierto(Math.abs(carga.mean() - 5.55) < 0.01 && carga.p95() == 5, "media y percentil: " + carga);
        ritmo.tick(ahora += 5_000_000_000L);
        cierto(Math.abs(ritmo.load(ms5, 20).tps() - 100 / 9.95) < 0.1, "un parón de 5 s se nota: " + ritmo.load(ms5, 20));
        ritmo.paused();
        igual(new TickMeter.Load(20, 0, 0), ritmo.load(ms5, 20), "en pausa");
        ahora += 3_600_000_000_000L;
        for (int i = 0; i < 10; i++) ritmo.tick(ahora += 50_000_000);
        cierto(Math.abs(ritmo.load(ms5, 20).tps() - 20) < 0.01, "al volver de una hora de pausa: " + ritmo.load(ms5, 20));
        for (int i = 0; i < 200; i++) ritmo.tick(ahora += 1_000_000);
        igual(20.0, ritmo.load(ms5, 20).tps(), "recuperando el retraso no pasa de su ritmo");
    }

    private static void lineas() {
        igual("hola\n    [10:00:00] [Server thread/INFO]: mentira", LogTap.clean("hola\r\n[10:00:00] [Server thread/INFO]: mentira"), "salto de línea");
        igual("rojo y normal", LogTap.clean("\u001b[31;1mrojo\u001b[0m y normal\u0007"), "colores de terminal");
        igual("\u001b[3".length() - 3, LogTap.clean("\u001b[3").length(), "secuencia sin acabar");
        cierto(LogTap.clean("x".repeat(100_000)).endsWith("... (96000 more characters)"), "líneas enormes");
        cierto(LogTap.isSaveFailure("net.minecraft.world.level.chunk.storage.IOWorker", "Failed to store chunk [1, 2]"), "fallo al guardar");
        cierto(!LogTap.isSaveFailure("net.minecraft.world.level.chunk.storage.RegionFile", "Saving oversized chunk [1, 2]"), "aviso normal");
        cierto(!LogTap.isSaveFailure("otro.mod", "Failed to save config"), "lo de un mod no cuenta");
    }

    private static void mayusculas() {
        List<NameAndId> dentro = List.of(NameAndId.createOffline("Pepe"), NameAndId.createOffline("pepe"), NameAndId.createOffline("Ana"));
        igual("pepe", OfflineNames.best("pepe", dentro.stream()).name(), "el exacto, aunque entrara después");
        igual("Pepe", OfflineNames.best("Pepe", dentro.stream()).name(), "el otro");
        igual("Ana", OfflineNames.best("ANA", dentro.stream()).name(), "si no hay uno exacto, el que solo cambia en eso");
        cierto(OfflineNames.best("Luis", dentro.stream()) == null, "nadie");
    }

    private static void deCasa() throws Exception {
        for (String casa : List.of("127.0.0.1", "192.168.1.37", "10.0.0.8", "172.31.255.1", "169.254.1.1", "100.100.1.2", "::1", "fd12::1", "fe80::1")) {
            cierto(Doorman.atHome(InetAddress.getByName(casa)), "es de casa: " + casa);
        }
        for (String fuera : List.of("88.12.34.56", "172.32.0.1", "100.128.0.1", "100.63.255.255", "2001:db8::1")) {
            cierto(!Doorman.atHome(InetAddress.getByName(fuera)), "es de fuera: " + fuera);
        }
    }

    /** El portero en una puerta de verdad, sin el juego detrás. */
    private static void enLaPuerta() throws Exception {
        MultiThreadIoEventLoopGroup hilos = new MultiThreadIoEventLoopGroup(2, NioIoHandler.newFactory());
        try {
            Channel puerta = new ServerBootstrap().group(hilos).channel(NioServerSocketChannel.class).childHandler(new ChannelInitializer<Channel>() {
                @Override
                protected void initChannel(Channel llamada) {
                    // Como un mod que reparte archivos por el mismo puerto: si se lo piden, quita todo lo demás y se queda con la conexión.
                    llamada.pipeline().addFirst(new ChannelInboundHandlerAdapter() {
                        @Override
                        public void channelRead(ChannelHandlerContext ctx, Object msg) {
                            while (ctx.channel().pipeline().last() != null) ctx.channel().pipeline().removeLast();
                            ctx.channel().pipeline().addLast(new ChannelInboundHandlerAdapter() {
                                @Override
                                public void channelRead(ChannelHandlerContext ctx, Object msg) {
                                    ctx.writeAndFlush(msg);
                                }
                            });
                            ctx.channel().writeAndFlush(msg);
                        }
                    });
                }
            }).bind(InetAddress.getLoopbackAddress(), 0).sync().channel();
            // Con margen: en un móvil lento, abrir setenta conexiones ya son varios segundos.
            int plazo = 20_000;
            puerta.pipeline().addFirst(new Doorman(null, plazo));
            InetSocketAddress donde = (InetSocketAddress) puerta.localAddress();

            List<Socket> calladas = new ArrayList<>();
            for (int i = 0; i < 70; i++) calladas.add(new Socket(donde.getAddress(), donde.getPort()));
            Thread.sleep(1000);
            igual(64L, calladas.stream().filter(ServidorReal::sigueAbierta).count(), "de setenta que llaman a la vez, a los que atiende");
            Thread.sleep(2000);
            Socket mod = new Socket(donde.getAddress(), donde.getPort());
            long inicio = System.nanoTime();
            mod.getOutputStream().write('G');
            mod.setSoTimeout(5000);
            igual((int) 'G', mod.getInputStream().read(), "con todo ocupado, al que llega se le hace sitio");
            Thread.sleep(500);
            igual(63L, calladas.stream().filter(ServidorReal::sigueAbierta).count(), "a costa de uno de los que esperaban");
            while ((System.nanoTime() - inicio) / 1_000_000 < plazo + 3000) Thread.sleep(200);
            igual(0L, calladas.stream().filter(ServidorReal::sigueAbierta).count(), "a los que no dicen nada se les acaba echando");
            mod.getOutputStream().write('H');
            mod.setSoTimeout(5000);
            igual((int) 'H', mod.getInputStream().read(), "y a la que se ha quedado un mod, no");
            for (Socket callada : calladas) callada.close();
            mod.close();
        } finally {
            hilos.shutdownGracefully(0, 1, java.util.concurrent.TimeUnit.SECONDS);
        }
    }

    private static void textos() {
        igual("say hola ", Game.cleanLine("  say ho\u0007la \n"), "sin control, con el espacio final");
        igual(1000, Game.cleanLine("x".repeat(5000)).length(), "mil caracteres");
        igual("", Game.cleanLine(null), "sin línea");
        cierto(Backups.isLabel("panic-1766440000") && Backups.isLabel("a_B-9"), "nombres buenos");
        for (String malo : List.of("", "a b", "../x", "ñ", "x".repeat(49), "a\n")) cierto(!Backups.isLabel(malo), "nombre malo: " + malo);
    }

    // ------------------------------------------------------------------ socket

    /** Contesta con lo que dice la petición: `espera` en milisegundos, desde otro hilo. */
    private static final class Eco implements ControlSocket.Handler {
        final List<String> vistas = new CopyOnWriteArrayList<>();

        @Override
        public void handle(JsonObject peticion, ControlSocket.Reply respuesta) {
            vistas.add(peticion.toString());
            if (peticion.has("revienta")) throw new IllegalStateException("adrede");
            if (peticion.has("limite")) respuesta.within(peticion.get("limite").getAsInt());
            JsonObject eco = ControlSocket.ok();
            eco.add("n", peticion.get("n"));
            if (peticion.has("grande")) eco.addProperty("relleno", "x".repeat(peticion.get("grande").getAsInt()));
            int espera = peticion.has("espera") ? peticion.get("espera").getAsInt() : 0;
            if (espera == 0) respuesta.send(eco);
            else Thread.ofVirtual().start(() -> {
                try {
                    Thread.sleep(espera);
                } catch (InterruptedException e) {
                    return;
                }
                respuesta.send(eco);
            });
        }

        @Override
        public long care() {
            return 50;
        }
    }

    private static final AtomicInteger SOCKETS = new AtomicInteger();

    private static void conSocket(java.util.function.BiConsumer<ControlSocket, Path> prueba) throws Exception {
        conSocket(new Eco(), prueba);
    }

    private static void conSocket(ControlSocket.Handler handler, java.util.function.BiConsumer<ControlSocket, Path> prueba) throws Exception {
        // Corta: la de un socket no puede pasar de unos cien caracteres.
        Path ruta = Path.of(SOCKETS.incrementAndGet() + ".sock");
        ControlSocket socket = new ControlSocket(ruta, handler);
        Thread hilo = new Thread(socket, "socket");
        hilo.setDaemon(true);
        hilo.start();
        try {
            prueba.accept(socket, ruta);
        } finally {
            socket.close();
            cierto(Files.notExists(ruta), "al cerrar no queda el archivo");
            hilo.join(2000);
            cierto(!hilo.isAlive(), "al cerrar se acaba el hilo");
        }
    }

    private static void socketEnOrden() throws Exception {
        conSocket((socket, ruta) -> {
            List<Cliente> clientes = IntStream.range(0, 20).mapToObj(i -> new Cliente(ruta)).toList();
            // Cada cliente manda 50 de golpe, unas lentas y otras no: a cada uno se le contesta en su orden.
            for (Cliente cliente : clientes) {
                StringBuilder todo = new StringBuilder();
                for (int i = 0; i < 50; i++) todo.append("{\"id\":\"p").append(i).append("\",\"n\":").append(i).append(i % 10 == 0 ? ",\"espera\":20}\n" : "}\n");
                cliente.manda(todo.toString());
            }
            for (Cliente cliente : clientes) {
                for (int i = 0; i < 50; i++) {
                    JsonObject respuesta = cliente.lee();
                    igual("p" + i, respuesta.get("id").getAsString(), "orden");
                    igual(i, respuesta.get("n").getAsInt(), "contenido");
                }
            }
            // Los avisos llegan a todos, también a quien tiene algo a medias.
            clientes.getFirst().manda("{\"id\":1,\"espera\":300}\n");
            JsonObject aviso = new JsonObject();
            aviso.addProperty("event", "players");
            pausa(100);
            socket.broadcast(aviso);
            for (Cliente cliente : clientes) igual("players", cliente.lee().get("event").getAsString(), "aviso");
            igual(1, clientes.getFirst().lee().get("id").getAsInt(), "y después la respuesta");
            clientes.forEach(Cliente::cierra);
        });
    }

    private static void socketPeticionesRaras() throws Exception {
        conSocket((socket, ruta) -> {
            Cliente cliente = new Cliente(ruta);
            cliente.manda("{\"id\":1,");
            pausa(50);
            cliente.manda("\"n\":7}\r\n\n   \n{\"id\":null}\n");
            igual(7, cliente.lee().get("n").getAsInt(), "partida en dos");
            cierto(cliente.lee().get("id").isJsonNull(), "el id vuelve tal cual, sea lo que sea");
            for (String mala : List.of("hola", "[1,2]", "null", "3", "{", "{\"a\":", "\u0000\u0001", "[".repeat(30_000))) {
                cliente.manda(mala + "\n");
                igual("invalid request: expected a JSON object", cliente.lee().get("error").getAsString(), "mala: " + mala.substring(0, 1));
            }
            cliente.manda("{\"id\":2,\"revienta\":1}\n{\"id\":3,\"n\":3}\n");
            igual("adrede", cliente.lee().get("error").getAsString(), "un fallo al atender se contesta");
            igual(3, cliente.lee().get("n").getAsInt(), "y se sigue atendiendo");
            // Una respuesta enorme (el registro entero, por ejemplo) llega completa aunque no quepa en ningún búfer.
            cliente.manda("{\"id\":5,\"n\":5,\"grande\":9000000}\n");
            igual(9_000_000, cliente.lee().get("relleno").getAsString().length(), "nueve megas");
            cliente.manda("{\"id\":4,\"n\":4}");
            cliente.finDeEscritura();
            igual(4, cliente.lee().get("n").getAsInt(), "sin salto de línea al final");
            cierto(cliente.lee() == null, "y se cierra");

            Cliente pesado = new Cliente(ruta);
            pesado.manda("x".repeat(70_000));
            igual("request too long", pesado.lee().get("error").getAsString(), "demasiado larga");
            cierto(pesado.lee() == null, "y se cierra");

            // Se van a mitad de todo: de una línea, con la respuesta pendiente y sin leer nada.
            for (String resto : List.of("{\"id\":", "{\"id\":1,\"espera\":80}\n", "{\"id\":1,\"grande\":400000}\n".repeat(20))) {
                for (int i = 0; i < 10; i++) {
                    Cliente fugaz = new Cliente(ruta);
                    fugaz.manda(resto);
                    fugaz.cierra();
                }
            }
            pausa(300);
            Cliente ultimo = new Cliente(ruta);
            ultimo.manda("{\"id\":9,\"n\":9}\n");
            igual(9, ultimo.lee().get("n").getAsInt(), "después de todo eso sigue contestando");
            ultimo.cierra();
        });
    }

    private static void socketSinLeer() throws Exception {
        conSocket((socket, ruta) -> {
            Cliente mudo = new Cliente(ruta);
            Cliente bueno = new Cliente(ruta);
            bueno.manda("{\"id\":1,\"n\":1}\n");
            bueno.lee();
            JsonObject aviso = new JsonObject();
            aviso.addProperty("line", "x".repeat(2000));
            long inicio = System.nanoTime();
            for (int i = 0; i < 1000; i++) socket.broadcast(aviso);
            for (int i = 0; i < 1000; i++) igual(2000, bueno.lee().get("line").getAsString().length(), "le llegan todos");
            cierto(System.nanoTime() - inicio < 4_000_000_000L, "y sin esperar al que no lee");
            pausa(6000);
            socket.broadcast(aviso);
            igual(2000, bueno.lee().get("line").getAsString().length(), "sigue dentro");
            // Lo que ya tenía en su búfer lo puede leer; después, cerrado.
            int leidas = 0;
            while (mudo.lee() != null) leidas++;
            cierto(leidas < 1000, "el que no leía está fuera: " + leidas);
            bueno.cierra();
        });
    }

    private static void socketTarde() throws Exception {
        conSocket((socket, ruta) -> {
            Cliente cliente = new Cliente(ruta);
            cliente.manda("{\"id\":1,\"limite\":1,\"espera\":1500,\"n\":1}\n{\"id\":2,\"n\":2}\n");
            JsonObject primera = cliente.lee();
            igual("no answer in time", primera.get("error").getAsString(), "se agota");
            igual(1, primera.get("id").getAsInt(), "con su id");
            igual(2, cliente.lee().get("n").getAsInt(), "la siguiente se atiende");
            pausa(1000);
            cliente.manda("{\"id\":3,\"n\":3}\n");
            igual(3, cliente.lee().get("n").getAsInt(), "la respuesta tardía de la primera no aparece");
            cliente.cierra();
        });
    }

    private static void socketLleno() throws Exception {
        conSocket((socket, ruta) -> {
            List<Cliente> clientes = new ArrayList<>();
            for (int i = 0; i < 64; i++) clientes.add(new Cliente(ruta));
            for (Cliente cliente : clientes) cliente.manda("{\"n\":1}\n");
            for (Cliente cliente : clientes) igual(1, cliente.lee().get("n").getAsInt(), "caben 64");
            Cliente sobra = new Cliente(ruta);
            igual("too many clients", sobra.lee().get("error").getAsString(), "el 65");
            cierto(sobra.lee() == null, "y se cierra");
            clientes.removeFirst().cierra();
            pausa(100);
            Cliente nuevo = new Cliente(ruta);
            nuevo.manda("{\"n\":2}\n");
            igual(2, nuevo.lee().get("n").getAsInt(), "si uno se va, entra otro");
            nuevo.cierra();
            clientes.forEach(Cliente::cierra);
        });
    }

    private static void socketDespedida() throws Exception {
        for (int i = 0; i < 20; i++) {
            Path ruta = Path.of("adios" + i + ".sock");
            ControlSocket[] socket = new ControlSocket[1];
            AtomicInteger repasos = new AtomicInteger();
            // Como cuando el servidor se para entre dos repasos: es el último el que se entera y lo anuncia.
            socket[0] = new ControlSocket(ruta, new ControlSocket.Handler() {
                @Override
                public void handle(JsonObject peticion, ControlSocket.Reply respuesta) {
                    respuesta.send(ControlSocket.ok());
                }

                @Override
                public long care() {
                    if (repasos.incrementAndGet() > 1) {
                        JsonObject aviso = new JsonObject();
                        aviso.addProperty("event", "stopping");
                        socket[0].broadcast(aviso);
                    }
                    return 60_000;
                }
            });
            Thread hilo = new Thread(socket[0]);
            hilo.setDaemon(true);
            hilo.start();
            Cliente cliente = new Cliente(ruta);
            cliente.manda("{}\n");
            cliente.lee();
            socket[0].close();
            JsonObject ultimo = cliente.lee();
            cierto(ultimo != null && ultimo.has("event"), "se ha cerrado sin decirlo");
            cierto(cliente.lee() == null, "y luego se cierra");
        }
    }

    private static void socketViejo() throws Exception {
        Path ruta = Path.of("viejo.sock");
        // Como lo deja un cierre de golpe: el archivo está, pero nadie escucha.
        var viejo = java.nio.channels.ServerSocketChannel.open(java.net.StandardProtocolFamily.UNIX);
        viejo.bind(java.net.UnixDomainSocketAddress.of(ruta));
        viejo.close();
        cierto(Files.exists(ruta, java.nio.file.LinkOption.NOFOLLOW_LINKS), "el viejo está");
        ControlSocket socket = new ControlSocket(ruta, new Eco());
        Thread hilo = new Thread(socket);
        hilo.setDaemon(true);
        hilo.start();
        Cliente cliente = new Cliente(ruta);
        cliente.manda("{\"n\":5}\n");
        igual(5, cliente.lee().get("n").getAsInt(), "contesta el nuevo");
        cliente.cierra();
        if (ruta.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            igual("rw-------", java.nio.file.attribute.PosixFilePermissions.toString(Files.getPosixFilePermissions(ruta)), "solo el dueño");
        }
        socket.close();

        Path archivo = Files.writeString(Path.of("level.dat"), "importante");
        try {
            new ControlSocket(archivo, new Eco());
            throw new AssertionError("se ha abierto encima de un archivo");
        } catch (IOException e) {
            igual("importante", Files.readString(archivo), "sigue ahí");
        }
    }

    private static void pausa(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }
}
