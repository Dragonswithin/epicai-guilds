package ai.epic.guilds.service;

import java.util.Objects;
import java.util.Optional;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Exact player-side publication boundary for atomic Kit, Boost, and Shop
 * receipts.
 *
 * <p>Explicit drift and effect rejection are safe, known outcomes. Runtime
 * failures are deliberately not caught: once marker publication begins, a
 * caller cannot prove how much Bukkit state changed and must quarantine the
 * receipt for recovery.</p>
 */
final class AtomicBenefitPlayerHandoff {
    private AtomicBenefitPlayerHandoff() {
    }

    /**
     * Rechecks one exact inventory plan before publishing the receipt marker.
     * The marker always precedes the single full-inventory write.
     */
    static <T> InventoryOutcome applyExactInventory(
            Supplier<T> liveContents,
            Function<T, Optional<T>> exactUpdate,
            Runnable publishMarker,
            Consumer<T> publishContents
    ) {
        Objects.requireNonNull(liveContents, "liveContents");
        Objects.requireNonNull(exactUpdate, "exactUpdate");
        Objects.requireNonNull(publishMarker, "publishMarker");
        Objects.requireNonNull(publishContents, "publishContents");

        T snapshot = Objects.requireNonNull(liveContents.get(), "live inventory contents");
        Optional<T> update = Objects.requireNonNull(
                exactUpdate.apply(snapshot), "exact inventory update");
        if (update.isEmpty()) {
            return InventoryOutcome.DRIFTED;
        }
        publishMarker.run();
        publishContents.accept(update.orElseThrow());
        return InventoryOutcome.APPLIED;
    }

    /**
     * Applies one Boost without weakening a live effect. A failed
     * postcondition never restores over live state: another listener may have
     * published a different effect reentrantly. The caller may cancel only
     * when {@code samePrevious} proves the prior effect remained in place;
     * every other failed postcondition is ambiguous and requires quarantine.
     */
    static <T> BoostOutcome applyBoost(
            BoostMode mode,
            T requested,
            Supplier<T> liveEffect,
            BiPredicate<T, T> shouldApply,
            BiPredicate<T, T> postcondition,
            BiPredicate<T, T> samePrevious,
            Runnable publishMarker,
            Consumer<T> addEffect
    ) {
        Objects.requireNonNull(mode, "mode");
        Objects.requireNonNull(requested, "requested");
        Objects.requireNonNull(liveEffect, "liveEffect");
        Objects.requireNonNull(shouldApply, "shouldApply");
        Objects.requireNonNull(postcondition, "postcondition");
        Objects.requireNonNull(samePrevious, "samePrevious");
        Objects.requireNonNull(publishMarker, "publishMarker");
        Objects.requireNonNull(addEffect, "addEffect");

        T previous = liveEffect.get();
        boolean alreadyApplied = mode == BoostMode.RECOVERY
                && postcondition.test(previous, requested);
        if (alreadyApplied) {
            publishMarker.run();
            return BoostOutcome.ALREADY_SATISFIED;
        }
        if (!shouldApply.test(previous, requested)) {
            return BoostOutcome.BLOCKED_CURRENT;
        }

        publishMarker.run();
        addEffect.accept(requested);
        T observed = liveEffect.get();
        if (postcondition.test(observed, requested)) {
            return BoostOutcome.APPLIED;
        }
        if (samePrevious.test(observed, previous)) {
            return BoostOutcome.REJECTED;
        }
        return BoostOutcome.AMBIGUOUS;
    }

    enum InventoryOutcome {
        APPLIED,
        DRIFTED
    }

    enum BoostOutcome {
        APPLIED,
        ALREADY_SATISFIED,
        BLOCKED_CURRENT,
        REJECTED,
        AMBIGUOUS
    }

    enum BoostMode {
        ACTIVE_USE,
        RECOVERY
    }
}
