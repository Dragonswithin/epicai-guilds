package ai.epic.guilds.storage;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Runs {@link GuildRepository} work FIFO on one daemon thread. After {@link #close} a submission
 * returns a failed future instead of throwing, so its caller reaches its usual failure path.
 */
public final class AsyncGuildRepository implements AutoCloseable {
    private final GuildRepository repository;
    private final ExecutorService executor;

    public AsyncGuildRepository(GuildRepository repository) {
        this.repository = repository;
        this.executor = Executors.newSingleThreadExecutor(task -> {
            Thread thread = new Thread(task, "EpicAI-Guilds-Storage");
            thread.setDaemon(true);
            return thread;
        });
    }

    public <T> CompletableFuture<T> supply(Function<GuildRepository, T> action) {
        try {
            return CompletableFuture.supplyAsync(() -> action.apply(repository), executor);
        } catch (RejectedExecutionException ex) {
            return CompletableFuture.failedFuture(ex);
        }
    }

    public CompletableFuture<Void> run(Consumer<GuildRepository> action) {
        try {
            return CompletableFuture.runAsync(() -> action.accept(repository), executor);
        } catch (RejectedExecutionException ex) {
            return CompletableFuture.failedFuture(ex);
        }
    }

    /**
     * Completes once everything submitted before it has finished and handed off its dependent
     * stages, which the storage thread runs before starting its next task.
     */
    public CompletableFuture<Void> barrier() {
        return run(repository -> {
        });
    }

    public CompletableFuture<AssignmentTurnInResult> mutateAssignmentTurnIn(
            AssignmentTurnInMutation mutation
    ) {
        return supply(repository -> repository.mutateAssignmentTurnIn(mutation));
    }

    public CompletableFuture<AssignmentTurnInReceiptPrepareResult> prepareAssignmentTurnInReceipt(
            AssignmentTurnInMutation mutation,
            Instant preparedAt
    ) {
        return supply(repository -> repository.prepareAssignmentTurnInReceipt(mutation, preparedAt));
    }

    public CompletableFuture<AssignmentTurnInReceipt> markAssignmentTurnInReceiptApplying(
            UUID operationId,
            Instant applyingAt
    ) {
        return supply(repository -> repository.markAssignmentTurnInReceiptApplying(operationId, applyingAt));
    }

    public CompletableFuture<AssignmentTurnInReceipt> markAssignmentTurnInReceiptDebited(
            UUID operationId,
            Instant debitedAt
    ) {
        return supply(repository -> repository.markAssignmentTurnInReceiptDebited(operationId, debitedAt));
    }

    public CompletableFuture<AssignmentTurnInReceiptFinalizationResult> finalizeAssignmentTurnInReceipt(
            UUID operationId,
            Instant committedAt
    ) {
        return supply(repository -> repository.finalizeAssignmentTurnInReceipt(operationId, committedAt));
    }

    public CompletableFuture<AssignmentTurnInReceipt> settleAssignmentTurnInReceipt(
            UUID operationId,
            Instant settledAt
    ) {
        return supply(repository -> repository.settleAssignmentTurnInReceipt(operationId, settledAt));
    }

    public CompletableFuture<AssignmentTurnInReceipt> cancelAssignmentTurnInReceipt(
            UUID operationId,
            Instant cancelledAt
    ) {
        return supply(repository -> repository.cancelAssignmentTurnInReceipt(operationId, cancelledAt));
    }

    public CompletableFuture<List<AssignmentTurnInReceipt>> unsettledAssignmentTurnInReceipts(
            UUID playerUuid
    ) {
        return supply(repository -> repository.unsettledAssignmentTurnInReceipts(playerUuid));
    }

    @Override
    public void close() {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(10, TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException ex) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }
}
