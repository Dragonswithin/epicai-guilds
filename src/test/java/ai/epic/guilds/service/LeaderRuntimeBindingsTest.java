package ai.epic.guilds.service;

import static org.assertj.core.api.Assertions.assertThat;

import ai.epic.guilds.domain.LeaderRecord;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Covers the one-leader-per-guild actor map that Core interaction events and the guild menu read. */
class LeaderRuntimeBindingsTest {
    @Test
    void rebindingALeaderReplacesItsActorLookup() {
        LeaderRuntimeBindings bindings = new LeaderRuntimeBindings();
        LeaderRecord record = record(7L);
        UUID oldActor = UUID.randomUUID();
        UUID newActor = UUID.randomUUID();

        bindings.bind(record, new LeaderRuntimePlatform.Binding(oldActor));
        bindings.bind(record, new LeaderRuntimePlatform.Binding(newActor));

        assertThat(bindings.byActor(oldActor)).isEmpty();
        assertThat(bindings.byActor(newActor).map(state -> state.record().id())).contains(7L);
    }

    @Test
    void replacementLeaderDropsTheGuildsPreviousLeader() {
        LeaderRuntimeBindings bindings = new LeaderRuntimeBindings();
        LeaderRecord old = record(7L);
        LeaderRecord replacement = record(8L);
        UUID oldActor = UUID.randomUUID();

        bindings.bind(old, new LeaderRuntimePlatform.Binding(oldActor));
        bindings.bind(replacement, new LeaderRuntimePlatform.Binding(UUID.randomUUID()));

        assertThat(bindings.byLeaderId(old.id())).isEmpty();
        assertThat(bindings.byActor(oldActor)).isEmpty();
        assertThat(bindings.byGuild("MINER").map(state -> state.record().id())).contains(8L);
    }

    private LeaderRecord record(long id) {
        return new LeaderRecord(
                id, "miner", "world", "minecraft:overworld",
                0D, 64D, 0D, 0F, 0F, null, null, Instant.EPOCH);
    }
}
