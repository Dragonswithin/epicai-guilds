package ai.epic.guilds.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ai.epic.guilds.domain.ItemAmount;
import ai.epic.guilds.domain.PotionStockEntry;
import java.io.File;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.bukkit.Material;
import org.bukkit.potion.PotionType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GuildRepositoryTrustedShopStockMutationTest {
    private static final Instant NOW = Instant.parse("2026-07-13T23:00:00Z");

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
    void callerOperationReplaysItsExactCommittedSnapshotAfterReopenAndStockDrift() {
        UUID operationId = UUID.randomUUID();
        TrustedShopStockMutation mutation = mutation(
                operationId,
                "caller-intent:add-diamond-v1",
                GuildRepository.ShopStockBatchAction.ADD,
                "miner",
                List.of(new ItemAmount(Material.DIAMOND, 3)),
                List.of(new PotionStockEntry(Material.POTION, PotionType.HEALING, 2)),
                NOW
        );

        TrustedShopStockMutationResult applied = repository.mutateGuildShopStock(mutation);
        assertThat(applied.outcome()).isEqualTo(TrustedShopStockMutationResult.Outcome.APPLIED);
        assertThat(applied.stock().materials()).containsExactlyInAnyOrderEntriesOf(
                java.util.Map.of(Material.DIAMOND, 3));
        assertThat(applied.stock().potions()).containsExactly(
                new PotionStockEntry(Material.POTION, PotionType.HEALING, 2));

        repository.mutateGuildShopStock(
                GuildRepository.ShopStockBatchAction.ADD,
                "miner",
                List.of(new ItemAmount(Material.GOLD_INGOT, 5)),
                List.of(new PotionStockEntry(Material.SPLASH_POTION, PotionType.SWIFTNESS, 4)),
                NOW.plusSeconds(1)
        );
        reopenRepository();

        TrustedShopStockMutationResult lookup = repository.trustedShopStockOperation(
                operationId, mutation.callerFingerprint());
        TrustedShopStockMutationResult replay = repository.mutateGuildShopStock(mutation);

        assertThat(lookup.outcome()).isEqualTo(TrustedShopStockMutationResult.Outcome.REPLAYED);
        assertThat(replay.outcome()).isEqualTo(TrustedShopStockMutationResult.Outcome.REPLAYED);
        assertThat(lookup.stock()).isEqualTo(applied.stock());
        assertThat(replay.stock()).isEqualTo(applied.stock());
        assertThat(repository.guildStock("miner"))
                .containsEntry(Material.DIAMOND, 3)
                .containsEntry(Material.GOLD_INGOT, 5);
        assertThat(repository.guildPotionStock("miner")).containsExactly(
                new PotionStockEntry(Material.POTION, PotionType.HEALING, 2),
                new PotionStockEntry(Material.SPLASH_POTION, PotionType.SWIFTNESS, 4)
        );
    }

    @Test
    void canonicalEquivalentRequestReplaysWhileChangedCallerOrPayloadConflicts() {
        UUID operationId = UUID.randomUUID();
        TrustedShopStockMutation original = mutation(
                operationId,
                "opaque-caller-fingerprint",
                GuildRepository.ShopStockBatchAction.ADD,
                "MINER",
                List.of(
                        new ItemAmount(Material.DIAMOND, 1),
                        new ItemAmount(Material.DIAMOND, 2)
                ),
                List.of(
                        new PotionStockEntry(Material.POTION, PotionType.HEALING, 1),
                        new PotionStockEntry(Material.POTION, PotionType.HEALING, 2)
                ),
                NOW
        );
        TrustedShopStockMutationResult applied = repository.mutateGuildShopStock(original);

        TrustedShopStockMutation equivalent = mutation(
                operationId,
                original.callerFingerprint(),
                GuildRepository.ShopStockBatchAction.ADD,
                "miner",
                List.of(new ItemAmount(Material.DIAMOND, 3)),
                List.of(new PotionStockEntry(Material.POTION, PotionType.HEALING, 3)),
                NOW.plusSeconds(30)
        );
        assertThat(repository.mutateGuildShopStock(equivalent).outcome())
                .isEqualTo(TrustedShopStockMutationResult.Outcome.REPLAYED);

        TrustedShopStockMutation changedPayload = mutation(
                operationId,
                original.callerFingerprint(),
                GuildRepository.ShopStockBatchAction.ADD,
                "miner",
                List.of(new ItemAmount(Material.DIAMOND, 4)),
                List.of(new PotionStockEntry(Material.POTION, PotionType.HEALING, 3)),
                NOW
        );
        TrustedShopStockMutationResult payloadConflict = repository.mutateGuildShopStock(changedPayload);
        TrustedShopStockMutationResult callerConflict = repository.trustedShopStockOperation(
                operationId, "different-caller-fingerprint");

        assertThat(payloadConflict.outcome())
                .isEqualTo(TrustedShopStockMutationResult.Outcome.OPERATION_ID_CONFLICT);
        assertThat(callerConflict.outcome())
                .isEqualTo(TrustedShopStockMutationResult.Outcome.OPERATION_ID_CONFLICT);
        assertThat(payloadConflict.stock()).isEqualTo(applied.stock());
        assertThat(callerConflict.stock()).isEqualTo(applied.stock());
        assertThat(repository.guildStock("miner")).containsEntry(Material.DIAMOND, 3);
    }

    @Test
    void clearAllReplayReturnsTheOriginalClearCountsWithoutClearingNewStock() {
        repository.mutateGuildShopStock(
                GuildRepository.ShopStockBatchAction.ADD,
                "miner",
                List.of(new ItemAmount(Material.DIAMOND, 2)),
                List.of(new PotionStockEntry(Material.POTION, PotionType.HEALING, 1)),
                NOW
        );
        UUID operationId = UUID.randomUUID();
        TrustedShopStockMutation clear = mutation(
                operationId,
                "clear-all-intent",
                GuildRepository.ShopStockBatchAction.CLEAR_ALL,
                null,
                List.of(),
                List.of(),
                NOW.plusSeconds(1)
        );
        TrustedShopStockMutationResult applied = repository.mutateGuildShopStock(clear);
        assertThat(applied.stock().cleared().materialRows()).isEqualTo(1);
        assertThat(applied.stock().cleared().potionRows()).isEqualTo(1);

        repository.mutateGuildShopStock(
                GuildRepository.ShopStockBatchAction.ADD,
                "builder",
                List.of(new ItemAmount(Material.GOLD_INGOT, 4)),
                List.of(),
                NOW.plusSeconds(2)
        );
        TrustedShopStockMutationResult replay = repository.mutateGuildShopStock(clear);

        assertThat(replay.outcome()).isEqualTo(TrustedShopStockMutationResult.Outcome.REPLAYED);
        assertThat(replay.stock()).isEqualTo(applied.stock());
        assertThat(repository.guildStock("builder")).containsEntry(Material.GOLD_INGOT, 4);
    }

    @Test
    void operationIdsCannotCrossTheAtomicBenefitDomainInEitherDirection() {
        UUID stockOperationId = UUID.randomUUID();
        TrustedShopStockMutation stockMutation = mutation(
                stockOperationId,
                "stock-intent",
                GuildRepository.ShopStockBatchAction.ADD,
                "miner",
                List.of(new ItemAmount(Material.DIAMOND, 1)),
                List.of(),
                NOW
        );
        repository.mutateGuildShopStock(stockMutation);

        AtomicBenefitReceiptPrepareResult stockCollision = repository.prepareKitClaimReceipt(
                stockOperationId,
                UUID.randomUUID(),
                "miner",
                "starter",
                1,
                0,
                new byte[] {1},
                NOW
        );
        assertThat(stockCollision.outcome())
                .isEqualTo(AtomicBenefitReceiptPrepareResult.Outcome.OPERATION_ID_CONFLICT);

        UUID playerId = UUID.randomUUID();
        repository.joinGuild(playerId, "Sam", "miner", NOW);
        UUID benefitOperationId = UUID.randomUUID();
        assertThat(repository.prepareKitClaimReceipt(
                benefitOperationId,
                playerId,
                "miner",
                "starter",
                1,
                0,
                new byte[] {2},
                NOW.plusSeconds(1)
        ).outcome()).isEqualTo(AtomicBenefitReceiptPrepareResult.Outcome.PREPARED);

        TrustedShopStockMutationResult benefitCollision = repository.mutateGuildShopStock(mutation(
                benefitOperationId,
                "other-stock-intent",
                GuildRepository.ShopStockBatchAction.ADD,
                "miner",
                List.of(new ItemAmount(Material.EMERALD, 1)),
                List.of(),
                NOW.plusSeconds(1)
        ));
        assertThat(benefitCollision.outcome())
                .isEqualTo(TrustedShopStockMutationResult.Outcome.OPERATION_ID_CONFLICT);
        assertThat(benefitCollision.stock()).isNull();
        assertThat(repository.guildStock("miner")).doesNotContainKey(Material.EMERALD);
    }

    @Test
    void everyPrecommitCheckpointRollsBackClaimStockAndResultSnapshots() {
        List<GuildRepository.TrustedMutationCheckpoint> checkpoints = List.of(
                GuildRepository.TrustedMutationCheckpoint.SHOP_STOCK_AFTER_OPERATION_CLAIM,
                GuildRepository.TrustedMutationCheckpoint.SHOP_STOCK_AFTER_MATERIALS,
                GuildRepository.TrustedMutationCheckpoint.SHOP_STOCK_AFTER_POTIONS,
                GuildRepository.TrustedMutationCheckpoint.SHOP_STOCK_AFTER_RESULT_HEADER,
                GuildRepository.TrustedMutationCheckpoint.SHOP_STOCK_AFTER_RESULT_MATERIALS,
                GuildRepository.TrustedMutationCheckpoint.SHOP_STOCK_AFTER_RESULT_POTIONS,
                GuildRepository.TrustedMutationCheckpoint.SHOP_STOCK_AFTER_RESULT_WRITE,
                GuildRepository.TrustedMutationCheckpoint.SHOP_STOCK_BEFORE_COMMIT
        );

        for (int index = 0; index < checkpoints.size(); index++) {
            GuildRepository.TrustedMutationCheckpoint checkpoint = checkpoints.get(index);
            String guildId = "fault-" + index;
            UUID operationId = UUID.randomUUID();
            TrustedShopStockMutation mutation = mutation(
                    operationId,
                    "fault-intent-" + index,
                    GuildRepository.ShopStockBatchAction.ADD,
                    guildId,
                    List.of(new ItemAmount(Material.DIAMOND, 2)),
                    List.of(new PotionStockEntry(Material.POTION, PotionType.HEALING, 3)),
                    NOW.plusSeconds(index)
            );
            repository.setTrustedMutationFaultInjector(candidate -> {
                if (candidate == checkpoint) {
                    throw new SQLException("injected stock rollback at " + checkpoint);
                }
            });

            assertThatThrownBy(() -> repository.mutateGuildShopStock(mutation))
                    .isInstanceOf(StorageException.class);
            repository.setTrustedMutationFaultInjector(null);

            assertThat(repository.guildStock(guildId)).isEmpty();
            assertThat(repository.guildPotionStock(guildId)).isEmpty();
            assertThat(repository.trustedShopStockOperation(
                    operationId, mutation.callerFingerprint()).outcome())
                    .isEqualTo(TrustedShopStockMutationResult.Outcome.NOT_FOUND);
        }
    }

    @Test
    void lostAcknowledgementAfterCommitReplaysWithoutApplyingStockTwice() {
        UUID operationId = UUID.randomUUID();
        TrustedShopStockMutation mutation = mutation(
                operationId,
                "lost-ack-intent",
                GuildRepository.ShopStockBatchAction.ADD,
                "miner",
                List.of(new ItemAmount(Material.DIAMOND, 2)),
                List.of(new PotionStockEntry(Material.POTION, PotionType.HEALING, 1)),
                NOW
        );
        repository.setTrustedMutationFaultInjector(checkpoint -> {
            if (checkpoint == GuildRepository.TrustedMutationCheckpoint.SHOP_STOCK_AFTER_COMMIT) {
                throw new SQLException("lost acknowledgement");
            }
        });

        assertThatThrownBy(() -> repository.mutateGuildShopStock(mutation))
                .isInstanceOf(StorageException.class);
        repository.setTrustedMutationFaultInjector(null);
        reopenRepository();

        TrustedShopStockMutationResult replay = repository.mutateGuildShopStock(mutation);
        assertThat(replay.outcome()).isEqualTo(TrustedShopStockMutationResult.Outcome.REPLAYED);
        assertThat(replay.stock().materials()).containsEntry(Material.DIAMOND, 2);
        assertThat(repository.guildStock("miner")).containsEntry(Material.DIAMOND, 2);
        assertThat(repository.guildPotionStock("miner")).containsExactly(
                new PotionStockEntry(Material.POTION, PotionType.HEALING, 1));
    }

    @Test
    void callerRecordsRemainRetainedBeyondOtherTrustedHistoryLimits() throws Exception {
        UUID retainedOperationId = UUID.randomUUID();
        String retainedFingerprint = "retained-stock-intent";
        repository.mutateGuildShopStock(mutation(
                retainedOperationId,
                retainedFingerprint,
                GuildRepository.ShopStockBatchAction.ADD,
                "miner",
                List.of(new ItemAmount(Material.DIAMOND, 1)),
                List.of(),
                NOW
        ));
        for (int index = 0; index < 80; index++) {
            repository.mutateGuildShopStock(mutation(
                    UUID.randomUUID(),
                    "later-stock-intent-" + index,
                    GuildRepository.ShopStockBatchAction.ADD,
                    "miner",
                    List.of(new ItemAmount(Material.COAL, 1)),
                    List.of(),
                    NOW.plusSeconds(index + 1L)
            ));
        }
        reopenRepository();

        assertThat(repository.trustedShopStockOperation(
                retainedOperationId, retainedFingerprint).outcome())
                .isEqualTo(TrustedShopStockMutationResult.Outcome.REPLAYED);
        try (Connection connection = DriverManager.getConnection(
                "jdbc:sqlite:" + new File(tempDir, "guilds.db").getAbsolutePath());
             PreparedStatement statement = connection.prepareStatement("""
                     SELECT caller_fingerprint
                     FROM trusted_shop_stock_operations
                     WHERE operation_id = ?
                     """)) {
            statement.setString(1, retainedOperationId.toString());
            try (ResultSet resultSet = statement.executeQuery()) {
                assertThat(resultSet.next()).isTrue();
                assertThat(resultSet.getString("caller_fingerprint"))
                        .isEqualTo(retainedFingerprint);
            }
        }
    }

    @Test
    void mutationRejectsMissingIdentityAndInvalidClearPayload() {
        assertThatThrownBy(() -> mutation(
                UUID.randomUUID(),
                " ",
                GuildRepository.ShopStockBatchAction.ADD,
                "miner",
                List.of(),
                List.of(),
                NOW
        )).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> mutation(
                UUID.randomUUID(),
                "clear-intent",
                GuildRepository.ShopStockBatchAction.CLEAR_ALL,
                "miner",
                List.of(),
                List.of(),
                NOW
        )).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> mutation(
                UUID.randomUUID(),
                "clear-intent",
                GuildRepository.ShopStockBatchAction.CLEAR_GUILD,
                "miner",
                List.of(new ItemAmount(Material.DIAMOND, 1)),
                List.of(),
                NOW
        )).isInstanceOf(IllegalArgumentException.class);
    }

    private TrustedShopStockMutation mutation(
            UUID operationId,
            String callerFingerprint,
            GuildRepository.ShopStockBatchAction action,
            String guildId,
            List<ItemAmount> materials,
            List<PotionStockEntry> potions,
            Instant changedAt
    ) {
        return new TrustedShopStockMutation(
                operationId,
                callerFingerprint,
                action,
                guildId,
                materials,
                potions,
                changedAt
        );
    }

    private void reopenRepository() {
        repository.close();
        repository = new GuildRepository();
        repository.open(tempDir);
    }
}
