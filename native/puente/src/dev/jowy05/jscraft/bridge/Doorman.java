package dev.jowy05.jscraft.bridge;

import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelHandler.Sharable;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.EventLoop;
import java.lang.reflect.Field;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import net.minecraft.server.network.ServerConnectionListener;

/**
 * Está en la puerta: decide a quién atiende Minecraft. El juego no pone límites a quien llama, y con el puerto abierto a internet cualquiera
 * podía dejarlo sin memoria sin llegar a entrar. Aquí, como en Soulshale, hay un tope de los que están entrando, otro de llamadas seguidas,
 * un plazo y un máximo de datos; y si se llena, sale quien más sitio ocupa. A quien ya ha pasado la cuenta y la lista blanca no se le mira
 * nada más.
 *
 * <p>Y mientras exista el archivo de {@code -Djsc.home}, solo se abre a la red de casa, tenga lo que tenga abierto el router.
 */
@Sharable
final class Doorman extends ChannelInboundHandlerAdapter {
    private static final int ENTERING = 64;
    private static final int ENTERING_PER_IP = 8;
    private static final int CALLS_PER_IP = 40;
    private static final long CALLS_NANOS = TimeUnit.SECONDS.toNanos(10);
    private static final int MAX_BYTES = 128 * 1024;
    private static final int DEADLINE_S = 30;
    /** A quien acaba de llegar no se le echa para hacer sitio: entrar cuesta un momento. */
    private static final long GRACE_NANOS = TimeUnit.SECONDS.toNanos(2);
    private static final String NAME = "jscraft_portero";

    private final Path homeOnly;
    private final long deadlineMs;
    // Todo esto, solo en el hilo que acepta conexiones.
    /** Los que están entrando, por orden de llegada, y cuántos son de cada dirección. */
    private final Set<Hall> entering = new LinkedHashSet<>();
    private final Map<InetAddress, Integer> perIp = new HashMap<>();
    private final Map<InetAddress, Integer> calls = new HashMap<>();
    private long callsSince;

    Doorman(Path homeOnly, long deadlineMs) {
        this.homeOnly = homeOnly;
        this.deadlineMs = deadlineMs;
    }

    /** Se pone en la puerta en cuanto la haya: Fabric avisa antes de que Minecraft abra el puerto. */
    static void install() {
        String file = System.getProperty("jsc.home", "");
        Doorman doorman = new Doorman(file.isEmpty() ? null : Path.of(file), TimeUnit.SECONDS.toMillis(DEADLINE_S));
        Thread thread = new Thread(doorman::takePost, "Puente: portero");
        thread.setDaemon(true);
        thread.start();
    }

    private void takePost() {
        try {
            Field field = ServerConnectionListener.class.getDeclaredField("channels");
            field.setAccessible(true);
            while (!takePost(Bridge.server(), field)) Thread.sleep(20);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (ReflectiveOperationException | RuntimeException e) {
            Bridge.LOG.error("No hay portero: el servidor sigue, pero atiende a cualquiera que llame", e);
        }
    }

    private boolean takePost(MinecraftServer server, Field field) throws ReflectiveOperationException {
        if (server == null || server.getConnection() == null) return false;
        List<?> doors = (List<?>) field.get(server.getConnection());
        synchronized (doors) {
            if (doors.isEmpty()) return false;
            for (Object door : doors) ((ChannelFuture) door).channel().pipeline().addFirst(NAME, this);
        }
        // Los que hayan llamado justo antes.
        for (Connection early : List.copyOf(server.getConnection().getConnections())) {
            if (isStranger(early.getRemoteAddress())) early.disconnect(Component.literal("Este servidor es solo para la red de casa"));
        }
        return true;
    }

    @Override
    public void channelRead(ChannelHandlerContext ctx, Object msg) {
        if (msg instanceof Channel child && child.remoteAddress() instanceof InetSocketAddress from) {
            if (isStranger(from) || isTooMuch(from.getAddress()) || !makeRoom()) {
                child.unsafe().closeForcibly();
                return;
            }
            watch(child, from.getAddress(), (EventLoop) ctx.executor());
        }
        ctx.fireChannelRead(msg);
    }

    /** Con el servidor «solo en casa», alguien de fuera. */
    private boolean isStranger(SocketAddress from) {
        return homeOnly != null && from instanceof InetSocketAddress i && i.getAddress() != null && !atHome(i.getAddress()) && Files.exists(homeOnly);
    }

    private boolean isTooMuch(InetAddress ip) {
        // En casa puede haber muchos detrás de la misma dirección.
        if (atHome(ip)) return false;
        long now = System.nanoTime();
        if (now - callsSince > CALLS_NANOS) {
            calls.clear();
            callsSince = now;
        }
        return calls.merge(ip, 1, Integer::sum) > CALLS_PER_IP || perIp.getOrDefault(ip, 0) >= ENTERING_PER_IP;
    }

    /**
     * Con todo ocupado, sale el que más lleva esperando de la dirección que más sitio tiene. Si no, bastaba con llamar y callarse para que no
     * entrara nadie, ni desde casa.
     */
    private boolean makeRoom() {
        if (entering.size() < ENTERING) return true;
        long now = System.nanoTime();
        Hall slowest = null;
        int most = 0;
        for (Hall hall : entering) {
            int taken = perIp.getOrDefault(hall.ip, 0);
            if (taken > most && now - hall.since > GRACE_NANOS && !hasEntered(hall.channel)) {
                slowest = hall;
                most = taken;
            }
        }
        if (slowest == null) return false;
        leave(slowest);
        slowest.channel.close();
        return true;
    }

    /** Cuenta a uno mientras está entrando, y lo echa si no acaba. */
    private void watch(Channel child, InetAddress ip, EventLoop door) {
        Hall hall = new Hall(child, ip, gone -> soon(door, () -> leave(gone)));
        entering.add(hall);
        perIp.merge(ip, 1, Integer::sum);
        child.closeFuture().addListener(closed -> soon(door, () -> leave(hall)));
        door.schedule(() -> {
            if (entering.contains(hall) && !hasEntered(child)) child.close();
        }, deadlineMs, TimeUnit.MILLISECONDS);
        child.pipeline().addFirst(NAME, hall);
    }

    private static void soon(EventLoop door, Runnable task) {
        try {
            door.execute(task);
        } catch (RejectedExecutionException e) {
            // El servidor se está apagando: ya no hay nada que contar.
        }
    }

    private void leave(Hall hall) {
        if (entering.remove(hall)) perIp.computeIfPresent(hall.ip, (key, n) -> n > 1 ? n - 1 : null);
    }

    /** Ha pasado la cuenta y la lista blanca: está preparándose para jugar o jugando. */
    private static boolean hasEntered(Channel channel) {
        Connection connection = channel.pipeline().get(Connection.class);
        return connection != null && connection.getPacketListener() instanceof ServerCommonPacketListenerImpl;
    }

    /** Una red privada, o la de las VPN de siempre (100.64.0.0/10). */
    static boolean atHome(InetAddress ip) {
        if (ip.isLoopbackAddress() || ip.isSiteLocalAddress() || ip.isLinkLocalAddress()) return true;
        byte[] b = ip.getAddress();
        return b.length == 4 ? b[0] == 100 && (b[1] & 0xC0) == 64 : (b[0] & 0xFE) == 0xFC;
    }

    /** Lo que ha mandado uno que todavía no ha entrado. Cuando entra, se quita de en medio. */
    private static final class Hall extends ChannelInboundHandlerAdapter {
        private final Channel channel;
        private final InetAddress ip;
        private final long since = System.nanoTime();
        private final Consumer<Hall> onLeft;
        private int bytes;

        private Hall(Channel channel, InetAddress ip, Consumer<Hall> onLeft) {
            this.channel = channel;
            this.ip = ip;
            this.onLeft = onLeft;
        }

        /**
         * Ha entrado, o un mod se ha quedado con la conexión y le ha quitado lo de Minecraft: hay quien reparte así su paquete de recursos, por
         * el mismo puerto. A esos no se les mete prisa.
         */
        @Override
        public void handlerRemoved(ChannelHandlerContext ctx) {
            onLeft.accept(this);
        }

        @Override
        public void channelRead(ChannelHandlerContext ctx, Object msg) {
            if (hasEntered(ctx.channel())) {
                ctx.pipeline().remove(this);
            } else if (msg instanceof ByteBuf data && (bytes += data.readableBytes()) > MAX_BYTES) {
                data.release();
                ctx.close();
                return;
            }
            ctx.fireChannelRead(msg);
        }
    }
}
