package ai.epic.guilds.service;

import ai.epic.core.api.WorldPosition;
import ai.epic.guilds.domain.GuildCatalog;
import ai.epic.guilds.domain.GuildDefinition;
import ai.epic.guilds.domain.LeaderRecord;
import ai.epic.guilds.storage.GuildRepository;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.logging.Logger;

/**
 * Reconciles stored guild-leader records with EpicAI-Core after enable, reload or an API restore.
 *
 * <p>For each guild only the newest record is current. A superseded record's actor is removed
 * from Core first and its record deleted only once Core confirms the removal, so a failed removal
 * leaves the record for the next pass rather than an orphan actor. Each current record is then
 * ensured in Core ({@link LeaderRuntimePlatform#ensure} returns the existing actor or creates one
 * near the anchor, and applies the guild's presentation and loadout), bound in
 * {@link LeaderRuntimeBindings}, registered with {@link LeaderRoamingController}, and its actor id
 * persisted. Ensure is idempotent per owner key, so running this again never duplicates a
 * leader. A record whose world is not loaded, whose guild is no longer configured, or whose
 * ensure fails is reported unchanged. A leader whose removal began after its record was read is left
 * out, so that it does not come back. An unbound existing owner waits for its own Core rebound.
 * A retry rechecks the durable row and updates the existing actor only. Configuration, full restore
 * and shutdown invalidate older storage callbacks before they can change live state.
 *
 * <p>Storage reads and writes go through {@link LeaderStorageCoordinator}, and {@link LeaderRoster}
 * takes over what they read and wrote; Core requests run on the server thread where the storage
 * result is adopted.
 */
final class LeaderRestoreCoordinator {
    private final Logger logger;
    private final LeaderRoamingController roamingController;
    private final Function<LeaderRecord, Optional<WorldPosition>> anchorFor;
    private final LeaderRuntimePlatform runtimePlatform;
    private final LeaderRuntimeBindings runtimeBindings;
    private final LeaderGuiTracker guiTracker;
    private final LeaderRoster roster;
    private final Map<UUID, LeaderRecord> waiting = new HashMap<>();
    private long generation;

    void invalidate() {
        generation++;
        waiting.clear();
    }

    LeaderRestoreCoordinator(
            Logger logger,
            LeaderRoamingController roamingController,
            Function<LeaderRecord, Optional<WorldPosition>> anchorFor,
            LeaderRuntimePlatform runtimePlatform,
            LeaderRuntimeBindings runtimeBindings,
            LeaderGuiTracker guiTracker,
            LeaderRoster roster
    ) {
        this.logger = logger;
        this.roamingController = roamingController;
        this.anchorFor = anchorFor;
        this.runtimePlatform = runtimePlatform;
        this.runtimeBindings = runtimeBindings;
        this.guiTracker = guiTracker;
        this.roster = roster;
    }

    void restoreLeaders(
            GuildCatalog catalog,
            LeaderStorageCoordinator storageCoordinator,
            boolean missingOnly,
            Runnable superseded,
            Consumer<List<LeaderRecord>> afterRestored
    ) {
        if (!missingOnly) {
            invalidate();
        }
        long requested = generation;
        Consumer<Long> deleteLeader = id -> storageCoordinator.onMain(
                storageCoordinator.runStorage(repo -> repo.deleteLeader(id)), "delete superseded guild leader",
                ignored -> roster.deleted(id));
        BiConsumer<Long, LeaderRuntimePlatform.Binding> persistBinding = (id, binding) -> storageCoordinator
                .runStorage(repo -> repo.updateLeaderRuntimeBinding(id, binding.actorId(), null));
        storageCoordinator.onMain(storageCoordinator.supplyStorage(GuildRepository::leaders), "restore guild leaders",
                leaders -> {
                    roster.read(leaders);
                    if (requested == generation) {
                        List<LeaderRecord> restored = restore(leaders, catalog, missingOnly, deleteLeader, persistBinding);
                        restored.forEach(roster::stored);
                        afterRestored.accept(restored);
                    } else {
                        superseded.run();
                    }
                });
    }

    List<LeaderRecord> restore(
            List<LeaderRecord> leaders,
            GuildCatalog catalog,
            boolean missingOnly,
            Consumer<Long> deleteLeader,
            BiConsumer<Long, LeaderRuntimePlatform.Binding> persistBinding
    ) {
        if (!missingOnly) {
            roamingController.clear();
            runtimeBindings.clear();
        }
        Map<String, LeaderRecord> latestByGuild = LeaderRecordResolver.latestLeadersByGuild(leaders);
        for (LeaderRecord leader : leaders) {
            LeaderRecord latest = latestByGuild.get(leader.guildId());
            if (latest == null || latest.id() == leader.id()) {
                continue;
            }
            LeaderRuntimePlatform.Operation removed = runtimePlatform.remove(leader);
            if (!removed.success()) {
                // Keep the record while Core still holds its actor; the next restore retries.
                logger.warning("EpicAI-Core could not remove superseded guild leader #" + leader.id()
                        + ": " + removed.code() + " - " + removed.message());
                continue;
            }
            deleteLeader.accept(leader.id());
        }
        List<LeaderRecord> restored = new ArrayList<>();
        for (LeaderRecord record : latestByGuild.values()) {
            if (roster.underWay(record.guildId()).filter(LeaderRoster.Work.REMOVING::equals).isPresent()) {
                continue;
            }
            if (missingOnly && runtimeBindings.byLeaderId(record.id()).isPresent()) {
                restored.add(record);
            } else {
                restored.add(restore(record, catalog, persistBinding, null));
            }
        }
        return List.copyOf(restored);
    }

    private LeaderRecord restore(
            LeaderRecord record,
            GuildCatalog catalog,
            BiConsumer<Long, LeaderRuntimePlatform.Binding> persistBinding,
            LeaderRuntimePlatform.Binding rebound
    ) {
        GuildDefinition guild = catalog.guild(record.guildId()).orElse(null);
        if (guild == null) {
            logger.warning("Skipping guild leader #" + record.id() + " because guild " + record.guildId()
                    + " is not configured");
            return record;
        }
        Optional<WorldPosition> anchor = anchorFor.apply(record);
        if (anchor.isEmpty()) {
            logger.warning("Skipping guild leader #" + record.id() + " because world " + record.worldName()
                    + " is not loaded");
            return record;
        }
        boolean held = guiTracker.hasActiveViewers(record.guildId());
        LeaderRuntimePlatform.Registration registration;
        if (rebound == null) {
            registration = runtimePlatform.ensure(record, guild, anchor.get(), held);
        } else {
            LeaderRuntimePlatform.Operation refreshed = runtimePlatform.update(record, guild, held);
            registration = new LeaderRuntimePlatform.Registration(refreshed.success(), refreshed.code(),
                    refreshed.message(), rebound);
        }
        if (!registration.success()) {
            if (registration.code().equals("mannequin_unbound")) {
                runtimePlatform.binding(record).ifPresent(binding -> waiting.put(binding.actorId(), record));
            }
            logger.warning("EpicAI-Core could not restore guild leader #" + record.id()
                    + ": " + registration.code() + " - " + registration.message());
            return record;
        }
        LeaderRuntimePlatform.Binding binding = registration.binding();
        waiting.remove(binding.actorId());
        runtimeBindings.bind(record, binding);
        roamingController.register(record.id(), binding.actorId(), anchor.get());
        roamingController.setHeld(record.id(), held);
        if (!binding.actorId().equals(record.epicAiAgentId()) || record.entityUuid() != null) {
            persistBinding.accept(record.id(), binding);
        }
        return withBinding(record, binding);
    }

    void rebound(UUID actor, GuildCatalog catalog, LeaderStorageCoordinator storage) {
        rebound(actor, catalog, (id, adopted) -> storage.onMain(storage.supplyStorage(repo -> repo.leader(id)),
                "rebind guild leader", adopted), (id, binding) -> storage.runStorage(repo ->
                        repo.updateLeaderRuntimeBinding(id, binding.actorId(), null)));
    }

    void rebound(UUID actor, GuildCatalog catalog, BiConsumer<Long, Consumer<LeaderRecord>> readCurrent,
            BiConsumer<Long, LeaderRuntimePlatform.Binding> persistBinding) {
        LeaderRecord pending = waiting.get(actor);
        if (pending == null) {
            return;
        }
        long requested = generation;
        readCurrent.accept(pending.id(), current ->
                finishRebound(actor, pending, requested, current, catalog, persistBinding));
    }

    private void finishRebound(UUID actor, LeaderRecord pending, long requested, LeaderRecord current,
            GuildCatalog catalog, BiConsumer<Long, LeaderRuntimePlatform.Binding> persistBinding) {
        if (requested != generation || waiting.get(actor) != pending) {
            return;
        }
        waiting.remove(actor);
        if (current == null || !current.guildId().equals(pending.guildId())
                || runtimeBindings.byGuild(current.guildId()).filter(state -> state.record().id() != current.id()).isPresent()) {
            return;
        }
        runtimePlatform.binding(current).filter(binding -> binding.actorId().equals(actor))
                .ifPresent(binding -> roster.stored(restore(current, catalog, persistBinding, binding)));
    }

    static LeaderRecord withBinding(LeaderRecord record, LeaderRuntimePlatform.Binding binding) {
        return new LeaderRecord(
                record.id(),
                record.guildId(),
                record.worldName(),
                record.worldKey(),
                record.x(),
                record.y(),
                record.z(),
                record.yaw(),
                record.pitch(),
                binding.actorId(),
                null,
                record.createdAt()
        );
    }
}
