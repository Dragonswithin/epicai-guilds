package ai.epic.guilds.command;

import static org.assertj.core.api.Assertions.assertThat;

import ai.epic.guilds.service.RunningGuilds;
import java.io.File;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Covers how {@link AdminProgressCommandHandler} reads an amount, on a {@link RunningGuilds}: what is
 * not one whole number, or does not fit, is refused before anything is looked up, stored or sent, and
 * what is one still changes the Guild XP. {@code MemberToolChangesTest} compares the changes themselves
 * with those of the AI tools.
 */
@ResourceLock("bukkit-server-singleton")
class AdminProgressCommandHandlerTest {
    @TempDir
    File folder;

    private final UUID operator = UUID.randomUUID();
    private RunningGuilds running;
    private Player sender;
    private UUID sam;

    @BeforeEach
    void start() throws Exception {
        running = RunningGuilds.open(folder);
        sam = running.member("Sam", "miner", 300);
        running.repository().setTaskScoreboardPreference(sam, false, RunningGuilds.START);
        running.join(sam, "Sam");
        sender = running.connect(operator, "Operator");
    }

    @AfterEach
    void stop() throws Exception {
        assertThat(running.trespasses()).isEmpty();
        running.close();
    }

    @ParameterizedTest
    @ValueSource(strings = {"10k", "lots", "12.5", "10,000", "1e3", "", " ", "\u00a0", "\"\"", "--5", "2147483648", "-2147483649",
            "99999999999999999999"})
    void whatIsNoWholeNumberOrDoesNotFitIsRefusedAndChangesNothing(String typed) throws Exception {
        refusedForBoth(typed, typed);
    }

    @Test
    void everyWordAfterThePlayerBelongsToTheAmount() throws Exception {
        refusedForBoth("10 000", "10", "000");
        refusedForBoth("1 000 000", "1", "000", "000");
        refusedForBoth("10 now", "10", "now");
        refusedForBoth("10 20", "10", "20");
    }

    @Test
    void aWholeNumberStillChangesTheGuildXp() throws Exception {
        assertThat(answerTo("set", "Sam", "1500")).isEqualTo("Set guild XP for Sam.");
        assertThat(xp()).isEqualTo(1500);
        assertThat(answerTo("add", "Sam", "250")).isEqualTo("Added guild XP for Sam.");
        assertThat(xp()).isEqualTo(1750);
        assertThat(answerTo("set", "Sam", "0")).isEqualTo("Set guild XP for Sam.");
        assertThat(xp()).isZero();
        assertThat(answerTo("set", "Sam", "2147483647")).isEqualTo("Set guild XP for Sam.");
        assertThat(xp()).isEqualTo(Integer.MAX_VALUE);
    }

    @Test
    void setRefusesANegativeNumberAndAddTakesItAway() throws Exception {
        Map<String, List<String>> tables = running.tables();
        for (String negative : List.of("-5", "-1", "-2147483648")) {
            assertThat(answerTo("set", "Sam", negative)).isEqualTo("\"" + negative + "\" is not a valid amount. Type a whole "
                    + "number from 0 to 2147483647 without spaces, commas or letters. No Guild XP was changed.");
            assertThat(xp()).isEqualTo(300);
        }
        assertThat(running.tables()).isEqualTo(tables);
        assertThat(running.told(sam)).isEmpty();

        assertThat(answerTo("add", "Sam", "-50")).isEqualTo("Added guild XP for Sam.");
        assertThat(xp()).isEqualTo(250);
        assertThat(answerTo("add", "Sam", "-2147483648")).isEqualTo("Added guild XP for Sam.");
        assertThat(xp()).as("not below 0").isZero();
    }

    @Test
    void aMissingAmountOrPlayerIsNamed() throws Exception {
        assertThat(answerTo("set", "Sam")).isEqualTo("/epicaiguilds progress set <player> <xp>");
        assertThat(answerTo("add", "Sam")).isEqualTo(
                "/epicaiguilds progress add <player> <xp> - a negative amount takes Guild XP away");
        assertThat(answerTo("set", "Nobody", "5")).isEqualTo("That player must be online for this command.");
        assertThat(answerTo("raise", "Sam", "10k")).isEqualTo("/epicaiguilds progress <set|add|reset>");
        assertThat(xp()).isEqualTo(300);
    }

    /** Neither {@code set} nor {@code add} takes these words, whoever they are for, and both say so. */
    private void refusedForBoth(String typed, String... words) throws Exception {
        Map<String, List<String>> tables = running.tables();

        assertThat(answerTo("set", amount("Sam", words))).isEqualTo("\"" + typed + "\" is not a valid amount. Type a whole number "
                + "from 0 to 2147483647 without spaces, commas or letters. No Guild XP was changed.");
        assertThat(xp()).as("after set").isEqualTo(300);
        assertThat(answerTo("add", amount("Sam", words))).isEqualTo("\"" + typed + "\" is not a valid amount. Type a whole number "
                + "from -2147483648 to 2147483647 without spaces, commas or letters. No Guild XP was changed.");
        assertThat(xp()).as("after add").isEqualTo(300);

        assertThat(running.tables()).isEqualTo(tables);
        assertThat(running.told(sam)).isEmpty();
        assertThat(answerTo("SET", amount("Nobody", words))).as("before the player is looked up").contains(" is not a valid amount.");
    }

    private static String[] amount(String player, String... words) {
        return Stream.concat(Stream.of(player), Stream.of(words)).toArray(String[]::new);
    }

    /** The player's Guild XP, once all that was started is stored; memory and storage have to agree. */
    private int xp() throws Exception {
        running.storage().barrier().get(5, TimeUnit.SECONDS);
        int cached = running.standing(sam).state().xp();
        assertThat(running.repository().findPlayer(sam).xp()).isEqualTo(cached);
        return cached;
    }

    /** Has the operator use the command, and waits for what it says in the end. */
    private String answerTo(String change, String... rest) throws Exception {
        String[] arguments = new String[rest.length + 2];
        arguments[0] = "progress";
        arguments[1] = change;
        System.arraycopy(rest, 0, arguments, 2, rest.length);
        int said = running.told(operator).size();
        running.onServer(() -> {
            AdminProgressCommandHandler.handle(running.guilds(), sender, arguments);
            return null;
        });
        running.await(() -> running.told(operator).size() > said);
        assertThat(running.told(operator)).hasSize(said + 1);
        return running.told(operator).get(said);
    }
}
