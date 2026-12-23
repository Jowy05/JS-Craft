package dev.jowy05.jscraft.bridge;

import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import net.minecraft.server.MinecraftServer;

/**
 * Recados en el hilo del servidor, siempre entre dos ciclos.
 *
 * Minecraft también atiende los suyos a mitad de un ciclo, mientras espera a que se genere terreno, y a mitad de un `/reload`.
 * Ahí los nuestros esperan: contestando, la app creería que el juego va bien cuando está parado, y una copia se llevaría el
 * mundo a medio mover.
 */
final class ServerThread {
    private static final Set<String> IN_THE_MIDDLE = Set.of("processPacketsAndTick", "tickServer", "executeCommandInContext");

    private final MinecraftServer server;
    private final Queue<Runnable> waiting = new ConcurrentLinkedQueue<>();
    private boolean working;

    ServerThread(MinecraftServer server) {
        this.server = server;
    }

    /** Desde cualquier hilo. */
    void post(Runnable task) {
        waiting.add(task);
        schedule();
    }

    /** Hay que llamarlo de vez en cuando, por si algo se quedó esperando. */
    void nudge() {
        if (!waiting.isEmpty()) schedule();
    }

    /** No sirve `execute`: con el servidor ya parándose lo haría aquí mismo, en el hilo de quien llama. */
    private void schedule() {
        server.schedule(server.wrapRunnable(this::work));
    }

    private void work() {
        if (working || waiting.isEmpty() || isInTheMiddle()) return;
        working = true;
        try {
            for (Runnable task; (task = waiting.poll()) != null; ) run(task);
        } finally {
            working = false;
        }
    }

    /** Un `Error` que se escapara de aquí, por un mod incompatible o por otra versión, tiraría el servidor entero. */
    private static void run(Runnable task) {
        try {
            task.run();
        } catch (Throwable t) {
            Bridge.LOG.error("Ha fallado algo del puente", t);
        }
    }

    private static boolean isInTheMiddle() {
        return StackWalker.getInstance().walk(frames -> frames.anyMatch(frame -> IN_THE_MIDDLE.contains(frame.getMethodName())));
    }
}
