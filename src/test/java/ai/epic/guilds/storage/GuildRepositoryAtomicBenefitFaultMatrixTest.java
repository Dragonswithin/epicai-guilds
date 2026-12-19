package ai.epic.guilds.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ai.epic.guilds.domain.ItemAmount;
import ai.epic.guilds.domain.PotionStockEntry;
import java.io.File;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.bukkit.Material;
import org.bukkit.potion.PotionType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Proves every durable Atomic-benefit checkpoint on both sides of its commit.
 * Pre-commit faults must roll back completely; post-commit lost acknowledgements
 * must replay the one durable result without repeating stock or use mutations.
 */
class GuildRepositoryAtomicBenefitFaultMatrixTest {
    private static final Instant NOW = Instant.parse("2026-07-13T20:00:00Z");
    private static final byte[] PAYLOAD = {1, 2, 3, 4};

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

    @ParameterizedTest
    @EnumSource(value = GuildRepository.AtomicBenefitCheckpoint.class, names = {
            "AFTER_PREPARE_HEADER",
            "AFTER_SHOP_STOCK_RESERVATION",
            "BEFORE_PREPARE_COMMIT",
            "AFTER_PREPARE_COMMIT"
    })
    void prepareFaultsRollbackOrReplayOneReservedReceipt(
            GuildRepository.AtomicBenefitCheckpoint checkpoint
    ) {
        UUID playerId = member();
        UUID operationId = UUID.randomUUID();
        repository.addGuildStock(
                "miner", List.of(new ItemAmount(Material.OAK_LOG, 5)), NOW.minusSeconds(1));
        inject(checkpoint);

        assertThatThrownBy(() -> repository.prepareShopMaterialPurchaseReceipt(
                operationId,
                playerId,
                "miner",
                Material.OAK_LOG,
                5,
                2,
                Material.DIAMOND,
                1,
                PAYLOAD,
                NOW
        )).isInstanceOf(StorageException.class);

        boolean committed = checkpoint == GuildRepository.AtomicBenefitCheckpoint.AFTER_PREPARE_COMMIT;
        AtomicBenefitReceipt receiptAfterFault = repository.atomicBenefitReceipt(operationId);
        if (committed) {
            assertThat(receiptAfterFault.state()).isEqualTo(AtomicBenefitReceipt.State.PREPARED);
        } else {
            assertThat(receiptAfterFault).isNull();
        }
        assertThat(repository.guildStock("miner"))
                .containsEntry(Material.OAK_LOG, committed ? 3 : 5);

        clearFault();
        AtomicBenefitReceiptPrepareResult replay = repository.prepareShopMaterialPurchaseReceipt(
                operationId,
                playerId,
                "miner",
                Material.OAK_LOG,
                5,
                2,
                Material.DIAMOND,
                1,
                PAYLOAD,
                NOW
        );
        assertThat(replay.outcome()).isEqualTo(committed
                ? AtomicBenefitReceiptPrepareResult.Outcome.REPLAYED
                : AtomicBenefitReceiptPrepareResult.Outcome.PREPARED);
        assertThat(repository.guildStock("miner")).containsEntry(Material.OAK_LOG, 3);
    }

    @ParameterizedTest
    @EnumSource(value = GuildRepository.AtomicBenefitCheckpoint.class, names = {
            "AFTER_APPLYING_STATE_WRITE",
            "BEFORE_APPLYING_COMMIT",
            "AFTER_APPLYING_COMMIT"
    })
    void applyingFaultsRollbackOrReplayOneTransition(
            GuildRepository.AtomicBenefitCheckpoint checkpoint
    ) {
        UUID operationId = preparedKit(member());
        inject(checkpoint);

        assertThatThrownBy(() -> repository.markAtomicBenefitReceiptApplying(
                operationId, NOW.plusSeconds(1))).isInstanceOf(StorageException.class);

        AtomicBenefitReceipt.State expected = checkpoint
                == GuildRepository.AtomicBenefitCheckpoint.AFTER_APPLYING_COMMIT
                ? AtomicBenefitReceipt.State.APPLYING
                : AtomicBenefitReceipt.State.PREPARED;
        assertThat(repository.atomicBenefitReceipt(operationId).state()).isEqualTo(expected);
        clearFault();
        assertThat(repository.markAtomicBenefitReceiptApplying(
                operationId, NOW.plusSeconds(1)).state()).isEqualTo(AtomicBenefitReceipt.State.APPLYING);
    }

    @ParameterizedTest
    @EnumSource(value = GuildRepository.AtomicBenefitCheckpoint.class, names = {
            "AFTER_APPLIED_STATE_WRITE",
            "BEFORE_APPLIED_COMMIT",
            "AFTER_APPLIED_COMMIT"
    })
    void appliedFaultsRollbackOrReplayOneTransition(
            GuildRepository.AtomicBenefitCheckpoint checkpoint
    ) {
        UUID operationId = preparedKit(member());
        repository.markAtomicBenefitReceiptApplying(operationId, NOW.plusSeconds(1));
        inject(checkpoint);

        assertThatThrownBy(() -> repository.markAtomicBenefitReceiptApplied(
                operationId, NOW.plusSeconds(2))).isInstanceOf(StorageException.class);

        AtomicBenefitReceipt.State expected = checkpoint
                == GuildRepository.AtomicBenefitCheckpoint.AFTER_APPLIED_COMMIT
                ? AtomicBenefitReceipt.State.APPLIED
                : AtomicBenefitReceipt.State.APPLYING;
        assertThat(repository.atomicBenefitReceipt(operationId).state()).isEqualTo(expected);
        clearFault();
        assertThat(repository.markAtomicBenefitReceiptApplied(
                operationId, NOW.plusSeconds(2)).state()).isEqualTo(AtomicBenefitReceipt.State.APPLIED);
    }

    @ParameterizedTest
    @EnumSource(value = GuildRepository.AtomicBenefitCheckpoint.class, names = {
            "AFTER_PLAYER_DATA_AMBIGUOUS_WRITE",
            "BEFORE_PLAYER_DATA_AMBIGUOUS_COMMIT",
            "AFTER_PLAYER_DATA_AMBIGUOUS_COMMIT"
    })
    void playerDataAmbiguityFaultsRollbackOrReplayOneDurableFlag(
            GuildRepository.AtomicBenefitCheckpoint checkpoint
    ) {
        UUID operationId = appliedKit(member());
        inject(checkpoint);

        assertThatThrownBy(() -> repository.markAtomicBenefitPlayerDataAmbiguous(operationId))
                .isInstanceOf(StorageException.class);

        boolean committed = checkpoint
                == GuildRepository.AtomicBenefitCheckpoint.AFTER_PLAYER_DATA_AMBIGUOUS_COMMIT;
        assertThat(repository.atomicBenefitReceipt(operationId).playerDataAmbiguous())
                .isEqualTo(committed);
        clearFault();
        assertThat(repository.markAtomicBenefitPlayerDataAmbiguous(operationId)
                .playerDataAmbiguous()).isTrue();
    }

    @ParameterizedTest
    @EnumSource(value = GuildRepository.AtomicBenefitCheckpoint.class, names = {
            "AFTER_PLAYER_DATA_CONFIRMED_WRITE",
            "BEFORE_PLAYER_DATA_CONFIRMED_COMMIT",
            "AFTER_PLAYER_DATA_CONFIRMED_COMMIT"
    })
    void playerDataConfirmationFaultsRollbackOrReplayOneDurableFlag(
            GuildRepository.AtomicBenefitCheckpoint checkpoint
    ) {
        UUID operationId = appliedKit(member());
        repository.markAtomicBenefitPlayerDataAmbiguous(operationId);
        inject(checkpoint);

        assertThatThrownBy(() -> repository.confirmAtomicBenefitPlayerDataPersisted(operationId))
                .isInstanceOf(StorageException.class);

        boolean committed = checkpoint
                == GuildRepository.AtomicBenefitCheckpoint.AFTER_PLAYER_DATA_CONFIRMED_COMMIT;
        assertThat(repository.atomicBenefitReceipt(operationId).playerDataAmbiguous())
                .isEqualTo(!committed);
        clearFault();
        assertThat(repository.confirmAtomicBenefitPlayerDataPersisted(operationId)
                .playerDataAmbiguous()).isFalse();
    }

    @ParameterizedTest
    @EnumSource(value = GuildRepository.AtomicBenefitCheckpoint.class, names = {
            "AFTER_BENEFIT_RESULT_WRITE",
            "AFTER_COMMITTED_STATE_WRITE",
            "BEFORE_BENEFIT_COMMIT",
            "AFTER_BENEFIT_COMMIT"
    })
    void benefitCommitFaultsRollbackOrReplayOneUse(
            GuildRepository.AtomicBenefitCheckpoint checkpoint
    ) {
        UUID playerId = member();
        UUID operationId = UUID.randomUUID();
        repository.prepareBoostUseReceipt(
                operationId,
                playerId,
                "miner",
                "haste",
                1,
                LocalDate.parse("2026-07-13"),
                2,
                PAYLOAD,
                NOW
        );
        repository.markAtomicBenefitReceiptApplying(operationId, NOW.plusSeconds(1));
        repository.markAtomicBenefitReceiptApplied(operationId, NOW.plusSeconds(2));
        inject(checkpoint);

        assertThatThrownBy(() -> repository.commitAtomicBenefitReceipt(
                operationId, NOW.plusSeconds(3))).isInstanceOf(StorageException.class);

        boolean committed = checkpoint == GuildRepository.AtomicBenefitCheckpoint.AFTER_BENEFIT_COMMIT;
        assertThat(repository.atomicBenefitReceipt(operationId).state()).isEqualTo(committed
                ? AtomicBenefitReceipt.State.COMMITTED
                : AtomicBenefitReceipt.State.APPLIED);
        if (committed) {
            assertThat(repository.boostUses(playerId, "miner", LocalDate.parse("2026-07-13")))
                    .containsEntry("haste", 1);
        } else {
            assertThat(repository.boostUses(playerId, "miner", LocalDate.parse("2026-07-13")))
                    .doesNotContainKey("haste");
        }

        clearFault();
        AtomicBenefitReceiptCommitResult replay = repository.commitAtomicBenefitReceipt(
                operationId, NOW.plusSeconds(3));
        assertThat(replay.outcome()).isEqualTo(committed
                ? AtomicBenefitReceiptCommitResult.Outcome.REPLAYED
                : AtomicBenefitReceiptCommitResult.Outcome.COMMITTED);
        assertThat(repository.boostUses(playerId, "miner", LocalDate.parse("2026-07-13")))
                .containsEntry("haste", 1);
    }

    @ParameterizedTest
    @EnumSource(value = GuildRepository.AtomicBenefitCheckpoint.class, names = {
            "AFTER_RECOVERING_STATE_WRITE",
            "BEFORE_RECOVERING_COMMIT",
            "AFTER_RECOVERING_COMMIT"
    })
    void recoveringFaultsRollbackOrReplayOneTransition(
            GuildRepository.AtomicBenefitCheckpoint checkpoint
    ) {
        UUID operationId = appliedKit(member());
        inject(checkpoint);

        assertThatThrownBy(() -> repository.markAtomicBenefitReceiptRecovering(
                operationId, NOW.plusSeconds(3))).isInstanceOf(StorageException.class);

        AtomicBenefitReceipt.State expected = checkpoint
                == GuildRepository.AtomicBenefitCheckpoint.AFTER_RECOVERING_COMMIT
                ? AtomicBenefitReceipt.State.RECOVERING
                : AtomicBenefitReceipt.State.APPLIED;
        assertThat(repository.atomicBenefitReceipt(operationId).state()).isEqualTo(expected);
        clearFault();
        assertThat(repository.markAtomicBenefitReceiptRecovering(
                operationId, NOW.plusSeconds(3)).state()).isEqualTo(AtomicBenefitReceipt.State.RECOVERING);
    }

    @ParameterizedTest
    @EnumSource(value = GuildRepository.AtomicBenefitCheckpoint.class, names = {
            "AFTER_RECOVERY_RESUME_STATE_WRITE",
            "BEFORE_RECOVERY_RESUME_COMMIT",
            "AFTER_RECOVERY_RESUME_COMMIT"
    })
    void recoveryResumeFaultsRollbackOrReplayOneTransition(
            GuildRepository.AtomicBenefitCheckpoint checkpoint
    ) {
        UUID operationId = appliedKit(member());
        repository.markAtomicBenefitReceiptRecovering(operationId, NOW.plusSeconds(3));
        inject(checkpoint);

        assertThatThrownBy(() -> repository.completeAtomicBenefitRecovery(
                operationId, NOW.plusSeconds(4))).isInstanceOf(StorageException.class);

        AtomicBenefitReceipt.State expected = checkpoint
                == GuildRepository.AtomicBenefitCheckpoint.AFTER_RECOVERY_RESUME_COMMIT
                ? AtomicBenefitReceipt.State.APPLIED
                : AtomicBenefitReceipt.State.RECOVERING;
        assertThat(repository.atomicBenefitReceipt(operationId).state()).isEqualTo(expected);
        clearFault();
        assertThat(repository.completeAtomicBenefitRecovery(
                operationId, NOW.plusSeconds(4)).state()).isEqualTo(AtomicBenefitReceipt.State.APPLIED);
    }

    @ParameterizedTest
    @EnumSource(value = GuildRepository.AtomicBenefitCheckpoint.class, names = {
            "AFTER_CANCEL_STOCK_RESTORE",
            "AFTER_CANCEL_STATE_WRITE",
            "BEFORE_CANCEL_COMMIT",
            "AFTER_CANCEL_COMMIT"
    })
    void cancellationFaultsRollbackOrReplayOneStockRestore(
            GuildRepository.AtomicBenefitCheckpoint checkpoint
    ) {
        UUID playerId = member();
        UUID operationId = UUID.randomUUID();
        repository.addGuildStock(
                "miner", List.of(new ItemAmount(Material.OAK_LOG, 5)), NOW.minusSeconds(1));
        repository.prepareShopMaterialPurchaseReceipt(
                operationId,
                playerId,
                "miner",
                Material.OAK_LOG,
                5,
                2,
                Material.DIAMOND,
                1,
                PAYLOAD,
                NOW
        );
        inject(checkpoint);

        assertThatThrownBy(() -> repository.cancelAtomicBenefitReceipt(
                operationId, NOW.plusSeconds(1))).isInstanceOf(StorageException.class);

        boolean committed = checkpoint == GuildRepository.AtomicBenefitCheckpoint.AFTER_CANCEL_COMMIT;
        assertThat(repository.atomicBenefitReceipt(operationId).state()).isEqualTo(committed
                ? AtomicBenefitReceipt.State.CANCELLED
                : AtomicBenefitReceipt.State.PREPARED);
        assertThat(repository.guildStock("miner"))
                .containsEntry(Material.OAK_LOG, committed ? 5 : 3);
        clearFault();
        assertThat(repository.cancelAtomicBenefitReceipt(
                operationId, NOW.plusSeconds(1)).state()).isEqualTo(AtomicBenefitReceipt.State.CANCELLED);
        assertThat(repository.guildStock("miner")).containsEntry(Material.OAK_LOG, 5);
    }

    @ParameterizedTest
    @EnumSource(value = GuildRepository.AtomicBenefitCheckpoint.class, names = {
            "AFTER_SETTLED_STATE_WRITE",
            "BEFORE_SETTLE_COMMIT",
            "AFTER_SETTLE_COMMIT"
    })
    void settlementFaultsRollbackOrReplayOneTransition(
            GuildRepository.AtomicBenefitCheckpoint checkpoint
    ) {
        UUID operationId = appliedKit(member());
        repository.commitAtomicBenefitReceipt(operationId, NOW.plusSeconds(3));
        inject(checkpoint);

        assertThatThrownBy(() -> repository.settleAtomicBenefitReceipt(
                operationId, NOW.plusSeconds(4))).isInstanceOf(StorageException.class);

        AtomicBenefitReceipt.State expected = checkpoint
                == GuildRepository.AtomicBenefitCheckpoint.AFTER_SETTLE_COMMIT
                ? AtomicBenefitReceipt.State.SETTLED
                : AtomicBenefitReceipt.State.COMMITTED;
        assertThat(repository.atomicBenefitReceipt(operationId).state()).isEqualTo(expected);
        clearFault();
        assertThat(repository.settleAtomicBenefitReceipt(
                operationId, NOW.plusSeconds(4)).state()).isEqualTo(AtomicBenefitReceipt.State.SETTLED);
    }

    @ParameterizedTest
    @EnumSource(value = GuildRepository.AtomicBenefitCheckpoint.class, names = {
            "AFTER_STOCK_BATCH_MATERIALS",
            "AFTER_STOCK_BATCH_POTIONS",
            "BEFORE_STOCK_BATCH_COMMIT",
            "AFTER_STOCK_BATCH_COMMIT"
    })
    void trustedStockFaultsRollbackOrReplayOneRetainedBatch(
            GuildRepository.AtomicBenefitCheckpoint checkpoint
    ) {
        UUID operationId = UUID.randomUUID();
        TrustedShopStockMutation mutation = new TrustedShopStockMutation(
                operationId,
                "caller-fingerprint",
                GuildRepository.ShopStockBatchAction.ADD,
                "miner",
                List.of(new ItemAmount(Material.OAK_LOG, 2)),
                List.of(new PotionStockEntry(Material.POTION, PotionType.HEALING, 3)),
                NOW
        );
        inject(checkpoint);

        assertThatThrownBy(() -> repository.mutateGuildShopStock(mutation))
                .isInstanceOf(StorageException.class);

        boolean committed = checkpoint == GuildRepository.AtomicBenefitCheckpoint.AFTER_STOCK_BATCH_COMMIT;
        if (committed) {
            assertThat(repository.guildStock("miner")).containsEntry(Material.OAK_LOG, 2);
            assertThat(repository.guildPotionStock("miner"))
                    .containsExactly(new PotionStockEntry(Material.POTION, PotionType.HEALING, 3));
        } else {
            assertThat(repository.guildStock("miner")).isEmpty();
            assertThat(repository.guildPotionStock("miner")).isEmpty();
        }

        clearFault();
        TrustedShopStockMutationResult replay = repository.mutateGuildShopStock(mutation);
        assertThat(replay.outcome()).isEqualTo(committed
                ? TrustedShopStockMutationResult.Outcome.REPLAYED
                : TrustedShopStockMutationResult.Outcome.APPLIED);
        assertThat(repository.guildStock("miner")).containsEntry(Material.OAK_LOG, 2);
        assertThat(repository.guildPotionStock("miner"))
                .containsExactly(new PotionStockEntry(Material.POTION, PotionType.HEALING, 3));
    }

    private UUID member() {
        UUID playerId = UUID.randomUUID();
        repository.joinGuild(playerId, "Sam", "miner", NOW.minusSeconds(60));
        repository.setProgress(playerId, 0, 3, NOW.minusSeconds(30));
        return playerId;
    }

    private UUID preparedKit(UUID playerId) {
        UUID operationId = UUID.randomUUID();
        repository.prepareKitClaimReceipt(
                operationId, playerId, "miner", "starter", 2, 3_600L, PAYLOAD, NOW);
        return operationId;
    }

    private UUID appliedKit(UUID playerId) {
        UUID operationId = preparedKit(playerId);
        repository.markAtomicBenefitReceiptApplying(operationId, NOW.plusSeconds(1));
        repository.markAtomicBenefitReceiptApplied(operationId, NOW.plusSeconds(2));
        return operationId;
    }

    private void inject(GuildRepository.AtomicBenefitCheckpoint checkpoint) {
        repository.setAtomicBenefitFaultInjector(observed -> {
            if (observed == checkpoint) {
                throw new SQLException("injected " + checkpoint);
            }
        });
    }

    private void clearFault() {
        repository.setAtomicBenefitFaultInjector(null);
    }
}
