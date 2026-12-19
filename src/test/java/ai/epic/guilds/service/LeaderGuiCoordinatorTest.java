package ai.epic.guilds.service;

import static org.assertj.core.api.Assertions.assertThat;

import ai.epic.core.api.WorldPosition;
import ai.epic.guilds.domain.LeaderRecord;
import java.time.Instant;
import java.util.SplittableRandom;
import java.util.UUID;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;

/** Covers the hold, facing and roaming pause a guild leader keeps while its menu is open. */
class LeaderGuiCoordinatorTest {
    private final FakeLeaderRuntimePlatform platform = new FakeLeaderRuntimePlatform();
    private final LeaderRuntimeBindings bindings = new LeaderRuntimeBindings();
    private final LeaderRoamingController roaming = new LeaderRoamingController(platform, new SplittableRandom(1L));
    private final LeaderGuiCoordinator coordinator = new LeaderGuiCoordinator(
            new LeaderGuiTracker(), bindings, platform, roaming, Logger.getAnonymousLogger());

    @Test
    void holdsForFirstViewerFacesEachOpenerAndResumesAfterLastViewerCloses() {
        bind();
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();

        coordinator.trackGuildGuiOpen(first, "miner");
        coordinator.trackGuildGuiOpen(second, "miner");
        coordinator.trackGuildGuiClosed(first, "miner");

        assertThat(platform.holdChanges).containsExactly(true);
        assertThat(platform.facedPlayers).containsExactly(first, second);
        assertThat(platform.releasedLooks).isZero();

        coordinator.trackGuildGuiClosed(second, "miner");

        assertThat(platform.holdChanges).containsExactly(true, false);
        assertThat(platform.releasedLooks).isEqualTo(1);
    }

    @Test
    void quitResumesOnlyWhenViewerWasLastForGuild() {
        bind();
        UUID viewer = UUID.randomUUID();

        coordinator.trackGuildGuiOpen(viewer, "miner");
        coordinator.clearGuildGuiViewer(viewer);

        assertThat(platform.holdChanges).containsExactly(true, false);
    }

    @Test
    void openingTheMenuCancelsTheLeadersWalk() {
        bind();
        for (int i = 0; i < 20 && platform.walkTargets.isEmpty(); i++) {
            roaming.tick();
        }
        assertThat(platform.activeWalks).hasSize(1);

        coordinator.trackGuildGuiOpen(UUID.randomUUID(), "miner");

        assertThat(platform.activeWalks).isEmpty();
        assertThat(platform.stoppedWalks).hasSize(1);
    }

    private void bind() {
        LeaderRecord record = new LeaderRecord(
                9L, "miner", "world", "minecraft:overworld",
                0D, 64D, 0D, 0F, 0F, null, null, Instant.EPOCH);
        UUID actor = UUID.randomUUID();
        bindings.bind(record, new LeaderRuntimePlatform.Binding(actor));
        roaming.register(record.id(), actor, new WorldPosition(
                UUID.randomUUID(), "minecraft:overworld", 0.5D, 64D, 0.5D, 0F, 0F));
    }
}
