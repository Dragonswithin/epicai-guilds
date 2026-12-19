package ai.epic.guilds.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import ai.epic.guilds.api.EpicAiGuildsApi;
import ai.epic.guilds.api.GuildSnapshot;
import ai.epic.guilds.spi.MutationBoundary;
import com.google.gson.Gson;
import java.io.File;
import java.lang.reflect.Proxy;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;

/**
 * The {@code probe} verb and the interlocks that keep a probe and a restart case from running over
 * one another. The API here never answers, so a probe stays running for as long as a test needs.
 */
@ResourceLock("bukkit-server-singleton")
class AcceptanceCommandProbeTest {
    private static final Logger LOGGER = Logger.getLogger(AcceptanceCommandProbeTest.class.getName());
    private static final UUID FIXTURE = UUID.fromString("30000000-0000-0000-0000-000000000003");
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-02T00:00:00Z"), ZoneOffset.UTC);

    static {
        LOGGER.setUseParentHandlers(false);
    }

    @TempDir
    File dataFolder;

    private final List<String> replies = new ArrayList<>();
    private final List<Player> online = new ArrayList<>();
    private final List<Runnable> timeouts = new ArrayList<>();
    private RealGuildsStack stack;
    private CheckpointController checkpoints;
    private AcceptanceCommand command;

    @BeforeEach
    void setUp() throws Exception {
        stack = RealGuildsStack.open(dataFolder);
        EpicAiGuildsApi silent = (EpicAiGuildsApi) Proxy.newProxyInstance(
                EpicAiGuildsApi.class.getClassLoader(),
                new Class<?>[] {EpicAiGuildsApi.class},
                (proxy, method, arguments) -> {
                    if (!"guild".equals(method.getName())) {
                        return null;
                    }
                    return "miner".equals(arguments[0])
                            ? Optional.of(new GuildSnapshot(
                                    "miner", "Mining", "Miner", null, 1, Map.of(), List.of(), List.of(), List.of()))
                            : Optional.empty();
                });
        checkpoints = new CheckpointController(CLOCK, LOGGER, trip -> { });
        SnapshotCollector snapshots = new SnapshotCollector(
                "boot",
                CLOCK,
                new PlayerProbe() {
                    @Override
                    public PlayerSample sample(UUID player) {
                        return null;
                    }

                    @Override
                    public int onlineCount() {
                        return 0;
                    }
                },
                (player, done) -> { },
                () -> {
                    throw new SQLException("no database in this test");
                },
                Map::of,
                (ticks, task) -> { },
                LOGGER);
        TrustedProbes probes = new TrustedProbes(
                silent, (ticks, task) -> timeouts.add(task), Runnable::run, () -> List.copyOf(online));
        command = new AcceptanceCommand(
                "boot", "4.0", CLOCK, checkpoints, snapshots, new ShopStockFixture(silent), probes, new LeaderUseObservation());
    }

    @AfterEach
    void tearDown() throws Exception {
        stack.close();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> send(String line) {
        ConsoleCommandSender console = (ConsoleCommandSender) Proxy.newProxyInstance(
                ConsoleCommandSender.class.getClassLoader(),
                new Class<?>[] {ConsoleCommandSender.class},
                (proxy, method, arguments) -> {
                    if ("sendMessage".equals(method.getName()) && arguments[0] instanceof String text) {
                        replies.add(text);
                    }
                    return null;
                });
        command.onCommand(console, null, "guildsaccept", line.isEmpty() ? new String[0] : line.split(" "));
        String reply = replies.getLast().substring(AcceptanceJson.PREFIX.length());
        return new Gson().fromJson(reply, Map.class);
    }

    private void assertRefused(String line, String reason) {
        Map<String, Object> reply = send(line);
        assertThat(reply).containsEntry("ok", false);
        assertThat((String) reply.get("error")).contains(reason);
    }

    private void arm() {
        checkpoints.arm(CheckpointArm.parse(
                MutationBoundary.values()[0].name(), FIXTURE.toString(), null, 300L, CLOCK.instant()));
    }

    @Test
    void aStartedProbeAnswersItsSequenceAndHoldsOffARestart() {
        Map<String, Object> started = send("probe stock Miner STONE");

        assertThat(started).containsEntry("ok", true).containsEntry("sequence", 1.0);
        assertThat(send("status")).containsEntry("probeRunning", true)
                .containsEntry("probeSequence", 1.0)
                .containsEntry("restartReady", false);
        assertThat(send("probe result")).containsEntry("status", "RUNNING").containsEntry("target", "miner/STONE");
    }

    @Test
    void anIdleBootIsRestartReadyWithNoResult() {
        assertThat(send("status")).containsEntry("probeRunning", false).containsEntry("restartReady", true);
        assertThat(send("probe result")).containsEntry("status", "NONE");
    }

    @Test
    void nothingThatTouchesTheSameStateStartsBesideAProbe() {
        send("probe stock miner STONE");

        assertRefused("probe stock miner STONE", "already running");
        assertRefused("arm " + MutationBoundary.values()[0].name() + " " + FIXTURE, "a probe is running");
        assertRefused("snapshot " + FIXTURE, "a probe is running");
        assertRefused("stock miner STONE 8", "a probe is running");
    }

    @Test
    void aRunThatDidNotRestoreHoldsTheBootAndKeepsItsEvidence() {
        send("probe stock miner STONE");
        timeouts.getLast().run();

        assertThat(send("status")).containsEntry("probeRunning", false)
                .containsEntry("restartReady", true)
                .containsEntry("probeUnaccounted", "baseline did not answer");
        assertThat(send("probe result")).containsEntry("restored", false);
        assertRefused("probe stock miner STONE", "did not restore");
        assertRefused("arm " + MutationBoundary.values()[0].name() + " " + FIXTURE, "did not restore");
        assertRefused("stock miner STONE 8", "did not restore");
        assertThat(send("probe result")).containsEntry("sequence", 1.0);
        assertThat(send("snapshot " + FIXTURE)).containsEntry("ok", true);
    }

    @Test
    void aProbeRefusesAnArmedOrTrippedBoot() {
        arm();

        assertRefused("probe stock miner STONE", "armed or tripped");
    }

    @Test
    void eachDomainRefusesTheWrongPlayers() {
        Player fixture = stack.join(FIXTURE, "Fixture");
        online.add(fixture);

        assertRefused("probe stock miner STONE", "empty server");
        online.add(stack.join(UUID.randomUUID(), "Someone"));
        assertRefused("probe xp " + FIXTURE, "alone on the server");
        online.clear();
        assertRefused("probe xp " + FIXTURE, "alone on the server");
    }

    @Test
    void badArgumentsAreRefusedWithTheUsage() {
        assertRefused("probe", "probe stock");
        assertRefused("probe stock miner", "probe stock");
        assertRefused("probe xp", "probe stock");
        assertRefused("probe stock nowhere STONE", "unknown guild");
    }

    @Test
    void anUnknownItemIsRefused() {
        assertRefused("probe stock miner NOT_A_MATERIAL", "unknown material");
    }
}
