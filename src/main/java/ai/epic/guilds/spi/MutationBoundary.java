package ai.epic.guilds.spi;

/**
 * The durable receipt boundaries of EpicAI Guilds' high-value mutations, in the terms of
 * {@code ai.epic.guilds.spi.MutationBoundary}.
 *
 * <p>{@code *_PREPARED} is reached after preflight, when the receipt is durable and the player is
 * still untouched. {@code PAID_MEMBERSHIP_DEBITED} and {@code ASSIGNMENT_TURN_IN_DEBITED} are
 * reached after the marker and inventory debit are recorded and a player-data save is requested.
 * {@code ATOMIC_BENEFIT_APPLIED} is reached after the exact hand-off and watermark persisted,
 * before the SQLite commit. {@code KIT_PACKAGE_UNPACK_APPLIED} is reached after the exact
 * replacement, durable receipt, marker and save request, while the receipt stays active for
 * fresh-join settlement.
 *
 * <p>This is a service-provider type for {@link MutationBoundaryHold}, outside the versioned
 * public API in {@code ai.epic.guilds.api}.
 */
public enum MutationBoundary {
    PAID_MEMBERSHIP_PREPARED(false),
    PAID_MEMBERSHIP_DEBITED(false),
    ASSIGNMENT_TURN_IN_PREPARED(false),
    ASSIGNMENT_TURN_IN_DEBITED(false),
    KIT_PACKAGE_UNPACK_PREPARED(false),
    KIT_PACKAGE_UNPACK_APPLIED(false),
    ATOMIC_BENEFIT_PREPARED(true),
    ATOMIC_BENEFIT_APPLIED(true);

    private final boolean atomicBenefit;

    MutationBoundary(boolean atomicBenefit) {
        this.atomicBenefit = atomicBenefit;
    }

    /** True when {@link MutationBoundaryHold#holdAt} receives an Atomic-benefit kind here. */
    public boolean atomicBenefit() {
        return atomicBenefit;
    }
}
