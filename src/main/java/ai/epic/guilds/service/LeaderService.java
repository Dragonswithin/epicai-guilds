package ai.epic.guilds.service;

import ai.epic.guilds.config.MessageService;
import ai.epic.guilds.domain.GuildCatalog;
import ai.epic.guilds.domain.LeaderRecord;
import ai.epic.guilds.api.GuildLeaderSnapshot;
import ai.epic.guilds.api.event.GuildLeaderChangeEvent;
import ai.epic.guilds.storage.AsyncGuildRepository;
import ai.epic.guilds.storage.GuildRepository;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.logging.Level;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

/**
 * The guild-leader facade used by commands, the public API, listeners and the plugin lifecycle.
 *
 * <p>Guild leaders are EpicAI-Core actors; this service decides what they are and do: one leader
 * per guild at an operator-chosen anchor, idle roaming around it, holding still and facing a
 * player who has the guild menu open, and opening that menu when a player uses the leader. Every
 * physical effect is a request through {@link LeaderRuntimePlatform}, never a direct Paper entity
 * change. {@link #startRuntime} starts the roaming timer and subscribes to Core's player-use
 * events; {@link #stopRuntime} stops both and clears in-memory state, leaving Core's actors in
 * place for the next restore. Spawn, removal and restore are asynchronous over storage and report
 * through callbacks on the server thread, emitting {@link GuildLeaderChangeEvent} after success. A
 * failure callback can run on the storage thread once shutdown has closed
 * {@link MainThreadHandoff}. {@link #roster} is what the server thread knows meanwhile. Every method
 * belongs to the server thread.
 */
public final class LeaderService {
    private final JavaPlugin plugin;
    private final LeaderServiceContext context;
    private BiConsumer<Player, String> leaderUseHandler = (player, guildId) -> {
    };
    private BukkitTask roamingTask;
    private AutoCloseable useSubscription;

    public LeaderService(JavaPlugin plugin, GuildRepository repository, MessageService messages, Clock clock) {
        this(plugin, repository, null, MainThreadHandoff.forPlugin(plugin), messages, clock);
    }

    public LeaderService(
            JavaPlugin plugin,
            GuildRepository repository,
            AsyncGuildRepository asyncRepository,
            MainThreadHandoff mainThread,
            MessageService messages,
            Clock clock
    ) {
        this(plugin, LeaderServiceContext.create(plugin, repository, asyncRepository, mainThread, clock));
    }

    LeaderService(JavaPlugin plugin, LeaderServiceContext context) {
        this.plugin = plugin;
        this.context = context;
    }

    public void setCatalog(GuildCatalog catalog) {
        context.restoreCoordinator.invalidate();
        context.setCatalog(catalog);
    }

    public void setMapMarkerService(GuildMapMarkerService mapMarkerService) {
        context.setMapMarkerService(mapMarkerService);
    }

    /** Sets what happens when a player uses (right-clicks) a guild's leader: normally the guild menu opens. */
    public void setLeaderUseHandler(BiConsumer<Player, String> handler) {
        this.leaderUseHandler = handler == null ? (player, guildId) -> {
        } : handler;
    }

    /** Starts roaming legs and Core's player-use subscription; idempotent. */
    public void startRuntime() {
        if (roamingTask == null) {
            roamingTask = plugin.getServer().getScheduler().runTaskTimer(
                    plugin, context.roamingController::tick, 40L, LeaderRoamingController.TICK_INTERVAL_TICKS);
        }
        if (useSubscription == null) {
            useSubscription = context.runtimePlatform.subscribe(this::onLeaderUsed, actor ->
                    context.restoreCoordinator.rebound(actor, context.displayCoordinator.catalog(), context.storageCoordinator));
        }
    }

    /** Stops roaming and the subscription and clears in-memory leader state; Core keeps the actors. */
    public void stopRuntime() {
        if (roamingTask != null) {
            roamingTask.cancel();
            roamingTask = null;
        }
        if (useSubscription != null) {
            try {
                useSubscription.close();
            } catch (Exception ex) {
                plugin.getLogger().log(Level.WARNING, "Could not close the EpicAI-Core interaction subscription", ex);
            }
            useSubscription = null;
        }
        context.restoreCoordinator.invalidate();
        context.lifecycleCoordinator.clear();
    }

    private void onLeaderUsed(java.util.UUID actorId, java.util.UUID playerId) {
        context.runtimeBindings.byActor(actorId).ifPresent(state -> {
            Player player = plugin.getServer().getPlayer(playerId);
            if (player != null) {
                leaderUseHandler.accept(player, state.record().guildId());
            }
        });
    }

    public void spawnLeaderAsync(String guildId, Location location, Consumer<LeaderSpawnResult> afterSpawned) {
        spawnLeaderAsync(guildId, location, "internal", afterSpawned);
    }

    public void spawnLeaderAsync(String guildId, Location location, String source, Consumer<LeaderSpawnResult> afterSpawned) {
        context.spawnFlowCoordinator.spawnLeaderAsync(
                guildId,
                location,
                context.displayCoordinator.catalog(),
                result -> {
                    if (result.success()) {
                        emitLeaderChange(
                                result.id(), guildId, location, GuildLeaderChangeEvent.Action.SPAWN,
                                source, result.epicAiAgentId());
                    }
                    afterSpawned.accept(result);
                },
                context::refreshMapMarkers
        );
    }

    public void removeLeaderDetailedAsync(long id, Consumer<LeaderRemovalResult> afterRemoved) {
        removeLeaderDetailedAsync(id, "internal", afterRemoved);
    }

    public void removeLeaderDetailedAsync(long id, String source, Consumer<LeaderRemovalResult> afterRemoved) {
        context.queryCoordinator.removeLeader(id, result -> {
            if (result.success() && result.record() != null) {
                LeaderRecord record = result.record();
                emitLeaderChange(
                        record.id(), record.guildId(), location(record), GuildLeaderChangeEvent.Action.REMOVE,
                        source, record.epicAiAgentId());
            }
            afterRemoved.accept(result);
        }, context::refreshMapMarkers);
    }

    public void leadersAsync(Consumer<List<LeaderRecord>> afterLoaded) {
        context.queryCoordinator.loadLeaders(afterLoaded);
    }

    /** The stored leaders and what is being done to them, for a decision that cannot wait for storage. */
    public LeaderRoster roster() {
        return context.roster;
    }

    /**
     * How each guild's leader stands now. It only looks: no body appears, moves or changes. Server
     * thread.
     *
     * @param records the stored leader records, as {@link #leadersAsync} and storage give them
     * @return the standing of each guild's current leader by guild ID; a guild without a record is absent
     */
    public Map<String, LeaderStanding> standings(List<LeaderRecord> records) {
        return context.queryCoordinator.standings(records);
    }

    public void restoreLeaders() {
        restoreLeaders("internal", ignored -> {
        });
    }

    public void restoreLeaders(Consumer<List<LeaderRecord>> afterRestored) {
        restoreLeaders("internal", afterRestored);
    }

    /**
     * Reconciles every stored leader with EpicAI-Core (see {@link LeaderRestoreCoordinator}); safe to
     * repeat because Core's ensure is idempotent per leader.
     */
    public void restoreLeaders(String source, Consumer<List<LeaderRecord>> afterRestored) {
        restoreLeaders(source, false, afterRestored);
    }

    /** Retries missing startup registrations while preserving live leaders' walks, viewers and other bindings. */
    public void retryStartupLeaders() {
        restoreLeaders("startup-retry", true, ignored -> {});
    }

    private void restoreLeaders(String source, boolean missingOnly, Consumer<List<LeaderRecord>> afterRestored) {
        context.restoreCoordinator.restoreLeaders(
                context.displayCoordinator.catalog(),
                context.storageCoordinator,
                missingOnly,
                () -> afterRestored.accept(List.of()),
                leaders -> {
                    context.refreshMapMarkers(leaders);
                    leaders.forEach(record -> emitLeaderChange(
                            record.id(),
                            record.guildId(),
                            location(record),
                            GuildLeaderChangeEvent.Action.RESTORE,
                            source,
                            record.epicAiAgentId()
                    ));
                    afterRestored.accept(leaders);
                }
        );
    }

    private Location location(LeaderRecord record) {
        return new Location(
                plugin.getServer().getWorld(record.worldName()),
                record.x(), record.y(), record.z(), record.yaw(), record.pitch());
    }

    private void emitLeaderChange(long id, String guildId, Location location, GuildLeaderChangeEvent.Action action,
            String source, java.util.UUID epicAiAgentId) {
        plugin.getServer().getPluginManager().callEvent(new GuildLeaderChangeEvent(
                id,
                guildId,
                location,
                action,
                GuildLeaderChangeEvent.Phase.AFTER,
                source == null || source.isBlank() ? "internal" : source,
                GuildLeaderSnapshot.runtimeOwnerKey(id),
                epicAiAgentId
        ));
    }

    public void refreshMapMarkers() {
        context.refreshMapMarkers();
    }

    private void refreshMapMarkers(List<LeaderRecord> leaders) {
        context.refreshMapMarkers(leaders);
    }

    public void trackGuildGuiOpen(Player player, String guildId) {
        context.guiCoordinator.trackGuildGuiOpen(player, guildId);
    }

    public void trackGuildGuiClosed(Player player, String guildId) {
        context.guiCoordinator.trackGuildGuiClosed(player, guildId);
    }

    public void clearGuildGuiViewer(Player player) {
        context.guiCoordinator.clearGuildGuiViewer(player);
    }

    public record LeaderSpawnResult(boolean success, long id, String code, String message,
            java.util.UUID epicAiAgentId, java.util.UUID entityUuid, List<Long> replacedLeaderIds) {
        public LeaderSpawnResult {
            replacedLeaderIds = List.copyOf(replacedLeaderIds);
        }

        public LeaderSpawnResult(boolean success, long id, String code, String message,
                java.util.UUID epicAiAgentId, java.util.UUID entityUuid) {
            this(success, id, code, message, epicAiAgentId, entityUuid, List.of());
        }
    }

    public record LeaderRemovalResult(boolean success, LeaderRecord record, String code, String message) {
        // callback payload for ownership-safe removal
    }

}
