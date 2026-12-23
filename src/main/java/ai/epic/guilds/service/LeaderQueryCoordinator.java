package ai.epic.guilds.service;

import ai.epic.guilds.domain.LeaderRecord;
import ai.epic.guilds.storage.GuildRepository;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Leader-record reads, how the recorded leaders stand now, and the operator's leader removal.
 *
 * <p>Removal asks EpicAI-Core to remove the record's actor first and deletes the stored record
 * only after Core confirms, so a refused removal keeps both and reports Core's code. A leader that
 * {@link LeaderRoster} knows is removed from Core at once, and any other is loaded first. While the
 * guild's leader is still being placed or removed, the removal is refused. Loading and deleting run
 * through {@link LeaderStorageCoordinator}; Core requests and callbacks run on the server thread.
 * {@link #standings} compares records the caller has loaded with Core and the runtime bindings, and
 * changes neither.
 */
final class LeaderQueryCoordinator {
    private final LeaderStorageCoordinator storageCoordinator;
    private final LeaderRoster roster;
    private final LeaderRoamingController roamingController;
    private final LeaderRuntimePlatform runtimePlatform;
    private final LeaderRuntimeBindings runtimeBindings;

    LeaderQueryCoordinator(
            LeaderStorageCoordinator storageCoordinator,
            LeaderRoster roster,
            LeaderRoamingController roamingController,
            LeaderRuntimePlatform runtimePlatform,
            LeaderRuntimeBindings runtimeBindings
    ) {
        this.storageCoordinator = storageCoordinator;
        this.roster = roster;
        this.roamingController = roamingController;
        this.runtimePlatform = runtimePlatform;
        this.runtimeBindings = runtimeBindings;
    }

    void removeLeader(long id, Consumer<LeaderService.LeaderRemovalResult> afterRemoved, Runnable refreshMapMarkers) {
        LeaderRecord known = roster.leader(id).orElse(null);
        if (known != null) {
            removeLeader(known, afterRemoved, refreshMapMarkers);
            return;
        }
        storageCoordinator.onMain(storageCoordinator.supplyStorage(repo -> repo.leader(id)), "load guild leader", record -> {
            if (record == null) {
                afterRemoved.accept(new LeaderService.LeaderRemovalResult(
                        false, null, "leader_not_found", "Guild leader was not found."));
                return;
            }
            removeLeader(record, afterRemoved, refreshMapMarkers);
        });
    }

    private void removeLeader(LeaderRecord record, Consumer<LeaderService.LeaderRemovalResult> afterRemoved,
            Runnable refreshMapMarkers) {
        String guildId = record.guildId();
        LeaderRoster.Work first = roster.begin(guildId, LeaderRoster.Work.REMOVING);
        if (first != null) {
            afterRemoved.accept(new LeaderService.LeaderRemovalResult(
                    false, record, first.refusalCode(), first.refusal(guildId)));
            return;
        }
        LeaderRuntimePlatform.Operation removed = runtimePlatform.remove(record);
        if (!removed.success()) {
            roster.end(guildId);
            afterRemoved.accept(new LeaderService.LeaderRemovalResult(
                    false, record, removed.code(), removed.message()));
            return;
        }
        roamingController.remove(record.id());
        runtimeBindings.remove(record.id());
        storageCoordinator.onMain(
                storageCoordinator.runStorage(repo -> repo.deleteLeader(record.id())),
                "delete guild leader",
                ignored -> {
                    roster.deleted(record.id());
                    roster.end(guildId);
                    refreshMapMarkers.run();
                    afterRemoved.accept(new LeaderService.LeaderRemovalResult(
                            true, record, "ok", "Removed guild leader."));
                },
                throwable -> {
                    roster.end(guildId);
                    afterRemoved.accept(new LeaderService.LeaderRemovalResult(
                            false, record, "leader_storage_failed", "Could not delete guild leader record."));
                }
        );
    }

    Map<String, LeaderStanding> standings(List<LeaderRecord> records) {
        Map<String, LeaderStanding> standings = new HashMap<>();
        LeaderRecordResolver.latestLeadersByGuild(records).forEach((guildId, record) -> standings.put(
                guildId,
                new LeaderStanding(record, runtimePlatform.presence(record),
                        runtimeBindings.byLeaderId(record.id()).isPresent())));
        return Map.copyOf(standings);
    }

    void loadLeaders(Consumer<List<LeaderRecord>> afterLoaded) {
        storageCoordinator.onMain(storageCoordinator.supplyStorage(GuildRepository::leaders), "load guild leaders", leaders -> {
            roster.read(leaders);
            afterLoaded.accept(leaders);
        });
    }
}
