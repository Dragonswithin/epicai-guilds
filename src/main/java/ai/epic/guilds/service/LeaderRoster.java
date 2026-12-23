package ai.epic.guilds.service;

import ai.epic.guilds.domain.LeaderRecord;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/**
 * The guild leaders as the server thread knows them: each stored record, and the placement or
 * removal that is still going on for a guild.
 *
 * <p>Storage holds the truth and answers later. This copy is there for a decision that cannot wait,
 * such as a removal by ID or the plan of an AI tool. {@link LeaderService} reads all leaders after
 * a start and a reload, which fills it, and follows with each write as soon as storage has confirmed
 * it. So it lags behind storage by the writes under way and no more, and knows nothing before the
 * first reading ({@link #known}).
 *
 * <p>One placement or removal runs per guild at a time ({@link #begin}), because each of them needs
 * several turns of storage and EpicAI-Core. Server thread, except that the last step of a change may
 * end on the storage thread while the plugin stops.
 */
public final class LeaderRoster {
    /** What can be going on with a guild's leader, and how another request is refused meanwhile. */
    public enum Work {
        /** A leader is being placed, and the guild's previous one removed. */
        PLACING("leader_spawn_in_progress", "A guild leader spawn is already in progress for "),
        /** The leader is being removed. */
        REMOVING("leader_removal_in_progress", "A guild leader removal is already in progress for ");

        private final String refusalCode;
        private final String refusal;

        Work(String refusalCode, String refusal) {
            this.refusalCode = refusalCode;
            this.refusal = refusal;
        }

        String refusalCode() {
            return refusalCode;
        }

        /** Why nothing else can be done to this guild's leader now. */
        public String refusal(String guildId) {
            return refusal + guildId + ".";
        }
    }

    private final Map<Long, LeaderRecord> stored = new TreeMap<>();
    private final Map<String, Work> underWay = new HashMap<>();
    private boolean known;

    /** Whether the leaders have been read from storage since the plugin started. */
    public synchronized boolean known() {
        return known;
    }

    /** Every stored leader, by ID. */
    public synchronized List<LeaderRecord> leaders() {
        return List.copyOf(stored.values());
    }

    /** The stored leader with this ID. */
    public synchronized Optional<LeaderRecord> leader(long id) {
        return Optional.ofNullable(stored.get(id));
    }

    /** The stored leader of this guild: its newest record, should there be more than one. */
    public synchronized Optional<LeaderRecord> ofGuild(String guildId) {
        return stored.values().stream().filter(leader -> leader.guildId().equalsIgnoreCase(guildId))
                .reduce((older, newer) -> newer);
    }

    /** What is being done to this guild's leader now. */
    public synchronized Optional<Work> underWay(String guildId) {
        return Optional.ofNullable(underWay.get(key(guildId)));
    }

    /** Takes a complete reading of storage. */
    synchronized void read(List<LeaderRecord> leaders) {
        stored.clear();
        leaders.forEach(this::stored);
        known = true;
    }

    /** Takes a record that storage has written. */
    synchronized void stored(LeaderRecord leader) {
        stored.put(leader.id(), leader);
    }

    /** Drops a record that storage has deleted. */
    synchronized void deleted(long id) {
        stored.remove(id);
    }

    /**
     * Reserves a guild's leader for one placement or removal until {@link #end}.
     *
     * @return null when it is reserved now, or the work that still has it
     */
    synchronized Work begin(String guildId, Work work) {
        return underWay.putIfAbsent(key(guildId), work);
    }

    synchronized void end(String guildId) {
        underWay.remove(key(guildId));
    }

    /** Forgets everything when the plugin stops. */
    synchronized void clear() {
        stored.clear();
        underWay.clear();
        known = false;
    }

    private static String key(String guildId) {
        return guildId.toLowerCase(Locale.ROOT);
    }
}
