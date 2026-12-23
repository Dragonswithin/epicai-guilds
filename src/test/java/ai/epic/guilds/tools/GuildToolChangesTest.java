package ai.epic.guilds.tools;

import static ai.epic.guilds.tools.ToolAnswers.inner;
import static ai.epic.guilds.tools.ToolAnswers.rows;
import static ai.epic.guilds.tools.ToolAnswers.through;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import ai.epic.guilds.EpicAiGuildsConfiguration;
import ai.epic.guilds.api.event.GuildLeaderChangeEvent;
import ai.epic.guilds.command.AdminLeaderCommandHandler;
import ai.epic.guilds.command.AdminShopCommandHandler;
import ai.epic.guilds.domain.ItemAmount;
import ai.epic.guilds.domain.LeaderRecord;
import ai.epic.guilds.domain.PotionStockEntry;
import ai.epic.guilds.economy.TestEconomy;
import ai.epic.guilds.service.LeaderStanding;
import ai.epic.guilds.service.RunningGuilds;
import ai.epic.guilds.storage.StorageException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.logging.Level;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.potion.PotionType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;

/**
 * Covers every operation of {@link GuildToolChanges} on a {@link RunningGuilds}, planned and applied
 * through {@link ToolPlans} as {@link ToolSocket} does it: what the plan shows while nothing has
 * changed yet, the state afterwards, each refusal, a state that moved in between, a failure that comes
 * after the answer, and that the administrator's command does the same.
 * {@link MemberToolChangesTest} covers the changes to one player.
 */
@ResourceLock("bukkit-server-singleton")
class GuildToolChangesTest extends ToolChangeFixture {
    @Test
    void offersTheChangesOnlyWithFullAccess() {
        List<Map<String, Object>> changes = rows(through(tools.describe(ToolAccess.FULL)), "operations").stream()
                .filter(operation -> operation.get("effect").equals("change")).toList();

        assertThat(changes).extracting(operation -> operation.get("name"))
                .containsExactly("reload_config", "clear_shops", "place_leader", "remove_leader",
                        "set_guild_xp", "reset_progress", "reroll_assignment", "clear_assignment");
        assertThat(changes).allSatisfy(operation -> assertThat(inner(operation, "input").get("required"))
                .as("a call names all it sets").isEqualTo(List.copyOf(inner(inner(operation, "input"), "properties").keySet())));
        for (Map<String, Object> change : changes) {
            assertThat(catchThrowableOfType(ToolFailure.class,
                    () -> tools.prepare((String) change.get("name"), Map.of(), ToolAccess.READ)).code())
                    .isEqualTo(ToolFailure.Code.FORBIDDEN);
        }
    }

    @Test
    void aReloadNamesEachValueAndLoadsItOnlyWhenApplied() throws Exception {
        edit("config.yml", "  assignment-count: 4\n", "  assignment-count: 3\n");
        edit("config.yml", "assignment-completion-bonus-xp: [2, 3, 5, 8]", "assignment-completion-bonus-xp: [2, 3, 5, 9]");
        String told = configuration.loaded().messages().getString("player-only");
        edit("messages.yml", "player-only: \"" + told + "\"", "player-only: \"In the game only.\"");

        Map<String, Object> plan = plan("reload_config");

        assertThat(plan.get("effect")).isEqualTo("The plugin loads 3 changed settings: "
                + "config.yml settings.assignment-completion-bonus-xp without 8 and with 9; "
                + "config.yml settings.assignment-count from 4 to 3; "
                + "messages.yml player-only from \"" + told + "\" to \"In the game only.\". It applies to everyone at once. "
                + "As at every start, the leaders are restored, and join costs and delivery Assignments take EpicAI-Core's "
                + "present item values.");
        assertThat(plan.get("before")).isEqualTo(Map.of(
                "config.yml", Map.of("settings.assignment-completion-bonus-xp", List.of(2L, 3L, 5L, 8L),
                        "settings.assignment-count", 4L),
                "messages.yml", Map.of("player-only", told)));
        assertThat((String) plan.get("undo")).startsWith("Put the old values back into the files");
        assertThat(plan.get("permanent")).isEqualTo(false);
        assertThat(running.guilds().catalog().assignmentCount()).as("only planned").isEqualTo(4);
        assertThat(configuration.loaded().messages().getString("player-only")).isEqualTo(told);

        assertThat(apply(plan).get("after")).isEqualTo(Map.of(
                "config.yml", Map.of("settings.assignment-completion-bonus-xp", List.of(2L, 3L, 5L, 9L),
                        "settings.assignment-count", 3L),
                "messages.yml", Map.of("player-only", "In the game only.")));
        assertThat(running.guilds().catalog().assignmentCount()).isEqualTo(3);
        assertThat(refused("reload_config").getMessage()).startsWith("config.yml and messages.yml hold the values that are "
                + "loaded already.");

        EpicAiGuildsConfiguration started = new EpicAiGuildsConfiguration(folder.toPath(),
                name -> getClass().getResourceAsStream("/" + name), log.logger(), running.clock());
        assertThat(running.guilds().catalog()).as("a server start with these files gives the same guilds")
                .isEqualTo(started.load(TestEconomy.seedEconomy()));
    }

    @Test
    void aReloadSaysWhenGuildLevelsMoveAndWhenAListOnlyChangesItsOrder() throws Exception {
        edit("config.yml", "\n  2: 1100\n", "\n  2: 900\n");
        edit("config.yml", "assignment-completion-bonus-xp: [2, 3, 5, 8]", "assignment-completion-bonus-xp: [8, 5, 3, 2]");

        assertThat((String) plan("reload_config").get("effect"))
                .contains("config.yml level-thresholds.2 from 1100 to 900",
                        "config.yml settings.assignment-completion-bonus-xp in another order",
                        "Every member's Guild Level is worked out again from their Guild XP.");
    }

    @Test
    void aReloadRefusesFilesThatThePluginCannotUseAndKeepsWhatItHas() throws Exception {
        for (String[] broken : new String[][] {
                {"config.yml", "  assignment-count: 4\n", "  assignment-count: [\n", "config.yml is not valid YAML"},
                {"config.yml", "\n  1: 0\n", "\n  1: 5\n", "level-thresholds must contain level 1 with 0 XP"},
                {"messages.yml", "\nprefix: \"", "\nprefix: \"\u00a7c", "messages.yml has a prefix"}}) {
            String sound = Files.readString(folder.toPath().resolve(broken[0]));
            edit(broken[0], broken[1], broken[2]);

            ToolFailure refusal = refused("reload_config");

            assertThat(refusal).as(broken[3]).isNotNull();
            assertThat(refusal.code()).isEqualTo(ToolFailure.Code.REFUSED);
            assertThat(refusal.getMessage()).startsWith("Nothing was loaded, and the plugin runs on with the settings it has. ")
                    .contains(broken[3]);
            Files.writeString(folder.toPath().resolve(broken[0]), sound);
        }
        assertThat(running.guilds().catalog().assignmentCount()).isEqualTo(4);
        assertThat(refused("reload_config").getMessage()).startsWith("config.yml and messages.yml hold the values");
    }

    @Test
    void aReloadNeverChangesWhatAnAssistantMayDo() throws Exception {
        edit("config.yml", "  access: \"off\"", "  access: \"full\"");

        assertThat(refused("reload_config").getMessage()).contains("ai-tools.access count only when the server starts");
        assertThat(configuration.aiToolsAccess()).isEqualTo(ToolAccess.OFF);
    }

    @Test
    void aReloadRefusesAPlanWhenAFileMovedEvenInAValueThatThePlanOnlyCounts() throws Exception {
        String many = IntStream.range(100, 250).mapToObj(number -> "extra-" + number + ": here\n").collect(Collectors.joining());
        Path messages = folder.toPath().resolve("messages.yml");
        Files.writeString(messages, Files.readString(messages) + "\n" + many);

        Map<String, Object> plan = plan("reload_config");
        assertThat((String) plan.get("effect")).startsWith("The plugin loads 150 changed settings: ")
                .contains("messages.yml extra-199 from (not set) to \"here\"; and 50 more, whose old values are lost unless")
                .doesNotContain("extra-200");
        assertThat(plan.get("permanent")).as("no plan names all the old values").isEqualTo(true);
        assertThat(inner(inner(plan, "before"), "messages.yml")).hasSize(100).containsEntry("extra-100", null);

        edit("messages.yml", "extra-240: here", "extra-240: elsewhere");
        assertThat(refusedToApply(plan).code()).isEqualTo(ToolFailure.Code.CHANGED);
        assertThat(refusedToApply(plan("reload_config")).getMessage()).startsWith("Nothing can undo this change");
        assertThat(configuration.loaded().messages().getString("extra-100")).isNull();

        assertThat(inner(inner(applyForGood(plan("reload_config")), "after"), "messages.yml")).containsEntry("extra-100", "here");
        assertThat(configuration.loaded().messages().getString("extra-240")).isEqualTo("elsewhere");
    }

    @Test
    void clearingTheShopsCountsTheirListingsAndDoesWhatTheCommandDoes() throws Exception {
        stockTheShops();
        Map<String, List<String>> tables = running.tables();

        Map<String, Object> plan = plan("clear_shops");

        assertThat(plan.get("effect")).isEqualTo("Every Guild Shop is empty until join costs and delivered Assignment items stock it "
                + "again, and nobody is told. Deleted for good, with all that is in stock of each: 3 listings of the Mining Guild, "
                + "1 listing of the guild tailor, which config.yml does not define.");
        assertThat(plan.get("before")).isEqualTo(Map.of("miner", Map.of("listings", 3L), "tailor", Map.of("listings", 1L)));
        assertThat(plan.get("undo")).isEqualTo("Nothing can undo this.");
        assertThat(plan.get("permanent")).isEqualTo(true);
        ToolFailure withoutAgreement = refusedToApply(plan);
        assertThat(withoutAgreement.code()).isEqualTo(ToolFailure.Code.INVALID_INPUT);
        assertThat(withoutAgreement.getMessage()).startsWith("Nothing can undo this change, so nothing was done.");
        assertThat(running.tables()).as("neither the plan nor applying it without agreement did anything").isEqualTo(tables);

        assertThat(applyWhileStorageIsBusy(plan("clear_shops")).get("after")).isEqualTo(Map.of(
                "miner", Map.of("listings", 3L, "underWay", "being cleared"),
                "tailor", Map.of("listings", 1L, "underWay", "being cleared")));
        running.await(() -> log.messages(Level.INFO).contains(
                "Clearing the Guild Shops for an AI assistant is done. 4 listings were deleted."));
        Map<String, Object> guilds = read("guilds");
        assertThat(rows(guilds, "guilds")).extracting(guild -> guild.get("shopListings")).containsOnly(0L);
        assertThat(guilds).doesNotContainKey("undefinedGuilds");

        stockTheShops();
        assertThat(shopClear()).contains("Cleared all guild shop stock.");
        assertThat(running.tables()).extracting("guild_stock", "guild_potion_stock").containsOnly(List.of());
        ToolFailure nothing = refused("clear_shops");
        assertThat(nothing.code()).isEqualTo(ToolFailure.Code.REFUSED);
        assertThat(nothing.getMessage()).isEqualTo("No Guild Shop has anything in stock, so there is nothing to clear.");
        assertThat(log.messages(Level.WARNING)).isEmpty();
    }

    @Test
    void theShopsAreNotClearedWhileAPurchaseHasStockReserved() throws Exception {
        stockTheShops();
        UUID purchase = UUID.randomUUID();
        running.repository().prepareShopMaterialPurchaseReceipt(purchase, running.member("Buyer", "miner", 0), "miner",
                Material.COBBLESTONE, 64, 1, Material.EMERALD, 1, new byte[] {1}, running.now());

        ToolFailure refusal = refused("clear_shops");

        assertThat(refusal.code()).isEqualTo(ToolFailure.Code.REFUSED);
        assertThat(refusal.getMessage()).isEqualTo("A Guild Shop purchase of Buyer is not settled and has stock reserved. Guilds "
                + "settles it when the purchase finishes, or when the player joins again.");
        assertThat(shopClear()).isEqualTo("Guild Shop clear failed: " + refusal.getMessage());
        assertThat(running.repository().shopListings().total()).isEqualTo(4);

        running.repository().cancelAtomicBenefitReceipt(purchase, running.now());
        assertThat(plan("clear_shops").get("permanent")).isEqualTo(true);
    }

    @Test
    void nothingIsDeletedWhenAShopHasMoreListingsThanThePlanShows() throws Exception {
        running.repository().addGuildStock("miner", List.of(new ItemAmount(Material.COBBLESTONE, 64)), running.now());
        Map<String, Object> plan = plan("clear_shops");
        running.repository().addGuildStock("miner", List.of(new ItemAmount(Material.DIAMOND, 1)), running.now());
        assertThat(refusedToApply(plan).code()).isEqualTo(ToolFailure.Code.CHANGED);

        applyWhileStorageDoes(repository ->
                repository.addGuildStock("farmer", List.of(new ItemAmount(Material.WHEAT, 8)), running.now()), plan("clear_shops"));

        running.await(() -> !log.messages(Level.WARNING).isEmpty());
        assertThat(log.messages(Level.WARNING)).as("it came between the count and the deletion").containsExactly("Clearing the Guild "
                + "Shops for an AI assistant failed. A Guild Shop has more or fewer listings by now, so nothing was deleted.");
        assertThat(running.repository().shopListings().byGuild()).isEqualTo(Map.of("miner", 2, "farmer", 1));
    }

    @Test
    void theShopsThatAreClearedWithinTheTickAreAnsweredAsEmpty() throws Exception {
        stockTheShops();
        tools = catalog(running.guildsWithInstantStorage(), running.leaders());

        assertThat(applyForGood(plan("clear_shops")).get("after")).isEqualTo(Map.of(
                "miner", Map.of("listings", 0L), "tailor", Map.of("listings", 0L)));
        assertThat(running.repository().shopListings().total()).isZero();
        assertThat(log.messages(Level.WARNING)).isEmpty();
    }

    @Test
    void storageThatCannotCountTheShopsStopsOnlyTheirPlan() throws Exception {
        joinMember("Sam", 100);
        running.repository().close();

        assertThat(catchThrowable(() -> plan("clear_shops"))).isInstanceOf(StorageException.class)
                .hasMessage("Could not count the Guild Shops' listings");
        assertThat(plan("set_guild_xp", "player", "Sam", "xp", 300L).get("effect")).asString().startsWith("Sam has 300 Guild XP");
    }

    @Test
    void placingALeaderPutsItWhereThePlayerStandsAsTheCommandDoes() throws Exception {
        running.restoreLeaders();
        Player sam = running.join(UUID.randomUUID(), "Sam");
        running.stand(sam, 100.25, 70, -8.75, 45, 10);
        Map<String, List<String>> tables = running.tables();

        Map<String, Object> plan = plan("place_leader", "guild", "MINER", "player", "Sam");

        assertThat(plan.get("effect")).isEqualTo("The leader of the Mining Guild stands where Sam stands now, on the block "
                + "100, 70, -9 in world, or on the nearest safe one. The guild has no leader yet.");
        assertThat(inner(inner(plan, "before"), "miner")).containsOnlyKeys("id").containsEntry("id", null);
        assertThat(plan.get("undo")).isEqualTo("Remove the new leader: guild shows its ID.");
        assertThat(plan.get("permanent")).isEqualTo(false);
        assertThat(running.tables()).as("only planned").isEqualTo(tables);
        assertThat(running.leaderBodyRequests()).isZero();

        running.stand(sam, 100.75, 70, -8.25, 90, 0);
        assertThat(inner(inner(applyWhileStorageIsBusy(plan), "after"), "miner")).as("a step on the same block is no other place")
                .containsEntry("id", null).containsEntry("underWay", "a new leader is being placed");
        LeaderRecord placed = settled("miner");
        assertThat(List.of(placed.x(), placed.y(), placed.z(), placed.yaw(), placed.pitch()))
                .isEqualTo(List.of(100.75, 70D, -8.25, 90F, 0F));
        assertThat(inner(read("guild", "guild", "miner"), "leader")).containsEntry("state", "present")
                .containsEntry("id", placed.id());

        command(sam, "leader", "spawn", "farmer");
        LeaderRecord byCommand = settled("farmer");
        assertThat(placed).usingRecursiveComparison().ignoringFields("id", "guildId", "epicAiAgentId").isEqualTo(byCommand);
        assertThat(running.events()).filteredOn(GuildLeaderChangeEvent.class::isInstance)
                .extracting(event -> ((GuildLeaderChangeEvent) event).source()).containsExactly("ai-tools", "internal");
        assertThat(log.messages(Level.WARNING)).isEmpty();
        assertThat(log.messages(Level.INFO)).as("the server log ends with what became of it").endsWith(
                "Placing the leader of the guild miner for an AI assistant is done. It is leader #" + placed.id() + ".");
    }

    @Test
    void replacingALeaderSaysHowToGetTheOldOneBack() throws Exception {
        LeaderRecord old = running.leader("miner", LeaderStanding.Presence.PRESENT);
        Player sam = running.join(UUID.randomUUID(), "Sam");
        running.stand(sam, 0.5, 64, 0.5, 0, 0);

        Map<String, Object> plan = plan("place_leader", "guild", "miner", "player", "Sam");

        assertThat((String) plan.get("effect")).endsWith("Leader #" + old.id() + " at 10.4, 64.0, -20.2 in world goes away, and "
                + "with it whatever an operator set on it in EpicAI-Core, such as that nobody can possess it. A player who "
                + "possesses it is let go.");
        assertThat(inner(plan, "before").get("miner")).isEqualTo(Map.of("id", old.id(), "world", "world",
                "x", 10.4, "y", 64.0, "z", -20.2, "yaw", 90.0, "pitch", 5.0, "placedAt", "2026-07-13T19:00:00Z"));
        assertThat(plan.get("undo")).isEqualTo("Place the leader again with a player who stands where the old one was. That is "
                + "10.4, 64.0, -20.2 in world, looking to yaw 90.0 and pitch 5.0. A leader placed again has a new ID, and the "
                + "name, look and equipment that config.yml gives it. What an operator set on the old one in EpicAI-Core has to "
                + "be set again.");

        assertThat(inner(inner(applyWhileStorageIsBusy(plan), "after"), "miner")).as("the old one stays until the new one is there")
                .containsEntry("id", old.id()).containsEntry("underWay", "a new leader is being placed");
        LeaderRecord placed = settled("miner");
        assertThat(placed.id()).isNotEqualTo(old.id());
        assertThat(running.repository().leaders()).containsExactly(placed);

        running.stand(sam, old.x(), old.y(), old.z(), old.yaw(), old.pitch());
        apply(plan("place_leader", "guild", "miner", "player", "Sam"));
        assertThat(settled("miner")).usingRecursiveComparison().ignoringFields("id", "epicAiAgentId", "createdAt")
                .as("the undo, followed").isEqualTo(old);
    }

    @Test
    void placingALeaderIsRefusedWithoutAPlayerAGuildOrAFreeLeader() throws Exception {
        Player sam = running.join(UUID.randomUUID(), "Sam");
        ToolFailure early = refused("place_leader", "guild", "miner", "player", "Sam");
        assertThat(early.code()).as("the leaders are not read yet").isEqualTo(ToolFailure.Code.NOT_READY);
        running.restoreLeaders();

        assertThat(refused("place_leader", "guild", "tailor", "player", "Sam").getMessage())
                .startsWith("No guild has the ID tailor. Valid: miner, ");
        assertThat(refused("place_leader", "guild", "miner", "player", "Away").getMessage())
                .isEqualTo("No connected player is Away. " + NOT_CONNECTED);

        CountDownLatch release = holdStorage();
        command(sam, "leader", "spawn", "miner");
        ToolFailure busy = refused("place_leader", "guild", "miner", "player", "Sam");
        assertThat(busy.code()).isEqualTo(ToolFailure.Code.REFUSED);
        assertThat(busy.getMessage()).isEqualTo(
                "A guild leader spawn is already in progress for miner. Try again in a moment.");
        command(sam, "leader", "spawn", "miner");
        assertThat(busy.getMessage()).startsWith(running.told(sam.getUniqueId()).getLast());
        release.countDown();
        settled("miner");
    }

    @Test
    void aPlanToPlaceALeaderEndsWhenThePlayerWalksOffOrTheLeaderIsAnother() throws Exception {
        running.leader("miner", LeaderStanding.Presence.PRESENT);
        Player sam = running.join(UUID.randomUUID(), "Sam");
        Map<String, Object> plan = plan("place_leader", "guild", "miner", "player", "Sam");
        running.stand(sam, 1.5, 64, 0.5, 0, 0);
        assertThat(refusedToApply(plan).code()).isEqualTo(ToolFailure.Code.CHANGED);

        Map<String, Object> second = plan("place_leader", "guild", "miner", "player", "Sam");
        command(sam, "leader", "spawn", "miner");
        LeaderRecord placed = settled("miner");
        assertThat(refusedToApply(second).code()).isEqualTo(ToolFailure.Code.CHANGED);
        assertThat(running.repository().leaders()).containsExactly(placed);
    }

    @Test
    void whenThereIsNoSafePlaceTheOldLeaderStaysAndTheServerLogSaysWhy() throws Exception {
        LeaderRecord old = running.leader("miner", LeaderStanding.Presence.PRESENT);
        running.join(UUID.randomUUID(), "Sam");
        running.refuseLeaderBodies("no safe place near the anchor");

        applyWhileStorageIsBusy(plan("place_leader", "guild", "miner", "player", "Sam"));

        assertThat(settled("miner")).isEqualTo(old);
        assertThat(running.repository().leaders()).containsExactly(old);
        assertThat(log.messages(Level.WARNING)).containsExactly("Placing the leader of the guild miner for an AI assistant "
                + "failed. EpicAI-Core could not create the guild leader: no safe place near the anchor");
    }

    @Test
    void removingALeaderSaysWhatStopsWithItAndDoesWhatTheCommandDoes() throws Exception {
        LeaderRecord miner = running.leader("miner", LeaderStanding.Presence.PRESENT);
        LeaderRecord farmer = running.leader("farmer", LeaderStanding.Presence.PRESENT);
        Player sam = running.join(UUID.randomUUID(), "Sam");
        int bodyRequests = running.leaderBodyRequests();

        Map<String, Object> plan = plan("remove_leader", "leader", miner.id());

        assertThat(plan.get("effect")).isEqualTo("Leader #" + miner.id() + " of the Mining Guild at 10.4, 64.0, -20.2 in world goes "
                + "away, and with it whatever an operator set on it in EpicAI-Core, such as that nobody can possess it. A player "
                + "who possesses it is let go. Until another one is placed, players cannot join or leave that guild, use its Guild "
                + "Shop or turn Assignments in.");
        assertThat(inner(inner(plan, "before"), "miner")).containsEntry("id", miner.id()).containsEntry("yaw", 90.0);
        assertThat((String) plan.get("undo")).startsWith("Place a leader for the guild again, with a player who stands where this "
                + "one was. That is 10.4, 64.0, -20.2 in world, looking to yaw 90.0 and pitch 5.0.")
                .endsWith("What an operator set on the old one in EpicAI-Core has to be set again.");
        assertThat(plan.get("permanent")).isEqualTo(false);
        assertThat(running.leaderBodyRequests()).as("only planned").isEqualTo(bodyRequests);
        assertThat(running.repository().leaders()).containsExactly(miner, farmer);

        assertThat(inner(inner(applyWhileStorageIsBusy(plan), "after"), "miner")).containsEntry("id", miner.id())
                .containsEntry("underWay", "being removed");
        settle("miner");
        assertThat(running.repository().leaders()).containsExactly(farmer);
        assertThat(inner(read("guild", "guild", "miner"), "leader")).containsEntry("state", "none");

        command(sam, "leader", "remove", String.valueOf(farmer.id()));
        settle("farmer");
        assertThat(running.repository().leaders()).isEmpty();
        assertThat(running.leaders().roster().leaders()).isEmpty();
        assertThat(running.events()).filteredOn(GuildLeaderChangeEvent.class::isInstance)
                .map(GuildLeaderChangeEvent.class::cast)
                .filteredOn(event -> event.action() == GuildLeaderChangeEvent.Action.REMOVE)
                .extracting(GuildLeaderChangeEvent::source).containsExactly("ai-tools", "internal");
        assertThat(refused("remove_leader", "leader", miner.id()).getMessage())
                .isEqualTo("No leader has the ID " + miner.id() + ". No guild has a leader.");
        assertThat(log.messages(Level.WARNING)).isEmpty();
    }

    @Test
    void removingALeaderIsRefusedForTheReasonsOfTheCommand() throws Exception {
        assertThat(refused("remove_leader", "leader", 1L).code()).isEqualTo(ToolFailure.Code.NOT_READY);
        LeaderRecord miner = running.leader("miner", LeaderStanding.Presence.PRESENT);
        Player sam = running.join(UUID.randomUUID(), "Sam");

        assertThat(refused("remove_leader").getMessage()).startsWith("leader is required");
        ToolFailure unknown = refused("remove_leader", "leader", 99L);
        assertThat(unknown.code()).isEqualTo(ToolFailure.Code.NOT_FOUND);
        assertThat(unknown.getMessage()).isEqualTo("No leader has the ID 99. There are #" + miner.id() + " miner.");

        CountDownLatch release = holdStorage();
        command(sam, "leader", "spawn", "miner");
        ToolFailure busy = refused("remove_leader", "leader", miner.id());
        command(sam, "leader", "remove", String.valueOf(miner.id()));
        assertThat(busy.getMessage()).startsWith(running.told(sam.getUniqueId()).getLast())
                .startsWith("A guild leader spawn is already in progress for miner.");
        release.countDown();
        LeaderRecord placed = settled("miner");

        Map<String, Object> plan = plan("remove_leader", "leader", placed.id());
        running.refuseToRemove(placed, "the leader's chunk is being saved");
        ToolFailure byCore = refusedToApply(plan);
        assertThat(byCore.code()).isEqualTo(ToolFailure.Code.REFUSED);
        assertThat(byCore.getMessage()).isEqualTo("the leader's chunk is being saved");
        command(sam, "leader", "remove", String.valueOf(placed.id()));
        assertThat(running.told(sam.getUniqueId()).getLast()).isEqualTo(byCore.getMessage());
        assertThat(running.repository().leaders()).containsExactly(placed);
        assertThat(running.leaders().roster().underWay("miner")).isEmpty();
    }

    @Test
    void aPlanToRemoveALeaderEndsWhenAnotherOneTookItsPlace() throws Exception {
        LeaderRecord miner = running.leader("miner", LeaderStanding.Presence.PRESENT);
        Player sam = running.join(UUID.randomUUID(), "Sam");
        Map<String, Object> plan = plan("remove_leader", "leader", miner.id());
        command(sam, "leader", "spawn", "miner");
        LeaderRecord placed = settled("miner");

        assertThat(refusedToApply(plan).code()).isEqualTo(ToolFailure.Code.NOT_FOUND);
        assertThat(running.repository().leaders()).containsExactly(placed);
    }

    @Test
    void aLeaderOfAGuildThatIsNoLongerConfiguredCanStillBeRemoved() throws Exception {
        LeaderRecord tailor = running.leader("tailor", LeaderStanding.Presence.AWAY);

        Map<String, Object> plan = plan("remove_leader", "leader", tailor.id());
        assertThat(plan.get("effect")).isEqualTo("Leader #" + tailor.id() + " of the guild tailor, which config.yml does not "
                + "define, at 10.4, 64.0, -20.2 in world goes away, and with it whatever an operator set on it in EpicAI-Core, such "
                + "as that nobody can possess it. A player who possesses it is let go.");
        assertThat((String) plan.get("undo")).startsWith("Define the guild in config.yml again and load the settings. Then place");

        apply(plan);
        settle("tailor");
        assertThat(running.repository().leaders()).isEmpty();
    }

    @Test
    void aLeaderThatIsDoneWithinTheTickIsAnsweredAsDone() throws Exception {
        tools = catalog(running.guilds(), running.leadersWithInstantStorage());
        joinMember("Sam", 0);

        Map<String, Object> placed = inner(inner(apply(plan("place_leader", "guild", "miner", "player", "Sam")), "after"), "miner");
        assertThat(placed).containsEntry("x", 0.5).doesNotContainKey("underWay");
        Map<String, Object> replaced = inner(inner(apply(plan("place_leader", "guild", "miner", "player", "Sam")), "after"), "miner");
        assertThat(replaced.get("id")).isNotEqualTo(placed.get("id"));
        assertThat(inner(apply(plan("remove_leader", "leader", replaced.get("id"))), "after").get("miner"))
                .isEqualTo(ToolJson.object("id", null));
        assertThat(log.messages(Level.WARNING)).isEmpty();
    }

    @Test
    void aLeaderThatFailsWithinTheTickIsARefusalOnlyWhenEverythingIsAsBefore() throws Exception {
        LeaderRecord miner = running.leader("miner", LeaderStanding.Presence.PRESENT);
        tools = catalog(running.guilds(), running.leadersWithInstantStorage());
        joinMember("Sam", 0);

        running.refuseLeaderBodies("no safe place near the anchor");
        ToolFailure noPlace = refusedToApply(plan("place_leader", "guild", "miner", "player", "Sam"));
        assertThat(noPlace.code()).isEqualTo(ToolFailure.Code.REFUSED);
        assertThat(noPlace.getMessage()).endsWith("no safe place near the anchor");
        assertThat(running.repository().leaders()).containsExactly(miner);
        assertThat(log.messages(Level.WARNING)).isEmpty();

        Map<String, Object> removal = plan("remove_leader", "leader", miner.id());
        running.repository().close();
        assertThat(refusedToApply(removal).code()).as("the body is gone and the record is not").isEqualTo(ToolFailure.Code.FAILED);
        assertThat(log.messages(Level.WARNING)).singleElement().asString().startsWith("A change by an AI assistant broke off");
    }

    private void edit(String file, String from, String to) throws Exception {
        Path path = folder.toPath().resolve(file);
        String text = Files.readString(path);
        assertThat(text).containsOnlyOnce(from);
        Files.writeString(path, text.replace(from, to));
    }

    /** Three listings of the Mining Guild and one of a guild that is not configured any more. */
    private void stockTheShops() {
        running.repository().addGuildStock("miner",
                List.of(new ItemAmount(Material.COBBLESTONE, 64), new ItemAmount(Material.DIAMOND, 1)), running.now());
        running.repository().addGuildPotionStock("miner",
                List.of(new PotionStockEntry(Material.POTION, PotionType.HEALING, 2)), running.now());
        running.repository().addGuildStock("tailor", List.of(new ItemAmount(Material.STRING, 8)), running.now());
    }

    /** What an operator is told in the end who clears the shops with the command. */
    private String shopClear() throws Exception {
        UUID uuid = UUID.randomUUID();
        Player operator = running.join(uuid, "Operator");
        running.onServer(() -> {
            AdminShopCommandHandler.handle(
                    running.guilds(), running.messages(), log.logger(), operator, new String[] {"shop", "clear"});
            return null;
        });
        running.await(() -> !running.told(uuid).isEmpty());
        running.leave(operator);
        return running.told(uuid).getFirst();
    }

    private void command(Player operator, String... arguments) throws Exception {
        running.onServer(() -> {
            AdminLeaderCommandHandler.handle(running.leaders(), running.messages(), running.guilds().catalog(), operator, arguments);
            return null;
        });
    }

    /** The guild's leader, once nothing is being done to it any more. */
    private LeaderRecord settled(String guildId) throws Exception {
        settle(guildId);
        return running.leaders().roster().ofGuild(guildId).orElseThrow();
    }

    /** Waits until nothing is being done to the guild's leader, and until that was logged and announced. */
    private void settle(String guildId) throws Exception {
        running.await(() -> running.leaders().roster().underWay(guildId).isEmpty());
        running.onServer(() -> null);
    }
}
