package ai.epic.guilds.domain;

import java.time.Instant;
import java.util.UUID;

public record LeaderRecord(
        long id,
        String guildId,
        String worldName,
        String worldKey,
        double x,
        double y,
        double z,
        float yaw,
        float pitch,
        UUID epicAiAgentId,
        UUID entityUuid,
        Instant createdAt
) {
}
