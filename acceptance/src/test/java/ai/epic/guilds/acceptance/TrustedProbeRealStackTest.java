package ai.epic.guilds.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import ai.epic.guilds.api.EpicAiGuildsApi;
import ai.epic.guilds.api.GuildApiResponse;
import ai.epic.guilds.api.GuildMemberSnapshot;
import ai.epic.guilds.api.GuildPotionStockKey;
import ai.epic.guilds.api.GuildShopStockSnapshot;
import ai.epic.guilds.api.event.GuildShopStockChangeEvent;
import ai.epic.guilds.api.event.GuildShopStockChangedEvent;
import ai.epic.guilds.api.event.GuildXpChangeEvent;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParser;
import com.google.gson.reflect.TypeToken;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.potion.PotionType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;

/**
 * Drives {@link TrustedProbes} through the real API, service and SQLite repository, then has the
 * real {@code scripts/guilds_acceptance_probe.py} judge the real JSON. Two owners that otherwise
 * meet only on a live server meet here: if the harness's fields, the rules' expectations or the
 * production answers drift, a clean run stops passing. This is the probe's local proof, not a
 * substitute for its integration run.
 */
@ResourceLock("bukkit-server-singleton")
class TrustedProbeRealStackTest {
    private static final Path ROOT = Path.of("").toAbsolutePath().getParent();
    private static final UUID FIXTURE = UUID.fromString("20000000-0000-0000-0000-000000000002");
    private static final String JUDGE = """
            import json, sys
            sys.path.insert(0, "scripts")
            import guilds_acceptance_probe as rules
            evidence = json.load(sys.stdin)
            failures = rules.check_result(evidence["result"], sys.argv[1], sys.argv[2])
            failures += rules.check_untouched(evidence["before"], evidence["after"], sys.argv[1])
            print(json.dumps(failures))
            """;

    @TempDir
    File dataFolder;

    private RealGuildsStack stack;
    private EpicAiGuildsApi api;
    private TrustedProbes probes;
    private TrustedProbeListener listener;
    private Runnable duringFirstAttempt = () -> { };

    @BeforeEach
    void setUp() throws Exception {
        stack = RealGuildsStack.open(dataFolder);
        api = stack.api();
        probes = new TrustedProbes(api, (ticks, task) -> { }, Runnable::run, stack::onlinePlayers);
        listener = new TrustedProbeListener(probes::current);
        stack.onEvent(this::publish);
    }

    @AfterEach
    void tearDown() throws Exception {
        stack.close();
    }

    private void publish(Event event) {
        switch (event) {
            case GuildShopStockChangeEvent attempt -> {
                listener.onStockAttempt(attempt);
                Runnable hook = duringFirstAttempt;
                duringFirstAttempt = () -> { };
                hook.run();
            }
            case GuildShopStockChangedEvent committed -> listener.onStockCommitted(committed);
            case GuildXpChangeEvent attempt -> listener.onGuildXpAttempt(attempt);
            default -> { }
        }
    }

    @Test
    void aMaterialStockRunPassesTheRulesAgainstTheRealStack() throws Exception {
        seedStock();
        Map<String, Object> before = capture();

        probes.startStock("miner", "STONE");

        assertThat(judge(probes.latest(), before, "stock", "miner/STONE")).isEmpty();
    }

    @Test
    void aPotionStockRunPassesTheRulesAgainstTheRealStack() throws Exception {
        seedStock();
        Map<String, Object> before = capture();

        probes.startStock("miner", "potion:swiftness");

        assertThat(judge(probes.latest(), before, "stock", "miner/POTION:SWIFTNESS")).isEmpty();
    }

    @Test
    void aGuildXpRunPassesTheRulesAcrossALevelBoundary() throws Exception {
        Player player = member(99);
        Map<String, Object> before = capture();

        probes.startGuildXp(FIXTURE);

        Map<String, Object> result = probes.latest();
        assertThat(judge(result, before, "guild-xp", FIXTURE.toString())).isEmpty();
        assertThat(state(result, "first")).containsEntry("guildXp", 100).containsEntry("guildLevel", 2);
        assertThat(state(result, "final-read")).containsEntry("guildXp", 99).containsEntry("guildLevel", 1);
        assertThat(api.cachedMember(player).orElseThrow().guildXp()).isEqualTo(99);
    }

    @Test
    void aStateTheRunDidNotMakeIsReportedAndLeftAlone() throws Exception {
        seedStock();
        Map<String, Object> before = capture();
        duringFirstAttempt = () -> api.addGuildShopStock(
                UUID.randomUUID(), "miner", Map.of(Material.STONE, 5), Map.of(), "someone-else", ignored -> { });

        probes.startStock("miner", "STONE");

        Map<String, Object> result = probes.latest();
        assertThat(judge(result, before, "stock", "miner/STONE")).anyMatch(failure -> failure.contains("isolation"));
        assertThat(result).containsEntry("restored", false);
        assertThat(stone()).isEqualTo(6);
    }

    @Test
    void aRefusedMutationLeavesTheBaselineAndFailsTheRun() throws Exception {
        seedStock();
        Map<String, Object> before = capture();
        stack.onEvent(event -> {
            if (event instanceof GuildShopStockChangeEvent attempt) {
                attempt.setCancelled(true);
            }
        });

        probes.startStock("miner", "STONE");

        Map<String, Object> result = probes.latest();
        assertThat(judge(result, before, "stock", "miner/STONE"))
                .anyMatch(failure -> failure.contains("the run took steps"));
        assertThat(result).containsEntry("restored", true);
        assertThat(stone()).isZero();
    }

    @Test
    void aMaterialNamedAsAPotionAnswersOkAndMovesNothingWhichTheRulesCatch() throws Exception {
        seedStock();
        Map<String, Object> before = capture();

        probes.startStock("miner", "POTION");

        Map<String, Object> result = probes.latest();
        assertThat(step(result, "first")).containsEntry("code", "ok");
        assertThat(judge(result, before, "stock", "miner/POTION"))
                .anyMatch(failure -> failure.contains("the run took steps"));
        assertThat(result).containsEntry("restored", true);
    }

    @Test
    void aNonMemberIsRefusedBeforeAnyMutation() {
        stack.join(FIXTURE, "Fixture");

        probes.startGuildXp(FIXTURE);

        assertThat(probes.latest()).containsEntry("stopped", "the player is not in a guild");
        assertThat(steps(probes.latest())).containsExactly("baseline");
    }

    private void seedStock() {
        List<GuildApiResponse<GuildShopStockSnapshot>> answers = new ArrayList<>();
        api.addGuildShopStock(
                UUID.randomUUID(),
                "miner",
                Map.of(Material.SUGAR, 5),
                Map.of(new GuildPotionStockKey(Material.POTION, PotionType.HEALING), 3),
                "test-seed",
                answers::add);
        assertThat(answers).singleElement().satisfies(answer -> assertThat(answer.success()).isTrue());
    }

    private Player member(int guildXp) {
        Player player = stack.join(FIXTURE, "Fixture");
        List<GuildApiResponse<GuildMemberSnapshot>> answers = new ArrayList<>();
        api.joinGuild(UUID.randomUUID(), player, "miner", "test-seed", answers::add);
        api.setGuildXp(UUID.randomUUID(), player, guildXp, "test-seed", answers::add);
        assertThat(answers).allSatisfy(answer -> assertThat(answer.success()).isTrue());
        return player;
    }

    private int stone() {
        List<GuildShopStockSnapshot> reads = new ArrayList<>();
        api.shopStock("miner", answer -> reads.add(answer.value()));
        return reads.getFirst().materials().getOrDefault(Material.STONE, 0);
    }

    @SuppressWarnings("unchecked")
    private static List<String> steps(Map<String, Object> result) {
        return ((List<Map<String, Object>>) result.get("steps")).stream()
                .map(step -> (String) step.get("step"))
                .toList();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> step(Map<String, Object> result, String name) {
        return ((List<Map<String, Object>>) result.get("steps")).stream()
                .filter(entry -> name.equals(entry.get("step")))
                .findFirst()
                .orElseThrow();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> state(Map<String, Object> result, String name) {
        return (Map<String, Object>) step(result, name).get("state");
    }

    /** The snapshot fields the rules read, from the harness's own read-only database view. */
    private Map<String, Object> capture() throws SQLException {
        try (GuildsDatabaseView view = GuildsDatabaseReader.open(stack.database())) {
            Map<String, Object> capture = new LinkedHashMap<>();
            capture.put("database", view.read(FIXTURE).tables());
            capture.put("events", Map.of());
            capture.put("inventory", Map.of("fullSha256", "unchanged"));
            capture.put("effects", List.of());
            capture.put("markers", Map.of());
            return capture;
        }
    }

    private List<String> judge(Map<String, Object> result, Map<String, Object> before, String domain, String target)
            throws IOException, InterruptedException, SQLException {
        Gson gson = new GsonBuilder().serializeNulls().create();
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("result", JsonParser.parseString(asWritten(result)));
        evidence.put("before", before);
        evidence.put("after", capture());
        Process python = new ProcessBuilder("python3", "-I", "-B", "-c", JUDGE, domain, target)
                .directory(ROOT.toFile())
                .redirectError(ProcessBuilder.Redirect.INHERIT)
                .start();
        try (var stdin = python.getOutputStream()) {
            stdin.write(gson.toJson(evidence).getBytes(StandardCharsets.UTF_8));
        }
        String output = new String(python.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(python.waitFor(30, TimeUnit.SECONDS)).isTrue();
        assertThat(python.exitValue()).as("the Python judge ran").isZero();
        return gson.fromJson(output, new TypeToken<List<String>>() { }.getType());
    }

    /** The result as {@code guildsaccept probe result} writes it to the console. */
    private static String asWritten(Map<String, Object> result) {
        return AcceptanceJson.line(result).substring(AcceptanceJson.PREFIX.length());
    }
}
