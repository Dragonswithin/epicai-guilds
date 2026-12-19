package ai.epic.guilds.service;

import ai.epic.guilds.storage.AtomicBenefitReceipt;
import ai.epic.guilds.storage.AtomicBenefitReceiptCommitResult;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Pure decisions shared by the live Kit, Boost, and Shop orchestration paths, among them when a
 * committed one is settled in the session that made it ({@link #settlesInSession}).
 *
 * <p>The receipt repository owns durable state. This class only decides how a
 * service invocation should publish that state to callbacks, events, and a
 * possibly replaced player session.</p>
 */
final class AtomicBenefitOrchestration {
    private AtomicBenefitOrchestration() {
    }

    static <T> Consumer<T> once(Consumer<? super T> completion) {
        Objects.requireNonNull(completion, "completion");
        AtomicBoolean completed = new AtomicBoolean();
        return value -> {
            if (completed.compareAndSet(false, true)) {
                completion.accept(value);
            }
        };
    }

    static UUID resolveOperationId(UUID requestedOperationId, Supplier<UUID> generator) {
        Objects.requireNonNull(generator, "generator");
        return requestedOperationId == null
                ? Objects.requireNonNull(generator.get(), "generated operation ID")
                : requestedOperationId;
    }

    static CancellationAction cancellationAction(Throwable failure) {
        return failure == null
                ? CancellationAction.RELEASE_AND_REPORT_CANCELLED
                : CancellationAction.QUARANTINE_AND_REPORT_RECOVERY_REQUIRED;
    }

    static void finishCancellation(
            Throwable failure,
            Runnable releaseGate,
            Runnable quarantine,
            Consumer<CancellationAction> completion
    ) {
        Objects.requireNonNull(releaseGate, "releaseGate");
        Objects.requireNonNull(quarantine, "quarantine");
        Objects.requireNonNull(completion, "completion");
        CancellationAction action = cancellationAction(failure);
        try {
            if (action == CancellationAction.RELEASE_AND_REPORT_CANCELLED) {
                releaseGate.run();
            } else {
                quarantine.run();
            }
        } finally {
            completion.accept(action);
        }
    }

    /**
     * Whether a just-committed Kit claim, Boost use or shop purchase may be settled in the session
     * that made it: it is still {@code COMMITTED}, its player data is not ambiguous, the player is
     * still this session's, and both the watermark this session verified after its player-data
     * save and the live marker reach the receipt's sequence (and the marker is well formed).
     * Anything else is left to the next login's recovery, which settles a committed receipt once
     * ({@link AtomicBenefitRecoveryPolicy}); a settled receipt is never settled again.
     *
     * @param committed the receipt the commit returned
     * @param sameSession whether the player is still the session that made it
     * @param verifiedWatermark the watermark this session verified after its last confirmed save
     * @param liveWatermark the sequence in the player's live marker, 0 when absent
     * @param liveMarkerMalformed whether the live marker could not be read
     * @return true when the receipt may be settled now
     */
    static boolean settlesInSession(
            AtomicBenefitReceipt committed,
            boolean sameSession,
            long verifiedWatermark,
            long liveWatermark,
            boolean liveMarkerMalformed
    ) {
        return committed != null
                && committed.state() == AtomicBenefitReceipt.State.COMMITTED
                && !committed.playerDataAmbiguous()
                && sameSession
                && !liveMarkerMalformed
                && verifiedWatermark >= committed.playerSequence()
                && liveWatermark >= committed.playerSequence();
    }

    /**
     * Decides publication after the commit call made by the active service
     * invocation. A replayed commit acknowledgement still publishes: it can be
     * the successful retry after the first acknowledgement was lost, before
     * this invocation emitted its event or callback.
     */
    static TerminalAction activeCommitAction(
            AtomicBenefitReceiptCommitResult.Outcome outcome,
            AtomicBenefitReceipt.State receiptState
    ) {
        Objects.requireNonNull(outcome, "outcome");
        Objects.requireNonNull(receiptState, "receiptState");
        if ((outcome == AtomicBenefitReceiptCommitResult.Outcome.COMMITTED
                || outcome == AtomicBenefitReceiptCommitResult.Outcome.REPLAYED)
                && receiptState == AtomicBenefitReceipt.State.COMMITTED) {
            return TerminalAction.PUBLISH_AND_COMPLETE;
        }
        if (outcome == AtomicBenefitReceiptCommitResult.Outcome.REPLAYED
                && receiptState == AtomicBenefitReceipt.State.SETTLED) {
            return TerminalAction.COMPLETE_WITHOUT_PUBLICATION;
        }
        return TerminalAction.RECOVERY_REQUIRED;
    }

    /**
     * Decides a later trusted-call replay discovered before a new orchestration
     * begins. Terminal success is returned to the caller without re-emitting
     * the committed event or repeating the player-side effect.
     */
    static TerminalAction trustedReplayAction(AtomicBenefitReceipt.State receiptState) {
        Objects.requireNonNull(receiptState, "receiptState");
        return switch (receiptState) {
            case COMMITTED, SETTLED -> TerminalAction.COMPLETE_WITHOUT_PUBLICATION;
            case CANCELLED -> TerminalAction.CANCELLED;
            case PREPARED -> TerminalAction.IN_PROGRESS;
            case APPLYING, APPLIED, RECOVERING -> TerminalAction.RECOVERY_REQUIRED;
        };
    }

    static TerminalAction trustedReplayAction(AtomicBenefitReceipt receipt) {
        Objects.requireNonNull(receipt, "receipt");
        return receipt.playerDataAmbiguous()
                ? TerminalAction.RECOVERY_REQUIRED
                : trustedReplayAction(receipt.state());
    }

    /**
     * Classifies the receipt lookup made after both prepare acknowledgements
     * were lost. Only the exact receipt created by this invocation may resume;
     * a conflicting caller operation must never be cancelled or advanced.
     */
    static PrepareAcknowledgementAction prepareAcknowledgementAction(
            PrepareIntent intent,
            AtomicBenefitReceipt receipt,
            Throwable lookupFailure
    ) {
        Objects.requireNonNull(intent, "intent");
        if (lookupFailure != null) {
            return PrepareAcknowledgementAction.QUARANTINE_RECOVERY_REQUIRED;
        }
        if (receipt == null) {
            return PrepareAcknowledgementAction.RELEASE_STORAGE_ERROR;
        }
        if (!intent.matches(receipt)) {
            return PrepareAcknowledgementAction.RELEASE_OPERATION_ID_CONFLICT;
        }
        if (receipt.playerDataAmbiguous()) {
            return PrepareAcknowledgementAction.QUARANTINE_RECOVERY_REQUIRED;
        }
        return switch (receipt.state()) {
            case PREPARED -> PrepareAcknowledgementAction.CONTINUE_PREPARED;
            case COMMITTED, SETTLED, CANCELLED ->
                    PrepareAcknowledgementAction.COMPLETE_REPLAY;
            case APPLYING, APPLIED, RECOVERING ->
                    PrepareAcknowledgementAction.QUARANTINE_RECOVERY_REQUIRED;
        };
    }

    static <T> T replayTarget(
            ReplayMode mode,
            T expectedSession,
            T currentSession,
            Predicate<? super T> isConnectedCurrentSession
    ) {
        Objects.requireNonNull(mode, "mode");
        Objects.requireNonNull(isConnectedCurrentSession, "isConnectedCurrentSession");
        if (mode == ReplayMode.NONE) {
            return null;
        }
        if (mode == ReplayMode.CURRENT_SESSION
                && expectedSession != null
                && isConnectedCurrentSession.test(expectedSession)) {
            return expectedSession;
        }
        if (currentSession != null
                && currentSession != expectedSession
                && isConnectedCurrentSession.test(currentSession)) {
            return currentSession;
        }
        return null;
    }

    static <T> void releaseAndReplay(
            ReplayMode mode,
            Runnable releaseProgressBuffer,
            Runnable releaseMutationGate,
            T expectedSession,
            Supplier<? extends T> currentSession,
            Predicate<? super T> isConnectedCurrentSession,
            Consumer<? super T> replay
    ) {
        Objects.requireNonNull(releaseProgressBuffer, "releaseProgressBuffer");
        Objects.requireNonNull(releaseMutationGate, "releaseMutationGate");
        Objects.requireNonNull(currentSession, "currentSession");
        Objects.requireNonNull(replay, "replay");
        try {
            releaseProgressBuffer.run();
        } finally {
            releaseMutationGate.run();
        }
        if (mode == ReplayMode.NONE) {
            return;
        }
        T target = mode == ReplayMode.CURRENT_SESSION
                && expectedSession != null
                && isConnectedCurrentSession.test(expectedSession)
                ? expectedSession
                : replayTarget(
                        mode,
                        expectedSession,
                        currentSession.get(),
                        isConnectedCurrentSession
                );
        if (target != null) {
            replay.accept(target);
        }
    }

    enum CancellationAction {
        RELEASE_AND_REPORT_CANCELLED,
        QUARANTINE_AND_REPORT_RECOVERY_REQUIRED
    }

    enum PrepareAcknowledgementAction {
        CONTINUE_PREPARED,
        COMPLETE_REPLAY,
        RELEASE_STORAGE_ERROR,
        RELEASE_OPERATION_ID_CONFLICT,
        QUARANTINE_RECOVERY_REQUIRED
    }

    enum TerminalAction {
        PUBLISH_AND_COMPLETE,
        COMPLETE_WITHOUT_PUBLICATION,
        CANCELLED,
        IN_PROGRESS,
        RECOVERY_REQUIRED
    }

    enum ReplayMode {
        NONE,
        CURRENT_SESSION,
        REPLACEMENT_SESSION_ONLY
    }

    record PrepareIntent(
            UUID operationId,
            AtomicBenefitReceipt.Kind kind,
            UUID playerId,
            String guildId,
            String subject,
            String variant,
            byte[] payload,
            int requiredLevel,
            long kitCooldownSeconds,
            LocalDate boostDate,
            int boostMaxUses,
            int shopQuantity,
            int shopPrice,
            String shopCurrency,
            Instant preparedAt
    ) {
        PrepareIntent {
            Objects.requireNonNull(operationId, "operationId");
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(playerId, "playerId");
            Objects.requireNonNull(guildId, "guildId");
            Objects.requireNonNull(subject, "subject");
            Objects.requireNonNull(payload, "payload");
            Objects.requireNonNull(preparedAt, "preparedAt");
            payload = payload.clone();
        }

        @Override
        public byte[] payload() {
            return payload.clone();
        }

        boolean matches(AtomicBenefitReceipt receipt) {
            return receipt != null
                    && operationId.equals(receipt.operationId())
                    && kind == receipt.kind()
                    && playerId.equals(receipt.playerId())
                    && guildId.equals(receipt.guildId())
                    && subject.equals(receipt.subject())
                    && Objects.equals(variant, receipt.variant())
                    && Arrays.equals(payload, receipt.payload())
                    && requiredLevel == receipt.requiredLevel()
                    && kitCooldownSeconds == receipt.kitCooldownSeconds()
                    && Objects.equals(boostDate, receipt.boostDate())
                    && boostMaxUses == receipt.boostMaxUses()
                    && shopQuantity == receipt.shopQuantity()
                    && shopPrice == receipt.shopPrice()
                    && Objects.equals(shopCurrency, receipt.shopCurrency())
                    && preparedAt.equals(receipt.preparedAt());
        }
    }
}
