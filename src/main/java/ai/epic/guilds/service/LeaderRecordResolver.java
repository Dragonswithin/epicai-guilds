package ai.epic.guilds.service;

import ai.epic.core.api.WorldPosition;
import ai.epic.guilds.domain.LeaderRecord;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.World;

/**
 * Resolves stored leader records against the running server: which record is each guild's
 * current leader, and where its anchor is in Core's {@link WorldPosition} terms.
 *
 * <p>A record stores its world by name; the anchor is resolved through the loaded Bukkit world so
 * Core receives the world's UUID and key. An unloaded world yields no position, and the caller
 * skips that leader until a later restore. Reads world metadata only; server thread.
 */
final class LeaderRecordResolver {
    private final Server server;

    LeaderRecordResolver(Server server) {
        this.server = server;
    }

    static Map<String, LeaderRecord> latestLeadersByGuild(List<LeaderRecord> leaders) {
        Map<String, LeaderRecord> latestByGuild = new HashMap<>();
        for (LeaderRecord leader : leaders) {
            LeaderRecord existing = latestByGuild.get(leader.guildId());
            if (existing == null || leader.id() > existing.id()) {
                latestByGuild.put(leader.guildId(), leader);
            }
        }
        return latestByGuild;
    }

    Optional<WorldPosition> anchor(LeaderRecord record) {
        World world = server.getWorld(record.worldName());
        if (world == null) {
            return Optional.empty();
        }
        return Optional.of(new WorldPosition(
                world.getUID(), world.getKey().asString(),
                record.x(), record.y(), record.z(), record.yaw(), record.pitch()));
    }

    static WorldPosition position(Location location) {
        World world = location.getWorld();
        return new WorldPosition(
                world.getUID(), world.getKey().asString(),
                location.x(), location.y(), location.z(), location.getYaw(), location.getPitch());
    }
}
