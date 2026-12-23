package dev.jowy05.jscraft.bridge;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;
import net.fabricmc.api.DedicatedServerModInitializer;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.MinecraftServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Entrada del mod. Se carga aparte de los del usuario, con `-Dfabric.addMods`, y no cambia nada del juego: si algo falla
 * aquí, el servidor arranca igual y lo único que se pierde es que la app pueda manejarlo.
 */
public final class Bridge implements DedicatedServerModInitializer {
    static final String MOD_ID = "jscraft_puente";
    static final Logger LOG = LoggerFactory.getLogger("JS-Craft");
    private static final long LAST_WAIT_MS = TimeUnit.MINUTES.toMillis(2);
    /** Con el servidor ya parado y el mundo guardado, lo que se espera a que acabe lo demás. */
    private static final long FORGOTTEN_MS = TimeUnit.SECONDS.toMillis(30);

    @Override
    public void onInitializeServer() {
        try {
            watchExit(Thread.currentThread());
            Doorman.install();
            String path = System.getProperty("jsc.socket", "");
            if (path.isEmpty()) LOG.warn("El puente no se abre: falta -Djsc.socket=<ruta>");
            else open(Path.of(path));
        } catch (Throwable t) {
            LOG.error("El puente no se ha podido abrir: el servidor sigue, pero la app no puede manejarlo", t);
        }
    }

    /** El servidor, que Fabric da a conocer en cuanto Minecraft lo crea; `null` antes. */
    @SuppressWarnings("deprecation")
    static MinecraftServer server() {
        return (MinecraftServer) FabricLoader.getInstance().getGameInstance();
    }

    private static void open(Path path) throws Exception {
        LogTap log = LogTap.install();
        Game game = new Game(log);
        ControlSocket socket = new ControlSocket(path, game);
        game.connect(socket);
        Thread thread = new Thread(socket, "Puente");
        thread.setDaemon(true);
        thread.start();
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            // Hasta que el mundo no está guardado, la app tiene que poder seguir preguntando.
            MinecraftServer server = server();
            if (server != null) join(server.getRunningThread(), LAST_WAIT_MS);
            socket.close();
        }, "Puente: cierre"));
        LOG.info("Puente abierto en {}", path);
    }

    /**
     * Minecraft acaba con código 0 aunque se caiga o no llegue a arrancar, y la app lo tomaría por una parada normal. Este
     * hilo mantiene vivo el proceso hasta que acaba el servidor y sale con 1 si nadie le había pedido que parara.
     */
    private static void watchExit(Thread main) {
        if (Arrays.stream(FabricLoader.getInstance().getLaunchArguments(false)).anyMatch(arg -> arg.endsWith("initSettings"))) return;
        new Thread(() -> {
            MinecraftServer server;
            // Sin ejecutar nada, el hilo principal ya ha vuelto: algo ha impedido crear el servidor o ponerlo en marcha.
            while ((server = server()) == null || server.getRunningThread().getState() == Thread.State.NEW) {
                boolean over = main.getStackTrace().length == 0;
                sleep(200);
                server = server();
                if (over && (server == null || server.getRunningThread().getState() == Thread.State.NEW)) System.exit(1);
            }
            join(server.getRunningThread(), 0);
            if (server.isRunning()) System.exit(1);
            exitAnyway();
        }, "Puente: salida").start();
    }

    /** Hay mods que se dejan hilos abiertos, y entonces Java no termina nunca: la app vería el servidor «parando» para siempre. */
    private static void exitAnyway() {
        Thread thread = new Thread(() -> {
            sleep(FORGOTTEN_MS);
            System.exit(0);
        }, "Puente: salida");
        thread.setDaemon(true);
        thread.start();
    }

    private static void join(Thread thread, long millis) {
        try {
            thread.join(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
