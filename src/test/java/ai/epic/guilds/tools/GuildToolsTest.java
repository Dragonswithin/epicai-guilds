package ai.epic.guilds.tools;

import static ai.epic.guilds.tools.ToolAnswers.inner;
import static ai.epic.guilds.tools.ToolAnswers.rows;
import static ai.epic.guilds.tools.ToolAnswers.through;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import ai.epic.guilds.RecordedLog;
import ai.epic.guilds.domain.ActiveAssignment;
import ai.epic.guilds.domain.GuildDefinition;
import ai.epic.guilds.domain.ItemAmount;
import ai.epic.guilds.domain.TaskDefinition;
import ai.epic.guilds.service.GuildsCoreContract;
import ai.epic.guilds.service.LeaderStanding;
import ai.epic.guilds.service.RunningGuilds;
import java.io.File;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;

/**
 * Covers every question of {@link GuildTools} and its refusals on a {@link RunningGuilds}: the
 * shipped guilds, a real database and a real server thread. Where the plugin already tells a player
 * or an operator the same thing, the answer is compared with what it says. Core and the leaders'
 * bodies are stand-ins here; {@code CoreLeaderConductTest} and {@code LeaderStandingsTest} cover
 * them, and {@link GuildToolChangesTest} and {@link MemberToolChangesTest} the operations that change
 * something.
 */
@ResourceLock("bukkit-server-singleton")
class GuildToolsTest {
    @TempDir
    File folder;

    private final RecordedLog log = new RecordedLog();
    private GuildsCoreContract.Finding core = new GuildsCoreContract.Finding(null, "3.53", null);
    private RunningGuilds running;
    private ToolCatalog tools;

    @BeforeEach
    void start() throws Exception {
        running = RunningGuilds.open(folder);
        tools = catalog(new GuildToolLanes(running.scheduler(), running.storage()));
    }

    @AfterEach
    void stop() throws Exception {
        assertThat(running.trespasses()).as("live state is read on the server thread only").isEmpty();
        running.close();
    }

    @Test
    void offersFiveReadsWithReadAccessAndNamesTheCommandsThatChangeSomething() {
        Map<String, Object> described = through(tools.describe(ToolAccess.READ));

        assertThat(described.get("plugin")).isEqualTo("EpicAI-Guilds");
        assertThat(described.get("version")).isEqualTo("1.2.3");
        assertThat(rows(described, "operations")).extracting(row -> row.get("name"))
                .containsExactly("status", "guilds", "guild", "member", "explain_assignment");
        assertThat(rows(described, "operations")).extracting(row -> row.get("effect")).containsOnly("read");
        assertThat((String) described.get("accessNote")).contains("ai-tools.access: full");
        assertThat(rows(described, "commands")).extracting(row -> row.get("usage")).containsExactly(
                "/epicaiguilds reload",
                "/epicaiguilds leader spawn <guild>",
                "/epicaiguilds leader remove <id>",
                "/epicaiguilds shop clear",
                "/epicaiguilds progress set <player> <xp>",
                "/epicaiguilds progress add <player> <xp>",
                "/epicaiguilds progress reset <player>",
                "/epicaiguilds assignment reroll <player>",
                "/epicaiguilds assignment clear <player>",
                "/epicaiguilds import helguilds confirm");
    }

    @Test
    void statusCountsWhatIsThereAndNamesPausedPlayers() throws Exception {
        UUID member = running.member("Sam", "miner", 0);
        running.member("Away", "farmer", 0);
        running.leader("miner", LeaderStanding.Presence.PRESENT);
        running.leader("farmer", LeaderStanding.Presence.NOT_REGISTERED);
        running.mark(member, "paid_membership_operation", UUID.randomUUID().toString());
        running.join(member, "Sam");
        running.join(UUID.randomUUID(), "Stranger");

        Map<String, Object> status = ask("status");

        assertThat(status.get("version")).isEqualTo("1.2.3");
        assertThat(status.get("core")).isEqualTo(Map.of("foundApi", "3.53", "requiredApi", "3.25 or a later 3.x", "usable", true));
        assertThat(status.get("storage")).isEqualTo(Map.of("answers", true));
        assertThat(status.get("integrations")).isEqualTo(Map.of("BlueMap", "not installed"));
        assertThat(status.get("guilds")).isEqualTo(11L);
        assertThat(status.get("members")).isEqualTo(2L);
        assertThat(status.get("leaders")).isEqualTo(Map.of("present", 1L, "not registered", 1L, "none", 9L));
        assertThat(status.get("onlinePlayers")).isEqualTo(2L);
        assertThat(status.get("onlineMembers")).as("a paused player's data is not loaded").isEqualTo(0L);
        assertThat(rows(status, "pausedRecoveries")).containsExactly(Map.of("uuid", member.toString(), "name", "Sam",
                "reason", "Paid membership recovery requires operator review."));
        assertThat(status.get("assignmentsPerSet")).isEqualTo(4L);
        assertThat(status.get("assignmentSetHours")).isEqualTo(24L);
        assertThat(status.get("helGuildsImported")).isEqualTo(false);
    }

    @Test
    void statusSaysWhyCoreCannotBeUsed() throws Exception {
        core = new GuildsCoreContract.Finding(null, null, "EpicAI-Core did not register its EpicAiCoreApi service");

        Map<String, Object> found = inner(ask("status"), "core");

        assertThat(found.get("usable")).isEqualTo(false);
        assertThat(found.get("foundApi")).isNull();
        assertThat(found.get("problem")).isEqualTo("EpicAI-Core did not register its EpicAiCoreApi service");
    }

    @Test
    void statusStillAnswersWhenStorageFailsOrIsSlow() throws Exception {
        CountDownLatch release = running.holdStorage();
        tools = catalog(new GuildToolLanes(running.scheduler(), running.storage(), Duration.ofMillis(200)));
        Map<String, Object> slow = ask("status");
        release.countDown();
        assertThat(slow.get("storage")).isEqualTo(Map.of("answers", false, "problem",
                "Guild storage did not answer within 0.2 seconds. Other guild work may be waiting for the disk."));
        assertThat(slow.get("guilds")).isEqualTo(11L);
        assertThat(slow.get("members")).isNull();
        assertThat(log.entries()).isEmpty();

        running.repository().close();
        tools = catalog(new GuildToolLanes(running.scheduler(), running.storage()));
        Map<String, Object> broken = ask("status");
        assertThat(broken.get("storage")).isEqualTo(Map.of("answers", false,
                "problem", "Guild storage could not be read. The server log has the details."));
        assertThat(broken.get("leaders")).isNull();
        assertThat(log.messages(Level.WARNING)).containsExactly("The AI tool status could not read guild storage");
        assertThat(log.entries().getFirst().getThrown()).isNotNull();
    }

    @Test
    void guildsListsEveryGuildInPagesWithMembersAndLeader() throws Exception {
        UUID sam = running.member("Sam", "miner", 0);
        running.member("Away", "miner", 0);
        running.join(sam, "Sam");
        running.leader("miner", LeaderStanding.Presence.AWAY);
        running.leader("farmer", LeaderStanding.Presence.NEEDS_REVIEW);
        running.repository().addGuildStock("miner",
                List.of(new ItemAmount(Material.DIAMOND, 3), new ItemAmount(Material.COBBLESTONE, 64)), running.now());

        Map<String, Object> first = ask("guilds", "limit", 4L);
        assertThat(first.get("total")).isEqualTo(11L);
        assertThat(first.get("nextOffset")).isEqualTo(4L);
        assertThat(first.containsKey("undefinedGuilds")).isFalse();
        assertThat(rows(first, "guilds")).extracting(row -> row.get("id")).containsExactly("miner", "farmer", "angler", "builder");
        Map<String, Object> miner = rows(first, "guilds").getFirst();
        assertThat(miner.get("name")).isEqualTo("Mining Guild");
        assertThat(miner.get("memberTitle")).isEqualTo("Miner");
        assertThat(miner.get("members")).isEqualTo(2L);
        assertThat(miner.get("onlineMembers")).isEqualTo(1L);
        assertThat(rows(first, "guilds")).extracting(row -> row.get("shopListings")).containsExactly(2L, 0L, 0L, 0L);
        assertThat(miner.get("leader")).as("away is normal and needs no note").isEqualTo(Map.of("state", "away", "id", 1L));
        assertThat(rows(first, "guilds").get(1).get("leader")).isEqualTo(Map.of("state", "needs review", "id", 2L,
                "note", "EpicAI-Core holds this leader back until an operator reviews it."));
        assertThat(inner(rows(first, "guilds").get(2), "leader")).satisfies(none -> {
            assertThat(none.get("state")).isEqualTo("none");
            assertThat((String) none.get("note")).contains("/epicaiguilds leader spawn angler");
        });

        Map<String, Object> last = ask("guilds", "limit", 4L, "offset", 8L);
        assertThat(rows(last, "guilds")).extracting(row -> row.get("id")).containsExactly("librarian", "alchemist", "adventurer");
        assertThat(last.containsKey("nextOffset")).isFalse();
        assertThat(rows(ask("guilds", "offset", 50L), "guilds")).isEmpty();
    }

    @Test
    void guildsNamesGuildsThatAreNoLongerConfigured() throws Exception {
        running.repository().joinGuild(UUID.randomUUID(), "Old", "tailor", running.now());
        running.repository().addGuildStock("smith", List.of(new ItemAmount(Material.ANVIL, 1)), running.now());

        assertThat(ask("guilds").get("undefinedGuilds")).isEqualTo(Map.of(
                "tailor", Map.of("members", 1L, "shopListings", 0L), "smith", Map.of("members", 0L, "shopListings", 1L)));
    }

    @Test
    void guildShowsWhatTheProgressionScreenAndTheKitListShow() throws Exception {
        UUID sam = running.member("Sam", "miner", 0);
        Player player = running.join(sam, "Sam");
        GuildDefinition miner = running.guilds().catalog().guild("miner").orElseThrow();

        Map<String, Object> guild = ask("guild", "guild", "MINER");

        assertThat(guild.get("id")).isEqualTo("miner");
        assertThat(rows(guild, "levels")).extracting(row -> row.get("rank"))
                .containsExactly("Miner I", "Miner II", "Miner III", "Miner IV", "Miner V");
        assertThat(rows(guild, "levels")).extracting(row -> row.get("startsAtGuildXp"))
                .containsExactlyElementsOf(miner.levelThresholds().entrySet().stream()
                        .sorted(Map.Entry.comparingByKey()).map(entry -> (Object) (long) entry.getValue()).toList());
        List<Object> kits = rows(guild, "levels").stream().flatMap(level -> rows(level, "kits").stream())
                .map(kit -> (Object) kit.get("id")).toList();
        assertThat(kits).isEqualTo(running.onServer(() -> running.guilds().cachedKitIds(player)));
        Map<String, Object> second = rows(guild, "levels").get(1);
        assertThat(second.get("boosts")).isEqualTo(List.of("Haste Boost I - Duration: 3m, Daily Uses: 2"));
        assertThat(second.get("passivePerks")).isEqualTo(List.of("Mining Stamina - 15% mining exhaustion reduction"));
        long assignments = rows(guild, "levels").stream().mapToLong(level -> (Long) level.get("newAssignments")).sum();
        assertThat(assignments).isEqualTo(miner.tasks().size());
        assertThat(rows(guild, "joinCost")).hasSameSizeAs(miner.joinRequirements());
        assertThat(rows(guild, "joinCost").getFirst()).isEqualTo(Map.of(
                "amount", (long) miner.joinRequirements().getFirst().amount(),
                "of", miner.joinRequirements().getFirst().label()));
    }

    @Test
    void guildPagesItsMembersFromTheMostGuildXpDown() throws Exception {
        running.member("Beginner", "miner", 10);
        UUID best = running.member("Best", "miner", 5_000);
        running.member("alike", "miner", 10);
        running.member("Elsewhere", "farmer", 9_000);
        running.join(best, "Best");
        running.leader("miner", LeaderStanding.Presence.PRESENT);

        Map<String, Object> page = ask("guild", "guild", "miner", "limit", 2L);
        assertThat(page.get("total")).isEqualTo(3L);
        assertThat(page.get("nextOffset")).isEqualTo(2L);
        assertThat(rows(page, "members")).extracting(row -> row.get("name")).containsExactly("Best", "alike");
        assertThat(rows(page, "members")).extracting(row -> row.get("online")).containsExactly(true, false);
        assertThat(rows(page, "members").getFirst().get("guildXp")).isEqualTo(5_000L);
        assertThat(inner(page, "leader")).isEqualTo(Map.of("state", "present", "id", 1L, "world", "world",
                "x", 10L, "y", 64L, "z", -20L, "placedAt", "2026-07-13T19:00:00Z"));

        Map<String, Object> rest = ask("guild", "guild", "miner", "limit", 2L, "offset", 2L);
        assertThat(rows(rest, "members")).extracting(row -> row.get("name")).containsExactly("Beginner");
        assertThat(rest.containsKey("nextOffset")).isFalse();
    }

    @Test
    void memberAgreesWithWhatThePlayerIsTold() throws Exception {
        UUID sam = running.member("Sam", "miner", 300);
        running.repository().setTaskScoreboardPreference(sam, false, RunningGuilds.START);
        List<TaskDefinition> drawn = running.guilds().catalog().guild("miner").orElseThrow().tasks().subList(0, 4);
        List<ActiveAssignment> set = running.repository().replaceAssignments(
                sam, "miner", drawn, RunningGuilds.START, RunningGuilds.START.plus(Duration.ofHours(24)));
        running.repository().updateAssignmentProgress(set.get(0).id(), 1);
        running.repository().updateAssignmentProgress(set.get(1).id(), set.get(1).goal());
        running.repository().markAssignmentsTurnedIn(List.of(set.get(2).id()));
        running.repository().recordKitClaim(sam, "miner", "starter", RunningGuilds.START);
        Player player = running.join(sam, "Sam");
        running.setNow(RunningGuilds.START.plus(Duration.ofHours(1)));

        Map<String, Object> member = ask("member", "player", "sam");

        assertThat(member.get("uuid")).isEqualTo(sam.toString());
        assertThat(member.get("online")).isEqualTo(true);
        assertThat(member.get("source")).isEqualTo("live");
        Map<String, Object> assignments = inner(member, "assignmentSet");
        assertThat(rows(assignments, "assignments")).extracting(row -> row.get("state"))
                .containsExactly("in progress", "ready", "turned in", "in progress");
        assertThat(assignments.get("readyToTurnIn")).isEqualTo(1L);
        assertThat(assignments.get("secondsLeft")).isEqualTo(23L * 3_600);
        assertThat(member.get("streak")).isEqualTo(mapWithNull(Map.of("days", 0L, "maxDays", 5L), "lastCompletedOn"));
        assertThat(member.get("kitsClaimedAt")).isEqualTo(Map.of("starter", "2026-07-14T19:00:00Z"));

        running.onServer(() -> {
            running.guilds().showStatus(player);
            running.guilds().showTasks(player);
            return null;
        });
        Map<String, Object> progress = inner(member, "progress");
        assertThat(running.told(sam)).startsWith(
                "Guild: Mining Guild",
                "Rank: " + member.get("rank") + " (" + member.get("guildXp") + " Guild XP)",
                "Progress: " + progress.get("guildXpIntoLevel") + "/" + progress.get("guildXpInLevel") + " Guild XP in "
                        + member.get("rank"),
                "Next Rank: " + progress.get("guildXpToNextLevel") + " Guild XP needed",
                "Guild assignments:");
        List<String> told = running.told(sam).subList(5, 9);
        for (int index = 0; index < told.size(); index++) {
            Map<String, Object> assignment = rows(assignments, "assignments").get(index);
            String state = assignment.get("state").equals("turned in") ? "turned in"
                    : assignment.get("progress") + "/" + assignment.get("goal");
            assertThat(told.get(index)).isEqualTo("- " + assignment.get("description") + " [" + state + "] 23h 0m");
        }
    }

    @Test
    void memberReadsAnOfflinePlayerFromStorage() throws Exception {
        int last = running.guilds().catalog().guild("miner").orElseThrow().levelThresholds().get(5);
        UUID away = running.member("Away", "miner", last);
        running.repository().replaceAssignments(away, "miner",
                running.guilds().catalog().guild("miner").orElseThrow().tasks().subList(0, 1),
                RunningGuilds.START.minus(Duration.ofHours(30)), RunningGuilds.START.minus(Duration.ofHours(6)));
        running.repository().recordKitClaim(away, "miner", "starter", RunningGuilds.START.minus(Duration.ofHours(30)));

        Map<String, Object> member = ask("member", "player", "AWAY");

        assertThat(member).isEqualTo(ask("member", "player", away.toString()));
        assertThat(member.get("online")).isEqualTo(false);
        assertThat(member.get("source")).isEqualTo("stored");
        assertThat(member.get("rank")).isEqualTo("Miner V");
        assertThat(member.get("progress")).isEqualTo(Map.of("maxGuildLevelReached", true, "guildXpIntoLevel", 0L,
                "guildXpInLevel", 0L, "guildXpToNextLevel", 0L));
        Map<String, Object> assignments = inner(member, "assignmentSet");
        assertThat(assignments.get("secondsLeft")).isEqualTo(0L);
        assertThat(rows(assignments, "assignments")).extracting(row -> row.get("state")).containsExactly("expired");
        assertThat(member.get("kitsClaimedAt")).isEqualTo(Map.of("starter", "2026-07-13T13:00:00Z"));
    }

    @Test
    void memberSaysWhatIsMissingWithoutAGuildOrItsConfiguration() throws Exception {
        UUID stranger = UUID.randomUUID();
        running.join(stranger, "Stranger");
        Map<String, Object> without = ask("member", "player", "Stranger");
        assertThat(without.get("guild")).isNull();
        assertThat(without.containsKey("rank")).isFalse();

        running.repository().joinGuild(UUID.randomUUID(), "Old", "tailor", running.now());
        Map<String, Object> undefined = ask("member", "player", "Old");
        assertThat(undefined.get("guild")).isEqualTo("tailor");
        assertThat(undefined.get("guildLevel")).isEqualTo(1L);
        assertThat(undefined.get("rank")).isNull();
        assertThat(undefined.get("problem")).isEqualTo("config.yml defines no guild tailor, so rank and progress are not known");
    }

    @Test
    void aConnectedPlayerGoesBeforeAStoredOneOfTheSameName() throws Exception {
        UUID renamed = running.member("Sam", "miner", 0);
        UUID now = running.member("Samuel", "farmer", 0);
        running.join(now, "Sam");

        assertThat(ask("member", "player", "Sam").get("uuid")).isEqualTo(now.toString());
        assertThat(ask("member", "player", renamed.toString()).get("guild")).isEqualTo("miner");
    }

    @Test
    void anUnknownOrAmbiguousPlayerIsRefusedWithoutAskingAnyoneElse() throws Exception {
        UUID first = running.member("Sam", "miner", 0);
        UUID second = running.member("sam", "farmer", 0);
        for (String operation : List.of("member", "explain_assignment")) {
            ToolFailure several = refused(operation, "player", "Sam");
            assertThat(several.code()).isEqualTo(ToolFailure.Code.INVALID_INPUT);
            assertThat(several.getMessage()).contains(first.toString(), second.toString());
            ToolFailure nobody = refused(operation, "player", "Nobody");
            assertThat(nobody.code()).isEqualTo(ToolFailure.Code.NOT_FOUND);
            assertThat(nobody.getMessage()).startsWith("Guilds knows no player Nobody.");
            assertThat(refused(operation, "player", UUID.randomUUID().toString()).code()).isEqualTo(ToolFailure.Code.NOT_FOUND);
        }
    }

    @Test
    void aConnectedPlayerWhoIsNotSavedYetIsNotCalledUnknown() throws Exception {
        UUID arriving = UUID.randomUUID();
        running.connect(arriving, "Arriving");

        for (String player : List.of("Arriving", arriving.toString())) {
            assertThat(refused("member", "player", player).code()).isEqualTo(ToolFailure.Code.NOT_READY);
        }
    }

    @Test
    void wrongInputIsRefusedWithWhatIsValid() {
        assertThat(refused("guild").getMessage()).startsWith("guild is required");
        assertThat(refused("member").getMessage()).startsWith("player is required");
        assertThat(refused("explain_assignment").getMessage()).startsWith("player is required");
        assertThat(refused("guilds", "limit", 101L).getMessage()).isEqualTo("limit must be a whole number from 1 to 100");
        assertThat(refused("status", "verbose", true).code()).isEqualTo(ToolFailure.Code.INVALID_INPUT);
        ToolFailure unknown = refused("guild", "guild", "tailor");
        assertThat(unknown.code()).isEqualTo(ToolFailure.Code.NOT_FOUND);
        assertThat(unknown.getMessage()).isEqualTo("No guild has the ID tailor. Valid: miner, farmer, angler, builder, "
                + "forester, beastmaster, engineer, chef, librarian, alchemist, adventurer");
    }

    @Test
    void explainAssignmentSaysHowTheSetComesAndWhatHoldsItBack() throws Exception {
        UUID sam = running.member("Sam", "miner", 0);
        running.repository().setTaskScoreboardPreference(sam, false, RunningGuilds.START);
        Player player = running.join(sam, "Sam");

        Map<String, Object> due = ask("explain_assignment", "player", "Sam");
        assertThat(due.get("canTakeNow")).isEqualTo(true);
        assertThat(due.get("failedRules")).isEqualTo(List.of());
        assertThat(rows(due, "rules")).hasSize(10).allSatisfy(rule -> assertThat(rule.get("verdict")).isEqualTo("passed"));
        assertThat((String) due.get("howItIsGiven")).endsWith(
                "The player has the Assignment Sidebar off, so it comes when the player uses the leader of their guild.");

        running.onServer(() -> {
            running.guilds().setTaskScoreboardPreference(player, true);
            return null;
        });
        running.await(() -> running.standing(sam).assignments().size() == 4);

        Map<String, Object> held = ask("explain_assignment", "player", "Sam");
        assertThat(held.get("canTakeNow")).isEqualTo(false);
        assertThat(held.get("failedRules")).isEqualTo(List.of("current_set_ended"));
        assertThat((String) held.get("howItIsGiven")).endsWith("so it comes by itself within 5 seconds.");
        Map<String, Object> rule = rows(held, "rules").stream()
                .filter(row -> row.get("name").equals("current_set_ended")).findFirst().orElseThrow();
        assertThat((String) rule.get("satisfiedBy")).startsWith("The set runs out in 1d 0h.");
    }

    @Test
    void explainAssignmentPromisesNoSetWhenNoAssignmentIsOpenAtThePlayersLevel() throws Exception {
        UUID sam = running.member("Sam", "miner", 0);
        running.repository().setTaskScoreboardPreference(sam, false, RunningGuilds.START);
        running.join(sam, "Sam");
        running.member("Away", "miner", 0);
        running.removeAssignmentsOpenAt("miner", 1);

        for (String player : List.of("Sam", "Away")) {
            Map<String, Object> explained = ask("explain_assignment", "player", player);

            assertThat(explained.get("canTakeNow")).as(player).isEqualTo(false);
            assertThat((List<?>) explained.get("failedRules")).as(player).last().isEqualTo("assignment_open_at_level");
            assertThat((String) explained.get("howItIsGiven")).as(player).endsWith("for 24 hours. The Mining Guild has no "
                    + "Assignment that is open at Guild Level I, so none comes now. config.yml has to define one, or the player "
                    + "needs more Guild XP.");
        }
    }

    @Test
    void explainAssignmentJudgesOneAssignmentAndRefusesAnUnknownOne() throws Exception {
        UUID sam = running.member("Sam", "miner", 0);
        running.repository().setTaskScoreboardPreference(sam, false, RunningGuilds.START);
        running.join(sam, "Sam");
        List<TaskDefinition> tasks = running.guilds().catalog().guild("miner").orElseThrow().tasks();
        TaskDefinition locked = tasks.stream().filter(task -> task.minLevel() == 2).findFirst().orElseThrow();

        Map<String, Object> explained = ask("explain_assignment", "player", "Sam", "assignment", locked.id());
        assertThat(explained.get("assignment")).isEqualTo(Map.of("id", locked.id(), "description", locked.description(),
                "opensAtGuildLevel", 2L));
        assertThat(explained.get("canTakeNow")).isEqualTo(false);
        assertThat(explained.get("failedRules")).isEqualTo(List.of("assignment_open_at_level"));

        ToolFailure unknown = refused("explain_assignment", "player", "Sam", "assignment", "coal-please");
        assertThat(unknown.code()).isEqualTo(ToolFailure.Code.NOT_FOUND);
        assertThat(unknown.getMessage())
                .startsWith("The player's guild miner has no Assignment with the ID coal-please. The nearest of its 267: ")
                .contains("coal_run");
        assertThat(unknown.getMessage().split(", ")).hasSize(10);

        String foreign = running.guilds().catalog().guild("farmer").orElseThrow().tasks().stream().map(TaskDefinition::id)
                .filter(id -> tasks.stream().noneMatch(task -> task.id().equals(id))).findFirst().orElseThrow();
        assertThat(refused("explain_assignment", "player", "Sam", "assignment", foreign).getMessage())
                .contains("it belongs to ", "farmer");
    }

    @Test
    void explainAssignmentAnswersForAPlayerWithoutAGuild() throws Exception {
        running.join(UUID.randomUUID(), "Stranger");
        String anywhere = running.guilds().catalog().guild("chef").orElseThrow().tasks().getFirst().id();

        Map<String, Object> explained = ask("explain_assignment", "player", "Stranger", "assignment", anywhere);

        assertThat(explained.get("guild")).isNull();
        assertThat(explained.get("canTakeNow")).isEqualTo(false);
        assertThat(explained.get("failedRules")).isEqualTo(List.of("in_a_guild"));
        assertThat(refused("explain_assignment", "player", "Stranger", "assignment", "no_such").getMessage())
                .isEqualTo("No guild has an Assignment with the ID no_such");
    }

    @Test
    void askingLeavesNoTrace() throws Exception {
        UUID sam = running.member("Sam", "miner", 0);
        running.member("Away", "farmer", 50);
        running.repository().setTaskScoreboardPreference(sam, false, RunningGuilds.START);
        running.leader("miner", LeaderStanding.Presence.PRESENT);
        int bodyRequests = running.leaderBodyRequests();
        int events = running.events().size();
        running.join(sam, "Sam");
        running.mark(sam, "paid_membership_operation", UUID.randomUUID().toString());
        running.storage().barrier().get(5, TimeUnit.SECONDS);
        Map<String, List<String>> tables = running.tables();
        Map<?, ?> marks = Map.copyOf(running.marks(sam));
        Object standing = running.standing(sam);

        for (Object[] question : new Object[][] {{"status"}, {"guilds"}, {"guild", "guild", "miner"},
                {"member", "player", "Sam"}, {"member", "player", "Away"}, {"explain_assignment", "player", "Sam"},
                {"explain_assignment", "player", "Away"}}) {
            ask((String) question[0], java.util.Arrays.copyOfRange(question, 1, question.length));
        }

        running.storage().barrier().get(5, TimeUnit.SECONDS);
        assertThat(running.tables()).isEqualTo(tables);
        assertThat(running.marks(sam)).isEqualTo(marks);
        assertThat(running.standing(sam)).isEqualTo(standing);
        assertThat(running.told(sam)).isEmpty();
        assertThat(running.leaderBodyRequests()).isEqualTo(bodyRequests);
        assertThat(running.events()).hasSize(events);
        assertThat(log.entries()).isEmpty();
    }

    @Test
    void everyOperationSaysWhenThePluginIsShuttingDown() {
        running.disable();

        for (Object[] question : new Object[][] {{"status"}, {"guilds"}, {"guild", "guild", "miner"},
                {"member", "player", "Sam"}, {"explain_assignment", "player", "Sam"}}) {
            ToolFailure closing = refused((String) question[0], java.util.Arrays.copyOfRange(question, 1, question.length));
            assertThat(closing.code()).as((String) question[0]).isEqualTo(ToolFailure.Code.NOT_READY);
        }
    }

    private ToolCatalog catalog(GuildToolLanes lanes) {
        return GuildTools.catalog(new GuildToolSources("1.2.3", running.guilds(), running.leaders(), running.bukkit(),
                () -> core, () -> Map.of("BlueMap", "not installed"), () -> {
                    throw new AssertionError("no question reads the settings files");
                }, () -> {
                    throw new AssertionError("no question reloads anything");
                }, lanes, running.clock(), log.logger()));
    }

    /** Asks as {@link ToolSocket} does for a caller, and reads the answer as the caller does. */
    private Map<String, Object> ask(String operation, Object... input) throws Exception {
        ToolCatalog.Call call = tools.prepare(operation, ToolJson.object(input), ToolAccess.READ);
        assertThat(call.lane()).isEqualTo(ToolCatalog.Lane.WORKER);
        return through(call.read());
    }

    private ToolFailure refused(String operation, Object... input) {
        return catchThrowableOfType(ToolFailure.class, () -> ask(operation, input));
    }

    private static Map<String, Object> mapWithNull(Map<String, Object> values, String absent) {
        Map<String, Object> map = new LinkedHashMap<>(values);
        map.put(absent, null);
        return map;
    }
}
