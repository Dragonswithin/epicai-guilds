package ai.epic.guilds.storage;

/**
 * What {@link GuildRepository#clearWorldBoundData} removed for one replaced world: the guild leader
 * rows and the Guild Works placements whose coordinates lay in it.
 *
 * @param worldKey the namespaced world key, such as {@code minecraft:overworld}
 * @param leaders leader rows removed
 * @param placements Guild Works placement rows removed
 */
public record WorldBoundClear(String worldKey, int leaders, int placements) {
}
