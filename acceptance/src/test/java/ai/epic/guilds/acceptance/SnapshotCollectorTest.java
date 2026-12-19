package ai.epic.guilds.acceptance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ai.epic.guilds.acceptance.PlayerDataMarkers.Marker;
import ai.epic.guilds.acceptance.PlayerSample.Inventory;
import ai.epic.guilds.api.GuildMemberSnapshot;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;

/** The bracket logic: a mixed view never comes back as a pass, whichever owner moved. */
class SnapshotCollectorTest {
    private static final UUID PLAYER = UUID.fromString("10000000-0000-0000-0000-000000000001");
    private static final Logger LOGGER = Logger.getLogger(SnapshotCollectorTest.class.getName());

    static {
        LOGGER.setUseParentHandlers(false);
    }

    private final GuildMemberSnapshot member =
            new GuildMemberSnapshot(PLAYER, "Fixture", "miner", 40, 2, Instant.EPOCH, Instant.EPOCH, null);
    private final Deque<PlayerSample> samples = new LinkedList<>();
    private final Deque<Long> versions = new ArrayDeque<>();
    private final Deque<GuildsDatabaseView.Read> reads = new ArrayDeque<>();
    private final Deque<Map<String, Object>> eventCounts = new ArrayDeque<>();
    private final Deque<Runnable> scheduled = new ArrayDeque<>();
    private final List<FakeView> views = new ArrayList<>();
    private final List<Runnable> timeouts = new ArrayList<>();
    private MemberReads memberReads = (player, done) ->
            done.accept(new MemberReads.Read(true, "ok", member, List.of()));
    private boolean openFails;

    private final class FakeView implements GuildsDatabaseView {
        private boolean closed;

        @Override
        public long dataVersion() {
            return versions.removeFirst();
        }

        @Override
        public Read read(UUID playerUuid) {
            return reads.removeFirst();
        }

        @Override
        public void close() {
            closed = true;
        }
    }

    private final PlayerProbe probe = new PlayerProbe() {
        @Override
        public int onlineCount() {
            return 1;
        }

        @Override
        public PlayerSample sample(UUID playerUuid) {
            return samples.removeFirst();
        }
    };

    private final SnapshotCollector collector = new SnapshotCollector(
            "boot",
            Clock.fixed(Instant.parse("2026-11-02T08:00:00Z"), ZoneOffset.UTC),
            probe,
            (player, done) -> memberReads.read(player, done),
            () -> {
                if (openFails) {
                    throw new SQLException("no database");
                }
                FakeView view = new FakeView();
                views.add(view);
                return view;
            },
            () -> eventCounts.isEmpty() ? events(0) : eventCounts.removeFirst(),
            (ticks, task) -> {
                if (ticks < SnapshotCollector.READ_TIMEOUT_TICKS) {
                    scheduled.add(task);
                } else {
                    timeouts.add(task);
                }
            },
            LOGGER
    );
    @Test
    void aQuiescentCaptureCombinesEveryOwner() {
        queueAttempt(sample("inv"), sample("inv"), 5, stableRead(5));

        collector.start(PLAYER, "before");

        Map<String, Object> result = collector.latest();
        assertThat(result).containsEntry("status", "PASS")
                .containsEntry("consistent", true)
                .containsEntry("attempts", 1)
                .containsEntry("label", "before")
                .containsEntry("bootId", "boot")
                .containsEntry("online", true);
        assertThat(apiEvidence(result)).containsEntry("cacheEqual", true)
                .containsEntry("matchesDatabase", true);
        assertThat(result).containsKeys("markers", "inventory", "effects", "events", "database");
        assertThat(views).singleElement().satisfies(view -> assertThat(view.closed).isTrue());
        assertThat(collector.running()).isFalse();
    }

    @Test
    void inventoryMovementRetriesUntilItSettles() {
        queueAttempt(sample("inv-a"), sample("inv-b"), 5, stableRead(5));
        queueAttempt(sample("inv-b"), sample("inv-b"), 5, stableRead(5));

        collector.start(PLAYER, "after");
        assertThat(collector.running()).isTrue();
        assertThat(collector.latest()).containsEntry("status", "RUNNING");

        scheduled.removeFirst().run();

        assertThat(collector.latest()).containsEntry("status", "PASS").containsEntry("attempts", 2);
    }

    @Test
    void aCommitFromAnotherConnectionIsNeverAPass() {
        for (int attempt = 0; attempt < SnapshotCollector.MAX_ATTEMPTS; attempt++) {
            queueAttempt(sample("inv"), sample("inv"), 5, stableRead(6));
        }

        collector.start(PLAYER, "busy");
        while (!scheduled.isEmpty()) {
            scheduled.removeFirst().run();
        }

        assertThat(collector.latest()).containsEntry("status", "FAIL")
                .containsEntry("consistent", false)
                .containsEntry("attempts", SnapshotCollector.MAX_ATTEMPTS);
        assertThat(views).allSatisfy(view -> assertThat(view.closed).isTrue());
    }

    @Test
    void aCommitDuringTheReadTransactionIsNeverAPass() {
        queueAttempt(sample("inv"), sample("inv"), 5,
                new GuildsDatabaseView.Read(5, 6, rows()));
        queueAttempt(sample("inv"), sample("inv"), 6, stableRead(6));

        collector.start(PLAYER, "race");
        assertThat(collector.latest()).containsEntry("status", "RUNNING");

        scheduled.removeFirst().run();
        assertThat(collector.latest()).containsEntry("status", "PASS").containsEntry("attempts", 2);
    }

    @Test
    void aCommittedEventInsideTheBracketRetries() {
        queueAttempt(sample("inv"), sample("inv"), 5, stableRead(5));
        queueAttempt(sample("inv"), sample("inv"), 5, stableRead(5));
        eventCounts.add(events(0));
        eventCounts.add(events(1));
        eventCounts.add(events(1));
        eventCounts.add(events(1));

        collector.start(PLAYER, "event");
        scheduled.removeFirst().run();

        assertThat(collector.latest()).containsEntry("status", "PASS").containsEntry("attempts", 2);
    }

    @Test
    void anOfflinePlayerCarriesRowsOnly() {
        queueAttempt(null, null, 5, stableRead(5));

        collector.start(PLAYER, "offline");

        Map<String, Object> result = collector.latest();
        assertThat(result).containsEntry("status", "PASS")
                .containsEntry("online", false)
                .containsEntry("markers", null)
                .containsEntry("inventory", null);
        assertThat(apiEvidence(result)).containsEntry("cacheEqual", null);
    }

    @Test
    void cacheOrDatabaseDisagreementIsReportedForTheEvaluator() {
        GuildMemberSnapshot stale = new GuildMemberSnapshot(
                PLAYER, "Fixture", "chef", 40, 2, Instant.EPOCH, Instant.EPOCH, null);
        queueAttempt(sample("inv", stale), sample("inv", stale), 5, stableRead(5));
        memberReads = (player, done) ->
                done.accept(new MemberReads.Read(true, "ok", stale, List.of()));

        collector.start(PLAYER, "disagree");

        assertThat(apiEvidence(collector.latest()))
                .containsEntry("cacheEqual", true)
                .containsEntry("matchesDatabase", false);
    }

    @Test
    void anUnansweredApiReadFailsAtTheTimeoutAndALateAnswerIsIgnored() {
        List<Consumer<MemberReads.Read>> pending = new ArrayList<>();
        memberReads = (player, done) -> pending.add(done);
        samples.add(sample("inv"));
        versions.add(5L);

        collector.start(PLAYER, "stuck");
        assertThat(collector.running()).isTrue();

        timeouts.getFirst().run();
        assertThat(collector.latest()).containsEntry("status", "FAIL");
        assertThat(views).singleElement().satisfies(view -> assertThat(view.closed).isTrue());

        pending.getFirst().accept(new MemberReads.Read(true, "ok", member, List.of()));
        assertThat(collector.latest()).containsEntry("status", "FAIL");
    }

    @Test
    void aMissingDatabaseFailsWithoutRunning() {
        openFails = true;
        samples.add(sample("inv"));

        collector.start(PLAYER, "nodb");

        assertThat(collector.running()).isFalse();
        assertThat(collector.latest()).containsEntry("status", "FAIL");
    }

    @Test
    void aThrowingSourceFailsTheCaptureInsteadOfWedgingTheCollector() {
        memberReads = (player, done) -> {
            throw new IllegalStateException("storage is closing");
        };
        samples.add(sample("inv"));
        versions.add(5L);

        collector.start(PLAYER, "throwing");

        assertThat(collector.running()).isFalse();
        assertThat(collector.latest()).containsEntry("status", "FAIL");
        assertThat(views).singleElement().satisfies(view -> assertThat(view.closed).isTrue());
    }

    @Test
    void aSecondCaptureIsRefusedWhileOneRuns() {
        memberReads = (player, done) -> {
        };
        samples.add(sample("inv"));
        versions.add(5L);
        collector.start(PLAYER, "first");

        assertThatThrownBy(() -> collector.start(PLAYER, "second"))
                .isInstanceOf(IllegalStateException.class);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> apiEvidence(Map<String, Object> result) {
        return (Map<String, Object>) result.get("api");
    }

    private void queueAttempt(
            PlayerSample first,
            PlayerSample second,
            long version,
            GuildsDatabaseView.Read read
    ) {
        samples.add(first);
        samples.add(second);
        versions.add(version);
        reads.add(read);
    }

    private GuildsDatabaseView.Read stableRead(long version) {
        return new GuildsDatabaseView.Read(version, version, rows());
    }

    private static Map<String, List<Map<String, Object>>> rows() {
        Map<String, Object> player = new HashMap<>();
        player.put("guild_id", "miner");
        player.put("guild_xp", 40);
        player.put("level", 2);
        Map<String, List<Map<String, Object>>> tables = new LinkedHashMap<>();
        tables.put("players", List.of(player));
        return tables;
    }

    private PlayerSample sample(String inventory) {
        return sample(inventory, member);
    }

    private static PlayerSample sample(String inventory, GuildMemberSnapshot cached) {
        return new PlayerSample(
                1,
                "Fixture",
                Map.of(PlayerDataMarkers.BENEFIT, Marker.ABSENT),
                new Inventory(0, inventory, inventory, "empty", List.of(), Map.of()),
                List.of(),
                null,
                cached
        );
    }

    private static Map<String, Object> events(int kit) {
        Map<String, Object> counts = new LinkedHashMap<>();
        counts.put("kit", kit);
        return counts;
    }
}
