package ai.epic.guilds.service;

import static org.assertj.core.api.Assertions.assertThat;

import ai.epic.guilds.api.GuildApiCallback;
import ai.epic.guilds.api.GuildApiResponse;
import ai.epic.guilds.api.GuildMemberSnapshot;
import ai.epic.guilds.domain.ActiveAssignment;
import ai.epic.guilds.domain.GuildDefinition;
import ai.epic.guilds.domain.JoinRequirement;
import ai.epic.guilds.domain.TaskDefinition;
import java.io.File;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.logging.Level;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;

/**
 * Covers the Assignment set that Guilds gives by itself, while the guild has no Assignment that is
 * open at the member's Guild Level: when the Assignment Sidebar is refreshed, at the guildmaster, and
 * when a player joins or switches there or by the public API. Nothing is stored, the player hears
 * nothing about a set, an old one that has run out stays, and the server log says once what to do. As
 * soon as something is open, the next refresh gives an ordinary set. {@code AssignmentRerollTest}
 * covers whoever asks for a new set.
 */
@ResourceLock("bukkit-server-singleton")
class AssignmentAutomaticIssueTest {
    private static final String NOTHING_AT_LEVEL_I = "The Mining Guild has no Assignment that is open at Guild Level I, so its "
            + "members at that level get none. Set min-level to 1 for a task under guilds.miner.tasks in config.yml, then run "
            + "/epicaiguilds reload.";
    private static final String NOTHING_AT_LEVEL_II = "The Mining Guild has no Assignment that is open at Guild Level II, so its "
            + "members at that level get none. Set min-level to 2 or lower for a task under guilds.miner.tasks in config.yml, "
            + "then run /epicaiguilds reload.";
    private static final String ISSUED = "[Guilds] Your new 24-hour guild assignments are ready.";
    private static final String REPLACED = "[Guilds] Your old assignments expired and were replaced.";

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
    void refreshingTheSidebarWritesNothingAndTellsThePlayerNothing() throws Exception {
        UUID without = running.member("Without", "miner", 100);
        UUID old = memberWhoseSetRanOut("Old");
        running.join(without, "Without");
        running.join(old, "Old");
        settle();
        Map<String, List<String>> tables = running.tables();
        PlayerStanding standing = running.standing(old);

        try (Connection watcher = DriverManager.getConnection("jdbc:sqlite:" + folder.toPath().resolve("guilds.db"))) {
            int version = committedWrites(watcher);
            for (int refresh = 1; refresh <= 4; refresh++) {
                running.setNow(running.now().plusSeconds(5));
                refreshSidebars();
            }
            assertThat(committedWrites(watcher)).as("the database is not even touched").isEqualTo(version);
            assertThat(running.tables()).isEqualTo(tables);
            assertThat(running.standing(old)).as("the old set stays").isEqualTo(standing);
            assertThat(standing.assignments()).hasSize(2).allMatch(assignment -> assignment.expired(running.now()));
            assertThat(running.standing(without).assignments()).isEmpty();
            assertThat(running.told(without)).isEmpty();
            assertThat(running.told(old)).isEmpty();

            running.loadGuilds(shipped);
            refreshSidebars();
            assertThat(committedWrites(watcher)).as("a set that is given would have been noticed").isNotEqualTo(version);
        }
    }

    @Test
    void theServerLogSaysOnceForEachGuildLevelWhatToDoAndAgainAfterAReload() throws Exception {
        running.removeAssignmentsOpenAt("miner", 2);
        running.join(running.member("Sam", "miner", 100), "Sam");
        running.join(running.member("Kim", "miner", 100), "Kim");
        running.join(running.member("Max", "miner", 1500), "Max");
        running.join(running.member("Fay", "farmer", 100), "Fay");

        refreshSidebars();
        refreshSidebars();
        assertThat(warnings()).containsExactlyInAnyOrder(NOTHING_AT_LEVEL_I, NOTHING_AT_LEVEL_II);

        running.loadGuilds(running.guilds().catalog().guilds());
        refreshSidebars();
        refreshSidebars();
        assertThat(warnings()).as("the reload did not help").containsExactlyInAnyOrder(
                NOTHING_AT_LEVEL_I, NOTHING_AT_LEVEL_II, NOTHING_AT_LEVEL_I, NOTHING_AT_LEVEL_II);
    }

    @Test
    void theNextRefreshGivesAnOrdinarySetOnceTheConfigurationDefinesOneAgain() throws Exception {
        UUID without = running.member("Without", "miner", 100);
        UUID old = memberWhoseSetRanOut("Old");
        running.join(without, "Without");
        running.join(old, "Old");
        refreshSidebars();

        running.loadGuilds(shipped);
        refreshSidebars();

        assertGivenOnce(without, ISSUED);
        assertGivenOnce(old, REPLACED);
        assertThat(warnings()).containsExactly(NOTHING_AT_LEVEL_I);
    }

    @Test
    void theNextRefreshGivesAnOrdinarySetOnceTheMemberHasTheGuildLevelForIt() throws Exception {
        UUID sam = running.member("Sam", "miner", 1000);
        Player player = running.join(sam, "Sam");
        refreshSidebars();
        assertThat(running.standing(sam).assignments()).isEmpty();

        running.onServer(() -> {
            running.guilds().adminAddProgress(player, 200);
            return null;
        });
        settle();
        assertThat(running.standing(sam).state().level()).isEqualTo(2);
        refreshSidebars();

        assertGivenOnce(sam, ISSUED);
        assertThat(running.repository().assignments(sam)).extracting(ActiveAssignment::taskId)
                .isSubsetOf(running.guilds().catalog().guild("miner").orElseThrow().tasks().stream()
                        .filter(task -> task.minLevel() == 2).map(TaskDefinition::id).toList());
    }

    @Test
    void theGuildmasterNeitherReplacesNorCountsASetThatRanOut() throws Exception {
        UUID sam = memberWhoseSetRanOut("Sam");
        running.repository().setTaskScoreboardPreference(sam, false, RunningGuilds.START);
        Player player = running.join(sam, "Sam");
        settle();
        Map<String, List<String>> tables = running.tables();

        visitGuildmaster(player);
        assertThat(running.menu(sam)).containsEntry("View Assignments", List.of("0 active assignment(s)."))
                .containsEntry("Turn In Assignments", List.of("0 completed assignment(s) ready."));
        assertThat(running.told(sam)).isEmpty();

        choose(player, GuildMenuHolder.Action.TURN_IN);
        running.await(() -> !running.told(sam).isEmpty());
        settle();
        assertThat(running.told(sam)).containsExactly("[Guilds] You do not have completed assignments to turn in.");
        assertThat(running.tables().get("assignments")).isEqualTo(tables.get("assignments"));
        assertThat(warnings()).containsExactly(NOTHING_AT_LEVEL_I);
    }

    @Test
    void aSetThatIsStillRunningCountsAsBefore() throws Exception {
        UUID sam = member("Sam", RunningGuilds.START.minus(Duration.ofHours(2)));
        Player player = running.join(sam, "Sam");
        refreshSidebars();

        visitGuildmaster(player);

        assertThat(running.menu(sam)).containsEntry("View Assignments", List.of("2 active assignment(s)."));
        assertThat(running.told(sam)).isEmpty();
        assertThat(warnings()).as("nothing is due yet").isEmpty();
    }

    @Test
    void joiningAtTheGuildmasterStoresTheMembershipAndSaysNothingAboutASet() throws Exception {
        UUID sam = joinAtTheGuildmaster("Sam");

        assertThat(running.standing(sam).state().guildId()).isEqualTo("miner");
        assertThat(running.told(sam)).containsExactly("[Guilds] You joined the Mining Guild.");
        assertThat(running.menu(sam)).containsEntry("View Assignments", List.of("0 active assignment(s)."));
        assertThat(running.tables().get("assignments")).isEmpty();
        assertThat(running.tables().get("paid_membership_receipts")).as("paid as usual").hasSize(1);
        assertThat(warnings()).containsExactly(NOTHING_AT_LEVEL_I);

        running.loadGuilds(shipped);
        UUID kim = joinAtTheGuildmaster("Kim");
        assertThat(running.told(kim)).as("with something to draw").hasSize(7)
                .startsWith(ISSUED, "Guild assignments:").endsWith("[Guilds] You joined the Mining Guild.");
        assertThat(running.menu(kim)).containsEntry("View Assignments", List.of("4 active assignment(s)."));
        assertThat(running.repository().assignments(kim)).hasSize(4);
    }

    @Test
    void switchingAtTheGuildmasterStoresTheMembershipAndSaysNothingAboutASet() throws Exception {
        UUID sam = running.member("Sam", "farmer", 100);
        Player player = running.join(sam, "Sam");
        running.await(() -> running.standing(sam).assignments().size() == 4 && !running.standing(sam).changeInProgress());
        int told = running.told(sam).size();
        running.carry(player, joinCost());

        choose(player, GuildMenuHolder.Action.SWITCH);
        running.await(() -> !running.menu(sam).isEmpty());
        settle();

        assertThat(running.standing(sam).state().guildId()).isEqualTo("miner");
        assertThat(running.told(sam).subList(told, running.told(sam).size()))
                .containsExactly("[Guilds] You changed to the Mining Guild. Previous guild progress has been reset.");
        assertThat(running.tables().get("assignments")).as("the set of the old guild is gone").isEmpty();
        assertThat(warnings()).containsExactly(NOTHING_AT_LEVEL_I);
    }

    @Test
    void joiningAndSwitchingByTheApiSucceedWithoutASet() throws Exception {
        UUID sam = UUID.randomUUID();
        Player player = running.join(sam, "Sam");
        UUID operation = UUID.randomUUID();
        UUID kim = running.member("Kim", "farmer", 100);
        Player other = running.join(kim, "Kim");
        running.await(() -> running.standing(kim).assignments().size() == 4 && !running.standing(kim).changeInProgress());
        int told = running.told(kim).size();

        GuildApiResponse<GuildMemberSnapshot> joined = answer(callback ->
                running.api().joinGuild(operation, player, "miner", "test", callback));
        GuildApiResponse<GuildMemberSnapshot> switched = answer(callback ->
                running.api().switchGuild(UUID.randomUUID(), other, "miner", "test", callback));
        GuildApiResponse<GuildMemberSnapshot> replayed = answer(callback ->
                running.api().joinGuild(operation, player, "miner", "test", callback));
        assertThat(warnings()).as("a join is enough for the server log").containsExactly(NOTHING_AT_LEVEL_I);
        refreshSidebars();

        assertThat(joined.result().code()).isEqualTo("ok");
        assertThat(joined.value().guildId()).isEqualTo("miner");
        assertThat(switched.result().code()).isEqualTo("ok");
        assertThat(replayed.result().code()).isEqualTo("replayed");
        assertThat(running.standing(sam).assignments()).isEmpty();
        assertThat(running.standing(kim).assignments()).isEmpty();
        assertThat(running.tables().get("assignments")).isEmpty();
        assertThat(running.told(sam)).isEmpty();
        assertThat(running.told(kim)).hasSize(told);
        assertThat(warnings()).containsExactly(NOTHING_AT_LEVEL_I);
    }

    /** The player has four Assignments, was told so once, and gets nothing more by another refresh. */
    private void assertGivenOnce(UUID player, String message) throws Exception {
        List<ActiveAssignment> set = running.repository().assignments(player);
        assertThat(set).hasSize(4).noneMatch(assignment -> assignment.expired(running.now()));
        assertThat(running.told(player)).hasSize(6).startsWith(message, "Guild assignments:");
        refreshSidebars();
        assertThat(running.repository().assignments(player)).isEqualTo(set);
        assertThat(running.told(player)).hasSize(6);
    }

    /** A Guild Level I member whose set of two, one of them complete, ended an hour ago. */
    private UUID memberWhoseSetRanOut(String name) {
        return member(name, RunningGuilds.START.minus(Duration.ofHours(25)));
    }

    private UUID member(String name, Instant issued) {
        UUID uuid = running.member(name, "miner", 100);
        List<ActiveAssignment> set = running.repository().replaceAssignments(uuid, "miner",
                shipped.get("miner").tasks().subList(0, 2), issued, issued.plus(Duration.ofHours(24)));
        running.repository().updateAssignmentProgress(set.get(0).id(), 5);
        running.repository().updateAssignmentProgress(set.get(1).id(), 24);
        return uuid;
    }

    private UUID joinAtTheGuildmaster(String name) throws Exception {
        UUID uuid = UUID.randomUUID();
        Player player = running.join(uuid, name);
        running.carry(player, joinCost());
        choose(player, GuildMenuHolder.Action.APPLY);
        running.await(() -> !running.menu(uuid).isEmpty());
        settle();
        return uuid;
    }

    /** What the Mining Guild asks of a player who joins. */
    private ItemStack[] joinCost() {
        List<ItemStack> stacks = new ArrayList<>();
        for (JoinRequirement requirement : shipped.get("miner").joinRequirements()) {
            Material material = requirement.materials().iterator().next();
            for (int left = requirement.amount(); left > 0; left -= 64) {
                stacks.add(new ItemStack(material, Math.min(64, left)));
            }
        }
        return stacks.toArray(ItemStack[]::new);
    }

    private void visitGuildmaster(Player player) throws Exception {
        running.onServer(() -> {
            running.guilds().handleLeaderInteraction(player, "miner");
            return null;
        });
        running.await(() -> !running.menu(player.getUniqueId()).isEmpty());
        settle();
    }

    private void choose(Player player, GuildMenuHolder.Action action) throws Exception {
        running.onServer(() -> {
            running.guilds().handleGuildMenuAction(player, "miner", action);
            return null;
        });
    }

    /** Refreshes the sidebars as the plugin's timer does, and waits until all that this started is done. */
    private void refreshSidebars() throws Exception {
        running.onServer(() -> {
            running.guilds().refreshTaskScoreboards();
            return null;
        });
        settle();
    }

    /** Lets everything that was started reach storage and come back. */
    private void settle() throws Exception {
        running.storage().barrier().get(5, TimeUnit.SECONDS);
        running.onServer(() -> null);
    }

    private List<String> warnings() {
        return running.log().messages(Level.WARNING);
    }

    /** A number that changes when anybody else has written to the database, even if no row differs. */
    private static int committedWrites(Connection watcher) throws Exception {
        try (Statement statement = watcher.createStatement(); ResultSet version = statement.executeQuery("PRAGMA data_version")) {
            return version.getInt(1);
        }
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
}
