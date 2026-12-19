package ai.epic.guilds.acceptance;

import ai.epic.guilds.api.GuildApiCallback;
import ai.epic.guilds.api.GuildApiResponse;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * One run of the Scope 5 trusted-API probe over one {@link TrustedProbeDomain}, the live gate that
 * a real server answers a trusted caller the way the local suites say it does:
 * <ol>
 *   <li>{@code baseline}: read the state.</li>
 *   <li>{@code first}: the mutation, under a new operation ID.</li>
 *   <li>{@code replay}: the same call again, which must repeat nothing.</li>
 *   <li>{@code conflict}: that ID with a changed payload, which must change nothing.</li>
 *   <li>{@code committed-read}: read the state, and decide whether anything needs undoing.</li>
 *   <li>{@code restore}: undo it under a new ID, retrying once with that same ID, which the
 *       public API's retry contract makes safe.</li>
 *   <li>{@code final-read}: read the state back.</li>
 * </ol>
 *
 * <p>This class records what each step answered and does not judge it, apart from the two calls a
 * safe run depends on: a {@code first} that did not answer {@code ok} goes straight to
 * {@code committed-read}, because a replay of a mutation that never ran would itself be a first
 * attempt, and {@code committed-read} decides between restoring and leaving the state alone. State
 * that is neither the baseline nor the baseline plus one mutation is never touched: the run ends
 * with {@code restored=false} and the operator looks. {@code scripts/guilds_acceptance_probe.py}
 * passes or fails the finished run.
 *
 * <p>Threading: starts on the server thread, and every completion is returned there through
 * {@code onMain}. A step that does not answer in {@value #STEP_TIMEOUT_TICKS} ticks ends the run
 * with {@code restored=false}, because it may still commit; its late answer is ignored. State is
 * memory only and a restart abandons a run, so a run must not span one: {@code status} keeps
 * {@code restartReady} false while it is running. Retained operation records are not cleaned up,
 * by contract, and need no cleanup.
 *
 * @param <S> the domain's public snapshot
 */
final class TrustedProbe<S> {
    static final long STEP_TIMEOUT_TICKS = 200L;

    private final long sequence;
    private final TrustedProbeDomain<S> domain;
    private final SnapshotCollector.Ticks ticks;
    private final Consumer<Runnable> onMain;
    private final Consumer<TrustedProbe<?>> finished;
    private final UUID operationId = UUID.randomUUID();
    private final UUID restoreOperationId = UUID.randomUUID();
    private final String source;
    private final String restoreSource;
    private final ProbeEventTally tally;
    private final List<Map<String, Object>> steps = new ArrayList<>();
    private Object currentStep;
    private S baseline;
    private boolean finishedRun;
    private boolean restored;
    private String stopped;

    TrustedProbe(
            long sequence,
            TrustedProbeDomain<S> domain,
            SnapshotCollector.Ticks ticks,
            Consumer<Runnable> onMain,
            Consumer<TrustedProbe<?>> finished
    ) {
        this.sequence = sequence;
        this.domain = Objects.requireNonNull(domain, "domain");
        this.ticks = Objects.requireNonNull(ticks, "ticks");
        this.onMain = Objects.requireNonNull(onMain, "onMain");
        this.finished = Objects.requireNonNull(finished, "finished");
        this.source = "guilds-acceptance-probe:" + operationId;
        this.restoreSource = source + ":restore";
        this.tally = new ProbeEventTally(source, restoreSource);
    }

    TrustedProbeDomain<S> domain() {
        return domain;
    }

    ProbeEventTally tally() {
        return tally;
    }

    /** Whether a finished run left the state as it found it, or found nothing to undo. */
    boolean restored() {
        return restored;
    }

    /** Why the run ended early, or null. */
    String stopped() {
        return stopped;
    }

    void start() {
        call("baseline", domain::read, this::afterBaseline);
    }

    /** The run as evidence; complete once {@code status} is {@code FINISHED}. */
    Map<String, Object> toJson() {
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("status", finishedRun ? "FINISHED" : "RUNNING");
        json.put("sequence", sequence);
        json.put("domain", domain.name());
        json.put("target", domain.target());
        json.put("operationId", operationId.toString());
        json.put("restoreOperationId", restoreOperationId.toString());
        json.put("source", source);
        json.put("steps", List.copyOf(steps));
        json.put("events", tally.toJson());
        json.put("restored", restored);
        json.put("stopped", stopped);
        return json;
    }

    private void afterBaseline(GuildApiResponse<S> response) {
        if (!answered(response)) {
            // Nothing has been attempted, so the state is as it was found.
            finish(true, "the baseline read failed: " + response.result().code());
            return;
        }
        baseline = response.value();
        String refusal = domain.refusal(baseline);
        if (refusal != null) {
            finish(true, refusal);
            return;
        }
        call("first", answer -> domain.mutate(operationId, baseline, source, answer), first -> {
            if (first.success() && "ok".equals(first.result().code())) {
                replay();
            } else {
                settle();
            }
        });
    }

    private void replay() {
        call("replay", answer -> domain.mutate(operationId, baseline, source, answer), ignored -> conflict());
    }

    private void conflict() {
        call("conflict", answer -> domain.conflict(operationId, baseline, source, answer), ignored -> settle());
    }

    private void settle() {
        call("committed-read", domain::read, current -> {
            if (!answered(current)) {
                finish(false, "could not read the state to restore it: " + current.result().code());
            } else if (domain.unchanged(current.value(), baseline)) {
                finish(true, null);
            } else if (domain.committed(current.value(), baseline)) {
                restore("restore", false);
            } else {
                finish(false, "the state is neither the baseline nor the baseline plus one mutation");
            }
        });
    }

    private void restore(String step, boolean retried) {
        call(step, answer -> domain.restore(restoreOperationId, restoreSource, answer), answer -> {
            if (answered(answer) || retried) {
                call("final-read", domain::read, last -> finish(
                        answered(last) && domain.unchanged(last.value(), baseline), null));
            } else {
                restore("restore-retry", true);
            }
        });
    }

    private boolean answered(GuildApiResponse<S> response) {
        return response.success() && response.value() != null;
    }

    /** Runs one API call under the step timeout; only this step's answer may continue the run. */
    private void call(
            String step,
            Consumer<GuildApiCallback<S>> action,
            Consumer<GuildApiResponse<S>> next
    ) {
        Object token = new Object();
        currentStep = token;
        ticks.after(STEP_TIMEOUT_TICKS, () -> {
            if (currentStep == token) {
                currentStep = null;
                finish(false, step + " did not answer");
            }
        });
        try {
            action.accept(response -> onMain.accept(() -> {
                if (currentStep == token) {
                    currentStep = null;
                    record(step, response);
                    next.accept(response);
                }
            }));
        } catch (RuntimeException ex) {
            if (currentStep == token) {
                currentStep = null;
                finish(false, step + " threw: " + ex.getMessage());
            }
        }
    }

    private void record(String step, GuildApiResponse<S> response) {
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("step", step);
        json.put("success", response.success());
        json.put("code", response.result().code());
        json.put("message", response.result().message());
        json.put("state", response.value() == null ? null : domain.json(response.value()));
        json.put("cache", domain.cacheJson());
        steps.add(json);
    }

    private void finish(boolean stateRestored, String reason) {
        finishedRun = true;
        restored = stateRestored;
        stopped = reason;
        finished.accept(this);
    }
}
