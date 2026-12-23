package dev.jowy05.jscraft.bridge;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.ClosedSelectorException;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

/**
 * El socket de control: una petición JSON por línea, con el protocolo del motor (native/soulshale/docs/control-socket.md).
 *
 * Un solo hilo atiende a todos y nunca espera por nadie: quien no lee, o se va a medias, no estorba al resto. Las
 * peticiones de un mismo cliente se contestan en orden; las de clientes distintos, a la vez.
 */
final class ControlSocket implements Runnable {
    interface Handler {
        /** En el hilo del socket: lo que tarde se hace en otro y se contesta con {@link Reply#send}. */
        void handle(JsonObject request, Reply reply);

        /** De vez en cuando, en el hilo del socket. Devuelve cuántos milisegundos pueden pasar hasta la próxima. */
        long care();
    }

    private static final int MAX_REQUEST = 64 * 1024;
    private static final int MAX_CLIENTS = 64;
    private static final int MAX_JOBS = 1000;
    private static final int MAX_FAILURES = 20;
    private static final long PAUSE_NANOS = TimeUnit.MILLISECONDS.toNanos(50);
    /** Si el repaso falla, se vuelve a intentar sin prisa y sin dejar de atender. */
    private static final long CARE_AGAIN_NANOS = TimeUnit.SECONDS.toNanos(1);
    /** Cuántos avisos se le guardan a un cliente que no lee, y cuánto se le espera. */
    private static final int MAX_PENDING = 4 * 1024 * 1024;
    private static final long STUCK_NANOS = TimeUnit.SECONDS.toNanos(5);
    private static final byte[] TOO_MANY = "{\"ok\":false,\"error\":\"too many clients\"}\n".getBytes(StandardCharsets.UTF_8);

    private final Path path;
    private final Handler handler;
    private final Selector selector;
    private final ServerSocketChannel listener;
    private final SelectionKey accepting;
    private final Queue<Runnable> jobs = new ConcurrentLinkedQueue<>();
    private final List<Client> clients = new ArrayList<>();
    private final ByteBuffer input = ByteBuffer.allocate(8192);
    private volatile boolean listening;
    private boolean closed;
    private int failures;

    ControlSocket(Path path, Handler handler) throws IOException {
        this.path = path;
        this.handler = handler;
        // El de la vez anterior no deja abrir otro en su sitio. Solo se quita si de verdad es un socket.
        if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)
            && Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS).isOther()) {
            Files.delete(path);
        }
        selector = Selector.open();
        listener = ServerSocketChannel.open(StandardProtocolFamily.UNIX);
        listener.bind(UnixDomainSocketAddress.of(path));
        if (path.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            Files.setPosixFilePermissions(path, Set.of(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE));
        }
        listener.configureBlocking(false);
        accepting = listener.register(selector, SelectionKey.OP_ACCEPT);
    }

    @Override
    public void run() {
        long careAt = System.nanoTime();
        while (!closed) {
            try {
                long wait = TimeUnit.NANOSECONDS.toMillis(careAt - System.nanoTime());
                if (jobs.isEmpty()) selector.select(this::ready, Math.max(1, wait));
                else selector.selectNow(this::ready);
                runJobs();
                long now = System.nanoTime();
                if (now - careAt >= 0) {
                    careAt = now + CARE_AGAIN_NANOS;
                    expire(now);
                    careAt = now + TimeUnit.MILLISECONDS.toNanos(handler.care());
                }
            } catch (ClosedSelectorException e) {
                return;
            } catch (Throwable t) {
                // Si el fallo se repite sin parar, que no se coma el procesador ni llene el registro.
                if (++failures <= MAX_FAILURES) Bridge.LOG.error("Fallo atendiendo a la app", t);
                LockSupport.parkNanos(PAUSE_NANOS);
            }
        }
    }

    /** Un aviso para todos los clientes. Desde cualquier hilo. */
    void broadcast(JsonObject event) {
        if (!listening) return;
        post(() -> {
            byte[] line = encode(event);
            for (Client client : List.copyOf(clients)) {
                if (client.pending > MAX_PENDING) client.drop();
                else client.write(line);
            }
        });
    }

    /** Contesta con [answer] todo lo que siga esperando. */
    void failPending(JsonObject answer) {
        for (Client client : List.copyOf(clients)) {
            if (client.current != null) client.current.finish(answer.deepCopy());
        }
    }

    /** Manda lo pendiente, cierra y borra el archivo. Se llama desde otro hilo, al acabar el proceso. */
    void close() {
        CountDownLatch done = new CountDownLatch(1);
        post(() -> {
            closed = true;
            try {
                // Una parada muy rápida puede acabar antes del repaso que la anuncia.
                handler.care();
                runJobs();
            } finally {
                shut();
                done.countDown();
            }
        });
        try {
            done.await(2, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void runJobs() {
        Runnable job;
        for (int i = 0; i < MAX_JOBS && (job = jobs.poll()) != null; i++) job.run();
    }

    private void shut() {
        for (Client client : List.copyOf(clients)) client.drop();
        try {
            listener.close();
            selector.close();
            Files.deleteIfExists(path);
        } catch (IOException e) {
            // El proceso se acaba: si el archivo se queda, se quita al arrancar otra vez.
        }
    }

    private void post(Runnable job) {
        jobs.add(job);
        selector.wakeup();
    }

    private void ready(SelectionKey key) {
        if (key == accepting) {
            accept();
            return;
        }
        Client client = (Client) key.attachment();
        try {
            if (key.isValid() && key.isWritable()) client.flush();
            if (key.isValid() && key.isReadable()) client.read();
            client.next();
        } catch (IOException | RuntimeException | StackOverflowError e) {
            client.drop();
        }
    }

    private void accept() {
        try {
            for (SocketChannel channel; (channel = listener.accept()) != null; ) admit(channel);
        } catch (IOException e) {
            // Sin descriptores libres, seguir insistiendo se comería el procesador: se prueba otra vez en el próximo repaso.
            accepting.interestOps(0);
        }
        listening = !clients.isEmpty();
    }

    private void admit(SocketChannel channel) throws IOException {
        try {
            channel.configureBlocking(false);
            if (clients.size() < MAX_CLIENTS) {
                clients.add(new Client(channel));
                return;
            }
            channel.write(ByteBuffer.wrap(TOO_MANY));
        } catch (IOException e) {
            // Ya se ha ido.
        }
        channel.close();
    }

    private void expire(long now) {
        if (accepting.isValid()) accepting.interestOps(SelectionKey.OP_ACCEPT);
        for (Client client : List.copyOf(clients)) {
            Reply reply = client.current;
            if (reply != null && reply.expires && now - reply.deadline >= 0) reply.finish(error("no answer in time"));
            if (client.pending > 0 && now - client.movedAt > STUCK_NANOS) client.drop();
        }
    }

    static JsonObject ok() {
        JsonObject answer = new JsonObject();
        answer.addProperty("ok", true);
        return answer;
    }

    static JsonObject error(String why) {
        JsonObject answer = new JsonObject();
        answer.addProperty("ok", false);
        answer.addProperty("error", why);
        return answer;
    }

    private static byte[] encode(JsonObject message) {
        return (message + "\n").getBytes(StandardCharsets.UTF_8);
    }

    /** La respuesta a una petición. Solo cuenta la primera, venga del hilo que venga. */
    final class Reply {
        private final Client client;
        private final JsonElement id;
        private boolean done;
        private boolean expires;
        private long deadline;

        private Reply(Client client, JsonElement id) {
            this.client = client;
            this.id = id;
        }

        void send(JsonObject answer) {
            post(() -> finish(answer));
        }

        /** Si en ese tiempo no hay respuesta, se contesta que no la hay. Lo pedido se hará igual cuando se pueda. */
        void within(long seconds) {
            deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
            expires = true;
        }

        /** Solo en el hilo del socket. */
        boolean isDone() {
            return done;
        }

        private void finish(JsonObject answer) {
            if (done) return;
            done = true;
            client.current = null;
            if (id != null) answer.add("id", id);
            client.write(encode(answer));
            client.next();
        }
    }

    private final class Client {
        private final SocketChannel channel;
        private final SelectionKey key;
        private final ArrayDeque<ByteBuffer> output = new ArrayDeque<>();
        private byte[] received = new byte[512];
        private int length;
        private boolean ended;
        private Reply current;
        private int pending;
        private long movedAt;

        Client(SocketChannel channel) throws IOException {
            this.channel = channel;
            key = channel.register(selector, SelectionKey.OP_READ, this);
        }

        void read() throws IOException {
            input.clear();
            int n = channel.read(input);
            if (n < 0) {
                ended = true;
                return;
            }
            if (length + n > received.length) received = Arrays.copyOf(received, Math.max(length + n, received.length * 2));
            input.flip().get(received, length, n);
            length += n;
        }

        /** Atiende la siguiente petición, si la hay y ya se ha mandado la respuesta anterior. */
        void next() {
            if (!key.isValid()) return;
            while (current == null && pending == 0) {
                String line = line();
                if (line == null) break;
                if (!line.isBlank()) handle(line);
            }
            if (ended && current == null && pending == 0 && length == 0) {
                drop();
                return;
            }
            if (!key.isValid()) return;
            key.interestOps((current == null && pending == 0 && !ended ? SelectionKey.OP_READ : 0) | (pending > 0 ? SelectionKey.OP_WRITE : 0));
        }

        private String line() {
            int end = 0;
            while (end < length && received[end] != '\n') end++;
            if (end == length && !(ended && length > 0)) {
                if (length < MAX_REQUEST) return null;
                write(encode(error("request too long")));
                ended = true;
                length = 0;
                return null;
            }
            String line = new String(received, 0, end, StandardCharsets.UTF_8);
            int used = Math.min(end + 1, length);
            length -= used;
            System.arraycopy(received, used, received, 0, length);
            return line;
        }

        private void handle(String line) {
            JsonObject request;
            try {
                if (!(JsonParser.parseString(line) instanceof JsonObject object)) throw new JsonParseException("no es un objeto");
                request = object;
            } catch (JsonParseException | StackOverflowError e) {
                write(encode(error("invalid request: expected a JSON object")));
                return;
            }
            Reply reply = new Reply(this, request.get("id"));
            current = reply;
            try {
                handler.handle(request, reply);
            } catch (Throwable t) {
                Bridge.LOG.warn("No se ha podido atender una petición de la app", t);
                reply.send(error(String.valueOf(t.getMessage())));
            }
        }

        void write(byte[] line) {
            if (!key.isValid()) return;
            if (pending == 0) movedAt = System.nanoTime();
            output.add(ByteBuffer.wrap(line));
            pending += line.length;
            try {
                flush();
            } catch (IOException e) {
                drop();
                return;
            }
            if (pending > 0) key.interestOps(key.interestOps() | SelectionKey.OP_WRITE);
        }

        void flush() throws IOException {
            for (ByteBuffer first; (first = output.peek()) != null; ) {
                int n = channel.write(first);
                pending -= n;
                if (n > 0) movedAt = System.nanoTime();
                if (first.hasRemaining()) return;
                output.remove();
            }
        }

        void drop() {
            key.cancel();
            clients.remove(this);
            listening = !clients.isEmpty();
            try {
                channel.close();
            } catch (IOException e) {
                // Ya estaba cerrado.
            }
        }
    }
}
