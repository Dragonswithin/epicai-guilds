package ai.epic.guilds.service;

import static ai.epic.guilds.service.AtomicBenefitRecoveryPolicy.Action.CANCEL_AND_LOAD;
import static ai.epic.guilds.service.AtomicBenefitRecoveryPolicy.Action.FINALIZE_PROVISIONAL_LOAD;
import static ai.epic.guilds.service.AtomicBenefitRecoveryPolicy.Action.FINALIZE_SETTLE_LOAD;
import static ai.epic.guilds.service.AtomicBenefitRecoveryPolicy.Action.LOAD;
import static ai.epic.guilds.service.AtomicBenefitRecoveryPolicy.Action.LOAD_PROVISIONAL;
import static ai.epic.guilds.service.AtomicBenefitRecoveryPolicy.Action.QUARANTINE;
import static ai.epic.guilds.service.AtomicBenefitRecoveryPolicy.Action.REAPPLY_AND_RESUME;
import static ai.epic.guilds.service.AtomicBenefitRecoveryPolicy.Action.SETTLE_LOAD;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ai.epic.guilds.service.AtomicBenefitRecoveryPolicy.Action;
import ai.epic.guilds.service.AtomicBenefitRecoveryPolicy.Context;
import ai.epic.guilds.storage.AtomicBenefitReceipt;
import ai.epic.guilds.storage.AtomicBenefitReceipt.Kind;
import ai.epic.guilds.storage.AtomicBenefitReceipt.State;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

class AtomicBenefitRecoveryPolicyTest {
    private static final long RECEIPT_SEQUENCE = 10L;
    private static final Instant NOW = Instant.parse("2026-07-13T18:00:00Z");

    @ParameterizedTest(name = "{0}")
    @MethodSource("decisions")
    void selectsTheExpectedActionAcrossEveryKindStateContextAndWatermark(DecisionCase decision) {
        AtomicBenefitReceipt receipt = receipt(decision.kind(), decision.state());

        assertThat(AtomicBenefitRecoveryPolicy.decide(
                decision.context(),
                decision.watermarkRelation().watermark,
                receipt
        )).isEqualTo(decision.expected());
    }

    @Test
    void tableCoversEveryInputCombinationExactlyOnce() {
        Set<DecisionInput> expected = new HashSet<>();
        for (Kind kind : Kind.values()) {
            for (State state : State.values()) {
                for (Context context : Context.values()) {
                    for (WatermarkRelation relation : WatermarkRelation.values()) {
                        expected.add(new DecisionInput(kind, state, context, relation));
                    }
                }
            }
        }

        Set<DecisionInput> actual = new HashSet<>();
        decisions().forEach(decision -> actual.add(new DecisionInput(
                decision.kind(),
                decision.state(),
                decision.context(),
                decision.watermarkRelation()
        )));

        assertThat(actual).hasSize(Kind.values().length
                * State.values().length
                * Context.values().length
                * WatermarkRelation.values().length);
        assertThat(actual).containsExactlyInAnyOrderElementsOf(expected);
    }

    @Test
    void rejectsNegativeWatermarksAndNullInputs() {
        AtomicBenefitReceipt receipt = receipt(Kind.KIT_CLAIM, State.PREPARED);

        assertThatThrownBy(() -> AtomicBenefitRecoveryPolicy.decide(Context.FRESH_JOIN, -1L, receipt))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> AtomicBenefitRecoveryPolicy.decide(null, 0L, receipt))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> AtomicBenefitRecoveryPolicy.decide(Context.FRESH_JOIN, 0L, null))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void ambiguousPlayerDataAlwaysQuarantinesBeforeMarkerInference() {
        for (State state : Set.of(State.APPLIED, State.COMMITTED)) {
            AtomicBenefitReceipt receipt = receipt(Kind.KIT_CLAIM, state, true);
            for (Context context : Context.values()) {
                for (WatermarkRelation relation : WatermarkRelation.values()) {
                    assertThat(AtomicBenefitRecoveryPolicy.decide(
                            context,
                            relation.watermark,
                            receipt
                    )).isEqualTo(QUARANTINE);
                }
            }
        }
    }

    private static Stream<DecisionCase> decisions() {
        Stream.Builder<DecisionCase> cases = Stream.builder();
        for (Kind kind : Kind.values()) {
            for (State state : State.values()) {
                for (Context context : Context.values()) {
                    for (WatermarkRelation relation : WatermarkRelation.values()) {
                        cases.add(new DecisionCase(
                                kind,
                                state,
                                context,
                                relation,
                                expectedAction(state, context, relation.markerPersisted)
                        ));
                    }
                }
            }
        }
        return cases.build();
    }

    private static Action expectedAction(State state, Context context, boolean markerPersisted) {
        return switch (state) {
            case PREPARED -> markerPersisted ? QUARANTINE : CANCEL_AND_LOAD;
            case APPLYING -> markerPersisted || context == Context.CURRENT_SESSION
                    ? QUARANTINE
                    : CANCEL_AND_LOAD;
            case APPLIED -> {
                if (!markerPersisted) {
                    yield context == Context.FRESH_JOIN ? REAPPLY_AND_RESUME : QUARANTINE;
                }
                yield context == Context.FRESH_JOIN
                        ? FINALIZE_SETTLE_LOAD
                        : FINALIZE_PROVISIONAL_LOAD;
            }
            case COMMITTED -> {
                if (!markerPersisted) {
                    yield context == Context.FRESH_JOIN ? REAPPLY_AND_RESUME : QUARANTINE;
                }
                yield context == Context.FRESH_JOIN ? SETTLE_LOAD : LOAD_PROVISIONAL;
            }
            case RECOVERING -> !markerPersisted && context == Context.FRESH_JOIN
                    ? REAPPLY_AND_RESUME
                    : QUARANTINE;
            case SETTLED, CANCELLED -> LOAD;
        };
    }

    private static AtomicBenefitReceipt receipt(Kind kind, State state) {
        return receipt(kind, state, false);
    }

    private static AtomicBenefitReceipt receipt(
            Kind kind,
            State state,
            boolean playerDataAmbiguous
    ) {
        long kitCooldown = kind == Kind.KIT_CLAIM ? 3_600L : 0L;
        LocalDate boostDate = kind == Kind.BOOST_USE ? LocalDate.parse("2026-07-13") : null;
        int boostMaxUses = kind == Kind.BOOST_USE ? 3 : 0;
        boolean shop = kind == Kind.SHOP_MATERIAL_PURCHASE || kind == Kind.SHOP_POTION_PURCHASE;
        int shopQuantity = shop ? 2 : 0;
        int shopPrice = shop ? 5 : 0;
        String shopCurrency = shop ? "DIAMOND" : null;
        Instant applyingAt = switch (state) {
            case PREPARED, CANCELLED -> null;
            default -> NOW.plusSeconds(1);
        };
        Instant appliedAt = switch (state) {
            case APPLIED, COMMITTED, RECOVERING, SETTLED -> NOW.plusSeconds(2);
            default -> null;
        };
        Instant committedAt = switch (state) {
            case COMMITTED, SETTLED -> NOW.plusSeconds(3);
            default -> null;
        };
        Instant recoveringAt = state == State.RECOVERING ? NOW.plusSeconds(3) : null;
        Instant settledAt = state == State.SETTLED ? NOW.plusSeconds(4) : null;
        Instant cancelledAt = state == State.CANCELLED ? NOW.plusSeconds(1) : null;
        Integer resultCount = committedAt == null ? null : 1;

        return new AtomicBenefitReceipt(
                UUID.nameUUIDFromBytes((kind + ":" + state).getBytes()),
                RECEIPT_SEQUENCE,
                kind,
                state,
                UUID.fromString("00000000-0000-0000-0000-000000000202"),
                "miner",
                "starter",
                "default",
                "fingerprint",
                new byte[]{4, 8, 15, 16, 23, 42},
                1,
                kitCooldown,
                boostDate,
                boostMaxUses,
                shopQuantity,
                shopPrice,
                shopCurrency,
                resultCount,
                playerDataAmbiguous,
                NOW,
                applyingAt,
                appliedAt,
                committedAt,
                recoveringAt,
                settledAt,
                cancelledAt
        );
    }

    private enum WatermarkRelation {
        RECEIPT_ABOVE_WATERMARK(RECEIPT_SEQUENCE - 1L, false),
        AT_WATERMARK(RECEIPT_SEQUENCE, true),
        RECEIPT_BELOW_WATERMARK(RECEIPT_SEQUENCE + 1L, true);

        private final long watermark;
        private final boolean markerPersisted;

        WatermarkRelation(long watermark, boolean markerPersisted) {
            this.watermark = watermark;
            this.markerPersisted = markerPersisted;
        }
    }

    private record DecisionInput(
            Kind kind,
            State state,
            Context context,
            WatermarkRelation watermarkRelation
    ) {
    }

    private record DecisionCase(
            Kind kind,
            State state,
            Context context,
            WatermarkRelation watermarkRelation,
            Action expected
    ) {
    }
}
