package ai.epic.guilds.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ai.epic.guilds.domain.AssignmentItemAmount;
import ai.epic.guilds.domain.GuildShopListings;
import ai.epic.guilds.domain.ItemAmount;
import ai.epic.guilds.domain.PotionStockEntry;
import java.io.File;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.bukkit.Material;
import org.bukkit.potion.PotionType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Covers the receipts of Kit claims, Boost uses and Guild Shop purchases in a real {@code guilds.db}:
 * what each step from preparing to settling stores and reserves, that a repeated, failed or
 * interrupted step leaves one result, also after the database was opened again, and what an unsettled
 * receipt holds back, such as another change of the player or clearing the Guild Shops.
 * {@link GuildRepositoryAtomicBenefitFaultMatrixTest} fails every checkpoint in turn.
 */
class GuildRepositoryAtomicBenefitTest {
    private static final Instant NOW = Instant.parse("2026-07-13T20:00:00Z");
    private static final LocalDate TODAY = LocalDate.parse("2026-07-13");
    private static final byte[] KIT_PAYLOAD = {1, 2, 3, 4};
    private static final byte[] BOOST_PAYLOAD = {5, 6, 7, 8};
    private static final byte[] SHOP_PAYLOAD = {9, 10, 11, 12};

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
    void kitPrepareIsIdempotentAndCommitConsumesCooldownOnlyAfterApplied() {
        UUID playerId = member("miner", 3);
        UUID operationId = UUID.randomUUID();

        AtomicBenefitReceiptPrepareResult prepared = repository.prepareKitClaimReceipt(
                operationId, playerId, "miner", "starter", 2, 3_600L, KIT_PAYLOAD, NOW);
        AtomicBenefitReceiptPrepareResult replayed = repository.prepareKitClaimReceipt(
                operationId, playerId, "miner", "starter", 2, 3_600L, KIT_PAYLOAD, NOW.plusSeconds(30));
        AtomicBenefitReceiptPrepareResult conflict = repository.prepareKitClaimReceipt(
                operationId, playerId, "miner", "starter", 2, 3_600L,
                new byte[] {1, 2, 3, 99}, NOW.plusSeconds(30));

        assertThat(prepared.outcome()).isEqualTo(AtomicBenefitReceiptPrepareResult.Outcome.PREPARED);
        assertThat(prepared.receipt().playerSequence()).isEqualTo(1L);
        assertThat(prepared.receipt().preparedAt()).isEqualTo(NOW);
        assertThat(replayed.outcome()).isEqualTo(AtomicBenefitReceiptPrepareResult.Outcome.REPLAYED);
        assertThat(replayed.receipt().preparedAt()).isEqualTo(NOW);
        assertThat(conflict.outcome())
                .isEqualTo(AtomicBenefitReceiptPrepareResult.Outcome.OPERATION_ID_CONFLICT);
        assertThat(repository.kitLastClaimed(playerId, "miner", "starter")).isNull();

        repository.markAtomicBenefitReceiptApplying(operationId, NOW.plusSeconds(1));
        repository.markAtomicBenefitReceiptApplied(operationId, NOW.plusSeconds(2));
        assertThat(repository.kitLastClaimed(playerId, "miner", "starter")).isNull();

        AtomicBenefitReceiptCommitResult committed = repository.commitAtomicBenefitReceipt(
                operationId, NOW.plusSeconds(3));
        AtomicBenefitReceiptCommitResult commitReplay = repository.commitAtomicBenefitReceipt(
                operationId, NOW.plusSeconds(4));

        assertThat(committed.outcome()).isEqualTo(AtomicBenefitReceiptCommitResult.Outcome.COMMITTED);
        assertThat(committed.receipt().state()).isEqualTo(AtomicBenefitReceipt.State.COMMITTED);
        assertThat(committed.receipt().resultCount()).isEqualTo(1);
        assertThat(commitReplay.outcome()).isEqualTo(AtomicBenefitReceiptCommitResult.Outcome.REPLAYED);
        assertThat(repository.kitLastClaimed(playerId, "miner", "starter"))
                .isEqualTo(NOW.plusSeconds(3));
        assertThat(repository.activeAtomicBenefitReceipt(playerId)).isNull();
        assertThat(repository.unsettledAtomicBenefitReceipts(playerId)).hasSize(1);

        AtomicBenefitReceiptPrepareResult stillCoolingDown = repository.prepareKitClaimReceipt(
                UUID.randomUUID(), playerId, "miner", "starter", 2, 3_600L,
                KIT_PAYLOAD, NOW.plusSeconds(10));
        assertThat(stillCoolingDown.outcome())
                .isEqualTo(AtomicBenefitReceiptPrepareResult.Outcome.PRECONDITION_FAILED);

        AtomicBenefitReceipt settled = repository.settleAtomicBenefitReceipt(
                operationId, NOW.plusSeconds(5));
        assertThat(settled.state()).isEqualTo(AtomicBenefitReceipt.State.SETTLED);
        assertThat(repository.unsettledAtomicBenefitReceipts(playerId)).isEmpty();
        assertThat(repository.atomicBenefitReceiptWatermark(playerId)).isEqualTo(1L);

    }

    @Test
    void ambiguousPlayerDataSurvivesReopenAndBlocksCommitUntilConfirmed() {
        UUID playerId = member("miner", 3);
        UUID operationId = UUID.randomUUID();
        repository.prepareKitClaimReceipt(
                operationId, playerId, "miner", "starter", 2, 3_600L, KIT_PAYLOAD, NOW);
        repository.markAtomicBenefitReceiptApplying(operationId, NOW.plusSeconds(1));
        repository.markAtomicBenefitReceiptApplied(operationId, NOW.plusSeconds(2));

        AtomicBenefitReceipt ambiguous =
                repository.markAtomicBenefitPlayerDataAmbiguous(operationId);
        assertThat(ambiguous.playerDataAmbiguous()).isTrue();
        assertThat(repository.commitAtomicBenefitReceipt(
                operationId, NOW.plusSeconds(3)).outcome())
                .isEqualTo(AtomicBenefitReceiptCommitResult.Outcome.PRECONDITION_FAILED);
        assertThat(repository.kitLastClaimed(playerId, "miner", "starter")).isNull();

        repository.close();
        repository = new GuildRepository();
        repository.open(tempDir);

        assertThat(repository.atomicBenefitReceipt(operationId).playerDataAmbiguous()).isTrue();
        AtomicBenefitReceipt confirmed =
                repository.confirmAtomicBenefitPlayerDataPersisted(operationId);
        assertThat(confirmed.playerDataAmbiguous()).isFalse();
        assertThat(repository.commitAtomicBenefitReceipt(
                operationId, NOW.plusSeconds(4)).outcome())
                .isEqualTo(AtomicBenefitReceiptCommitResult.Outcome.COMMITTED);
    }

    @Test
    void committedAmbiguitySurvivesRecoveryAndReservesEveryPlayerMutation() {
        UUID playerId = member("miner", 3);
        UUID operationId = UUID.randomUUID();
        repository.prepareKitClaimReceipt(
                operationId, playerId, "miner", "starter", 2, 3_600L, KIT_PAYLOAD, NOW);
        repository.markAtomicBenefitReceiptApplying(operationId, NOW.plusSeconds(1));
        repository.markAtomicBenefitReceiptApplied(operationId, NOW.plusSeconds(2));
        repository.commitAtomicBenefitReceipt(operationId, NOW.plusSeconds(3));
        repository.markAtomicBenefitPlayerDataAmbiguous(operationId);

        assertThat(repository.commitAtomicBenefitReceipt(
                operationId, NOW.plusSeconds(4)).outcome())
                .isEqualTo(AtomicBenefitReceiptCommitResult.Outcome.PRECONDITION_FAILED);
        assertThat(repository.activeAtomicBenefitReceipt(playerId).operationId())
                .isEqualTo(operationId);
        assertThat(repository.prepareBoostUseReceipt(
                UUID.randomUUID(), playerId, "miner", "haste", 1, TODAY, 2,
                BOOST_PAYLOAD, NOW.plusSeconds(4)).outcome())
                .isEqualTo(AtomicBenefitReceiptPrepareResult.Outcome.PLAYER_HAS_ACTIVE);
        assertThatThrownBy(() -> repository.setProgress(
                playerId, 50, 3, NOW.plusSeconds(4)))
                .isInstanceOf(StorageException.class);

        AtomicBenefitReceipt recovering = repository.markAtomicBenefitReceiptRecovering(
                operationId, NOW.plusSeconds(5));
        assertThat(recovering.state()).isEqualTo(AtomicBenefitReceipt.State.RECOVERING);
        assertThat(recovering.resultCount()).isEqualTo(1);
        assertThat(recovering.playerDataAmbiguous()).isTrue();

        AtomicBenefitReceipt aborted = repository.abortAtomicBenefitRecovery(operationId);
        assertThat(aborted.state()).isEqualTo(AtomicBenefitReceipt.State.COMMITTED);
        assertThat(aborted.resultCount()).isEqualTo(1);
        assertThat(aborted.playerDataAmbiguous()).isTrue();
        assertThat(repository.activeAtomicBenefitReceipt(playerId).operationId())
                .isEqualTo(operationId);
        assertThat(repository.commitAtomicBenefitReceipt(
                operationId, NOW.plusSeconds(6)).outcome())
                .isEqualTo(AtomicBenefitReceiptCommitResult.Outcome.PRECONDITION_FAILED);

        repository.confirmAtomicBenefitPlayerDataPersisted(operationId);
        assertThat(repository.activeAtomicBenefitReceipt(playerId)).isNull();
        assertThat(repository.commitAtomicBenefitReceipt(
                operationId, NOW.plusSeconds(7)).outcome())
                .isEqualTo(AtomicBenefitReceiptCommitResult.Outcome.REPLAYED);
    }

    @Test
    void abortRecoveryRestoresUncommittedAppliedState() {
        UUID playerId = member("miner", 3);
        UUID operationId = UUID.randomUUID();
        repository.prepareKitClaimReceipt(
                operationId, playerId, "miner", "starter", 2, 3_600L, KIT_PAYLOAD, NOW);
        repository.markAtomicBenefitReceiptApplying(operationId, NOW.plusSeconds(1));
        AtomicBenefitReceipt applied = repository.markAtomicBenefitReceiptApplied(
                operationId, NOW.plusSeconds(2));
        repository.markAtomicBenefitReceiptRecovering(operationId, NOW.plusSeconds(3));

        AtomicBenefitReceipt aborted = repository.abortAtomicBenefitRecovery(operationId);

        assertThat(aborted.state()).isEqualTo(AtomicBenefitReceipt.State.APPLIED);
        assertThat(aborted.appliedAt()).isEqualTo(applied.appliedAt());
        assertThat(aborted.recoveringAt()).isNull();
        assertThat(aborted.committedAt()).isNull();
        assertThat(aborted.resultCount()).isNull();
    }

    @Test
    void applyingShopReceiptCanCancelAndRestoreItsReservation() {
        UUID playerId = member("miner", 1);
        UUID operationId = UUID.randomUUID();
        repository.addGuildStock(
                "miner", List.of(new ItemAmount(Material.DIAMOND, 5)), NOW.minusSeconds(1));
        repository.prepareShopMaterialPurchaseReceipt(
                operationId, playerId, "miner", Material.DIAMOND, 5, 2,
                Material.EMERALD, 3, SHOP_PAYLOAD, NOW);
        repository.markAtomicBenefitReceiptApplying(operationId, NOW.plusSeconds(1));

        AtomicBenefitReceipt cancelled = repository.cancelAtomicBenefitReceipt(
                operationId, NOW.plusSeconds(2));

        assertThat(cancelled.state()).isEqualTo(AtomicBenefitReceipt.State.CANCELLED);
        assertThat(cancelled.applyingAt()).isEqualTo(NOW.plusSeconds(1));
        assertThat(cancelled.appliedAt()).isNull();
        assertThat(repository.guildStock("miner")).containsEntry(Material.DIAMOND, 5);
        assertThat(repository.activeAtomicBenefitReceipt(playerId)).isNull();
    }

    @Test
    void boostFinalizeFaultRollsBackUseAndLostAcknowledgementReplaysExactlyOnce() {
        UUID playerId = member("miner", 4);
        UUID operationId = UUID.randomUUID();
        repository.prepareBoostUseReceipt(
                operationId, playerId, "miner", "haste", 3, TODAY, 2, BOOST_PAYLOAD, NOW);
        repository.markAtomicBenefitReceiptApplying(operationId, NOW.plusSeconds(1));
        repository.markAtomicBenefitReceiptApplied(operationId, NOW.plusSeconds(2));

        repository.setAtomicBenefitFaultInjector(checkpoint -> {
            if (checkpoint == GuildRepository.AtomicBenefitCheckpoint.AFTER_BENEFIT_RESULT_WRITE) {
                throw new SQLException("injected commit rollback");
            }
        });
        assertThatThrownBy(() -> repository.commitAtomicBenefitReceipt(operationId, NOW.plusSeconds(3)))
                .isInstanceOf(StorageException.class);
        assertThat(repository.boostUses(playerId, "miner", TODAY)).doesNotContainKey("haste");
        assertThat(repository.atomicBenefitReceipt(operationId).state())
                .isEqualTo(AtomicBenefitReceipt.State.APPLIED);

        repository.setAtomicBenefitFaultInjector(checkpoint -> {
            if (checkpoint == GuildRepository.AtomicBenefitCheckpoint.AFTER_BENEFIT_COMMIT) {
                throw new SQLException("injected lost acknowledgement");
            }
        });
        assertThatThrownBy(() -> repository.commitAtomicBenefitReceipt(operationId, NOW.plusSeconds(3)))
                .isInstanceOf(StorageException.class);
        assertThat(repository.atomicBenefitReceipt(operationId).state())
                .isEqualTo(AtomicBenefitReceipt.State.COMMITTED);
        assertThat(repository.boostUses(playerId, "miner", TODAY)).containsEntry("haste", 1);

        repository.setAtomicBenefitFaultInjector(null);
        AtomicBenefitReceiptCommitResult replay = repository.commitAtomicBenefitReceipt(
                operationId, NOW.plusSeconds(4));
        assertThat(replay.outcome()).isEqualTo(AtomicBenefitReceiptCommitResult.Outcome.REPLAYED);
        assertThat(repository.boostUses(playerId, "miner", TODAY)).containsEntry("haste", 1);
    }

    @Test
    void shopPrepareReservesExactStockAndCancelOrCommitOwnsTheReservation() {
        UUID playerId = member("miner", 1);
        repository.addGuildStock("miner", List.of(new ItemAmount(Material.DIAMOND, 5)), NOW.minusSeconds(10));
        repository.addGuildPotionStock(
                "miner",
                List.of(new PotionStockEntry(Material.POTION, PotionType.HEALING, 4)),
                NOW.minusSeconds(10)
        );

        UUID materialOperation = UUID.randomUUID();
        AtomicBenefitReceiptPrepareResult materialPrepared = repository.prepareShopMaterialPurchaseReceipt(
                materialOperation, playerId, "miner", Material.DIAMOND, 5, 2,
                Material.EMERALD, 3, SHOP_PAYLOAD, NOW);
        assertThat(materialPrepared.outcome())
                .isEqualTo(AtomicBenefitReceiptPrepareResult.Outcome.PREPARED);
        assertThat(repository.guildStock("miner")).containsEntry(Material.DIAMOND, 3);

        AtomicBenefitReceipt cancelled = repository.cancelAtomicBenefitReceipt(
                materialOperation, NOW.plusSeconds(1));
        assertThat(cancelled.state()).isEqualTo(AtomicBenefitReceipt.State.CANCELLED);
        assertThat(repository.guildStock("miner")).containsEntry(Material.DIAMOND, 5);
        assertThat(repository.cancelAtomicBenefitReceipt(materialOperation, NOW.plusSeconds(2)))
                .isEqualTo(cancelled);

        UUID potionOperation = UUID.randomUUID();
        AtomicBenefitReceiptPrepareResult potionPrepared = repository.prepareShopPotionPurchaseReceipt(
                potionOperation, playerId, "miner", Material.POTION, PotionType.HEALING, 4, 3,
                Material.EMERALD, 2, SHOP_PAYLOAD, NOW.plusSeconds(2));
        assertThat(potionPrepared.outcome())
                .isEqualTo(AtomicBenefitReceiptPrepareResult.Outcome.PREPARED);
        assertThat(repository.guildPotionStock("miner"))
                .containsExactly(new PotionStockEntry(Material.POTION, PotionType.HEALING, 1));

        repository.markAtomicBenefitReceiptApplying(potionOperation, NOW.plusSeconds(3));
        repository.markAtomicBenefitReceiptApplied(potionOperation, NOW.plusSeconds(4));
        AtomicBenefitReceiptCommitResult committed = repository.commitAtomicBenefitReceipt(
                potionOperation, NOW.plusSeconds(5));
        assertThat(committed.receipt().resultCount()).isEqualTo(3);
        assertThat(repository.guildPotionStock("miner"))
                .containsExactly(new PotionStockEntry(Material.POTION, PotionType.HEALING, 1));
        assertThatThrownBy(() -> repository.cancelAtomicBenefitReceipt(
                potionOperation, NOW.plusSeconds(6)))
                .isInstanceOf(IllegalStateException.class);

        AtomicBenefitReceiptPrepareResult outOfStock = repository.prepareShopPotionPurchaseReceipt(
                UUID.randomUUID(), playerId, "miner", Material.POTION, PotionType.HEALING, 1, 2,
                Material.EMERALD, 2, SHOP_PAYLOAD, NOW.plusSeconds(6));
        assertThat(outOfStock.outcome()).isEqualTo(AtomicBenefitReceiptPrepareResult.Outcome.OUT_OF_STOCK);
    }

    @Test
    void shopListingsCountWhatIsInStockAndNameTheBuyerOfAnUnsettledPurchase() {
        assertThat(repository.shopListings()).isEqualTo(new GuildShopListings(Map.of(), null));
        repository.addGuildStock("miner", List.of(
                new ItemAmount(Material.DIAMOND, 1), new ItemAmount(Material.COBBLESTONE, 640)), NOW);
        repository.addGuildPotionStock(
                "miner", List.of(new PotionStockEntry(Material.POTION, PotionType.HEALING, 4)), NOW);
        repository.addGuildPotionStock(
                "alchemist", List.of(new PotionStockEntry(Material.POTION, PotionType.HEALING, 4)), NOW);
        assertThat(repository.shopListings()).isEqualTo(new GuildShopListings(Map.of("miner", 3, "alchemist", 1), null));

        UUID purchase = UUID.randomUUID();
        repository.prepareShopMaterialPurchaseReceipt(purchase, member("miner", 1), "miner", Material.DIAMOND, 1, 1,
                Material.EMERALD, 3, SHOP_PAYLOAD, NOW);
        GuildShopListings reserved = repository.shopListings();
        assertThat(reserved).as("the last diamond is reserved").isEqualTo(
                new GuildShopListings(Map.of("miner", 2, "alchemist", 1), "Sam"));
        assertThat(reserved.clearRefusal()).startsWith("A Guild Shop purchase of Sam is not settled");
        assertThatThrownBy(repository::clearAllGuildShopStock).isInstanceOf(IllegalStateException.class);

        repository.markAtomicBenefitReceiptApplying(purchase, NOW.plusSeconds(1));
        repository.markAtomicBenefitReceiptApplied(purchase, NOW.plusSeconds(2));
        assertThat(repository.shopListings().clearRefusal()).isNotNull();
        repository.commitAtomicBenefitReceipt(purchase, NOW.plusSeconds(3));
        assertThat(repository.shopListings().clearRefusal()).isNull();
        assertThat(repository.shopListings().total()).isEqualTo(3);
        repository.clearAllGuildShopStock();
        assertThat(repository.shopListings().byGuild()).isEmpty();
    }

    @Test
    void shopPrepareRejectsStaleMaterialAndPotionQuotesWithoutReservingStock() {
        UUID playerId = member("miner", 1);
        repository.addGuildStock(
                "miner", List.of(new ItemAmount(Material.DIAMOND, 5)), NOW.minusSeconds(2));
        repository.addGuildPotionStock(
                "miner",
                List.of(new PotionStockEntry(Material.POTION, PotionType.HEALING, 4)),
                NOW.minusSeconds(2)
        );

        repository.addGuildStock(
                "miner", List.of(new ItemAmount(Material.DIAMOND, 1)), NOW.minusSeconds(1));
        repository.addGuildPotionStock(
                "miner",
                List.of(new PotionStockEntry(Material.POTION, PotionType.HEALING, 1)),
                NOW.minusSeconds(1)
        );

        AtomicBenefitReceiptPrepareResult material =
                repository.prepareShopMaterialPurchaseReceipt(
                        UUID.randomUUID(),
                        playerId,
                        "miner",
                        Material.DIAMOND,
                        5,
                        2,
                        Material.EMERALD,
                        1,
                        SHOP_PAYLOAD,
                        NOW
                );
        AtomicBenefitReceiptPrepareResult potion =
                repository.prepareShopPotionPurchaseReceipt(
                        UUID.randomUUID(),
                        playerId,
                        "miner",
                        Material.POTION,
                        PotionType.HEALING,
                        4,
                        2,
                        Material.EMERALD,
                        1,
                        SHOP_PAYLOAD,
                        NOW
                );

        assertThat(material.outcome())
                .isEqualTo(AtomicBenefitReceiptPrepareResult.Outcome.OUT_OF_STOCK);
        assertThat(potion.outcome())
                .isEqualTo(AtomicBenefitReceiptPrepareResult.Outcome.OUT_OF_STOCK);
        assertThat(repository.guildStock("miner")).containsEntry(Material.DIAMOND, 6);
        assertThat(repository.guildPotionStock("miner"))
                .containsExactly(new PotionStockEntry(Material.POTION, PotionType.HEALING, 5));
    }

    @Test
    void prepareRollbackLostAcknowledgementConcurrencyAndReopenPreserveOneReceipt() throws Exception {
        UUID playerId = member("builder", 2);
        repository.addGuildStock("builder", List.of(new ItemAmount(Material.OAK_LOG, 6)), NOW.minusSeconds(1));
        UUID failedOperation = UUID.randomUUID();

        repository.setAtomicBenefitFaultInjector(checkpoint -> {
            if (checkpoint == GuildRepository.AtomicBenefitCheckpoint.AFTER_SHOP_STOCK_RESERVATION) {
                throw new SQLException("injected prepare rollback");
            }
        });
        assertThatThrownBy(() -> repository.prepareShopMaterialPurchaseReceipt(
                failedOperation, playerId, "builder", Material.OAK_LOG, 6, 2,
                Material.EMERALD, 1, SHOP_PAYLOAD, NOW))
                .isInstanceOf(StorageException.class);
        assertThat(repository.atomicBenefitReceipt(failedOperation)).isNull();
        assertThat(repository.guildStock("builder")).containsEntry(Material.OAK_LOG, 6);

        UUID lostAckOperation = UUID.randomUUID();
        repository.setAtomicBenefitFaultInjector(checkpoint -> {
            if (checkpoint == GuildRepository.AtomicBenefitCheckpoint.AFTER_PREPARE_COMMIT) {
                throw new SQLException("injected lost prepare acknowledgement");
            }
        });
        assertThatThrownBy(() -> repository.prepareShopMaterialPurchaseReceipt(
                lostAckOperation, playerId, "builder", Material.OAK_LOG, 6, 2,
                Material.EMERALD, 1, SHOP_PAYLOAD, NOW))
                .isInstanceOf(StorageException.class);
        assertThat(repository.guildStock("builder")).containsEntry(Material.OAK_LOG, 4);

        repository.setAtomicBenefitFaultInjector(null);
        AtomicBenefitReceiptPrepareResult replay = repository.prepareShopMaterialPurchaseReceipt(
                lostAckOperation, playerId, "builder", Material.OAK_LOG, 6, 2,
                Material.EMERALD, 1, SHOP_PAYLOAD, NOW.plusSeconds(10));
        assertThat(replay.outcome()).isEqualTo(AtomicBenefitReceiptPrepareResult.Outcome.REPLAYED);
        assertThat(repository.guildStock("builder")).containsEntry(Material.OAK_LOG, 4);
        repository.cancelAtomicBenefitReceipt(lostAckOperation, NOW.plusSeconds(11));

        UUID concurrentOperation = UUID.randomUUID();
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<AtomicBenefitReceiptPrepareResult> first = executor.submit(() ->
                    repository.prepareShopMaterialPurchaseReceipt(
                            concurrentOperation, playerId, "builder", Material.OAK_LOG, 6, 2,
                            Material.EMERALD, 1, SHOP_PAYLOAD, NOW.plusSeconds(20)));
            Future<AtomicBenefitReceiptPrepareResult> second = executor.submit(() ->
                    repository.prepareShopMaterialPurchaseReceipt(
                            concurrentOperation, playerId, "builder", Material.OAK_LOG, 6, 2,
                            Material.EMERALD, 1, SHOP_PAYLOAD, NOW.plusSeconds(21)));

            assertThat(List.of(first.get().outcome(), second.get().outcome()))
                    .containsExactlyInAnyOrder(
                            AtomicBenefitReceiptPrepareResult.Outcome.PREPARED,
                            AtomicBenefitReceiptPrepareResult.Outcome.REPLAYED
                    );
        } finally {
            executor.shutdownNow();
        }
        assertThat(repository.guildStock("builder")).containsEntry(Material.OAK_LOG, 4);

        AtomicBenefitReceipt beforeReopen = repository.atomicBenefitReceipt(concurrentOperation);
        repository.close();
        repository = new GuildRepository();
        repository.open(tempDir);
        AtomicBenefitReceipt afterReopen = repository.atomicBenefitReceipt(concurrentOperation);

        assertThat(afterReopen).isEqualTo(beforeReopen);
        assertThat(afterReopen.payload()).containsExactly(SHOP_PAYLOAD);
        assertThat(afterReopen.playerSequence()).isEqualTo(2L);
        assertThat(repository.atomicBenefitReceiptWatermark(playerId)).isEqualTo(2L);
    }

    @Test
    void activeReceiptBlocksCrossDomainPlayerMutationsAndOperationIdReuse() {
        UUID playerId = member("miner", 2);
        UUID operationId = UUID.randomUUID();
        repository.prepareKitClaimReceipt(
                operationId, playerId, "miner", "starter", 1, 60L, KIT_PAYLOAD, NOW);

        assertThatThrownBy(() -> repository.recordKitClaim(
                playerId, "miner", "legacy", NOW.plusSeconds(1)))
                .isInstanceOf(StorageException.class);
        assertThatThrownBy(() -> repository.recordBoostUse(
                playerId, "miner", "haste", TODAY, 2, NOW.plusSeconds(1)))
                .isInstanceOf(StorageException.class);
        assertThatThrownBy(() -> repository.setProgress(playerId, 50, 3, NOW.plusSeconds(1)))
                .isInstanceOf(StorageException.class);
        assertThatThrownBy(() -> repository.joinGuild(
                playerId, "Sam", "farmer", NOW.plusSeconds(1)))
                .isInstanceOf(StorageException.class);

        MembershipMutation leaveWithSameId = MembershipMutation.leave(
                operationId, playerId, "Sam", "miner", NOW.plusSeconds(1));
        assertThat(repository.mutateMembership(leaveWithSameId).outcome())
                .isEqualTo(MembershipMutationResult.Outcome.OPERATION_ID_CONFLICT);

        MembershipMutation paidSwitch = MembershipMutation.switchGuild(
                UUID.randomUUID(), playerId, "Sam", "miner", "farmer", List.of(), List.of(),
                NOW.plusSeconds(1), NOW.plusSeconds(3_601), NOW.plusSeconds(1));
        assertThat(repository.preparePaidMembershipReceipt(
                paidSwitch, List.of(new ItemAmount(Material.EMERALD, 1)), NOW.plusSeconds(1)).outcome())
                .isEqualTo(PaidMembershipReceiptPrepareResult.Outcome.PLAYER_HAS_UNSETTLED);

        AssignmentTurnInMutation directAssignment = new AssignmentTurnInMutation(
                UUID.randomUUID(),
                playerId,
                "miner",
                NOW,
                TODAY,
                List.of(),
                List.of(),
                List.<AssignmentItemAmount>of(),
                1,
                List.of(0),
                1,
                0D,
                Map.of(1, 0),
                NOW.plusSeconds(1)
        );
        assertThat(repository.mutateAssignmentTurnIn(directAssignment).outcome())
                .isEqualTo(AssignmentTurnInResult.Outcome.PRECONDITION_FAILED);

        repository.cancelAtomicBenefitReceipt(operationId, NOW.plusSeconds(2));
        repository.setProgress(playerId, 50, 3, NOW.plusSeconds(3));
        assertThat(repository.findPlayer(playerId).level()).isEqualTo(3);
    }

    @Test
    void committedAtomicBenefitBlocksCrossFamilyInventoryReceiptUntilFreshJoinSettlement() {
        UUID playerId = member("miner", 2);
        UUID kitOperation = UUID.randomUUID();
        repository.prepareKitClaimReceipt(
                kitOperation, playerId, "miner", "starter", 1, 60L, KIT_PAYLOAD, NOW);
        repository.markAtomicBenefitReceiptApplying(kitOperation, NOW.plusSeconds(1));
        repository.markAtomicBenefitReceiptApplied(kitOperation, NOW.plusSeconds(2));
        repository.commitAtomicBenefitReceipt(kitOperation, NOW.plusSeconds(3));

        MembershipMutation paidSwitch = MembershipMutation.switchGuild(
                UUID.randomUUID(),
                playerId,
                "Sam",
                "miner",
                "farmer",
                List.of(),
                List.of(),
                NOW.plusSeconds(4),
                NOW.plusSeconds(3_604),
                NOW.plusSeconds(4)
        );
        assertThat(repository.preparePaidMembershipReceipt(
                paidSwitch,
                List.of(new ItemAmount(Material.EMERALD, 1)),
                NOW.plusSeconds(4)
        ).outcome()).isEqualTo(
                PaidMembershipReceiptPrepareResult.Outcome.PLAYER_HAS_UNSETTLED);

        repository.settleAtomicBenefitReceipt(kitOperation, NOW.plusSeconds(5));
        assertThat(repository.preparePaidMembershipReceipt(
                paidSwitch,
                List.of(new ItemAmount(Material.EMERALD, 1)),
                NOW.plusSeconds(6)
        ).outcome()).isEqualTo(PaidMembershipReceiptPrepareResult.Outcome.PREPARED);
    }

    @Test
    void trustedStockBatchIsAtomicAndDestructiveChangesRespectReservations() {
        GuildRepository.ShopStockBatchResult added = repository.mutateGuildShopStock(
                GuildRepository.ShopStockBatchAction.ADD,
                "miner",
                List.of(
                        new ItemAmount(Material.DIAMOND, 2),
                        new ItemAmount(Material.DIAMOND, 3)
                ),
                List.of(new PotionStockEntry(Material.POTION, PotionType.HEALING, 4)),
                NOW
        );
        assertThat(added.materials()).containsEntry(Material.DIAMOND, 5);
        assertThat(added.potions())
                .containsExactly(new PotionStockEntry(Material.POTION, PotionType.HEALING, 4));

        GuildRepository.ShopStockBatchResult removed = repository.mutateGuildShopStock(
                GuildRepository.ShopStockBatchAction.REMOVE,
                "miner",
                List.of(new ItemAmount(Material.DIAMOND, 2)),
                List.of(new PotionStockEntry(Material.POTION, PotionType.HEALING, 1)),
                NOW.plusSeconds(1)
        );
        assertThat(removed.materials()).containsEntry(Material.DIAMOND, 3);
        assertThat(removed.potions())
                .containsExactly(new PotionStockEntry(Material.POTION, PotionType.HEALING, 3));

        assertThatThrownBy(() -> repository.mutateGuildShopStock(
                GuildRepository.ShopStockBatchAction.REMOVE,
                "miner",
                List.of(new ItemAmount(Material.DIAMOND, 4)),
                List.of(new PotionStockEntry(Material.POTION, PotionType.HEALING, 1)),
                NOW.plusSeconds(2)
        )).isInstanceOf(IllegalStateException.class);
        assertThat(repository.guildStock("miner")).containsEntry(Material.DIAMOND, 3);
        assertThat(repository.guildPotionStock("miner"))
                .containsExactly(new PotionStockEntry(Material.POTION, PotionType.HEALING, 3));

        repository.setAtomicBenefitFaultInjector(checkpoint -> {
            if (checkpoint == GuildRepository.AtomicBenefitCheckpoint.AFTER_STOCK_BATCH_MATERIALS) {
                throw new SQLException("injected batch rollback");
            }
        });
        assertThatThrownBy(() -> repository.mutateGuildShopStock(
                GuildRepository.ShopStockBatchAction.REMOVE,
                "miner",
                List.of(new ItemAmount(Material.DIAMOND, 1)),
                List.of(new PotionStockEntry(Material.POTION, PotionType.HEALING, 1)),
                NOW.plusSeconds(3)
        )).isInstanceOf(StorageException.class);
        assertThat(repository.guildStock("miner")).containsEntry(Material.DIAMOND, 3);
        assertThat(repository.guildPotionStock("miner"))
                .containsExactly(new PotionStockEntry(Material.POTION, PotionType.HEALING, 3));

        repository.setAtomicBenefitFaultInjector(null);
        UUID playerId = member("miner", 1);
        UUID purchaseId = UUID.randomUUID();
        repository.prepareShopMaterialPurchaseReceipt(
                purchaseId, playerId, "miner", Material.DIAMOND, 3, 1,
                Material.EMERALD, 1, SHOP_PAYLOAD, NOW.plusSeconds(4));

        assertThatThrownBy(() -> repository.mutateGuildShopStock(
                GuildRepository.ShopStockBatchAction.SET,
                "miner",
                List.of(new ItemAmount(Material.GOLD_INGOT, 2)),
                List.of(),
                NOW.plusSeconds(5)
        )).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> repository.clearGuildShopStock("miner"))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(repository::clearAllGuildShopStock)
                .isInstanceOf(IllegalStateException.class);

        repository.cancelAtomicBenefitReceipt(purchaseId, NOW.plusSeconds(6));
        GuildRepository.ShopStockBatchResult set = repository.mutateGuildShopStock(
                GuildRepository.ShopStockBatchAction.SET,
                "miner",
                List.of(new ItemAmount(Material.GOLD_INGOT, 2)),
                List.of(),
                NOW.plusSeconds(7)
        );
        assertThat(set.materials()).containsOnlyKeys(Material.GOLD_INGOT);
        assertThat(set.materials()).containsEntry(Material.GOLD_INGOT, 2);
        assertThat(set.potions()).isEmpty();

        GuildRepository.ShopStockBatchResult cleared = repository.mutateGuildShopStock(
                GuildRepository.ShopStockBatchAction.CLEAR_GUILD,
                "miner",
                List.of(),
                List.of(),
                NOW.plusSeconds(8)
        );
        assertThat(cleared.cleared().totalRows()).isEqualTo(1);
        assertThat(cleared.materials()).isEmpty();
    }

    private UUID member(String guildId, int level) {
        UUID playerId = UUID.randomUUID();
        repository.joinGuild(playerId, "Sam", guildId, NOW.minusSeconds(60));
        repository.setProgress(playerId, 0, level, NOW.minusSeconds(30));
        return playerId;
    }
}
