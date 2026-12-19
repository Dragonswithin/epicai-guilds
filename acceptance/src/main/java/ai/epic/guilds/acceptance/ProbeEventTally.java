package ai.epic.guilds.acceptance;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Counts what EpicAI Guilds published during one {@link TrustedProbe} run, by source. A run tags
 * its mutation and its restore with their own sources, so a replay or a conflict that repeated an
 * event shows up as a count of two, and anything else touching the run's target lands in
 * {@code foreign}. {@code scripts/guilds_acceptance_probe.py} judges the counts and payloads.
 *
 * <p>"Attempt" is a cancellable event, which fires before the commit, and "committed" is the
 * notification after it. Only the stock domain has the second. Filled by
 * {@link TrustedProbeListener} on the server thread and read there; the run owns it.
 */
final class ProbeEventTally {
    private static final class Bucket {
        private int attempts;
        private int committed;
        private Map<String, Object> attemptPayload;
        private Map<String, Object> committedPayload;

        private Map<String, Object> toJson() {
            Map<String, Object> json = new LinkedHashMap<>();
            json.put("attempts", attempts);
            json.put("committed", committed);
            json.put("attemptPayload", attemptPayload);
            json.put("committedPayload", committedPayload);
            return json;
        }
    }

    private final String source;
    private final String restoreSource;
    private final Bucket mutation = new Bucket();
    private final Bucket restore = new Bucket();
    private final List<String> foreign = new ArrayList<>();

    ProbeEventTally(String source, String restoreSource) {
        this.source = Objects.requireNonNull(source, "source");
        this.restoreSource = Objects.requireNonNull(restoreSource, "restoreSource");
    }

    void attempt(String eventSource, Map<String, Object> payload) {
        Bucket bucket = bucket(eventSource, "an attempt");
        if (bucket != null) {
            bucket.attempts++;
            bucket.attemptPayload = payload;
        }
    }

    void committed(String eventSource, Map<String, Object> payload) {
        Bucket bucket = bucket(eventSource, "a commit");
        if (bucket != null) {
            bucket.committed++;
            bucket.committedPayload = payload;
        }
    }

    void foreign(String what) {
        foreign.add(what);
    }

    Map<String, Object> toJson() {
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("mutation", mutation.toJson());
        json.put("restore", restore.toJson());
        json.put("foreign", List.copyOf(foreign));
        return json;
    }

    private Bucket bucket(String eventSource, String what) {
        if (source.equals(eventSource)) {
            return mutation;
        }
        if (restoreSource.equals(eventSource)) {
            return restore;
        }
        foreign.add(what + " from " + eventSource);
        return null;
    }
}
