package ai.epic.guilds.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.File;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GuildRepositoryKitPackageUnpackRetentionTest {
    private static final Instant NOW = Instant.parse("2026-07-15T12:00:00Z");

    @TempDir
    File tempDir;

    private GuildRepository repository;

    @BeforeEach
    void openRepository() {
        repository = new GuildRepository();
        repository.open(tempDir);
    }

    @AfterEach
    void closeRepository() {
        repository.close();
    }

    @Test
    void terminalHistoryIsBoundedPerPlayerAndActiveRowsSurviveReopen() throws Exception {
        UUID playerId = UUID.randomUUID();
        int operationCount = GuildRepository.KIT_PACKAGE_UNPACK_TERMINAL_RETENTION + 3;
        List<ReceiptFixture> fixtures = new ArrayList<>();
        for (int index = 0; index < operationCount; index++) {
            ReceiptFixture fixture = fixture(index);
            fixtures.add(fixture);
            prepare(playerId, fixture);
            if (index % 2 == 0) {
                repository.markKitPackageUnpackReceiptApplied(
                        fixture.operationId(), fixture.preparedAt().plusSeconds(1));
                repository.settleKitPackageUnpackReceipt(
                        fixture.operationId(), fixture.preparedAt().plusSeconds(2));
            } else {
                repository.cancelKitPackageUnpackReceipt(
                        fixture.operationId(), fixture.preparedAt().plusSeconds(2));
            }
        }

        ReceiptFixture activeFixture = fixture(operationCount);
        prepare(playerId, activeFixture);
        UUID otherPlayerId = UUID.randomUUID();
        ReceiptFixture otherPlayerFixture = fixture(operationCount + 1);
        prepare(otherPlayerId, otherPlayerFixture);
        repository.cancelKitPackageUnpackReceipt(
                otherPlayerFixture.operationId(),
                otherPlayerFixture.preparedAt().plusSeconds(1)
        );

        assertRetainedWindow(playerId, fixtures, activeFixture);
        assertReceipt(otherPlayerFixture, KitPackageUnpackReceipt.State.CANCELLED);

        reopenRepository();

        assertRetainedWindow(playerId, fixtures, activeFixture);
        assertReceipt(otherPlayerFixture, KitPackageUnpackReceipt.State.CANCELLED);
        assertThat(rowCount(otherPlayerId)).isEqualTo(1);
    }

    @Test
    void failedTerminalCommitRollsBackItsPruneBeforeReopen() throws Exception {
        UUID playerId = UUID.randomUUID();
        List<ReceiptFixture> retained = new ArrayList<>();
        for (int index = 0;
             index < GuildRepository.KIT_PACKAGE_UNPACK_TERMINAL_RETENTION;
             index++) {
            ReceiptFixture fixture = fixture(index);
            retained.add(fixture);
            prepare(playerId, fixture);
            repository.cancelKitPackageUnpackReceipt(
                    fixture.operationId(), fixture.preparedAt().plusSeconds(1));
        }
        ReceiptFixture candidate = fixture(retained.size());
        prepare(playerId, candidate);
        repository.setKitPackageUnpackReceiptFaultInjector(checkpoint -> {
            if (checkpoint
                    == GuildRepository.KitPackageUnpackReceiptCheckpoint.BEFORE_CANCEL_COMMIT) {
                throw new SQLException("injected rollback after terminal pruning");
            }
        });

        assertThatThrownBy(() -> repository.cancelKitPackageUnpackReceipt(
                candidate.operationId(), candidate.preparedAt().plusSeconds(1)))
                .isInstanceOf(StorageException.class);
        assertThat(repository.kitPackageUnpackReceipt(candidate.operationId()).state())
                .isEqualTo(KitPackageUnpackReceipt.State.PREPARED);
        assertThat(terminalCount(playerId))
                .isEqualTo(GuildRepository.KIT_PACKAGE_UNPACK_TERMINAL_RETENTION);
        retained.forEach(fixture -> assertReceipt(
                fixture, KitPackageUnpackReceipt.State.CANCELLED));

        reopenRepository();

        assertThat(repository.activeKitPackageUnpackReceipt(playerId).operationId())
                .isEqualTo(candidate.operationId());
        assertThat(terminalCount(playerId))
                .isEqualTo(GuildRepository.KIT_PACKAGE_UNPACK_TERMINAL_RETENTION);
        retained.forEach(fixture -> assertReceipt(
                fixture, KitPackageUnpackReceipt.State.CANCELLED));

        repository.cancelKitPackageUnpackReceipt(
                candidate.operationId(), candidate.preparedAt().plusSeconds(2));

        assertThat(repository.kitPackageUnpackReceipt(retained.getFirst().operationId())).isNull();
        assertReceipt(candidate, KitPackageUnpackReceipt.State.CANCELLED);
        assertThat(terminalCount(playerId))
                .isEqualTo(GuildRepository.KIT_PACKAGE_UNPACK_TERMINAL_RETENTION);
        assertThat(repository.activeKitPackageUnpackReceipt(playerId)).isNull();
    }

    private void assertRetainedWindow(
            UUID playerId,
            List<ReceiptFixture> terminalFixtures,
            ReceiptFixture activeFixture
    ) throws SQLException {
        int firstRetained = terminalFixtures.size()
                - GuildRepository.KIT_PACKAGE_UNPACK_TERMINAL_RETENTION;
        for (int index = 0; index < firstRetained; index++) {
            assertThat(repository.kitPackageUnpackReceipt(
                    terminalFixtures.get(index).operationId())).isNull();
        }
        for (int index = firstRetained; index < terminalFixtures.size(); index++) {
            assertReceipt(
                    terminalFixtures.get(index),
                    index % 2 == 0
                            ? KitPackageUnpackReceipt.State.SETTLED
                            : KitPackageUnpackReceipt.State.CANCELLED
            );
        }
        assertReceipt(activeFixture, KitPackageUnpackReceipt.State.PREPARED);
        assertThat(repository.activeKitPackageUnpackReceipt(playerId).operationId())
                .isEqualTo(activeFixture.operationId());
        assertThat(terminalCount(playerId))
                .isEqualTo(GuildRepository.KIT_PACKAGE_UNPACK_TERMINAL_RETENTION);
        assertThat(rowCount(playerId))
                .isEqualTo(GuildRepository.KIT_PACKAGE_UNPACK_TERMINAL_RETENTION + 1);
    }

    private void assertReceipt(
            ReceiptFixture fixture,
            KitPackageUnpackReceipt.State expectedState
    ) {
        KitPackageUnpackReceipt receipt =
                repository.kitPackageUnpackReceipt(fixture.operationId());
        assertThat(receipt).isNotNull();
        assertThat(receipt.state()).isEqualTo(expectedState);
        assertThat(receipt.originalSnapshot()).containsExactly(fixture.original());
        assertThat(receipt.plannedSnapshot()).containsExactly(fixture.planned());
    }

    private void prepare(UUID playerId, ReceiptFixture fixture) {
        assertThat(repository.prepareKitPackageUnpackReceipt(
                fixture.operationId(),
                playerId,
                fixture.original(),
                fixture.planned(),
                fixture.preparedAt()
        ).outcome()).isEqualTo(KitPackageUnpackReceiptPrepareResult.Outcome.PREPARED);
    }

    private ReceiptFixture fixture(int index) {
        return new ReceiptFixture(
                UUID.randomUUID(),
                new byte[] {1, 2, (byte) index, 4},
                new byte[] {5, 6, (byte) index, 8},
                NOW.plusSeconds(index * 10L)
        );
    }

    private int terminalCount(UUID playerId) throws SQLException {
        return count(playerId, "AND state IN ('SETTLED', 'CANCELLED')");
    }

    private int rowCount(UUID playerId) throws SQLException {
        return count(playerId, "");
    }

    private int count(UUID playerId, String stateFilter) throws SQLException {
        File database = new File(tempDir, "guilds.db");
        try (Connection connection = DriverManager.getConnection(
                "jdbc:sqlite:" + database.getAbsolutePath());
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT COUNT(*) FROM kit_package_unpack_receipts "
                             + "WHERE player_uuid = ? " + stateFilter)) {
            statement.setString(1, playerId.toString());
            try (ResultSet resultSet = statement.executeQuery()) {
                assertThat(resultSet.next()).isTrue();
                return resultSet.getInt(1);
            }
        }
    }

    private void reopenRepository() {
        repository.close();
        repository = new GuildRepository();
        repository.open(tempDir);
    }

    private record ReceiptFixture(
            UUID operationId,
            byte[] original,
            byte[] planned,
            Instant preparedAt
    ) {
        private ReceiptFixture {
            original = original.clone();
            planned = planned.clone();
        }

        @Override
        public byte[] original() {
            return original.clone();
        }

        @Override
        public byte[] planned() {
            return planned.clone();
        }
    }
}
