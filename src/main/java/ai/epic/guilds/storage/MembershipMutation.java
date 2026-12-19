package ai.epic.guilds.storage;

import ai.epic.guilds.domain.ItemAmount;
import ai.epic.guilds.domain.TaskDefinition;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.UUID;
import org.bukkit.Material;

/**
 * One idempotent request to change a player's guild membership.
 */
public record MembershipMutation(
        UUID operationId,
        Action action,
        UUID playerUuid,
        String playerName,
        String expectedGuildId,
        String targetGuildId,
        List<ItemAmount> stockCredit,
        List<TaskDefinition> assignments,
        Instant assignmentIssuedAt,
        Instant assignmentExpiresAt,
        Instant occurredAt
) {
    public MembershipMutation {
        Objects.requireNonNull(operationId, "operationId");
        Objects.requireNonNull(action, "action");
        Objects.requireNonNull(playerUuid, "playerUuid");
        Objects.requireNonNull(occurredAt, "occurredAt");
        if (playerName == null || playerName.isBlank()) {
            throw new IllegalArgumentException("playerName cannot be blank");
        }
        playerName = playerName.trim();
        expectedGuildId = normalizeGuildId(expectedGuildId);
        targetGuildId = normalizeGuildId(targetGuildId);
        stockCredit = canonicalStock(stockCredit);
        assignments = assignments == null ? List.of() : List.copyOf(assignments);

        switch (action) {
            case JOIN -> {
                if (expectedGuildId != null) {
                    throw new IllegalArgumentException("join cannot have an expected guild");
                }
                requireTarget(targetGuildId, "join");
                requireAssignmentWindow(assignmentIssuedAt, assignmentExpiresAt);
            }
            case SWITCH -> {
                if (expectedGuildId == null) {
                    throw new IllegalArgumentException("switch requires an expected guild");
                }
                requireTarget(targetGuildId, "switch");
                if (expectedGuildId.equals(targetGuildId)) {
                    throw new IllegalArgumentException("switch target must differ from expected guild");
                }
                requireAssignmentWindow(assignmentIssuedAt, assignmentExpiresAt);
            }
            case LEAVE -> {
                if (expectedGuildId == null) {
                    throw new IllegalArgumentException("leave requires an expected guild");
                }
                if (targetGuildId != null) {
                    throw new IllegalArgumentException("leave cannot have a target guild");
                }
                if (!stockCredit.isEmpty() || !assignments.isEmpty()
                        || assignmentIssuedAt != null || assignmentExpiresAt != null) {
                    throw new IllegalArgumentException("leave cannot credit stock or issue assignments");
                }
            }
        }
    }

    public static MembershipMutation join(
            UUID operationId,
            UUID playerUuid,
            String playerName,
            String targetGuildId,
            List<ItemAmount> stockCredit,
            List<TaskDefinition> assignments,
            Instant assignmentIssuedAt,
            Instant assignmentExpiresAt,
            Instant occurredAt
    ) {
        return new MembershipMutation(operationId, Action.JOIN, playerUuid, playerName, null, targetGuildId,
                stockCredit, assignments, assignmentIssuedAt, assignmentExpiresAt, occurredAt);
    }

    public static MembershipMutation switchGuild(
            UUID operationId,
            UUID playerUuid,
            String playerName,
            String expectedGuildId,
            String targetGuildId,
            List<ItemAmount> stockCredit,
            List<TaskDefinition> assignments,
            Instant assignmentIssuedAt,
            Instant assignmentExpiresAt,
            Instant occurredAt
    ) {
        return new MembershipMutation(operationId, Action.SWITCH, playerUuid, playerName, expectedGuildId,
                targetGuildId, stockCredit, assignments, assignmentIssuedAt, assignmentExpiresAt, occurredAt);
    }

    public static MembershipMutation leave(
            UUID operationId,
            UUID playerUuid,
            String playerName,
            String expectedGuildId,
            Instant occurredAt
    ) {
        return new MembershipMutation(operationId, Action.LEAVE, playerUuid, playerName, expectedGuildId, null,
                List.of(), List.of(), null, null, occurredAt);
    }

    private static List<ItemAmount> canonicalStock(List<ItemAmount> stock) {
        if (stock == null || stock.isEmpty()) {
            return List.of();
        }
        Map<Material, Integer> totals = new TreeMap<>(Comparator.comparing(Enum::name));
        for (ItemAmount item : stock) {
            Objects.requireNonNull(item, "stockCredit item");
            totals.merge(item.material(), item.amount(), Math::addExact);
        }
        List<ItemAmount> canonical = new ArrayList<>(totals.size());
        totals.forEach((material, amount) -> canonical.add(new ItemAmount(material, amount)));
        return List.copyOf(canonical);
    }

    private static String normalizeGuildId(String guildId) {
        if (guildId == null || guildId.isBlank()) {
            return null;
        }
        return guildId.trim().toLowerCase(Locale.ROOT);
    }

    private static void requireTarget(String targetGuildId, String action) {
        if (targetGuildId == null) {
            throw new IllegalArgumentException(action + " requires a target guild");
        }
    }

    private static void requireAssignmentWindow(Instant issuedAt, Instant expiresAt) {
        Objects.requireNonNull(issuedAt, "assignmentIssuedAt");
        Objects.requireNonNull(expiresAt, "assignmentExpiresAt");
        if (!expiresAt.isAfter(issuedAt)) {
            throw new IllegalArgumentException("assignmentExpiresAt must be after assignmentIssuedAt");
        }
    }

    public enum Action {
        JOIN,
        SWITCH,
        LEAVE
    }
}
