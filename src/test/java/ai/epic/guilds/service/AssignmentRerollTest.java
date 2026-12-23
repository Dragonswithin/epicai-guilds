package ai.epic.guilds.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import ai.epic.guilds.api.GuildApiCallback;
import ai.epic.guilds.api.GuildApiResponse;
import ai.epic.guilds.api.GuildApiResult;
import ai.epic.guilds.api.GuildAssignmentProgressRequest;
import ai.epic.guilds.api.GuildAssignmentSnapshot;
import ai.epic.guilds.command.AdminAssignmentCommandHandler;
import ai.epic.guilds.domain.ActiveAssignment;
import ai.epic.guilds.domain.GuildDefinition;
import ai.epic.guilds.domain.TaskType;
import java.io.File;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;

/**
 * Covers a reroll that has nothing to draw, because the guild has no Assignment that is open at the
 * member's Guild Level, by the administrator's command and by both forms of the public API: the
 * member keeps the old set and hears nothing, whoever asked reads the reason, and the operation does
 * not count as done. {@code MemberToolChangesTest} covers the same for the AI tool.
 */
@ResourceLock("bukkit-server-singleton")
class AssignmentRerollTest {
    private static final Instant END = RunningGuilds.START.plus(Duration.ofHours(22));
    private static final String REASON = "The Mining Guild has no Assignment that is open at Guild Level I, so the plugin cannot "
            + "draw a set and changed nothing. config.yml has to define one, or the player needs more Guild XP.";

    @TempDir
    File folder;

    private RunningGuilds running;
    private Map<String, GuildDefinition> shipped;

    @BeforeEach
    void start() throws Exception {
        running = RunningGuilds.open(folder);
        shipped = running.guilds().catalog().guilds();
        running.removeAssignmentsOpenAt("miner", 1);
    }

    @AfterEach
    void stop() throws Exception {
        assertThat(running.trespasses()).isEmpty();
        running.close();
    }

    @Test
    void theCommandLeavesTheOldSetAsItIsAndSaysWhy() throws Exception {
        Player sam = running.join(memberWithASet("Sam"), "Sam");
        PlayerStanding standing = running.standing(sam.getUniqueId());
        Map<String, List<String>> tables = running.tables();

        assertThat(answerToTheCommand("Sam")).isEqualTo("Assignment update failed: " + REASON);

        assertThat(running.tables()).isEqualTo(tables);
        assertThat(running.standing(sam.getUniqueId())).isEqualTo(standing);
        assertThat(standing.assignments())
                .extracting(ActiveAssignment::taskId, ActiveAssignment::progress, ActiveAssignment::expiresAt)
                .containsExactly(tuple("coal_run", 5, END), tuple("smelt_iron_starter", 24, END));
        assertThat(running.told(sam.getUniqueId())).isEmpty();

        GuildApiResponse<Collection<GuildAssignmentSnapshot>> mined = answer(callback -> running.api().recordAssignmentProgress(
                UUID.randomUUID(), sam, new GuildAssignmentProgressRequest(
                        TaskType.BREAK_BLOCK, Material.COAL_ORE, null, null, Set.of(), null, 3), "test", callback));
        assertThat(mined.value()).as("the old set goes on").extracting(GuildAssignmentSnapshot::progress).containsExactly(8, 24);
    }

    @Test
    void aMemberWithoutASetIsRefusedTheSameWay() throws Exception {
        UUID sam = memberWithoutSidebar("Sam");
        Player player = running.join(sam, "Sam");
        Map<String, List<String>> tables = running.tables();

        assertThat(answerToTheCommand("Sam")).isEqualTo("Assignment update failed: " + REASON);
        assertRefused(answer(callback -> running.api().rerollAssignments(UUID.randomUUID(), player, "test", callback)));
        assertRefused(answer(callback -> running.api().rerollAssignments(UUID.randomUUID(), sam, "test", callback)));

        assertThat(running.tables()).isEqualTo(tables);
        assertThat(running.standing(sam).assignments()).isEmpty();
        assertThat(running.told(sam)).isEmpty();
    }

    @Test
    void aRefusedOperationIsTriedAgainWhenAConnectedMembersRequestIsRepeated() throws Exception {
        UUID sam = memberWithASet("Sam");
        Player player = running.join(sam, "Sam");

        refusedUntilAnAssignmentIsOpen(sam,
                (operation, callback) -> running.api().rerollAssignments(operation, player, "test", callback));

        assertThat(running.standing(sam).assignments()).as("memory and storage agree")
                .isEqualTo(running.repository().assignments(sam));
    }

    @Test
    void aRefusedOperationIsTriedAgainWhenAnAbsentMembersRequestIsRepeated() throws Exception {
        UUID away = memberWithASet("Away");

        refusedUntilAnAssignmentIsOpen(away,
                (operation, callback) -> running.api().rerollAssignments(operation, away, "test", callback));
    }

    /** Repeats one request with the same operation ID: refused twice, then done, and replayed after that. */
    private void refusedUntilAnAssignmentIsOpen(UUID member, Reroll reroll) throws Exception {
        UUID operation = UUID.randomUUID();
        List<ActiveAssignment> old = running.repository().assignments(member);
        Map<String, List<String>> tables = running.tables();

        for (int attempt = 1; attempt <= 2; attempt++) {
            assertRefused(answer(callback -> reroll.request(operation, callback)));
            assertThat(running.tables()).as("attempt %d", attempt).isEqualTo(tables);
        }

        running.loadGuilds(shipped);
        GuildApiResponse<Collection<GuildAssignmentSnapshot>> done = answer(callback -> reroll.request(operation, callback));
        assertThat(done.result().code()).as("config.yml defines some again").isEqualTo("ok");
        assertThat(done.value()).hasSize(4);
        assertThat(running.repository().assignments(member)).extracting(ActiveAssignment::id)
                .containsExactlyElementsOf(done.value().stream().map(GuildAssignmentSnapshot::id).toList())
                .doesNotContainAnyElementsOf(old.stream().map(ActiveAssignment::id).toList());

        running.removeAssignmentsOpenAt("miner", 1);
        GuildApiResponse<Collection<GuildAssignmentSnapshot>> replayed = answer(callback -> reroll.request(operation, callback));
        assertThat(replayed.result().code()).as("what was done stays done, also when nothing is open now").isEqualTo("replayed");
        assertThat(replayed.value()).isEqualTo(done.value());
    }

    private static void assertRefused(GuildApiResponse<Collection<GuildAssignmentSnapshot>> response) {
        assertThat(response.result()).isEqualTo(GuildApiResult.fail("no_open_assignment", REASON));
        assertThat(response.value()).isNull();
    }

    /** Has an operator reroll this player's Assignments, and waits for what the command says in the end. */
    private String answerToTheCommand(String player) throws Exception {
        UUID operator = UUID.randomUUID();
        Player sender = running.connect(operator, "Operator");
        running.onServer(() -> {
            AdminAssignmentCommandHandler.handle(running.guilds(), sender, new String[] {"assignment", "reroll", player});
            return null;
        });
        running.await(() -> !running.told(operator).isEmpty());
        return String.join("\n", running.told(operator));
    }

    /** Asks the public API on the server thread, and waits for its answer. */
    private <T> GuildApiResponse<T> answer(Consumer<GuildApiCallback<T>> request) throws Exception {
        CompletableFuture<GuildApiResponse<T>> answer = new CompletableFuture<>();
        running.onServer(() -> {
            request.accept(answer::complete);
            return null;
        });
        return answer.get(5, TimeUnit.SECONDS);
    }

    /** A Guild Level I member whose set was given before the configuration changed, with progress in it. */
    private UUID memberWithASet(String name) {
        UUID uuid = memberWithoutSidebar(name);
        List<ActiveAssignment> set = running.repository().replaceAssignments(uuid, "miner",
                shipped.get("miner").tasks().subList(0, 2), RunningGuilds.START.minus(Duration.ofHours(2)), END);
        running.repository().updateAssignmentProgress(set.get(0).id(), 5);
        running.repository().updateAssignmentProgress(set.get(1).id(), 24);
        return uuid;
    }

    /** A Guild Level I member without the Assignment Sidebar, which would ask for a new set by itself. */
    private UUID memberWithoutSidebar(String name) {
        UUID uuid = running.member(name, "miner", 100);
        running.repository().setTaskScoreboardPreference(uuid, false, RunningGuilds.START);
        return uuid;
    }

    @FunctionalInterface
    private interface Reroll {
        void request(UUID operation, GuildApiCallback<Collection<GuildAssignmentSnapshot>> callback);
    }
}
