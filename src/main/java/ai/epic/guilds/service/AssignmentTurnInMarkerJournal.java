package ai.epic.guilds.service;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Canonical player-data marker for assignment debits whose SQLite receipts
 * still await proof that the updated inventory survived a real reconnect.
 */
public final class AssignmentTurnInMarkerJournal {
    private static final String VERSION_PREFIX = "v1:";
    private static final int MAX_OPERATION_IDS = 256;

    private AssignmentTurnInMarkerJournal() {
    }

    public static String encode(Collection<UUID> operationIds) {
        Objects.requireNonNull(operationIds, "operationIds");
        List<UUID> canonical = operationIds.stream()
                .map(operationId -> Objects.requireNonNull(operationId, "operationId"))
                .distinct()
                .sorted()
                .toList();
        if (canonical.size() > MAX_OPERATION_IDS) {
            throw new IllegalArgumentException("assignment turn-in marker journal is full");
        }
        return VERSION_PREFIX + String.join(",", canonical.stream().map(UUID::toString).toList());
    }

    public static ParseResult parse(String encoded) {
        if (encoded == null || !encoded.startsWith(VERSION_PREFIX)) {
            return ParseResult.malformed();
        }
        String payload = encoded.substring(VERSION_PREFIX.length());
        if (payload.isEmpty()) {
            return ParseResult.valid(List.of());
        }
        String[] values = payload.split(",", -1);
        if (values.length > MAX_OPERATION_IDS) {
            return ParseResult.malformed();
        }
        List<UUID> operationIds = new ArrayList<>(values.length);
        Set<UUID> unique = new HashSet<>();
        try {
            for (String value : values) {
                UUID operationId = UUID.fromString(value);
                if (!unique.add(operationId)) {
                    return ParseResult.malformed();
                }
                operationIds.add(operationId);
            }
        } catch (IllegalArgumentException ex) {
            return ParseResult.malformed();
        }
        if (!operationIds.equals(operationIds.stream().sorted().toList())) {
            return ParseResult.malformed();
        }
        return ParseResult.valid(operationIds);
    }

    public record ParseResult(boolean valid, List<UUID> operationIds) {
        public ParseResult {
            operationIds = operationIds == null ? List.of() : List.copyOf(operationIds);
            if (!valid && !operationIds.isEmpty()) {
                throw new IllegalArgumentException("malformed marker cannot expose operation ids");
            }
        }

        private static ParseResult valid(List<UUID> operationIds) {
            return new ParseResult(true, operationIds);
        }

        private static ParseResult malformed() {
            return new ParseResult(false, List.of());
        }
    }
}
