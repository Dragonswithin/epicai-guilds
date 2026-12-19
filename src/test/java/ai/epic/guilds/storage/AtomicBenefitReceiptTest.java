package ai.epic.guilds.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ai.epic.guilds.storage.AtomicBenefitReceipt.Kind;
import ai.epic.guilds.storage.AtomicBenefitReceipt.State;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class AtomicBenefitReceiptTest {
    private static final Instant NOW = Instant.parse("2026-07-13T18:00:00Z");

    @Test
    void everyKindSupportsEveryLifecycleState() {
        for (Kind kind : Kind.values()) {
            for (State state : State.values()) {
                AtomicBenefitReceipt receipt = builder(kind, state).build();

                assertThat(receipt.kind()).isEqualTo(kind);
                assertThat(receipt.state()).isEqualTo(state);
                assertThat(receipt.terminal())
                        .isEqualTo(state == State.SETTLED || state == State.CANCELLED);
                assertThat(receipt.shopOperation()).isEqualTo(
                        kind == Kind.SHOP_MATERIAL_PURCHASE || kind == Kind.SHOP_POTION_PURCHASE
                );
            }
        }
    }

    @Test
    void payloadIsDefensivelyCopiedAndParticipatesInValueEquality() {
        byte[] source = {4, 8, 15, 16, 23, 42};
        ReceiptBuilder firstBuilder = builder(Kind.KIT_CLAIM, State.PREPARED);
        firstBuilder.payload = source;
        AtomicBenefitReceipt first = firstBuilder.build();
        AtomicBenefitReceipt equal = builder(Kind.KIT_CLAIM, State.PREPARED).build();
        byte[] returned = first.payload();

        source[0] = 99;
        returned[1] = 99;

        assertThat(first.payload()).containsExactly(4, 8, 15, 16, 23, 42);
        assertThat(first).isEqualTo(equal);
        assertThat(first.hashCode()).isEqualTo(equal.hashCode());
    }

    @Test
    void commonIdentityAndNumericFieldsAreValidated() {
        ReceiptBuilder zeroSequence = builder(Kind.KIT_CLAIM, State.PREPARED);
        zeroSequence.playerSequence = 0L;
        assertInvalid(zeroSequence, "playerSequence");

        ReceiptBuilder blankGuild = builder(Kind.KIT_CLAIM, State.PREPARED);
        blankGuild.guildId = "  ";
        assertInvalid(blankGuild, "guildId");

        ReceiptBuilder blankSubject = builder(Kind.KIT_CLAIM, State.PREPARED);
        blankSubject.subject = "";
        assertInvalid(blankSubject, "subject");

        ReceiptBuilder blankVariant = builder(Kind.KIT_CLAIM, State.PREPARED);
        blankVariant.variant = " ";
        assertInvalid(blankVariant, "variant");

        ReceiptBuilder blankFingerprint = builder(Kind.KIT_CLAIM, State.PREPARED);
        blankFingerprint.requestFingerprint = "";
        assertInvalid(blankFingerprint, "requestFingerprint");

        ReceiptBuilder emptyPayload = builder(Kind.KIT_CLAIM, State.PREPARED);
        emptyPayload.payload = new byte[0];
        assertInvalid(emptyPayload, "payload");

        ReceiptBuilder negativeLevel = builder(Kind.KIT_CLAIM, State.PREPARED);
        negativeLevel.requiredLevel = -1;
        assertInvalid(negativeLevel, "requiredLevel");

        ReceiptBuilder negativeCooldown = builder(Kind.KIT_CLAIM, State.PREPARED);
        negativeCooldown.kitCooldownSeconds = -1L;
        assertInvalid(negativeCooldown, "kitCooldownSeconds");

        ReceiptBuilder negativeShopPrice = builder(Kind.SHOP_MATERIAL_PURCHASE, State.PREPARED);
        negativeShopPrice.shopPrice = -1;
        assertInvalid(negativeShopPrice, "shopPrice");

        ReceiptBuilder negativeResult = builder(Kind.KIT_CLAIM, State.COMMITTED);
        negativeResult.resultCount = -1;
        assertInvalid(negativeResult, "resultCount");

        ReceiptBuilder earlyResult = builder(Kind.KIT_CLAIM, State.APPLIED);
        earlyResult.resultCount = 1;
        assertInvalid(earlyResult, "resultCount");

        ReceiptBuilder committedRecoveryWithoutResult = builder(Kind.KIT_CLAIM, State.RECOVERING);
        committedRecoveryWithoutResult.committedAt = NOW.plusSeconds(2);
        assertInvalid(committedRecoveryWithoutResult, "resultCount");

        committedRecoveryWithoutResult.resultCount = 1;
        assertThat(committedRecoveryWithoutResult.build().committedAt())
                .isEqualTo(NOW.plusSeconds(2));
    }

    @Test
    void kindSpecificFieldsCannotLeakAcrossMutationTypes() {
        ReceiptBuilder kitWithBoost = builder(Kind.KIT_CLAIM, State.PREPARED);
        kitWithBoost.boostDate = LocalDate.parse("2026-07-13");
        kitWithBoost.boostMaxUses = 1;
        assertInvalid(kitWithBoost, "Non-Boost");

        ReceiptBuilder kitWithShop = builder(Kind.KIT_CLAIM, State.PREPARED);
        kitWithShop.shopQuantity = 1;
        kitWithShop.shopPrice = 2;
        kitWithShop.shopCurrency = "DIAMOND";
        assertInvalid(kitWithShop, "Non-Shop");

        ReceiptBuilder boostWithoutDate = builder(Kind.BOOST_USE, State.PREPARED);
        boostWithoutDate.boostDate = null;
        assertInvalid(boostWithoutDate, "Boost receipts");

        ReceiptBuilder boostWithoutLimit = builder(Kind.BOOST_USE, State.PREPARED);
        boostWithoutLimit.boostMaxUses = 0;
        assertInvalid(boostWithoutLimit, "Boost receipts");

        ReceiptBuilder boostWithCooldown = builder(Kind.BOOST_USE, State.PREPARED);
        boostWithCooldown.kitCooldownSeconds = 60L;
        assertInvalid(boostWithCooldown, "Kit cooldown");

        ReceiptBuilder shopWithoutQuantity = builder(Kind.SHOP_MATERIAL_PURCHASE, State.PREPARED);
        shopWithoutQuantity.shopQuantity = 0;
        assertInvalid(shopWithoutQuantity, "Shop receipts");

        ReceiptBuilder shopWithoutCurrency = builder(Kind.SHOP_POTION_PURCHASE, State.PREPARED);
        shopWithoutCurrency.shopCurrency = null;
        assertInvalid(shopWithoutCurrency, "Shop receipts");

        ReceiptBuilder shopWithoutPrice = builder(Kind.SHOP_POTION_PURCHASE, State.PREPARED);
        shopWithoutPrice.shopPrice = 0;
        assertInvalid(shopWithoutPrice, "Shop receipts");

        ReceiptBuilder shopWithBoost = builder(Kind.SHOP_MATERIAL_PURCHASE, State.PREPARED);
        shopWithBoost.boostDate = LocalDate.parse("2026-07-13");
        shopWithBoost.boostMaxUses = 2;
        assertInvalid(shopWithBoost, "Non-Boost");
    }

    @Test
    void lifecycleStateRequiresItsDurableBoundaryTimestamps() {
        ReceiptBuilder applyingWithoutStart = builder(Kind.KIT_CLAIM, State.APPLYING);
        applyingWithoutStart.applyingAt = null;
        assertInvalid(applyingWithoutStart, "timestamps");

        ReceiptBuilder appliedWithoutApply = builder(Kind.KIT_CLAIM, State.APPLIED);
        appliedWithoutApply.appliedAt = null;
        assertInvalid(appliedWithoutApply, "APPLIED");

        ReceiptBuilder committedWithoutCommit = builder(Kind.KIT_CLAIM, State.COMMITTED);
        committedWithoutCommit.committedAt = null;
        committedWithoutCommit.resultCount = null;
        assertInvalid(committedWithoutCommit, "COMMITTED");

        ReceiptBuilder recoveringWithoutRecovery = builder(Kind.KIT_CLAIM, State.RECOVERING);
        recoveringWithoutRecovery.recoveringAt = null;
        assertInvalid(recoveringWithoutRecovery, "RECOVERING");

        ReceiptBuilder settledWithoutCommit = builder(Kind.KIT_CLAIM, State.SETTLED);
        settledWithoutCommit.committedAt = null;
        settledWithoutCommit.resultCount = null;
        assertInvalid(settledWithoutCommit, "SETTLED");

        ReceiptBuilder cancelledAfterApply = builder(Kind.KIT_CLAIM, State.CANCELLED);
        cancelledAfterApply.applyingAt = NOW.plusSeconds(1);
        cancelledAfterApply.appliedAt = NOW.plusSeconds(2);
        assertInvalid(cancelledAfterApply, "CANCELLED");

        ReceiptBuilder outOfOrder = builder(Kind.KIT_CLAIM, State.APPLIED);
        outOfOrder.appliedAt = NOW;
        assertInvalid(outOfOrder, "appliedAt");
    }

    @Test
    void recoveryHistoryMayBeRetainedBeforeOrAfterCommit() {
        ReceiptBuilder recoveredBeforeCommit = builder(Kind.BOOST_USE, State.COMMITTED);
        recoveredBeforeCommit.recoveringAt = NOW.plusSeconds(3);
        recoveredBeforeCommit.committedAt = NOW.plusSeconds(4);
        assertThat(recoveredBeforeCommit.build().recoveringAt()).isEqualTo(NOW.plusSeconds(3));

        ReceiptBuilder recoveredAfterCommit = builder(Kind.BOOST_USE, State.SETTLED);
        recoveredAfterCommit.committedAt = NOW.plusSeconds(3);
        recoveredAfterCommit.recoveringAt = NOW.plusSeconds(4);
        recoveredAfterCommit.settledAt = NOW.plusSeconds(5);
        assertThat(recoveredAfterCommit.build().recoveringAt()).isEqualTo(NOW.plusSeconds(4));
    }

    @Test
    void prepareAndCommitResultsRequireReceiptsOnlyForSuccessfulOutcomes() {
        AtomicBenefitReceipt prepared = builder(Kind.KIT_CLAIM, State.PREPARED).build();
        AtomicBenefitReceipt committed = builder(Kind.KIT_CLAIM, State.COMMITTED).build();

        for (AtomicBenefitReceiptPrepareResult.Outcome outcome
                : AtomicBenefitReceiptPrepareResult.Outcome.values()) {
            if (outcome == AtomicBenefitReceiptPrepareResult.Outcome.PREPARED
                    || outcome == AtomicBenefitReceiptPrepareResult.Outcome.REPLAYED) {
                assertThatThrownBy(() -> new AtomicBenefitReceiptPrepareResult(outcome, null))
                        .isInstanceOf(IllegalArgumentException.class);
                assertThat(new AtomicBenefitReceiptPrepareResult(outcome, prepared).receipt())
                        .isEqualTo(prepared);
            } else {
                assertThat(new AtomicBenefitReceiptPrepareResult(outcome, null).receipt()).isNull();
            }
        }

        for (AtomicBenefitReceiptCommitResult.Outcome outcome
                : AtomicBenefitReceiptCommitResult.Outcome.values()) {
            if (outcome == AtomicBenefitReceiptCommitResult.Outcome.COMMITTED
                    || outcome == AtomicBenefitReceiptCommitResult.Outcome.REPLAYED) {
                assertThatThrownBy(() -> new AtomicBenefitReceiptCommitResult(outcome, null))
                        .isInstanceOf(IllegalArgumentException.class);
                assertThat(new AtomicBenefitReceiptCommitResult(outcome, committed).committed()).isTrue();
            } else {
                AtomicBenefitReceiptCommitResult result = new AtomicBenefitReceiptCommitResult(outcome, null);
                assertThat(result.committed()).isFalse();
            }
        }
    }

    private static void assertInvalid(ReceiptBuilder builder, String messagePart) {
        assertThatThrownBy(builder::build)
                .isInstanceOfAny(IllegalArgumentException.class, NullPointerException.class)
                .hasMessageContaining(messagePart);
    }

    private static ReceiptBuilder builder(Kind kind, State state) {
        return new ReceiptBuilder(kind, state);
    }

    private static final class ReceiptBuilder {
        private UUID operationId = UUID.fromString("00000000-0000-0000-0000-000000000101");
        private long playerSequence = 10L;
        private final Kind kind;
        private final State state;
        private UUID playerId = UUID.fromString("00000000-0000-0000-0000-000000000202");
        private String guildId = "miner";
        private String subject = "starter";
        private String variant = "default";
        private String requestFingerprint = "fingerprint";
        private byte[] payload = {4, 8, 15, 16, 23, 42};
        private int requiredLevel = 1;
        private long kitCooldownSeconds;
        private LocalDate boostDate;
        private int boostMaxUses;
        private int shopQuantity;
        private int shopPrice;
        private String shopCurrency;
        private Integer resultCount;
        private Instant preparedAt = NOW;
        private Instant applyingAt;
        private Instant appliedAt;
        private Instant committedAt;
        private Instant recoveringAt;
        private Instant settledAt;
        private Instant cancelledAt;

        private ReceiptBuilder(Kind kind, State state) {
            this.kind = kind;
            this.state = state;
            switch (kind) {
                case KIT_CLAIM -> kitCooldownSeconds = 3_600L;
                case BOOST_USE -> {
                    boostDate = LocalDate.parse("2026-07-13");
                    boostMaxUses = 3;
                }
                case SHOP_MATERIAL_PURCHASE, SHOP_POTION_PURCHASE -> {
                    shopQuantity = 2;
                    shopPrice = 5;
                    shopCurrency = "DIAMOND";
                }
            }
            switch (state) {
                case PREPARED -> {
                }
                case APPLYING -> applyingAt = NOW.plusSeconds(1);
                case APPLIED -> {
                    applyingAt = NOW.plusSeconds(1);
                    appliedAt = NOW.plusSeconds(2);
                }
                case COMMITTED -> {
                    applyingAt = NOW.plusSeconds(1);
                    appliedAt = NOW.plusSeconds(2);
                    committedAt = NOW.plusSeconds(3);
                    resultCount = 1;
                }
                case RECOVERING -> {
                    applyingAt = NOW.plusSeconds(1);
                    appliedAt = NOW.plusSeconds(2);
                    recoveringAt = NOW.plusSeconds(3);
                }
                case SETTLED -> {
                    applyingAt = NOW.plusSeconds(1);
                    appliedAt = NOW.plusSeconds(2);
                    committedAt = NOW.plusSeconds(3);
                    settledAt = NOW.plusSeconds(4);
                    resultCount = 1;
                }
                case CANCELLED -> cancelledAt = NOW.plusSeconds(1);
            }
        }

        private AtomicBenefitReceipt build() {
            return new AtomicBenefitReceipt(
                    operationId,
                    playerSequence,
                    kind,
                    state,
                    playerId,
                    guildId,
                    subject,
                    variant,
                    requestFingerprint,
                    Arrays.copyOf(payload, payload.length),
                    requiredLevel,
                    kitCooldownSeconds,
                    boostDate,
                    boostMaxUses,
                    shopQuantity,
                    shopPrice,
                    shopCurrency,
                    resultCount,
                    false,
                    preparedAt,
                    applyingAt,
                    appliedAt,
                    committedAt,
                    recoveringAt,
                    settledAt,
                    cancelledAt
            );
        }
    }
}
