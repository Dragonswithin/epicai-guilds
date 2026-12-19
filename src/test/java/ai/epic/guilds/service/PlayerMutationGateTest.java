package ai.epic.guilds.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class PlayerMutationGateTest {
    @Test
    void admitsExactlyOneOverlappingMutationPerPlayer() throws Exception {
        PlayerMutationGate gate = new PlayerMutationGate();
        UUID playerUuid = UUID.randomUUID();
        CountDownLatch ready = new CountDownLatch(8);
        CountDownLatch start = new CountDownLatch(1);

        try (var executor = Executors.newFixedThreadPool(8)) {
            List<Future<Boolean>> attempts = new ArrayList<>();
            for (int index = 0; index < 8; index++) {
                attempts.add(executor.submit(() -> {
                    ready.countDown();
                    start.await();
                    return gate.tryBegin(playerUuid);
                }));
            }
            ready.await();
            start.countDown();

            assertThat(attempts).extracting(Future::get).containsExactlyInAnyOrder(
                    true, false, false, false, false, false, false, false
            );
        }

        assertThat(gate.isActive(playerUuid)).isTrue();
        gate.end(playerUuid);
        assertThat(gate.tryBegin(playerUuid)).isTrue();
    }

    @Test
    void allowsDifferentPlayersToMutateIndependently() {
        PlayerMutationGate gate = new PlayerMutationGate();

        assertThat(gate.tryBegin(UUID.randomUUID())).isTrue();
        assertThat(gate.tryBegin(UUID.randomUUID())).isTrue();
    }

    @Test
    void hydrationReservationDefersUntilActiveMutationEnds() {
        PlayerMutationGate gate = new PlayerMutationGate();
        PlayerHydrationGate hydrationGate = new PlayerHydrationGate();
        UUID playerUuid = UUID.randomUUID();
        AtomicReference<UUID> hydrationToken = new AtomicReference<>();
        assertThat(gate.tryBegin(playerUuid)).isTrue();

        gate.runWhenIdle(playerUuid, () ->
                hydrationToken.set(hydrationGate.restartFreshJoin(playerUuid)));

        assertThat(hydrationToken).hasNullValue();
        assertThat(hydrationGate.isActive(playerUuid)).isFalse();
        assertThat(gate.isActive(playerUuid)).isTrue();
        gate.end(playerUuid);
        assertThat(hydrationToken).doesNotHaveNullValue();
        assertThat(hydrationGate.freshJoinRequested(playerUuid, hydrationToken.get())).isTrue();
        assertThat(gate.isActive(playerUuid)).isFalse();
    }

    @Test
    void repeatedReconnectsCoalesceToLatestDeferredHydration() {
        PlayerMutationGate gate = new PlayerMutationGate();
        UUID playerUuid = UUID.randomUUID();
        List<String> actions = new ArrayList<>();
        assertThat(gate.tryBegin(playerUuid)).isTrue();

        gate.runWhenIdle(playerUuid, () -> actions.add("stale-player"));
        gate.runWhenIdle(playerUuid, () -> actions.add("connected-player"));
        gate.end(playerUuid);

        assertThat(actions).containsExactly("connected-player");
    }

    @Test
    void afterIdleObserverWaitsForTheActiveMutationToRelease() {
        PlayerMutationGate gate = new PlayerMutationGate();
        UUID playerUuid = UUID.randomUUID();
        List<String> actions = new ArrayList<>();
        AtomicReference<RuntimeException> failure = new AtomicReference<>();
        assertThat(gate.tryBegin(playerUuid)).isTrue();

        gate.runAfterIdle(
                playerUuid,
                () -> actions.add("observer-active:" + gate.isActive(playerUuid)),
                failure::set
        );

        assertThat(actions).isEmpty();
        gate.end(playerUuid);

        assertThat(actions).containsExactly("observer-active:false");
        assertThat(failure).hasNullValue();
        assertThat(gate.tryBegin(playerUuid)).isTrue();
    }

    @Test
    void afterIdleObserverDoesNotReplaceFreshJoinContinuation() {
        PlayerMutationGate gate = new PlayerMutationGate();
        UUID playerUuid = UUID.randomUUID();
        List<String> actions = new ArrayList<>();
        assertThat(gate.tryBegin(playerUuid)).isTrue();

        gate.runWhenIdle(playerUuid, () ->
                actions.add("fresh-join-active:" + gate.isActive(playerUuid)));
        gate.runAfterIdle(
                playerUuid,
                () -> actions.add("progress-active:" + gate.isActive(playerUuid)),
                ignored -> actions.add("progress-failed")
        );
        gate.end(playerUuid);

        assertThat(actions).containsExactly(
                "fresh-join-active:true",
                "progress-active:false"
        );
    }

    @Test
    void deferredContinuationRunsOutsideSynchronizationWhilePlayerStaysReserved() {
        PlayerMutationGate gate = new PlayerMutationGate();
        UUID playerUuid = UUID.randomUUID();
        AtomicReference<RuntimeException> failure = new AtomicReference<>();
        assertThat(gate.tryBegin(playerUuid)).isTrue();

        try (var executor = Executors.newSingleThreadExecutor()) {
            gate.runWhenIdle(playerUuid, () -> {
                Future<Boolean> observed = executor.submit(() -> gate.isActive(playerUuid));
                try {
                    assertThat(observed.get(2, TimeUnit.SECONDS)).isTrue();
                } catch (Exception ex) {
                    throw new IllegalStateException("gate monitor stayed locked", ex);
                }
            }, failure::set);

            gate.end(playerUuid);
        }

        assertThat(failure).hasNullValue();
        assertThat(gate.isActive(playerUuid)).isFalse();
    }

    @Test
    void failedDrainStillRunsLatestQueuedContinuationAndReleasesReservation() {
        PlayerMutationGate gate = new PlayerMutationGate();
        UUID playerUuid = UUID.randomUUID();
        List<String> actions = new ArrayList<>();
        assertThat(gate.tryBegin(playerUuid)).isTrue();

        gate.runWhenIdle(playerUuid, () -> {
            actions.add("first");
            gate.runWhenIdle(playerUuid, () -> actions.add("superseded"));
            gate.runWhenIdle(playerUuid, () -> actions.add("latest"));
            throw new IllegalStateException("continuation failed");
        }, failure -> {
            actions.add("failure:" + failure.getMessage());
            throw new IllegalStateException("failure observer failed");
        });

        gate.end(playerUuid);

        assertThat(actions).containsExactly(
                "first",
                "failure:continuation failed",
                "latest"
        );
        assertThat(gate.isActive(playerUuid)).isFalse();
        assertThat(gate.tryBegin(playerUuid)).isTrue();
    }
}
