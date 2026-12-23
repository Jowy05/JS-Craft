package dev.jowy05.jscraft.bridge;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayInputStream;
import java.io.Closeable;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.CRC32;
import java.util.zip.Deflater;
import java.util.zip.GZIPInputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipOutputStream;

/**
 * Mete la carpeta de un mundo en un ZIP con el servidor en marcha. Quien la usa ya ha guardado y parado el autoguardado.
 *
 * Aun con el autoguardado parado, Minecraft sigue escribiendo criaturas (`entities/`) y puntos de interés (`poi/`) de los
 * trozos que se descargan. Por eso lo que cambia va primero y se comprueba que cada archivo no se ha movido al leerlo.
 */
final class WorldZip implements Closeable {
    /** El terreno ha cambiado mientras se copiaba: la copia mezclaría dos momentos del mundo. */
    static final class WorldChanged extends IOException {
        WorldChanged(String file) {
            super("algo ha escrito a la vez en " + file);
        }
    }

    /** Se ha pedido parar. */
    static final class Cancelled extends IOException {
    }

    /** [header]: la suma de la cabecera, en las regiones de terreno. Si cambia, alguien ha guardado un trozo. */
    private record Item(Path path, String name, long size, FileTime modified, int turn, long header) {
    }

    private static final String LEVEL = "world/level.dat";
    private static final int BUFFER = 128 * 1024;
    /** La cabecera de una región: dónde está cada trozo y cuándo se guardó. */
    private static final int REGION_HEADER = 8192;
    private static final int SECTOR = 4096;
    private static final int SMALL = 1024 * 1024;
    /** Hasta aquí, un archivo grande se copia aparte antes de meterlo; más sería escribir demasiado en un móvil. */
    private static final long ASIDE_MAX = 128L * SMALL;
    private static final int ASIDE_TRIES = 4;
    /** Lo que acompaña a una base de datos SQLite, que es lo que usan muchos mods: de otro momento que ella, la estropea. */
    private static final List<String> COMPANIONS = List.of("-wal", "-journal");
    /** Cuántas veces se intenta pillar quieto un archivo, y cuánto se espera entre una y otra. */
    private static final int TRIES = 40;
    private static final long PAUSE_MS = 25;
    /** Un archivo que lleva este rato sin tocarse no está a medio escribir. */
    private static final long RESTING_MS = 10_000;

    private final Path world;
    private final Path target;
    private final Path aside;
    private final boolean strict;
    private final BooleanSupplier cancelled;
    private final List<Item> items = new ArrayList<>();
    private final byte[] buffer = new byte[BUFFER];
    private FileChannel file;
    private Zip zip;
    private long bytes;

    /**
     * [strict]: si el terreno cambia a media copia, falla con [WorldChanged]. Sin él se conforma con que cada archivo esté
     * entero, aunque entre unos y otros haya segundos de diferencia.
     */
    WorldZip(Path world, Path target, boolean strict, BooleanSupplier cancelled) throws IOException {
        this.world = world.toRealPath();
        this.target = target;
        this.aside = target.resolveSibling(target.getFileName() + ".region");
        this.strict = strict;
        this.cancelled = cancelled;
        list();
        if (items.isEmpty() || !items.getFirst().name.equals(LEVEL)) throw new NoSuchFileException(world.resolve("level.dat").toString());
    }

    /** Lo que ocupa el mundo sin comprimir: el ZIP nunca es mayor. */
    long worldBytes() {
        return bytes;
    }

    /** Lee todo el mundo. Al volver ya se puede reanudar el autoguardado; falta [finish]. */
    void copy() throws IOException {
        file = FileChannel.open(target, StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING);
        zip = new Zip(new BufferedOutputStream(Channels.newOutputStream(file), BUFFER));
        Map<String, Item> byName = items.stream().filter(item -> item.turn == 0).collect(Collectors.toMap(Item::name, item -> item));
        Set<String> added = new HashSet<>();
        try {
            for (Item item : items) {
                if (item.turn == 2 && strict) addStill(item);
                else if (item.name.endsWith(".mca")) addAside(item);
                // «ledger.sqlite» va siempre por delante de «ledger.sqlite-wal», que se añade con él.
                else if (!added.contains(item.name)) {
                    List<Item> group = Stream.concat(Stream.of(item), COMPANIONS.stream().map(end -> byName.get(item.name + end)).filter(Objects::nonNull)).toList();
                    for (Item one : group) added.add(one.name);
                    if (group.size() == 1 && item.size <= SMALL) addSmall(item);
                    else addTogether(group);
                }
            }
            // Un mod que escriba en otro hilo puede llegar tarde a una región ya copiada.
            if (strict) for (Item item : items) if (item.turn == 2) checkStill(item);
        } finally {
            Files.deleteIfExists(aside);
            for (int i = 0; i <= COMPANIONS.size(); i++) Files.deleteIfExists(aside(i));
        }
    }

    /** Cierra el ZIP y espera a que esté de verdad en el disco. */
    void finish() throws IOException {
        zip.finish();
        zip.flush();
        file.force(true);
        close();
    }

    @Override
    public void close() throws IOException {
        if (zip != null) zip.release();
        if (file != null) file.close();
    }

    private void list() throws IOException {
        Files.walkFileTree(world, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path path, BasicFileAttributes attrs) throws IOException {
                String name = path.getFileName().toString();
                if (attrs.isRegularFile() && !name.equals("session.lock") && !name.endsWith(".tmp")) {
                    String inner = "world/" + world.relativize(path).toString().replace('\\', '/');
                    int turn = turn(inner);
                    try {
                        items.add(new Item(path, inner, attrs.size(), attrs.lastModifiedTime(), turn, turn == 2 ? sum(regionHeader(path)) : 0));
                        bytes += attrs.size();
                    } catch (NoSuchFileException e) {
                        // Ya no está.
                    }
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path path, IOException e) throws IOException {
                // Los temporales de Minecraft desaparecen entre verlos y abrirlos.
                if (e instanceof NoSuchFileException) return FileVisitResult.CONTINUE;
                throw e;
            }
        });
        items.sort(Comparator.comparingInt(Item::turn).thenComparing(i -> !i.name.equals(LEVEL)).thenComparing(Item::name));
    }

    /** Primero lo que cambia aunque el autoguardado esté parado; el terreno, que está quieto, al final. */
    private static int turn(String name) {
        if (!name.endsWith(".mca")) return 0;
        return name.contains("/region/") ? 2 : 1;
    }

    /** Un archivo pequeño: Minecraft lo cambia entero por otro, así que se lee de una vez y se mira que no haya cambiado. */
    private void addSmall(Item item) throws IOException {
        for (int left = TRIES; ; left--) {
            check();
            try {
                FileTime before = Files.getLastModifiedTime(item.path);
                byte[] data = Files.readAllBytes(item.path);
                boolean still = data.length == Files.size(item.path) && before.equals(Files.getLastModifiedTime(item.path));
                boolean resting = System.currentTimeMillis() - before.toMillis() > RESTING_MS;
                if (still && (resting || isWhole(item.name, data)) || left <= 1) {
                    zip.next(item.name, before, isPacked(item.name, data, data.length));
                    zip.write(data);
                    zip.closeEntry();
                    return;
                }
            } catch (NoSuchFileException e) {
                return;
            }
            pause();
        }
    }

    /** Minecraft vacía y reescribe algunos `.dat` en su sitio: pillarlos a medias daría una copia sin reglas o sin marcador. */
    private static boolean isWhole(String name, byte[] data) {
        if (!name.endsWith(".dat")) return true;
        if (data.length == 0) return false;
        if (data.length < 2 || (data[0] & 0xff) != 0x1f || (data[1] & 0xff) != 0x8b) return true;
        try (InputStream in = new GZIPInputStream(new ByteArrayInputStream(data))) {
            in.skip(Long.MAX_VALUE);
            return in.read() < 0;
        } catch (IOException e) {
            return false;
        }
    }

    /** Una región que puede estar escribiéndose: se copia aparte hasta que salga entera. */
    private void addAside(Item item) throws IOException {
        for (int left = TRIES; ; left--) {
            check();
            try {
                byte[] before = regionHeader(item.path);
                try (InputStream in = Files.newInputStream(item.path); OutputStream out = Files.newOutputStream(aside)) {
                    for (int n; (n = in.read(buffer)) > 0; ) {
                        check();
                        out.write(buffer, 0, n);
                    }
                }
                if (Arrays.equals(before, regionHeader(item.path))) {
                    add(item, aside);
                    return;
                }
            } catch (NoSuchFileException e) {
                return;
            }
            if (left <= 1) throw new WorldChanged(item.name);
            pause();
        }
    }

    /**
     * Un archivo grande y lo que lo acompañe, como la base de datos de un mod: a ellos nadie les ha dicho que paren. Se copian aparte hasta que el
     * primero no cambie en todo ese rato. Lo que se vaya añadiendo mientras al diario no estropea nada: SQLite solo lo vacía después de pasarlo a
     * la base. Si no hay manera van como estén, que es mejor que quedarse sin copia, y se dice.
     */
    private void addTogether(List<Item> group) throws IOException {
        long size = group.stream().mapToLong(Item::size).sum();
        boolean roomy = size <= ASIDE_MAX && target.toAbsolutePath().getParent().toFile().getUsableSpace() > 2 * size;
        long read = 0;
        for (int left = roomy ? ASIDE_TRIES : 1; ; left--) {
            String before = stamp(group.getFirst());
            boolean whole = true;
            for (int i = 0; i < group.size(); i++) {
                if (roomy) {
                    whole &= copyAside(group.get(i), aside(i));
                    if (Files.exists(aside(i))) read += Files.size(aside(i));
                } else {
                    add(group.get(i), group.get(i).path);
                }
            }
            whole &= before.equals(stamp(group.getFirst()));
            // Con uno que no para de crecer, como un registro, no merece la pena insistir.
            if (!whole && left > 1 && read <= 2 * size) {
                for (int i = 0; i < 10; i++) pause();
                continue;
            }
            if (!whole) Bridge.LOG.warn("Copia: {} no ha dejado de cambiar, y puede no servir", group.getFirst().name);
            for (int i = 0; roomy && i < group.size(); i++) {
                if (Files.exists(aside(i))) add(group.get(i), aside(i));
                Files.deleteIfExists(aside(i));
            }
            return;
        }
    }

    private Path aside(int i) {
        return aside.resolveSibling(aside.getFileName() + "" + i);
    }

    /** Cuánto ocupa y cuándo se tocó. Vacío si ya no está. */
    private static String stamp(Item item) {
        try {
            return Files.size(item.path) + " " + Files.getLastModifiedTime(item.path);
        } catch (IOException e) {
            return "";
        }
    }

    /** Devuelve si ha salido entero. Si ya no está, no deja nada, y no por eso está mal la copia. */
    private boolean copyAside(Item item, Path to) throws IOException {
        Files.deleteIfExists(to);
        try (InputStream in = Files.newInputStream(item.path); OutputStream out = Files.newOutputStream(to)) {
            // Solo lo que hay ahora: uno que no para de crecer no puede alargar la copia.
            long left = Files.size(item.path);
            for (int n; left > 0 && (n = in.read(buffer, 0, (int) Math.min(BUFFER, left))) > 0; left -= n) {
                check();
                out.write(buffer, 0, n);
            }
        } catch (NoSuchFileException e) {
            return true;
        }
        if (!item.name.endsWith(".dat")) return true;
        try (InputStream in = new BufferedInputStream(Files.newInputStream(to), BUFFER)) {
            in.mark(2);
            if (in.read() != 0x1f || in.read() != 0x8b) return true;
            in.reset();
            try (InputStream unzipped = new GZIPInputStream(in, BUFFER)) {
                while (unzipped.read(buffer) >= 0) check();
            }
            return true;
        } catch (EOFException | ZipException e) {
            return false;
        }
    }

    /** Una región de terreno: con el autoguardado parado nadie la toca. Si ha cambiado, toda la copia deja de valer. */
    private void addStill(Item item) throws IOException {
        add(item, item.path);
        checkStill(item);
    }

    private static void checkStill(Item item) throws IOException {
        boolean still;
        try {
            still = sum(regionHeader(item.path)) == item.header;
        } catch (NoSuchFileException e) {
            still = false;
        }
        if (!still) throw new WorldChanged(item.name);
    }

    private void add(Item item, Path source) throws IOException {
        InputStream in;
        long left;
        try {
            in = Files.newInputStream(source);
            // Solo lo que hay ahora: un registro que no para de crecer no puede alargar la copia.
            left = Files.size(source);
        } catch (NoSuchFileException e) {
            return;
        }
        try (in) {
            int n = in.readNBytes(buffer, 0, (int) Math.min(BUFFER, left));
            zip.next(item.name, item.modified, isPacked(item.name, buffer, n));
            while (n > 0) {
                check();
                zip.write(buffer, 0, n);
                left -= n;
                n = in.readNBytes(buffer, 0, (int) Math.min(BUFFER, left));
            }
            zip.closeEntry();
        }
    }

    private void check() throws IOException {
        if (cancelled.getAsBoolean()) throw new Cancelled();
    }

    private void pause() throws IOException {
        check();
        try {
            Thread.sleep(PAUSE_MS);
        } catch (InterruptedException e) {
            throw new Cancelled();
        }
    }

    private static byte[] regionHeader(Path path) throws IOException {
        try (InputStream in = Files.newInputStream(path)) {
            return in.readNBytes(REGION_HEADER);
        }
    }

    private static long sum(byte[] data) {
        CRC32 crc = new CRC32();
        crc.update(data);
        return crc.getValue();
    }

    /** Si ya viene comprimido y no merece la pena intentarlo otra vez. */
    static boolean isPacked(String name, byte[] head, int length) {
        if (name.endsWith(".mca")) return isPackedRegion(head, length);
        String ext = name.substring(name.lastIndexOf('.') + 1);
        return switch (ext) {
            case "dat", "dat_old", "mcc", "gz", "zip", "jar", "png" -> true;
            default -> false;
        };
    }

    /** Lo dice el primer trozo: 1 y 2 son gzip y zlib. Con `region-file-compression` en `none` o `lz4` sí compensa comprimir. */
    private static boolean isPackedRegion(byte[] head, int length) {
        ByteBuffer data = ByteBuffer.wrap(head, 0, length);
        for (int i = 0; i + 4 <= Math.min(length, SECTOR); i += 4) {
            long at = (data.getInt(i) >>> 8) * (long) SECTOR;
            if (at >= REGION_HEADER && at + 5 <= length) {
                int kind = head[(int) at + 4] & 0x7f;
                return kind == 1 || kind == 2;
            }
        }
        return true;
    }

    /** `ZipOutputStream` con dos maneras de comprimir, a elegir en cada archivo. */
    private static final class Zip extends ZipOutputStream {
        private final Deflater normal = def;
        private final Deflater squeezer = new ZeroSqueezer();

        Zip(OutputStream out) {
            super(out);
            setLevel(Deflater.BEST_SPEED);
            buf = new byte[BUFFER / 2];
        }

        void next(String name, FileTime modified, boolean packed) throws IOException {
            def = packed ? squeezer : normal;
            ZipEntry entry = new ZipEntry(name);
            entry.setTime(modified.toMillis());
            putNextEntry(entry);
        }

        /** Suelta la memoria nativa sin escribir nada: también vale con el ZIP a medias. */
        void release() {
            normal.end();
        }
    }
}
