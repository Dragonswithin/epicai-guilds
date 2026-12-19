package ai.epic.guilds.storage;

import static org.assertj.core.api.Assertions.assertThat;

import ai.epic.guilds.domain.ItemAmount;
import ai.epic.guilds.domain.PotionStockEntry;
import ai.epic.guilds.service.AtomicBenefitRecoveryPolicy;
import java.io.File;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.bukkit.Material;
import org.bukkit.potion.PotionType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

class GuildRepositoryAtomicBenefitReopenMatrixTest {
    private static final String GUILD_ID = "miner";
    private static final Instant NOW = Instant.parse("2026-07-14T18:00:00Z");
    private static final LocalDate TODAY = LocalDate.parse("2026-07-14");
    private static final Instant COMMITTED_AT = NOW.plusSeconds(3);
    private static final byte[] KIT_PAYLOAD = {1, 2, 3, 4};
    private static final byte[] BOOST_PAYLOAD = {5, 6, 7, 8};
    private static final byte[] MATERIAL_PAYLOAD = {9, 10, 11, 12};
    private static final byte[] POTION_PAYLOAD = {13, 14, 15, 16};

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

    @ParameterizedTest(name = "{0}")
    @MethodSource("reopenCases")
    void durableReceiptAndMutationStateSurviveDatabaseReopen(ReopenCase reopenCase) {
        UUID playerId = member();
        UUID operationId = UUID.randomUUID();
        prepare(reopenCase.kind(), operationId, playerId);
        advance(operationId, reopenCase.stage());

        AtomicBenefitReceipt beforeReopen = repository.atomicBenefitReceipt(operationId);
        long receiptWatermark = repository.atomicBenefitReceiptWatermark(playerId);
        assertReceiptAndMutationState(reopenCase, beforeReopen, playerId);

        repository.close();
        repository = new GuildRepository();
        repository.open(tempDir);

        AtomicBenefitReceipt reopened = repository.atomicBenefitReceipt(operationId);
        assertThat(reopened).isEqualTo(beforeReopen);
        assertThat(reopened.payload()).containsExactly(payload(reopenCase.kind()));
        assertThat(repository.atomicBenefitReceiptWatermark(playerId)).isEqualTo(receiptWatermark);
        assertThat(receiptWatermark).isEqualTo(reopened.playerSequence());
        assertReceiptAndMutationState(reopenCase, reopened, playerId);
        assertThat(repository.unsettledAtomicBenefitReceipts(playerId)).containsExactly(reopened);

        AtomicBenefitReceipt active = repository.activeAtomicBenefitReceipt(playerId);
        if (reopenCase.stage().active()) {
            assertThat(active).isEqualTo(reopened);
        } else {
            assertThat(active).isNull();
        }

        long persistedPlayerMarker = reopenCase.stage().markerPersisted()
                ? reopened.playerSequence()
                : 0L;
        assertThat(AtomicBenefitRecoveryPolicy.decide(
                AtomicBenefitRecoveryPolicy.Context.FRESH_JOIN,
                persistedPlayerMarker,
                reopened
        )).isEqualTo(reopenCase.stage().expectedRecoveryAction());
    }

    private void prepare(AtomicBenefitReceipt.Kind kind, UUID operationId, UUID playerId) {
        AtomicBenefitReceiptPrepareResult result = switch (kind) {
            case KIT_CLAIM -> repository.prepareKitClaimReceipt(
                    operationId,
                    playerId,
                    GUILD_ID,
                    "starter",
                    2,
                    3_600L,
                    KIT_PAYLOAD,
                    NOW
            );
            case BOOST_USE -> repository.prepareBoostUseReceipt(
                    operationId,
                    playerId,
                    GUILD_ID,
                    "haste",
                    3,
                    TODAY,
                    2,
                    BOOST_PAYLOAD,
                    NOW
            );
            case SHOP_MATERIAL_PURCHASE -> {
                repository.addGuildStock(
                        GUILD_ID,
                        List.of(new ItemAmount(Material.DIAMOND, 5)),
                        NOW.minusSeconds(10)
                );
                yield repository.prepareShopMaterialPurchaseReceipt(
                        operationId,
                        playerId,
                        GUILD_ID,
                        Material.DIAMOND,
                        5,
                        2,
                        Material.EMERALD,
                        3,
                        MATERIAL_PAYLOAD,
                        NOW
                );
            }
            case SHOP_POTION_PURCHASE -> {
                repository.addGuildPotionStock(
                        GUILD_ID,
                        List.of(new PotionStockEntry(Material.POTION, PotionType.HEALING, 4)),
                        NOW.minusSeconds(10)
                );
                yield repository.prepareShopPotionPurchaseReceipt(
                        operationId,
                        playerId,
                        GUILD_ID,
                        Material.POTION,
                        PotionType.HEALING,
                        4,
                        2,
                        Material.EMERALD,
                        2,
                        POTION_PAYLOAD,
                        NOW
                );
            }
        };

        assertThat(result.outcome()).isEqualTo(AtomicBenefitReceiptPrepareResult.Outcome.PREPARED);
    }

    private void advance(UUID operationId, DurableStage stage) {
        if (stage.state() == AtomicBenefitReceipt.State.PREPARED) {
            return;
        }

        repository.markAtomicBenefitReceiptApplying(operationId, NOW.plusSeconds(1));
        if (stage.state() == AtomicBenefitReceipt.State.APPLYING) {
            return;
        }

        repository.markAtomicBenefitReceiptApplied(operationId, NOW.plusSeconds(2));
        if (stage.committedOrigin()) {
            AtomicBenefitReceiptCommitResult result =
                    repository.commitAtomicBenefitReceipt(operationId, COMMITTED_AT);
            assertThat(result.outcome())
                    .isEqualTo(AtomicBenefitReceiptCommitResult.Outcome.COMMITTED);
        }
        if (stage.ambiguous()) {
            repository.markAtomicBenefitPlayerDataAmbiguous(operationId);
        }
        if (stage.state() == AtomicBenefitReceipt.State.RECOVERING) {
            repository.markAtomicBenefitReceiptRecovering(operationId, NOW.plusSeconds(4));
        }
    }

    private void assertReceiptAndMutationState(
            ReopenCase reopenCase,
            AtomicBenefitReceipt receipt,
            UUID playerId
    ) {
        assertThat(receipt.kind()).isEqualTo(reopenCase.kind());
        assertThat(receipt.state()).isEqualTo(reopenCase.stage().state());
        assertThat(receipt.playerDataAmbiguous()).isEqualTo(reopenCase.stage().ambiguous());
        assertThat(receipt.resultCount()).isEqualTo(reopenCase.stage().committedOrigin()
                ? committedResultCount(reopenCase.kind())
                : null);

        switch (reopenCase.kind()) {
            case KIT_CLAIM -> assertThat(repository.kitLastClaimed(
                    playerId,
                    GUILD_ID,
                    "starter"
            )).isEqualTo(reopenCase.stage().committedOrigin() ? COMMITTED_AT : null);
            case BOOST_USE -> {
                if (reopenCase.stage().committedOrigin()) {
                    assertThat(repository.boostUses(playerId, GUILD_ID, TODAY))
                            .containsEntry("haste", 1)
                            .hasSize(1);
                } else {
                    assertThat(repository.boostUses(playerId, GUILD_ID, TODAY)).isEmpty();
                }
            }
            case SHOP_MATERIAL_PURCHASE -> assertThat(repository.guildStock(GUILD_ID))
                    .containsEntry(Material.DIAMOND, 3)
                    .hasSize(1);
            case SHOP_POTION_PURCHASE -> assertThat(repository.guildPotionStock(GUILD_ID))
                    .containsExactly(new PotionStockEntry(Material.POTION, PotionType.HEALING, 2));
        }
    }

    private UUID member() {
        UUID playerId = UUID.randomUUID();
        repository.joinGuild(playerId, "Sam", GUILD_ID, NOW.minusSeconds(60));
        repository.setProgress(playerId, 0, 4, NOW.minusSeconds(30));
        return playerId;
    }

    private static byte[] payload(AtomicBenefitReceipt.Kind kind) {
        return switch (kind) {
            case KIT_CLAIM -> KIT_PAYLOAD;
            case BOOST_USE -> BOOST_PAYLOAD;
            case SHOP_MATERIAL_PURCHASE -> MATERIAL_PAYLOAD;
            case SHOP_POTION_PURCHASE -> POTION_PAYLOAD;
        };
    }

    private static Integer committedResultCount(AtomicBenefitReceipt.Kind kind) {
        return switch (kind) {
            case KIT_CLAIM, BOOST_USE -> 1;
            case SHOP_MATERIAL_PURCHASE, SHOP_POTION_PURCHASE -> 2;
        };
    }

    private static Stream<ReopenCase> reopenCases() {
        return Arrays.stream(AtomicBenefitReceipt.Kind.values())
                .flatMap(kind -> Arrays.stream(DurableStage.values())
                        .map(stage -> new ReopenCase(kind, stage)));
    }

    private record ReopenCase(AtomicBenefitReceipt.Kind kind, DurableStage stage) {
        @Override
        public String toString() {
            return kind + " / " + stage;
        }
    }

    private enum DurableStage {
        PREPARED(
                AtomicBenefitReceipt.State.PREPARED,
                false,
                false,
                false,
                true,
                AtomicBenefitRecoveryPolicy.Action.CANCEL_AND_LOAD
        ),
        APPLYING(
                AtomicBenefitReceipt.State.APPLYING,
                false,
                false,
                false,
                true,
                AtomicBenefitRecoveryPolicy.Action.CANCEL_AND_LOAD
        ),
        APPLIED(
                AtomicBenefitReceipt.State.APPLIED,
                false,
                false,
                false,
                true,
                AtomicBenefitRecoveryPolicy.Action.REAPPLY_AND_RESUME
        ),
        APPLIED_AMBIGUOUS(
                AtomicBenefitReceipt.State.APPLIED,
                false,
                true,
                false,
                true,
                AtomicBenefitRecoveryPolicy.Action.QUARANTINE
        ),
        COMMITTED(
                AtomicBenefitReceipt.State.COMMITTED,
                true,
                false,
                true,
                false,
                AtomicBenefitRecoveryPolicy.Action.SETTLE_LOAD
        ),
        COMMITTED_AMBIGUOUS(
                AtomicBenefitReceipt.State.COMMITTED,
                true,
                true,
                true,
                true,
                AtomicBenefitRecoveryPolicy.Action.QUARANTINE
        ),
        RECOVERING_FROM_APPLIED(
                AtomicBenefitReceipt.State.RECOVERING,
                false,
                false,
                false,
                true,
                AtomicBenefitRecoveryPolicy.Action.REAPPLY_AND_RESUME
        ),
        RECOVERING_FROM_APPLIED_AMBIGUOUS(
                AtomicBenefitReceipt.State.RECOVERING,
                false,
                true,
                false,
                true,
                AtomicBenefitRecoveryPolicy.Action.QUARANTINE
        ),
        RECOVERING_FROM_COMMITTED(
                AtomicBenefitReceipt.State.RECOVERING,
                true,
                false,
                true,
                true,
                AtomicBenefitRecoveryPolicy.Action.QUARANTINE
        ),
        RECOVERING_FROM_COMMITTED_AMBIGUOUS(
                AtomicBenefitReceipt.State.RECOVERING,
                true,
                true,
                true,
                true,
                AtomicBenefitRecoveryPolicy.Action.QUARANTINE
        );

        private final AtomicBenefitReceipt.State state;
        private final boolean committedOrigin;
        private final boolean ambiguous;
        private final boolean markerPersisted;
        private final boolean active;
        private final AtomicBenefitRecoveryPolicy.Action expectedRecoveryAction;

        DurableStage(
                AtomicBenefitReceipt.State state,
                boolean committedOrigin,
                boolean ambiguous,
                boolean markerPersisted,
                boolean active,
                AtomicBenefitRecoveryPolicy.Action expectedRecoveryAction
        ) {
            this.state = state;
            this.committedOrigin = committedOrigin;
            this.ambiguous = ambiguous;
            this.markerPersisted = markerPersisted;
            this.active = active;
            this.expectedRecoveryAction = expectedRecoveryAction;
        }

        AtomicBenefitReceipt.State state() {
            return state;
        }

        boolean committedOrigin() {
            return committedOrigin;
        }

        boolean ambiguous() {
            return ambiguous;
        }

        boolean markerPersisted() {
            return markerPersisted;
        }

        boolean active() {
            return active;
        }

        AtomicBenefitRecoveryPolicy.Action expectedRecoveryAction() {
            return expectedRecoveryAction;
        }
    }
}
