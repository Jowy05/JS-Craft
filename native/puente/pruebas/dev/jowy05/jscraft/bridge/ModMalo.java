package dev.jowy05.jscraft.bridge;

import net.fabricmc.api.DedicatedServerModInitializer;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.MinecraftServer;
import org.slf4j.LoggerFactory;

/** Un mod que se porta mal a propósito. Qué hace lo dice `-Dmalo`. */
public final class ModMalo implements DedicatedServerModInitializer {
    private static int vueltas;

    @Override
    public void onInitializeServer() {
        String que = System.getProperty("malo", "");
        Thread hilo = new Thread(() -> {
            while (servidor() == null || !servidor().isReady()) espera(200);
            while (true) {
                espera(que.equals("guarda") ? 10 : que.equals("espera") ? 9000 : 2000);
                // Parándose ya no: Minecraft atiende recados mientras cierra, y con C2ME no acabaría nunca, ni con puente ni sin él.
                if (!servidor().isRunning()) continue;
                servidor().submit(() -> {
                    // Guarda el terreno sin hacer caso de «save-off».
                    if (que.equals("guarda")) {
                        vueltas++;
                        // Uno en cada una de las cuatro regiones del centro.
                        for (int x : new int[] {-5, 5}) for (int z : new int[] {-5, 5}) {
                            servidor().overworld().setBlockAndUpdate(new net.minecraft.core.BlockPos(x, 200, z), bloque(vueltas));
                        }
                        servidor().saveEverything(true, true, true);
                    }
                    // Lo que haya que escribir se queda esperando minuto y medio, como con el procesador saturado.
                    if (que.equals("atasca") && vueltas++ == 0) {
                        servidor().overworld().getChunkSource().chunkMap.write(new net.minecraft.world.level.ChunkPos(900, 900), () -> {
                            LoggerFactory.getLogger("Malo").info("disco atascado");
                            espera(90_000);
                            return null;
                        });
                    }
                    if (que.equals("cae")) servidor().addTickable(() -> {
                        throw new IllegalStateException("adrede");
                    });
                    // Un ciclo parado cuatro segundos, como cuando falta terreno: mientras espera, Minecraft atiende recados.
                    if (que.equals("espera")) {
                        long fin = System.nanoTime() + 4_000_000_000L;
                        boolean[] hecho = {false};
                        servidor().addTickable(() -> {
                            if (hecho[0]) return;
                            hecho[0] = true;
                            LoggerFactory.getLogger("Malo").info("ciclo parado");
                            servidor().managedBlock(() -> System.nanoTime() > fin);
                        });
                    }
                }).join();
            }
        }, "Malo");
        // «hilo»: se queda abierto después de parar el servidor, y Java no terminaría nunca.
        hilo.setDaemon(!que.equals("hilo"));
        hilo.start();
    }

    private static net.minecraft.world.level.block.state.BlockState bloque(int vuelta) {
        return (vuelta % 2 == 0 ? net.minecraft.world.level.block.Blocks.STONE : net.minecraft.world.level.block.Blocks.DIRT).defaultBlockState();
    }

    @SuppressWarnings("deprecation")
    private static MinecraftServer servidor() {
        return (MinecraftServer) FabricLoader.getInstance().getGameInstance();
    }

    private static void espera(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
