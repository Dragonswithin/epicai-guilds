package ai.epic.guilds.service;

import ai.epic.guilds.domain.LeaderRecord;

import ai.epic.core.api.WorldPosition;
import ai.epic.guilds.domain.GuildCatalog;
import ai.epic.guilds.domain.GuildDefinition;
import java.time.Clock;
import java.time.Instant;
import java.util.Locale;
import java.util.function.Consumer;
import org.bukkit.Location;

/**
 * Replaces a guild's leader at an operator-chosen location as one ordered, recoverable flow.
 *
 * <p>Storage first records the new leader and returns the guild's previous records; EpicAI-Core
 * then ensures the new actor. If Core cannot create it, the storage replacement is rolled back.
 * Each previous actor is then removed through Core; if one cannot be removed, the new actor is
 * removed and the previous record restored, or, when even that removal fails, the new leader is
 * kept bound and the failure reported, so no path leaves an unowned actor or a lost record. On
 * success the new actor is bound, starts roaming around the chosen anchor, and its actor id is
 * persisted. At most one spawn per guild runs at a time ({@link LeaderSpawnTracker}). Storage runs
 * through {@link LeaderStorageCoordinator}. Every Core request and success callback runs on the
 * server thread; a failure callback can run on the storage thread after the handoff closes.
 */
final class LeaderSpawnFlowCoordinator {
    private final LeaderStorageCoordinator storageCoordinator;
    private final LeaderSpawnTracker spawnTracker;
    private final LeaderRoamingController roamingController;
    private final LeaderRuntimePlatform runtimePlatform;
    private final LeaderRuntimeBindings runtimeBindings;
    private final LeaderGuiTracker guiTracker;
    private final Clock clock;

    LeaderSpawnFlowCoordinator(
            LeaderStorageCoordinator storageCoordinator,
            LeaderSpawnTracker spawnTracker,
            LeaderRoamingController roamingController,
            LeaderRuntimePlatform runtimePlatform,
            LeaderRuntimeBindings runtimeBindings,
            LeaderGuiTracker guiTracker,
            Clock clock
    ) {
        this.storageCoordinator = storageCoordinator;
        this.spawnTracker = spawnTracker;
        this.roamingController = roamingController;
        this.runtimePlatform = runtimePlatform;
        this.runtimeBindings = runtimeBindings;
        this.guiTracker = guiTracker;
        this.clock = clock;
    }

    void spawnLeaderAsync(
            String guildId,
            Location location,
            GuildCatalog catalog,
            Consumer<LeaderService.LeaderSpawnResult> afterSpawned,
            Runnable refreshMapMarkers
    ) {
        GuildDefinition guild = catalog.guild(guildId)
                .orElseThrow(() -> new IllegalArgumentException("Unknown guild " + guildId));
        String normalizedGuildId = guild.id().toLowerCase(Locale.ROOT);
        if (!beginLeaderSpawn(normalizedGuildId)) {
            afterSpawned.accept(new LeaderService.LeaderSpawnResult(
                            false,
                            -1L,
                            "leader_spawn_in_progress",
                            "A guild leader spawn is already in progress for " + guild.id() + ".",
                            null,
                            null
            ));
            return;
        }
        String worldName = location.getWorld().getName();
        WorldPosition anchor = LeaderRecordResolver.position(location);
        storageCoordinator.onMain(storageCoordinator.supplyStorage(repo -> repo.replaceLeader(
                guild.id(),
                worldName,
                anchor.worldKey(),
                anchor.x(),
                anchor.y(),
                anchor.z(),
                anchor.yaw(),
                anchor.pitch(),
                Instant.now(clock)
        )), "replace guild leader", result ->
                ensureReplacement(result, guild, anchor, afterSpawned, refreshMapMarkers, normalizedGuildId),
                throwable -> {
                    endLeaderSpawn(normalizedGuildId);
                    afterSpawned.accept(new LeaderService.LeaderSpawnResult(
                            false,
                            -1L,
                            "leader_storage_failed",
                            "Could not replace guild leader for " + guild.id() + ".",
                            null,
                            null
                    ));
                });
    }

    private void ensureReplacement(
            ai.epic.guilds.domain.LeaderReplacement replacement,
            GuildDefinition guild,
            WorldPosition anchor,
            Consumer<LeaderService.LeaderSpawnResult> afterSpawned,
            Runnable refreshMapMarkers,
            String normalizedGuildId
    ) {
        ai.epic.guilds.domain.LeaderRecord record = replacement.leader();
        LeaderRuntimePlatform.Registration registration = runtimePlatform.ensure(
                record,
                guild,
                anchor,
                guiTracker.hasActiveViewers(guild.id())
        );
        if (!registration.success()) {
            storageCoordinator.onMain(
                    storageCoordinator.runStorage(repo -> repo.rollbackLeaderReplacement(record.id(), replacement.previousLeaders())),
                    "roll back failed EpicAI-Core guild leader registration",
                    ignored -> {
                        endLeaderSpawn(normalizedGuildId);
                        afterSpawned.accept(new LeaderService.LeaderSpawnResult(
                                false,
                                -1L,
                                registration.code(),
                                "EpicAI-Core could not create the guild leader: " + registration.message(),
                                null,
                                null
                        ));
                    },
                    throwable -> {
                        endLeaderSpawn(normalizedGuildId);
                        afterSpawned.accept(new LeaderService.LeaderSpawnResult(
                                false,
                                -1L,
                                "leader_rollback_failed",
                                "EpicAI-Core registration and leader-record rollback both failed.",
                                null,
                                null
                        ));
                    }
            );
            return;
        }

        for (ai.epic.guilds.domain.LeaderRecord previous : replacement.previousLeaders()) {
            java.util.Optional<LeaderRuntimePlatform.Binding> previousBinding = runtimePlatform.binding(previous);
            LeaderRuntimePlatform.Operation removed = runtimePlatform.remove(previous);
            if (!removed.success()) {
                storageCoordinator.logFailure(
                        "remove previous EpicAI-Core guild leader #" + previous.id(),
                        new IllegalStateException(removed.code() + " - " + removed.message()
                                + "; owner=" + GuildsCoreContract.ownerKey(previous.id()))
                );
                abortReplacementAfterCleanupFailure(
                        replacement,
                        previous,
                        previousBinding.orElse(null),
                        registration.binding(),
                        normalizedGuildId,
                        afterSpawned,
                        refreshMapMarkers,
                        removed
                );
                return;
            }
            roamingController.remove(previous.id());
            runtimeBindings.remove(previous.id());
        }

        LeaderRuntimePlatform.Binding binding = registration.binding();
        runtimeBindings.bind(record, binding);
        roamingController.register(record.id(), binding.actorId(), anchor);
        roamingController.setHeld(record.id(), guiTracker.hasActiveViewers(guild.id()));
        storageCoordinator.onMain(
                storageCoordinator.runStorage(repo -> repo.updateLeaderRuntimeBinding(record.id(), binding.actorId(), null)),
                "persist EpicAI-Core guild leader binding",
                ignored -> {
                    refreshMapMarkers.run();
                    endLeaderSpawn(normalizedGuildId);
                    afterSpawned.accept(new LeaderService.LeaderSpawnResult(
                            true,
                            record.id(),
                            "ok",
                            "Spawned guild leader through EpicAI-Core.",
                            binding.actorId(),
                            null,
                            replacement.previousLeaders().stream().map(LeaderRecord::id).toList()
                    ));
                },
                throwable -> {
                    endLeaderSpawn(normalizedGuildId);
                    afterSpawned.accept(new LeaderService.LeaderSpawnResult(
                            false,
                            record.id(),
                            "leader_binding_storage_failed",
                            "EpicAI-Core created the leader, but EpicAI Guilds could not persist its actor id.",
                            binding.actorId(),
                            null
                    ));
                }
        );
    }

    private void abortReplacementAfterCleanupFailure(
            ai.epic.guilds.domain.LeaderReplacement replacement,
            ai.epic.guilds.domain.LeaderRecord previous,
            LeaderRuntimePlatform.Binding previousBinding,
            LeaderRuntimePlatform.Binding replacementBinding,
            String normalizedGuildId,
            Consumer<LeaderService.LeaderSpawnResult> afterSpawned,
            Runnable refreshMapMarkers,
            LeaderRuntimePlatform.Operation cleanupFailure
    ) {
        LeaderRuntimePlatform.Operation removedReplacement = runtimePlatform.remove(replacement.leader());
        if (!removedReplacement.success()) {
            storageCoordinator.logFailure(
                    "roll back newly ensured EpicAI-Core guild leader #" + replacement.leader().id(),
                    new IllegalStateException(removedReplacement.code() + " - " + removedReplacement.message()
                            + "; previous-owner=" + GuildsCoreContract.ownerKey(previous.id())
                            + "; replacement-owner=" + GuildsCoreContract.ownerKey(replacement.leader().id()))
            );
            runtimeBindings.bind(replacement.leader(), replacementBinding);
            storageCoordinator.onMain(
                    storageCoordinator.runStorage(repo -> repo.updateLeaderRuntimeBinding(
                            replacement.leader().id(), replacementBinding.actorId(), null)),
                    "persist replacement binding with previous cleanup pending",
                    ignored -> {
                        refreshMapMarkers.run();
                        endLeaderSpawn(normalizedGuildId);
                        afterSpawned.accept(new LeaderService.LeaderSpawnResult(
                                false,
                                replacement.leader().id(),
                                "previous_leader_cleanup_pending",
                                "EpicAI-Core created the replacement, but the previous owner could not be removed;"
                                        + " inspect server logs before retrying.",
                                replacementBinding.actorId(),
                                null
                        ));
                    },
                    throwable -> {
                        endLeaderSpawn(normalizedGuildId);
                        afterSpawned.accept(new LeaderService.LeaderSpawnResult(
                                false, replacement.leader().id(), "leader_binding_storage_failed",
                                "Previous cleanup and replacement binding persistence both failed.",
                                replacementBinding.actorId(), null));
                    }
            );
            return;
        }

        storageCoordinator.onMain(
                storageCoordinator.runStorage(repo -> repo.rollbackLeaderReplacement(
                        replacement.leader().id(), replacement.previousLeaders())),
                "restore previous leader after EpicAI-Core cleanup failure",
                ignored -> {
                    runtimeBindings.remove(replacement.leader().id());
                    if (previousBinding != null) {
                        runtimeBindings.bind(previous, previousBinding);
                    }
                    refreshMapMarkers.run();
                    endLeaderSpawn(normalizedGuildId);
                    afterSpawned.accept(new LeaderService.LeaderSpawnResult(
                            false,
                            previous.id(),
                            cleanupFailure.code(),
                            "Kept the previous guild leader because EpicAI-Core could not remove its actor: "
                                    + cleanupFailure.message(),
                            previous.epicAiAgentId(),
                            null
                    ));
                },
                throwable -> {
                    endLeaderSpawn(normalizedGuildId);
                    afterSpawned.accept(new LeaderService.LeaderSpawnResult(
                            false, replacement.leader().id(), "leader_rollback_failed",
                            "Could not restore the previous leader record after EpicAI-Core cleanup failed.",
                            null, null));
                }
        );
    }

    private boolean beginLeaderSpawn(String guildId) {
        return spawnTracker.begin(guildId);
    }

    private void endLeaderSpawn(String guildId) {
        spawnTracker.end(guildId);
    }
}
