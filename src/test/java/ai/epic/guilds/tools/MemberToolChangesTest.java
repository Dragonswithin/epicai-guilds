package ai.epic.guilds.tools;

import static ai.epic.guilds.tools.ToolAnswers.inner;
import static ai.epic.guilds.tools.ToolAnswers.rows;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import ai.epic.guilds.command.AdminAssignmentCommandHandler;
import ai.epic.guilds.command.AdminProgressCommandHandler;
import ai.epic.guilds.domain.ActiveAssignment;
import ai.epic.guilds.domain.AssignmentStreak;
import ai.epic.guilds.domain.GuildDefinition;
import ai.epic.guilds.domain.TaskType;
import ai.epic.guilds.service.RunningGuilds;
import java.time.Duration;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.logging.Level;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;

/**
 * Covers every operation of {@link MemberToolChanges} on a {@link RunningGuilds}, planned and applied
 * through {@link ToolPlans} as {@link ToolSocket} does it: what the plan shows while nothing has
 * changed yet, that a plan which nobody can undo needs a second agreement, the state afterwards, each
 * refusal, a state that moved in between, a failure that comes after the answer, and that the
 * administrator's command does the same.
 */
@ResourceLock("bukkit-server-singleton")
class MemberToolChangesTest extends ToolChangeFixture {
    /** The set of {@link #joinBusyMember}, in words and as stored. */
    private static final String SET = "Mine 32 coal ore (5 of 32, in progress), Smelt 24 iron ingots (24 of 24, ready)";
    private static final List<Object> STORED_SET = List.of(
            Map.of("id", "coal_run", "progress", 5L, "goal", 32L, "turnedIn", false),
            Map.of("id", "smelt_iron_starter", "progress", 24L, "goal", 24L, "turnedIn", false));
    private static final String BY_LEADER = "The player is then due a new Assignment set. The player has the Assignment Sidebar "
            + "off, so it comes when the player uses the leader of their guild.";

    @Test
    void settingGuildXpShowsBothRanksAndDoesWhatTheCommandDoes() throws Exception {
        UUID sam = joinMember("Sam", 100).getUniqueId();
        Player other = joinMember("Other", 100);
        Object standing = running.standing(sam);

        Map<String, Object> plan = plan("set_guild_xp", "player", "sam", "xp", 1500L);

        assertThat(plan.get("effect")).isEqualTo("Sam has 1500 Guild XP in the Mining Guild instead of 100, and is Miner II instead "
                + "of Miner I. The Kits, Boosts, Passive Perks and new Assignments of that Guild Level are open at once, and "
                + "those above it are not. Nothing is handed out or taken away, and nobody is told.");
        assertThat(plan.get("before")).isEqualTo(Map.of(sam.toString(),
                Map.of("name", "Sam", "guild", "miner", "guildXp", 100L, "guildLevel", 1L)));
        assertThat((String) plan.get("undo")).startsWith("Set the Guild XP to 100 again.");
        assertThat(plan.get("permanent")).isEqualTo(false);
        assertThat(running.standing(sam)).as("only planned").isEqualTo(standing);

        assertThat(after(applyWhileStorageIsBusy(plan), sam)).containsEntry("guildXp", 100L)
                .containsEntry("beingSaved", Map.of("guildXp", 1500L, "guildLevel", 2L));
        settle(sam);
        assertThat(read("member", "player", "Sam")).containsEntry("guildXp", 1500L).containsEntry("rank", "Miner II");
        assertThat(running.told(sam)).isEmpty();

        assertThat(answerTo(other, "progress", "set", "Other", "1500")).isEqualTo("Set guild XP for Other.");
        assertThat(exceptIdentity("Sam")).isEqualTo(exceptIdentity("Other"));

        apply(plan("set_guild_xp", "player", sam.toString(), "xp", 100L));
        settle(sam);
        assertThat(running.standing(sam)).as("the undo, followed").usingRecursiveComparison()
                .ignoringFields("state.updatedAt").isEqualTo(standing);
        assertThat(log.messages(Level.WARNING)).isEmpty();
    }

    @Test
    void settingGuildXpWithinALevelSaysThatTheRankStays() throws Exception {
        joinMember("Sam", 100);

        assertThat((String) plan("set_guild_xp", "player", "Sam", "xp", 120L).get("effect"))
                .isEqualTo("Sam has 120 Guild XP in the Mining Guild instead of 100, and stays Miner I. "
                        + "Nothing is handed out or taken away, and nobody is told.");
        assertThat(refused("set_guild_xp", "player", "Sam", "xp", 100L).getMessage()).isEqualTo("Sam has 100 Guild XP already.");
    }

    @Test
    void settingGuildXpTakesOnlyAWholeAmount() {
        for (Object wrong : new Object[] {-1L, 1L + Integer.MAX_VALUE, "300", 12.5D, true}) {
            ToolFailure refusal = refused("set_guild_xp", "player", "Sam", "xp", wrong);
            assertThat(refusal.code()).isEqualTo(ToolFailure.Code.INVALID_INPUT);
            assertThat(refusal.getMessage()).isEqualTo("xp must be a whole number from 0 to 2147483647");
        }
        assertThat(refused("set_guild_xp", "player", "Sam").getMessage()).startsWith("xp is required");
    }

    @Test
    void aResetShowsAllThatIsLostAndDoesWhatTheCommandDoes() throws Exception {
        UUID sam = joinBusyMember("Sam").getUniqueId();
        joinBusyMember("Other");
        Player operator = joinMember("Operator", 0);
        Map<String, List<String>> tables = running.tables();

        Map<String, Object> plan = plan("reset_progress", "player", "Sam");

        assertThat(plan.get("effect")).isEqualTo("Sam starts again in the Mining Guild as Miner I with 0 Guild XP instead of 1500 as "
                + "Miner II. Deleted for good: the Assignments " + SET + "; the Assignment streak of 3 days; the cooldowns of the "
                + "claimed Kits Miner I Starter, so that each can be claimed again at its Guild Level. Only the Guild XP can be set "
                + "again. The player stays in the guild and keeps all items, and nobody is told. " + BY_LEADER);
        assertThat(plan.get("before")).isEqualTo(Map.of(sam.toString(), Map.of("name", "Sam", "guild", "miner", "guildXp", 1500L,
                "guildLevel", 2L, "assignments", STORED_SET,
                "streak", Map.of("days", 3L, "maxDays", 5L, "lastCompletedOn", "2026-07-13"),
                "kitsClaimedAt", Map.of("starter", "2026-07-14T18:00:00Z"))));
        refusesWithoutAgreement(plan);
        assertThat(running.tables()).as("neither the plan nor applying it without agreement did anything").isEqualTo(tables);

        assertThat(after(applyWhileStorageIsBusy(plan("reset_progress", "player", "Sam")), sam)).containsEntry("guildXp", 1500L)
                .containsEntry("assignments", STORED_SET).containsEntry("beingSaved", "the reset");
        settle(sam);
        Map<String, Object> member = read("member", "player", "Sam");
        assertThat(member).containsEntry("guild", "miner").containsEntry("guildXp", 0L).containsEntry("rank", "Miner I")
                .containsEntry("assignmentSet", null).containsEntry("kitsClaimedAt", Map.of());
        assertThat(inner(member, "streak")).containsEntry("days", 0L).containsEntry("lastCompletedOn", null);
        assertThat(running.told(sam)).isEmpty();

        assertThat(answerTo(operator, "progress", "reset", "Other")).isEqualTo("Reset guild progress for Other.");
        assertThat(exceptIdentity("Sam")).isEqualTo(exceptIdentity("Other"));
        ToolFailure nothing = refused("reset_progress", "player", "Sam");
        assertThat(nothing.code()).isEqualTo(ToolFailure.Code.REFUSED);
        assertThat(nothing.getMessage()).isEqualTo("Sam has no Guild XP, Assignments, streak or claimed Kits in the Mining Guild, "
                + "so there is nothing to reset.");
        assertThat(log.messages(Level.WARNING)).isEmpty();
        assertThat(log.messages(Level.INFO)).contains(
                "Resetting the guild progress of Sam for an AI assistant is done. The Guild XP is 0.");
    }

    @Test
    void aResetThatTakesOnlyGuildXpCanBeUndone() throws Exception {
        UUID sam = joinMember("Sam", 100).getUniqueId();

        Map<String, Object> plan = plan("reset_progress", "player", "Sam");

        assertThat(plan.get("effect")).isEqualTo("Sam starts again in the Mining Guild as Miner I with 0 Guild XP instead of 100 as "
                + "Miner I. The player stays in the guild and keeps all items, and nobody is told. " + BY_LEADER);
        assertThat(plan.get("permanent")).isEqualTo(false);
        assertThat((String) plan.get("undo")).startsWith("Set the Guild XP to 100 again.");
        apply(plan);
        settle(sam);
        assertThat(running.standing(sam).state().xp()).isZero();
    }

    @Test
    void aResetAtTheStartSaysThatOnlyTheRestGoes() throws Exception {
        UUID sam = running.member("Sam", "miner", 0);
        running.repository().setTaskScoreboardPreference(sam, false, RunningGuilds.START);
        running.repository().recordKitClaim(sam, "miner", "a_kit_that_is_gone", RunningGuilds.START);
        running.join(sam, "Sam");

        Map<String, Object> plan = plan("reset_progress", "player", "Sam");

        assertThat((String) plan.get("effect")).startsWith("Sam starts again in the Mining Guild as Miner I with 0 Guild XP, as now. "
                + "Deleted for good: the cooldowns of the claimed Kits a_kit_that_is_gone, so that each can be claimed again at its "
                + "Guild Level. The player stays in the guild");
        assertThat(plan.get("permanent")).isEqualTo(true);
        applyForGood(plan);
        settle(sam);
        assertThat(running.standing(sam).kitsClaimedAt()).isEmpty();
    }

    @Test
    void aRerollDeletesTheOldSetAndDoesWhatTheCommandDoes() throws Exception {
        UUID sam = joinBusyMember("Sam").getUniqueId();
        UUID other = joinBusyMember("Other").getUniqueId();
        Player operator = joinMember("Operator", 0);
        List<ActiveAssignment> old = running.standing(sam).assignments();
        Map<String, List<String>> tables = running.tables();

        Map<String, Object> plan = plan("reroll_assignment", "player", "Sam");

        long open = miner().tasks().stream().filter(task -> task.openAt(2)).count();
        assertThat(plan.get("effect")).isEqualTo("Sam gets 4 new Assignments in the Mining Guild at once, for 24 hours, and is told. "
                + "The plugin draws from the " + open + " that are open at Guild Level II. Deleted for good: " + SET + ". The 1500 "
                + "Guild XP, the streak and the Kit cooldowns stay.");
        assertThat(plan.get("before")).isEqualTo(Map.of(sam.toString(),
                Map.of("name", "Sam", "guild", "miner", "assignments", STORED_SET)));
        refusesWithoutAgreement(plan);
        assertThat(running.tables()).as("neither the plan nor applying it without agreement did anything").isEqualTo(tables);

        assertThat(after(applyWhileStorageIsBusy(plan("reroll_assignment", "player", "Sam")), sam))
                .containsEntry("assignments", STORED_SET).containsEntry("beingSaved", "a new set");
        settle(sam);
        List<ActiveAssignment> drawn = running.standing(sam).assignments();
        assertThat(drawn).hasSize(4).doesNotContainAnyElementsOf(old).allSatisfy(assignment -> {
            assertThat(assignment.progress()).isZero();
            assertThat(assignment.expiresAt()).isEqualTo(RunningGuilds.START.plus(Duration.ofHours(24)));
        });
        assertThat(rows(inner(read("member", "player", "Sam"), "assignmentSet"), "assignments")).extracting(row -> row.get("id"))
                .containsExactlyElementsOf(drawn.stream().map(assignment -> (Object) assignment.taskId()).toList());
        assertThat(log.messages(Level.INFO)).contains("Drawing new Assignments for Sam for an AI assistant is done. They are "
                + String.join(", ", drawn.stream().map(ActiveAssignment::taskId).toList()) + ".");

        assertThat(answerTo(operator, "assignment", "reroll", "Other")).isEqualTo("Rerolled assignments for Other.");
        assertThat(running.standing(other).assignments()).hasSize(4);
        assertThat(running.told(sam).getFirst()).isEqualTo(running.told(other).getFirst())
                .contains("Your new 24-hour guild assignments are ready.");
        Map<String, Object> byTool = exceptIdentity("Sam");
        Map<String, Object> byCommand = exceptIdentity("Other");
        assertThat(byTool.remove("assignmentSet")).as("each draws its own").isNotNull();
        assertThat(byCommand.remove("assignmentSet")).isNotNull();
        assertThat(byTool).as("the rest stays").isEqualTo(byCommand).containsEntry("guildXp", 1500L);
        assertThat(log.messages(Level.WARNING)).isEmpty();
    }

    @Test
    void aRerollForAPlayerWithoutASetLosesNothingAndCanBeUndone() throws Exception {
        UUID sam = joinMember("Sam", 100).getUniqueId();

        Map<String, Object> plan = plan("reroll_assignment", "player", "Sam");

        assertThat((String) plan.get("effect")).contains("The player has none now.").doesNotContain("for good");
        assertThat(plan.get("before")).isEqualTo(Map.of(sam.toString(),
                Map.of("name", "Sam", "guild", "miner", "assignments", List.of())));
        assertThat(plan.get("permanent")).isEqualTo(false);
        assertThat((String) plan.get("undo")).startsWith("Delete the new set with clear_assignment");
        apply(plan);
        settle(sam);
        assertThat(running.standing(sam).assignments()).hasSize(4);

        applyForGood(plan("clear_assignment", "player", "Sam"));
        settle(sam);
        assertThat(running.standing(sam).assignments()).as("the undo, followed").isEmpty();
    }

    @Test
    void aRerollIsRefusedWhenNoAssignmentIsOpenAtThePlayersLevel() throws Exception {
        UUID sam = joinBusyMember("Sam").getUniqueId();
        Player operator = joinMember("Operator", 0);
        Map<String, Object> earlier = plan("reroll_assignment", "player", "Sam");
        running.removeAssignmentsOpenAt("miner", 2);
        Map<String, List<String>> tables = running.tables();

        ToolFailure refusal = refused("reroll_assignment", "player", "Sam");

        assertThat(refusal.code()).isEqualTo(ToolFailure.Code.REFUSED);
        assertThat(refusal.getMessage()).isEqualTo("The Mining Guild has no Assignment that is open at Guild Level II, so the plugin "
                + "cannot draw a set and changed nothing. config.yml has to define one, or the player needs more Guild XP.");
        assertThat(answerTo(operator, "assignment", "reroll", "Sam")).as("the command refuses for the same reason")
                .isEqualTo("Assignment update failed: " + refusal.getMessage());
        ToolFailure late = catchThrowableOfType(ToolFailure.class, () -> applyForGood(earlier));
        assertThat(late.code()).isEqualTo(ToolFailure.Code.REFUSED);
        assertThat(late.getMessage()).as("a plan from before the edit").isEqualTo(refusal.getMessage());
        assertThat(running.tables()).isEqualTo(tables);
        assertThat(running.told(sam)).isEmpty();
    }

    @Test
    void deletingASetShowsWhatIsLostAndDoesWhatTheCommandDoes() throws Exception {
        UUID sam = joinBusyMember("Sam").getUniqueId();
        joinBusyMember("Other");
        Player operator = joinMember("Operator", 0);
        Map<String, List<String>> tables = running.tables();

        Map<String, Object> plan = plan("clear_assignment", "player", "Sam");

        assertThat(plan.get("effect")).isEqualTo("Sam has no Assignments in the Mining Guild any more, and is not told. Deleted for "
                + "good: " + SET + ". The 1500 Guild XP, the streak and the Kit cooldowns stay. " + BY_LEADER);
        assertThat(plan.get("before")).isEqualTo(Map.of(sam.toString(),
                Map.of("name", "Sam", "guild", "miner", "assignments", STORED_SET)));
        refusesWithoutAgreement(plan);
        assertThat(running.tables()).as("neither the plan nor applying it without agreement did anything").isEqualTo(tables);

        assertThat(after(applyWhileStorageIsBusy(plan("clear_assignment", "player", "Sam")), sam))
                .containsEntry("assignments", STORED_SET).containsEntry("beingSaved", "the deletion");
        settle(sam);
        assertThat(read("member", "player", "Sam")).containsEntry("assignmentSet", null).containsEntry("guildXp", 1500L);
        assertThat(running.told(sam)).isEmpty();

        assertThat(answerTo(operator, "assignment", "clear", "Other")).isEqualTo("Cleared assignments for Other.");
        assertThat(exceptIdentity("Sam")).isEqualTo(exceptIdentity("Other"));
        ToolFailure nothing = refused("clear_assignment", "player", "Sam");
        assertThat(nothing.code()).isEqualTo(ToolFailure.Code.REFUSED);
        assertThat(nothing.getMessage()).isEqualTo("Sam has no Assignments, so there is nothing to delete.");
        assertThat(log.messages(Level.WARNING)).isEmpty();
        assertThat(log.messages(Level.INFO)).contains(
                "Deleting the Assignments of Sam for an AI assistant is done. The player has none now.");
    }

    @Test
    void theNextSetComesByItselfForAPlayerWithTheSidebar() throws Exception {
        UUID sam = running.member("Sam", "miner", 0);
        running.join(sam, "Sam");
        running.await(() -> !running.standing(sam).assignments().isEmpty() && !running.standing(sam).changeInProgress());

        assertThat((String) plan("clear_assignment", "player", "Sam").get("effect"))
                .endsWith("The player has the Assignment Sidebar on, so it comes by itself within 5 seconds.");
    }

    @Test
    void noNewSetIsPromisedWhenNoAssignmentIsOpenAtThePlayersLevelAfterwards() throws Exception {
        UUID sam = joinBusyMember("Sam").getUniqueId();
        running.removeAssignmentsOpenAt("miner", 1);

        assertThat((String) plan("reset_progress", "player", "Sam").get("effect")).as("Miner II becomes Miner I")
                .endsWith(" and nobody is told. The Mining Guild has no Assignment that is open at Guild Level I, so the player "
                        + "then gets no new set. config.yml has to define one, or the player needs more Guild XP.");
        assertThat((String) plan("clear_assignment", "player", "Sam").get("effect")).as("Miner II stays Miner II")
                .endsWith("the Kit cooldowns stay. " + BY_LEADER);

        running.removeAssignmentsOpenAt("miner", 2);
        Map<String, Object> plan = plan("clear_assignment", "player", "Sam");
        assertThat((String) plan.get("effect")).endsWith("the Kit cooldowns stay. The Mining Guild has no Assignment that is open "
                + "at Guild Level II, so the player then gets no new set. config.yml has to define one, or the player needs more "
                + "Guild XP.");
        applyForGood(plan);
        settle(sam);
        assertThat(running.standing(sam).assignments()).as("deleting works all the same").isEmpty();
        assertThat(running.told(sam)).isEmpty();
    }

    @Test
    void everyChangeIsRefusedForTheReasonsOfItsCommand() throws Exception {
        running.member("Away", "miner", 0);
        running.connect(UUID.randomUUID(), "Arriving");
        running.join(UUID.randomUUID(), "Stranger");
        UUID paused = running.member("Paused", "miner", 0);
        running.mark(paused, "paid_membership_operation", UUID.randomUUID().toString());
        running.join(paused, "Paused");
        UUID old = UUID.randomUUID();
        running.repository().joinGuild(old, "Old", "tailor", running.now());
        running.join(old, "Old");
        Player operator = running.join(UUID.randomUUID(), "Operator");

        for (String[] change : new String[][] {
                {"set_guild_xp", "progress", "set", "Guild progress update failed: "},
                {"reset_progress", "progress", "reset", "Guild progress update failed: "},
                {"reroll_assignment", "assignment", "reroll", "Assignment update failed: "},
                {"clear_assignment", "assignment", "clear", "Assignment update failed: "}}) {
            ToolFailure away = refusedFor("Away", change[0]);
            assertThat(away.code()).as(change[0]).isEqualTo(ToolFailure.Code.REFUSED);
            assertThat(away.getMessage()).isEqualTo("No connected player is Away. " + NOT_CONNECTED);
            assertThat(refusedFor("Arriving", change[0]).code()).as(change[0]).isEqualTo(ToolFailure.Code.NOT_READY);
            for (String player : List.of("Stranger", "Paused", "Old")) {
                String command = change[2].equals("set")
                        ? answerTo(operator, change[1], change[2], player, "5")
                        : answerTo(operator, change[1], change[2], player);
                ToolFailure refusal = refusedFor(player, change[0]);
                assertThat(refusal.code()).as(change[0] + " for " + player).isEqualTo(ToolFailure.Code.REFUSED);
                assertThat(change[3] + refusal.getMessage()).as(change[0] + " for " + player).startsWith(command + " ");
            }
        }
    }

    @Test
    void everyChangeWaitsForAnotherOneOfTheSamePlayer() throws Exception {
        Player player = joinBusyMember("Sam");
        CountDownLatch release = holdStorage();
        running.onServer(() -> {
            running.guilds().adminAddProgress(player, 7);
            return null;
        });

        for (String change : List.of("set_guild_xp", "reset_progress", "reroll_assignment", "clear_assignment")) {
            assertThat(refusedFor("Sam", change).getMessage()).as(change)
                    .isEqualTo("Another guild change is already in progress. Try again in a moment.");
        }
        release.countDown();
        settle(player.getUniqueId());
        assertThat(running.standing(player.getUniqueId()).state().xp()).isEqualTo(1507);
    }

    @Test
    void aPlanEndsWhenWhatWouldBeLostHasGrown() throws Exception {
        Player player = joinBusyMember("Sam");
        UUID sam = player.getUniqueId();
        Map<String, Object> xp = plan("set_guild_xp", "player", "Sam", "xp", 300L);
        List<Map<String, Object>> plans = List.of(plan("reset_progress", "player", "Sam"),
                plan("reroll_assignment", "player", "Sam"), plan("clear_assignment", "player", "Sam"));

        running.onServer(() -> {
            running.guilds().recordProgress(player, TaskType.BREAK_BLOCK, Material.COAL_ORE, null, 1);
            return null;
        });
        running.await(() -> running.standing(sam).assignments().getFirst().progress() == 6);
        settle(sam);
        for (Map<String, Object> plan : plans) {
            assertThat(refusedToApply(plan).code()).as((String) plan.get("operation")).isEqualTo(ToolFailure.Code.CHANGED);
        }

        running.onServer(() -> {
            running.guilds().adminAddProgress(player, 7);
            return null;
        });
        settle(sam);
        assertThat(refusedToApply(xp).code()).isEqualTo(ToolFailure.Code.CHANGED);
        assertThat(running.standing(sam).state().xp()).isEqualTo(1507);
        assertThat(running.standing(sam).assignments()).hasSize(2);
    }

    @Test
    void whatCannotBeSavedIsAWarningInTheServerLog() throws Exception {
        for (String name : List.of("Ann", "Ben", "Cem", "Dee")) {
            joinBusyMember(name);
        }
        List<Map<String, Object>> plans = List.of(plan("set_guild_xp", "player", "Ann", "xp", 300L),
                plan("reset_progress", "player", "Ben"), plan("reroll_assignment", "player", "Cem"),
                plan("clear_assignment", "player", "Dee"));
        running.repository().close();

        for (Map<String, Object> plan : plans) {
            applyWhileStorageIsBusy(plan);
        }

        running.await(() -> log.messages(Level.WARNING).size() == 4);
        assertThat(log.messages(Level.WARNING)).containsExactlyInAnyOrder(
                "Saving the Guild XP that an AI assistant set for Ann failed. Could not save Guild XP.",
                "Resetting the guild progress of Ben for an AI assistant failed. Could not save Guild XP.",
                "Drawing new Assignments for Cem for an AI assistant failed. Could not save the Assignment update.",
                "Deleting the Assignments of Dee for an AI assistant failed. Could not save the Assignment update.");
    }

    /** As {@link #joinMember}, with 1500 Guild XP and all that a reset deletes: Assignments, a streak and a claimed Kit. */
    private Player joinBusyMember(String name) throws Exception {
        UUID uuid = running.member(name, "miner", 1500);
        List<ActiveAssignment> set = running.repository().replaceAssignments(uuid, "miner", miner().tasks().subList(0, 2),
                RunningGuilds.START.minus(Duration.ofHours(2)), RunningGuilds.START.plus(Duration.ofHours(22)));
        running.repository().updateAssignmentProgress(set.get(0).id(), 5);
        running.repository().updateAssignmentProgress(set.get(1).id(), 24);
        running.repository().saveAssignmentStreak(
                new AssignmentStreak(uuid, "miner", 3, LocalDate.parse("2026-07-13"), RunningGuilds.START));
        running.repository().recordKitClaim(uuid, "miner", "starter", RunningGuilds.START.minus(Duration.ofHours(1)));
        running.repository().setTaskScoreboardPreference(uuid, false, RunningGuilds.START);
        return running.join(uuid, name);
    }

    private GuildDefinition miner() {
        return running.guilds().catalog().guild("miner").orElseThrow();
    }

    private void refusesWithoutAgreement(Map<String, Object> plan) {
        assertThat(plan.get("permanent")).isEqualTo(true);
        assertThat(plan.get("undo")).isEqualTo("Nothing can undo this.");
        ToolFailure refusal = refusedToApply(plan);
        assertThat(refusal.code()).isEqualTo(ToolFailure.Code.INVALID_INPUT);
        assertThat(refusal.getMessage()).startsWith("Nothing can undo this change, so nothing was done.");
    }

    private ToolFailure refusedFor(String player, String operation) {
        return operation.equals("set_guild_xp")
                ? refused(operation, "player", player, "xp", 5L)
                : refused(operation, "player", player);
    }

    private static Map<String, Object> after(Map<String, Object> answer, UUID player) {
        return inner(inner(answer, "after"), player.toString());
    }

    /** What {@code member} says about a player, without who it is. */
    private Map<String, Object> exceptIdentity(String player) throws Exception {
        Map<String, Object> member = new HashMap<>(read("member", "player", player));
        member.keySet().removeAll(List.of("uuid", "name"));
        return member;
    }

    /** Waits until nothing of the player is being saved, and until that was logged. */
    private void settle(UUID player) throws Exception {
        running.await(() -> !running.standing(player).changeInProgress());
        running.onServer(() -> null);
    }

    /** Has an operator use a command of {@code /epicaiguilds}, and waits for what it says in the end. */
    private String answerTo(Player operator, String... arguments) throws Exception {
        UUID uuid = operator.getUniqueId();
        int said = running.told(uuid).size();
        running.onServer(() -> {
            if (arguments[0].equals("progress")) {
                AdminProgressCommandHandler.handle(running.guilds(), operator, arguments);
            } else {
                AdminAssignmentCommandHandler.handle(running.guilds(), operator, arguments);
            }
            return null;
        });
        running.await(() -> running.told(uuid).size() > said);
        return running.told(uuid).get(said);
    }
}
