package dev.jowy05.jscraft.bridge;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Configuration;
import org.apache.logging.log4j.core.config.Property;

/** Copia de lo que sale por la consola: las últimas líneas y, si alguien escucha, cada una según llega. */
final class LogTap extends AbstractAppender {
    static final int MAX_LINES = 1000;
    private static final int MAX_CHARS = 4000;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault());

    private final ArrayDeque<String> lines = new ArrayDeque<>();
    private final AtomicInteger saveFailures = new AtomicInteger();
    private volatile Consumer<String> listener = line -> { };
    private Configuration configuration;

    private LogTap() {
        super("JS-Craft", null, null, true, Property.EMPTY_ARRAY);
    }

    static LogTap install() {
        LogTap tap = new LogTap();
        tap.loadPrevious(Path.of("logs", "latest.log"));
        tap.start();
        LoggerContext context = (LoggerContext) LogManager.getContext(false);
        tap.attach(context);
        // Un mod que cambie la configuración del registro nos dejaría fuera.
        context.addPropertyChangeListener(change -> {
            if (LoggerContext.PROPERTY_CONFIG.equals(change.getPropertyName())) tap.attach(context);
        });
        return tap;
    }

    private synchronized void attach(LoggerContext context) {
        Configuration now = context.getConfiguration();
        // Actualizar los registros también avisa de un cambio: sin esto se llamaría a sí mismo sin parar.
        if (now == configuration) return;
        configuration = now;
        now.getRootLogger().addAppender(this, Level.INFO, null);
        context.updateLoggers();
    }

    /** Cada línea nueva. Se llama desde cualquier hilo y no puede esperar ni escribir en el registro. */
    void listen(Consumer<String> to) {
        listener = to;
    }

    List<String> last(int count) {
        synchronized (lines) {
            return lines.stream().skip(Math.max(0, lines.size() - count)).toList();
        }
    }

    /**
     * Cuántas veces no ha podido guardar algo. Minecraft no lo dice de otra manera: con el disco lleno, `save-all` acaba
     * igual que siempre y solo lo apunta en el registro.
     */
    int saveFailures() {
        return saveFailures.get();
    }

    @Override
    public void append(LogEvent event) {
        String message = event.getMessage().getFormattedMessage();
        if (event.getLevel().isMoreSpecificThan(Level.WARN) && isSaveFailure(event.getLoggerName(), message)) {
            saveFailures.incrementAndGet();
        }
        if (event.getThrown() != null) message += "\n" + trace(event.getThrown());
        String time = TIME.format(Instant.ofEpochMilli(event.getInstant().getEpochMillisecond()));
        String line = "[" + time + "] [" + event.getThreadName() + "/" + event.getLevel() + "]: " + clean(message);
        add(line);
        listener.accept(line);
    }

    private void add(String line) {
        synchronized (lines) {
            if (lines.size() >= MAX_LINES) lines.removeFirst();
            lines.addLast(line);
        }
    }

    private void loadPrevious(Path log) {
        try (var previous = Files.lines(log)) {
            previous.map(LogTap::clean).forEach(this::add);
        } catch (IOException | RuntimeException e) {
            // Sin lo de antes también sirve: es lo que se apuntó mientras cargaban los mods.
        }
    }

    static boolean isSaveFailure(String logger, String message) {
        return logger.startsWith("net.minecraft.")
            && (message.startsWith("Failed to save") || message.startsWith("Failed to store")
                || message.startsWith("Failed to synchronize") || message.startsWith("Could not save"));
    }

    private static String trace(Throwable thrown) {
        StringWriter out = new StringWriter();
        thrown.printStackTrace(new PrintWriter(out));
        return out.toString().stripTrailing();
    }

    /** Un mensaje no puede hacerse pasar por varias líneas del registro: lo que sigue a un salto va sangrado, como en el motor. */
    static String clean(String message) {
        StringBuilder out = new StringBuilder(Math.min(message.length(), MAX_CHARS) + 16);
        int i = 0;
        for (; i < message.length() && out.length() < MAX_CHARS; i++) {
            char c = message.charAt(i);
            if (c == '\n') {
                out.append("\n    ");
            } else if (c == '\u001b' && i + 1 < message.length() && message.charAt(i + 1) == '[') {
                // Los colores de la terminal, que algún mod pone, no son texto.
                i += 2;
                while (i < message.length() && (message.charAt(i) < '@' || message.charAt(i) > '~')) i++;
            } else if (c >= ' ' && c != '\u007f' || c == '\t') {
                out.append(c);
            }
        }
        if (i < message.length()) out.append("... (").append(message.length() - i).append(" more characters)");
        return out.toString();
    }
}
