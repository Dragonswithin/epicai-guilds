package ai.epic.guilds.service;

import static org.assertj.core.api.Assertions.assertThat;

import ai.epic.guilds.domain.LeaderRecord;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Covers how {@link LeaderQueryCoordinator} says each guild's leader stands, against a recorded platform. */
class LeaderStandingsTest {
    private final FakeLeaderRuntimePlatform platform = new FakeLeaderRuntimePlatform();
    private final LeaderRuntimeBindings bindings = new LeaderRuntimeBindings();
    private final LeaderQueryCoordinator leaders = new LeaderQueryCoordinator(
            null, new LeaderRoster(), null, platform, bindings);

    @Test
    void aGuildsNewestRecordIsItsLeaderAndOnlyABoundOneIsTakenUp() {
        LeaderRecord replaced = record(1, "miner");
        LeaderRecord miner = record(3, "miner");
        LeaderRecord farmer = record(2, "farmer");
        platform.presences.put(1L, LeaderStanding.Presence.AWAY);
        platform.presences.put(3L, LeaderStanding.Presence.PRESENT);
        bindings.bind(miner, new LeaderRuntimePlatform.Binding(UUID.randomUUID()));

        Map<String, LeaderStanding> standings = leaders.standings(List.of(replaced, farmer, miner));

        assertThat(standings).containsOnly(
                Map.entry("miner", new LeaderStanding(miner, LeaderStanding.Presence.PRESENT, true)),
                Map.entry("farmer", new LeaderStanding(farmer, LeaderStanding.Presence.NOT_REGISTERED, false)));
    }

    @Test
    void lookingAsksForNoBodyAndMovesNobody() {
        leaders.standings(List.of(record(1, "miner")));

        assertThat(platform.ensureCalls + platform.updateCalls + platform.removeCalls + platform.releasedLooks).isZero();
        assertThat(platform.holdChanges).isEmpty();
        assertThat(platform.walkTargets).isEmpty();
        assertThat(platform.facedPlayers).isEmpty();
        assertThat(bindings.states()).isEmpty();
    }

    private static LeaderRecord record(long id, String guildId) {
        return new LeaderRecord(id, guildId, "world", "minecraft:overworld", 0, 64, 0, 0, 0, null, null, Instant.EPOCH);
    }
}
