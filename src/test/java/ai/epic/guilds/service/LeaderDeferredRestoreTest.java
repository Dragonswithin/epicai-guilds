package ai.epic.guilds.service;

import static org.assertj.core.api.Assertions.assertThat;

import ai.epic.core.api.WorldPosition;
import ai.epic.guilds.config.GuildConfigLoader;
import ai.epic.guilds.domain.GuildCatalog;
import ai.epic.guilds.domain.LeaderRecord;
import ai.epic.guilds.economy.TestEconomy;
import java.io.File;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.SplittableRandom;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.logging.Logger;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

/** Replays cold startup followed by a late Core rebind, including stale and failed storage handoffs. */
class LeaderDeferredRestoreTest {
    private final FakeLeaderRuntimePlatform platform = new FakeLeaderRuntimePlatform();
    private final LeaderRuntimeBindings bindings = new LeaderRuntimeBindings();
    private final LeaderRoamingController roaming = new LeaderRoamingController(platform, new SplittableRandom(8));
    private final WorldPosition anchor = new WorldPosition(UUID.randomUUID(), "minecraft:overworld", 0, 64, 0, 0, 0);
    private final LeaderRestoreCoordinator restores = new LeaderRestoreCoordinator(Logger.getAnonymousLogger(), roaming,
            ignored -> Optional.of(anchor), platform, bindings, new LeaderGuiTracker(), new LeaderRoster());
    private final GuildCatalog catalog = new GuildConfigLoader().load(YamlConfiguration.loadConfiguration(
            new File("src/main/resources/config.yml")), TestEconomy.seed());
    private final List<LeaderRecord> records = new ArrayList<>();
    private final List<Consumer<LeaderRecord>> reads = new ArrayList<>();

    private void coldStart() {
        int id = 0;
        for (String guild : catalog.guilds().keySet()) {
            UUID actor = UUID.randomUUID();
            var record = new LeaderRecord(++id, guild, "world", anchor.worldKey(), 0, 64, 0, 0, 0, actor, null, Instant.EPOCH);
            records.add(record);
            platform.bindings.put(record.id(), new LeaderRuntimePlatform.Binding(actor));
        }
        platform.ensureResult = LeaderRuntimePlatform.Registration.fail("mannequin_unbound", "waiting for body");
        restores.restore(records, catalog, false, ignored -> {}, (stored, binding) -> {});
        restores.restore(records, catalog, true, ignored -> {}, (stored, binding) -> {});
        assertThat(bindings.states()).isEmpty();
    }

    private void rebound(LeaderRecord record) {
        restores.rebound(record.epicAiAgentId(), catalog, (id, adopt) -> reads.add(adopt), (id, binding) -> {});
    }

    @Test
    void allElevenColdOwnersResumeOnTheirOwnReboundWithoutRespawningOrResettingBoundPeers() {
        coldStart();
        for (LeaderRecord row : records) {
            rebound(row);
            reads.removeFirst().accept(row);
            rebound(row);
            assertThat(reads).isEmpty();
            assertThat(roaming.isRoaming(row.id())).isTrue();
            assertThat(bindings.byActor(row.epicAiAgentId())).isPresent();
        }
        int ensures = platform.ensureCalls;
        restores.restore(records, catalog, true, ignored -> {}, (stored, binding) -> {});
        assertThat(platform.ensureCalls).isEqualTo(ensures);
        assertThat(platform.updateCalls).isEqualTo(11);
        assertThat(bindings.states()).hasSize(11);
    }

    @Test
    void deletionReplacementReloadShutdownAndPermanentFailureCannotAdoptStaleOwner() {
        coldStart();
        var deleted = records.get(0);
        rebound(deleted);
        reads.removeFirst().accept(null);
        var replaced = records.get(1);
        rebound(replaced);
        platform.bindings.remove(replaced.id());
        reads.removeFirst().accept(replaced);
        assertThat(platform.updateCalls).isZero();
        var failed = records.get(2);
        platform.updateResult = LeaderRuntimePlatform.Operation.fail("invalid_loadout", "bad config");
        rebound(failed);
        reads.removeFirst().accept(failed);
        rebound(failed);
        assertThat(reads).isEmpty();
        var stale = records.get(3);
        rebound(stale);
        restores.invalidate();
        reads.removeFirst().accept(stale);
        assertThat(platform.updateCalls).isEqualTo(1);
        assertThat(bindings.states()).isEmpty();
    }
}
