package ai.epic.guilds.storage;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Outcome of inspecting or applying the one-time HELGuilds database import
 * ({@link HelGuildsDatabaseImport}).
 *
 * <p>An inspection fills every field except {@code importedAt} and changes nothing. An applied
 * import has an empty blocker list and a non-null {@code importedAt}; a refused one keeps its
 * blockers and leaves {@code importedAt} null, and nothing was written. {@code sourceRows} maps
 * each imported table to its row count in the source database, in import order.
 * {@code legacyLeaders} identifies each source row and its recorded body, if any, in leader id
 * order. These are database facts; the import never looks up or changes a native body.
 */
public record HelGuildsImportReport(
        Path source,
        Map<String, Long> sourceRows,
        List<String> blockers,
        List<LegacyLeader> legacyLeaders,
        Instant importedAt
) {
    public HelGuildsImportReport {
        sourceRows = Collections.unmodifiableMap(new LinkedHashMap<>(sourceRows));
        blockers = List.copyOf(blockers);
        legacyLeaders = List.copyOf(legacyLeaders);
    }

    /** A HELGuilds source row with its original guild id, recorded anchor and optional entity id. */
    public record LegacyLeader(
            long id, String guildId, String worldName, String worldKey, double x, double y, double z,
            Optional<UUID> entityId
    ) {
        /** Identifies the row for the operator's preview and import log. */
        public String description() {
            return "Source leader #" + id + " guild=" + guildId + " world=" + worldName + " key=" + worldKey
                    + " anchor=(" + x + ", " + y + ", " + z + ") entity="
                    + entityId.map(UUID::toString).orElse("unrecorded");
        }
    }

    /** Returns the recorded mannequin UUIDs in leader id order. */
    public List<UUID> legacyLeaderEntities() {
        return legacyLeaders.stream().flatMap(leader -> leader.entityId().stream()).toList();
    }

    static HelGuildsImportReport blocked(Path source, String blocker) {
        return new HelGuildsImportReport(source, Map.of(), List.of(blocker), List.of(), null);
    }

    /** True when nothing prevents the import; an applied report is always ready. */
    public boolean ready() {
        return blockers.isEmpty();
    }

    public boolean applied() {
        return importedAt != null;
    }

    public long totalSourceRows() {
        return sourceRows.values().stream().mapToLong(Long::longValue).sum();
    }

    /** Returns this report with one more blocker, used for preconditions outside the database. */
    public HelGuildsImportReport withBlocker(String blocker) {
        List<String> combined = new ArrayList<>(blockers);
        combined.add(blocker);
        return new HelGuildsImportReport(source, sourceRows, combined, legacyLeaders, null);
    }
}
