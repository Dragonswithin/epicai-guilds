package ai.epic.guilds.service;

import static org.assertj.core.api.Assertions.assertThat;

import ai.epic.guilds.api.GuildApiResponse;
import ai.epic.guilds.config.MessageService;
import ai.epic.guilds.storage.AsyncGuildRepository;
import ai.epic.guilds.storage.AtomicBenefitReceipt;
import ai.epic.guilds.storage.GuildRepository;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Plays the disable sequence of {@code EpicAiGuildsLifecycle} against real SQLite storage and a
 * disabled plugin: the Bukkit scheduler refuses everything, the test thread is the server thread.
 * A storage or API completion arriving then must release its gate, answer its caller and leave its
 * receipt durable; {@code GuildServiceRestartHydrationIntegrationTest} proves what fresh-join
 * recovery does with such a receipt.
 */
class ShutdownCompletionTest {
    private static final Instant NOW = Instant.parse("2026-11-01T12:00:00Z");
    private static final Duration DRAIN = Duration.ofSeconds(5);

    @TempDir
    private Path tempDir;
    private final Thread serverThread = Thread.currentThread();
    private final PlayerMutationGate gate = new PlayerMutationGate();
    private final UUID playerId = UUID.randomUUID();
    private GuildRepository repository;
    private AsyncGuildRepository asyncRepository;
    private MainThreadHandoff handoff;
    private GuildStorageCoordinator storage;

    @BeforeEach
    void setUp() {
        repository = new GuildRepository();
        repository.open(tempDir.toFile());
        repository.joinGuild(playerId, "Sam", "miner", NOW.minusSeconds(60));
        asyncRepository = new AsyncGuildRepository(repository);
        handoff = new MainThreadHandoff(new DisabledPluginHost(serverThread));
        storage = new GuildStorageCoordinator(null, repository, asyncRepository, handoff);
        assertThat(gate.tryBegin(playerId)).isTrue();
    }

    @AfterEach
    void tearDown() {
        asyncRepository.close();
        repository.close();
    }

    @Test
    void completionAfterDisableFinishesThroughItsUsualPathDuringTheDrain() {
        List<Thread> ranOn = new ArrayList<>();

        storage.onMain(storage.supplyStorage(repo -> repo.findPlayer(playerId)), "load player", state -> {
            ranOn.add(Thread.currentThread());
            gate.end(playerId);
        });

        assertThat(handoff.drain(asyncRepository::barrier, DRAIN).quiet()).isTrue();
        assertThat(ranOn).containsExactly(serverThread);
        assertThat(gate.isActive(playerId)).isFalse();
    }

    @Test
    void drainFollowsAMultiStageMutationToItsLastCallback() {
        UUID operationId = UUID.randomUUID();

        storage.onMain(storage.supplyStorage(repo -> prepare(repo, operationId)), "prepare", prepared ->
                storage.onMain(
                        storage.supplyStorage(repo -> repo.markAtomicBenefitReceiptApplying(operationId, NOW)),
                        "mark applying",
                        applying -> storage.onMain(
                                storage.supplyStorage(repo -> repo.cancelAtomicBenefitReceipt(operationId, NOW)),
                                "cancel",
                                cancelled -> gate.end(playerId))));

        assertThat(handoff.drain(asyncRepository::barrier, DRAIN).quiet()).isTrue();
        assertThat(gate.isActive(playerId)).isFalse();
        assertThat(repository.atomicBenefitReceipt(operationId).state())
                .isEqualTo(AtomicBenefitReceipt.State.CANCELLED);
    }

    @Test
    void completionStuckPastTheDrainReleasesItsGateAndKeepsItsReceipt() throws Exception {
        UUID operationId = UUID.randomUUID();
        prepare(repository, operationId);
        CountDownLatch storageStuck = new CountDownLatch(1);
        CountDownLatch storageHeld = new CountDownLatch(1);
        CompletableFuture<Void> stuck = storage.runStorage(repo -> {
            storageStuck.countDown();
            await(storageHeld);
        });
        // The failure path runs on the storage thread here, after stuck has already completed.
        List<String> path = new CopyOnWriteArrayList<>();
        CountDownLatch pathTaken = new CountDownLatch(1);
        storage.onMain(stuck, "stuck stage", ignored -> {
            path.add("success");
            pathTaken.countDown();
        }, () -> {
            path.add("failure");
            gate.end(playerId);
            pathTaken.countDown();
        });
        assertThat(storageStuck.await(5, TimeUnit.SECONDS)).isTrue();

        assertThat(handoff.drain(asyncRepository::barrier, Duration.ofMillis(60)).quiet()).isFalse();
        handoff.close();
        storageHeld.countDown();

        assertThat(pathTaken.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(path).containsExactly("failure");
        assertThat(gate.isActive(playerId)).isFalse();

        asyncRepository.close();
        repository.close();
        repository = new GuildRepository();
        repository.open(tempDir.toFile());
        assertThat(repository.activeAtomicBenefitReceipt(playerId).operationId()).isEqualTo(operationId);
        assertThat(repository.atomicBenefitReceipt(operationId).state())
                .isEqualTo(AtomicBenefitReceipt.State.PREPARED);
    }

    @Test
    void plainCompletionQueuedAtCloseUnwindsThroughItsOwnFailureBranch() throws Exception {
        UUID operationId = UUID.randomUUID();
        prepare(repository, operationId);
        List<String> path = new CopyOnWriteArrayList<>();
        AtomicReference<GuildApiResponse<Object>> answer = new AtomicReference<>();
        BukkitEpicAiGuildsApiCoordinator api = apiCoordinator();
        // Queued from the storage thread, so it waits for the server thread's close.
        storage.runStorage(queued -> storage.runMain(() -> {
            path.add("first stage");
            storage.runStorage(repo -> repo.markAtomicBenefitReceiptApplying(operationId, NOW))
                    .whenComplete((ignored, throwable) -> storage.runMain(() -> {
                        path.add(throwable == null ? "next stage ran" : "next stage refused");
                        gate.end(playerId);
                        api.complete(answer::set, GuildApiResponse.fail("storage_error", "Not saved."));
                    }));
        })).get(5, TimeUnit.SECONDS);

        asyncRepository.close();
        handoff.close();

        assertThat(path).containsExactly("first stage", "next stage refused");
        assertThat(gate.isActive(playerId)).isFalse();
        assertThat(answer.get().result().code()).isEqualTo("storage_error");
        assertThat(repository.atomicBenefitReceipt(operationId).state())
                .isEqualTo(AtomicBenefitReceipt.State.PREPARED);
    }

    @Test
    void storageSubmittedAfterCloseFailsIntoTheFailurePath() {
        asyncRepository.close();
        handoff.close();
        List<String> path = new ArrayList<>();

        storage.onMain(storage.supplyStorage(repo -> repo.findPlayer(playerId)), "late load",
                ignored -> path.add("success"), () -> path.add("failure"));

        assertThat(path).containsExactly("failure");
    }

    @Test
    void apiOperationArrivingAfterCloseIsAnsweredWithoutRunning() throws Exception {
        BukkitEpicAiGuildsApiCoordinator api = apiCoordinator();
        handoff.close();
        AtomicReference<GuildApiResponse<Object>> answer = new AtomicReference<>();
        CompletableFuture<Void> offThread = CompletableFuture.runAsync(
                () -> api.runMain(answer::set, () -> {
                    throw new AssertionError("must not start");
                }));

        offThread.get(5, TimeUnit.SECONDS);

        assertThat(answer.get().success()).isFalse();
        assertThat(answer.get().result().code()).isEqualTo("shutting_down");
    }

    @Test
    void apiCompletionArrivingDuringShutdownReachesItsCaller() throws Exception {
        BukkitEpicAiGuildsApiCoordinator api = apiCoordinator();
        AtomicReference<GuildApiResponse<Object>> answer = new AtomicReference<>();
        CompletableFuture.runAsync(() -> api.complete(answer::set, GuildApiResponse.fail("committed", "Done.")))
                .get(5, TimeUnit.SECONDS);
        assertThat(answer.get()).isNull();

        handoff.close();

        assertThat(answer.get().result().code()).isEqualTo("committed");
    }

    private BukkitEpicAiGuildsApiCoordinator apiCoordinator() {
        GuildService service = new GuildService(
                null, repository, null, handoff, new MessageService(), Clock.fixed(NOW, ZoneOffset.UTC));
        return new BukkitEpicAiGuildsApiCoordinator(null, service);
    }

    private AtomicBenefitReceipt prepare(GuildRepository repo, UUID operationId) {
        return repo.prepareKitClaimReceipt(
                operationId, playerId, "miner", "starter", 1, 3_600L, new byte[] {1, 2, 3}, NOW).receipt();
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    /** A plugin past {@code setEnabled(false)}: Bukkit's scheduler refuses everything. */
    private record DisabledPluginHost(Thread serverThread) implements MainThreadHandoff.Host {
        @Override
        public boolean onMainThread() {
            return Thread.currentThread() == serverThread;
        }

        @Override
        public boolean schedule(Runnable pump) {
            return false;
        }

        @Override
        public void logFailure(String message, Throwable failure) {
            throw new AssertionError(message, failure);
        }
    }
}
