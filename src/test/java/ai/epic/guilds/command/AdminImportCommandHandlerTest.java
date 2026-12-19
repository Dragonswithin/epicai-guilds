package ai.epic.guilds.command;

import static org.assertj.core.api.Assertions.assertThat;

import ai.epic.guilds.storage.HelGuildsImportReport;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;

/** Checks admin completion and the complete source roster printed before the one-time import. */
class AdminImportCommandHandlerTest {
    @Test
    void inspectionShowsTheCompleteWorldAndIdentityRosterBeforeOfferingConfirmation() {
        var leaders = LongStream.rangeClosed(1, 11)
                .mapToObj(id -> new HelGuildsImportReport.LegacyLeader(id, "guild" + id, "world", "minecraft:overworld",
                        10.5, 65, -20.5, Optional.of(new UUID(0, id)))).toList();
        var report = new HelGuildsImportReport(Path.of("helguilds.db"), Map.of("leaders", 11L),
                List.of(), leaders, null);
        var messages = new ArrayList<String>();

        AdminImportCommandHandler.sendInspection(messages::add, report);

        assertThat(messages.stream().filter(line -> line.contains("Source leader #"))).hasSize(11);
        assertThat(messages.get(messages.size() - 2)).isEqualTo("  Source leader #11 guild=guild11 world=world"
                + " key=minecraft:overworld anchor=(10.5, 65.0, -20.5) entity=00000000-0000-0000-0000-00000000000b");
        assertThat(messages.getLast()).contains("confirm");
    }

    @Test
    void importIsOfferedAsASubcommand() {
        assertThat(AdminCommandHandlers.tabComplete(null, new String[] {"im"})).containsExactly("import");
    }

    @Test
    void completesSourceThenConfirm() {
        assertThat(AdminCommandHandlers.tabComplete(null, new String[] {"import", ""})).containsExactly("helguilds");
        assertThat(AdminCommandHandlers.tabComplete(null, new String[] {"import", "helguilds", "c"}))
                .containsExactly("confirm");
        assertThat(AdminCommandHandlers.tabComplete(null, new String[] {"import", "other", ""})).isEmpty();
    }
}
