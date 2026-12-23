package ai.epic.guilds.service;

import ai.epic.core.api.WorldPosition;
import ai.epic.guilds.domain.GuildDefinition;
import ai.epic.guilds.domain.LeaderRecord;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * In-memory {@link LeaderRuntimePlatform} for leader tests: records every request Guilds would
 * send to EpicAI-Core and answers with configurable results, without Core or Paper. A leader that
 * was created has a body unless {@link #presences} says otherwise.
 */
final class FakeLeaderRuntimePlatform implements LeaderRuntimePlatform {
    final Map<Long, Binding> bindings = new HashMap<>();
    final Map<Long, LeaderStanding.Presence> presences = new HashMap<>();
    /** Leaders whose body stays, whatever {@link #removeResult} says about the others. */
    final Map<Long, Operation> refusedRemovals = new HashMap<>();
    final List<Boolean> holdChanges = new ArrayList<>();
    final List<UUID> facedPlayers = new ArrayList<>();
    final List<WorldPosition> walkTargets = new ArrayList<>();
    final Set<UUID> activeWalks = new HashSet<>();
    final List<UUID> stoppedWalks = new ArrayList<>();
    int ensureCalls;
    int updateCalls;
    int removeCalls;
    int releasedLooks;
    UUID nearbyPlayer;
    boolean refuseWalks;
    Registration ensureResult;
    Operation updateResult = Operation.ok("ok", "updated");
    Operation removeResult = Operation.ok("ok", "removed");
    Operation holdResult = Operation.ok("ok", "held");
    BiConsumer<UUID, UUID> useListener;

    @Override
    public Registration ensure(LeaderRecord record, GuildDefinition guild, WorldPosition anchor, boolean held) {
        ensureCalls++;
        Registration result = ensureResult == null ? registration(record.id()) : ensureResult;
        if (result.success()) {
            bindings.put(record.id(), result.binding());
        }
        return result;
    }

    @Override
    public Optional<Binding> binding(LeaderRecord record) {
        return Optional.ofNullable(bindings.get(record.id()));
    }

    @Override
    public LeaderStanding.Presence presence(LeaderRecord record) {
        return presences.getOrDefault(record.id(), bindings.containsKey(record.id())
                ? LeaderStanding.Presence.PRESENT : LeaderStanding.Presence.NOT_REGISTERED);
    }

    @Override
    public Operation remove(LeaderRecord record) {
        removeCalls++;
        Operation result = refusedRemovals.getOrDefault(record.id(), removeResult);
        if (result.success()) {
            bindings.remove(record.id());
        }
        return result;
    }

    @Override
    public Operation update(LeaderRecord record, GuildDefinition guild, boolean held) {
        updateCalls++;
        return updateResult;
    }

    @Override
    public Operation setHoldPosition(UUID actorId, boolean held) {
        holdChanges.add(held);
        return holdResult;
    }

    @Override
    public Optional<UUID> nearbyViewer(UUID actorId) {
        return Optional.ofNullable(nearbyPlayer);
    }

    @Override
    public Operation face(UUID actorId, UUID playerId) {
        facedPlayers.add(playerId);
        return Operation.ok("ok", "facing");
    }

    @Override
    public Operation releaseFacing(UUID actorId) {
        releasedLooks++;
        return Operation.ok("ok", "released");
    }

    @Override
    public Optional<UUID> walk(UUID actorId, WorldPosition target) {
        if (refuseWalks) {
            return Optional.empty();
        }
        walkTargets.add(target);
        UUID request = UUID.randomUUID();
        activeWalks.add(request);
        return Optional.of(request);
    }

    @Override
    public boolean walking(UUID requestId) {
        return activeWalks.contains(requestId);
    }

    @Override
    public void stopWalking(UUID actorId, UUID requestId) {
        stoppedWalks.add(requestId);
        activeWalks.remove(requestId);
    }

    @Override
    public AutoCloseable subscribe(BiConsumer<UUID, UUID> onUse, Consumer<UUID> onRebound) {
        useListener = onUse;
        return () -> useListener = null;
    }

    private Registration registration(long leaderId) {
        return Registration.ok(
                "spawned",
                "spawned",
                new Binding(UUID.nameUUIDFromBytes(("actor-" + leaderId).getBytes()))
        );
    }
}
