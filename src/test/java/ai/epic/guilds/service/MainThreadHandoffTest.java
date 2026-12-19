package ai.epic.guilds.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;

/**
 * Proves {@link MainThreadHandoff}'s ordering and shutdown contract against a scripted host: the
 * queue, not the Bukkit scheduler, owns each action, so a cancelled or refused pump loses nothing.
 */
class MainThreadHandoffTest {
    private final ScriptedHost host = new ScriptedHost();
    private final MainThreadHandoff handoff = new MainThreadHandoff(host);
    private final List<String> ran = new ArrayList<>();

    @Test
    void runsInlineOnTheMainThreadAndThroughTheSchedulerOffIt() {
        handoff.execute(() -> ran.add("inline"));
        assertThat(ran).containsExactly("inline");

        host.onMain = false;
        handoff.execute(() -> ran.add("scheduled"));
        assertThat(ran).containsExactly("inline");

        host.runScheduled();
        assertThat(ran).containsExactly("inline", "scheduled");
    }

    @Test
    void nextTurnLeavesTheCurrentTurnEvenOnTheMainThread() {
        handoff.nextTurn(() -> ran.add("later"));
        ran.add("now");

        host.runScheduled();

        assertThat(ran).containsExactly("now", "later");
    }

    @Test
    void actionQueuedWhilePumpingWaitsForTheNextPump() {
        handoff.nextTurn(() -> {
            ran.add("first");
            handoff.nextTurn(() -> ran.add("second"));
        });

        host.runOneScheduled();
        assertThat(ran).containsExactly("first");

        host.runScheduled();
        assertThat(ran).containsExactly("first", "second");
    }

    @Test
    void drainRunsAnActionWhosePumpBukkitCancelled() {
        host.onMain = false;
        handoff.execute(() -> ran.add("accepted before disable"));
        host.cancelScheduled();
        host.onMain = true;

        MainThreadHandoff.DrainResult result =
                handoff.drain(() -> CompletableFuture.completedFuture(null), Duration.ofSeconds(1));

        assertThat(ran).containsExactly("accepted before disable");
        assertThat(result.quiet()).isTrue();
        assertThat(result.ran()).isEqualTo(1);
    }

    @Test
    void drainRunsAnActionTheSchedulerRefused() {
        host.accepts = false;
        host.onMain = false;
        handoff.execute(() -> ran.add("refused"));
        host.onMain = true;

        handoff.drain(() -> CompletableFuture.completedFuture(null), Duration.ofSeconds(1));

        assertThat(ran).containsExactly("refused");
    }

    @Test
    void drainReissuesTheBarrierForWorkTheActionsStarted() {
        host.accepts = false;
        handoff.nextTurn(() -> ran.add("one"));
        List<CompletableFuture<Void>> barriers = new ArrayList<>();

        MainThreadHandoff.DrainResult result = handoff.drain(() -> {
            CompletableFuture<Void> barrier = CompletableFuture.completedFuture(null);
            barriers.add(barrier);
            return barrier;
        }, Duration.ofSeconds(1));

        assertThat(result.quiet()).isTrue();
        assertThat(barriers).hasSize(2);
    }

    @Test
    void drainReportsTimeoutWhileStorageStaysBusyAndLeavesTheRest() {
        host.accepts = false;
        handoff.nextTurn(() -> {
            ran.add("first");
            handoff.nextTurn(() -> {
            });
        });

        MainThreadHandoff.DrainResult result = handoff.drain(CompletableFuture::new, Duration.ofMillis(60));

        assertThat(result.quiet()).isFalse();
        assertThat(ran).contains("first");
    }

    @Test
    void failingActionDoesNotStopTheDrain() {
        host.accepts = false;
        handoff.nextTurn(() -> {
            throw new IllegalStateException("broken");
        });
        handoff.nextTurn(() -> ran.add("survivor"));

        handoff.drain(() -> CompletableFuture.completedFuture(null), Duration.ofSeconds(1));

        assertThat(ran).containsExactly("survivor");
        assertThat(host.failures).hasSize(1);
    }

    @Test
    void closeSendsPendingActionsDownTheirClosedPath() {
        host.accepts = false;
        host.onMain = false;
        handoff.executeOrElse(() -> ran.add("action"), () -> ran.add("closed path"));
        host.onMain = true;

        handoff.close();

        assertThat(ran).containsExactly("closed path");
    }

    @Test
    void offThreadArrivalAfterCloseTakesItsClosedPathImmediately() {
        handoff.close();
        host.onMain = false;

        handoff.executeOrElse(() -> ran.add("action"), () -> ran.add("closed path"));

        assertThat(ran).containsExactly("closed path");
    }

    @Test
    void closeRunsPendingExecuteActionsOnTheServerThread() {
        host.onMain = false;
        handoff.execute(() -> ran.add("action"));
        host.onMain = true;

        handoff.close();

        assertThat(ran).containsExactly("action");
    }

    @Test
    void executeArrivingOffTheServerThreadAfterCloseIsDropped() {
        handoff.close();
        host.onMain = false;

        handoff.execute(() -> ran.add("action"));

        assertThat(ran).isEmpty();
        assertThat(handoff.isClosed()).isTrue();
    }

    @Test
    void pumpAlreadyScheduledAtCloseTakesNoNormalPath() {
        host.onMain = false;
        handoff.executeOrElse(() -> ran.add("action"), () -> ran.add("closed path"));
        handoff.close();

        host.runScheduled();

        assertThat(ran).containsExactly("closed path");
    }

    private static final class ScriptedHost implements MainThreadHandoff.Host {
        private final Deque<Runnable> scheduled = new ArrayDeque<>();
        private final List<Throwable> failures = new ArrayList<>();
        private boolean onMain = true;
        private boolean accepts = true;

        @Override
        public boolean onMainThread() {
            return onMain;
        }

        @Override
        public boolean schedule(Runnable pump) {
            if (accepts) {
                scheduled.add(pump);
            }
            return accepts;
        }

        @Override
        public void logFailure(String message, Throwable failure) {
            if (failure != null) {
                failures.add(failure);
            }
        }

        private void runOneScheduled() {
            scheduled.remove().run();
        }

        private void runScheduled() {
            while (!scheduled.isEmpty()) {
                scheduled.remove().run();
            }
        }

        private void cancelScheduled() {
            scheduled.clear();
        }
    }
}
