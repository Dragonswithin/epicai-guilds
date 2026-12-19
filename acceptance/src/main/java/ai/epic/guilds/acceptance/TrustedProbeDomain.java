package ai.epic.guilds.acceptance;

import ai.epic.guilds.api.GuildApiCallback;
import java.util.Map;
import java.util.UUID;

/**
 * What one trusted transaction domain must supply for {@link TrustedProbe} to run its fixed
 * sequence against it: a read, one small mutation, the same operation ID with a changed payload,
 * and the inverse under a new operation ID. {@link StockProbeDomain} and
 * {@link GuildXpProbeDomain} are the two independent domains of Scope 5.
 *
 * <p>Each call goes straight to {@code ai.epic.guilds.api} and answers through its callback. The
 * classification methods decide only how far the sequence goes and whether it must restore; the
 * pass or fail of a run is {@code scripts/guilds_acceptance_probe.py}'s, over {@link #json}.
 *
 * @param <S> the public snapshot this domain's trusted calls answer with
 */
interface TrustedProbeDomain<S> {
    /** The domain's name in a probe result, one of the names the Python rules know. */
    String name();

    /** What this run changes, for the operator. */
    String target();

    void read(GuildApiCallback<S> done);

    /** Why the baseline cannot take this mutation, or null when it can. */
    String refusal(S baseline);

    /** Whether {@code state} is exactly {@code baseline} plus this run's one mutation. */
    boolean committed(S state, S baseline);

    /** Whether {@code state} is {@code baseline}, apart from any change timestamp. */
    boolean unchanged(S state, S baseline);

    /** The run's one mutation. Called again with the same ID for the replay. */
    void mutate(UUID operationId, S baseline, String source, GuildApiCallback<S> done);

    /** The same operation ID with a changed payload, which must change nothing. */
    void conflict(UUID operationId, S baseline, String source, GuildApiCallback<S> done);

    /**
     * Undoes the mutation under its own operation ID, as a delta and never by writing the baseline
     * back, so a change that slipped in after the last read survives and shows in the final read.
     * May be retried with that same ID.
     */
    void restore(UUID operationId, String source, GuildApiCallback<S> done);

    /** The evidence form of a state, compared exactly by the Python rules. */
    Map<String, Object> json(S state);

    /** What the server-thread cache holds now, or null for a domain with no cached read. */
    default Map<String, Object> cacheJson() {
        return null;
    }

    /** Whether a stock change in {@code guildId}, null meaning every guild, touches this run. */
    default boolean concernsStock(String guildId) {
        return false;
    }

    /** Whether a change to this player touches this run. */
    default boolean concernsPlayer(UUID playerUuid) {
        return false;
    }
}
