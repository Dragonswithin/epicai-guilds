package ai.epic.guilds.service;

import ai.epic.core.api.WorldPosition;
import ai.epic.guilds.domain.GuildDefinition;
import ai.epic.guilds.domain.LeaderRecord;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/**
 * The guild-leader body port: every physical thing a leader does is a request through this
 * interface, carried out by EpicAI-Core.
 *
 * <p>{@link CoreLeaderPlatform} implements it over Core's public API; tests substitute a fake.
 * Guilds decides when a leader exists, where its anchor is, where it roams, when it holds still
 * and whom it faces; the implementation only translates those decisions into Core requests and
 * reports Core's typed outcome. No implementation moves, styles, tags or removes a Paper entity
 * itself. A leader is addressed by its Core actor id once bound (see {@link Binding}); creation,
 * removal and lookup go by the record's owner key. Every method runs on the Paper server thread,
 * as Core's live mutations require.
 */
interface LeaderRuntimePlatform {
    /**
     * Ensures the record's leader body exists (creating it near {@code anchor} if Core has none),
     * then applies the guild's current presentation and loadout and the requested hold.
     */
    Registration ensure(LeaderRecord record, GuildDefinition guild, WorldPosition anchor, boolean held);

    /** The record's live Core binding by owner key, if Core registers one. */
    Optional<Binding> binding(LeaderRecord record);

    /**
     * Whether Core knows the record's actor and whether it has a body right now. It only looks: it
     * changes nothing, loads no chunk and creates no body.
     */
    LeaderStanding.Presence presence(LeaderRecord record);

    /** Removes the record's actor from Core; succeeds when Core no longer registers it. */
    Operation remove(LeaderRecord record);

    /** Reapplies the guild's presentation, loadout and the hold to an existing actor. */
    Operation update(LeaderRecord record, GuildDefinition guild, boolean held);

    /** Holds the actor in place, or releases the hold. */
    Operation setHoldPosition(UUID actorId, boolean held);

    /** Finds the nearest player around the bound actor's current position in HELGuilds' idle attention box. */
    Optional<UUID> nearbyViewer(UUID actorId);

    /** Turns the actor toward a player and keeps it facing them until released. */
    Operation face(UUID actorId, UUID playerId);

    /** Releases a look started by {@link #face}. */
    Operation releaseFacing(UUID actorId);

    /**
     * Submits one walk to a nearby standing point.
     *
     * @return Core's navigation request id, or empty when Core refused the request
     */
    Optional<UUID> walk(UUID actorId, WorldPosition target);

    /** Whether a walk is still queued, planning or moving. */
    boolean walking(UUID requestId);

    /** Cancels an unfinished walk. */
    void stopWalking(UUID actorId, UUID requestId);

    /**
     * Delivers each player's main-hand use of any actor to {@code onUse} as (actor id, player id),
     * and each rebound actor ID to the other callback on the server thread until closed.
     */
    AutoCloseable subscribe(BiConsumer<UUID, UUID> onUse, Consumer<UUID> onRebound);

    /** A leader record's Core actor. */
    record Binding(UUID actorId) {
        public Binding {
            if (actorId == null) {
                throw new IllegalArgumentException("EpicAI-Core actor id cannot be null");
            }
        }
    }

    record Registration(boolean success, String code, String message, Binding binding) {
        static Registration ok(String code, String message, Binding binding) {
            return new Registration(true, code, message, binding);
        }

        static Registration fail(String code, String message) {
            return new Registration(false, code, message, null);
        }
    }

    record Operation(boolean success, String code, String message) {
        static Operation ok(String code, String message) {
            return new Operation(true, code, message);
        }

        static Operation fail(String code, String message) {
            return new Operation(false, code, message);
        }
    }
}
