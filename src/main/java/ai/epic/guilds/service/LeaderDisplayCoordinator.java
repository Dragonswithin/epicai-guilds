package ai.epic.guilds.service;

import ai.epic.guilds.domain.GuildCatalog;

final class LeaderDisplayCoordinator {
    private GuildCatalog catalog;
    private GuildMapMarkerService mapMarkerService = GuildMapMarkerService.disabled();

    void setCatalog(GuildCatalog catalog) {
        this.catalog = catalog;
    }

    void setMapMarkerService(GuildMapMarkerService mapMarkerService) {
        this.mapMarkerService = mapMarkerService == null ? GuildMapMarkerService.disabled() : mapMarkerService;
    }

    GuildCatalog catalog() {
        return catalog;
    }

    GuildMapMarkerService mapMarkerService() {
        return mapMarkerService;
    }
}
