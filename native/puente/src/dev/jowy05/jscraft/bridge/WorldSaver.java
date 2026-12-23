package dev.jowy05.jscraft.bridge;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.storage.SimpleRegionStorage;
import net.minecraft.world.level.entity.EntityPersistentStorage;
import net.minecraft.world.level.storage.SavedDataStorage;

/**
 * Guarda el mundo entero sin que se note. El `save-all flush` de Minecraft para el juego hasta que acaba el terreno que
 * estuviera generándose y el disco lo confirma todo: con gente explorando, de 3 a 40 segundos. Aquí el hilo del servidor
 * solo hace la foto, como en el autoguardado, y otro espera a que esté escrita.
 */
final class WorldSaver {
    private static final long SOME_NANOS = 15_000_000;

    private final MinecraftServer server;
    private final LogTap log;
    private boolean smooth = true;

    WorldSaver(MinecraftServer server, LogTap log) {
        this.server = server;
        this.log = log;
    }

    /**
     * En el hilo del servidor. Lo que devuelve acaba cuando todo lo que hay ahora mismo está en sus archivos (y, con [sync],
     * asegurado en el disco), o mal si algo no se ha podido guardar.
     */
    CompletableFuture<Void> save(boolean sync) {
        int failures = log.saveFailures();
        CompletableFuture<Void> written = null;
        if (smooth) {
            try {
                written = snapshot(sync);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                // Otra versión u otro mod han cambiado esto por dentro: queda la manera de siempre.
                Bridge.LOG.warn("No se puede guardar sin parar el juego: se hará como «save-all flush» ({})", e.toString());
                smooth = false;
            }
        }
        if (written == null) written = flush();
        return written.thenRun(() -> {
            if (log.saveFailures() != failures) throw new IllegalStateException("el registro dice qué no se ha guardado");
        });
    }

    /** Descarga y guarda lo que un ciclo normal va dejando para luego, sin pasar de un rato corto. Devuelve cuánto ha tardado. */
    long saveSome() {
        long started = System.nanoTime();
        try {
            for (ServerLevel level : server.getAllLevels()) {
                if (!level.noSave) unloadPending(level, () -> System.nanoTime() - started < SOME_NANOS);
            }
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            // Es solo un adelanto: ya se verá al hacer la foto.
        }
        return System.nanoTime() - started;
    }

    /** Acaba cuando esté escrito todo lo que ya se ha mandado escribir. */
    CompletableFuture<Void> written() {
        try {
            return CompletableFuture.allOf(storages().stream().map(storage -> storage.synchronize(false)).toArray(CompletableFuture[]::new));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return CompletableFuture.completedFuture(null);
        }
    }

    /** Lo mismo que `save-all flush`: al volver está todo escrito. */
    CompletableFuture<Void> flush() {
        try {
            server.saveEverything(true, true, true);
            return CompletableFuture.completedFuture(null);
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    private CompletableFuture<Void> snapshot(boolean sync) throws ReflectiveOperationException {
        // Antes que nada, a quién habrá que esperar: si falta algo, que sea sin haber empezado.
        List<SimpleRegionStorage> storages = storages();
        List<SavedDataStorage> data = new ArrayList<>(List.of(server.getDataStorage()));
        for (ServerLevel level : server.getAllLevels()) data.add(level.getDataStorage());

        // Los trozos que esperan para descargarse ya no cuentan como cargados, y sus cambios no saldrían en la foto.
        for (ServerLevel level : server.getAllLevels()) unloadPending(level, () -> true);
        server.saveEverything(true, false, true);
        for (ServerLevel level : server.getAllLevels()) level.getPoiManager().flushAll();

        List<CompletableFuture<?>> writes = new ArrayList<>();
        for (SimpleRegionStorage storage : storages) writes.add(storage.synchronize(sync));
        for (SavedDataStorage storage : data) writes.add((CompletableFuture<?>) field(storage, CompletableFuture.class));
        return CompletableFuture.allOf(writes.toArray(CompletableFuture[]::new));
    }

    /** Quien escribe las regiones de cada dimensión: criaturas, puntos de interés y terreno. */
    private List<SimpleRegionStorage> storages() throws ReflectiveOperationException {
        List<SimpleRegionStorage> storages = new ArrayList<>();
        for (ServerLevel level : server.getAllLevels()) {
            Object entities = field(level.getEntityManager(), EntityPersistentStorage.class);
            storages.add((SimpleRegionStorage) field(entities, SimpleRegionStorage.class));
            storages.add((SimpleRegionStorage) field(level.getPoiManager(), SimpleRegionStorage.class));
            storages.add(level.getChunkSource().chunkMap);
        }
        return storages;
    }

    /**
     * Lo que hace Minecraft en cada ciclo para descargar y guardar trozos, mientras [haveTime]. No sirve llamar a todo
     * `ServerChunkCache.tick`: también haría caducar antes de tiempo los trozos que mantienen cargados las perlas y los portales.
     */
    private static void unloadPending(ServerLevel level, BooleanSupplier haveTime) throws ReflectiveOperationException {
        Method tick = ChunkMap.class.getDeclaredMethod("tick", BooleanSupplier.class);
        tick.setAccessible(true);
        boolean paused = level.noSave;
        level.noSave = false;
        try {
            tick.invoke(level.getChunkSource().chunkMap, haveTime);
        } finally {
            level.noSave = paused;
        }
    }

    /** Lo que guarda [owner] en su campo de ese tipo, se llame como se llame. */
    private static Object field(Object owner, Class<?> type) throws ReflectiveOperationException {
        for (Class<?> in = owner.getClass(); in != null; in = in.getSuperclass()) {
            for (Field field : in.getDeclaredFields()) {
                if (field.getType() != type || Modifier.isStatic(field.getModifiers())) continue;
                field.setAccessible(true);
                return field.get(owner);
            }
        }
        throw new NoSuchFieldException(type.getSimpleName() + " en " + owner.getClass().getName());
    }
}
