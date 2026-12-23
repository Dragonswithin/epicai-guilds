package ai.epic.guilds.service;

import static org.assertj.core.api.Assertions.assertThat;

import ai.epic.guilds.domain.ActiveAssignment;
import ai.epic.guilds.domain.GuildDefinition;
import ai.epic.guilds.domain.PlayerGuildState;
import ai.epic.guilds.domain.PlayerRecovery;
import ai.epic.guilds.domain.TaskDefinition;
import ai.epic.guilds.service.AssignmentIssueRules.Rule;
import ai.epic.guilds.service.AssignmentIssueRules.Verdict;
import java.io.File;
import java.lang.reflect.Field;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;

/**
 * Holds {@link AssignmentIssueRules} to what the plugin really does. Each test puts a player of a
 * {@link RunningGuilds} into one situation, reads the rules, and then lets the plugin act: the
 * Assignment Sidebar, which gives a set when one is due, or the operator's reroll, which refuses
 * with a code of its own. The member starts with the sidebar off, because with it on joining alone
 * already gives a set.
 */
@ResourceLock("bukkit-server-singleton")
class AssignmentIssueRulesTest {
    @TempDir
    File folder;

    private RunningGuilds running;
    private UUID member;

    @BeforeEach
    void start() throws Exception {
        running = RunningGuilds.open(folder);
        member = running.member("Sam", "miner", 0);
        running.repository().setTaskScoreboardPreference(member, false, RunningGuilds.START);
    }

    @AfterEach
    void stop() throws Exception {
        assertThat(running.trespasses()).isEmpty();
        running.close();
    }

    @Test
    void aMemberWithoutASetPassesEveryRuleAndTheSidebarThenGivesOne() throws Exception {
        Player player = running.join(member, "Sam");

        assertThat(rules()).allSatisfy(rule -> assertThat(rule.verdict()).as(rule.name()).isEqualTo(Verdict.PASSED));
        assertThat(rules()).allSatisfy(rule -> assertThat(rule.satisfiedBy()).as(rule.name()).isNull());
        settle();
        assertThat(running.repository().assignments(member)).as("explaining gives nothing").isEmpty();

        showSidebar(player);
        running.await(() -> running.repository().assignments(member).size() == 4);
    }

    @Test
    void aRunningSetHoldsTheNextOneBackUntilItsTimeIsUpEvenWhenAllIsTurnedIn() throws Exception {
        showSidebar(running.join(member, "Sam"));
        running.await(() -> running.standing(member).assignments().size() == 4);
        List<Long> first = assignmentIds();

        Rule running1 = rule("current_set_ended");
        assertThat(running1.verdict()).isEqualTo(Verdict.FAILED);
        assertThat(running1.saw()).isEqualTo("a set of 4 Assignments (4 in progress) that runs until 2026-07-15T19:00:00Z");
        assertThat(running1.satisfiedBy()).startsWith("The set runs out in 1d 0h.").contains("/epicaiguilds assignment reroll Sam");

        running.repository().markAssignmentsTurnedIn(first);
        running.leave(running.bukkitPlayer(member));
        running.join(member, "Sam");
        assertThat(rule("current_set_ended").saw()).contains("(4 turned in)");
        refreshSidebars();
        settle();
        assertThat(assignmentIds()).as("the plugin agrees: nothing new is given").isEqualTo(first);

        running.setNow(RunningGuilds.START.plus(Duration.ofHours(24)));
        assertThat(rule("current_set_ended").verdict()).isEqualTo(Verdict.PASSED);
        assertThat(rule("current_set_ended").saw()).isEqualTo("all 4 Assignments of the last set have expired");
        refreshSidebars();
        running.await(() -> !assignmentIds().equals(first));
    }

    @Test
    void aGuildWithNothingOpenAtTheLevelIsRefusedAsTheRulesSay() throws Exception {
        showSidebar(running.join(member, "Sam"));
        running.await(() -> running.standing(member).assignments().size() == 4);
        List<Long> set = assignmentIds();
        running.removeAssignmentsOpenAt("miner", 1);

        Rule none = rule("assignment_open_at_level");
        assertThat(none.verdict()).isEqualTo(Verdict.FAILED);
        assertThat(none.saw()).isEqualTo("The Mining Guild has no Assignment that is open at Guild Level I");
        assertThat(none.satisfiedBy()).isEqualTo("config.yml has to define one, or the player needs more Guild XP.");
        assertThat(rule("current_set_ended").satisfiedBy()).as("no way that would be refused")
                .startsWith("The set runs out in 1d 0h.").doesNotContain("reroll");
        assertThat(reroll(member).code()).isEqualTo("no_open_assignment");
        assertThat(assignmentIds()).isEqualTo(set);

        running.setNow(RunningGuilds.START.plus(Duration.ofHours(24)));
        assertThat(rules()).filteredOn(rule -> rule.verdict() == Verdict.FAILED).as("the only reason left").containsExactly(none);
        refreshSidebars();
        settle();
        assertThat(assignmentIds()).as("the plugin agrees: nothing new is given").isEqualTo(set);
    }

    @Test
    void aPlayerWithoutAGuildIsRefusedAsTheRulesSay() throws Exception {
        UUID stranger = UUID.randomUUID();
        running.join(stranger, "Stranger");

        Map<String, Rule> rules = named(stranger, null);
        assertThat(rules.get("in_a_guild").verdict()).isEqualTo(Verdict.FAILED);
        assertThat(rules.get("guild_configured").verdict()).isEqualTo(Verdict.UNKNOWN);
        assertThat(rules.get("assignment_open_at_level").verdict()).isEqualTo(Verdict.UNKNOWN);
        assertThat(reroll(stranger).code()).isEqualTo("no_guild");
    }

    @Test
    void aGuildThatTheConfigurationNoLongerDefinesIsRefusedAsTheRulesSay() throws Exception {
        running.join(member, "Sam");
        withoutGuild("miner");

        assertThat(rule("in_a_guild").verdict()).isEqualTo(Verdict.PASSED);
        assertThat(rule("guild_configured").verdict()).isEqualTo(Verdict.FAILED);
        assertThat(rule("guild_configured").saw()).isEqualTo("config.yml defines no guild miner");
        assertThat(reroll(member).code()).isEqualTo("unknown_guild");
    }

    @Test
    void aRecoveryPausedAtJoinIsRefusedAsTheRulesSay() throws Exception {
        running.mark(member, "paid_membership_operation", UUID.randomUUID().toString());
        running.join(member, "Sam");

        Rule paused = rule("recovery_not_paused");
        assertThat(paused.verdict()).isEqualTo(Verdict.FAILED);
        assertThat(paused.saw()).isEqualTo(PlayerRecovery.PAID_MEMBERSHIP.reviewReason());
        assertThat(paused.satisfiedBy()).startsWith("An administrator compares the player's items with the open paid membership receipt.");
        assertThat(reroll(member).code()).isEqualTo("recovery_required");
    }

    @Test
    void aMarkThatDoesNotMatchTheSessionIsReportedBeforeTheNextActionPausesIt() throws Exception {
        Player player = running.join(member, "Sam");
        running.mark(member, "paid_membership_operation", UUID.randomUUID().toString());

        Rule mismatch = rule("recovery_not_paused");
        assertThat(mismatch.verdict()).isEqualTo(Verdict.FAILED);
        assertThat(mismatch.saw()).startsWith("the paid membership marker on the player does not match this session");
        assertThat(running.standing(member).pausedRecovery()).as("looking pauses nothing").isNull();
        assertThat(running.told(member)).isEmpty();

        running.onServer(() -> {
            running.guilds().showStatus(player);
            return null;
        });
        assertThat(running.standing(member).pausedRecovery()).isEqualTo(PlayerRecovery.PAID_MEMBERSHIP);
    }

    @Test
    void anOpenReceiptIsRefusedAsTheRulesSay() throws Exception {
        running.join(member, "Sam");
        running.repository().prepareKitClaimReceipt(
                UUID.randomUUID(), member, "miner", "starter", 1, 3_600L, new byte[] {1}, running.now());

        Rule open = rule("receipts_settled");
        assertThat(open.verdict()).isEqualTo(Verdict.FAILED);
        assertThat(open.saw()).isEqualTo("an open Kit, Boost or Shop receipt");
        assertThat(reroll(member).success()).isFalse();
        assertThat(running.repository().assignments(member)).isEmpty();
    }

    @Test
    void anotherChangeInProgressIsRefusedAsTheRulesSay() throws Exception {
        running.join(member, "Sam");
        assertThat(running.onServer(() -> field("membershipMutationGate", PlayerMutationGate.class).tryBegin(member))).isTrue();

        assertThat(rule("no_other_change").verdict()).isEqualTo(Verdict.FAILED);
        assertThat(reroll(member).code()).isEqualTo("mutation_in_progress");
    }

    @Test
    @SuppressWarnings("unchecked")
    void anUnsettledKitPackageIsRefusedAsTheRulesSay() throws Exception {
        running.join(member, "Sam");
        running.onServer(() -> field("provisionalKitPackageUnpackOperations", Map.class).put(member, UUID.randomUUID()));

        assertThat(rule("kit_package_settled").verdict()).isEqualTo(Verdict.FAILED);
        assertThat(rule("kit_package_settled").satisfiedBy()).isEqualTo("The player leaves the server and joins again.");
        assertThat(reroll(member).code()).isEqualTo("reconnect_required");
    }

    @Test
    void aConnectedPlayerWhoseDataIsNotLoadedYetFailsOnlyThatRule() throws Exception {
        running.connect(member, "Sam");

        Map<String, Rule> rules = named(member, null);
        assertThat(rules.get("player_online").verdict()).isEqualTo(Verdict.PASSED);
        assertThat(rules.get("guild_data_loaded").verdict()).isEqualTo(Verdict.FAILED);
        assertThat(rules.values()).filteredOn(rule -> rule.verdict() == Verdict.FAILED).hasSize(1);
    }

    @Test
    void whatIsDecidedAtJoinIsUnknownForAnOfflinePlayer() throws Exception {
        Map<String, Rule> rules = named(member, null);

        assertThat(rules.get("player_online").verdict()).isEqualTo(Verdict.FAILED);
        assertThat(rules.get("guild_data_loaded").verdict()).isEqualTo(Verdict.UNKNOWN);
        assertThat(rules.get("recovery_not_paused").verdict()).isEqualTo(Verdict.UNKNOWN);
        assertThat(rules.get("in_a_guild").saw()).isEqualTo("miner");
    }

    @Test
    void anAssignmentAboveThePlayersLevelSaysHowMuchGuildXpIsMissing() throws Exception {
        running.join(member, "Sam");
        var guild = running.guilds().catalog().guild("miner").orElseThrow();
        TaskDefinition locked = guild.tasks().stream().filter(task -> task.minLevel() == 3).findFirst().orElseThrow();
        TaskDefinition open = guild.tasks().stream().filter(task -> task.minLevel() == 1).findFirst().orElseThrow();

        Rule refused = named(member, locked).get("assignment_open_at_level");
        assertThat(refused.verdict()).isEqualTo(Verdict.FAILED);
        assertThat(refused.saw()).isEqualTo("it opens at Guild Level III and the player has I");
        assertThat(refused.satisfiedBy())
                .isEqualTo("The player earns " + guild.levelThresholds().get(3) + " more Guild XP.");
        assertThat(named(member, open).get("assignment_open_at_level").verdict()).isEqualTo(Verdict.PASSED);
    }

    private List<Rule> rules() throws Exception {
        return List.copyOf(named(member, null).values());
    }

    private Rule rule(String name) throws Exception {
        return named(member, null).get(name);
    }

    private Map<String, Rule> named(UUID player, TaskDefinition wanted) throws Exception {
        PlayerStanding standing = running.standing(player);
        PlayerGuildState stored = running.repository().findPlayer(player);
        Map<String, Rule> named = new LinkedHashMap<>();
        AssignmentIssueRules.evaluate(new AssignmentIssueRules.Facts(
                standing,
                standing.loaded() ? standing.state() : stored,
                standing.loaded() ? standing.assignments() : running.repository().assignments(player),
                running.repository().reservingRecovery(player).orElse(null),
                running.guilds().catalog(),
                wanted,
                running.now())).forEach(rule -> named.put(rule.name(), rule));
        assertThat(named).hasSize(10);
        return named;
    }

    private void showSidebar(Player player) throws Exception {
        running.onServer(() -> {
            running.guilds().setTaskScoreboardPreference(player, true);
            return null;
        });
    }

    private List<Long> assignmentIds() {
        return running.repository().assignments(member).stream().map(ActiveAssignment::id).toList();
    }

    private void refreshSidebars() throws Exception {
        running.onServer(() -> {
            running.guilds().refreshTaskScoreboards();
            return null;
        });
    }

    /** Lets everything that was started reach storage and come back. */
    private void settle() throws Exception {
        running.storage().barrier().get(5, TimeUnit.SECONDS);
        running.onServer(() -> null);
    }

    private GuildService.TrustedResult<List<ActiveAssignment>> reroll(UUID player) throws Exception {
        CompletableFuture<GuildService.TrustedResult<List<ActiveAssignment>>> result = new CompletableFuture<>();
        running.onServer(() -> {
            running.guilds().trustedRerollAssignments(player, result::complete);
            return null;
        });
        return result.get(5, TimeUnit.SECONDS);
    }

    private void withoutGuild(String id) throws Exception {
        Map<String, GuildDefinition> left = new LinkedHashMap<>(running.guilds().catalog().guilds());
        left.remove(id);
        running.loadGuilds(left);
    }

    private <T> T field(String name, Class<T> type) throws ReflectiveOperationException {
        Field field = GuildService.class.getDeclaredField(name);
        field.setAccessible(true);
        return type.cast(field.get(running.guilds()));
    }
}
