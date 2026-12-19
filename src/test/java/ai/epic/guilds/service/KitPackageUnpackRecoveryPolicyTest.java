package ai.epic.guilds.service;

import static ai.epic.guilds.service.KitPackageUnpackRecoveryPolicy.Action.CANCEL_AND_LOAD;
import static ai.epic.guilds.service.KitPackageUnpackRecoveryPolicy.Action.CLEAR_MARKER_AND_LOAD;
import static ai.epic.guilds.service.KitPackageUnpackRecoveryPolicy.Action.LOAD;
import static ai.epic.guilds.service.KitPackageUnpackRecoveryPolicy.Action.MARK_APPLIED_REMARK_AND_RETAIN;
import static ai.epic.guilds.service.KitPackageUnpackRecoveryPolicy.Action.MARK_APPLIED_SETTLE_CLEAR_MARKER_AND_LOAD;
import static ai.epic.guilds.service.KitPackageUnpackRecoveryPolicy.Action.QUARANTINE;
import static ai.epic.guilds.service.KitPackageUnpackRecoveryPolicy.Action.REAPPLY_PLANNED_AND_RETAIN;
import static ai.epic.guilds.service.KitPackageUnpackRecoveryPolicy.Action.REMARK_AND_RETAIN;
import static ai.epic.guilds.service.KitPackageUnpackRecoveryPolicy.Action.SETTLE_CLEAR_MARKER_AND_LOAD;
import static ai.epic.guilds.service.KitPackageUnpackRecoveryPolicy.Context.CURRENT_SESSION;
import static ai.epic.guilds.service.KitPackageUnpackRecoveryPolicy.Context.FRESH_JOIN;
import static ai.epic.guilds.service.KitPackageUnpackRecoveryPolicy.InventoryObservation.ORIGINAL;
import static ai.epic.guilds.service.KitPackageUnpackRecoveryPolicy.InventoryObservation.OTHER;
import static ai.epic.guilds.service.KitPackageUnpackRecoveryPolicy.InventoryObservation.PLANNED;
import static ai.epic.guilds.service.KitPackageUnpackRecoveryPolicy.MarkerObservation.ABSENT;
import static ai.epic.guilds.service.KitPackageUnpackRecoveryPolicy.MarkerObservation.MATCHING;
import static ai.epic.guilds.service.KitPackageUnpackRecoveryPolicy.MarkerObservation.MALFORMED;
import static ai.epic.guilds.service.KitPackageUnpackRecoveryPolicy.MarkerObservation.MISMATCHED;
import static ai.epic.guilds.storage.KitPackageUnpackReceipt.State.APPLIED;
import static ai.epic.guilds.storage.KitPackageUnpackReceipt.State.CANCELLED;
import static ai.epic.guilds.storage.KitPackageUnpackReceipt.State.PREPARED;
import static ai.epic.guilds.storage.KitPackageUnpackReceipt.State.SETTLED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ai.epic.guilds.service.KitPackageUnpackRecoveryPolicy.Action;
import ai.epic.guilds.service.KitPackageUnpackRecoveryPolicy.Context;
import ai.epic.guilds.service.KitPackageUnpackRecoveryPolicy.InventoryObservation;
import ai.epic.guilds.service.KitPackageUnpackRecoveryPolicy.MarkerObservation;
import ai.epic.guilds.storage.KitPackageUnpackReceipt.State;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

class KitPackageUnpackRecoveryPolicyTest {
    private static final List<DecisionCase> DECISIONS = decisionTable();

    @ParameterizedTest(name = "{0}")
    @MethodSource("decisions")
    void selectsTheExpectedRecoveryAction(DecisionCase decision) {
        assertThat(KitPackageUnpackRecoveryPolicy.decide(
                decision.context(),
                decision.marker(),
                decision.inventory(),
                decision.receiptState()
        )).isEqualTo(decision.action());
    }

    @Test
    void tableCoversEveryContextMarkerInventoryAndNullableReceiptStateExactlyOnce() {
        Set<DecisionInput> expected = new HashSet<>();
        for (Context context : Context.values()) {
            for (MarkerObservation marker : MarkerObservation.values()) {
                for (InventoryObservation inventory : InventoryObservation.values()) {
                    expected.add(new DecisionInput(context, marker, inventory, null));
                    for (State state : State.values()) {
                        expected.add(new DecisionInput(context, marker, inventory, state));
                    }
                }
            }
        }

        Set<DecisionInput> actual = new HashSet<>();
        DECISIONS.forEach(decision -> actual.add(new DecisionInput(
                decision.context(),
                decision.marker(),
                decision.inventory(),
                decision.receiptState()
        )));

        assertThat(actual).hasSameSizeAs(DECISIONS);
        assertThat(actual).containsExactlyInAnyOrderElementsOf(expected);
    }

    @Test
    void rejectsNullRequiredObservations() {
        assertThatThrownBy(() -> KitPackageUnpackRecoveryPolicy.decide(
                null, ABSENT, ORIGINAL, PREPARED
        )).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> KitPackageUnpackRecoveryPolicy.decide(
                FRESH_JOIN, null, ORIGINAL, PREPARED
        )).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> KitPackageUnpackRecoveryPolicy.decide(
                FRESH_JOIN, ABSENT, null, PREPARED
        )).isInstanceOf(NullPointerException.class);
    }

    private static Stream<DecisionCase> decisions() {
        return DECISIONS.stream();
    }

    private static List<DecisionCase> decisionTable() {
        List<DecisionCase> decisions = new ArrayList<>();
        for (Context context : Context.values()) {
            for (MarkerObservation marker : MarkerObservation.values()) {
                for (InventoryObservation inventory : InventoryObservation.values()) {
                    decisions.add(decision(
                            context,
                            marker,
                            inventory,
                            null,
                            marker == ABSENT ? LOAD : QUARANTINE
                    ));

                    for (State terminal : List.of(SETTLED, CANCELLED)) {
                        decisions.add(decision(
                                context,
                                marker,
                                inventory,
                                terminal,
                                terminalAction(terminal, marker)
                        ));
                    }

                    for (State active : List.of(PREPARED, APPLIED)) {
                        decisions.add(decision(
                                context,
                                marker,
                                inventory,
                                active,
                                activeAction(context, marker, inventory, active)
                        ));
                    }
                }
            }
        }
        return List.copyOf(decisions);
    }

    private static Action terminalAction(State state, MarkerObservation marker) {
        if (state == CANCELLED) {
            return marker == ABSENT ? LOAD : QUARANTINE;
        }
        return switch (marker) {
            case ABSENT -> LOAD;
            case MATCHING -> CLEAR_MARKER_AND_LOAD;
            case MALFORMED, MISMATCHED -> QUARANTINE;
        };
    }

    private static Action activeAction(
            Context context,
            MarkerObservation marker,
            InventoryObservation inventory,
            State state
    ) {
        if (context == CURRENT_SESSION) {
            return QUARANTINE;
        }
        return switch (marker) {
            case MALFORMED, MISMATCHED -> QUARANTINE;
            case MATCHING -> state == PREPARED
                    ? MARK_APPLIED_SETTLE_CLEAR_MARKER_AND_LOAD
                    : SETTLE_CLEAR_MARKER_AND_LOAD;
            case ABSENT -> absentMarkerAction(state, inventory);
        };
    }

    private static Action absentMarkerAction(State state, InventoryObservation inventory) {
        if (inventory == OTHER) {
            return QUARANTINE;
        }
        return switch (state) {
            case PREPARED -> inventory == ORIGINAL
                    ? CANCEL_AND_LOAD
                    : MARK_APPLIED_REMARK_AND_RETAIN;
            case APPLIED -> inventory == ORIGINAL
                    ? REAPPLY_PLANNED_AND_RETAIN
                    : REMARK_AND_RETAIN;
            case SETTLED, CANCELLED -> throw new IllegalArgumentException("terminal receipt");
        };
    }

    private static DecisionCase decision(
            Context context,
            MarkerObservation marker,
            InventoryObservation inventory,
            State receiptState,
            Action action
    ) {
        return new DecisionCase(context, marker, inventory, receiptState, action);
    }

    private record DecisionInput(
            Context context,
            MarkerObservation marker,
            InventoryObservation inventory,
            State receiptState
    ) {
    }

    private record DecisionCase(
            Context context,
            MarkerObservation marker,
            InventoryObservation inventory,
            State receiptState,
            Action action
    ) {
    }
}
