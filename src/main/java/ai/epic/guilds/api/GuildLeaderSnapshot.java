package ai.epic.guilds.api;

import java.time.Instant;
import java.util.UUID;
import org.bukkit.Location;

/**
 * A stored guild leader as the public API reports it.
 *
 * @param id the leader record id
 * @param guildId the guild the leader serves
 * @param worldName the anchor's world name
 * @param worldKey the anchor's namespaced world key
 * @param anchor the operator-chosen anchor the leader roams around
 * @param runtimeOwnerKey the EpicAI-Core owner key, {@code epicai-guilds:guild-leader/<id>}
 * @param epicAiAgentId the leader's EpicAI-Core actor id, or null before Core first ensured it
 * @param entityUuid always null: EpicAI-Core does not expose its bodies' Paper entity ids; kept
 *     until the leader schema drops the column
 * @param createdAt when the record was created
 */
public record GuildLeaderSnapshot(
        long id,
        String guildId,
        String worldName,
        String worldKey,
        Location anchor,
        String runtimeOwnerKey,
        UUID epicAiAgentId,
        UUID entityUuid,
        Instant createdAt
) {
    public GuildLeaderSnapshot {
        anchor = anchor == null ? null : anchor.clone();
        if (runtimeOwnerKey == null || runtimeOwnerKey.isBlank()) {
            throw new IllegalArgumentException("runtimeOwnerKey cannot be null or blank");
        }
    }

    public static String runtimeOwnerKey(long leaderId) {
        if (leaderId <= 0L) {
            throw new IllegalArgumentException("leaderId must be positive");
        }
        return "epicai-guilds:guild-leader/" + leaderId;
    }
}
