package ai.epic.guilds.service;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

final class PlayerMutationGate {
    private final Set<UUID> activePlayers = new HashSet<>();
    private final Set<UUID> drainingPlayers = new HashSet<>();
    private final Map<UUID, DeferredContinuation> whenIdle = new HashMap<>();
    private final Map<UUID, DeferredContinuation> afterIdle = new HashMap<>();

    synchronized boolean tryBegin(UUID playerUuid) {
        return activePlayers.add(playerUuid);
    }

    void end(UUID playerUuid) {
        boolean drain = false;
        DeferredContinuation idleObserver = null;
        synchronized (this) {
            if (!activePlayers.contains(playerUuid) || drainingPlayers.contains(playerUuid)) {
                return;
            }
            if (!whenIdle.containsKey(playerUuid)) {
                activePlayers.remove(playerUuid);
                idleObserver = afterIdle.remove(playerUuid);
            } else {
                drainingPlayers.add(playerUuid);
                drain = true;
            }
        }
        if (drain) {
            drainContinuations(playerUuid);
        } else {
            runDeferred(idleObserver);
        }
    }

    synchronized boolean isActive(UUID playerUuid) {
        return activePlayers.contains(playerUuid);
    }

    /**
     * Runs immediately while the player is idle, or retains the latest
     * continuation until the active mutation ends. The continuation runs
     * outside this object's monitor while the player remains reserved, so it
     * can claim a complementary gate before another mutation begins.
     */
    void runWhenIdle(UUID playerUuid, Runnable continuation) {
        runWhenIdle(playerUuid, continuation, ignored -> {
        });
    }

    void runWhenIdle(
            UUID playerUuid,
            Runnable continuation,
            Consumer<? super RuntimeException> failure
    ) {
        Objects.requireNonNull(playerUuid, "playerUuid");
        Objects.requireNonNull(continuation, "continuation");
        Objects.requireNonNull(failure, "failure");
        boolean drain;
        synchronized (this) {
            whenIdle.put(playerUuid, new DeferredContinuation(continuation, failure));
            if (!activePlayers.add(playerUuid)) {
                return;
            }
            drainingPlayers.add(playerUuid);
            drain = true;
        }
        if (drain) {
            drainContinuations(playerUuid);
        }
    }

    /**
     * Observes the next true idle boundary without replacing the exclusive
     * continuation used by fresh-join hydration. Only the latest observer is
     * needed because buffered progress is drained as one batch.
     */
    void runAfterIdle(
            UUID playerUuid,
            Runnable continuation,
            Consumer<? super RuntimeException> failure
    ) {
        Objects.requireNonNull(playerUuid, "playerUuid");
        DeferredContinuation deferred = new DeferredContinuation(
                Objects.requireNonNull(continuation, "continuation"),
                Objects.requireNonNull(failure, "failure")
        );
        synchronized (this) {
            if (activePlayers.contains(playerUuid)) {
                afterIdle.put(playerUuid, deferred);
                return;
            }
        }
        runDeferred(deferred);
    }

    private void drainContinuations(UUID playerUuid) {
        while (true) {
            DeferredContinuation deferred;
            DeferredContinuation idleObserver = null;
            synchronized (this) {
                deferred = whenIdle.remove(playerUuid);
                if (deferred == null) {
                    drainingPlayers.remove(playerUuid);
                    activePlayers.remove(playerUuid);
                    idleObserver = afterIdle.remove(playerUuid);
                }
            }
            if (deferred == null) {
                runDeferred(idleObserver);
                return;
            }
            runDeferred(deferred);
        }
    }

    private void runDeferred(DeferredContinuation deferred) {
        if (deferred == null) {
            return;
        }
        try {
            deferred.continuation().run();
        } catch (RuntimeException ex) {
            try {
                deferred.failure().accept(ex);
            } catch (RuntimeException ignored) {
                // A broken failure observer must not strand the player or
                // suppress another queued continuation.
            }
        }
    }

    private record DeferredContinuation(
            Runnable continuation,
            Consumer<? super RuntimeException> failure
    ) {
    }
}
