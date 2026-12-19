package ai.epic.guilds.acceptance;

import ai.epic.guilds.spi.MutationBoundary;
import java.time.Instant;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * One armed restart checkpoint: which boundary, for which player and, at an Atomic-benefit
 * boundary, which receipt kind, until when. {@link #parse} is the only validation of operator
 * input, so an arm that exists is well formed; the TTL stays short so a forgotten arm cannot catch
 * a later action. Immutable and free of Bukkit state.
 *
 * @param checkpoint the boundary to suspend at
 * @param player the only player the arm applies to
 * @param kind the exact {@code AtomicBenefitReceipt.Kind} name, or null at a non-benefit boundary
 * @param expiresAt when the arm stops applying
 */
record CheckpointArm(MutationBoundary checkpoint, UUID player, String kind, Instant expiresAt) {
    static final long MIN_TTL_SECONDS = 30L;
    static final long MAX_TTL_SECONDS = 600L;
    static final Set<String> BENEFIT_KINDS = Set.of(
            "KIT_CLAIM", "BOOST_USE", "SHOP_MATERIAL_PURCHASE", "SHOP_POTION_PURCHASE");

    /**
     * Validates one arm request.
     *
     * @throws IllegalArgumentException with a reason fit to show the operator
     */
    static CheckpointArm parse(
            String checkpointName,
            String playerText,
            String kindText,
            long ttlSeconds,
            Instant now
    ) {
        MutationBoundary boundary;
        try {
            boundary = MutationBoundary.valueOf(checkpointName.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("unknown checkpoint: " + checkpointName, ex);
        }
        UUID player;
        try {
            player = UUID.fromString(playerText);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("player must be a canonical UUID", ex);
        }
        if (!player.toString().equalsIgnoreCase(playerText)) {
            throw new IllegalArgumentException("player must be a canonical UUID");
        }
        String kind = kindText == null ? null : kindText.toUpperCase(Locale.ROOT);
        if (boundary.atomicBenefit() && (kind == null || !BENEFIT_KINDS.contains(kind))) {
            throw new IllegalArgumentException(boundary + " requires a kind: " + BENEFIT_KINDS);
        }
        if (!boundary.atomicBenefit() && kind != null) {
            throw new IllegalArgumentException("kind is valid only at an Atomic-benefit checkpoint");
        }
        if (ttlSeconds < MIN_TTL_SECONDS || ttlSeconds > MAX_TTL_SECONDS) {
            throw new IllegalArgumentException(
                    "ttl must be " + MIN_TTL_SECONDS + ".." + MAX_TTL_SECONDS + " seconds");
        }
        return new CheckpointArm(boundary, player, kind, now.plusSeconds(ttlSeconds));
    }
}
