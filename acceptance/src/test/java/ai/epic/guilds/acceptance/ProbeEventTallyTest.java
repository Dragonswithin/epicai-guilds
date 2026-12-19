package ai.epic.guilds.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Events land by source, so a repeated event counts twice and a stranger's is reported. */
class ProbeEventTallyTest {
    private final ProbeEventTally tally = new ProbeEventTally("run", "run:restore");

    @SuppressWarnings("unchecked")
    private Map<String, Object> bucket(String name) {
        return (Map<String, Object>) tally.toJson().get(name);
    }

    @Test
    void theMutationAndItsRestoreCountSeparately() {
        tally.attempt("run", Map.of("action", "ADD"));
        tally.committed("run", Map.of("action", "ADD"));
        tally.attempt("run:restore", Map.of("action", "REMOVE"));

        assertThat(bucket("mutation")).containsEntry("attempts", 1).containsEntry("committed", 1);
        assertThat(bucket("restore")).containsEntry("attempts", 1).containsEntry("committed", 0);
        assertThat(bucket("restore").get("attemptPayload")).isEqualTo(Map.of("action", "REMOVE"));
    }

    @Test
    void aRepeatCountsTwice() {
        tally.attempt("run", Map.of());
        tally.attempt("run", Map.of());

        assertThat(bucket("mutation")).containsEntry("attempts", 2);
    }

    @Test
    void anotherSourceIsForeign() {
        tally.attempt("someone-else", Map.of());
        tally.committed("someone-else", Map.of());
        tally.foreign("a player joined: Someone");

        assertThat(bucket("mutation")).containsEntry("attempts", 0).containsEntry("committed", 0);
        assertThat(tally.toJson().get("foreign")).isEqualTo(List.of(
                "an attempt from someone-else", "a commit from someone-else", "a player joined: Someone"));
    }
}
