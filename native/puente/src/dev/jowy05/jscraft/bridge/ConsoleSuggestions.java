package dev.jowy05.jscraft.bridge;

import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.Predicate;
import java.util.stream.Stream;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.suggestions.SuggestionContext;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.permissions.PermissionSet;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.flag.FeatureFlagSet;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

/** Minecraft solo sugiere a jugadores: esto es lo mismo para quien escribe desde la consola de la app. */
final class ConsoleSuggestions implements SuggestionContext {
    private final CommandSourceStack source;
    private final MinecraftServer server;
    private final HolderLookup.Provider lookups;

    private ConsoleSuggestions(CommandSourceStack source) {
        this.source = source;
        this.server = source.getServer();
        this.lookups = server.reloadableRegistries().lookup().filterFeatures(source.enabledFeatures());
    }

    /** Cómo puede seguir [line]. En el hilo del servidor. */
    static CompletableFuture<Suggestions> suggest(MinecraftServer server, String line) {
        StringReader reader = new StringReader(line);
        if (line.startsWith("/")) reader.skip();
        ConsoleSuggestions console = new ConsoleSuggestions(new CommandOutput(server, false).stack());
        return server.getCommands().suggestionBox().parse(reader, console).computeSuggestions();
    }

    @Override
    public PermissionSet permissions() {
        return source.permissions();
    }

    @Override
    public FeatureFlagSet enabledFeatures() {
        return source.enabledFeatures();
    }

    @Override
    public MinecraftServer server() {
        return server;
    }

    @Override
    public Level level() {
        return source.getLevel();
    }

    @Override
    public Vec3 position() {
        return source.getPosition();
    }

    @Override
    public Entity entity() {
        return null;
    }

    @Override
    public Collection<String> onlinePlayerNames() {
        return List.of(server.getPlayerNames());
    }

    @Override
    public Collection<String> allTeams() {
        return server.getScoreboard().getTeamNames();
    }

    @Override
    public Set<ResourceKey<Level>> levels() {
        return server.levelKeys();
    }

    @Override
    public Stream<Identifier> availableSounds() {
        return BuiltInRegistries.SOUND_EVENT.stream().map(SoundEvent::location);
    }

    @Override
    public Stream<Identifier> availablePostEffects() {
        return Stream.empty();
    }

    @Override
    public HolderLookup.Provider holderLookups() {
        return lookups;
    }

    @Override
    public CompletableFuture<Suggestions> suggestObjectiveNames(CommandContext<?> context, SuggestionsBuilder builder) {
        return SuggestionContext.suggest(server.getScoreboard().getObjectiveNames(), builder);
    }

    @Override
    public CompletableFuture<Suggestions> customSuggestion(CommandContext<?> context) {
        return Suggestions.empty();
    }

    @Override
    public <E> CompletableFuture<Suggestions> suggestRegistryElements(
        CommandContext<?> context, ResourceKey<? extends Registry<? extends E>> key, ElementSuggestionType elements,
        SuggestionsBuilder builder, Predicate<E> filter
    ) {
        return lookups.lookup(key).map(registry -> {
            this.<E>suggestRegistryElements(registry, elements, builder, filter);
            return builder.buildFuture();
        }).orElseGet(Suggestions::empty);
    }
}
