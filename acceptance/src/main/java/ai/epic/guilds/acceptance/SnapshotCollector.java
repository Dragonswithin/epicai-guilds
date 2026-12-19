package ai.epic.guilds.acceptance;

import java.sql.SQLException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.logging.Logger;

/**
 * Captures receipts, player rows and player-data markers as one consistent snapshot, the Scope 3
 * evidence for {@code the external test driver}.
 *
 * <p>Those facts have three owners. SQLite owns receipts and rows, the player owns markers and
 * inventory on the server thread, and the public API answers over the storage thread. No single
 * read can cover all three, so one attempt brackets them:
 * <ol>
 *   <li>Sample the player and the event counters on the server thread, and open a read-only
 *       database view and note its {@code data_version}.</li>
 *   <li>Read the public member and Assignments, which spans ticks.</li>
 *   <li>Back on the server thread, in one tick, sample the player and counters again and read
 *       every row in one SQLite read transaction.</li>
 * </ol>
 * The attempt is {@code consistent} only when nothing moved across the bracket: the same session
 * and player sample, the same event counters, and an unchanged {@code data_version}, which only
 * another connection's commit can change. Everything in it then describes one quiescent state.
 * An attempt that saw movement retries up to {@value #MAX_ATTEMPTS} times, then reports
 * {@code FAIL} with its last capture; it never returns a mixed view as a pass.
 *
 * <p>An offline player has no sample, so such a snapshot carries rows only. A completion that
 * outlives its attempt's {@value #READ_TIMEOUT_TICKS}-tick timeout is ignored. Threading: every
 * method runs on the server thread, with {@link MemberReads} completing there too. Cleanup: each
 * attempt owns its view and closes it on every path. Results stay in memory, newest only.
 */
final class SnapshotCollector {
    static final int MAX_ATTEMPTS = 3;
    static final long RETRY_TICKS = 10L;
    static final long READ_TIMEOUT_TICKS = 200L;

    /** Runs work on the server thread after a delay. */
    @FunctionalInterface
    interface Ticks {
        void after(long ticks, Runnable task);
    }

    private record Request(long sequence, UUID player, String label) {
    }

    private final String bootId;
    private final Clock clock;
    private final PlayerProbe probe;
    private final MemberReads reads;
    private final GuildsDatabaseView.Source database;
    private final Supplier<Map<String, Object>> events;
    private final Ticks ticks;
    private final Logger logger;
    private long sequence;
    private boolean running;
    private Object currentAttempt;
    private Map<String, Object> latest;

    SnapshotCollector(
            String bootId,
            Clock clock,
            PlayerProbe probe,
            MemberReads reads,
            GuildsDatabaseView.Source database,
            Supplier<Map<String, Object>> events,
            Ticks ticks,
            Logger logger
    ) {
        this.bootId = Objects.requireNonNull(bootId, "bootId");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.probe = Objects.requireNonNull(probe, "probe");
        this.reads = Objects.requireNonNull(reads, "reads");
        this.database = Objects.requireNonNull(database, "database");
        this.events = Objects.requireNonNull(events, "events");
        this.ticks = Objects.requireNonNull(ticks, "ticks");
        this.logger = Objects.requireNonNull(logger, "logger");
    }

    boolean running() {
        return running;
    }

    long sequence() {
        return sequence;
    }

    /** The newest finished capture, or a {@code RUNNING} or {@code NONE} status. */
    Map<String, Object> latest() {
        if (running) {
            return status("RUNNING", sequence);
        }
        return latest == null ? status("NONE", sequence) : latest;
    }

    /** Begins one capture and returns its sequence; refuses while another runs. */
    long start(UUID player, String label) {
        if (running) {
            throw new IllegalStateException("a snapshot is already running");
        }
        running = true;
        sequence++;
        attempt(new Request(sequence, Objects.requireNonNull(player, "player"), label), 1);
        return sequence;
    }

    private void attempt(Request request, int attempt) {
        Object token = new Object();
        currentAttempt = token;
        PlayerSample first;
        Map<String, Object> firstEvents;
        GuildsDatabaseView view;
        try {
            first = probe.sample(request.player());
            firstEvents = events.get();
            view = database.open();
        } catch (SQLException | RuntimeException ex) {
            finish(failure(request, "could not begin: " + ex.getMessage()));
            return;
        }
        long firstVersion;
        try {
            firstVersion = view.dataVersion();
        } catch (SQLException | RuntimeException ex) {
            view.close();
            finish(failure(request, "could not read data_version: " + ex.getMessage()));
            return;
        }
        ticks.after(READ_TIMEOUT_TICKS, () -> {
            if (currentAttempt == token) {
                currentAttempt = null;
                view.close();
                finish(failure(request, "public API reads did not answer"));
            }
        });
        try {
            reads.read(request.player(), read -> {
                if (currentAttempt != token) {
                    return;
                }
                currentAttempt = null;
                finishAttempt(request, attempt, first, firstEvents, view, firstVersion, read);
            });
        } catch (RuntimeException ex) {
            if (currentAttempt == token) {
                currentAttempt = null;
                view.close();
                finish(failure(request, "public API reads failed: " + ex.getMessage()));
            }
        }
    }

    private void finishAttempt(
            Request request,
            int attempt,
            PlayerSample first,
            Map<String, Object> firstEvents,
            GuildsDatabaseView view,
            long firstVersion,
            MemberReads.Read read
    ) {
        PlayerSample second;
        Map<String, Object> secondEvents;
        GuildsDatabaseView.Read rows;
        try {
            second = probe.sample(request.player());
            secondEvents = events.get();
            rows = view.read(request.player());
        } catch (SQLException | RuntimeException ex) {
            finish(failure(request, "could not read: " + ex.getMessage()));
            return;
        } finally {
            view.close();
        }
        boolean playerStable = Objects.equals(
                first == null ? null : first.stableKey(),
                second == null ? null : second.stableKey());
        boolean eventsStable = firstEvents.equals(secondEvents);
        boolean databaseStable = firstVersion == rows.versionBefore()
                && rows.versionBefore() == rows.versionAfter();
        if (playerStable && eventsStable && databaseStable) {
            finish(snapshot(request, attempt, true, second, secondEvents, rows, read, null));
            return;
        }
        if (attempt >= MAX_ATTEMPTS) {
            logger.warning("GUILDS_ACCEPT snapshot never settled: player=" + playerStable
                    + " events=" + eventsStable + " database=" + databaseStable);
            finish(snapshot(request, attempt, false, second, secondEvents, rows, read,
                    "state kept changing across " + attempt + " attempts"));
            return;
        }
        ticks.after(RETRY_TICKS, () -> attempt(request, attempt + 1));
    }

    private void finish(Map<String, Object> result) {
        running = false;
        latest = result;
    }

    private Map<String, Object> status(String status, long forSequence) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", status);
        result.put("sequence", forSequence);
        return result;
    }

    private Map<String, Object> failure(Request request, String error) {
        Map<String, Object> result = status("FAIL", request.sequence());
        result.put("error", error);
        return result;
    }

    private Map<String, Object> snapshot(
            Request request,
            int attempts,
            boolean consistent,
            PlayerSample sample,
            Map<String, Object> eventCounts,
            GuildsDatabaseView.Read rows,
            MemberReads.Read read,
            String error
    ) {
        Map<String, Object> result = status(consistent ? "PASS" : "FAIL", request.sequence());
        result.put("error", error);
        result.put("label", request.label());
        result.put("bootId", bootId);
        result.put("capturedAt", clock.instant().toString());
        result.put("attempts", attempts);
        result.put("consistent", consistent);
        result.put("playerUuid", request.player().toString());
        result.put("online", sample != null);
        result.put("onlineCount", probe.onlineCount());
        result.put("playerName", sample == null ? null : sample.name());
        result.put("markers", sample == null ? null : sample.markersJson());
        result.put("inventory", sample == null ? null : sample.inventory().toJson());
        result.put("effects", sample == null ? null : sample.effectsJson());
        result.put("openMenu", sample == null || sample.openMenu() == null
                ? null : sample.openMenu().toJson());
        result.put("api", apiEvidence(sample, rows, read));
        result.put("events", eventCounts);
        result.put("database", rows.tables());
        return result;
    }

    private Map<String, Object> apiEvidence(
            PlayerSample sample,
            GuildsDatabaseView.Read rows,
            MemberReads.Read read
    ) {
        Map<String, Object> api = new LinkedHashMap<>();
        api.put("ok", read.ok());
        api.put("code", read.code());
        api.put("member", read.memberJson());
        api.put("assignments", read.assignmentsJson());
        api.put("cacheEqual", sample == null ? null : Objects.equals(read.member(), sample.cachedMember()));
        api.put("matchesDatabase", read.member() == null ? null : matchesDatabase(read, rows));
        return api;
    }

    private static boolean matchesDatabase(MemberReads.Read read, GuildsDatabaseView.Read rows) {
        List<Map<String, Object>> players = new ArrayList<>(rows.tables().getOrDefault("players", List.of()));
        if (players.size() != 1) {
            return false;
        }
        Map<String, Object> row = players.getFirst();
        return Objects.equals(row.get("guild_id"), read.member().guildId())
                && ((Number) row.get("guild_xp")).intValue() == read.member().guildXp()
                && ((Number) row.get("level")).intValue() == read.member().guildLevel();
    }
}
