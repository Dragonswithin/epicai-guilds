package ai.epic.guilds.service;

import ai.epic.core.api.ApiResult;
import ai.epic.core.api.world.WorldIdentityService;
import ai.epic.core.api.world.WorldReplacement;
import ai.epic.guilds.storage.GuildRepository;
import ai.epic.guilds.storage.WorldBoundClear;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;

/**
 * Clears what Guilds holds bound to a world that has been replaced, once, at enable. EpicAI-Core keeps
 * every world replacement it has noticed and serves the list read-only
 * ({@code EpicAiCoreApi.worlds().replacements()}, API 3.11), and has already removed every Core
 * actor of an old world, Guilds' leader bodies among them, before Guilds enables.
 *
 * <p>Guilds' world-bound rows, its guild leaders and Guild Works placements, carry a world key but
 * no world id. So Guilds keeps a durable marker per world key: the previous world ids of the
 * replacements it has handled. A world id is random and never reused, so the marker cannot mistake
 * a later replacement for one already handled, even if Core's own record were lost and its
 * generations began again. For each world key with a listed replacement whose previous id is not
 * in its marker (no marker means none handled), it deletes that world's leader rows and placements
 * and marks those replacements handled, in one transaction
 * ({@link GuildRepository#clearWorldBoundData}), and logs one WARN block of counts. An empty list,
 * or replacements all handled, clear nothing. The first start that finds 1dbe2cf's generation
 * marker carries it over as handled previous ids before anything is decided, so a replacement it
 * had handled is not handled again.
 *
 * <p>Not bound to a world, so never cleared: players' membership, Guild XP, levels, Assignments,
 * streaks, Kit cooldowns, Boost uses, preferences, receipts and operation records, shop stock,
 * Guild Works donations and prices.
 *
 * <p>Runs on the enabling thread before the leaders are restored; its storage calls are short and
 * synchronous, as the rest of the enable's storage setup is. A failure to read Core's list stops
 * the enable, since Guilds cannot know whether its leaders still stand in their world.
 */
public final class WorldResetReconciler {
    private WorldResetReconciler() {
    }

    /**
     * Handles every replacement Core lists that Guilds has not handled yet.
     *
     * @param worlds Core's world-identity service
     * @param repository Guilds' storage
     * @param logger where the WARN block goes
     * @param now when
     * @return the worlds cleared, empty when none
     * @throws IllegalStateException when Core cannot list its world replacements
     */
    public static List<WorldBoundClear> reconcile(
            WorldIdentityService worlds,
            GuildRepository repository,
            Logger logger,
            Instant now
    ) {
        ApiResult<List<WorldReplacement>> replacements = worlds.replacements();
        if (!replacements.succeeded() || replacements.value().isEmpty()) {
            throw new IllegalStateException("EpicAI-Core could not list its world replacements ("
                    + replacements.code() + ": " + replacements.message() + ")");
        }
        carryOverGenerationMarker(replacements.value().get(), repository, now);
        Map<String, Set<UUID>> handled = repository.handledWorldReplacements();
        Map<String, Set<UUID>> unhandled = new LinkedHashMap<>();
        for (WorldReplacement replacement : replacements.value().get()) {
            if (unhandled(handled.get(replacement.worldKey()), replacement.previousId())) {
                unhandled.computeIfAbsent(replacement.worldKey(), ignored -> new LinkedHashSet<>())
                        .add(replacement.previousId());
            }
        }
        List<WorldBoundClear> cleared = new ArrayList<>();
        unhandled.forEach((worldKey, previousIds) ->
                cleared.add(repository.clearWorldBoundData(worldKey, previousIds, now)));
        if (!cleared.isEmpty()) {
            logger.warning(warning(cleared));
        }
        return List.copyOf(cleared);
    }

    /**
     * Carries 1dbe2cf's generation marker over, once: every listed replacement of a key whose
     * generation that marker covered becomes a handled previous id, and the old table is dropped,
     * in one transaction. A replacement it did not cover is left to clear as usual.
     */
    private static void carryOverGenerationMarker(
            List<WorldReplacement> replacements,
            GuildRepository repository,
            Instant now
    ) {
        Optional<Map<String, Long>> legacy = repository.legacyHandledWorldGenerations();
        if (legacy.isEmpty()) {
            return;
        }
        Map<String, Set<UUID>> handled = new LinkedHashMap<>();
        for (WorldReplacement replacement : replacements) {
            Long generation = legacy.get().get(replacement.worldKey());
            if (generation != null && replacement.generation() <= generation) {
                handled.computeIfAbsent(replacement.worldKey(), ignored -> new LinkedHashSet<>())
                        .add(replacement.previousId());
            }
        }
        repository.migrateHandledWorldReplacements(handled, now);
    }

    /**
     * Whether one listed replacement is still to be handled.
     *
     * @param handledPreviousIds the previous world ids Guilds has handled for its key, or null for none
     * @param previousId the replacement's previous world id
     * @return true when Guilds has not handled this replacement
     */
    static boolean unhandled(Set<UUID> handledPreviousIds, UUID previousId) {
        return handledPreviousIds == null || !handledPreviousIds.contains(previousId);
    }

    static String warning(List<WorldBoundClear> cleared) {
        StringBuilder text = new StringBuilder(
                "EpicAI-Core reports a replaced world; Guilds cleared what was bound to the old one:");
        for (WorldBoundClear world : cleared) {
            text.append("\n  ").append(world.worldKey()).append(": ")
                    .append(world.leaders()).append(" guild leader(s), ")
                    .append(world.placements()).append(" Guild Works placement(s)");
        }
        text.append("\n  Kept: guild membership, progress, Assignments, Kits, Boosts, receipts, shop stock"
                + " and prices. Respawn guildmasters with /epicaiguilds leader spawn <guild>.");
        return text.toString();
    }
}
