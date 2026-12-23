package dev.jowy05.jscraft.bridge;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.permissions.LevelBasedPermissionSet;
import net.minecraft.util.Unit;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;

/** Quien da las órdenes de la app: recoge lo que contestan, igual que la consola remota (RCON) de Minecraft. */
final class CommandOutput implements CommandSource {
    private static final ChatFormatting[] NAMED = {
        ChatFormatting.BLACK, ChatFormatting.DARK_BLUE, ChatFormatting.DARK_GREEN, ChatFormatting.DARK_AQUA,
        ChatFormatting.DARK_RED, ChatFormatting.DARK_PURPLE, ChatFormatting.GOLD, ChatFormatting.GRAY,
        ChatFormatting.DARK_GRAY, ChatFormatting.BLUE, ChatFormatting.GREEN, ChatFormatting.AQUA,
        ChatFormatting.RED, ChatFormatting.LIGHT_PURPLE, ChatFormatting.YELLOW, ChatFormatting.WHITE
    };

    private final MinecraftServer server;
    private final boolean colors;
    private final List<String> lines = new ArrayList<>();
    private boolean answered;

    CommandOutput(MinecraftServer server, boolean colors) {
        this.server = server;
        this.colors = colors;
    }

    CommandSourceStack stack() {
        ServerLevel level = server.overworld();
        Vec3 spawn = Vec3.atLowerCornerOf(level.getRespawnData().pos());
        return new CommandSourceStack(this, spawn, Vec2.ZERO, level, LevelBasedPermissionSet.OWNER, Component.literal("Rcon"), server);
    }

    /** Lo contestado hasta ahora. Lo que llegue después (órdenes que siguen por su cuenta) va al registro. */
    synchronized List<String> answer() {
        answered = true;
        return lines;
    }

    @Override
    public synchronized void sendSystemMessage(Component message) {
        String text = colors ? coded(message) : message.getString();
        if (answered) {
            Bridge.LOG.info("Rcon: {}", text);
        } else {
            text.lines().forEach(lines::add);
        }
    }

    @Override
    public boolean acceptsSuccess() {
        return true;
    }

    @Override
    public boolean acceptsFailure() {
        return true;
    }

    @Override
    public boolean shouldInformAdmins() {
        return server.shouldRconBroadcast();
    }

    /** El texto con sus colores como códigos `§`, con la misma forma que los da el motor. */
    private static String coded(Component message) {
        StringBuilder out = new StringBuilder();
        String[] last = {""};
        message.visitWithoutResult((style, text) -> {
            String codes = codes(style);
            if (!text.isEmpty() && !codes.equals(last[0])) {
                out.append(ChatFormatting.RESET).append(codes);
                last[0] = codes;
            }
            out.append(text);
            return Optional.<Unit>empty();
        }, Style.EMPTY);
        return out.toString();
    }

    private static String codes(Style style) {
        StringBuilder out = new StringBuilder();
        TextColor color = style.getColor();
        if (color != null) out.append(code(color));
        if (style.isObfuscated()) out.append(ChatFormatting.OBFUSCATED);
        if (style.isBold()) out.append(ChatFormatting.BOLD);
        if (style.isStrikethrough()) out.append(ChatFormatting.STRIKETHROUGH);
        if (style.isUnderlined()) out.append(ChatFormatting.UNDERLINE);
        if (style.isItalic()) out.append(ChatFormatting.ITALIC);
        return out.toString();
    }

    private static String code(TextColor color) {
        for (ChatFormatting named : NAMED) {
            if (color.equals(TextColor.fromLegacyFormat(named))) return named.toString();
        }
        StringBuilder hex = new StringBuilder("§x");
        for (char digit : String.format(Locale.ROOT, "%06x", color.getValue()).toCharArray()) hex.append('§').append(digit);
        return hex.toString();
    }
}
