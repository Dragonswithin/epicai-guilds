package ai.epic.guilds.service;

import static org.assertj.core.api.Assertions.assertThat;

import ai.epic.core.api.WorldPosition;
import java.util.SplittableRandom;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Covers the roaming legs Guilds asks EpicAI-Core to walk around a leader's anchor. */
class LeaderRoamingControllerTest {
    private static final WorldPosition ANCHOR = new WorldPosition(
            UUID.randomUUID(), "minecraft:overworld", 100.5D, 64D, -20.5D, 90F, 0F);

    private final FakeLeaderRuntimePlatform platform = new FakeLeaderRuntimePlatform();
    private final LeaderRoamingController roaming = new LeaderRoamingController(platform, new SplittableRandom(7L));

    @Test
    void firstLegWaitsAtLeastTheMinimumPause() {
        roaming.register(1L, UUID.randomUUID(), ANCHOR);

        for (long elapsed = LeaderRoamingController.TICK_INTERVAL_TICKS;
                elapsed < LeaderRoamingController.MIN_PAUSE_TICKS;
                elapsed += LeaderRoamingController.TICK_INTERVAL_TICKS) {
            roaming.tick();
        }

        assertThat(platform.walkTargets).isEmpty();
    }

    @Test
    void legsStayWithinTheRoamRadiusOfTheAnchorInItsWorld() {
        for (int leg = 0; leg < 200; leg++) {
            WorldPosition target = roaming.legTarget(ANCHOR);

            double distance = Math.hypot(target.x() - ANCHOR.x(), target.z() - ANCHOR.z());
            assertThat(distance).isBetween(LeaderRoamingController.MIN_LEG_BLOCKS, LeaderRoamingController.ROAM_RADIUS_BLOCKS);
            assertThat(target.worldId()).isEqualTo(ANCHOR.worldId());
            assertThat(target.y()).isEqualTo(ANCHOR.y());
            assertThat(target.x() - Math.floor(target.x())).isEqualTo(0.5D);
            assertThat(target.z() - Math.floor(target.z())).isEqualTo(0.5D);
        }
    }

    @Test
    void nextLegWaitsForTheCurrentWalkToEnd() {
        roaming.register(1L, UUID.randomUUID(), ANCHOR);
        tickUntilWalks(1);
        UUID current = platform.activeWalks.iterator().next();

        for (int i = 0; i < 40; i++) {
            roaming.tick();
        }
        assertThat(platform.walkTargets).hasSize(1);

        platform.activeWalks.remove(current);
        tickUntilWalks(2);
        assertThat(platform.walkTargets).hasSize(2);
    }

    @Test
    void refusedWalkPausesAndTriesAgain() {
        platform.refuseWalks = true;
        roaming.register(1L, UUID.randomUUID(), ANCHOR);
        for (int i = 0; i < 40; i++) {
            roaming.tick();
        }
        platform.refuseWalks = false;

        tickUntilWalks(1);

        assertThat(platform.walkTargets).hasSize(1);
    }

    @Test
    void heldLeaderDoesNotRoamAndRemovalCancelsItsWalk() {
        UUID actor = UUID.randomUUID();
        roaming.register(1L, actor, ANCHOR);
        roaming.setHeld(1L, true);
        for (int i = 0; i < 40; i++) {
            roaming.tick();
        }
        assertThat(platform.walkTargets).isEmpty();

        roaming.setHeld(1L, false);
        tickUntilWalks(1);
        roaming.remove(1L);

        assertThat(platform.stoppedWalks).hasSize(1);
        assertThat(roaming.isRoaming(1L)).isFalse();
    }

    @Test
    void idleAttentionTracksChangesAndYieldsToWalkAndMenu() {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        platform.nearbyPlayer = first;
        roaming.register(1L, UUID.randomUUID(), ANCHOR);
        roaming.tick();
        roaming.tick();
        platform.nearbyPlayer = second;
        roaming.tick();
        platform.nearbyPlayer = null;
        roaming.tick();
        assertThat(platform.facedPlayers).containsExactly(first, second);
        assertThat(platform.releasedLooks).isEqualTo(1);

        platform.nearbyPlayer = first;
        roaming.tick();
        tickUntilWalks(1);
        assertThat(platform.releasedLooks).isEqualTo(2);
        platform.nearbyPlayer = second;
        roaming.tick();
        roaming.setHeld(1L, true);
        roaming.tick();
        assertThat(platform.facedPlayers).containsExactly(first, second, first);
        roaming.setHeld(1L, false);
        roaming.tick();
        roaming.remove(1L);
        assertThat(platform.facedPlayers).containsExactly(first, second, first, second);
        assertThat(platform.releasedLooks).isEqualTo(3);
    }

    private void tickUntilWalks(int walks) {
        for (int i = 0; i < 40 && platform.walkTargets.size() < walks; i++) {
            roaming.tick();
        }
    }
}
