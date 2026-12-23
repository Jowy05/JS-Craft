package dev.jowy05.jscraft.bridge;

import java.util.Arrays;

/** Ritmo real de los últimos 100 ciclos. Todo en el hilo del servidor, salvo [paused]. */
final class TickMeter {
    record Load(double tps, double mean, double p95) {
        static final Load IDLE = new Load(0, 0, 0);
    }

    private static final int WINDOW = 100;

    private final long[] starts = new long[WINDOW + 1];
    private int count;
    private volatile boolean paused;

    /** Al acabar cada ciclo. */
    void tick(long now) {
        // El hueco de una pausa no es un parón: contarlo daría 0 TPS al volver el primer jugador.
        if (paused) {
            paused = false;
            count = 0;
        }
        starts[count++ % starts.length] = now;
        if (count == 2 * starts.length) count = starts.length;
    }

    /** Sin nadie dentro, Minecraft deja de contar ciclos pero sigue atendiendo. */
    void paused() {
        paused = true;
    }

    /** `durations`: lo que tardó cada ciclo, como los guarda Minecraft (100, con ceros si aún no los ha habido). */
    Load load(long[] durations, double rate) {
        if (paused) return new Load(rate, 0, 0);
        int ticks = Math.min(count, starts.length);
        if (ticks < 2) return Load.IDLE;
        long last = starts[(count - 1) % starts.length];
        long first = starts[count > starts.length ? count % starts.length : 0];
        double tps = (ticks - 1) * 1e9 / Math.max(1, last - first);
        long[] sorted = Arrays.stream(durations).filter(n -> n > 0).sorted().toArray();
        if (sorted.length == 0) return Load.IDLE;
        double mean = Arrays.stream(sorted).average().orElse(0) / 1e6;
        double p95 = sorted[(int) Math.round((sorted.length - 1) * 0.95)] / 1e6;
        return new Load(Math.min(tps, rate), mean, p95);
    }
}
