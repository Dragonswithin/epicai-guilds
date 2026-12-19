package ai.epic.guilds.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import ai.epic.guilds.api.GuildApiCallback;
import ai.epic.guilds.api.GuildApiResponse;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The sequence's own decisions, on a domain whose state is one integer: where it stops, when it
 * restores, and when it refuses to touch state it cannot account for. {@code
 * TrustedProbeRealStackTest} covers what production answers.
 */
class TrustedProbeTest {
    private static final int BASELINE = 10;

    /** Answers from a script when one is queued, and otherwise does what a healthy API does. */
    private class IntDomain implements TrustedProbeDomain<Integer> {
        private int state = BASELINE;
        private UUID committedId;
        private final Deque<GuildApiResponse<Integer>> scripted = new ArrayDeque<>();
        private final List<UUID> restoreIds = new ArrayList<>();
        private boolean silent;
        private RuntimeException throwing;

        private void answer(GuildApiCallback<Integer> done, GuildApiResponse<Integer> healthy) {
            if (throwing != null) {
                throw throwing;
            }
            if (silent) {
                late = done;
                return;
            }
            done.complete(scripted.isEmpty() ? healthy : scripted.removeFirst());
        }

        @Override
        public String name() {
            return "int";
        }

        @Override
        public String target() {
            return "state";
        }

        @Override
        public void read(GuildApiCallback<Integer> done) {
            answer(done, GuildApiResponse.ok("ok", "", state));
        }

        @Override
        public String refusal(Integer baseline) {
            return refusal;
        }

        @Override
        public boolean committed(Integer current, Integer baseline) {
            return current == baseline + 1;
        }

        @Override
        public boolean unchanged(Integer current, Integer baseline) {
            return current.equals(baseline);
        }

        @Override
        public void mutate(UUID operationId, Integer baseline, String source, GuildApiCallback<Integer> done) {
            if (operationId.equals(committedId)) {
                answer(done, GuildApiResponse.ok("replayed", "", state));
                return;
            }
            committedId = operationId;
            state++;
            answer(done, GuildApiResponse.ok("ok", "", state));
        }

        @Override
        public void conflict(UUID operationId, Integer baseline, String source, GuildApiCallback<Integer> done) {
            answer(done, GuildApiResponse.fail("operation_id_conflict", ""));
        }

        @Override
        public void restore(UUID operationId, String source, GuildApiCallback<Integer> done) {
            restoreIds.add(operationId);
            state--;
            answer(done, GuildApiResponse.ok("ok", "", state));
        }

        @Override
        public Map<String, Object> json(Integer value) {
            return Map.of("value", value);
        }
    }

    private final IntDomain domain = new IntDomain();
    private final List<Runnable> timeouts = new ArrayList<>();
    private final List<TrustedProbe<?>> finished = new ArrayList<>();
    private String refusal;
    private GuildApiCallback<Integer> late;

    private TrustedProbe<Integer> probe() {
        return new TrustedProbe<>(1L, domain, (ticks, task) -> timeouts.add(task), Runnable::run, finished::add);
    }

    private Map<String, Object> run() {
        TrustedProbe<Integer> probe = probe();
        probe.start();
        return probe.toJson();
    }

    @SuppressWarnings("unchecked")
    private static List<String> steps(Map<String, Object> result) {
        return ((List<Map<String, Object>>) result.get("steps")).stream()
                .map(step -> (String) step.get("step"))
                .toList();
    }

    @Test
    void aHealthyRunTakesEveryStepAndRestores() {
        Map<String, Object> result = run();

        assertThat(steps(result)).containsExactly(
                "baseline", "first", "replay", "conflict", "committed-read", "restore", "final-read");
        assertThat(result).containsEntry("status", "FINISHED").containsEntry("restored", true);
        assertThat(result.get("stopped")).isNull();
        assertThat(domain.state).isEqualTo(BASELINE);
        assertThat(finished).hasSize(1);
    }

    @Test
    void theRestoreUsesItsOwnOperationAndSource() {
        Map<String, Object> result = run();

        assertThat(domain.restoreIds).singleElement()
                .isEqualTo(UUID.fromString((String) result.get("restoreOperationId")))
                .isNotEqualTo(UUID.fromString((String) result.get("operationId")));
    }

    @Test
    void aFailedBaselineReadAttemptsNothing() {
        domain.scripted.add(GuildApiResponse.fail("storage_error", ""));

        Map<String, Object> result = run();

        assertThat(steps(result)).containsExactly("baseline");
        assertThat(result).containsEntry("restored", true);
        assertThat((String) result.get("stopped")).contains("storage_error");
        assertThat(domain.committedId).isNull();
    }

    @Test
    void aRefusedBaselineAttemptsNothing() {
        refusal = "the player is not in a guild";

        Map<String, Object> result = run();

        assertThat(result).containsEntry("stopped", refusal).containsEntry("restored", true);
        assertThat(domain.committedId).isNull();
    }

    @Test
    void aFirstThatFailedCleanlySkipsTheReplayAndFindsNothingToRestore() {
        TrustedProbe<Integer> probe = new TrustedProbe<>(1L, new IntDomain() {
            @Override
            public void mutate(UUID operationId, Integer baseline, String source, GuildApiCallback<Integer> done) {
                done.complete(GuildApiResponse.fail("cancelled", ""));
            }
        }, (ticks, task) -> { }, Runnable::run, finished::add);
        probe.start();

        assertThat(steps(probe.toJson())).containsExactly("baseline", "first", "committed-read");
        assertThat(probe.toJson()).containsEntry("restored", true);
    }

    @Test
    void aFirstThatFailedButCommittedIsRestoredWithoutAReplay() {
        domain.scripted.add(GuildApiResponse.ok("ok", "", BASELINE));
        domain.scripted.add(GuildApiResponse.fail("storage_error", ""));

        Map<String, Object> result = run();

        assertThat(steps(result)).containsExactly("baseline", "first", "committed-read", "restore", "final-read");
        assertThat(result).containsEntry("restored", true);
        assertThat(domain.state).isEqualTo(BASELINE);
    }

    @Test
    void aReplayThatRanAgainIsNeverRestoredBlind() {
        TrustedProbe<Integer> probe = new TrustedProbe<>(1L, new IntDomain() {
            private boolean applied;

            @Override
            public void read(GuildApiCallback<Integer> done) {
                done.complete(GuildApiResponse.ok("ok", "", applied ? BASELINE + 2 : BASELINE));
            }

            @Override
            public void mutate(UUID operationId, Integer baseline, String source, GuildApiCallback<Integer> done) {
                applied = true;
                done.complete(GuildApiResponse.ok("ok", "", BASELINE + 1));
            }
        }, (ticks, task) -> { }, Runnable::run, finished::add);
        probe.start();

        assertThat(steps(probe.toJson())).endsWith("committed-read").doesNotContain("restore");
        assertThat(probe.toJson()).containsEntry("restored", false);
        assertThat((String) probe.toJson().get("stopped")).contains("neither");
    }

    @Test
    void anUnreadableStateIsNotRestored() {
        domain.scripted.addAll(List.of(
                GuildApiResponse.ok("ok", "", BASELINE),
                GuildApiResponse.ok("ok", "", BASELINE + 1),
                GuildApiResponse.ok("replayed", "", BASELINE + 1),
                GuildApiResponse.fail("operation_id_conflict", ""),
                GuildApiResponse.fail("storage_error", "")));

        Map<String, Object> result = run();

        assertThat(result).containsEntry("restored", false);
        assertThat((String) result.get("stopped")).contains("could not read");
        assertThat(domain.restoreIds).isEmpty();
    }

    @Test
    void aFailedRestoreIsRetriedOnceWithTheSameOperation() {
        domain.scripted.addAll(List.of(
                GuildApiResponse.ok("ok", "", BASELINE),
                GuildApiResponse.ok("ok", "", BASELINE + 1),
                GuildApiResponse.ok("replayed", "", BASELINE + 1),
                GuildApiResponse.fail("operation_id_conflict", ""),
                GuildApiResponse.ok("ok", "", BASELINE + 1),
                GuildApiResponse.fail("storage_error", "")));

        Map<String, Object> result = run();

        assertThat(steps(result)).contains("restore", "restore-retry", "final-read");
        assertThat(domain.restoreIds).hasSize(2);
        assertThat(domain.restoreIds.get(1)).isEqualTo(domain.restoreIds.get(0));
    }

    @Test
    void aSecondFailedRestoreStillReadsTheStateToReportIt() {
        domain.scripted.addAll(List.of(
                GuildApiResponse.ok("ok", "", BASELINE),
                GuildApiResponse.ok("ok", "", BASELINE + 1),
                GuildApiResponse.ok("replayed", "", BASELINE + 1),
                GuildApiResponse.fail("operation_id_conflict", ""),
                GuildApiResponse.ok("ok", "", BASELINE + 1),
                GuildApiResponse.fail("storage_error", ""),
                GuildApiResponse.fail("storage_error", ""),
                GuildApiResponse.ok("ok", "", BASELINE + 1)));

        Map<String, Object> result = run();

        assertThat(steps(result)).endsWith("restore", "restore-retry", "final-read");
        assertThat(result).containsEntry("restored", false);
    }

    @Test
    void aStepThatNeverAnswersEndsTheRunUnrestoredAndItsLateAnswerIsIgnored() {
        TrustedProbe<Integer> probe = probe();
        domain.silent = true;
        probe.start();

        assertThat(finished).isEmpty();
        assertThat(probe.toJson()).containsEntry("status", "RUNNING");
        timeouts.getLast().run();

        assertThat(probe.toJson()).containsEntry("status", "FINISHED").containsEntry("restored", false);
        assertThat((String) probe.toJson().get("stopped")).contains("baseline did not answer");
        late.complete(GuildApiResponse.ok("ok", "", BASELINE));
        assertThat(steps(probe.toJson())).isEmpty();
        assertThat(finished).hasSize(1);
    }

    @Test
    void anEarlierStepsTimerCannotEndALaterStep() {
        TrustedProbe<Integer> probe = probe();
        probe.start();

        timeouts.forEach(Runnable::run);

        assertThat(probe.toJson()).containsEntry("restored", true);
        assertThat(probe.toJson().get("stopped")).isNull();
    }

    @Test
    void aCallThatThrowsEndsTheRunUnrestored() {
        domain.throwing = new IllegalStateException("broken");

        Map<String, Object> result = run();

        assertThat(result).containsEntry("restored", false);
        assertThat((String) result.get("stopped")).contains("baseline threw: broken");
    }

    @Test
    void aCompletionOffTheServerThreadWaitsForIt() {
        List<Runnable> queued = new ArrayList<>();
        TrustedProbe<Integer> probe = new TrustedProbe<>(1L, domain, (ticks, task) -> { }, queued::add, finished::add);

        probe.start();

        assertThat(steps(probe.toJson())).isEmpty();
        while (!queued.isEmpty()) {
            queued.removeFirst().run();
        }
        assertThat(probe.toJson()).containsEntry("status", "FINISHED").containsEntry("restored", true);
    }
}
