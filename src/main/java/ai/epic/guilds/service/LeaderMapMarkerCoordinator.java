package ai.epic.guilds.service;

import ai.epic.guilds.domain.LeaderRecord;
import ai.epic.guilds.storage.GuildRepository;
import java.util.List;

final class LeaderMapMarkerCoordinator {
    void refresh(
            LeaderDisplayCoordinator displayCoordinator,
            LeaderStorageCoordinator storageCoordinator
    ) {
        storageCoordinator.onMain(
                storageCoordinator.supplyStorage(GuildRepository::leaders),
                "refresh guild leader map markers",
                leaders -> refresh(displayCoordinator, leaders)
        );
    }

    void refresh(LeaderDisplayCoordinator displayCoordinator, List<LeaderRecord> leaders) {
        if (displayCoordinator.catalog() == null || displayCoordinator.mapMarkerService() == null) {
            return;
        }
        displayCoordinator.mapMarkerService().refreshLeaders(leaders, displayCoordinator.catalog());
    }
}
