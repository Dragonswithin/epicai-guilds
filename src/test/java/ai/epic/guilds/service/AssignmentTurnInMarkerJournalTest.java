package ai.epic.guilds.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class AssignmentTurnInMarkerJournalTest {
    private static final UUID FIRST = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID SECOND = UUID.fromString("00000000-0000-0000-0000-000000000002");

    @Test
    void encodingIsCanonicalAndRoundTripsAnOperationSet() {
        String encoded = AssignmentTurnInMarkerJournal.encode(List.of(SECOND, FIRST, SECOND));

        assertThat(encoded).isEqualTo("v1:" + FIRST + "," + SECOND);
        AssignmentTurnInMarkerJournal.ParseResult parsed =
                AssignmentTurnInMarkerJournal.parse(encoded);
        assertThat(parsed.valid()).isTrue();
        assertThat(parsed.operationIds()).containsExactly(FIRST, SECOND);
    }

    @Test
    void emptyJournalRoundTripsSoTheServiceCanRemoveItsPdcKey() {
        AssignmentTurnInMarkerJournal.ParseResult parsed =
                AssignmentTurnInMarkerJournal.parse(AssignmentTurnInMarkerJournal.encode(List.of()));

        assertThat(parsed.valid()).isTrue();
        assertThat(parsed.operationIds()).isEmpty();
    }

    @Test
    void malformedDuplicateAndNonCanonicalValuesAreRejected() {
        assertThat(AssignmentTurnInMarkerJournal.parse(null).valid()).isFalse();
        assertThat(AssignmentTurnInMarkerJournal.parse("v2:" + FIRST).valid()).isFalse();
        assertThat(AssignmentTurnInMarkerJournal.parse("v1:not-a-uuid").valid()).isFalse();
        assertThat(AssignmentTurnInMarkerJournal.parse("v1:" + FIRST + "," + FIRST).valid()).isFalse();
        assertThat(AssignmentTurnInMarkerJournal.parse("v1:" + SECOND + "," + FIRST).valid()).isFalse();
    }

    @Test
    void journalHasABoundedPlayerDataFootprint() {
        List<UUID> operationIds = new ArrayList<>();
        for (int index = 0; index < 257; index++) {
            operationIds.add(new UUID(0L, index + 1L));
        }

        assertThatThrownBy(() -> AssignmentTurnInMarkerJournal.encode(operationIds))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("journal is full");
    }
}
