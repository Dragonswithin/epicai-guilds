package ai.epic.guilds.service;

import static org.assertj.core.api.Assertions.assertThat;
import org.bukkit.potion.PotionEffect;
import org.junit.jupiter.api.Test;

class BoostEffectPolicyTest {
    private static final BoostEffectPolicy.EffectStrength REQUESTED = strength(1, 1_200);

    @Test
    void appliesOnlyWhenRequestedEffectImprovesWithoutReducingEitherDimension() {
        assertThat(BoostEffectPolicy.decide(null, REQUESTED))
                .isEqualTo(BoostEffectPolicy.Decision.APPLY);
        assertThat(BoostEffectPolicy.decide(strength(0, 1_199), REQUESTED))
                .isEqualTo(BoostEffectPolicy.Decision.APPLY);
        assertThat(BoostEffectPolicy.decide(strength(1, 1_199), REQUESTED))
                .isEqualTo(BoostEffectPolicy.Decision.APPLY);
        assertThat(BoostEffectPolicy.decide(strength(0, 1_200), REQUESTED))
                .isEqualTo(BoostEffectPolicy.Decision.APPLY);
    }

    @Test
    void preservesCurrentEffectWhenRequestedWouldTradeAmplifierForDuration() {
        assertThat(BoostEffectPolicy.decide(strength(2, 1), REQUESTED))
                .isEqualTo(BoostEffectPolicy.Decision.PRESERVE_CURRENT);
        assertThat(BoostEffectPolicy.decide(strength(2, 1_200), REQUESTED))
                .isEqualTo(BoostEffectPolicy.Decision.PRESERVE_CURRENT);
        assertThat(BoostEffectPolicy.decide(strength(0, 20_000), REQUESTED))
                .isEqualTo(BoostEffectPolicy.Decision.PRESERVE_CURRENT);
    }

    @Test
    void preservesEqualOrLongerSameAmplifierEffectWithoutConsumingUse() {
        assertThat(BoostEffectPolicy.decide(strength(1, 1_200), REQUESTED))
                .isEqualTo(BoostEffectPolicy.Decision.PRESERVE_CURRENT);
        assertThat(BoostEffectPolicy.decide(strength(1, 5_000), REQUESTED))
                .isEqualTo(BoostEffectPolicy.Decision.PRESERVE_CURRENT);
    }

    @Test
    void preservesInfiniteCurrentDurationAndSupportsInfinitePostconditions() {
        BoostEffectPolicy.EffectStrength infinite = strength(
                1, PotionEffect.INFINITE_DURATION);

        assertThat(BoostEffectPolicy.decide(infinite, REQUESTED))
                .isEqualTo(BoostEffectPolicy.Decision.PRESERVE_CURRENT);
        assertThat(BoostEffectPolicy.applied(infinite, REQUESTED)).isTrue();
        assertThat(BoostEffectPolicy.applied(REQUESTED, infinite)).isFalse();
    }

    @Test
    void verifiesObservedPostconditionWithOneTickSchedulingTolerance() {
        assertThat(BoostEffectPolicy.applied(strength(1, 1_199), REQUESTED)).isTrue();
        assertThat(BoostEffectPolicy.applied(strength(2, 1_199), REQUESTED)).isTrue();
        assertThat(BoostEffectPolicy.applied(strength(1, 1_198), REQUESTED)).isFalse();
        assertThat(BoostEffectPolicy.applied(null, REQUESTED)).isFalse();
    }

    @Test
    void provesRejectedAddPreservedPreviousEffectWithOneTickToleranceOnly() {
        BoostEffectPolicy.EffectStrength previous = strength(1, 600);

        assertThat(BoostEffectPolicy.sameEffectWithTickTolerance(
                strength(1, 600), previous)).isTrue();
        assertThat(BoostEffectPolicy.sameEffectWithTickTolerance(
                strength(1, 599), previous)).isTrue();
        assertThat(BoostEffectPolicy.sameEffectWithTickTolerance(
                strength(1, 598), previous)).isFalse();
        assertThat(BoostEffectPolicy.sameEffectWithTickTolerance(
                strength(2, 599), previous)).isFalse();
    }

    private static BoostEffectPolicy.EffectStrength strength(int amplifier, int duration) {
        return new BoostEffectPolicy.EffectStrength(amplifier, duration);
    }
}
