package ai.epic.guilds.service;

import static org.assertj.core.api.Assertions.assertThat;

import ai.epic.core.api.*;
import ai.epic.core.api.actor.*;
import ai.epic.core.api.capability.*;
import ai.epic.core.api.control.ControlService;
import ai.epic.core.api.event.*;
import ai.epic.core.api.mannequin.*;
import ai.epic.guilds.domain.GuildDefinition;
import ai.epic.guilds.domain.LeaderRecord;
import ai.epic.guilds.domain.MannequinDefinition;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.*;
import java.util.function.BiFunction;
import java.util.logging.Logger;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;

/**
 * Drives real Guilds creation, restore, event dispatch and the read of a leader's presence against
 * narrowly recorded Core API calls.
 */
class CoreLeaderConductTest {
    private final ActorId actor = new ActorId(UUID.randomUUID());
    private final UUID player = UUID.randomUUID();
    private final ActorProviderKey body = ActorProviderKey.paperMannequin(UUID.randomUUID());
    private final WorldPosition anchor = new WorldPosition(UUID.randomUUID(), "minecraft:overworld", 0, 64, 0, 0, 0);
    private final LeaderRecord record = new LeaderRecord(1, "miner", "world", anchor.worldKey(), 0, 64, 0, 0, 0,
            actor.value(), null, Instant.EPOCH);
    private final GuildDefinition guild = new GuildDefinition("miner", "Mining", "Miner", Material.STONE, Map.of(),
            List.of(), List.of(), List.of(), Map.of(), Set.of(), Set.of(), List.of(),
            new MannequinDefinition("Miner", "", "", null, null, null, Map.of()));
    private final List<String> changes = new ArrayList<>();
    private ActorConduct conduct = ActorConduct.DEFAULT;
    private ActorSnapshot existing;
    private ApiResult<?> lookupFailure;
    private CoreEventListener listener;

    @Test
    void newOwnerConsumesUseIsImmuneAndCannotReactToThreats() {
        assertThat(platform().ensure(record, guild, anchor, false).success()).isTrue();
        assertThat(changes).containsExactly("ensure");
        assertThat(conduct.consumesPlayerUse()).isTrue();
        assertThat(conduct.damageability()).isEqualTo(ActorDamageability.NONE);
        assertThat(conduct.reflexes().disabled()).containsExactly(ActorReflex.THREAT_RESPONSE);
        assertThat(conduct.collidable()).isFalse();
    }

    @Test
    void restoreRepairsOnlyOwnedRulesOnOriginalActorThenRegistersWithoutRepeatingChanges() {
        existing = bound();
        var reflexes = conduct.reflexes().without(ActorReflex.FOOD_RECOVERY);
        conduct = new ActorConduct(false, ActorDamageability.ALL, reflexes, conduct.threatResponse(),
                conduct.hunger(), false, conduct.mobTargeting(), false);
        var platform = platform();
        assertThat(platform.ensure(record, guild, anchor, false).binding().actorId()).isEqualTo(actor.value());
        assertThat(changes).containsExactly("setDamageability", "setReflexes", "setConsumesPlayerUse",
                "updatePresentation", "ensureLoadout", "setHeld");
        changes.clear();
        assertThat(platform.ensure(record, guild, anchor, false).success()).isTrue();
        assertThat(changes).containsExactly("updatePresentation", "ensureLoadout", "setHeld");
        assertThat(conduct.reflexes().disabled()).containsExactlyInAnyOrder(ActorReflex.FOOD_RECOVERY, ActorReflex.THREAT_RESPONSE);
        assertThat(conduct.possessable()).isFalse();
    }

    @Test
    void onlyUseDispatchesMenuAndOnlyReboundRetriesAnActor() {
        var used = new ArrayList<UUID>();
        var rebound = new ArrayList<UUID>();
        platform().subscribe((actorId, viewer) -> used.add(viewer), rebound::add);
        emit(new CoreEventDetail.PlayerInteraction(player, CoreEventDetail.InteractionAction.ATTACK));
        emit(new CoreEventDetail.PlayerInteraction(player, CoreEventDetail.InteractionAction.USE));
        emit(new CoreEventDetail.ActorLifecycle(CoreEventDetail.ActorTransition.UNBOUND, Optional.empty()));
        emit(new CoreEventDetail.ActorLifecycle(CoreEventDetail.ActorTransition.REBOUND, Optional.empty()));
        assertThat(used).containsExactly(player);
        assertThat(rebound).containsExactly(actor.value());
    }

    @Test
    void presenceFollowsCoresActorAndChangesNothing() {
        var platform = platform();
        assertThat(platform.presence(record)).isEqualTo(LeaderStanding.Presence.NOT_REGISTERED);
        existing = actor(ActorLifecycleState.ACTIVE, true);
        assertThat(platform.presence(record)).isEqualTo(LeaderStanding.Presence.PRESENT);
        existing = actor(ActorLifecycleState.ACTIVE, false);
        assertThat(platform.presence(record)).isEqualTo(LeaderStanding.Presence.AWAY);
        existing = actor(ActorLifecycleState.REVIEW_REQUIRED, false);
        assertThat(platform.presence(record)).isEqualTo(LeaderStanding.Presence.NEEDS_REVIEW);
        lookupFailure = ApiResult.failure(ApiOutcome.UNAVAILABLE, "starting", "starting");
        assertThat(platform.presence(record)).isEqualTo(LeaderStanding.Presence.UNKNOWN);
        assertThat(changes).isEmpty();
    }

    private void emit(CoreEventDetail detail) {
        CoreEventKind kind = detail instanceof CoreEventDetail.PlayerInteraction
                ? CoreEventKind.INTERACTION : CoreEventKind.ACTOR_LIFECYCLE;
        listener.onCoreEvent(new CoreEvent(1, kind, Optional.of(actor), Optional.empty(), "test", 1, Instant.EPOCH,
                Optional.of(detail), UUID.randomUUID()));
    }

    private ActorSnapshot bound() {
        return actor(ActorLifecycleState.ACTIVE, true);
    }

    private ActorSnapshot actor(ActorLifecycleState lifecycle, boolean body) {
        var capabilities = new ActorCapabilitySet(Set.of());
        var profile = new ActorPhysicalProfile(1, .6, 1.8, 1.5, 1.62, .6, .1, .13, .02, .026, 0, .42, 3, true, capabilities);
        return new ActorSnapshot(actor, ActorKind.MANNEQUIN, this.body, GuildsCoreContract.ownerKey(1), Set.of(),
                lifecycle, profile, capabilities, ActorChunkResidencyPolicy.PLAYER_LOADED_ONLY,
                Optional.of(anchor), body, Instant.EPOCH);
    }

    private CoreLeaderPlatform platform() {
        ActorService actors = stub(ActorService.class, (method, args) -> {
            if (method.equals("byOwnerKey") && lookupFailure != null) return lookupFailure;
            if (method.equals("byOwnerKey")) return existing == null
                    ? ApiResult.failure(ApiOutcome.NOT_FOUND, "missing", "missing") : ApiResult.success(existing);
            if (method.equals("conduct")) return ApiResult.success(conduct);
            changes.add(method);
            assertThat(args[0]).isEqualTo(GuildsCoreContract.PLUGIN_KEY);
            assertThat(args[1]).isEqualTo(actor);
            var immune = method.equals("setDamageability") ? (ActorDamageability) args[2] : conduct.damageability();
            var reflexes = method.equals("setReflexes") ? (ActorReflexes) args[2] : conduct.reflexes();
            boolean consumes = method.equals("setConsumesPlayerUse") ? (Boolean) args[2] : conduct.consumesPlayerUse();
            conduct = new ActorConduct(false, immune, reflexes, conduct.threatResponse(), conduct.hunger(),
                    conduct.possessable(), conduct.mobTargeting(), consumes);
            return ApiResult.success(actor);
        });
        var mannequins = stub(MannequinService.class, (method, args) -> {
            changes.add(method);
            if (method.equals("ensure")) {
                conduct = ((EnsureMannequinRequest) args[0]).conduct();
                return ApiResult.success(new MannequinRegistration(actor, body, true));
            }
            return ApiResult.success(actor);
        });
        var control = stub(ControlService.class, (method, args) -> { changes.add(method); return ApiResult.success(actor); });
        var events = stub(EventService.class, (method, args) -> {
            listener = (CoreEventListener) args[2];
            return ApiResult.success(stub(EventSubscription.class, (name, ignored) -> null));
        });
        var api = stub(EpicAiCoreApi.class, (method, args) -> switch (method) {
            case "actors" -> actors;
            case "control" -> control;
            case "events" -> events;
            case "mannequins" -> mannequins;
            default -> throw new AssertionError(method);
        });
        return new CoreLeaderPlatform(api, new LeaderPresentationMapper(Logger.getAnonymousLogger()), Logger.getAnonymousLogger());
    }

    private static <T> T stub(Class<T> type, BiFunction<String, Object[], Object> call) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (receiver, method, args) -> call.apply(method.getName(), args)));
    }
}
