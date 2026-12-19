package ai.epic.guilds.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class PlayerHydrationGateTest {
    @Test
    void staleCallbackCannotFinishANewerConnectionsHydration() {
        PlayerHydrationGate gate = new PlayerHydrationGate();
        UUID playerUuid = UUID.randomUUID();
        UUID staleToken = gate.tryBegin(playerUuid, false);

        gate.forget(playerUuid);
        UUID currentToken = gate.tryBegin(playerUuid, true);

        assertThat(gate.finish(playerUuid, staleToken)).isFalse();
        assertThat(gate.owns(playerUuid, currentToken)).isTrue();
        assertThat(gate.freshJoinRequested(playerUuid, currentToken)).isTrue();
        assertThat(gate.finish(playerUuid, currentToken)).isTrue();
        assertThat(gate.isActive(playerUuid)).isFalse();
    }

    @Test
    void reconnectReplacesColdHydrationOwnershipWithoutLettingStaleCallbackFinish() {
        PlayerHydrationGate gate = new PlayerHydrationGate();
        UUID playerUuid = UUID.randomUUID();
        UUID disconnectedToken = gate.tryBegin(playerUuid, false);

        UUID reconnectToken = gate.restartFreshJoin(playerUuid);

        assertThat(gate.owns(playerUuid, disconnectedToken)).isFalse();
        assertThat(gate.finish(playerUuid, disconnectedToken)).isFalse();
        assertThat(gate.owns(playerUuid, reconnectToken)).isTrue();
        assertThat(gate.freshJoinRequested(playerUuid, reconnectToken)).isTrue();
        assertThat(gate.finish(playerUuid, reconnectToken)).isTrue();
        assertThat(gate.isActive(playerUuid)).isFalse();
    }
}
