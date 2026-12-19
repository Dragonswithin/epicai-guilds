package ai.epic.guilds.storage;

import ai.epic.guilds.domain.ActiveAssignment;
import ai.epic.guilds.domain.AssignmentItemAmount;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.UUID;
import java.util.HexFormat;

/**
 * One immutable, idempotent request to apply delivery progress and turn in all
 * newly completed assignments for a player.
 */
public record AssignmentTurnInMutation(
        UUID operationId,
        UUID playerUuid,
        String expectedGuildId,
        Instant eligibilityAt,
        LocalDate completionDate,
        List<AssignmentExpectation> expectedAssignments,
        List<DeliveryProgress> deliveryProgress,
        List<AssignmentItemAmount> stockCredit,
        int assignmentCount,
        List<Integer> completionBonusXp,
        int streakMaxDays,
        double streakBonusPercentPerDay,
        Map<Integer, Integer> levelThresholds,
        Instant occurredAt
) {
    public AssignmentTurnInMutation {
        Objects.requireNonNull(operationId, "operationId");
        Objects.requireNonNull(playerUuid, "playerUuid");
        Objects.requireNonNull(eligibilityAt, "eligibilityAt");
        Objects.requireNonNull(completionDate, "completionDate");
        Objects.requireNonNull(occurredAt, "occurredAt");
        if (expectedGuildId == null || expectedGuildId.isBlank()) {
            throw new IllegalArgumentException("expectedGuildId cannot be blank");
        }
        expectedGuildId = expectedGuildId.trim().toLowerCase(Locale.ROOT);
        if (assignmentCount <= 0) {
            throw new IllegalArgumentException("assignmentCount must be positive");
        }
        if (streakMaxDays <= 0) {
            throw new IllegalArgumentException("streakMaxDays must be positive");
        }
        if (!Double.isFinite(streakBonusPercentPerDay) || streakBonusPercentPerDay < 0D) {
            throw new IllegalArgumentException("streakBonusPercentPerDay must be finite and non-negative");
        }

        expectedAssignments = canonicalExpectations(expectedAssignments);
        deliveryProgress = canonicalProgress(deliveryProgress);
        stockCredit = canonicalItems(stockCredit);
        completionBonusXp = completionBonusXp == null ? List.of() : List.copyOf(completionBonusXp);
        if (completionBonusXp.isEmpty() || completionBonusXp.stream().anyMatch(value -> value == null || value < 0)) {
            throw new IllegalArgumentException("completionBonusXp must contain only non-negative values");
        }
        levelThresholds = canonicalThresholds(levelThresholds);

        Map<Long, AssignmentExpectation> expectationById = new LinkedHashMap<>();
        expectedAssignments.forEach(expectation -> expectationById.put(expectation.assignmentId(), expectation));
        for (DeliveryProgress progress : deliveryProgress) {
            AssignmentExpectation expectation = expectationById.get(progress.assignmentId());
            if (expectation == null) {
                throw new IllegalArgumentException("delivery progress requires an expected assignment");
            }
            if (expectation.turnedIn() || expectation.progress() != progress.expectedProgress()) {
                throw new IllegalArgumentException("delivery progress does not match its assignment expectation");
            }
        }
        Map<ItemKey, Integer> debitTotals = itemTotals(exactDebit(deliveryProgress));
        for (AssignmentItemAmount item : stockCredit) {
            ItemKey key = new ItemKey(item.material().name(), potionName(item));
            if (item.amount() > debitTotals.getOrDefault(key, 0)) {
                throw new IllegalArgumentException("stock credit cannot exceed the exact delivery debit");
            }
        }
    }

    public boolean hasInventoryDebit() {
        return !deliveryProgress.isEmpty();
    }

    public List<AssignmentItemAmount> exactDebit() {
        return exactDebit(deliveryProgress);
    }

    private static List<AssignmentItemAmount> exactDebit(List<DeliveryProgress> deliveryProgress) {
        Map<ItemKey, Integer> totals = new TreeMap<>(ITEM_KEY_ORDER);
        for (DeliveryProgress progress : deliveryProgress) {
            for (AssignmentItemAmount item : progress.debit()) {
                totals.merge(new ItemKey(item.material().name(), potionName(item)), item.amount(), Math::addExact);
            }
        }
        return totals.entrySet().stream()
                .map(entry -> new AssignmentItemAmount(
                        org.bukkit.Material.valueOf(entry.getKey().material()),
                        entry.getKey().potionType().isEmpty()
                                ? null
                                : org.bukkit.potion.PotionType.valueOf(entry.getKey().potionType()),
                        entry.getValue()
                ))
                .toList();
    }

    private static List<AssignmentExpectation> canonicalExpectations(List<AssignmentExpectation> expectations) {
        if (expectations == null) {
            return List.of();
        }
        List<AssignmentExpectation> canonical = expectations.stream()
                .map(expectation -> Objects.requireNonNull(expectation, "expected assignment"))
                .sorted(Comparator.comparingLong(AssignmentExpectation::assignmentId))
                .toList();
        for (int index = 1; index < canonical.size(); index++) {
            if (canonical.get(index - 1).assignmentId() == canonical.get(index).assignmentId()) {
                throw new IllegalArgumentException("expected assignment ids must be unique");
            }
        }
        return canonical;
    }

    private static List<DeliveryProgress> canonicalProgress(List<DeliveryProgress> progress) {
        if (progress == null) {
            return List.of();
        }
        List<DeliveryProgress> canonical = progress.stream()
                .map(change -> Objects.requireNonNull(change, "delivery progress"))
                .sorted(Comparator.comparingLong(DeliveryProgress::assignmentId))
                .toList();
        for (int index = 1; index < canonical.size(); index++) {
            if (canonical.get(index - 1).assignmentId() == canonical.get(index).assignmentId()) {
                throw new IllegalArgumentException("delivery assignment ids must be unique");
            }
        }
        return canonical;
    }

    private static Map<Integer, Integer> canonicalThresholds(Map<Integer, Integer> thresholds) {
        if (thresholds == null || thresholds.isEmpty()) {
            throw new IllegalArgumentException("levelThresholds cannot be empty");
        }
        Map<Integer, Integer> canonical = new TreeMap<>();
        thresholds.forEach((level, xp) -> {
            if (level == null || xp == null || level <= 0 || xp < 0) {
                throw new IllegalArgumentException("level thresholds must use positive levels and non-negative xp");
            }
            canonical.put(level, xp);
        });
        return Map.copyOf(canonical);
    }

    private static List<AssignmentItemAmount> canonicalItems(List<AssignmentItemAmount> items) {
        Map<ItemKey, Integer> totals = new TreeMap<>(ITEM_KEY_ORDER);
        if (items != null) {
            for (AssignmentItemAmount item : items) {
                Objects.requireNonNull(item, "delivery debit item");
                totals.merge(new ItemKey(item.material().name(), potionName(item)), item.amount(), Math::addExact);
            }
        }
        return totals.entrySet().stream()
                .map(entry -> new AssignmentItemAmount(
                        org.bukkit.Material.valueOf(entry.getKey().material()),
                        entry.getKey().potionType().isEmpty()
                                ? null
                                : org.bukkit.potion.PotionType.valueOf(entry.getKey().potionType()),
                        entry.getValue()
                ))
                .toList();
    }

    private static Map<ItemKey, Integer> itemTotals(List<AssignmentItemAmount> items) {
        Map<ItemKey, Integer> totals = new TreeMap<>(ITEM_KEY_ORDER);
        for (AssignmentItemAmount item : items) {
            totals.merge(new ItemKey(item.material().name(), potionName(item)), item.amount(), Math::addExact);
        }
        return totals;
    }

    private static String potionName(AssignmentItemAmount item) {
        return item.potionType() == null ? "" : item.potionType().name();
    }

    public record AssignmentExpectation(
            long assignmentId,
            int progress,
            boolean turnedIn,
            String rowFingerprint
    ) {
        public AssignmentExpectation(ActiveAssignment assignment) {
            this(
                    Objects.requireNonNull(assignment, "assignment").id(),
                    assignment.progress(),
                    assignment.turnedIn(),
                    fingerprint(assignment)
            );
        }

        public AssignmentExpectation {
            if (assignmentId <= 0L) {
                throw new IllegalArgumentException("assignmentId must be positive");
            }
            if (progress < 0) {
                throw new IllegalArgumentException("assignment progress cannot be negative");
            }
            if (rowFingerprint == null || !rowFingerprint.matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException("assignment rowFingerprint must be lowercase SHA-256");
            }
        }

        public boolean matches(ActiveAssignment assignment) {
            return assignment != null
                    && assignmentId == assignment.id()
                    && progress == assignment.progress()
                    && turnedIn == assignment.turnedIn()
                    && rowFingerprint.equals(fingerprint(assignment));
        }

        private static String fingerprint(ActiveAssignment assignment) {
            StringBuilder canonical = new StringBuilder();
            append(canonical, Long.toString(assignment.id()));
            append(canonical, assignment.taskId());
            append(canonical, assignment.type().name());
            append(canonical, assignment.description());
            append(canonical, Integer.toString(assignment.goal()));
            append(canonical, Integer.toString(assignment.progress()));
            append(canonical, Integer.toString(assignment.xp()));
            appendSet(canonical, assignment.materials().stream().map(Enum::name).toList());
            appendSet(canonical, assignment.entities().stream().map(Enum::name).toList());
            appendSet(canonical, assignment.biomes().stream().toList());
            appendSet(canonical, assignment.enchantments().stream().toList());
            appendSet(canonical, assignment.potions().stream().map(Enum::name).toList());
            append(canonical, assignment.issuedAt().toString());
            append(canonical, assignment.expiresAt().toString());
            append(canonical, Boolean.toString(assignment.turnedIn()));
            try {
                MessageDigest digest = MessageDigest.getInstance("SHA-256");
                return HexFormat.of().formatHex(
                        digest.digest(canonical.toString().getBytes(StandardCharsets.UTF_8)));
            } catch (NoSuchAlgorithmException ex) {
                throw new IllegalStateException("SHA-256 is unavailable", ex);
            }
        }

        private static void appendSet(StringBuilder canonical, List<String> values) {
            List<String> sorted = values.stream().sorted().toList();
            append(canonical, Integer.toString(sorted.size()));
            sorted.forEach(value -> append(canonical, value));
        }

        private static void append(StringBuilder canonical, String value) {
            canonical.append(value.length()).append(':').append(value).append(';');
        }
    }

    public record DeliveryProgress(
            long assignmentId,
            int expectedProgress,
            int newProgress,
            List<AssignmentItemAmount> debit
    ) {
        public DeliveryProgress {
            if (assignmentId <= 0L) {
                throw new IllegalArgumentException("assignmentId must be positive");
            }
            if (expectedProgress < 0 || newProgress <= expectedProgress) {
                throw new IllegalArgumentException("delivery progress must advance an assignment");
            }
            debit = canonicalItems(debit);
            if (debit.isEmpty()) {
                throw new IllegalArgumentException("delivery progress requires an exact debit");
            }
            int amount = debit.stream().mapToInt(AssignmentItemAmount::amount).reduce(0, Math::addExact);
            if (Math.addExact(expectedProgress, amount) != newProgress) {
                throw new IllegalArgumentException("delivery debit must equal the progress delta");
            }
        }
    }

    private static final Comparator<ItemKey> ITEM_KEY_ORDER = Comparator
            .comparing(ItemKey::material)
            .thenComparing(ItemKey::potionType);

    private record ItemKey(String material, String potionType) {
    }
}
