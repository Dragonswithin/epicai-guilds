package ai.epic.guilds.domain;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public record PlayerGuildState(
        UUID playerUuid,
        String playerName,
        String guildId,
        int xp,
        int level,
        Instant joinedAt,
        Instant updatedAt,
        Instant lastSwitchAt
) {
    public Optional<String> guild() {
        return Optional.ofNullable(guildId);
    }

    public boolean hasGuild() {
        return guildId != null && !guildId.isBlank();
    }
}
