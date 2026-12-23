package ai.epic.guilds.tools;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import ai.epic.guilds.storage.AsyncGuildRepository;
import ai.epic.guilds.storage.GuildRepository;
import ai.epic.guilds.storage.StorageException;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Queue;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * Covers {@link GuildToolLanes}: what a call gets when the server thread or storage is slow, broken
 * or gone, that a read which nobody waits for any more never starts, and how a change comes to the
 * server thread. {@link GuildToolChangesTest} covers what it finds counted there.
 */
class GuildToolLanesTest {
    private static final Duration SHORT = Duration.ofMillis(100);

    private final Queue<Runnable> serverTurns = new ArrayDeque<>();
    private final AsyncGuildRepository storage = new AsyncGuildRepository(new GuildRepository());
    private final AtomicBoolean started = new AtomicBoolean();

    @AfterEach
    void stop() {
        storage.close();
    }

    @Test
    void handsBackWhatAReadFindsOrThrows() throws Exception {
        GuildToolLanes lanes = new GuildToolLanes(Runnable::run, storage);
        ToolFailure refusal = new ToolFailure(ToolFailure.Code.NOT_FOUND, "nothing there");

        String live = lanes.onServer(() -> "live");
        String storageThread = lanes.fromStorage(repository -> Thread.currentThread().getName());

        assertThat(live).isEqualTo("live");
        assertThat(storageThread).isEqualTo("EpicAI-Guilds-Storage");
        assertThatThrownBy(() -> lanes.onServer(() -> {
            throw refusal;
        })).isSameAs(refusal);
        assertThatThrownBy(() -> lanes.fromStorage(repository -> {
            throw new StorageException("broken", null);
        })).isInstanceOf(StorageException.class);
    }

    @Test
    void givesUpOnABusyServerThreadAndNeverRunsTheReadLater() {
        GuildToolLanes lanes = new GuildToolLanes(serverTurns::add, storage, SHORT);

        ToolFailure busy = failure(() -> lanes.onServer(() -> started.getAndSet(true)));
        serverTurns.forEach(Runnable::run);

        assertThat(busy.code()).isEqualTo(ToolFailure.Code.BUSY);
        assertThat(busy.getMessage()).isEqualTo("The server thread did not answer within 0.1 seconds. "
                + "The server may be starting or overloaded.");
        assertThat(started).isFalse();
    }

    @Test
    void givesUpOnBusyStorageAndNeverRunsTheReadLater() throws Exception {
        GuildToolLanes lanes = new GuildToolLanes(Runnable::run, storage, SHORT);
        CountDownLatch release = new CountDownLatch(1);
        storage.run(repository -> {
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });

        ToolFailure busy = failure(() -> lanes.fromStorage(repository -> started.getAndSet(true)));
        release.countDown();
        storage.barrier().get(5, TimeUnit.SECONDS);

        assertThat(busy.code()).isEqualTo(ToolFailure.Code.BUSY);
        assertThat(started).isFalse();
    }

    @Test
    void saysThatThePluginIsShuttingDownWhenALaneIsGone() {
        GuildToolLanes lanes = new GuildToolLanes(task -> {
            throw new IllegalStateException("plugin disabled");
        }, storage);
        storage.close();

        assertThat(failure(() -> lanes.onServer(() -> "live")).code()).isEqualTo(ToolFailure.Code.NOT_READY);
        assertThat(failure(() -> lanes.fromStorage(repository -> "stored")).code()).isEqualTo(ToolFailure.Code.NOT_READY);
    }

    @Test
    void aChangeRunsOnTheServerThreadAfterStorageHasDoneItsWork() throws Exception {
        GuildToolLanes lanes = new GuildToolLanes(serverTurns::add, storage);
        CountDownLatch release = new CountDownLatch(1);
        storage.run(repository -> {
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
        AtomicReference<Throwable> uncounted = new AtomicReference<>();

        lanes.changes().execute(() -> uncounted.set(catchThrowable(lanes::shopListings)));
        assertThat(serverTurns).as("storage is busy").isEmpty();
        release.countDown();
        storage.barrier().get(5, TimeUnit.SECONDS);

        assertThat(uncounted).as("the server thread has not come to it").hasNullValue();
        serverTurns.remove().run();
        assertThat(uncounted.get()).as("no database is open here, and the change ran nevertheless")
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(lanes::shopListings).as("outside of a change").isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("changes()");
    }

    @Test
    void aChangeIsRejectedWhenThePluginIsShuttingDown() {
        GuildToolLanes lanes = new GuildToolLanes(task -> {
            throw new IllegalStateException("plugin disabled");
        }, storage);
        storage.close();

        assertThatThrownBy(() -> lanes.changes().execute(() -> started.set(true)))
                .isInstanceOf(RejectedExecutionException.class);
        assertThat(started).isFalse();
    }

    @Test
    void anInterruptedCallEndsAtOnce() throws Exception {
        GuildToolLanes lanes = new GuildToolLanes(serverTurns::add, storage);
        AtomicReference<ToolFailure> ended = new AtomicReference<>();
        Thread call = Thread.ofVirtual().start(() -> ended.set(failure(() -> lanes.onServer(() -> started.getAndSet(true)))));

        call.interrupt();

        assertThat(call.join(Duration.ofSeconds(2))).as("it did not wait its four seconds").isTrue();
        assertThat(ended.get().code()).isEqualTo(ToolFailure.Code.NOT_READY);
        serverTurns.forEach(Runnable::run);
        assertThat(started).isFalse();
    }

    private static ToolFailure failure(Callable<?> read) {
        return catchThrowableOfType(ToolFailure.class, read::call);
    }
}
