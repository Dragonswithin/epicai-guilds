package ai.epic.guilds.service;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * Gives each player hydration attempt an ownership token so a stale callback
 * cannot clear or publish into a newer connection's hydration.
 */
final class PlayerHydrationGate {
    private final ConcurrentMap<UUID, Attempt> attempts = new ConcurrentHashMap<>();

    UUID tryBegin(UUID playerUuid, boolean freshJoin) {
        UUID token = UUID.randomUUID();
        Attempt attempt = new Attempt(token, freshJoin);
        return attempts.putIfAbsent(playerUuid, attempt) == null ? token : null;
    }

    UUID restartFreshJoin(UUID playerUuid) {
        UUID token = UUID.randomUUID();
        attempts.put(playerUuid, new Attempt(token, true));
        return token;
    }

    boolean isActive(UUID playerUuid) {
        return attempts.containsKey(playerUuid);
    }

    boolean freshJoinRequested(UUID playerUuid, UUID token) {
        Attempt attempt = attempts.get(playerUuid);
        return attempt != null && attempt.token().equals(token) && attempt.freshJoin();
    }

    boolean owns(UUID playerUuid, UUID token) {
        Attempt attempt = attempts.get(playerUuid);
        return attempt != null && attempt.token().equals(token);
    }

    boolean finish(UUID playerUuid, UUID token) {
        Attempt attempt = attempts.get(playerUuid);
        return attempt != null && attempt.token().equals(token) && attempts.remove(playerUuid, attempt);
    }

    void forget(UUID playerUuid) {
        attempts.remove(playerUuid);
    }

    private record Attempt(UUID token, boolean freshJoin) {
    }
}
