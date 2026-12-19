package ai.epic.guilds.service;

import ai.epic.guilds.domain.GuildWorkDefinition;
import org.bukkit.Location;

public interface GuildWorkSchematicService {
    GuildWorkSchematicService DISABLED = new GuildWorkSchematicService() {
        @Override
        public boolean available() {
            return false;
        }

        @Override
        public GuildWorkSchematicPreview preview(GuildWorkDefinition work) {
            throw new GuildWorkSchematicException("WorldEdit or FastAsyncWorldEdit is required for Guild Works schematics.");
        }

        @Override
        public void paste(GuildWorkDefinition work, Location origin, int rotation) {
            throw new GuildWorkSchematicException("WorldEdit or FastAsyncWorldEdit is required for Guild Works schematics.");
        }
    };

    boolean available();

    GuildWorkSchematicPreview preview(GuildWorkDefinition work);

    void paste(GuildWorkDefinition work, Location origin, int rotation);
}
