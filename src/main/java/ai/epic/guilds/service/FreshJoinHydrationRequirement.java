package ai.epic.guilds.service;

import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Retains fresh-join recovery intent independently from one hydration attempt.
 * A failed or superseded token must not downgrade the next recovery attempt to
 * current-session rules.
 */
final class FreshJoinHydrationRequirement {
    private final Set<UUID> requiredPlayers = new HashSet<>();

    void requireFreshJoin(UUID playerUuid) {
        requiredPlayers.add(Objects.requireNonNull(playerUuid, "playerUuid"));
    }

    boolean freshJoinRequired(UUID playerUuid) {
        return requiredPlayers.contains(Objects.requireNonNull(playerUuid, "playerUuid"));
    }

    PaidMembershipRecoveryPolicy.Context recoveryContext(UUID playerUuid) {
        return freshJoinRequired(playerUuid)
                ? PaidMembershipRecoveryPolicy.Context.FRESH_JOIN
                : PaidMembershipRecoveryPolicy.Context.CURRENT_SESSION;
    }

    void completeAuthoritativeHydration(UUID playerUuid) {
        requiredPlayers.remove(Objects.requireNonNull(playerUuid, "playerUuid"));
    }

    void forgetPlayer(UUID playerUuid) {
        requiredPlayers.remove(Objects.requireNonNull(playerUuid, "playerUuid"));
    }
}
