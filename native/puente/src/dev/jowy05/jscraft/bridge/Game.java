package dev.jowy05.jscraft.bridge;

import static dev.jowy05.jscraft.bridge.Bridge.server;
import static dev.jowy05.jscraft.bridge.ControlSocket.error;
import static dev.jowy05.jscraft.bridge.ControlSocket.ok;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.mojang.brigadier.suggestion.Suggestion;
import com.mojang.brigadier.suggestion.Suggestions;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.dedicated.DedicatedServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.NameAndId;
import net.minecraft.server.players.PlayerList;
import net.minecraft.server.players.StoredUserEntry;
import net.minecraft.server.players.StoredUserList;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.gamerules.GameRule;
import net.minecraft.world.level.gamerules.GameRules;

/**
 * Lo que la app puede pedir y los avisos que se le mandan. Todo lo que toca el juego se hace en el hilo del servidor: si
 * el juego se queda parado no hay respuesta, y así es como la app se entera.
 */
final class Game implements ControlSocket.Handler {
    private enum Phase { STARTING, AWAKE, STOPPING }

    /** Una petición que ha llegado antes de que el servidor esté listo. */
    private record Waiting(ControlSocket.Reply reply, Runnable task) {
    }

    private static final int MAX_LINE = 1000;
    private static final int MAX_SUGGESTIONS = 1000;
    private static final int DEFAULT_TAIL = 500;
    private static final int MIN_DISTANCE = 2;
    private static final int MAX_DISTANCE = 32;
    private static final long START_WAIT_S = 600;
    private static final long STATE_WAIT_S = 30;
    private static final long SUGGEST_WAIT_S = 5;
    private static final long COMMAND_WAIT_S = 120;
    private static final long WORLD_WAIT_S = 3600;
    /** Lo que se deja a una orden que ya estaba en marcha para contestar cuando el servidor empieza a pararse. */
    private static final long LAST_ANSWERS_NANOS = 1_000_000_000L;
    /** Si en este rato no se ha parado entre dos ciclos es que está atascado: se le manda desde aquí. */
    private static final long STOP_WAIT_NANOS = 1_000_000_000L;
    private static final Set<String> OWN_MODS = Set.of("fabricloader", Bridge.MOD_ID);

    private final LogTap log;
    private final int mods = countMods();
    private final String mcVersion = FabricLoader.getInstance().getRawGameVersion();
    private final String version = "Fabric " + modVersion("fabricloader") + " (Minecraft " + mcVersion + ")";

    // Todo esto, solo en el hilo del socket.
    private final List<Waiting> waiting = new ArrayList<>();
    private ControlSocket socket;
    private Phase phase = Phase.STARTING;
    private ServerThread game;
    private Backups backups;
    private TickMeter meter;
    private boolean stopRequested;
    private long stopAt;
    private boolean stopAnnounced;
    private boolean pendingFailed;
    private long stoppedAt;
    private int lastPlayers = -1;
    private int lastTick;
    private long lastRound;

    Game(LogTap log) {
        this.log = log;
    }

    void connect(ControlSocket to) {
        socket = to;
        log.listen(line -> {
            JsonObject event = event("log");
            event.addProperty("line", line);
            to.broadcast(event);
        });
    }

    /** Si no se está parando ni se ha caído. Al caerse, Minecraft se da por parado pero no deja de estar «en marcha». */
    static boolean isUp(MinecraftServer server) {
        return server.isRunning() && !server.isStopped();
    }

    // ------------------------------------------------------------------ hilo del socket

    @Override
    public void handle(JsonObject request, ControlSocket.Reply reply) {
        String op = text(request, "op");
        // Se mira también el servidor: justo después de un «stop», lo apuntado aún dice que está en marcha.
        boolean awake = phase == Phase.AWAKE && look(server()) == Phase.AWAKE;
        switch (Objects.requireNonNullElse(op, "")) {
            case "state" -> {
                if (awake) onServer(reply, STATE_WAIT_S, () -> reply.send(state()), idleState("stopping"));
                else reply.send(idleState(phase == Phase.STARTING ? "starting" : "stopping"));
            }
            case "log_tail" -> {
                JsonObject answer = ok();
                answer.add("lines", array(log.last(tailLines(request)).stream()));
                reply.send(answer);
            }
            case "stop" -> {
                stop();
                reply.send(ok());
            }
            case "suggest" -> {
                String line = cleanLine(text(request, "line"));
                JsonObject none = suggestions(line.codePointCount(0, line.length()), Stream.empty());
                if (awake) onServer(reply, SUGGEST_WAIT_S, () -> suggest(line, reply), none);
                else reply.send(none);
            }
            case "run" -> whenAwake(reply, () -> run(request, reply));
            case "query" -> whenAwake(reply, () -> onServer(reply, COMMAND_WAIT_S, () -> reply.send(query(text(request, "what")))));
            case "distances" -> whenAwake(reply, () -> onServer(reply, COMMAND_WAIT_S, () -> reply.send(distances(request))));
            case "save" -> whenAwake(reply, () -> onServer(reply, WORLD_WAIT_S,
                () -> backups.save(problem -> reply.send(problem == null ? ok() : error(problem)))));
            case "backup" -> whenAwake(reply, () -> backup(request, reply));
            case "export" -> whenAwake(reply, () -> export(request, reply));
            default -> reply.send(error("unknown op " + quoted(op)));
        }
    }

    @Override
    public long care() {
        MinecraftServer server = server();
        Phase now = look(server);
        if (now != phase) {
            phase = now;
            if (now == Phase.AWAKE) awake(server);
            if (now == Phase.STOPPING) {
                stoppedAt = System.nanoTime();
                announceStop();
                for (Waiting early : waiting) early.reply.send(error(Backups.STOPPING));
                waiting.clear();
            }
        }
        if (stopRequested && server != null && server.isRunning() && System.nanoTime() - stopAt >= 0) server.halt(false);
        if (phase == Phase.AWAKE) watch(server);
        if (phase == Phase.STOPPING && !pendingFailed && System.nanoTime() - stoppedAt > LAST_ANSWERS_NANOS) {
            pendingFailed = true;
            socket.failPending(error("the server stopped before it answered"));
        }
        return phase == Phase.STARTING ? 100 : 500;
    }

    private static Phase look(MinecraftServer server) {
        if (server == null) return Phase.STARTING;
        if (!isUp(server)) return Phase.STOPPING;
        return server.isReady() ? Phase.AWAKE : Phase.STARTING;
    }

    private void awake(MinecraftServer server) {
        ServerThread thread = new ServerThread(server);
        TickMeter fresh = new TickMeter();
        game = thread;
        meter = fresh;
        backups = new Backups(server, thread, log);
        thread.post(() -> server.addTickable(() -> {
            fresh.tick(System.nanoTime());
            thread.nudge();
        }));
        List<Waiting> early = List.copyOf(waiting);
        waiting.clear();
        for (Waiting one : early) if (!one.reply.isDone()) one.task.run();
    }

    private void watch(MinecraftServer server) {
        int players = server.getPlayerCount();
        if (players != lastPlayers) {
            lastPlayers = players;
            JsonObject event = event("players");
            event.addProperty("count", players);
            socket.broadcast(event);
        }
        // En pausa (sin nadie dentro) las vueltas siguen, pero los ciclos no avanzan. En un parón no avanza nada.
        int tick = server.getTickCount();
        long round = server.getNextTickTime();
        if (players == 0 && tick == lastTick && round != lastRound) meter.paused();
        lastTick = tick;
        lastRound = round;
        game.nudge();
        backups.care(players);
    }

    /** Entre dos ciclos, como `/stop`: hay mods que se enganchan a la parada y no esperan que llegue desde otro hilo. */
    private void stop() {
        announceStop();
        if (stopRequested) return;
        stopRequested = true;
        stopAt = System.nanoTime();
        if (phase != Phase.AWAKE) return;
        stopAt += STOP_WAIT_NANOS;
        game.post(() -> server().halt(false));
    }

    private void announceStop() {
        if (stopAnnounced) return;
        stopAnnounced = true;
        socket.broadcast(event("stopping"));
    }

    private void whenAwake(ControlSocket.Reply reply, Runnable task) {
        switch (phase) {
            case AWAKE -> task.run();
            case STOPPING -> reply.send(error(Backups.STOPPING));
            case STARTING -> {
                reply.within(START_WAIT_S);
                waiting.add(new Waiting(reply, task));
            }
        }
    }

    private void onServer(ControlSocket.Reply reply, long seconds, Runnable task) {
        onServer(reply, seconds, task, error(Backups.STOPPING));
    }

    private void onServer(ControlSocket.Reply reply, long seconds, Runnable task, JsonObject ifStopping) {
        reply.within(seconds);
        game.post(() -> {
            // Al pararse, Minecraft aún atiende recados entre guardado y guardado, ya sin jugadores ni dimensiones.
            if (!isUp(server())) {
                reply.send(ifStopping);
                return;
            }
            try {
                task.run();
            } catch (Throwable t) {
                Bridge.LOG.error("Ha fallado una petición de la app", t);
                reply.send(error(t.toString()));
            }
        });
    }

    private JsonObject idleState(String name) {
        JsonObject state = ok();
        state.addProperty("state", name);
        state.addProperty("players", 0);
        state.addProperty("mods", mods);
        return state;
    }

    private void run(JsonObject request, ControlSocket.Reply reply) {
        String line = cleanLine(text(request, "line"));
        if (line.isEmpty()) {
            reply.send(error("empty command"));
            return;
        }
        boolean colors = request.get("colors") instanceof JsonPrimitive flag && flag.isBoolean() && flag.getAsBoolean();
        onServer(reply, COMMAND_WAIT_S, () -> {
            MinecraftServer server = server();
            CommandOutput output = new CommandOutput(server, colors);
            OfflineNames.prepare(server, line);
            server.getCommands().performPrefixedCommand(output.stack(), line);
            JsonObject answer = ok();
            answer.add("feedback", array(output.answer().stream()));
            reply.send(answer);
        });
    }

    private void backup(JsonObject request, ControlSocket.Reply reply) {
        String name = text(request, "name");
        if (name != null && !Backups.isLabel(name)) {
            reply.send(error("invalid backup name " + quoted(name) + " (letters, digits, - and _)"));
            return;
        }
        Integer keep = number(request, "keep");
        onServer(reply, WORLD_WAIT_S, () -> backups.backup(name, keep == null ? 0 : keep, answerWithPath(reply)));
    }

    private void export(JsonObject request, ControlSocket.Reply reply) {
        Path path = null;
        try {
            String text = text(request, "path");
            if (text != null) path = Path.of(text);
        } catch (InvalidPathException e) {
            // Se contesta como si no la hubiera.
        }
        if (path == null || !path.isAbsolute() || path.getParent() == null) {
            reply.send(error("export needs an absolute path"));
            return;
        }
        Path target = path.normalize();
        onServer(reply, WORLD_WAIT_S, () -> backups.export(target, answerWithPath(reply)));
    }

    private static Backups.Done answerWithPath(ControlSocket.Reply reply) {
        return (file, problem) -> {
            if (problem != null) {
                reply.send(error(problem));
                return;
            }
            JsonObject answer = ok();
            answer.addProperty("path", file.toString());
            reply.send(answer);
        };
    }

    // ------------------------------------------------------------------ hilo del servidor

    private JsonObject state() {
        MinecraftServer server = server();
        int chunks = 0;
        int entities = 0;
        for (ServerLevel level : server.getAllLevels()) {
            chunks += level.getChunkSource().getLoadedChunksCount();
            for (Entity _ : level.getAllEntities()) entities++;
        }
        TickMeter.Load load = meter.load(server.getTickTimesNanos(), server.tickRateManager().tickrate());
        JsonObject state = ok();
        state.addProperty("state", "awake");
        state.addProperty("players", server.getPlayerCount());
        state.addProperty("max_players", server.getMaxPlayers());
        state.addProperty("version", version);
        state.addProperty("mc_version", mcVersion);
        state.addProperty("tps", rounded(load.tps()));
        state.addProperty("mspt_ms", rounded(load.mean()));
        state.addProperty("tick_p95_ms", rounded(load.p95()));
        state.addProperty("chunks", chunks);
        state.addProperty("entities", entities);
        state.addProperty("mods", mods);
        return state;
    }

    private static void suggest(String line, ControlSocket.Reply reply) {
        ConsoleSuggestions.suggest(server(), line).whenComplete((found, failure) -> {
            Suggestions list = failure == null ? found : Suggestions.empty().join();
            int start = Math.min(list.getRange().getStart(), line.length());
            reply.send(suggestions(line.codePointCount(0, start), list.getList().stream().limit(MAX_SUGGESTIONS).map(Suggestion::getText)));
        });
    }

    private JsonObject query(String what) {
        MinecraftServer server = server();
        PlayerList players = server.getPlayerList();
        JsonElement data = switch (Objects.requireNonNullElse(what, "")) {
            case "players" -> {
                JsonArray list = new JsonArray();
                for (ServerPlayer player : players.getPlayers()) list.add(player(player, players));
                yield list;
            }
            case "ops" -> {
                JsonArray list = new JsonArray();
                sorted(players.getOps()).forEach(op -> {
                    JsonObject one = new JsonObject();
                    one.addProperty("name", op.getUser().name());
                    one.addProperty("level", op.permissions().level().id());
                    list.add(one);
                });
                yield list;
            }
            case "whitelist" -> {
                JsonObject list = new JsonObject();
                list.addProperty("enabled", server.isUsingWhitelist());
                list.add("names", array(sorted(players.getWhiteList()).map(entry -> entry.getUser().name())));
                yield list;
            }
            case "bans" -> array(sorted(players.getBans()).filter(ban -> !ban.hasExpired()).map(ban -> ban.getUser().name()));
            case "difficulty" -> new JsonPrimitive(server.overworld().getDifficulty().getSerializedName());
            case "gamerules" -> gamerules(server.getGameRules());
            default -> null;
        };
        if (data == null) return error("unknown query " + quoted(what));
        JsonObject answer = ok();
        answer.add("data", data);
        return answer;
    }

    private static JsonObject player(ServerPlayer player, PlayerList players) {
        JsonObject one = new JsonObject();
        one.addProperty("name", player.nameAndId().name());
        one.addProperty("uuid", player.getStringUUID());
        one.addProperty("ping", player.connection.latency());
        one.addProperty("dimension", player.level().dimension().identifier().toShortString());
        one.addProperty("x", rounded(player.getX()));
        one.addProperty("y", rounded(player.getY()));
        one.addProperty("z", rounded(player.getZ()));
        one.addProperty("gamemode", player.gameMode().getName());
        one.addProperty("op", players.isOp(player.nameAndId()));
        return one;
    }

    private static <V extends StoredUserEntry<NameAndId>> Stream<V> sorted(StoredUserList<NameAndId, V> list) {
        return list.getEntries().stream().filter(entry -> entry.getUser() != null)
            .sorted(Comparator.comparing(entry -> entry.getUser().name(), String.CASE_INSENSITIVE_ORDER));
    }

    private static JsonObject gamerules(GameRules rules) {
        JsonObject all = new JsonObject();
        rules.availableRules().sorted(Comparator.comparing(GameRule::id)).forEach(rule -> all.add(rule.id(), value(rules, rule)));
        return all;
    }

    private static <T> JsonPrimitive value(GameRules rules, GameRule<T> rule) {
        return switch (rules.get(rule)) {
            case Boolean flag -> new JsonPrimitive(flag);
            case Number number -> new JsonPrimitive(number);
            default -> new JsonPrimitive(rules.getAsString(rule));
        };
    }

    /** Sin tocar `server.properties`: es para apretarse un rato, por calor o de noche. */
    private JsonObject distances(JsonObject request) {
        DedicatedServer server = (DedicatedServer) server();
        PlayerList players = server.getPlayerList();
        Integer view = number(request, "view");
        Integer simulation = number(request, "simulation");
        if (view == null && simulation == null) {
            view = server.viewDistance();
            simulation = server.simulationDistance();
        } else if (isWrongDistance(view) || isWrongDistance(simulation)) {
            return error("view and simulation go from " + MIN_DISTANCE + " to " + MAX_DISTANCE);
        }
        if (view != null && view != players.getViewDistance()) players.setViewDistance(view);
        if (simulation != null && simulation != players.getSimulationDistance()) players.setSimulationDistance(simulation);
        JsonObject answer = ok();
        answer.addProperty("view", players.getViewDistance());
        answer.addProperty("simulation", players.getSimulationDistance());
        return answer;
    }

    // ------------------------------------------------------------------ piezas sueltas

    private static boolean isWrongDistance(Integer distance) {
        return distance != null && (distance < MIN_DISTANCE || distance > MAX_DISTANCE);
    }

    /** Una sola línea, sin caracteres de control. Los espacios del final se quedan: `gamerule ` pide la lista de reglas. */
    static String cleanLine(String line) {
        if (line == null) return "";
        return line.codePoints().filter(c -> !Character.isISOControl(c)).limit(MAX_LINE)
            .collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append).toString().stripLeading();
    }

    private static int tailLines(JsonObject request) {
        Integer lines = number(request, "lines");
        return lines == null || lines < 0 ? DEFAULT_TAIL : Math.min(lines, LogTap.MAX_LINES);
    }

    private static JsonObject suggestions(int start, Stream<String> list) {
        JsonObject answer = ok();
        answer.addProperty("start", start);
        answer.add("suggestions", array(list));
        return answer;
    }

    private static JsonObject event(String name) {
        JsonObject event = new JsonObject();
        event.addProperty("event", name);
        return event;
    }

    private static JsonArray array(Stream<String> texts) {
        JsonArray array = new JsonArray();
        texts.forEach(array::add);
        return array;
    }

    private static String text(JsonObject request, String key) {
        return request.get(key) instanceof JsonPrimitive value && value.isString() ? value.getAsString() : null;
    }

    private static Integer number(JsonObject request, String key) {
        return request.get(key) instanceof JsonPrimitive value && value.isNumber() ? (Integer) (int) value.getAsDouble() : null;
    }

    private static String quoted(String text) {
        return new JsonPrimitive(Objects.requireNonNullElse(text, "")).toString();
    }

    private static double rounded(double value) {
        return Double.isFinite(value) ? Math.round(value * 100) / 100.0 : 0;
    }

    /** Los que ha puesto el usuario: ni el puente, ni Fabric, ni los que vienen metidos dentro de otro. */
    private static int countMods() {
        return (int) FabricLoader.getInstance().getAllMods().stream()
            .filter(mod -> mod.getContainingMod().isEmpty() && !mod.getMetadata().getType().equals("builtin"))
            .filter(mod -> !OWN_MODS.contains(mod.getMetadata().getId()))
            .count();
    }

    private static String modVersion(String id) {
        return FabricLoader.getInstance().getModContainer(id).map(mod -> mod.getMetadata().getVersion().getFriendlyString()).orElse("?");
    }
}
