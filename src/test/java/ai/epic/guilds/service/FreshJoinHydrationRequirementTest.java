package ai.epic.guilds.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class FreshJoinHydrationRequirementTest {
    @Test
    void failedAttemptsKeepFreshJoinRecoveryRequiredUntilAuthoritativeSuccess() {
        FreshJoinHydrationRequirement requirement = new FreshJoinHydrationRequirement();
        UUID playerUuid = UUID.randomUUID();

        requirement.requireFreshJoin(playerUuid);

        assertThat(requirement.recoveryContext(playerUuid))
                .isEqualTo(PaidMembershipRecoveryPolicy.Context.FRESH_JOIN);

        // Finishing an attempt token does not alter the independent intent.
        assertThat(requirement.recoveryContext(playerUuid))
                .isEqualTo(PaidMembershipRecoveryPolicy.Context.FRESH_JOIN);

        requirement.completeAuthoritativeHydration(playerUuid);

        assertThat(requirement.recoveryContext(playerUuid))
                .isEqualTo(PaidMembershipRecoveryPolicy.Context.CURRENT_SESSION);
    }

    @Test
    void explicitOwnedQuitClearsFreshJoinRequirement() {
        FreshJoinHydrationRequirement requirement = new FreshJoinHydrationRequirement();
        UUID playerUuid = UUID.randomUUID();
        requirement.requireFreshJoin(playerUuid);

        requirement.forgetPlayer(playerUuid);

        assertThat(requirement.recoveryContext(playerUuid))
                .isEqualTo(PaidMembershipRecoveryPolicy.Context.CURRENT_SESSION);
    }
}
