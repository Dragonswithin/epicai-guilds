package ai.epic.guilds.service;

import ai.epic.core.api.WorldPosition;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.random.RandomGenerator;

/**
 * Guilds' idle behaviour for guild leaders: each leader stands for a while, then walks to a
 * random point within {@link #ROAM_RADIUS_BLOCKS} of its anchor, and repeats. During each idle pause
 * it faces the nearest player in the local attention box. Core tracks the selected viewer between
 * ticks. A walk or the first menu hold ends this idle look before another owner of facing takes over.
 *
 * <p>This class only decides where and when; each walk is a request through
 * {@link LeaderRuntimePlatform#walk}, which EpicAI-Core plans and executes. A walk Core refuses or
 * fails simply ends the leg, and the next leg starts after another pause, so a target Core cannot
 * reach costs one request. A held leader (a player has its guild menu open) does not roam; holding
 * cancels its unfinished walk.
 *
 * <p>{@link #tick} is driven by a server-thread timer every {@link #TICK_INTERVAL_TICKS} server
 * ticks (owned by {@link LeaderService}); pauses are counted in server ticks. State lives in
 * memory only and is rebuilt by leader restore after every enable or reload. Pure JDK and
 * {@code ai.epic.core.api}; not thread-safe, server thread only.
 */
final class LeaderRoamingController {
    static final double ROAM_RADIUS_BLOCKS = 5D;
    static final double MIN_LEG_BLOCKS = 1D;
    /** Furthest that rounding a point to a block centre can move it: half a block on each axis. */
    private static final double BLOCK_CENTRE_SNAP_BLOCKS = Math.sqrt(0.5D);
    static final long TICK_INTERVAL_TICKS = 20L;
    static final long MIN_PAUSE_TICKS = 100L;
    static final long MAX_PAUSE_TICKS = 320L;

    private final LeaderRuntimePlatform platform;
    private final RandomGenerator random;
    private final Map<Long, RoamState> leaders = new HashMap<>();
    private long serverTick;

    LeaderRoamingController(LeaderRuntimePlatform platform, RandomGenerator random) {
        this.platform = platform;
        this.random = random;
    }

    /** Starts or restarts roaming for a bound leader around its anchor, after a first pause. */
    void register(long leaderId, UUID actorId, WorldPosition anchor) {
        remove(leaderId);
        leaders.put(leaderId, new RoamState(actorId, anchor, serverTick + nextPause()));
    }

    /** Stops roaming for a leader and cancels its unfinished walk. */
    void remove(long leaderId) {
        RoamState state = leaders.remove(leaderId);
        if (state != null) {
            stopWalk(state);
            releaseIdleLook(state);
        }
    }

    /** Forgets every leader, cancelling unfinished walks. */
    void clear() {
        for (RoamState state : leaders.values()) {
            stopWalk(state);
            releaseIdleLook(state);
        }
        leaders.clear();
    }

    /** Holds a leader still (cancelling its walk) or lets it roam again after a pause. */
    void setHeld(long leaderId, boolean held) {
        RoamState state = leaders.get(leaderId);
        if (state == null || state.held == held) {
            return;
        }
        state.held = held;
        if (held) {
            stopWalk(state);
            releaseIdleLook(state);
        } else {
            state.nextLegTick = serverTick + nextPause();
        }
    }

    boolean isRoaming(long leaderId) {
        return leaders.containsKey(leaderId);
    }

    /** Advances the clock by one timer interval and starts any leg that is due. */
    void tick() {
        serverTick += TICK_INTERVAL_TICKS;
        for (RoamState state : leaders.values()) {
            if (state.held) {
                continue;
            }
            if (state.walkRequest != null) {
                if (platform.walking(state.walkRequest)) {
                    continue;
                }
                state.walkRequest = null;
                state.nextLegTick = serverTick + nextPause();
                continue;
            }
            if (serverTick < state.nextLegTick) {
                updateIdleLook(state);
                continue;
            }
            releaseIdleLook(state);
            Optional<UUID> request = platform.walk(state.actorId, legTarget(state.anchor));
            if (request.isPresent()) {
                state.walkRequest = request.get();
            } else {
                state.nextLegTick = serverTick + nextPause();
            }
        }
    }

    /**
     * A block-centred point at least {@link #MIN_LEG_BLOCKS} and at most the roam radius from the
     * anchor. The sampled distance is kept clear of both limits by the snap, so that rounding to a
     * block centre cannot carry the point past either one.
     */
    WorldPosition legTarget(WorldPosition anchor) {
        double angle = random.nextDouble(0D, Math.PI * 2D);
        double distance = random.nextDouble(
                MIN_LEG_BLOCKS + BLOCK_CENTRE_SNAP_BLOCKS,
                ROAM_RADIUS_BLOCKS - BLOCK_CENTRE_SNAP_BLOCKS);
        double x = Math.floor(anchor.x() + Math.cos(angle) * distance) + 0.5D;
        double z = Math.floor(anchor.z() + Math.sin(angle) * distance) + 0.5D;
        return new WorldPosition(anchor.worldId(), anchor.worldKey(), x, anchor.y(), z, anchor.yaw(), anchor.pitch());
    }

    private void updateIdleLook(RoamState state) {
        Optional<UUID> nearest = platform.nearbyViewer(state.actorId);
        if (nearest.isEmpty()) {
            releaseIdleLook(state);
        } else if (!nearest.get().equals(state.idleViewer) && platform.face(state.actorId, nearest.get()).success()) {
            state.idleViewer = nearest.get();
        }
    }

    private void releaseIdleLook(RoamState state) {
        if (state.idleViewer != null) {
            platform.releaseFacing(state.actorId);
            state.idleViewer = null;
        }
    }

    private long nextPause() {
        return random.nextLong(MIN_PAUSE_TICKS, MAX_PAUSE_TICKS + 1L);
    }

    private void stopWalk(RoamState state) {
        if (state.walkRequest != null) {
            platform.stopWalking(state.actorId, state.walkRequest);
            state.walkRequest = null;
        }
    }

    private static final class RoamState {
        private final UUID actorId;
        private final WorldPosition anchor;
        private long nextLegTick;
        private UUID walkRequest;
        private UUID idleViewer;
        private boolean held;

        private RoamState(UUID actorId, WorldPosition anchor, long nextLegTick) {
            this.actorId = actorId;
            this.anchor = anchor;
            this.nextLegTick = nextLegTick;
        }
    }
}
