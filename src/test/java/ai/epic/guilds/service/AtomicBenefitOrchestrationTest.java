package ai.epic.guilds.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ai.epic.guilds.service.AtomicBenefitOrchestration.CancellationAction;
import ai.epic.guilds.service.AtomicBenefitOrchestration.PrepareAcknowledgementAction;
import ai.epic.guilds.service.AtomicBenefitOrchestration.ReplayMode;
import ai.epic.guilds.service.AtomicBenefitOrchestration.TerminalAction;
import ai.epic.guilds.storage.AtomicBenefitReceipt;
import ai.epic.guilds.storage.AtomicBenefitReceiptCommitResult;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/**
 * Covers {@link AtomicBenefitOrchestration}'s pure decisions for the live Kit, Boost and shop paths:
 * replay and publication of a commit, prepare acknowledgements, cancellation, and when a committed
 * benefit of each kind is settled in the session that made it rather than at the next login.
 */
class AtomicBenefitOrchestrationTest {
    @Test
    void suppliedOperationIdIsThreadedWithoutGeneratingReplacement() {
        UUID requested = UUID.fromString("00000000-0000-0000-0000-000000000101");

        assertThat(AtomicBenefitOrchestration.resolveOperationId(
                requested,
                () -> {
                    throw new AssertionError("must not replace a caller operation ID");
                }
        )).isEqualTo(requested);
    }

    @Test
    void internalOperationGeneratesFreshId() {
        UUID generated = UUID.fromString("00000000-0000-0000-0000-000000000202");

        assertThat(AtomicBenefitOrchestration.resolveOperationId(null, () -> generated))
                .isEqualTo(generated);
    }

    @Test
    void completionPublishesOnlyItsFirstTerminalResult() {
        List<String> results = new ArrayList<>();
        Consumer<String> completion = AtomicBenefitOrchestration.once(results::add);

        completion.accept("success");
        completion.accept("late-recovery-failure");
        completion.accept("duplicate-success");

        assertThat(results).containsExactly("success");
    }

    @Test
    void throwingCompletionIsStillConsumedExactlyOnce() {
        AtomicInteger attempts = new AtomicInteger();
        Consumer<String> completion = AtomicBenefitOrchestration.once(ignored -> {
            attempts.incrementAndGet();
            throw new IllegalStateException("callback failed");
        });

        assertThatThrownBy(() -> completion.accept("first"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("callback failed");
        completion.accept("second");

        assertThat(attempts).hasValue(1);
    }

    @Test
    void activeCommitReplayStillPublishesAfterLostAcknowledgement() {
        assertThat(AtomicBenefitOrchestration.activeCommitAction(
                AtomicBenefitReceiptCommitResult.Outcome.COMMITTED,
                AtomicBenefitReceipt.State.COMMITTED
        )).isEqualTo(TerminalAction.PUBLISH_AND_COMPLETE);
        assertThat(AtomicBenefitOrchestration.activeCommitAction(
                AtomicBenefitReceiptCommitResult.Outcome.REPLAYED,
                AtomicBenefitReceipt.State.COMMITTED
        )).isEqualTo(TerminalAction.PUBLISH_AND_COMPLETE);
    }

    @Test
    void alreadySettledActiveCommitReplayCompletesWithoutLatePublication() {
        assertThat(AtomicBenefitOrchestration.activeCommitAction(
                AtomicBenefitReceiptCommitResult.Outcome.REPLAYED,
                AtomicBenefitReceipt.State.SETTLED
        )).isEqualTo(TerminalAction.COMPLETE_WITHOUT_PUBLICATION);
    }

    @Test
    void invalidActiveCommitNeverPublishesSuccess() {
        for (AtomicBenefitReceiptCommitResult.Outcome outcome
                : AtomicBenefitReceiptCommitResult.Outcome.values()) {
            for (AtomicBenefitReceipt.State state : AtomicBenefitReceipt.State.values()) {
                boolean valid = (outcome == AtomicBenefitReceiptCommitResult.Outcome.COMMITTED
                        || outcome == AtomicBenefitReceiptCommitResult.Outcome.REPLAYED)
                        && state == AtomicBenefitReceipt.State.COMMITTED;
                boolean settledReplay = outcome == AtomicBenefitReceiptCommitResult.Outcome.REPLAYED
                        && state == AtomicBenefitReceipt.State.SETTLED;
                assertThat(AtomicBenefitOrchestration.activeCommitAction(outcome, state))
                        .as("%s receipt in %s", outcome, state)
                        .isEqualTo(valid
                                ? TerminalAction.PUBLISH_AND_COMPLETE
                                : settledReplay
                                        ? TerminalAction.COMPLETE_WITHOUT_PUBLICATION
                                        : TerminalAction.RECOVERY_REQUIRED);
            }
        }
    }

    @Test
    void trustedTerminalReplayCompletesWithoutRepeatingPublication() {
        assertThat(AtomicBenefitOrchestration.trustedReplayAction(
                AtomicBenefitReceipt.State.COMMITTED
        )).isEqualTo(TerminalAction.COMPLETE_WITHOUT_PUBLICATION);
        assertThat(AtomicBenefitOrchestration.trustedReplayAction(
                AtomicBenefitReceipt.State.SETTLED
        )).isEqualTo(TerminalAction.COMPLETE_WITHOUT_PUBLICATION);
        assertThat(AtomicBenefitOrchestration.trustedReplayAction(
                AtomicBenefitReceipt.State.CANCELLED
        )).isEqualTo(TerminalAction.CANCELLED);
        assertThat(AtomicBenefitOrchestration.trustedReplayAction(
                AtomicBenefitReceipt.State.PREPARED
        )).isEqualTo(TerminalAction.IN_PROGRESS);
    }

    @Test
    void trustedNonterminalReplayRequiresRecoveryInsteadOfRepeatingEffect() {
        assertThat(List.of(
                AtomicBenefitReceipt.State.APPLYING,
                AtomicBenefitReceipt.State.APPLIED,
                AtomicBenefitReceipt.State.RECOVERING
        )).allSatisfy(state -> assertThat(AtomicBenefitOrchestration.trustedReplayAction(state))
                .isEqualTo(TerminalAction.RECOVERY_REQUIRED));
    }

    @Test
    void lostPrepareAcknowledgementOnlyResumesTheExactPreparedReceipt() {
        AtomicBenefitOrchestration.PrepareIntent intent = kitIntent("starter");
        AtomicBenefitReceipt prepared = receipt(
                intent, AtomicBenefitReceipt.State.PREPARED, false);

        assertThat(AtomicBenefitOrchestration.prepareAcknowledgementAction(
                intent, prepared, null
        )).isEqualTo(PrepareAcknowledgementAction.CONTINUE_PREPARED);
        assertThat(AtomicBenefitOrchestration.prepareAcknowledgementAction(
                intent, null, null
        )).isEqualTo(PrepareAcknowledgementAction.RELEASE_STORAGE_ERROR);
        assertThat(AtomicBenefitOrchestration.prepareAcknowledgementAction(
                intent, prepared, new IllegalStateException("lookup failed")
        )).isEqualTo(PrepareAcknowledgementAction.QUARANTINE_RECOVERY_REQUIRED);
        assertThat(AtomicBenefitOrchestration.prepareAcknowledgementAction(
                kitIntent("different-kit"), prepared, null
        )).isEqualTo(PrepareAcknowledgementAction.RELEASE_OPERATION_ID_CONFLICT);
    }

    @Test
    void lostPrepareAcknowledgementQuarantinesUnsafeStateButAcceptsSafeTerminalReplay() {
        AtomicBenefitOrchestration.PrepareIntent intent = kitIntent("starter");

        assertThat(AtomicBenefitOrchestration.prepareAcknowledgementAction(
                intent,
                receipt(intent, AtomicBenefitReceipt.State.APPLIED, false),
                null
        )).isEqualTo(PrepareAcknowledgementAction.QUARANTINE_RECOVERY_REQUIRED);
        assertThat(AtomicBenefitOrchestration.prepareAcknowledgementAction(
                intent,
                receipt(intent, AtomicBenefitReceipt.State.COMMITTED, false),
                null
        )).isEqualTo(PrepareAcknowledgementAction.COMPLETE_REPLAY);
        assertThat(AtomicBenefitOrchestration.prepareAcknowledgementAction(
                intent,
                receipt(intent, AtomicBenefitReceipt.State.COMMITTED, true),
                null
        )).isEqualTo(PrepareAcknowledgementAction.QUARANTINE_RECOVERY_REQUIRED);
    }

    @Test
    void reconnectReplaySelectsReplacementSession() {
        Session disconnected = new Session("old", false);
        Session replacement = new Session("new", true);

        assertThat(AtomicBenefitOrchestration.replayTarget(
                ReplayMode.CURRENT_SESSION,
                disconnected,
                replacement,
                Session::connected
        )).isSameAs(replacement);
        assertThat(AtomicBenefitOrchestration.replayTarget(
                ReplayMode.REPLACEMENT_SESSION_ONLY,
                disconnected,
                replacement,
                Session::connected
        )).isSameAs(replacement);
    }

    @Test
    void gateAndBufferReleaseBeforeReplayingToReplacementSession() {
        AtomicBoolean bufferActive = new AtomicBoolean(true);
        AtomicBoolean gateActive = new AtomicBoolean(true);
        Session disconnected = new Session("old", false);
        Session replacement = new Session("new", true);
        List<Session> replayed = new ArrayList<>();

        AtomicBenefitOrchestration.releaseAndReplay(
                ReplayMode.CURRENT_SESSION,
                () -> bufferActive.set(false),
                () -> gateActive.set(false),
                disconnected,
                () -> {
                    assertThat(bufferActive).isFalse();
                    assertThat(gateActive).isFalse();
                    return replacement;
                },
                Session::connected,
                session -> {
                    assertThat(bufferActive).isFalse();
                    assertThat(gateActive).isFalse();
                    replayed.add(session);
                }
        );

        assertThat(replayed).containsExactly(replacement);
    }

    @Test
    void mutationGateReleasesEvenIfProgressBufferReleaseThrows() {
        AtomicBoolean gateActive = new AtomicBoolean(true);

        assertThatThrownBy(() -> AtomicBenefitOrchestration.releaseAndReplay(
                ReplayMode.CURRENT_SESSION,
                () -> {
                    throw new IllegalStateException("buffer release failed");
                },
                () -> gateActive.set(false),
                new Session("old", false),
                () -> new Session("new", true),
                Session::connected,
                ignored -> {
                }
        )).isInstanceOf(IllegalStateException.class)
                .hasMessage("buffer release failed");

        assertThat(gateActive).isFalse();
    }

    @Test
    void normalReleasePrefersExpectedCurrentSession() {
        Session expected = new Session("expected", true);
        Session replacement = new Session("unexpected", true);

        assertThat(AtomicBenefitOrchestration.replayTarget(
                ReplayMode.CURRENT_SESSION,
                expected,
                replacement,
                Session::connected
        )).isSameAs(expected);
        assertThat(AtomicBenefitOrchestration.replayTarget(
                ReplayMode.REPLACEMENT_SESSION_ONLY,
                expected,
                expected,
                Session::connected
        )).isNull();
    }

    @Test
    void replayDisabledOrWithoutConnectedSessionSelectsNothing() {
        Session disconnected = new Session("old", false);

        assertThat(AtomicBenefitOrchestration.replayTarget(
                ReplayMode.NONE,
                disconnected,
                new Session("new", true),
                Session::connected
        )).isNull();
        assertThat(AtomicBenefitOrchestration.replayTarget(
                ReplayMode.CURRENT_SESSION,
                disconnected,
                null,
                Session::connected
        )).isNull();
    }

    @Test
    void cancellationStorageFailureRequiresQuarantineOutcome() {
        assertThat(AtomicBenefitOrchestration.cancellationAction(null))
                .isEqualTo(CancellationAction.RELEASE_AND_REPORT_CANCELLED);
        assertThat(AtomicBenefitOrchestration.cancellationAction(
                new IllegalStateException("SQLite unavailable")
        )).isEqualTo(CancellationAction.QUARANTINE_AND_REPORT_RECOVERY_REQUIRED);
    }

    @Test
    void successfulCancellationReleasesBeforeReportingCancelled() {
        List<String> actions = new ArrayList<>();

        AtomicBenefitOrchestration.finishCancellation(
                null,
                () -> actions.add("release"),
                () -> actions.add("quarantine"),
                action -> actions.add("complete:" + action)
        );

        assertThat(actions).containsExactly(
                "release",
                "complete:" + CancellationAction.RELEASE_AND_REPORT_CANCELLED
        );
    }

    @Test
    void failedCancellationReportsRecoveryEvenIfQuarantineThrows() {
        List<CancellationAction> completions = new ArrayList<>();

        assertThatThrownBy(() -> AtomicBenefitOrchestration.finishCancellation(
                new IllegalStateException("SQLite unavailable"),
                () -> {
                    throw new AssertionError("must not release a failed cancellation");
                },
                () -> {
                    throw new IllegalStateException("quarantine failed");
                },
                completions::add
        )).isInstanceOf(IllegalStateException.class)
                .hasMessage("quarantine failed");

        assertThat(completions)
                .containsExactly(CancellationAction.QUARANTINE_AND_REPORT_RECOVERY_REQUIRED);
    }

    @Test
    void everyKindOfBenefitIsSettledInSessionOnlyOnceItsSaveIsConfirmed() {
        for (AtomicBenefitOrchestration.PrepareIntent intent : List.of(
                kitIntent("starter"), boostIntent(), shopIntent(false), shopIntent(true))) {
            String kind = intent.kind().name();
            AtomicBenefitReceipt committed = receipt(intent, AtomicBenefitReceipt.State.COMMITTED, false);
            long sequence = committed.playerSequence();

            // 1. Committed after a confirmed save, in the same session: settled now.
            assertThat(AtomicBenefitOrchestration.settlesInSession(committed, true, sequence, sequence, false))
                    .as("%s settled in session", kind).isTrue();

            // 2. The player-data save failed: it stays ambiguous and is never settled in session;
            //    the next login's recovery reviews it.
            AtomicBenefitReceipt ambiguous = receipt(intent, AtomicBenefitReceipt.State.COMMITTED, true);
            assertThat(AtomicBenefitOrchestration.settlesInSession(ambiguous, true, sequence, sequence, false))
                    .as("%s with ambiguous player data", kind).isFalse();
            assertThat(AtomicBenefitRecoveryPolicy.decide(
                    AtomicBenefitRecoveryPolicy.Context.FRESH_JOIN, sequence, ambiguous))
                    .isEqualTo(AtomicBenefitRecoveryPolicy.Action.QUARANTINE);

            // 3. Already settled: never settled again, and only loaded at the next login.
            AtomicBenefitReceipt settled = receipt(intent, AtomicBenefitReceipt.State.SETTLED, false);
            assertThat(AtomicBenefitOrchestration.settlesInSession(settled, true, sequence, sequence, false))
                    .as("%s settled twice", kind).isFalse();
            assertThat(AtomicBenefitRecoveryPolicy.decide(
                    AtomicBenefitRecoveryPolicy.Context.FRESH_JOIN, sequence, settled))
                    .isEqualTo(AtomicBenefitRecoveryPolicy.Action.LOAD);

            // 4. A crash, a disconnect or an unconfirmed save before the in-session settle: it
            //    stays committed, and the next login settles it once or applies it again exactly.
            assertThat(AtomicBenefitOrchestration.settlesInSession(committed, false, sequence, sequence, false))
                    .as("%s after the session changed", kind).isFalse();
            assertThat(AtomicBenefitOrchestration.settlesInSession(committed, true, sequence - 1, sequence, false))
                    .as("%s without this session's confirmed save", kind).isFalse();
            assertThat(AtomicBenefitOrchestration.settlesInSession(committed, true, sequence, sequence - 1, false))
                    .as("%s with a live marker behind it", kind).isFalse();
            assertThat(AtomicBenefitOrchestration.settlesInSession(committed, true, sequence, sequence, true))
                    .as("%s with a malformed marker", kind).isFalse();
            assertThat(AtomicBenefitRecoveryPolicy.decide(
                    AtomicBenefitRecoveryPolicy.Context.FRESH_JOIN, sequence, committed))
                    .isEqualTo(AtomicBenefitRecoveryPolicy.Action.SETTLE_LOAD);
            assertThat(AtomicBenefitRecoveryPolicy.decide(
                    AtomicBenefitRecoveryPolicy.Context.FRESH_JOIN, sequence - 1, committed))
                    .isEqualTo(AtomicBenefitRecoveryPolicy.Action.REAPPLY_AND_RESUME);
        }
    }

    private AtomicBenefitOrchestration.PrepareIntent boostIntent() {
        return new AtomicBenefitOrchestration.PrepareIntent(
                UUID.fromString("00000000-0000-0000-0000-000000000305"),
                AtomicBenefitReceipt.Kind.BOOST_USE,
                UUID.fromString("00000000-0000-0000-0000-000000000404"),
                "miner",
                "haste",
                null,
                new byte[] {1, 2, 3, 4},
                1,
                0L,
                java.time.LocalDate.parse("2026-07-13"),
                3,
                0,
                0,
                null,
                Instant.parse("2026-07-13T20:00:00Z")
        );
    }

    private AtomicBenefitOrchestration.PrepareIntent shopIntent(boolean potion) {
        return new AtomicBenefitOrchestration.PrepareIntent(
                UUID.fromString(potion
                        ? "00000000-0000-0000-0000-000000000307"
                        : "00000000-0000-0000-0000-000000000306"),
                potion ? AtomicBenefitReceipt.Kind.SHOP_POTION_PURCHASE : AtomicBenefitReceipt.Kind.SHOP_MATERIAL_PURCHASE,
                UUID.fromString("00000000-0000-0000-0000-000000000404"),
                potion ? "alchemist" : "miner",
                potion ? "POTION" : "COBBLESTONE",
                potion ? "SWIFTNESS" : null,
                new byte[] {1, 2, 3, 4},
                0,
                0L,
                null,
                0,
                potion ? 1 : 90,
                potion ? 2 : 1,
                "DIAMOND",
                Instant.parse("2026-07-13T20:00:00Z")
        );
    }

    private record Session(String name, boolean connected) {
    }

    private AtomicBenefitOrchestration.PrepareIntent kitIntent(String subject) {
        return new AtomicBenefitOrchestration.PrepareIntent(
                UUID.fromString("00000000-0000-0000-0000-000000000303"),
                AtomicBenefitReceipt.Kind.KIT_CLAIM,
                UUID.fromString("00000000-0000-0000-0000-000000000404"),
                "miner",
                subject,
                null,
                new byte[] {1, 2, 3, 4},
                2,
                3_600L,
                null,
                0,
                0,
                0,
                null,
                Instant.parse("2026-07-13T20:00:00Z")
        );
    }

    private AtomicBenefitReceipt receipt(
            AtomicBenefitOrchestration.PrepareIntent intent,
            AtomicBenefitReceipt.State state,
            boolean playerDataAmbiguous
    ) {
        Instant applyingAt = switch (state) {
            case APPLYING, APPLIED, COMMITTED, RECOVERING, SETTLED ->
                    intent.preparedAt().plusSeconds(1);
            case PREPARED, CANCELLED -> null;
        };
        Instant appliedAt = switch (state) {
            case APPLIED, COMMITTED, RECOVERING, SETTLED ->
                    intent.preparedAt().plusSeconds(2);
            case PREPARED, APPLYING, CANCELLED -> null;
        };
        Instant committedAt = switch (state) {
            case COMMITTED, SETTLED -> intent.preparedAt().plusSeconds(3);
            case PREPARED, APPLYING, APPLIED, RECOVERING, CANCELLED -> null;
        };
        return new AtomicBenefitReceipt(
                intent.operationId(),
                1L,
                intent.kind(),
                state,
                intent.playerId(),
                intent.guildId(),
                intent.subject(),
                intent.variant(),
                "request-fingerprint",
                intent.payload(),
                intent.requiredLevel(),
                intent.kitCooldownSeconds(),
                intent.boostDate(),
                intent.boostMaxUses(),
                intent.shopQuantity(),
                intent.shopPrice(),
                intent.shopCurrency(),
                committedAt == null ? null : 1,
                playerDataAmbiguous,
                intent.preparedAt(),
                applyingAt,
                appliedAt,
                committedAt,
                state == AtomicBenefitReceipt.State.RECOVERING
                        ? intent.preparedAt().plusSeconds(3)
                        : null,
                state == AtomicBenefitReceipt.State.SETTLED
                        ? intent.preparedAt().plusSeconds(4)
                        : null,
                state == AtomicBenefitReceipt.State.CANCELLED
                        ? intent.preparedAt().plusSeconds(1)
                        : null
        );
    }
}
