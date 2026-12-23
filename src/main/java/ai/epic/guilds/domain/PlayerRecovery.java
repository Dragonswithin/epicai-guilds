package ai.epic.guilds.domain;

/**
 * The kinds of guild action that keep a durable receipt ({@code ai.epic.guilds.spi.MutationBoundary})
 * until the player's items or effects are proven to match it, in the order the plugin checks them.
 *
 * <p>The same kind can hold a player back in two ways. {@code GuildRepository} refuses other
 * changes while a receipt is unsettled, and {@code GuildService} pauses the player's guild actions
 * when receipt and player disagree. The texts here belong to that pause: one for the player and one
 * for API callers and operators.
 */
public enum PlayerRecovery {
    /** The payment of a guild join or switch. */
    PAID_MEMBERSHIP(
            "paid membership",
            "Guild payment recovery is paused to protect your items. Please contact an administrator.",
            "Paid membership recovery requires operator review."
    ),
    /** The items handed in for Assignments. */
    ASSIGNMENT_DELIVERY(
            "Assignment delivery",
            "Assignment delivery recovery is paused to protect your items. Please contact an administrator.",
            "Assignment recovery requires operator review."
    ),
    /** What a Kit claim, a Boost or a Guild Shop purchase gave. */
    KIT_BOOST_OR_SHOP(
            "Kit, Boost or Shop",
            "A Kit, Boost, or Shop recovery is paused to protect your items. Please contact an administrator.",
            "Atomic benefit recovery requires operator review."
    ),
    /** The contents of an opened Kit package. */
    KIT_PACKAGE(
            "Kit package",
            "Kit-package recovery is paused to protect your items. Please contact an administrator.",
            "Kit-package recovery requires operator review."
    );

    private final String label;
    private final String pausedNotice;
    private final String reviewReason;

    PlayerRecovery(String label, String pausedNotice, String reviewReason) {
        this.label = label;
        this.pausedNotice = pausedNotice;
        this.reviewReason = reviewReason;
    }

    /** The action in a few words. */
    public String label() {
        return label;
    }

    /** What the player is told when a guild action is refused because this recovery is paused. */
    public String pausedNotice() {
        return pausedNotice;
    }

    /** What an API caller or operator is told for the same refusal. */
    public String reviewReason() {
        return reviewReason;
    }
}
