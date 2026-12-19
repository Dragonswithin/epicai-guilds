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
import java.util.EnumSet;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Proves every Kit-package receipt checkpoint on both sides of its commit.
 * Write and before-commit faults must roll back after reopen; after-commit
 * faults model a lost acknowledgement and must replay the one durable state.
 */
class GuildRepositoryKitPackageUnpackFaultMatrixTest {
    private static final Instant NOW = Instant.parse("2026-07-15T08:00:00Z");
    private static final byte[] ORIGINAL = {1, 2, 3, 4};
    private static final byte[] PLANNED = {5, 6, 7, 8};

    private static final Set<GuildRepository.KitPackageUnpackReceiptCheckpoint>
            PREPARE_CHECKPOINTS = EnumSet.of(
                    GuildRepository.KitPackageUnpackReceiptCheckpoint.AFTER_PREPARE_WRITE,
                    GuildRepository.KitPackageUnpackReceiptCheckpoint.BEFORE_PREPARE_COMMIT,
                    GuildRepository.KitPackageUnpackReceiptCheckpoint.AFTER_PREPARE_COMMIT
            );
    private static final Set<GuildRepository.KitPackageUnpackReceiptCheckpoint>
            APPLIED_CHECKPOINTS = EnumSet.of(
                    GuildRepository.KitPackageUnpackReceiptCheckpoint.AFTER_APPLIED_WRITE,
                    GuildRepository.KitPackageUnpackReceiptCheckpoint.BEFORE_APPLIED_COMMIT,
                    GuildRepository.KitPackageUnpackReceiptCheckpoint.AFTER_APPLIED_COMMIT
            );
    private static final Set<GuildRepository.KitPackageUnpackReceiptCheckpoint>
            SETTLED_CHECKPOINTS = EnumSet.of(
                    GuildRepository.KitPackageUnpackReceiptCheckpoint.AFTER_SETTLED_WRITE,
                    GuildRepository.KitPackageUnpackReceiptCheckpoint.BEFORE_SETTLE_COMMIT,
                    GuildRepository.KitPackageUnpackReceiptCheckpoint.AFTER_SETTLE_COMMIT
            );
    private static final Set<GuildRepository.KitPackageUnpackReceiptCheckpoint>
            CANCELLED_CHECKPOINTS = EnumSet.of(
                    GuildRepository.KitPackageUnpackReceiptCheckpoint.AFTER_CANCELLED_WRITE,
                    GuildRepository.KitPackageUnpackReceiptCheckpoint.BEFORE_CANCEL_COMMIT,
                    GuildRepository.KitPackageUnpackReceiptCheckpoint.AFTER_CANCEL_COMMIT
            );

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
    void faultMatrixNamesEveryCheckpointExactlyOnce() {
        EnumSet<GuildRepository.KitPackageUnpackReceiptCheckpoint> covered =
                EnumSet.noneOf(GuildRepository.KitPackageUnpackReceiptCheckpoint.class);
        assertThat(covered.addAll(PREPARE_CHECKPOINTS)).isTrue();
        assertThat(covered.addAll(APPLIED_CHECKPOINTS)).isTrue();
        assertThat(covered.addAll(SETTLED_CHECKPOINTS)).isTrue();
        assertThat(covered.addAll(CANCELLED_CHECKPOINTS)).isTrue();

        assertThat(covered)
                .containsExactlyInAnyOrder(
                        GuildRepository.KitPackageUnpackReceiptCheckpoint.values());
        assertThat(PREPARE_CHECKPOINTS).hasSize(3);
        assertThat(APPLIED_CHECKPOINTS).hasSize(3);
        assertThat(SETTLED_CHECKPOINTS).hasSize(3);
        assertThat(CANCELLED_CHECKPOINTS).hasSize(3);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(value = GuildRepository.KitPackageUnpackReceiptCheckpoint.class, names = {
            "AFTER_PREPARE_WRITE",
            "BEFORE_PREPARE_COMMIT",
            "AFTER_PREPARE_COMMIT"
    })
    void prepareFaultRollsBackOrReplaysOneDurableReservation(
            GuildRepository.KitPackageUnpackReceiptCheckpoint checkpoint
    ) throws Exception {
        UUID playerId = UUID.randomUUID();
        UUID operationId = UUID.randomUUID();
        inject(checkpoint);

        assertThatThrownBy(() -> prepare(operationId, playerId, NOW))
                .isInstanceOf(StorageException.class);

        reopenRepository();
        boolean committed = checkpoint
                == GuildRepository.KitPackageUnpackReceiptCheckpoint.AFTER_PREPARE_COMMIT;
        KitPackageUnpackReceipt receiptAfterReopen =
                repository.kitPackageUnpackReceipt(operationId);
        if (committed) {
            assertPrepared(receiptAfterReopen, operationId, playerId, NOW);
            assertThat(repository.activeKitPackageUnpackReceipt(playerId))
                    .isEqualTo(receiptAfterReopen);
            assertThat(receiptCount(operationId)).isEqualTo(1);
        } else {
            assertThat(receiptAfterReopen).isNull();
            assertThat(repository.activeKitPackageUnpackReceipt(playerId)).isNull();
            assertThat(receiptCount(operationId)).isZero();
        }

        Instant retryAt = NOW.plusSeconds(1);
        KitPackageUnpackReceiptPrepareResult retried = prepare(operationId, playerId, retryAt);
        assertThat(retried.outcome()).isEqualTo(committed
                ? KitPackageUnpackReceiptPrepareResult.Outcome.REPLAYED
                : KitPackageUnpackReceiptPrepareResult.Outcome.PREPARED);
        assertPrepared(
                retried.receipt(), operationId, playerId, committed ? NOW : retryAt);
        assertThat(receiptCount(operationId)).isEqualTo(1);
        assertThat(repository.activeKitPackageUnpackReceipt(playerId))
                .isEqualTo(retried.receipt());

        assertThat(prepare(operationId, playerId, retryAt.plusSeconds(1)).receipt())
                .isEqualTo(retried.receipt());
        assertThat(receiptCount(operationId)).isEqualTo(1);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(value = GuildRepository.KitPackageUnpackReceiptCheckpoint.class, names = {
            "AFTER_APPLIED_WRITE",
            "BEFORE_APPLIED_COMMIT",
            "AFTER_APPLIED_COMMIT"
    })
    void appliedFaultRollsBackOrReplaysOneDurableTransition(
            GuildRepository.KitPackageUnpackReceiptCheckpoint checkpoint
    ) throws Exception {
        UUID playerId = UUID.randomUUID();
        UUID operationId = UUID.randomUUID();
        prepare(operationId, playerId, NOW);
        Instant firstAppliedAt = NOW.plusSeconds(1);
        inject(checkpoint);

        assertThatThrownBy(() -> repository.markKitPackageUnpackReceiptApplied(
                operationId, firstAppliedAt)).isInstanceOf(StorageException.class);

        reopenRepository();
        boolean committed = checkpoint
                == GuildRepository.KitPackageUnpackReceiptCheckpoint.AFTER_APPLIED_COMMIT;
        KitPackageUnpackReceipt receiptAfterReopen =
                repository.kitPackageUnpackReceipt(operationId);
        assertThat(receiptAfterReopen.state()).isEqualTo(committed
                ? KitPackageUnpackReceipt.State.APPLIED
                : KitPackageUnpackReceipt.State.PREPARED);
        assertThat(receiptAfterReopen.appliedAt()).isEqualTo(committed ? firstAppliedAt : null);
        assertThat(repository.activeKitPackageUnpackReceipt(playerId))
                .isEqualTo(receiptAfterReopen);
        assertThat(receiptCount(operationId)).isEqualTo(1);

        Instant retryAt = NOW.plusSeconds(2);
        KitPackageUnpackReceipt retried = repository.markKitPackageUnpackReceiptApplied(
                operationId, retryAt);
        assertThat(retried.state()).isEqualTo(KitPackageUnpackReceipt.State.APPLIED);
        assertThat(retried.appliedAt()).isEqualTo(committed ? firstAppliedAt : retryAt);
        assertThat(repository.markKitPackageUnpackReceiptApplied(
                operationId, retryAt.plusSeconds(1))).isEqualTo(retried);
        assertThat(receiptCount(operationId)).isEqualTo(1);
        assertThat(repository.activeKitPackageUnpackReceipt(playerId)).isEqualTo(retried);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(value = GuildRepository.KitPackageUnpackReceiptCheckpoint.class, names = {
            "AFTER_SETTLED_WRITE",
            "BEFORE_SETTLE_COMMIT",
            "AFTER_SETTLE_COMMIT"
    })
    void settledFaultRollsBackOrReplaysOneTerminalOutcome(
            GuildRepository.KitPackageUnpackReceiptCheckpoint checkpoint
    ) throws Exception {
        UUID playerId = UUID.randomUUID();
        UUID operationId = UUID.randomUUID();
        prepare(operationId, playerId, NOW);
        repository.markKitPackageUnpackReceiptApplied(operationId, NOW.plusSeconds(1));
        Instant firstSettledAt = NOW.plusSeconds(2);
        inject(checkpoint);

        assertThatThrownBy(() -> repository.settleKitPackageUnpackReceipt(
                operationId, firstSettledAt)).isInstanceOf(StorageException.class);

        reopenRepository();
        boolean committed = checkpoint
                == GuildRepository.KitPackageUnpackReceiptCheckpoint.AFTER_SETTLE_COMMIT;
        KitPackageUnpackReceipt receiptAfterReopen =
                repository.kitPackageUnpackReceipt(operationId);
        assertThat(receiptAfterReopen.state()).isEqualTo(committed
                ? KitPackageUnpackReceipt.State.SETTLED
                : KitPackageUnpackReceipt.State.APPLIED);
        assertThat(receiptAfterReopen.settledAt()).isEqualTo(committed ? firstSettledAt : null);
        assertThat(repository.activeKitPackageUnpackReceipt(playerId))
                .isEqualTo(committed ? null : receiptAfterReopen);
        assertThat(receiptCount(operationId)).isEqualTo(1);

        Instant retryAt = NOW.plusSeconds(3);
        KitPackageUnpackReceipt retried = repository.settleKitPackageUnpackReceipt(
                operationId, retryAt);
        assertThat(retried.state()).isEqualTo(KitPackageUnpackReceipt.State.SETTLED);
        assertThat(retried.settledAt()).isEqualTo(committed ? firstSettledAt : retryAt);
        assertThat(repository.settleKitPackageUnpackReceipt(
                operationId, retryAt.plusSeconds(1))).isEqualTo(retried);
        assertThat(receiptCount(operationId)).isEqualTo(1);
        assertThat(repository.activeKitPackageUnpackReceipt(playerId)).isNull();

        assertThat(prepare(UUID.randomUUID(), playerId, NOW.plusSeconds(5)).outcome())
                .isEqualTo(KitPackageUnpackReceiptPrepareResult.Outcome.PREPARED);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(value = GuildRepository.KitPackageUnpackReceiptCheckpoint.class, names = {
            "AFTER_CANCELLED_WRITE",
            "BEFORE_CANCEL_COMMIT",
            "AFTER_CANCEL_COMMIT"
    })
    void cancelledFaultRollsBackOrReplaysOneTerminalOutcome(
            GuildRepository.KitPackageUnpackReceiptCheckpoint checkpoint
    ) throws Exception {
        UUID playerId = UUID.randomUUID();
        UUID operationId = UUID.randomUUID();
        prepare(operationId, playerId, NOW);
        Instant firstCancelledAt = NOW.plusSeconds(1);
        inject(checkpoint);

        assertThatThrownBy(() -> repository.cancelKitPackageUnpackReceipt(
                operationId, firstCancelledAt)).isInstanceOf(StorageException.class);

        reopenRepository();
        boolean committed = checkpoint
                == GuildRepository.KitPackageUnpackReceiptCheckpoint.AFTER_CANCEL_COMMIT;
        KitPackageUnpackReceipt receiptAfterReopen =
                repository.kitPackageUnpackReceipt(operationId);
        assertThat(receiptAfterReopen.state()).isEqualTo(committed
                ? KitPackageUnpackReceipt.State.CANCELLED
                : KitPackageUnpackReceipt.State.PREPARED);
        assertThat(receiptAfterReopen.cancelledAt()).isEqualTo(
                committed ? firstCancelledAt : null);
        assertThat(repository.activeKitPackageUnpackReceipt(playerId))
                .isEqualTo(committed ? null : receiptAfterReopen);
        assertThat(receiptCount(operationId)).isEqualTo(1);

        Instant retryAt = NOW.plusSeconds(2);
        KitPackageUnpackReceipt retried = repository.cancelKitPackageUnpackReceipt(
                operationId, retryAt);
        assertThat(retried.state()).isEqualTo(KitPackageUnpackReceipt.State.CANCELLED);
        assertThat(retried.cancelledAt()).isEqualTo(committed ? firstCancelledAt : retryAt);
        assertThat(repository.cancelKitPackageUnpackReceipt(
                operationId, retryAt.plusSeconds(1))).isEqualTo(retried);
        assertThat(receiptCount(operationId)).isEqualTo(1);
        assertThat(repository.activeKitPackageUnpackReceipt(playerId)).isNull();

        assertThat(prepare(UUID.randomUUID(), playerId, NOW.plusSeconds(4)).outcome())
                .isEqualTo(KitPackageUnpackReceiptPrepareResult.Outcome.PREPARED);
    }

    private KitPackageUnpackReceiptPrepareResult prepare(
            UUID operationId,
            UUID playerId,
            Instant preparedAt
    ) {
        return repository.prepareKitPackageUnpackReceipt(
                operationId, playerId, ORIGINAL, PLANNED, preparedAt);
    }

    private void assertPrepared(
            KitPackageUnpackReceipt receipt,
            UUID operationId,
            UUID playerId,
            Instant preparedAt
    ) {
        assertThat(receipt.operationId()).isEqualTo(operationId);
        assertThat(receipt.playerId()).isEqualTo(playerId);
        assertThat(receipt.state()).isEqualTo(KitPackageUnpackReceipt.State.PREPARED);
        assertThat(receipt.originalSnapshot()).containsExactly(ORIGINAL);
        assertThat(receipt.plannedSnapshot()).containsExactly(PLANNED);
        assertThat(receipt.preparedAt()).isEqualTo(preparedAt);
        assertThat(receipt.appliedAt()).isNull();
        assertThat(receipt.settledAt()).isNull();
        assertThat(receipt.cancelledAt()).isNull();
    }

    private void inject(GuildRepository.KitPackageUnpackReceiptCheckpoint checkpoint) {
        repository.setKitPackageUnpackReceiptFaultInjector(candidate -> {
            if (candidate == checkpoint) {
                throw new SQLException("injected " + checkpoint);
            }
        });
    }

    private void reopenRepository() {
        repository.close();
        repository = new GuildRepository();
        repository.open(tempDir);
    }

    private int receiptCount(UUID operationId) throws SQLException {
        File database = new File(tempDir, "guilds.db");
        try (Connection connection = DriverManager.getConnection(
                "jdbc:sqlite:" + database.getAbsolutePath());
             PreparedStatement statement = connection.prepareStatement("""
                     SELECT COUNT(*)
                     FROM kit_package_unpack_receipts
                     WHERE operation_id = ?
                     """)) {
            statement.setString(1, operationId.toString());
            try (ResultSet resultSet = statement.executeQuery()) {
                assertThat(resultSet.next()).isTrue();
                return resultSet.getInt(1);
            }
        }
    }
}
