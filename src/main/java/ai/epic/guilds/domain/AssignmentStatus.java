package ai.epic.guilds.domain;

import java.time.Instant;

/**
 * How one Guild Assignment stands at a moment: the single reading behind the guildmaster menu's
 * count of finished Assignments, the Assignments shown in chat, the Assignment Sidebar and the AI
 * tools. Derived from {@link ActiveAssignment} and never stored.
 */
public enum AssignmentStatus {
    /** Handed in and paid; it stays so until the set is replaced. */
    TURNED_IN("turned in"),
    /** Its time ran out before it was handed in. */
    EXPIRED("expired"),
    /** Finished and still in time: the guildmaster takes it. */
    READY("ready"),
    /** Still in time and not finished. */
    IN_PROGRESS("in progress");

    private final String label;

    AssignmentStatus(String label) {
        this.label = label;
    }

    /**
     * Reads an Assignment's state. One that was turned in stays so after its time is up.
     *
     * @param assignment the Assignment
     * @param now the time to judge at
     * @return its state
     */
    public static AssignmentStatus of(ActiveAssignment assignment, Instant now) {
        if (assignment.turnedIn()) {
            return TURNED_IN;
        }
        if (assignment.expired(now)) {
            return EXPIRED;
        }
        return assignment.complete() ? READY : IN_PROGRESS;
    }

    /** The words players and operators see. */
    public String label() {
        return label;
    }

    /** Whether the player can still earn something with it. */
    public boolean active() {
        return this == READY || this == IN_PROGRESS;
    }
}
