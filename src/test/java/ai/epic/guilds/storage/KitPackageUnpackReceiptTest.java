package ai.epic.guilds.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class KitPackageUnpackReceiptTest {
    private static final Instant NOW = Instant.parse("2026-07-15T06:00:00Z");
    private static final String FINGERPRINT = "a".repeat(64);

    @Test
    void ownsDefensiveCopiesOfBothExactSnapshots() {
        byte[] original = {1, 2, 3};
        byte[] planned = {4, 5, 6};
        KitPackageUnpackReceipt receipt = receipt(
                KitPackageUnpackReceipt.State.PREPARED,
                original,
                planned,
                null,
                null,
                null
        );

        original[0] = 99;
        planned[0] = 98;
        byte[] returnedOriginal = receipt.originalSnapshot();
        byte[] returnedPlanned = receipt.plannedSnapshot();
        returnedOriginal[1] = 97;
        returnedPlanned[1] = 96;

        assertThat(receipt.originalSnapshot()).containsExactly(1, 2, 3);
        assertThat(receipt.plannedSnapshot()).containsExactly(4, 5, 6);
        assertThat(receipt.terminal()).isFalse();
    }

    @Test
    void stateRequiresItsExactTimestampPatternAndMonotonicOrder() {
        assertThatThrownBy(() -> receipt(
                KitPackageUnpackReceipt.State.PREPARED,
                new byte[] {1},
                new byte[] {2},
                NOW.plusSeconds(1),
                null,
                null
        )).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> receipt(
                KitPackageUnpackReceipt.State.SETTLED,
                new byte[] {1},
                new byte[] {2},
                NOW.plusSeconds(2),
                NOW.plusSeconds(1),
                null
        )).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> receipt(
                KitPackageUnpackReceipt.State.CANCELLED,
                new byte[] {1},
                new byte[] {2},
                null,
                null,
                NOW.minusSeconds(1)
        )).isInstanceOf(IllegalArgumentException.class);

        KitPackageUnpackReceipt settled = receipt(
                KitPackageUnpackReceipt.State.SETTLED,
                new byte[] {1},
                new byte[] {2},
                NOW.plusSeconds(1),
                NOW.plusSeconds(2),
                null
        );
        assertThat(settled.terminal()).isTrue();
    }

    private KitPackageUnpackReceipt receipt(
            KitPackageUnpackReceipt.State state,
            byte[] original,
            byte[] planned,
            Instant appliedAt,
            Instant settledAt,
            Instant cancelledAt
    ) {
        return new KitPackageUnpackReceipt(
                UUID.randomUUID(),
                UUID.randomUUID(),
                state,
                FINGERPRINT,
                original,
                planned,
                NOW,
                appliedAt,
                settledAt,
                cancelledAt
        );
    }
}
