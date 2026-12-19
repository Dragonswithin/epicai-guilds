package ai.epic.guilds.service;

import ai.epic.guilds.domain.LeaderRecord;
import ai.epic.guilds.storage.GuildRepository;
import java.util.List;
import java.util.function.Consumer;

/**
 * Leader-record reads and the operator's leader removal.
 *
 * <p>Removal asks EpicAI-Core to remove the record's actor first and deletes the stored record
 * only after Core confirms, so a refused removal keeps both and reports Core's code. Loading runs
 * through {@link LeaderStorageCoordinator}; Core requests and callbacks run on the server thread.
 */
final class LeaderQueryCoordinator {
    private final LeaderStorageCoordinator storageCoordinator;
    private final LeaderRoamingController roamingController;
    private final LeaderRuntimePlatform runtimePlatform;
    private final LeaderRuntimeBindings runtimeBindings;

    LeaderQueryCoordinator(
            LeaderStorageCoordinator storageCoordinator,
            LeaderRoamingController roamingController,
            LeaderRuntimePlatform runtimePlatform,
            LeaderRuntimeBindings runtimeBindings
    ) {
        this.storageCoordinator = storageCoordinator;
        this.roamingController = roamingController;
        this.runtimePlatform = runtimePlatform;
        this.runtimeBindings = runtimeBindings;
    }

    void removeLeader(long id, Consumer<LeaderService.LeaderRemovalResult> afterRemoved, Runnable refreshMapMarkers) {
        storageCoordinator.onMain(storageCoordinator.supplyStorage(repo -> repo.leader(id)), "load guild leader", record -> {
            if (record == null) {
                afterRemoved.accept(new LeaderService.LeaderRemovalResult(
                        false, null, "leader_not_found", "Guild leader was not found."));
                return;
            }
            LeaderRuntimePlatform.Operation removed = runtimePlatform.remove(record);
            if (!removed.success()) {
                afterRemoved.accept(new LeaderService.LeaderRemovalResult(
                        false, record, removed.code(), removed.message()));
                return;
            }
            roamingController.remove(id);
            runtimeBindings.remove(id);
            storageCoordinator.onMain(
                    storageCoordinator.runStorage(repo -> repo.deleteLeader(id)),
                    "delete guild leader",
                    ignored -> {
                        refreshMapMarkers.run();
                        afterRemoved.accept(new LeaderService.LeaderRemovalResult(
                                true, record, "ok", "Removed guild leader."));
                    },
                    throwable -> afterRemoved.accept(new LeaderService.LeaderRemovalResult(
                            false, record, "leader_storage_failed", "Could not delete guild leader record."))
            );
        });
    }

    void loadLeaders(Consumer<List<LeaderRecord>> afterLoaded) {
        storageCoordinator.onMain(storageCoordinator.supplyStorage(GuildRepository::leaders), "load guild leaders", afterLoaded);
    }
}
