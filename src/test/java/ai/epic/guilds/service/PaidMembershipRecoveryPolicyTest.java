package ai.epic.guilds.service;

import static ai.epic.guilds.service.PaidMembershipRecoveryPolicy.Action.CANCEL_AND_LOAD;
import static ai.epic.guilds.service.PaidMembershipRecoveryPolicy.Action.CLEAR_MARKER_LOAD;
import static ai.epic.guilds.service.PaidMembershipRecoveryPolicy.Action.FINALIZE_PROVISIONAL_LOAD;
import static ai.epic.guilds.service.PaidMembershipRecoveryPolicy.Action.FINALIZE_SETTLE_LOAD;
import static ai.epic.guilds.service.PaidMembershipRecoveryPolicy.Action.LOAD;
import static ai.epic.guilds.service.PaidMembershipRecoveryPolicy.Action.LOAD_PROVISIONAL;
import static ai.epic.guilds.service.PaidMembershipRecoveryPolicy.Action.QUARANTINE;
import static ai.epic.guilds.service.PaidMembershipRecoveryPolicy.Action.REDEBIT_AND_RESUME;
import static ai.epic.guilds.service.PaidMembershipRecoveryPolicy.Action.SETTLE_LOAD;
import static ai.epic.guilds.service.PaidMembershipRecoveryPolicy.Context.CURRENT_SESSION;
import static ai.epic.guilds.service.PaidMembershipRecoveryPolicy.Context.FRESH_JOIN;
import static ai.epic.guilds.storage.PaidMembershipReceipt.State.CANCELLED;
import static ai.epic.guilds.storage.PaidMembershipReceipt.State.COMMITTED;
import static ai.epic.guilds.storage.PaidMembershipReceipt.State.DEBITED;
import static ai.epic.guilds.storage.PaidMembershipReceipt.State.APPLYING;
import static ai.epic.guilds.storage.PaidMembershipReceipt.State.PREPARED;
import static ai.epic.guilds.storage.PaidMembershipReceipt.State.RECOVERING;
import static ai.epic.guilds.storage.PaidMembershipReceipt.State.SETTLED;
import static org.assertj.core.api.Assertions.assertThat;

import ai.epic.guilds.service.PaidMembershipRecoveryPolicy.Action;
import ai.epic.guilds.service.PaidMembershipRecoveryPolicy.Context;
import ai.epic.guilds.storage.PaidMembershipReceipt.State;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

class PaidMembershipRecoveryPolicyTest {
    private static final List<DecisionCase> DECISIONS = List.of(
            decision(FRESH_JOIN, false, null, LOAD),
            decision(FRESH_JOIN, true, null, QUARANTINE),
            decision(CURRENT_SESSION, false, null, LOAD),
            decision(CURRENT_SESSION, true, null, QUARANTINE),

            decision(FRESH_JOIN, false, PREPARED, CANCEL_AND_LOAD),
            decision(FRESH_JOIN, true, PREPARED, QUARANTINE),
            decision(CURRENT_SESSION, false, PREPARED, CANCEL_AND_LOAD),
            decision(CURRENT_SESSION, true, PREPARED, QUARANTINE),

            decision(FRESH_JOIN, false, APPLYING, CANCEL_AND_LOAD),
            decision(FRESH_JOIN, true, APPLYING, QUARANTINE),
            decision(CURRENT_SESSION, false, APPLYING, CANCEL_AND_LOAD),
            decision(CURRENT_SESSION, true, APPLYING, QUARANTINE),

            decision(FRESH_JOIN, false, DEBITED, REDEBIT_AND_RESUME),
            decision(FRESH_JOIN, true, DEBITED, FINALIZE_SETTLE_LOAD),
            decision(CURRENT_SESSION, false, DEBITED, QUARANTINE),
            decision(CURRENT_SESSION, true, DEBITED, FINALIZE_PROVISIONAL_LOAD),

            decision(FRESH_JOIN, false, COMMITTED, REDEBIT_AND_RESUME),
            decision(FRESH_JOIN, true, COMMITTED, SETTLE_LOAD),
            decision(CURRENT_SESSION, false, COMMITTED, QUARANTINE),
            decision(CURRENT_SESSION, true, COMMITTED, LOAD_PROVISIONAL),

            decision(FRESH_JOIN, false, RECOVERING, QUARANTINE),
            decision(FRESH_JOIN, true, RECOVERING, QUARANTINE),
            decision(CURRENT_SESSION, false, RECOVERING, QUARANTINE),
            decision(CURRENT_SESSION, true, RECOVERING, QUARANTINE),

            decision(FRESH_JOIN, false, SETTLED, LOAD),
            decision(FRESH_JOIN, true, SETTLED, CLEAR_MARKER_LOAD),
            decision(CURRENT_SESSION, false, SETTLED, LOAD),
            decision(CURRENT_SESSION, true, SETTLED, CLEAR_MARKER_LOAD),

            decision(FRESH_JOIN, false, CANCELLED, LOAD),
            decision(FRESH_JOIN, true, CANCELLED, QUARANTINE),
            decision(CURRENT_SESSION, false, CANCELLED, LOAD),
            decision(CURRENT_SESSION, true, CANCELLED, QUARANTINE)
    );

    @ParameterizedTest(name = "{0}")
    @MethodSource("decisions")
    void selectsTheExpectedRecoveryAction(DecisionCase decision) {
        assertThat(PaidMembershipRecoveryPolicy.decide(
                decision.context(), decision.markerPresent(), decision.receiptState()))
                .isEqualTo(decision.action());
    }

    @Test
    void tableCoversEveryContextMarkerAndNullableReceiptStateExactlyOnce() {
        Set<DecisionInput> expected = new HashSet<>();
        for (Context context : Context.values()) {
            for (boolean markerPresent : List.of(false, true)) {
                expected.add(new DecisionInput(context, markerPresent, null));
                for (State state : State.values()) {
                    expected.add(new DecisionInput(context, markerPresent, state));
                }
            }
        }

        Set<DecisionInput> actual = new HashSet<>();
        DECISIONS.forEach(decision -> actual.add(new DecisionInput(
                decision.context(), decision.markerPresent(), decision.receiptState())));

        assertThat(actual).hasSameSizeAs(DECISIONS);
        assertThat(actual).containsExactlyInAnyOrderElementsOf(expected);
    }

    private static Stream<DecisionCase> decisions() {
        return DECISIONS.stream();
    }

    private static DecisionCase decision(
            Context context,
            boolean markerPresent,
            State receiptState,
            Action action
    ) {
        return new DecisionCase(context, markerPresent, receiptState, action);
    }

    private record DecisionInput(Context context, boolean markerPresent, State receiptState) {
    }

    private record DecisionCase(
            Context context,
            boolean markerPresent,
            State receiptState,
            Action action
    ) {
    }
}
