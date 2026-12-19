package ai.epic.guilds.domain;

import java.time.Instant;
import java.util.UUID;

public record GuildWorkPlacement(
        String guildId,
        String workId,
        String worldName,
        String worldKey,
        int x,
        int y,
        int z,
        int rotation,
        UUID placedBy,
        Instant placedAt
) {
    public GuildWorkPlacement {
        if (guildId == null || guildId.isBlank()) {
            throw new IllegalArgumentException("guild id cannot be blank");
        }
        if (workId == null || workId.isBlank()) {
            throw new IllegalArgumentException("work id cannot be blank");
        }
        if (worldName == null || worldName.isBlank()) {
            throw new IllegalArgumentException("world name cannot be blank");
        }
        if (worldKey == null || worldKey.isBlank()) {
            throw new IllegalArgumentException("world key cannot be blank");
        }
        rotation = Math.floorMod(rotation, 360);
        if (placedAt == null) {
            throw new IllegalArgumentException("placed at cannot be null");
        }
    }
}
