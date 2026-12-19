package ai.epic.guilds.service;

import java.util.Objects;
import org.bukkit.potion.PotionEffect;

/** Deterministic same-effect and post-application rules for atomic Boost uses. */
public final class BoostEffectPolicy {
    private BoostEffectPolicy() {
    }

    /**
     * Applies only when the requested effect is at least as strong and at least
     * as long as the current effect, and improves one of those dimensions.
     * Otherwise the live effect is preserved so a Boost never trades strength
     * for duration, trades duration for strength, or consumes a use for no gain.
     */
    public static Decision decide(PotionEffect current, PotionEffect requested) {
        Objects.requireNonNull(requested, "requested");
        if (current == null) {
            return Decision.APPLY;
        }
        if (!current.getType().equals(requested.getType())) {
            throw new IllegalArgumentException("current and requested effects must have the same type");
        }
        return decide(
                new EffectStrength(current.getAmplifier(), current.getDuration()),
                new EffectStrength(requested.getAmplifier(), requested.getDuration())
        );
    }

    static Decision decide(EffectStrength current, EffectStrength requested) {
        Objects.requireNonNull(requested, "requested");
        if (current == null) {
            return Decision.APPLY;
        }
        int durationComparison = compareDuration(
                current.durationTicks(), requested.durationTicks());
        boolean wouldReduceAmplifier = current.amplifier() > requested.amplifier();
        boolean wouldReduceDuration = durationComparison > 0;
        boolean wouldMakeNoImprovement = current.amplifier() == requested.amplifier()
                && durationComparison == 0;
        if (wouldReduceAmplifier || wouldReduceDuration || wouldMakeNoImprovement) {
            return Decision.PRESERVE_CURRENT;
        }
        return Decision.APPLY;
    }

    /** Verifies the live effect is at least the exact benefit that was promised. */
    public static boolean applied(PotionEffect observed, PotionEffect requested) {
        Objects.requireNonNull(requested, "requested");
        return observed != null
                && observed.getType().equals(requested.getType())
                && applied(
                        new EffectStrength(observed.getAmplifier(), observed.getDuration()),
                        new EffectStrength(requested.getAmplifier(), requested.getDuration())
                );
    }

    static boolean applied(EffectStrength observed, EffectStrength requested) {
        Objects.requireNonNull(requested, "requested");
        return observed != null
                && observed.amplifier() >= requested.amplifier()
                && durationAtLeastWithTickTolerance(
                        observed.durationTicks(), requested.durationTicks());
    }

    /**
     * Compares one live effect with a prior snapshot while allowing the single
     * tick that can elapse between Bukkit reads. This is deliberately stricter
     * than {@link #applied(PotionEffect, PotionEffect)}: it is only used to
     * prove a rejected add left the prior effect in place.
     */
    public static boolean sameEffectWithTickTolerance(
            PotionEffect observed,
            PotionEffect previous
    ) {
        if (observed == null || previous == null) {
            return observed == previous;
        }
        return observed.getType().equals(previous.getType())
                && observed.getAmplifier() == previous.getAmplifier()
                && observed.isAmbient() == previous.isAmbient()
                && observed.hasParticles() == previous.hasParticles()
                && observed.hasIcon() == previous.hasIcon()
                && sameDurationWithTickTolerance(
                        observed.getDuration(), previous.getDuration());
    }

    static boolean sameEffectWithTickTolerance(
            EffectStrength observed,
            EffectStrength previous
    ) {
        if (observed == null || previous == null) {
            return observed == previous;
        }
        return observed.amplifier() == previous.amplifier()
                && sameDurationWithTickTolerance(
                        observed.durationTicks(), previous.durationTicks());
    }

    private static int compareDuration(int leftTicks, int rightTicks) {
        if (leftTicks == PotionEffect.INFINITE_DURATION) {
            return rightTicks == PotionEffect.INFINITE_DURATION ? 0 : 1;
        }
        if (rightTicks == PotionEffect.INFINITE_DURATION) {
            return -1;
        }
        return Integer.compare(leftTicks, rightTicks);
    }

    private static boolean durationAtLeastWithTickTolerance(
            int observedTicks,
            int requestedTicks
    ) {
        if (observedTicks == PotionEffect.INFINITE_DURATION) {
            return true;
        }
        if (requestedTicks == PotionEffect.INFINITE_DURATION) {
            return false;
        }
        return observedTicks >= requestedTicks - 1;
    }

    private static boolean sameDurationWithTickTolerance(
            int observedTicks,
            int previousTicks
    ) {
        if (observedTicks == PotionEffect.INFINITE_DURATION
                || previousTicks == PotionEffect.INFINITE_DURATION) {
            return observedTicks == previousTicks;
        }
        return observedTicks == previousTicks || observedTicks == previousTicks - 1;
    }

    record EffectStrength(int amplifier, int durationTicks) {
        EffectStrength {
            if (amplifier < 0
                    || (durationTicks <= 0 && durationTicks != PotionEffect.INFINITE_DURATION)) {
                throw new IllegalArgumentException("effect strength fields are invalid");
            }
        }
    }

    public enum Decision {
        APPLY,
        PRESERVE_CURRENT
    }
}
