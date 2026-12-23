package ai.epic.guilds.service;

import static org.assertj.core.api.Assertions.assertThat;

import ai.epic.guilds.domain.LeaderRecord;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;

/**
 * Holds {@link LeaderRoster} to {@code guilds.db} while {@link LeaderService} places, replaces,
 * restores and removes leaders on a {@link RunningGuilds}, and covers that two changes of one guild's
 * leader never run into each other.
 */
@ResourceLock("bukkit-server-singleton")
class LeaderRosterTest {
    @TempDir
    File folder;

    private RunningGuilds running;
    private LeaderRoster roster;
    private Player operator;
    private final List<String> codes = new ArrayList<>();

    @BeforeEach
    void start() throws Exception {
        running = RunningGuilds.open(folder);
        roster = running.leaders().roster();
        operator = running.join(UUID.randomUUID(), "Operator");
    }

    @AfterEach
    void stop() throws Exception {
        running.close();
    }

    @Test
    void knowsNothingUntilStorageWasReadAndThenFollowsEveryChange() throws Exception {
        assertThat(roster.known()).isFalse();
        running.restoreLeaders();
        assertThat(roster.known()).isTrue();
        assertThat(roster.leaders()).isEmpty();

        place("miner");
        place("farmer");
        settle();
        LeaderRecord miner = roster.ofGuild("MINER").orElseThrow();
        assertThat(roster.leader(miner.id())).contains(miner);
        place("miner");
        settle();
        assertThat(roster.leader(miner.id())).isEmpty();
        remove(roster.ofGuild("farmer").orElseThrow().id());
        settle();
        assertThat(codes).containsExactly("ok", "ok", "ok", "ok");

        running.restoreLeaders();
        assertThat(roster.leaders()).isEqualTo(running.repository().leaders()).hasSize(1);
    }

    @Test
    void holdsTheOldLeaderAgainAfterAPlacementThatCoreRefused() throws Exception {
        LeaderRecord old = running.leader("miner", LeaderStanding.Presence.PRESENT);

        running.refuseToRemove(old, "Core keeps the old body");
        place("miner");
        settle();
        assertThat(roster.leaders()).containsExactly(old).isEqualTo(running.repository().leaders());

        running.refuseLeaderBodies("no safe place");
        place("miner");
        settle();
        assertThat(roster.leaders()).containsExactly(old).isEqualTo(running.repository().leaders());
        assertThat(codes).containsExactly("refused_by_test", "refused_by_test");
    }

    @Test
    void holdsTheNewLeaderWhenCoreLetsGoOfNeitherBody() throws Exception {
        LeaderRecord old = running.leader("miner", LeaderStanding.Presence.PRESENT);
        running.refuseAllRemovals();

        place("miner");
        settle();

        assertThat(codes).containsExactly("previous_leader_cleanup_pending");
        assertThat(roster.leaders()).isEqualTo(running.repository().leaders()).singleElement()
                .satisfies(leader -> assertThat(leader.id()).isNotEqualTo(old.id()));
    }

    @Test
    void oneGuildsLeaderIsPlacedOrRemovedOnceAtATimeAndOthersGoOn() throws Exception {
        LeaderRecord miner = running.leader("miner", LeaderStanding.Presence.PRESENT);
        LeaderRecord farmer = running.leader("farmer", LeaderStanding.Presence.PRESENT);
        CountDownLatch release = running.holdStorage();

        place("miner");
        assertThat(roster.underWay("miner")).contains(LeaderRoster.Work.PLACING);
        place("miner");
        remove(miner.id());
        remove(farmer.id());
        assertThat(roster.underWay("farmer")).contains(LeaderRoster.Work.REMOVING);
        place("farmer");
        remove(farmer.id());
        assertThat(codes).containsExactly("leader_spawn_in_progress", "leader_spawn_in_progress",
                "leader_removal_in_progress", "leader_removal_in_progress");
        release.countDown();
        settle();

        assertThat(codes.subList(4, 6)).containsExactly("ok", "ok");
        assertThat(roster.leaders()).isEqualTo(running.repository().leaders()).singleElement()
                .satisfies(leader -> assertThat(leader.guildId()).isEqualTo("miner"));
    }

    @Test
    void aReloadThatReadTheLeadersFirstDoesNotBringARemovedOneBack() throws Exception {
        LeaderRecord miner = running.leader("miner", LeaderStanding.Presence.PRESENT);
        LeaderRecord farmer = running.leader("farmer", LeaderStanding.Presence.PRESENT);
        CountDownLatch release = running.holdStorage();
        List<LeaderRecord> restored = new ArrayList<>();
        running.onServer(() -> {
            running.leaders().restoreLeaders(restored::addAll);
            return null;
        });
        remove(miner.id());
        int bodyRequests = running.leaderBodyRequests();
        release.countDown();
        settle();

        assertThat(restored).containsExactly(farmer);
        assertThat(running.leaderBodyRequests() - bodyRequests).as("only the farmers' leader is restored").isEqualTo(1);
        assertThat(roster.leaders()).containsExactly(farmer).isEqualTo(running.repository().leaders());
    }

    @Test
    void aLeaderThatOnlyStorageKnowsCanBeRemoved() throws Exception {
        long id = running.repository().insertLeader("miner", "world", "minecraft:overworld", 0, 64, 0, 0, 0, running.now());

        remove(id);
        remove(id + 1);
        settle();

        assertThat(codes).containsExactlyInAnyOrder("ok", "leader_not_found");
        assertThat(running.repository().leaders()).isEmpty();
    }

    @Test
    void forgetsEverythingWhenTheRuntimeStops() throws Exception {
        running.leader("miner", LeaderStanding.Presence.PRESENT);

        running.onServer(() -> {
            running.leaders().stopRuntime();
            return null;
        });

        assertThat(roster.known()).isFalse();
        assertThat(roster.leaders()).isEmpty();
    }

    private void place(String guildId) throws Exception {
        running.onServer(() -> {
            Location place = operator.getLocation();
            running.leaders().spawnLeaderAsync(guildId, place, result -> codes.add(result.code()));
            return null;
        });
    }

    private void remove(long id) throws Exception {
        running.onServer(() -> {
            running.leaders().removeLeaderDetailedAsync(id, result -> codes.add(result.code()));
            return null;
        });
    }

    /** Waits until storage and the server thread have finished what follows from each other. */
    private void settle() throws Exception {
        for (int turn = 0; turn < 4; turn++) {
            running.storage().barrier().get(5, TimeUnit.SECONDS);
            running.onServer(() -> null);
        }
        assertThat(List.of(roster.underWay("miner"), roster.underWay("farmer"))).allMatch(java.util.Optional::isEmpty);
    }
}
