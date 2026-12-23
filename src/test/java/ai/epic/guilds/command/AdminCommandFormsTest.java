package ai.epic.guilds.command;

import static org.assertj.core.api.Assertions.assertThat;

import ai.epic.guilds.domain.ItemAmount;
import ai.epic.guilds.domain.LeaderRecord;
import ai.epic.guilds.service.LeaderStanding;
import ai.epic.guilds.service.RunningGuilds;
import java.io.File;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.bukkit.Material;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Covers that {@code /epicaiguilds} does no more than was typed: every form of the command refuses words
 * that it has no place for, shows itself and changes nothing, and does its work without them. The forms
 * are read from the help, so that a new one is covered as soon as it is listed. An operator types them on
 * a {@link RunningGuilds} where each has something to change. {@link AdminProgressCommandHandlerTest}
 * covers how {@code progress set} and {@code progress add} read the rest of the line as the amount.
 */
@ResourceLock("bukkit-server-singleton")
class AdminCommandFormsTest {
    /**
     * What leaves the database as it is: the reports, the reload, and the import, which is refused while
     * players are connected.
     */
    private static final List<String> CHANGE_NOTHING_HERE = List.of("/epicaiguilds reload", "/epicaiguilds leader list",
            "/epicaiguilds shop offers <guild>", "/epicaiguilds shop work <guild>",
            "/epicaiguilds import helguilds [confirm]");

    @TempDir
    File folder;

    private final UUID operator = UUID.randomUUID();
    private RunningGuilds running;
    private AdminCommand command;
    private Player sender;
    private UUID sam;
    private LeaderRecord miner;

    @BeforeEach
    void start() throws Exception {
        running = RunningGuilds.open(folder);
        sam = running.member("Sam", "miner", 1500);
        running.repository().setTaskScoreboardPreference(sam, false, RunningGuilds.START);
        for (String guild : List.of("miner", "farmer")) {
            running.repository().addGuildStock(guild, List.of(new ItemAmount(Material.DIAMOND, 3)), running.now());
        }
        miner = running.leader("miner", LeaderStanding.Presence.PRESENT);
        command = running.adminCommand();
        sender = running.connect(operator, "Operator");
        running.op(operator);
        running.join(sam, "Sam");
        assertThat(answerTo("assignment", "reroll", "Sam")).containsExactly("Rerolled assignments for Sam.");
    }

    @AfterEach
    void stop() throws Exception {
        assertThat(running.trespasses()).isEmpty();
        running.close();
    }

    @Test
    void theHelpListsOneFormOnEachLineAndOffersNoGuildForClearingShops() throws Exception {
        assertThat(answerTo()).isEqualTo(forms()).containsExactly(
                "/epicaiguilds reload",
                "/epicaiguilds leader spawn <guild>",
                "/epicaiguilds leader remove <id>",
                "/epicaiguilds leader list",
                "/epicaiguilds shop clear - empties the Guild Shop of every guild",
                "/epicaiguilds shop offers <guild>",
                "/epicaiguilds shop work <guild>",
                "/epicaiguilds progress set <player> <xp>",
                "/epicaiguilds progress add <player> <xp> - a negative amount takes Guild XP away",
                "/epicaiguilds progress reset <player> - clears Guild XP, Assignments, streak and Kit cooldowns",
                "/epicaiguilds assignment reroll <player> - replaces the whole Assignment set",
                "/epicaiguilds assignment clear <player> - deletes the whole Assignment set",
                "/epicaiguilds import helguilds [confirm]");
        assertThat(answerTo("shop")).isEqualTo(AdminShopCommandHandler.FORMS);
        assertThat(answerTo("shop", "empty")).isEqualTo(AdminShopCommandHandler.FORMS);
        assertThat(answerTo("shop", "offers")).containsExactly("/epicaiguilds shop offers <guild>");
    }

    @ParameterizedTest
    @MethodSource("forms")
    void wordsThatAFormHasNoPlaceForChangeNothingAndTheFormIsShown(String form) throws Exception {
        for (String[] extra : new String[][] {{"coal_run"}, {"100"}, {"coal_run", "now"}}) {
            Map<String, List<String>> tables = running.tables();
            int bodies = running.leaderBodyRequests();
            int events = running.events().size();
            int logged = running.log().entries().size();
            int told = running.told(sam).size();
            String typed = String.join(" ", extra);

            List<String> answer = answerTo(words(form, extra));

            if (form.contains("<xp>")) {
                assertThat(answer).as("the amount is the rest of the line").singleElement().asString()
                        .startsWith("\"50 " + typed + "\" is not a valid amount.");
            } else {
                assertThat(answer).containsExactly("\"" + typed
                        + "\" does not belong to this command. Nothing was changed. Its right form is:", form);
            }
            assertThat(running.tables()).isEqualTo(tables);
            assertThat(running.leaderBodyRequests()).isEqualTo(bodies);
            assertThat(running.events()).hasSize(events);
            assertThat(running.log().entries()).hasSize(logged);
            assertThat(running.told(sam)).hasSize(told);
        }
    }

    @ParameterizedTest
    @MethodSource("forms")
    void theRightFormDoesItsWork(String form) throws Exception {
        Map<String, List<String>> tables = running.tables();

        List<String> answer = answerTo(words(form));

        assertThat(answer).isNotEmpty().noneMatch(line -> line.contains("does not belong") || line.contains("not a valid"));
        if (CHANGE_NOTHING_HERE.contains(form)) {
            assertThat(running.tables()).isEqualTo(tables);
        } else {
            assertThat(running.tables()).isNotEqualTo(tables);
        }
    }

    @Test
    void aGuildAfterShopClearKeepsEveryShopAndWithoutOneAllAreEmptied() throws Exception {
        assertThat(answerTo("shop", "clear", "miner")).containsExactly(
                "\"miner\" does not belong to this command. Nothing was changed. Its right form is:",
                "/epicaiguilds shop clear - empties the Guild Shop of every guild");
        assertThat(running.repository().guildStock("miner")).containsExactly(Map.entry(Material.DIAMOND, 3));
        assertThat(running.repository().guildStock("farmer")).containsExactly(Map.entry(Material.DIAMOND, 3));

        assertThat(answerTo("shop", "clear")).singleElement().asString().contains("Cleared all guild shop stock.", "2 total");
        assertThat(running.repository().guildStock("miner")).isEmpty();
        assertThat(running.repository().guildStock("farmer")).isEmpty();
    }

    @Test
    void theFormComesBeforeAnyOtherRefusal() throws Exception {
        for (String[] typed : new String[][] {{"assignment", "clear", "Nobody", "coal_run"},
                {"assignment", "reroll", "Nobody", "coal_run"}, {"progress", "reset", "Nobody", "coal_run"},
                {"leader", "spawn", "nowhere", "coal_run"}, {"leader", "remove", "none", "coal_run"},
                {"IMPORT", "HelGuilds", "now", "coal_run"}}) {
            assertThat(answerTo(typed)).as(String.join(" ", typed)).hasSize(2).first().asString()
                    .startsWith("\"coal_run\" does not belong to this command.");
        }
    }

    /** Every form of the command, as the help lists them. */
    static List<String> forms() {
        List<String> lines = new ArrayList<>();
        AdminCommandHandlers.sendHelp((CommandSender) Proxy.newProxyInstance(CommandSender.class.getClassLoader(),
                new Class<?>[] {CommandSender.class}, (self, method, arguments) -> {
                    lines.add((String) arguments[0]);
                    return null;
                }));
        return lines;
    }

    /** What an operator types for this form, and then these words. A new kind of value needs an example here. */
    private String[] words(String form, String... extra) {
        String right = form.split(" - ")[0].replace("/epicaiguilds ", "").replace("<guild>", "miner").replace("<player>", "Sam")
                .replace("<id>", String.valueOf(miner.id())).replace("<xp>", "50").replace("[confirm]", "confirm");
        assertThat(right).doesNotContain("<", "[", "|");
        return Stream.concat(Stream.of(right.split(" ")), Stream.of(extra)).toArray(String[]::new);
    }

    /** Has the operator use the command, and hands back all that it says until everything it started has ended. */
    private List<String> answerTo(String... typed) throws Exception {
        int said = running.told(operator).size();
        assertThat(running.onServer(() -> command.onCommand(sender, null, "epicaiguilds", typed))).isTrue();
        for (int turn = 0; turn < 6; turn++) {
            running.storage().barrier().get(5, TimeUnit.SECONDS);
            running.onServer(() -> null);
        }
        List<String> told = running.told(operator);
        return told.subList(said, told.size());
    }
}
