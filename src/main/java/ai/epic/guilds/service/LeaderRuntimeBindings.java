package ai.epic.guilds.service;

import ai.epic.guilds.domain.LeaderRecord;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The in-memory map from each guild's current leader record to its EpicAI-Core actor.
 *
 * <p>Holds at most one leader per guild: binding a new record for a guild drops the guild's
 * previous one. Lookups by actor id serve Core's interaction events; lookups by guild serve the
 * guild menu's hold and facing. Durable truth is the leader record in storage and the actor in
 * Core's registry; this map is rebuilt by leader restore after every enable or reload and is
 * cleared on disable. Server thread only.
 */
final class LeaderRuntimeBindings {
    private final Map<Long, State> byLeaderId = new HashMap<>();
    private final Map<String, Long> leaderIdByGuild = new HashMap<>();
    private final Map<UUID, Long> leaderIdByActor = new HashMap<>();

    void clear() {
        byLeaderId.clear();
        leaderIdByGuild.clear();
        leaderIdByActor.clear();
    }

    void bind(LeaderRecord record, LeaderRuntimePlatform.Binding binding) {
        Long previousGuildLeader = leaderIdByGuild.get(normalizeGuild(record.guildId()));
        if (previousGuildLeader != null && previousGuildLeader != record.id()) {
            remove(previousGuildLeader);
        }
        remove(record.id());
        State state = new State(record, binding.actorId());
        byLeaderId.put(record.id(), state);
        leaderIdByGuild.put(normalizeGuild(record.guildId()), record.id());
        leaderIdByActor.put(binding.actorId(), record.id());
    }

    void remove(long leaderId) {
        State removed = byLeaderId.remove(leaderId);
        if (removed == null) {
            return;
        }
        leaderIdByGuild.remove(normalizeGuild(removed.record().guildId()), leaderId);
        leaderIdByActor.remove(removed.actorId(), leaderId);
    }

    Optional<State> byActor(UUID actorId) {
        Long leaderId = actorId == null ? null : leaderIdByActor.get(actorId);
        return leaderId == null ? Optional.empty() : Optional.ofNullable(byLeaderId.get(leaderId));
    }

    Optional<State> byGuild(String guildId) {
        if (guildId == null || guildId.isBlank()) {
            return Optional.empty();
        }
        Long leaderId = leaderIdByGuild.get(normalizeGuild(guildId));
        return leaderId == null ? Optional.empty() : Optional.ofNullable(byLeaderId.get(leaderId));
    }

    Optional<State> byLeaderId(long leaderId) {
        return Optional.ofNullable(byLeaderId.get(leaderId));
    }

    List<State> states() {
        return List.copyOf(new ArrayList<>(byLeaderId.values()));
    }

    private String normalizeGuild(String guildId) {
        return guildId.toLowerCase(Locale.ROOT);
    }

    /** One bound leader: its record and its Core actor id. */
    record State(LeaderRecord record, UUID actorId) {
    }
}
