package ai.epic.guilds.tools;

import ai.epic.guilds.domain.GuildShopListings;
import ai.epic.guilds.storage.AsyncGuildRepository;
import ai.epic.guilds.storage.GuildRepository;
import java.time.Duration;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;

/**
 * Takes one AI call to the two places that own guild state: the server thread, which owns the
 * services, their caches, Core and Bukkit, and the storage thread of {@link AsyncGuildRepository},
 * which every read and write of {@code guilds.db} queues on.
 *
 * <p>A call runs on its own thread ({@link ToolCatalog.Lane#WORKER}) and waits here, so neither
 * owner ever waits for the other or for a caller. Each wait is bounded, and the three that the
 * longest operation needs fit in the time {@link ToolSocket} keeps a connection open. A read that
 * nobody waits for any more is cancelled and never starts. When the plugin is being disabled the
 * socket interrupts the call, and the waits end as {@code not_ready}.
 *
 * <p>What a read returns must be immutable: the caller goes on using it on its own thread.
 *
 * <p>A change is planned and made on the server thread, which may not wait for storage. It finds what
 * it needs in memory, except the Guild Shops' stock. {@link #changes} therefore takes every change
 * past the storage thread first, which counts the stock for it.
 */
public final class GuildToolLanes {
    private static final Duration WAIT = Duration.ofSeconds(4);

    private final Executor serverThread;
    private final AsyncGuildRepository storage;
    private final Duration wait;
    /** What storage counted for the change that is running now. Server thread only, and null between changes. */
    private Counted counted;

    /**
     * Creates the lanes.
     *
     * @param serverThread runs a task on the server thread, or throws when the plugin is disabled
     * @param storage the plugin's storage thread
     */
    public GuildToolLanes(Executor serverThread, AsyncGuildRepository storage) {
        this(serverThread, storage, WAIT);
    }

    /** As the public constructor, with the time each read may take, for tests. */
    GuildToolLanes(Executor serverThread, AsyncGuildRepository storage, Duration wait) {
        this.serverThread = serverThread;
        this.storage = storage;
        this.wait = wait;
    }

    /**
     * Reads live plugin state.
     *
     * @param read a short lookup that changes nothing
     * @return what it found
     * @throws ToolFailure {@code busy} when the server thread does not get to it in time, or
     *     {@code not_ready} when the plugin is shutting down
     * @throws Exception whatever the read itself throws
     */
    <T> T onServer(Callable<T> read) throws Exception {
        FutureTask<T> task = new FutureTask<>(read);
        try {
            serverThread.execute(task);
        } catch (RuntimeException disabled) {
            throw closing();
        }
        return await(task, "The server thread", "The server may be starting or overloaded.");
    }

    /**
     * Reads {@code guilds.db}.
     *
     * @param read one or more reads, run together so that no write comes between them
     * @return what it found
     * @throws ToolFailure {@code busy} when storage does not get to it in time, or {@code not_ready}
     *     when the plugin is shutting down
     * @throws Exception whatever the read itself throws, normally a {@code StorageException}
     */
    <T> T fromStorage(Function<GuildRepository, T> read) throws Exception {
        return await(storage.supply(read), "Guild storage", "Other guild work may be waiting for the disk.");
    }

    /**
     * The way of a change to the server thread, for {@link ToolSocket}. Storage does its waiting work
     * first and then counts the Guild Shops' listings, so a change is planned on what earlier ones have
     * saved. When storage cannot count them, the change runs all the same: only {@link #shopListings}
     * fails then.
     *
     * @return runs a task on the server thread, or throws when the plugin is disabled
     */
    public Executor changes() {
        return change -> {
            CompletableFuture<Object> handedOver = storage.supply(GuildRepository::shopListings).handle((shops, failure) -> {
                serverThread.execute(() -> {
                    counted = new Counted(shops, failure);
                    try {
                        change.run();
                    } finally {
                        counted = null;
                    }
                });
                return null;
            });
            if (handedOver.isCompletedExceptionally()) {
                throw new RejectedExecutionException("The plugin is shutting down");
            }
        };
    }

    /**
     * What the Guild Shops had in stock right before the change that asks, which came by {@link #changes}.
     *
     * @throws Exception why storage could not count it, normally a {@code StorageException}
     */
    GuildShopListings shopListings() throws Exception {
        if (counted == null) {
            throw new IllegalStateException("The Guild Shops are counted only for a change that came by changes()");
        }
        if (counted.failure() == null) {
            return counted.shops();
        }
        throw counted.failure().getCause() instanceof Exception cause ? cause : new IllegalStateException(counted.failure());
    }

    private record Counted(GuildShopListings shops, Throwable failure) {
    }

    private <T> T await(Future<T> answer, String owner, String why) throws Exception {
        try {
            return answer.get(wait.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException late) {
            answer.cancel(false);
            throw new ToolFailure(ToolFailure.Code.BUSY,
                    owner + " did not answer within " + wait.toMillis() / 1000D + " seconds. " + why);
        } catch (InterruptedException interrupted) {
            answer.cancel(false);
            throw closing();
        } catch (ExecutionException broken) {
            if (broken.getCause() instanceof RejectedExecutionException) {
                throw closing();
            }
            if (broken.getCause() instanceof Exception failure) {
                throw failure;
            }
            throw broken;
        }
    }

    private static ToolFailure closing() {
        return new ToolFailure(ToolFailure.Code.NOT_READY, "The plugin is shutting down");
    }
}
