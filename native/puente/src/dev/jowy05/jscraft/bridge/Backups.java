package dev.jowy05.jscraft.bridge;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.storage.LevelResource;

/** Guardar el mundo y copiarlo entero a un ZIP sin echar a nadie, a mano o cada cierto tiempo. */
final class Backups {
    /** Recibe el archivo, o por qué no lo hay. Puede llegar desde cualquier hilo. */
    interface Done {
        void accept(Path file, String problem);
    }

    /** [export]: adónde va, si no es a la carpeta de copias. [played]: si había algo nuevo que copiar, por si falla. */
    private record Job(String label, Path export, int keep, boolean played, Done done) {
    }

    /** Un fallo que ya va explicado para quien lo lea. */
    private static final class Problem extends IOException {
        Problem(String message) {
            super(message);
        }
    }

    /** Con el procesador saturado, la foto del mundo no acaba de escribirse. */
    private static final class TooSlow extends IOException {
        TooSlow() {
            super("el servidor va tan cargado que no acaba de guardarse");
        }
    }

    static final String SAVE_FAILED = "World save failed";
    static final String BUSY = "the previous backup is still running";
    static final String STOPPING = "the server is stopping";
    /** Cuántas veces se empieza. A partir de la segunda, sin exigir que el terreno esté quieto. */
    private static final int ROUNDS = 3;
    /** Con el autoguardado parado no se descarga nada y la memoria crece: no se puede esperar sin fin. */
    private static final long MAX_WAIT = TimeUnit.MINUTES.toNanos(1);
    /** Cuánto se adelanta antes de la foto, y con cuántos ciclos seguidos sin nada que hacer se da por acabado. */
    private static final long CATCH_UP = TimeUnit.SECONDS.toNanos(10);
    private static final long IDLE_NANOS = TimeUnit.MILLISECONDS.toNanos(2);
    private static final int IDLE_TICKS = 5;
    /** Lo que tiene que quedar libre después, para que el servidor pueda seguir guardando. */
    private static final long RESERVE = 64L << 20;
    private static final long MINUTE = TimeUnit.MINUTES.toNanos(1);
    // En hora universal, como el motor: con la local, el cambio de hora desordenaría las copias.
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("uuuu-MM-dd_HH-mm-ss").withZone(ZoneOffset.UTC);
    private static final Pattern UNNAMED = Pattern.compile("world-\\d{4}-\\d{2}-\\d{2}_\\d{2}-\\d{2}-\\d{2}\\.zip");
    private static final Pattern LABEL = Pattern.compile("[A-Za-z0-9_-]{1,48}");

    private final MinecraftServer server;
    private final ServerThread game;
    private final WorldSaver saver;
    private final Path folder = Path.of("backups").toAbsolutePath();
    private final AtomicBoolean busy = new AtomicBoolean();

    /** Las dimensiones que han dejado de guardar por la copia en curso; `null` si no la hay. Solo en el hilo del servidor. */
    private List<ServerLevel> paused;
    private final List<Runnable> afterCopy = new ArrayList<>();
    private volatile Thread worker;

    private final long every = TimeUnit.MINUTES.toNanos(Math.max(0, Integer.getInteger("jsc.backup.minutes", 0)));
    private final int keep = Math.max(0, Integer.getInteger("jsc.backup.keep", 5));
    /** Si ha habido alguien dentro desde la última copia. */
    private volatile boolean played;
    private volatile long nextAuto;
    private boolean scheduled;

    Backups(MinecraftServer server, ServerThread game, LogTap log) {
        this.server = server;
        this.game = game;
        this.saver = new WorldSaver(server, log);
        deleteLeftovers();
    }

    static boolean isLabel(String label) {
        return LABEL.matcher(label).matches();
    }

    void backup(String label, int keep, Done done) {
        begin(new Job(label, null, keep, played, done));
    }

    void export(Path target, Done done) {
        if (target.startsWith(server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize())) {
            done.accept(null, "No se puede exportar el mundo dentro de sí mismo");
            return;
        }
        begin(new Job(null, target, 0, played, done));
    }

    private void begin(Job job) {
        if (!busy.compareAndSet(false, true)) {
            job.done.accept(null, BUSY);
            return;
        }
        try {
            Thread thread = new Thread(() -> work(job), "Backup");
            thread.setDaemon(true);
            thread.start();
            worker = thread;
        } catch (Throwable t) {
            end(job, null, explain(t, folder));
        }
    }

    // ------------------------------------------------------------------ hilo del servidor

    /** [done] recibe `null` cuando todo está ya en el disco, o por qué no se ha podido. Puede llegar desde otro hilo. */
    void save(Consumer<String> done) {
        // Parándose ya se guarda todo, y meterse por medio solo estorba.
        if (!Game.isUp(server)) done.accept(STOPPING);
        // Guardar a media copia mezclaría en ella dos momentos del mundo: espera a que acabe de leer.
        else if (paused != null) afterCopy.add(() -> save(done));
        else saver.save(true).whenComplete((nothing, failure) -> {
            if (failure != null) Bridge.LOG.error("No se ha podido guardar el mundo", failure);
            done.accept(failure == null ? null : saveFailed());
        });
    }

    /** Como `save-off`, pero recordando qué dimensiones guardaban: si alguien lo había quitado a mano, se queda quitado. */
    private List<ServerLevel> pauseSaving() {
        List<ServerLevel> levels = new ArrayList<>();
        for (ServerLevel level : server.getAllLevels()) {
            if (level.noSave) continue;
            level.noSave = true;
            levels.add(level);
        }
        paused = levels;
        return levels;
    }

    /** Se puede llamar de más: solo cuenta si [levels] son los de la copia en curso, y no los de una que empezó después. */
    private void resumeSaving(List<ServerLevel> levels) {
        if (levels == null || levels != paused) return;
        paused = null;
        for (ServerLevel level : levels) level.noSave = false;
        List<Runnable> waiting = List.copyOf(afterCopy);
        afterCopy.clear();
        waiting.forEach(Runnable::run);
    }

    // ------------------------------------------------------------------ hilo de la copia

    private void work(Job job) {
        long started = System.nanoTime();
        Path target = null;
        Path temp = null;
        try {
            target = job.export != null ? job.export : freeName(job.label);
            temp = target.resolveSibling(target.getFileName() + ".tmp");
            Files.createDirectories(target.getParent());
            if (job.export == null) {
                deleteLeftovers();
                Bridge.LOG.info("Backing up level 'world'");
            }
            catchUp();
            for (int round = 1; ; round++) {
                try {
                    copy(job, round == 1, temp);
                    break;
                } catch (WorldZip.WorldChanged e) {
                    if (round == ROUNDS) throw e;
                    Bridge.LOG.info("La copia vuelve a empezar: {}", e.getMessage());
                    // Se va a escribir entera otra vez, y mientras cuenta como sitio ocupado.
                    deleteQuietly(temp);
                }
            }
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE);
        } catch (Throwable t) {
            deleteQuietly(temp);
            if (!(t instanceof IOException)) Bridge.LOG.error("Fallo inesperado al copiar el mundo", t);
            end(job, null, explain(t, target == null ? folder : target.getParent()));
            return;
        }
        // Esta frase es la del motor: la app la busca en el registro.
        if (job.export == null) Bridge.LOG.info("Backup saved to {} ({}s)", target.toString().replace('\\', '/'), seconds(started));
        else Bridge.LOG.info("Mundo exportado a {} ({}s)", target, seconds(started));
        if (job.export == null) prune(job.keep, target);
        end(job, target, null);
    }

    /**
     * Con el servidor apurado se acumulan miles de trozos sin guardar, y hacer la foto de todos a la vez se notaría. Antes se
     * van guardando unos pocos en cada ciclo, hasta que no quedan o se acaba el plazo, y se espera a que estén escritos: así el
     * autoguardado estará parado menos rato.
     */
    private void catchUp() throws IOException {
        long until = System.nanoTime() + CATCH_UP;
        for (int idle = 0; idle < IDLE_TICKS && System.nanoTime() < until; ) {
            idle = onServer(saver::saveSome) < IDLE_NANOS ? idle + 1 : 0;
            pause(50);
        }
        try {
            get(onServer(saver::written), CATCH_UP);
        } catch (TooSlow e) {
            // Se acabará de esperar después de la foto.
        }
    }

    /**
     * [still]: exigir que nadie escriba en el terreno mientras se lee. Hay mods, como C2ME, que lo hacen aunque el autoguardado
     * esté parado, y con ellos hay que conformarse con que cada región esté entera.
     */
    private void copy(Job job, boolean still, Path temp) throws IOException {
        long started = System.nanoTime();
        List<List<ServerLevel>> pause = new ArrayList<>(1);
        try {
            CompletableFuture<Void> saved = onServer(() -> {
                long before = System.nanoTime();
                pause.add(pauseSaving());
                CompletableFuture<Void> writes = saver.save(false);
                Bridge.LOG.debug("Copia: el juego ha esperado {} ms", (System.nanoTime() - before) / 1_000_000);
                return writes;
            });
            if (job.export == null) played = false;
            try {
                get(saved, MAX_WAIT);
            } catch (TooSlow e) {
                // Un «save-all flush» acabaría, pero parando el juego más de lo que aguantan los jugadores. Mejor que falte lo último.
                Bridge.LOG.warn("Copia: {}; lleva lo que ya está en el disco", e.getMessage());
                still = false;
            }
            long written = System.nanoTime();
            Path world = server.getWorldPath(LevelResource.ROOT);
            try (WorldZip zip = new WorldZip(world, temp, still, () -> !Game.isUp(server))) {
                checkSpace(temp.getParent(), zip.worldBytes());
                zip.copy();
                game.post(() -> pause.forEach(this::resumeSaving));
                Bridge.LOG.debug("Copia: escrito todo en {} ms y leído en {} s", (written - started) / 1_000_000, seconds(written));
                zip.finish();
            }
        } finally {
            // Otra vez por si no ha llegado: pase lo que pase, el servidor tiene que volver a guardar.
            game.post(() -> pause.forEach(this::resumeSaving));
        }
    }

    /** Hace [task] en el hilo del servidor y espera. Parándose no se hace: dejaría sin guardar justo el último guardado. */
    private <T> T onServer(Callable<T> task) throws IOException {
        CompletableFuture<T> result = new CompletableFuture<>();
        game.post(() -> {
            try {
                if (!Game.isUp(server)) throw new WorldZip.Cancelled();
                result.complete(task.call());
            } catch (Throwable t) {
                result.completeExceptionally(t);
            }
        });
        return get(result, Long.MAX_VALUE);
    }

    private <T> T get(CompletableFuture<T> result, long maxNanos) throws IOException {
        for (long started = System.nanoTime(); ; ) {
            try {
                return result.get(200, TimeUnit.MILLISECONDS);
            } catch (TimeoutException e) {
                // Si el servidor se para a la vez, puede que esto ya no acabe nunca.
                if (!Game.isUp(server)) throw new WorldZip.Cancelled();
                if (System.nanoTime() - started > maxNanos) throw new TooSlow();
            } catch (InterruptedException e) {
                throw new WorldZip.Cancelled();
            } catch (ExecutionException e) {
                if (e.getCause() instanceof IOException cause) throw cause;
                Bridge.LOG.error("No se ha podido guardar el mundo", e.getCause());
                throw new Problem(saveFailed());
            }
        }
    }

    private static void pause(long millis) throws IOException {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            throw new WorldZip.Cancelled();
        }
    }

    private void end(Job job, Path file, String problem) {
        if (problem != null) {
            if (job.played) played = true;
            Bridge.LOG.error("Backup of level 'world' failed: {}", problem);
        }
        busy.set(false);
        job.done.accept(file, problem);
    }

    private static void checkSpace(Path folder, long world) throws Problem {
        long needed = world + RESERVE;
        long free = folder.toFile().getUsableSpace();
        if (free > 0 && free < needed) {
            throw new Problem("No hay sitio para la copia: hacen falta " + megabytes(needed) + " y quedan " + megabytes(free) + " libres");
        }
    }

    private String explain(Throwable failure, Path where) {
        if (failure instanceof Problem) return failure.getMessage();
        if (failure instanceof WorldZip.Cancelled || !Game.isUp(server)) return STOPPING;
        if (failure instanceof WorldZip.WorldChanged) return "No se ha podido hacer la copia: " + failure.getMessage();
        if (failure instanceof IOException && isFull(where)) return "Se ha llenado el almacenamiento a media copia: no se ha guardado nada";
        return "No se ha podido hacer la copia: " + failure;
    }

    private String saveFailed() {
        return isFull(folder.getParent()) ? "No queda sitio en el almacenamiento: no se ha podido guardar el mundo" : SAVE_FAILED;
    }

    private static boolean isFull(Path folder) {
        return Files.isDirectory(folder) && folder.toFile().getUsableSpace() < RESERVE / 4;
    }

    /** Dos copias en el mismo segundo no pueden llamarse igual: la segunda lleva la hora del siguiente. */
    private Path freeName(String label) {
        for (Instant at = Instant.now(); ; at = at.plusSeconds(1)) {
            Path file = folder.resolve("world-" + STAMP.format(at) + (label == null ? "" : "-" + label) + ".zip");
            if (Files.notExists(file)) return file;
        }
    }

    /** Lo que dejó a medias un cierre de golpe, con lo que se copia aparte. Solo hay una copia a la vez, así que ninguno es de otra. */
    private void deleteLeftovers() {
        list(folder, name -> name.startsWith("world-") && name.contains(".zip.tmp")).forEach(Backups::deleteQuietly);
    }

    /** Borra las más viejas sin nombre. La recién hecha no entra en la cuenta: con el reloj atrasado parecería la más vieja. */
    private void prune(int keep, Path made) {
        if (keep <= 0) return;
        try {
            int others = isUnnamed(made) ? keep - 1 : keep;
            List<Path> old = list(folder, name -> UNNAMED.matcher(name).matches()).stream()
                .filter(file -> !file.equals(made))
                .sorted(Comparator.comparing((Path file) -> file.getFileName().toString()).reversed())
                .skip(others)
                .toList();
            for (Path file : old) Files.deleteIfExists(file);
        } catch (IOException e) {
            Bridge.LOG.warn("No se han podido borrar las copias antiguas: {}", e.toString());
        }
    }

    private static boolean isUnnamed(Path file) {
        return UNNAMED.matcher(file.getFileName().toString()).matches();
    }

    /** Si no existe o no se puede leer, como si estuviera vacía. */
    private static List<Path> list(Path folder, Predicate<String> wanted) {
        try (Stream<Path> files = Files.list(folder)) {
            return files.filter(file -> wanted.test(file.getFileName().toString())).toList();
        } catch (IOException | UncheckedIOException e) {
            return List.of();
        }
    }

    private static void deleteQuietly(Path file) {
        try {
            if (file != null) Files.deleteIfExists(file);
        } catch (IOException e) {
            // Ya lo quitará `deleteLeftovers`.
        }
    }

    private static String seconds(long since) {
        return String.format(Locale.ROOT, "%.1f", (System.nanoTime() - since) / 1e9);
    }

    private static String megabytes(long bytes) {
        return Math.ceilDiv(bytes, 1L << 20) + " MB";
    }

    // ------------------------------------------------------------------ copia automática

    /** Con el servidor en marcha, un par de veces por segundo y siempre desde el mismo hilo. */
    void care(int players) {
        // La copia ya reanuda el autoguardado al acabar. Esto es por si su hilo muere de mala manera: sin guardar se perdería todo.
        Thread thread = worker;
        if (thread != null && !thread.isAlive()) {
            game.post(() -> {
                if (worker != thread) return;
                worker = null;
                if (paused != null) resumeSaving(paused);
            });
        }
        if (every == 0) return;
        if (players > 0) played = true;
        long now = System.nanoTime();
        if (!scheduled) {
            scheduled = true;
            played |= playedSinceLast();
            nextAuto = now + firstWait();
        }
        if (now - nextAuto < 0) return;
        if (busy.get()) {
            nextAuto = now + Math.min(MINUTE, every);
            return;
        }
        nextAuto = now + every;
        if (!played) return;
        backup(null, keep, (file, problem) -> {
            if (problem == null) return;
            // Sin sitio, por ejemplo: se reintenta sin esperar otras tantas horas.
            nextAuto = System.nanoTime() + Math.min(10 * MINUTE, every);
        });
    }

    /** Cuenta desde la última copia, no desde el arranque: reiniciando a menudo no se haría ninguna. */
    private long firstWait() {
        long last = newest(folder, name -> UNNAMED.matcher(name).matches());
        if (last == 0) return every;
        long age = TimeUnit.MILLISECONDS.toNanos(Math.max(0, System.currentTimeMillis() - last));
        return Math.clamp(every - age, Math.min(MINUTE, every), every);
    }

    /** Si entró alguien la última vez que el servidor estuvo encendido y no dio tiempo a copiarlo. */
    private boolean playedSinceLast() {
        long player = newest(server.getWorldPath(LevelResource.PLAYER_DATA_DIR), name -> name.endsWith(".dat"));
        return player > newest(folder, name -> name.startsWith("world-") && name.endsWith(".zip"));
    }

    private static long newest(Path folder, Predicate<String> wanted) {
        return list(folder, wanted).stream().mapToLong(file -> file.toFile().lastModified()).max().orElse(0);
    }
}
