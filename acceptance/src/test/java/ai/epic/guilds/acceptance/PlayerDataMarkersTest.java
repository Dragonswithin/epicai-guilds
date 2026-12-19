package ai.epic.guilds.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import ai.epic.guilds.acceptance.PlayerDataMarkers.Marker;
import ai.epic.guilds.service.AssignmentTurnInMarkerJournal;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The harness's independent decoders against the formats EpicAI Guilds really writes. */
class PlayerDataMarkersTest {
    private static final UUID FIRST = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID SECOND = UUID.fromString("00000000-0000-0000-0000-000000000002");

    @Test
    void paidMarkerIsOneCanonicalUuid() {
        assertThat(PlayerDataMarkers.decodePaid(FIRST.toString()).operations())
                .containsExactly(FIRST.toString());
        assertThat(PlayerDataMarkers.decodePaid("not-a-uuid").state()).isEqualTo("malformed");
        assertThat(PlayerDataMarkers.decodePaid(null).state()).isEqualTo("malformed");
    }

    @Test
    void assignmentMarkerDecodesWhatTheProductionJournalEncodes() {
        Marker marker = PlayerDataMarkers.decodeAssignment(
                AssignmentTurnInMarkerJournal.encode(List.of(SECOND, FIRST)));

        assertThat(marker.state()).isEqualTo("present");
        assertThat(marker.operations()).containsExactly(FIRST.toString(), SECOND.toString());
    }

    @Test
    void anEmptyAssignmentJournalIsAbsent() {
        assertThat(PlayerDataMarkers.decodeAssignment(
                AssignmentTurnInMarkerJournal.encode(List.of())).state()).isEqualTo("absent");
    }

    @Test
    void assignmentMarkerRefusesUnsortedDuplicatedAndUnversionedValues() {
        assertThat(PlayerDataMarkers.decodeAssignment("v1:" + SECOND + "," + FIRST).state())
                .isEqualTo("malformed");
        assertThat(PlayerDataMarkers.decodeAssignment("v1:" + FIRST + "," + FIRST).state())
                .isEqualTo("malformed");
        assertThat(PlayerDataMarkers.decodeAssignment(FIRST.toString()).state())
                .isEqualTo("malformed");
    }

    @Test
    void benefitWatermarkMustBePositive() {
        assertThat(PlayerDataMarkers.decodeBenefit(7L).watermark()).isEqualTo(7L);
        assertThat(PlayerDataMarkers.decodeBenefit(0L).state()).isEqualTo("malformed");
        assertThat(PlayerDataMarkers.decodeBenefit(null).state()).isEqualTo("malformed");
    }

    @Test
    void kitMarkerIsVersionThenUuid() {
        assertThat(PlayerDataMarkers.decodeKitPackage(kitMarker(1, FIRST)).operations())
                .containsExactly(FIRST.toString());
        assertThat(PlayerDataMarkers.decodeKitPackage(kitMarker(2, FIRST)).state())
                .isEqualTo("malformed");
        assertThat(PlayerDataMarkers.decodeKitPackage(new byte[3]).state()).isEqualTo("malformed");
        assertThat(PlayerDataMarkers.decodeKitPackage(null).state()).isEqualTo("malformed");
    }

    private static byte[] kitMarker(int version, UUID operation) {
        return ByteBuffer.allocate(Integer.BYTES + (Long.BYTES * 2))
                .putInt(version)
                .putLong(operation.getMostSignificantBits())
                .putLong(operation.getLeastSignificantBits())
                .array();
    }
}
