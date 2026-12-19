package ai.epic.guilds.api;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public record GuildMemberSnapshot(
        UUID playerUuid,
        String playerName,
        String guildId,
        int guildXp,
        int guildLevel,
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
