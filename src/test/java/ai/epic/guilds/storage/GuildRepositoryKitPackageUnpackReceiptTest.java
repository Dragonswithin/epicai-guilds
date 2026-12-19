package ai.epic.guilds.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.File;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GuildRepositoryKitPackageUnpackReceiptTest {
    private static final Instant NOW = Instant.parse("2026-07-15T06:00:00Z");
    private static final byte[] ORIGINAL = {1, 2, 3, 4};
    private static final byte[] PLANNED = {5, 6, 7, 8};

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
    void prepareIsIdempotentFingerprintCheckedAndReservesOnePlayer() {
        UUID playerId = UUID.randomUUID();
        UUID operationId = UUID.randomUUID();

        KitPackageUnpackReceiptPrepareResult prepared = prepare(
                operationId, playerId, ORIGINAL, PLANNED, NOW);
        KitPackageUnpackReceiptPrepareResult replayed = prepare(
                operationId, playerId, ORIGINAL, PLANNED, NOW.plusSeconds(30));
        KitPackageUnpackReceiptPrepareResult changedPayload = prepare(
                operationId, playerId, ORIGINAL, new byte[] {5, 6, 7, 99}, NOW.plusSeconds(30));
        KitPackageUnpackReceiptPrepareResult changedPlayer = prepare(
                operationId, UUID.randomUUID(), ORIGINAL, PLANNED, NOW.plusSeconds(30));
        KitPackageUnpackReceiptPrepareResult secondActive = prepare(
                UUID.randomUUID(), playerId, ORIGINAL, PLANNED, NOW.plusSeconds(30));

        assertThat(prepared.outcome())
                .isEqualTo(KitPackageUnpackReceiptPrepareResult.Outcome.PREPARED);
        assertThat(prepared.receipt().state()).isEqualTo(KitPackageUnpackReceipt.State.PREPARED);
        assertThat(prepared.receipt().originalSnapshot()).containsExactly(ORIGINAL);
        assertThat(prepared.receipt().plannedSnapshot()).containsExactly(PLANNED);
        assertThat(prepared.receipt().requestFingerprint()).hasSize(64);
        assertThat(replayed.outcome())
                .isEqualTo(KitPackageUnpackReceiptPrepareResult.Outcome.REPLAYED);
        assertThat(replayed.receipt()).isEqualTo(prepared.receipt());
        assertThat(changedPayload.outcome())
                .isEqualTo(KitPackageUnpackReceiptPrepareResult.Outcome.OPERATION_ID_CONFLICT);
        assertThat(changedPlayer.outcome())
                .isEqualTo(KitPackageUnpackReceiptPrepareResult.Outcome.OPERATION_ID_CONFLICT);
        assertThat(secondActive.outcome())
                .isEqualTo(KitPackageUnpackReceiptPrepareResult.Outcome.PLAYER_HAS_ACTIVE);
        assertThat(secondActive.receipt()).isEqualTo(prepared.receipt());
        assertThat(repository.activeKitPackageUnpackReceipt(playerId)).isEqualTo(prepared.receipt());
    }

    @Test
    void appliedReceiptRemainsActiveAcrossReopenUntilLaterSettlement() {
        UUID playerId = UUID.randomUUID();
        UUID operationId = UUID.randomUUID();
        prepare(operationId, playerId, ORIGINAL, PLANNED, NOW);
        KitPackageUnpackReceipt applied = repository.markKitPackageUnpackReceiptApplied(
                operationId, NOW.plusSeconds(1));

        assertThat(repository.markKitPackageUnpackReceiptApplied(
                operationId, NOW.plusSeconds(20))).isEqualTo(applied);
        assertThat(repository.activeKitPackageUnpackReceipt(playerId)).isEqualTo(applied);

        reopenRepository();

        assertThat(repository.kitPackageUnpackReceipt(operationId)).isEqualTo(applied);
        assertThat(repository.activeKitPackageUnpackReceipt(playerId)).isEqualTo(applied);
        assertThat(repository.kitPackageUnpackReceipt(operationId).originalSnapshot())
                .containsExactly(ORIGINAL);
        assertThat(repository.kitPackageUnpackReceipt(operationId).plannedSnapshot())
                .containsExactly(PLANNED);

        KitPackageUnpackReceipt settled = repository.settleKitPackageUnpackReceipt(
                operationId, NOW.plusSeconds(30));
        assertThat(settled.state()).isEqualTo(KitPackageUnpackReceipt.State.SETTLED);
        assertThat(repository.settleKitPackageUnpackReceipt(
                operationId, NOW.plusSeconds(40))).isEqualTo(settled);
        assertThat(repository.activeKitPackageUnpackReceipt(playerId)).isNull();
        assertThat(prepare(UUID.randomUUID(), playerId, ORIGINAL, PLANNED, NOW.plusSeconds(41)).outcome())
                .isEqualTo(KitPackageUnpackReceiptPrepareResult.Outcome.PREPARED);
    }

    @Test
    void onlyPreparedReceiptMayCancelAndCancellationIsIdempotent() {
        UUID playerId = UUID.randomUUID();
        UUID operationId = UUID.randomUUID();
        prepare(operationId, playerId, ORIGINAL, PLANNED, NOW);

        KitPackageUnpackReceipt cancelled = repository.cancelKitPackageUnpackReceipt(
                operationId, NOW.plusSeconds(1));

        assertThat(cancelled.state()).isEqualTo(KitPackageUnpackReceipt.State.CANCELLED);
        assertThat(repository.cancelKitPackageUnpackReceipt(
                operationId, NOW.plusSeconds(2))).isEqualTo(cancelled);
        assertThat(repository.activeKitPackageUnpackReceipt(playerId)).isNull();

        UUID appliedOperation = UUID.randomUUID();
        prepare(appliedOperation, playerId, ORIGINAL, PLANNED, NOW.plusSeconds(3));
        repository.markKitPackageUnpackReceiptApplied(appliedOperation, NOW.plusSeconds(4));
        assertThatThrownBy(() -> repository.cancelKitPackageUnpackReceipt(
                appliedOperation, NOW.plusSeconds(5)))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void preCommitFaultRollsBackAndPostCommitFaultReplaysWithoutDuplication() {
        UUID playerId = UUID.randomUUID();
        UUID rolledBackOperation = UUID.randomUUID();
        repository.setKitPackageUnpackReceiptFaultInjector(checkpoint -> {
            if (checkpoint == GuildRepository.KitPackageUnpackReceiptCheckpoint.AFTER_PREPARE_WRITE) {
                throw new SQLException("injected prepare rollback");
            }
        });

        assertThatThrownBy(() -> prepare(
                rolledBackOperation, playerId, ORIGINAL, PLANNED, NOW))
                .isInstanceOf(StorageException.class);
        assertThat(repository.kitPackageUnpackReceipt(rolledBackOperation)).isNull();
        assertThat(repository.activeKitPackageUnpackReceipt(playerId)).isNull();

        UUID committedOperation = UUID.randomUUID();
        repository.setKitPackageUnpackReceiptFaultInjector(checkpoint -> {
            if (checkpoint == GuildRepository.KitPackageUnpackReceiptCheckpoint.AFTER_PREPARE_COMMIT) {
                throw new SQLException("injected prepare lost acknowledgement");
            }
        });
        assertThatThrownBy(() -> prepare(
                committedOperation, playerId, ORIGINAL, PLANNED, NOW.plusSeconds(1)))
                .isInstanceOf(StorageException.class);

        repository.setKitPackageUnpackReceiptFaultInjector(null);
        KitPackageUnpackReceipt persisted = repository.kitPackageUnpackReceipt(committedOperation);
        assertThat(persisted.state()).isEqualTo(KitPackageUnpackReceipt.State.PREPARED);
        assertThat(prepare(
                committedOperation, playerId, ORIGINAL, PLANNED, NOW.plusSeconds(2)).outcome())
                .isEqualTo(KitPackageUnpackReceiptPrepareResult.Outcome.REPLAYED);
    }

    @Test
    void transitionFaultsRollbackBeforeCommitAndReplayAfterLostAcknowledgement() {
        UUID playerId = UUID.randomUUID();
        UUID operationId = UUID.randomUUID();
        prepare(operationId, playerId, ORIGINAL, PLANNED, NOW);
        repository.setKitPackageUnpackReceiptFaultInjector(checkpoint -> {
            if (checkpoint == GuildRepository.KitPackageUnpackReceiptCheckpoint.BEFORE_APPLIED_COMMIT) {
                throw new SQLException("injected applied rollback");
            }
        });

        assertThatThrownBy(() -> repository.markKitPackageUnpackReceiptApplied(
                operationId, NOW.plusSeconds(1))).isInstanceOf(StorageException.class);
        assertThat(repository.kitPackageUnpackReceipt(operationId).state())
                .isEqualTo(KitPackageUnpackReceipt.State.PREPARED);

        repository.setKitPackageUnpackReceiptFaultInjector(checkpoint -> {
            if (checkpoint == GuildRepository.KitPackageUnpackReceiptCheckpoint.AFTER_APPLIED_COMMIT) {
                throw new SQLException("injected applied lost acknowledgement");
            }
        });
        assertThatThrownBy(() -> repository.markKitPackageUnpackReceiptApplied(
                operationId, NOW.plusSeconds(2))).isInstanceOf(StorageException.class);
        assertThat(repository.kitPackageUnpackReceipt(operationId).state())
                .isEqualTo(KitPackageUnpackReceipt.State.APPLIED);

        repository.setKitPackageUnpackReceiptFaultInjector(null);
        KitPackageUnpackReceipt replayed = repository.markKitPackageUnpackReceiptApplied(
                operationId, NOW.plusSeconds(3));
        assertThat(replayed.state()).isEqualTo(KitPackageUnpackReceipt.State.APPLIED);
        assertThat(replayed.appliedAt()).isEqualTo(NOW.plusSeconds(2));
    }

    @Test
    void terminalTransitionFaultsPreserveExactlyOneDurableOutcome() {
        UUID settledPlayer = UUID.randomUUID();
        UUID settledOperation = UUID.randomUUID();
        prepare(settledOperation, settledPlayer, ORIGINAL, PLANNED, NOW);
        repository.markKitPackageUnpackReceiptApplied(settledOperation, NOW.plusSeconds(1));
        repository.setKitPackageUnpackReceiptFaultInjector(checkpoint -> {
            if (checkpoint == GuildRepository.KitPackageUnpackReceiptCheckpoint.BEFORE_SETTLE_COMMIT) {
                throw new SQLException("injected settle rollback");
            }
        });

        assertThatThrownBy(() -> repository.settleKitPackageUnpackReceipt(
                settledOperation, NOW.plusSeconds(2))).isInstanceOf(StorageException.class);
        assertThat(repository.kitPackageUnpackReceipt(settledOperation).state())
                .isEqualTo(KitPackageUnpackReceipt.State.APPLIED);

        repository.setKitPackageUnpackReceiptFaultInjector(checkpoint -> {
            if (checkpoint == GuildRepository.KitPackageUnpackReceiptCheckpoint.AFTER_SETTLE_COMMIT) {
                throw new SQLException("injected settle lost acknowledgement");
            }
        });
        assertThatThrownBy(() -> repository.settleKitPackageUnpackReceipt(
                settledOperation, NOW.plusSeconds(3))).isInstanceOf(StorageException.class);
        assertThat(repository.kitPackageUnpackReceipt(settledOperation).state())
                .isEqualTo(KitPackageUnpackReceipt.State.SETTLED);

        repository.setKitPackageUnpackReceiptFaultInjector(null);
        KitPackageUnpackReceipt settled = repository.settleKitPackageUnpackReceipt(
                settledOperation, NOW.plusSeconds(4));
        assertThat(settled.settledAt()).isEqualTo(NOW.plusSeconds(3));
        assertThat(repository.activeKitPackageUnpackReceipt(settledPlayer)).isNull();

        UUID cancelledPlayer = UUID.randomUUID();
        UUID cancelledOperation = UUID.randomUUID();
        prepare(cancelledOperation, cancelledPlayer, ORIGINAL, PLANNED, NOW.plusSeconds(5));
        repository.setKitPackageUnpackReceiptFaultInjector(checkpoint -> {
            if (checkpoint == GuildRepository.KitPackageUnpackReceiptCheckpoint.AFTER_CANCEL_COMMIT) {
                throw new SQLException("injected cancel lost acknowledgement");
            }
        });
        assertThatThrownBy(() -> repository.cancelKitPackageUnpackReceipt(
                cancelledOperation, NOW.plusSeconds(6))).isInstanceOf(StorageException.class);
        assertThat(repository.kitPackageUnpackReceipt(cancelledOperation).state())
                .isEqualTo(KitPackageUnpackReceipt.State.CANCELLED);

        repository.setKitPackageUnpackReceiptFaultInjector(null);
        KitPackageUnpackReceipt cancelled = repository.cancelKitPackageUnpackReceipt(
                cancelledOperation, NOW.plusSeconds(7));
        assertThat(cancelled.cancelledAt()).isEqualTo(NOW.plusSeconds(6));
        assertThat(repository.activeKitPackageUnpackReceipt(cancelledPlayer)).isNull();
    }

    @Test
    void schemaCreatesExactReceiptColumnsAndPartialUniqueIndex() throws Exception {
        File database = new File(tempDir, "guilds.db");
        try (Connection connection = DriverManager.getConnection(
                "jdbc:sqlite:" + database.getAbsolutePath());
             Statement statement = connection.createStatement()) {
            assertThat(columns(connection, "kit_package_unpack_receipts"))
                    .containsExactlyInAnyOrder(
                            "operation_id",
                            "player_uuid",
                            "state",
                            "request_fingerprint",
                            "original_snapshot",
                            "planned_snapshot",
                            "prepared_at",
                            "applied_at",
                            "settled_at",
                            "cancelled_at"
                    );
            try (ResultSet resultSet = statement.executeQuery("""
                    SELECT sql
                    FROM sqlite_master
                    WHERE type = 'index'
                      AND name = 'idx_kit_package_unpack_receipts_active_player'
                    """)) {
                assertThat(resultSet.next()).isTrue();
                assertThat(resultSet.getString("sql"))
                        .contains("WHERE state IN ('PREPARED', 'APPLIED')");
            }
        }
    }

    @Test
    void readRejectsSnapshotTamperingThatDoesNotMatchFingerprint() throws Exception {
        UUID operationId = UUID.randomUUID();
        prepare(operationId, UUID.randomUUID(), ORIGINAL, PLANNED, NOW);
        repository.close();

        File database = new File(tempDir, "guilds.db");
        try (Connection connection = DriverManager.getConnection(
                "jdbc:sqlite:" + database.getAbsolutePath());
             Statement statement = connection.createStatement()) {
            statement.executeUpdate("""
                    UPDATE kit_package_unpack_receipts
                    SET planned_snapshot = X'09090909'
                    WHERE operation_id = '%s'
                    """.formatted(operationId));
        }
        repository = new GuildRepository();
        repository.open(tempDir);

        assertThatThrownBy(() -> repository.kitPackageUnpackReceipt(operationId))
                .isInstanceOf(StorageException.class)
                .hasMessageContaining("Could not load Kit-package unpack receipt");
    }

    @Test
    void operationIdAndPlayerReservationCoordinateWithOtherMutationReceipts() {
        UUID playerId = UUID.randomUUID();
        repository.joinGuild(playerId, "Sam", "miner", NOW.minusSeconds(60));
        repository.setProgress(playerId, 0, 3, NOW.minusSeconds(30));
        UUID operationId = UUID.randomUUID();
        prepare(operationId, playerId, ORIGINAL, PLANNED, NOW);

        assertThat(repository.prepareKitClaimReceipt(
                operationId,
                playerId,
                "miner",
                "starter",
                2,
                3_600L,
                new byte[] {10, 11, 12},
                NOW.plusSeconds(1)
        ).outcome()).isEqualTo(AtomicBenefitReceiptPrepareResult.Outcome.OPERATION_ID_CONFLICT);
        assertThat(repository.prepareKitClaimReceipt(
                UUID.randomUUID(),
                playerId,
                "miner",
                "starter",
                2,
                3_600L,
                new byte[] {10, 11, 12},
                NOW.plusSeconds(1)
        ).outcome()).isEqualTo(AtomicBenefitReceiptPrepareResult.Outcome.PLAYER_HAS_ACTIVE);
        assertThat(repository.lookupPlayerStateCallerOperation(
                operationId, "kit-package-id-collision").outcome())
                .isEqualTo(CallerOperationLookup.Outcome.OPERATION_ID_CONFLICT);
    }

    private KitPackageUnpackReceiptPrepareResult prepare(
            UUID operationId,
            UUID playerId,
            byte[] original,
            byte[] planned,
            Instant preparedAt
    ) {
        return repository.prepareKitPackageUnpackReceipt(
                operationId, playerId, original, planned, preparedAt);
    }

    private void reopenRepository() {
        repository.close();
        repository = new GuildRepository();
        repository.open(tempDir);
    }

    private Set<String> columns(Connection connection, String table) throws SQLException {
        Set<String> columns = new LinkedHashSet<>();
        try (Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery("PRAGMA table_info(" + table + ")")) {
            while (resultSet.next()) {
                columns.add(resultSet.getString("name"));
            }
        }
        return columns;
    }
}
