package ai.epic.guilds.service;

import ai.epic.guilds.domain.LeaderRecord;

/**
 * How one guild's current leader stands: the stored record, what EpicAI-Core says about its actor,
 * and whether Guilds has taken that actor up. {@link LeaderService#standings} reads it without
 * touching the leader.
 *
 * <p>Leaders keep no chunk loaded. Core gives one a body while players keep its chunk loaded, so a
 * leader that is {@link Presence#AWAY} is normal while nobody is near.
 *
 * @param record the guild's newest leader record, which is its current one
 * @param presence what Core says about the actor
 * @param takenUp whether Guilds has bound the actor since the last enable or reload; only then does
 *     using the leader open the guild menu
 */
public record LeaderStanding(LeaderRecord record, Presence presence, boolean takenUp) {
    /** What Core says about a leader's actor. */
    public enum Presence {
        /** The leader has a body in the world. */
        PRESENT,
        /** Core knows the leader, and it has no body now. */
        AWAY,
        /** Core holds the actor back until an operator reviews it. */
        NEEDS_REVIEW,
        /** Core has no actor for the record: its world is not loaded, or the restore did not succeed. */
        NOT_REGISTERED,
        /** Core did not answer. */
        UNKNOWN
    }
}
