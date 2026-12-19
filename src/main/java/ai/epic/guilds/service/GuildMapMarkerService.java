package ai.epic.guilds.service;

import ai.epic.guilds.domain.GuildCatalog;
import ai.epic.guilds.domain.LeaderRecord;
import java.util.List;

public interface GuildMapMarkerService extends AutoCloseable {
    void refreshLeaders(List<LeaderRecord> leaders, GuildCatalog catalog);

    @Override
    void close();

    static GuildMapMarkerService disabled() {
        return DisabledGuildMapMarkerService.INSTANCE;
    }

    final class DisabledGuildMapMarkerService implements GuildMapMarkerService {
        private static final DisabledGuildMapMarkerService INSTANCE = new DisabledGuildMapMarkerService();

        private DisabledGuildMapMarkerService() {
        }

        @Override
        public void refreshLeaders(List<LeaderRecord> leaders, GuildCatalog catalog) {
        }

        @Override
        public void close() {
        }
    }
}
