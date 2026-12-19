package ai.epic.guilds.service;

import ai.epic.guilds.api.GuildApiCallback;
import ai.epic.guilds.api.GuildApiResponse;
import ai.epic.guilds.domain.GuildCatalog;
import ai.epic.guilds.domain.GuildDefinition;
import org.bukkit.Bukkit;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.plugin.java.JavaPlugin;
import java.util.UUID;

/**
 * Shared checks and completion for {@link BukkitEpicAiGuildsApi}: input validation, cancellable
 * events, trusted-call logging, and answering {@link GuildApiCallback}s on the server thread. When
 * shutdown has ended {@link MainThreadHandoff}, a completion answers on the calling thread and an
 * operation that never started answers {@code shutting_down}. {@link GuildApiCallback} states what
 * that means for callers, including the one case that gets no answer.
 */
final class BukkitEpicAiGuildsApiCoordinator {
    private final JavaPlugin plugin;
    private final GuildService guildService;
    private final MainThreadHandoff mainThread;

    BukkitEpicAiGuildsApiCoordinator(JavaPlugin plugin, GuildService guildService) {
        this.plugin = plugin;
        this.guildService = guildService;
        this.mainThread = guildService == null ? MainThreadHandoff.forPlugin(plugin) : guildService.mainThreadHandoff();
    }

    <T> void complete(GuildApiCallback<T> callback, GuildApiResponse<T> response) {
        if (callback == null) {
            return;
        }
        Runnable answer = () -> callback.complete(response);
        mainThread.executeOrElse(answer, answer);
    }

    /** Starts an API operation on the server thread, or answers {@code shutting_down} if it is too late. */
    void runMain(GuildApiCallback<?> callback, Runnable action) {
        mainThread.executeOrElse(action, () -> complete(
                callback,
                GuildApiResponse.fail("shutting_down", "EpicAI Guilds is shutting down.")
        ));
    }

    boolean validSource(String source, GuildApiCallback<?> callback) {
        if (source != null && !source.isBlank()) {
            return true;
        }
        complete(callback, GuildApiResponse.fail("invalid_source", "Trusted API mutations require a non-blank source."));
        return false;
    }

    boolean validPlayer(org.bukkit.entity.Player player, GuildApiCallback<?> callback) {
        if (player != null) {
            return true;
        }
        complete(callback, GuildApiResponse.fail("invalid_player", "Player cannot be null."));
        return false;
    }

    boolean validOperationId(UUID operationId, GuildApiCallback<?> callback) {
        if (operationId != null) {
            return true;
        }
        complete(callback, GuildApiResponse.fail(
                "invalid_operation_id", "Trusted API mutations require an operation ID."));
        return false;
    }

    boolean cancelled(Event event, GuildApiCallback<?> callback) {
        Bukkit.getPluginManager().callEvent(event);
        if (event instanceof Cancellable cancellable && cancellable.isCancelled()) {
            complete(callback, GuildApiResponse.fail("cancelled", "Operation was cancelled by an event listener."));
            return true;
        }
        return false;
    }

    void emit(Event event) {
        Bukkit.getPluginManager().callEvent(event);
    }

    GuildDefinition guildDefinition(String guildId) {
        GuildCatalog catalog = guildService.catalog();
        if (catalog == null) {
            return null;
        }
        return catalog.guild(guildId).orElse(null);
    }

    void logTrusted(String operation, String source) {
        plugin.getLogger().info("Trusted EpicAI Guilds API operation from " + source + ": " + operation);
    }
}
