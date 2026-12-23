package ai.epic.guilds.service;

import ai.epic.core.api.ApiOutcome;
import ai.epic.core.api.ApiResult;
import ai.epic.core.api.EpicAiCoreApi;
import ai.epic.core.api.WorldPosition;
import ai.epic.core.api.actor.ActorChunkResidencyPolicy;
import ai.epic.core.api.actor.ActorId;
import ai.epic.core.api.actor.ActorIdPolicy;
import ai.epic.core.api.actor.ActorKind;
import ai.epic.core.api.actor.ActorLifecycleState;
import ai.epic.core.api.actor.ActorSnapshot;
import ai.epic.core.api.actor.OwnerKey;
import ai.epic.core.api.capability.ActorConduct;
import ai.epic.core.api.capability.ActorDamageability;
import ai.epic.core.api.capability.ActorReflex;
import ai.epic.core.api.control.LookRequest;
import ai.epic.core.api.event.CoreEventDetail;
import ai.epic.core.api.event.CoreEventKind;
import ai.epic.core.api.event.EventSubscription;
import ai.epic.core.api.mannequin.EnsureMannequinRequest;
import ai.epic.core.api.mannequin.MannequinRegistration;
import ai.epic.core.api.mannequin.MannequinSpawnPlacement;
import ai.epic.core.api.navigation.ArrivalEnvelope;
import ai.epic.core.api.navigation.GroundGait;
import ai.epic.core.api.navigation.NavigationConstraints;
import ai.epic.core.api.navigation.NavigationMode;
import ai.epic.core.api.navigation.NavigationPriority;
import ai.epic.core.api.navigation.NavigationRequest;
import ai.epic.core.api.navigation.NavigationRequestId;
import ai.epic.core.api.navigation.NavigationState;
import ai.epic.core.api.navigation.SurfaceRoutePreference;
import ai.epic.guilds.domain.GuildDefinition;
import ai.epic.guilds.domain.LeaderRecord;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * {@link LeaderRuntimePlatform} over EpicAI-Core's public API ({@link EpicAiCoreApi}): the only
 * place Guilds' leader decisions become Core requests.
 *
 * <p>Each leader is a Paper mannequin Core provisions with {@code mannequins().ensure} under
 * {@link GuildsCoreContract#ownerKey}, with an actor id derived from that key, a safe stance near
 * the anchor, the chunk-residency default (the body is present only while players load its
 * chunk) and {@link #LEADER_CONDUCT}. For an existing owner, this class updates only Guilds-owned conduct, including immunity,
 * peaceful conduct and native use consumption, then reapplies the presentation and loadout that
 * {@link LeaderPresentationMapper} derives from the guild configuration, and the hold. Roaming
 * walks are single-goal physical routes that change no block and use no door, water or portal;
 * Core plans and executes them, and Guilds only polls their state. Player uses arrive from Core's
 * {@code INTERACTION} events ({@code player_used}).
 *
 * <p>Server thread only, as Core's live mutations and event delivery are. Core failures are
 * returned as typed {@link LeaderRuntimePlatform.Operation} or {@link LeaderRuntimePlatform.Registration}
 * codes; an unexpected exception from Core is logged and returned as a failure code, never
 * rethrown into the caller's flow.
 */
final class CoreLeaderPlatform implements LeaderRuntimePlatform {
    /** Guildmasters consume native use, ignore threats and never take damage. Other reflexes keep their defaults. */
    static final ActorConduct LEADER_CONDUCT = new ActorConduct(
            false,
            ActorDamageability.NONE,
            ActorConduct.DEFAULT.reflexes().without(ActorReflex.THREAT_RESPONSE),
            ActorConduct.DEFAULT.threatResponse(),
            ActorConduct.DEFAULT.hunger(),
            ActorConduct.DEFAULT.possessable(),
            ActorConduct.DEFAULT.mobTargeting(),
            true
    );
    /** A roaming walk stays on dry ground near the anchor and changes nothing on the way. */
    static final NavigationConstraints ROAM_CONSTRAINTS = new NavigationConstraints(
            false, false, false, false, false, false, 1.0D, SurfaceRoutePreference.PREFER_SURFACE, false);
    /** Arrival on stable ground in the target block, allowing a step up or down. */
    static final ArrivalEnvelope ROAM_ARRIVAL = new ArrivalEnvelope(1.0D, 2.0D, true);
    private static final Set<NavigationState> ACTIVE_WALK_STATES = Set.copyOf(EnumSet.of(
            NavigationState.QUEUED,
            NavigationState.CAPTURING,
            NavigationState.PLANNING,
            NavigationState.MOVING,
            NavigationState.SIMULATING,
            NavigationState.REPLANNING
    ));

    private final EpicAiCoreApi api;
    private final LeaderPresentationMapper presentationMapper;
    private final Logger logger;

    CoreLeaderPlatform(EpicAiCoreApi api, LeaderPresentationMapper presentationMapper, Logger logger) {
        this.api = api;
        this.presentationMapper = presentationMapper;
        this.logger = logger;
    }

    /**
     * Resolves Core's service and checks it against {@link GuildsCoreContract}.
     *
     * @throws IllegalStateException when Core registered no service or cannot carry the leaders;
     *     the plugin's enable path disables the plugin with this message
     */
    static CoreLeaderPlatform require(JavaPlugin plugin, LeaderPresentationMapper presentationMapper) {
        EpicAiCoreApi api = GuildsCoreContract.require(plugin.getServer());
        return new CoreLeaderPlatform(api, presentationMapper, plugin.getLogger());
    }

    @Override
    public Registration ensure(LeaderRecord record, GuildDefinition guild, WorldPosition anchor, boolean held) {
        try {
            OwnerKey ownerKey = GuildsCoreContract.ownerKey(record.id());
            ApiResult<ActorSnapshot> existing = api.actors().byOwnerKey(ownerKey);
            if (done(existing)) {
                ActorSnapshot snapshot = existing.value().orElseThrow();
                if (!snapshot.kind().equals(ActorKind.MANNEQUIN)) {
                    return Registration.fail("owner_kind_conflict", "Guild leader owner belongs to another actor kind.");
                }
                if (!snapshot.bindingAvailable()) {
                    return Registration.fail("mannequin_unbound", "Guild leader has no live mannequin binding.");
                }
                Binding binding = new Binding(snapshot.actorId().value());
                Operation updated = apply(binding.actorId(), guild, held);
                return updated.success()
                        ? Registration.ok("existing", "EpicAI-Core already had the guild leader; updated it.", binding)
                        : Registration.fail(updated.code(), updated.message());
            }
            if (existing.outcome() != ApiOutcome.NOT_FOUND) {
                return Registration.fail(existing.code(), existing.message());
            }
            ApiResult<MannequinRegistration> ensured = api.mannequins().ensure(new EnsureMannequinRequest(
                    GuildsCoreContract.PLUGIN_KEY,
                    ownerKey,
                    anchor,
                    presentationMapper.presentation(guild),
                    presentationMapper.loadout(guild),
                    ActorChunkResidencyPolicy.PLAYER_LOADED_ONLY,
                    held,
                    MannequinSpawnPlacement.SAFE_NEAR_ANCHOR,
                    ActorIdPolicy.DERIVED_FROM_OWNER_KEY,
                    LEADER_CONDUCT,
                    Optional.empty()
            ));
            if (!done(ensured)) {
                return Registration.fail(ensured.code(), ensured.message());
            }
            MannequinRegistration registration = ensured.value().orElseThrow();
            Binding binding = new Binding(registration.actorId().value());
            return Registration.ok(ensured.code(), "EpicAI-Core ensured the guild leader.", binding);
        } catch (RuntimeException ex) {
            return registrationFailure("ensure_exception", "EpicAI-Core could not ensure the guild leader", ex);
        }
    }

    @Override
    public Optional<Binding> binding(LeaderRecord record) {
        try {
            return api.actors().byOwnerKey(GuildsCoreContract.ownerKey(record.id())).value()
                    .map(ActorSnapshot::actorId)
                    .map(actorId -> new Binding(actorId.value()));
        } catch (RuntimeException ex) {
            logger.log(Level.WARNING, "Could not resolve EpicAI-Core guild leader "
                    + GuildsCoreContract.ownerKey(record.id()), ex);
            return Optional.empty();
        }
    }

    @Override
    public LeaderStanding.Presence presence(LeaderRecord record) {
        try {
            ApiResult<ActorSnapshot> found = api.actors().byOwnerKey(GuildsCoreContract.ownerKey(record.id()));
            if (found.outcome() == ApiOutcome.NOT_FOUND) {
                return LeaderStanding.Presence.NOT_REGISTERED;
            }
            if (!done(found)) {
                return LeaderStanding.Presence.UNKNOWN;
            }
            ActorSnapshot snapshot = found.value().orElseThrow();
            if (snapshot.lifecycleState() == ActorLifecycleState.REVIEW_REQUIRED) {
                return LeaderStanding.Presence.NEEDS_REVIEW;
            }
            return snapshot.bindingAvailable() ? LeaderStanding.Presence.PRESENT : LeaderStanding.Presence.AWAY;
        } catch (RuntimeException ex) {
            logger.log(Level.WARNING, "Could not read EpicAI-Core guild leader "
                    + GuildsCoreContract.ownerKey(record.id()), ex);
            return LeaderStanding.Presence.UNKNOWN;
        }
    }

    @Override
    public Operation remove(LeaderRecord record) {
        try {
            OwnerKey ownerKey = GuildsCoreContract.ownerKey(record.id());
            ApiResult<ActorSnapshot> snapshot = api.actors().byOwnerKey(ownerKey);
            if (snapshot.outcome() == ApiOutcome.NOT_FOUND) {
                return Operation.ok("not_registered", "EpicAI-Core registers no actor for " + ownerKey + ".");
            }
            if (!done(snapshot)) {
                return operation(snapshot);
            }
            return operation(api.actors().remove(
                    GuildsCoreContract.PLUGIN_KEY, snapshot.value().orElseThrow().actorId()));
        } catch (RuntimeException ex) {
            return operationFailure("remove_exception", "EpicAI-Core could not remove the guild leader", ex);
        }
    }

    @Override
    public Operation update(LeaderRecord record, GuildDefinition guild, boolean held) {
        try {
            ApiResult<ActorSnapshot> read = api.actors().byOwnerKey(GuildsCoreContract.ownerKey(record.id()));
            if (!done(read)) {
                return operation(read);
            }
            ActorSnapshot snapshot = read.value().orElseThrow();
            if (!snapshot.kind().equals(ActorKind.MANNEQUIN)) {
                return Operation.fail("owner_kind_conflict", "Guild leader owner belongs to another actor kind.");
            }
            if (!snapshot.bindingAvailable()) {
                return Operation.fail("mannequin_unbound", "Guild leader has no live mannequin binding.");
            }
            return apply(snapshot.actorId().value(), guild, held);
        } catch (RuntimeException ex) {
            return operationFailure("update_exception", "EpicAI-Core could not update the guild leader", ex);
        }
    }

    @Override
    public Operation setHoldPosition(UUID actorId, boolean held) {
        try {
            return operation(api.control().setHeld(
                    GuildsCoreContract.PLUGIN_KEY, new ActorId(actorId), held, held ? "guild_menu_open" : "guild_menu_closed"));
        } catch (RuntimeException ex) {
            return operationFailure("hold_exception", "EpicAI-Core could not change the guild leader's hold", ex);
        }
    }

    @Override
    public Optional<UUID> nearbyViewer(UUID actorId) {
        return api.actors().snapshot(new ActorId(actorId)).value()
                .filter(ActorSnapshot::bindingAvailable)
                .flatMap(ActorSnapshot::position)
                .flatMap(position -> {
                    World world = Bukkit.getWorld(position.worldId());
                    if (world == null) {
                        return Optional.empty();
                    }
                    Location centre = new Location(world, position.x(), position.y(), position.z());
                    return world.getNearbyPlayers(centre, 4D, 3D, 4D).stream()
                            .min(Comparator.comparingDouble(player -> player.getLocation().distanceSquared(centre)))
                            .map(Player::getUniqueId);
                });
    }

    @Override
    public Operation face(UUID actorId, UUID playerId) {
        try {
            return operation(api.control().look(
                    LookRequest.atEntity(GuildsCoreContract.PLUGIN_KEY, new ActorId(actorId), playerId)));
        } catch (RuntimeException ex) {
            return operationFailure("look_exception", "EpicAI-Core could not turn the guild leader", ex);
        }
    }

    @Override
    public Operation releaseFacing(UUID actorId) {
        try {
            return operation(api.control().releaseLook(GuildsCoreContract.PLUGIN_KEY, new ActorId(actorId)));
        } catch (RuntimeException ex) {
            return operationFailure("look_release_exception", "EpicAI-Core could not release the guild leader's look", ex);
        }
    }

    @Override
    public Optional<UUID> walk(UUID actorId, WorldPosition target) {
        try {
            ApiResult<NavigationRequestId> submitted = api.navigation().submit(new NavigationRequest(
                    GuildsCoreContract.PLUGIN_KEY,
                    new ActorId(actorId),
                    target,
                    NavigationPriority.ROUTINE,
                    NavigationMode.PHYSICAL,
                    ROAM_CONSTRAINTS,
                    ROAM_ARRIVAL,
                    GroundGait.WALK
            ));
            return submitted.value().map(NavigationRequestId::value);
        } catch (RuntimeException ex) {
            logger.log(Level.FINE, "EpicAI-Core refused a guild leader walk", ex);
            return Optional.empty();
        }
    }

    @Override
    public boolean walking(UUID requestId) {
        try {
            return api.navigation().status(new NavigationRequestId(requestId)).value()
                    .map(status -> ACTIVE_WALK_STATES.contains(status.state()))
                    .orElse(false);
        } catch (RuntimeException ex) {
            return false;
        }
    }

    @Override
    public void stopWalking(UUID actorId, UUID requestId) {
        try {
            api.navigation().cancel(GuildsCoreContract.PLUGIN_KEY, new ActorId(actorId), new NavigationRequestId(requestId));
        } catch (RuntimeException ex) {
            logger.log(Level.FINE, "EpicAI-Core could not cancel a guild leader walk", ex);
        }
    }

    @Override
    public AutoCloseable subscribe(BiConsumer<UUID, UUID> onUse, Consumer<UUID> onRebound) {
        ApiResult<EventSubscription> subscribed = api.events().subscribe(
                GuildsCoreContract.PLUGIN_KEY,
                Set.of(CoreEventKind.INTERACTION, CoreEventKind.ACTOR_LIFECYCLE),
                event -> {
                    if (event.actorId().isPresent()
                            && event.detail().orElse(null) instanceof CoreEventDetail.PlayerInteraction interaction
                            && interaction.action() == CoreEventDetail.InteractionAction.USE) {
                        onUse.accept(event.actorId().get().value(), interaction.playerId());
                    } else if (event.actorId().isPresent()
                            && event.detail().orElse(null) instanceof CoreEventDetail.ActorLifecycle lifecycle
                            && lifecycle.transition() == CoreEventDetail.ActorTransition.REBOUND) {
                        onRebound.accept(event.actorId().get().value());
                    }
                }
        );
        if (!done(subscribed)) {
            throw new IllegalStateException("EpicAI-Core refused the guild leader interaction subscription: "
                    + subscribed.code() + " - " + subscribed.message());
        }
        return subscribed.value().orElseThrow();
    }

    private Operation apply(UUID actorId, GuildDefinition guild, boolean held) {
        ActorId actor = new ActorId(actorId);
        Operation protection = reconcileConduct(actor);
        if (!protection.success()) {
            return protection;
        }
        ApiResult<ActorId> presented = api.mannequins().updatePresentation(
                GuildsCoreContract.PLUGIN_KEY, actor, presentationMapper.presentation(guild));
        if (!done(presented)) {
            return operation(presented);
        }
        ApiResult<ActorId> equipped = api.mannequins().ensureLoadout(
                GuildsCoreContract.PLUGIN_KEY, actor, presentationMapper.loadout(guild));
        if (!done(equipped)) {
            return operation(equipped);
        }
        return setHoldPosition(actorId, held);
    }

    /** Repairs the three Guilds-owned decisions on existing actors while preserving all unrelated conduct. */
    private Operation reconcileConduct(ActorId actor) {
        ApiResult<ActorConduct> read = api.actors().conduct(actor);
        if (!done(read)) {
            return operation(read);
        }
        ActorConduct current = read.value().orElseThrow();
        if (!current.damageability().equals(ActorDamageability.NONE)) {
            ApiResult<ActorId> immune = api.actors().setDamageability(
                    GuildsCoreContract.PLUGIN_KEY, actor, ActorDamageability.NONE);
            if (!done(immune)) {
                return operation(immune);
            }
        }
        if (current.reflexes().enabled(ActorReflex.THREAT_RESPONSE)) {
            ApiResult<ActorId> peaceful = api.actors().setReflexes(
                    GuildsCoreContract.PLUGIN_KEY, actor, current.reflexes().without(ActorReflex.THREAT_RESPONSE));
            if (!done(peaceful)) {
                return operation(peaceful);
            }
        }
        return current.consumesPlayerUse() ? Operation.ok("conduct_current", "Guildmaster conduct is current.")
                : operation(api.actors().setConsumesPlayerUse(GuildsCoreContract.PLUGIN_KEY, actor, true));
    }

    private Operation operation(ApiResult<?> result) {
        if (result == null) {
            return Operation.fail("null_result", "EpicAI-Core returned no result.");
        }
        return new Operation(done(result), result.code(), result.message());
    }

    /** Core reports a completed mutation as SUCCESS and a queued one as ACCEPTED; both carry a value. */
    private static boolean done(ApiResult<?> result) {
        return result.outcome() == ApiOutcome.SUCCESS || result.outcome() == ApiOutcome.ACCEPTED;
    }

    private Registration registrationFailure(String code, String message, RuntimeException ex) {
        logger.log(Level.WARNING, message, ex);
        return Registration.fail(code, message + ": " + ex.getMessage());
    }

    private Operation operationFailure(String code, String message, RuntimeException ex) {
        logger.log(Level.WARNING, message, ex);
        return Operation.fail(code, message + ": " + ex.getMessage());
    }
}
