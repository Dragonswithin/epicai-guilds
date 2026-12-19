package ai.epic.guilds.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class AtomicBenefitPlayerHandoffTest {
    @Test
    void exactInventoryPlanPublishesMarkerBeforeOneFullInventoryWrite() {
        List<String> calls = new ArrayList<>();

        AtomicBenefitPlayerHandoff.InventoryOutcome outcome =
                AtomicBenefitPlayerHandoff.applyExactInventory(
                        () -> {
                            calls.add("snapshot");
                            return "old";
                        },
                        contents -> {
                            calls.add("plan:" + contents);
                            return Optional.of("new");
                        },
                        () -> calls.add("marker"),
                        contents -> calls.add("inventory:" + contents)
                );

        assertThat(outcome).isEqualTo(
                AtomicBenefitPlayerHandoff.InventoryOutcome.APPLIED);
        assertThat(calls).containsExactly(
                "snapshot", "plan:old", "marker", "inventory:new");
    }

    @Test
    void inventoryDriftReturnsBeforeMarkerOrInventoryPublication() {
        List<String> calls = new ArrayList<>();

        AtomicBenefitPlayerHandoff.InventoryOutcome outcome =
                AtomicBenefitPlayerHandoff.applyExactInventory(
                        () -> {
                            calls.add("snapshot");
                            return "drifted";
                        },
                        contents -> {
                            calls.add("plan:" + contents);
                            return Optional.empty();
                        },
                        () -> calls.add("marker"),
                        contents -> calls.add("inventory:" + contents)
                );

        assertThat(outcome).isEqualTo(
                AtomicBenefitPlayerHandoff.InventoryOutcome.DRIFTED);
        assertThat(calls).containsExactly("snapshot", "plan:drifted");
    }

    @Test
    void inventoryPublicationFailureEscapesAfterMarkerForQuarantine() {
        List<String> calls = new ArrayList<>();

        assertThatThrownBy(() -> AtomicBenefitPlayerHandoff.applyExactInventory(
                () -> "old",
                ignored -> Optional.of("new"),
                () -> calls.add("marker"),
                contents -> {
                    calls.add("inventory:" + contents);
                    throw new IllegalStateException("Bukkit inventory write failed");
                }
        )).isInstanceOf(IllegalStateException.class)
                .hasMessage("Bukkit inventory write failed");

        assertThat(calls).containsExactly("marker", "inventory:new");
    }

    @Test
    void markerFailureEscapesWithoutStartingInventoryPublication() {
        List<String> calls = new ArrayList<>();

        assertThatThrownBy(() -> AtomicBenefitPlayerHandoff.applyExactInventory(
                () -> "old",
                ignored -> Optional.of("new"),
                () -> {
                    calls.add("marker");
                    throw new IllegalStateException("marker publication failed");
                },
                contents -> calls.add("inventory:" + contents)
        )).isInstanceOf(IllegalStateException.class)
                .hasMessage("marker publication failed");

        assertThat(calls).containsExactly("marker");
    }

    @Test
    void activeBoostBlockedByLiveEffectDoesNotPublishMarker() {
        List<String> calls = new ArrayList<>();
        Effect current = new Effect(2, 2_000);
        Effect requested = new Effect(1, 1_200);

        AtomicBenefitPlayerHandoff.BoostOutcome outcome =
                AtomicBenefitPlayerHandoff.applyBoost(
                        AtomicBenefitPlayerHandoff.BoostMode.ACTIVE_USE,
                        requested,
                        () -> current,
                        (previous, ignored) -> false,
                        (observed, ignored) -> false,
                        Effect::equals,
                        () -> calls.add("marker"),
                        ignored -> calls.add("add")
                );

        assertThat(outcome).isEqualTo(
                AtomicBenefitPlayerHandoff.BoostOutcome.BLOCKED_CURRENT);
        assertThat(calls).isEmpty();
    }

    @Test
    void acceptedBoostPublishesMarkerBeforeAddAndVerifiesLiveEffect() {
        List<String> calls = new ArrayList<>();
        Effect previous = new Effect(0, 600);
        Effect requested = new Effect(1, 1_200);
        AtomicReference<Effect> live = new AtomicReference<>(previous);

        AtomicBenefitPlayerHandoff.BoostOutcome outcome =
                AtomicBenefitPlayerHandoff.applyBoost(
                        AtomicBenefitPlayerHandoff.BoostMode.ACTIVE_USE,
                        requested,
                        live::get,
                        (current, expected) -> true,
                        Effect::equals,
                        Effect::equals,
                        () -> calls.add("marker"),
                        effect -> {
                            calls.add("add");
                            live.set(effect);
                        }
                );

        assertThat(outcome).isEqualTo(
                AtomicBenefitPlayerHandoff.BoostOutcome.APPLIED);
        assertThat(calls).containsExactly("marker", "add");
    }

    @Test
    void rejectedBoostWithUnchangedLiveEffectIsSafeWithoutRollback() {
        Effect previous = new Effect(0, 600);
        Effect requested = new Effect(1, 1_200);
        AtomicReference<Effect> live = new AtomicReference<>(previous);

        AtomicBenefitPlayerHandoff.BoostOutcome outcome =
                AtomicBenefitPlayerHandoff.applyBoost(
                        AtomicBenefitPlayerHandoff.BoostMode.ACTIVE_USE,
                        requested,
                        live::get,
                        (current, expected) -> true,
                        (observed, expected) -> false,
                        Effect::equals,
                        () -> { },
                        ignored -> { }
                );

        assertThat(outcome).isEqualTo(
                AtomicBenefitPlayerHandoff.BoostOutcome.REJECTED);
        assertThat(live.get()).isSameAs(previous);
    }

    @Test
    void failedPostconditionNeverOverwritesReentrantDifferentEffect() {
        Effect previous = new Effect(0, 600);
        Effect requested = new Effect(1, 1_200);
        Effect reentrant = new Effect(0, 900);
        AtomicReference<Effect> live = new AtomicReference<>(previous);

        AtomicBenefitPlayerHandoff.BoostOutcome outcome =
                AtomicBenefitPlayerHandoff.applyBoost(
                        AtomicBenefitPlayerHandoff.BoostMode.ACTIVE_USE,
                        requested,
                        live::get,
                        (current, expected) -> true,
                        (observed, expected) -> false,
                        Effect::equals,
                        () -> { },
                        ignored -> live.set(reentrant)
                );

        assertThat(outcome).isEqualTo(
                AtomicBenefitPlayerHandoff.BoostOutcome.AMBIGUOUS);
        assertThat(live.get()).isSameAs(reentrant);
    }

    @Test
    void concurrentlyPublishedSatisfyingEffectCountsAsApplied() {
        Effect previous = new Effect(0, 600);
        Effect requested = new Effect(1, 1_200);
        Effect stronger = new Effect(2, 2_400);
        AtomicReference<Effect> live = new AtomicReference<>(previous);

        AtomicBenefitPlayerHandoff.BoostOutcome outcome =
                AtomicBenefitPlayerHandoff.applyBoost(
                        AtomicBenefitPlayerHandoff.BoostMode.ACTIVE_USE,
                        requested,
                        live::get,
                        (current, expected) -> true,
                        (observed, expected) -> observed.amplifier() >= expected.amplifier()
                                && observed.durationTicks() >= expected.durationTicks(),
                        Effect::equals,
                        () -> { },
                        ignored -> live.set(stronger)
                );

        assertThat(outcome).isEqualTo(
                AtomicBenefitPlayerHandoff.BoostOutcome.APPLIED);
        assertThat(live.get()).isSameAs(stronger);
    }

    @Test
    void ambiguousBoostAddFailureEscapesAfterMarkerForQuarantine() {
        List<String> calls = new ArrayList<>();
        Effect requested = new Effect(1, 1_200);

        assertThatThrownBy(() -> AtomicBenefitPlayerHandoff.applyBoost(
                AtomicBenefitPlayerHandoff.BoostMode.ACTIVE_USE,
                requested,
                () -> null,
                (current, expected) -> true,
                (observed, expected) -> false,
                Effect::equals,
                () -> calls.add("marker"),
                effect -> {
                    calls.add("add");
                    throw new IllegalStateException("Bukkit effect add failed");
                }
        )).isInstanceOf(IllegalStateException.class)
                .hasMessage("Bukkit effect add failed");

        assertThat(calls).containsExactly("marker", "add");
    }

    @Test
    void recoveryAlreadySatisfiedPublishesMarkerWithoutRepeatingAdd() {
        List<String> calls = new ArrayList<>();
        Effect requested = new Effect(1, 1_200);

        AtomicBenefitPlayerHandoff.BoostOutcome outcome =
                AtomicBenefitPlayerHandoff.applyBoost(
                        AtomicBenefitPlayerHandoff.BoostMode.RECOVERY,
                        requested,
                        () -> requested,
                        (current, expected) -> true,
                        Effect::equals,
                        Effect::equals,
                        () -> calls.add("marker"),
                        effect -> calls.add("add")
                );

        assertThat(outcome).isEqualTo(
                AtomicBenefitPlayerHandoff.BoostOutcome.ALREADY_SATISFIED);
        assertThat(calls).containsExactly("marker");
    }

    @Test
    void recoveryBlockedByRealPolicyDoesNotPublishMarkerOrConsumeReceipt() {
        List<String> calls = new ArrayList<>();
        BoostEffectPolicy.EffectStrength current =
                new BoostEffectPolicy.EffectStrength(2, 1);
        BoostEffectPolicy.EffectStrength requested =
                new BoostEffectPolicy.EffectStrength(1, 1_200);

        AtomicBenefitPlayerHandoff.BoostOutcome outcome =
                AtomicBenefitPlayerHandoff.applyBoost(
                        AtomicBenefitPlayerHandoff.BoostMode.RECOVERY,
                        requested,
                        () -> current,
                        (observed, expected) -> BoostEffectPolicy.decide(observed, expected)
                                == BoostEffectPolicy.Decision.APPLY,
                        BoostEffectPolicy::applied,
                        BoostEffectPolicy::sameEffectWithTickTolerance,
                        () -> calls.add("marker"),
                        effect -> calls.add("add")
                );

        assertThat(outcome).isEqualTo(
                AtomicBenefitPlayerHandoff.BoostOutcome.BLOCKED_CURRENT);
        assertThat(calls).isEmpty();
    }

    private record Effect(int amplifier, int durationTicks) {
    }
}
