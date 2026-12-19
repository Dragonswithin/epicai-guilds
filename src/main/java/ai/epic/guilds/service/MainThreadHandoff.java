package ai.epic.guilds.service;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.plugin.IllegalPluginAccessException;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * The one path from storage threads, API callers and later-tick continuations onto the server
 * thread, built so that no continuation vanishes when the plugin is disabled.
 *
 * <p>Bukkit gives no such promise: {@code runTask} throws once the plugin is disabled, and a task
 * it accepted just before that is cancelled without running, because the server thread goes
 * straight into {@code onDisable}. Here the pending queue, not the Bukkit scheduler, owns every
 * action; a scheduled task only pumps the queue. {@code EpicAiGuildsLifecycle.disable} then
 * empties it on the server thread:
 * <ol>
 *   <li>{@link #drain} runs pending actions normally until storage is quiet, so an in-flight
 *       mutation finishes through its usual success or failure path while players are still
 *       online and storage is open.</li>
 *   <li>{@link #close} ends the handoff. Each action still pending takes its {@code whenClosed}
 *       path on the server thread, and any later arrival takes it on the calling thread.</li>
 * </ol>
 * {@link #execute} has no failure path of its own, so its {@code whenClosed} runs the action itself
 * when that is on the server thread: storage is closed by then and refuses the action's next stage,
 * which unwinds through the failure branch the action already has. An {@link #execute} action
 * arriving off the server thread after {@link #close} cannot run safely and is dropped with a
 * warning. That takes storage stuck past both the drain and {@code AsyncGuildRepository.close}.
 * A receipt left behind by any of these stays durable for fresh-join recovery.
 *
 * <p>Thread safety: {@link #execute}, {@link #executeOrElse} and {@link #nextTurn} may be called
 * from any thread; {@link #drain} and {@link #close} belong to the server thread. The queue is
 * FIFO, and an action queued while pumping waits for a later main-thread turn. A {@code whenClosed}
 * action must tolerate running off the server thread. A failing action is logged and never stops
 * the actions behind it.
 */
public final class MainThreadHandoff {
    private static final long IDLE_POLL_MILLIS = 20L;

    /** Reports the outcome of {@link #drain}. {@code remaining} actions wait for {@link #close}. */
    public record DrainResult(boolean quiet, int ran, int remaining) {
    }

    /** What the handoff needs from the server; a port so its lifecycle is testable without one. */
    interface Host {
        boolean onMainThread();

        /** Asks for {@code pump} on a later main-thread turn; false when that can no longer happen. */
        boolean schedule(Runnable pump);

        void logFailure(String message, Throwable failure);
    }

    private record Entry(Runnable action, Runnable whenClosed) {
    }

    private final Host host;
    private final BlockingQueue<Entry> pending = new LinkedBlockingQueue<>();
    private volatile boolean closed;

    MainThreadHandoff(Host host) {
        this.host = Objects.requireNonNull(host, "host");
    }

    /** Binds to a plugin's server thread; a null plugin (unit tests, no server) runs everything inline. */
    public static MainThreadHandoff forPlugin(JavaPlugin plugin) {
        return new MainThreadHandoff(plugin == null ? new InlineHost() : new BukkitHost(plugin));
    }

    /**
     * Runs on the server thread, now when already there. When the handoff ends first, the action
     * still runs if it is on the server thread (see the class comment) and is dropped with a warning
     * if it is not.
     */
    public void execute(Runnable action) {
        Objects.requireNonNull(action, "action");
        executeOrElse(action, () -> {
            if (host.onMainThread()) {
                action.run();
            } else {
                host.logFailure("Dropped a server-thread action after shutdown.", null);
            }
        });
    }

    /** As {@link #execute}, but {@code whenClosed} runs instead if the handoff ends first. */
    public void executeOrElse(Runnable action, Runnable whenClosed) {
        Objects.requireNonNull(action, "action");
        Objects.requireNonNull(whenClosed, "whenClosed");
        if (host.onMainThread()) {
            action.run();
            return;
        }
        enqueue(action, whenClosed);
    }

    /** Always leaves the current main-thread turn first; dropped after {@link #close}. */
    public void nextTurn(Runnable action) {
        Objects.requireNonNull(action, "action");
        enqueue(action, () -> host.logFailure("Dropped a next-turn action after shutdown.", null));
    }

    private void enqueue(Runnable action, Runnable whenClosed) {
        if (closed) {
            runGuarded(whenClosed);
            return;
        }
        pending.add(new Entry(action, whenClosed));
        if (closed) {
            // close() may have emptied the queue before this entry arrived.
            abandonPending();
            return;
        }
        host.schedule(this::pump);
    }

    private void pump() {
        // Only what is pending now: anything these actions queue belongs to a later turn.
        for (int remaining = pending.size(); remaining > 0; remaining--) {
            Entry entry = pending.poll();
            if (entry == null) {
                return;
            }
            runGuarded(closed ? entry.whenClosed() : entry.action());
        }
    }

    /**
     * Runs pending actions on the calling server thread until storage is quiet or {@code timeout}
     * passes. Quiet means a {@code storageBarrier} submitted after the last action ran has finished
     * with nothing left pending: storage runs FIFO on one thread and hands completions off before
     * its next task, so everything that barrier followed has already reached this queue.
     */
    public DrainResult drain(Supplier<? extends CompletableFuture<?>> storageBarrier, Duration timeout) {
        Objects.requireNonNull(storageBarrier, "storageBarrier");
        long deadline = System.nanoTime() + timeout.toNanos();
        CompletableFuture<?> barrier = storageBarrier.get();
        int ran = 0;
        boolean ranSinceBarrier = false;
        while (true) {
            // Read before polling: an entry handed off ahead of the barrier is then visible.
            boolean barrierDone = barrier.isDone();
            Entry entry;
            try {
                entry = barrierDone
                        ? pending.poll()
                        : pending.poll(IDLE_POLL_MILLIS, TimeUnit.MILLISECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return new DrainResult(false, ran, pending.size());
            }
            if (entry != null) {
                runGuarded(entry.action());
                ran++;
                ranSinceBarrier = true;
            } else if (barrierDone) {
                if (!ranSinceBarrier) {
                    return new DrainResult(true, ran, 0);
                }
                barrier = storageBarrier.get();
                ranSinceBarrier = false;
            }
            if (System.nanoTime() - deadline >= 0) {
                return new DrainResult(false, ran, pending.size());
            }
        }
    }

    /** True once no later main-thread turn will come, so nothing may be deferred to one. */
    public boolean isClosed() {
        return closed;
    }

    /** Ends the handoff: every action still pending, and every later arrival, takes {@code whenClosed}. */
    public void close() {
        closed = true;
        abandonPending();
    }

    private void abandonPending() {
        for (Entry entry = pending.poll(); entry != null; entry = pending.poll()) {
            runGuarded(entry.whenClosed());
        }
    }

    private void runGuarded(Runnable action) {
        try {
            action.run();
        } catch (RuntimeException ex) {
            host.logFailure("A server-thread action failed.", ex);
        }
    }

    private static final class BukkitHost implements Host {
        private final JavaPlugin plugin;

        private BukkitHost(JavaPlugin plugin) {
            this.plugin = plugin;
        }

        @Override
        public boolean onMainThread() {
            return Bukkit.isPrimaryThread();
        }

        @Override
        public boolean schedule(Runnable pump) {
            if (!plugin.isEnabled()) {
                return false;
            }
            try {
                Bukkit.getScheduler().runTask(plugin, pump);
                return true;
            } catch (IllegalPluginAccessException ex) {
                // Disabled between the check and the call; the entry waits for the drain.
                return false;
            }
        }

        @Override
        public void logFailure(String message, Throwable failure) {
            plugin.getLogger().log(Level.WARNING, message, failure);
        }
    }

    private static final class InlineHost implements Host {
        @Override
        public boolean onMainThread() {
            return true;
        }

        @Override
        public boolean schedule(Runnable pump) {
            pump.run();
            return true;
        }

        @Override
        public void logFailure(String message, Throwable failure) {
            // No server and no plugin logger; a failing action surfaces through its own test.
        }
    }
}
