package dev.jowy05.jscraft.bridge;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.NameAndId;
import net.minecraft.server.players.PlayerList;
import net.minecraft.server.players.StoredUserEntry;
import net.minecraft.server.players.StoredUserList;
import net.minecraft.util.StringUtil;
import net.minecraft.world.level.storage.LevelResource;

/**
 * Con `online-mode=false`, poner en la lista blanca o de OP a quien aún no ha entrado no servía: Minecraft le pregunta a Mojang
 * quién es (parando el juego mientras) y apunta la cuenta de otro que se llama igual o, si no la hay, el nombre en minúsculas, que
 * es otro jugador. El motor lo apunta tal como se escribe. Esto le da a Minecraft la respuesta antes de que pregunte, y siempre: a
 * los que lleva un mes sin ver también los pregunta.
 */
final class OfflineNames {
    private static final Pattern ORDER = Pattern.compile("/?(?:minecraft:)?(op|deop|ban|pardon|whitelist +add|whitelist +remove) +(\\S{1,16})(?: .*)?");

    private OfflineNames() {
    }

    /** Antes de dar la orden [line], en el hilo del servidor. */
    static void prepare(MinecraftServer server, String line) {
        if (server.usesAuthentication()) return;
        Matcher order = ORDER.matcher(line);
        if (!order.matches()) return;
        String name = order.group(2);
        if (!StringUtil.isValidPlayerName(name) || name.startsWith("@")) return;
        PlayerList players = server.getPlayerList();
        NameAndId who = expected(server, name);
        // Para quitar a alguien, si ese no está en la lista, el que se llame igual.
        who = switch (order.group(1).replaceAll(" +", " ")) {
            case "deop" -> listed(name, players.getOps(), who);
            case "pardon" -> listed(name, players.getBans(), who);
            case "whitelist remove" -> listed(name, players.getWhiteList(), who);
            default -> who;
        };
        server.services().nameToIdCache().add(who);
    }

    private static NameAndId listed(String name, StoredUserList<NameAndId, ?> list, NameAndId expected) {
        List<NameAndId> people = list.getEntries().stream().map(StoredUserEntry::getUser).filter(Objects::nonNull).toList();
        if (people.stream().anyMatch(who -> who.id().equals(expected.id()))) return expected;
        NameAndId same = best(name, people.stream());
        return same == null ? expected : same;
    }

    /** El que se llama exactamente así; si no lo hay, uno que solo cambie en las mayúsculas. */
    static NameAndId best(String name, Stream<NameAndId> people) {
        List<NameAndId> same = people.filter(who -> who.name().equalsIgnoreCase(name)).toList();
        return same.stream().filter(who -> who.name().equals(name)).findFirst().orElse(same.isEmpty() ? null : same.getFirst());
    }

    /** Con qué identidad va a entrar: con la que ya haya jugado o, si no ha jugado, con la que sale de su nombre. */
    private static NameAndId expected(MinecraftServer server, String name) {
        // `getPlayerByName` no mira las mayúsculas, y sin cuentas puede haber dentro un «Pepe» y un «pepe».
        NameAndId inside = best(name, server.getPlayerList().getPlayers().stream().map(ServerPlayer::nameAndId));
        if (inside != null) return inside;
        Path folder = server.getWorldPath(LevelResource.PLAYER_DATA_DIR);
        List<NameAndId> known = new ArrayList<>();
        try {
            for (JsonElement entry : JsonParser.parseString(Files.readString(server.getFile("usercache.json"))).getAsJsonArray()) {
                NameAndId who = entry instanceof JsonObject object ? NameAndId.fromJson(object) : null;
                // Los que no han jugado se apuntaron desde una lista, quizá mal escritos.
                if (who != null && Files.exists(folder.resolve(who.id() + ".dat"))) known.add(who);
            }
        } catch (IOException | JsonParseException | IllegalStateException e) {
            // Sin archivo, o a medias: como si no lo conociera.
        }
        NameAndId played = best(name, known.stream());
        return played == null ? NameAndId.createOffline(name) : played;
    }
}
