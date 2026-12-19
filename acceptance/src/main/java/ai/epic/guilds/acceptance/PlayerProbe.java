package ai.epic.guilds.acceptance;

import java.util.UUID;

/** Server-thread view of online players, the Bukkit side of a {@link SnapshotCollector} capture. */
interface PlayerProbe {
    /** How many players are online now; a snapshot records it because other players contaminate. */
    int onlineCount();

    /** One tick's sample of the player, or null when they are offline. */
    PlayerSample sample(UUID playerUuid);
}
