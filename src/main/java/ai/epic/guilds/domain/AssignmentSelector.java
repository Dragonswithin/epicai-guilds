package ai.epic.guilds.domain;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import org.bukkit.Material;
import org.bukkit.potion.PotionType;

/**
 * Draws a member's next Assignment set from the guild's {@link TaskDefinition}s that are open at the
 * member's Guild Level, which {@link #openAt} names. {@link #selectStockAware} fills half the set with
 * deliveries, the goods the guild shop has least of first, and half with other work, the highest Guild
 * Level first and shuffled within a level. The stock only sorts and never leaves one out, so a draw is
 * empty exactly when {@link #openAt} is, and a caller can ask that first. Pure apart from the given
 * {@link Random}; players do not choose.
 */
public final class AssignmentSelector {
    private AssignmentSelector() {
    }

    /**
     * The Assignments that a member's set is drawn from. When there are none, no draw can give one.
     *
     * @param taskPool the Assignments of the member's guild
     * @param playerLevel the member's Guild Level
     * @return those that are open at that level, in the order of the pool
     */
    public static List<TaskDefinition> openAt(List<TaskDefinition> taskPool, int playerLevel) {
        return taskPool.stream().filter(task -> task.openAt(playerLevel)).toList();
    }

    public static List<TaskDefinition> select(List<TaskDefinition> taskPool, int count, int playerLevel, Random random) {
        return selectByLevel(taskPool, count, playerLevel, random, Set.of());
    }

    public static List<TaskDefinition> selectStockAware(
            List<TaskDefinition> taskPool,
            int count,
            int playerLevel,
            Random random,
            Map<Material, Integer> stock,
            List<PotionStockEntry> potionStock
    ) {
        List<TaskDefinition> open = openAt(taskPool, playerLevel);
        if (count <= 0 || open.isEmpty()) {
            return List.of();
        }
        AssignmentMix mix = assignmentMix(count, random);
        ArrayList<DeliveryCandidate> deliveryCandidates = new ArrayList<>(open.stream()
                .filter(task -> task.type() == TaskType.DELIVER_ITEM)
                .map(task -> deliveryCandidate(task, stock, potionStock))
                .toList());
        Collections.shuffle(deliveryCandidates, random);
        deliveryCandidates.sort(Comparator
                .comparingInt(DeliveryCandidate::stockAmount)
                .thenComparing(DeliveryCandidate::minLevel, Comparator.reverseOrder()));

        ArrayList<TaskDefinition> selected = new ArrayList<>();
        Set<String> selectedIds = new HashSet<>();
        addDeliveryCandidates(selected, selectedIds, deliveryCandidates, mix.deliveryCount());

        List<TaskDefinition> nonDeliveryTasks = open.stream()
                .filter(task -> task.type() != TaskType.DELIVER_ITEM)
                .toList();
        selected.addAll(selectByLevel(nonDeliveryTasks, mix.nonDeliveryCount(), playerLevel, random, selectedIds));
        selected.forEach(task -> selectedIds.add(task.id()));

        if (selected.size() < count) {
            addDeliveryCandidates(selected, selectedIds, deliveryCandidates, count - selected.size());
        }
        if (selected.size() < count) {
            List<TaskDefinition> fallback = selectByLevel(nonDeliveryTasks, count - selected.size(), playerLevel, random, selectedIds);
            selected.addAll(fallback);
        }
        return List.copyOf(selected);
    }

    private static AssignmentMix assignmentMix(int count, Random random) {
        int deliveryCount = count / 2;
        int nonDeliveryCount = count / 2;
        if (count % 2 != 0) {
            if (random.nextBoolean()) {
                deliveryCount++;
            } else {
                nonDeliveryCount++;
            }
        }
        return new AssignmentMix(deliveryCount, nonDeliveryCount);
    }

    private static void addDeliveryCandidates(
            List<TaskDefinition> selected,
            Set<String> selectedIds,
            List<DeliveryCandidate> deliveryCandidates,
            int count
    ) {
        if (count <= 0) {
            return;
        }
        int added = 0;
        for (DeliveryCandidate candidate : deliveryCandidates) {
            if (selectedIds.contains(candidate.task().id())) {
                continue;
            }
            selected.add(candidate.task());
            selectedIds.add(candidate.task().id());
            added++;
            if (added >= count) {
                return;
            }
        }
    }

    private static List<TaskDefinition> selectByLevel(
            List<TaskDefinition> taskPool,
            int count,
            int playerLevel,
            Random random,
            Set<String> excludedTaskIds
    ) {
        if (count <= 0 || taskPool.isEmpty()) {
            return List.of();
        }
        List<TaskDefinition> eligibleTasks = openAt(taskPool, playerLevel).stream()
                .filter(task -> !excludedTaskIds.contains(task.id()))
                .toList();
        if (eligibleTasks.isEmpty()) {
            return List.of();
        }
        ArrayList<TaskDefinition> selected = new ArrayList<>();
        Set<String> selectedIds = new HashSet<>();
        List<Integer> tiers = eligibleTasks.stream()
                .map(TaskDefinition::minLevel)
                .distinct()
                .sorted(Comparator.reverseOrder())
                .toList();

        for (int tier : tiers) {
            ArrayList<TaskDefinition> tierTasks = new ArrayList<>(eligibleTasks.stream()
                    .filter(task -> task.minLevel() == tier)
                    .filter(task -> !selectedIds.contains(task.id()))
                    .toList());
            Collections.shuffle(tierTasks, random);
            for (TaskDefinition task : tierTasks) {
                selected.add(task);
                selectedIds.add(task.id());
                if (selected.size() >= count) {
                    return List.copyOf(selected);
                }
            }
        }

        if (selected.isEmpty()) {
            ArrayList<TaskDefinition> copy = new ArrayList<>(eligibleTasks);
            Collections.shuffle(copy, random);
            return List.copyOf(copy.subList(0, Math.min(count, copy.size())));
        }

        return List.copyOf(selected);
    }

    private static DeliveryCandidate deliveryCandidate(
            TaskDefinition task,
            Map<Material, Integer> stock,
            List<PotionStockEntry> potionStock
    ) {
        if (usesPotionStock(task)) {
            PotionChoice choice = lowestPotionStock(task, potionStock);
            return new DeliveryCandidate(narrowPotionTask(task, choice), choice.stockAmount(), task.minLevel());
        }

        Material material = lowestMaterialStock(task.materials(), stock);
        if (material == null) {
            return new DeliveryCandidate(task, 0, task.minLevel());
        }
        TaskDefinition selectedTask = task.materials().size() > 1
                ? narrowMaterialTask(task, material)
                : task;
        return new DeliveryCandidate(selectedTask, stock.getOrDefault(material, 0), task.minLevel());
    }

    private static boolean usesPotionStock(TaskDefinition task) {
        return !task.potions().isEmpty() && task.materials().stream().anyMatch(AssignmentSelector::isPotionMaterial);
    }

    private static Material lowestMaterialStock(Set<Material> materials, Map<Material, Integer> stock) {
        return materials.stream()
                .min(Comparator
                        .comparingInt((Material material) -> stock.getOrDefault(material, 0))
                        .thenComparing(Enum::name))
                .orElse(null);
    }

    private static PotionChoice lowestPotionStock(TaskDefinition task, List<PotionStockEntry> stock) {
        Set<Material> potionMaterials = new LinkedHashSet<>(task.materials().stream()
                .filter(AssignmentSelector::isPotionMaterial)
                .toList());
        if (potionMaterials.isEmpty()) {
            potionMaterials.add(Material.POTION);
        }
        return potionMaterials.stream()
                .flatMap(material -> task.potions().stream()
                        .map(potionType -> new PotionChoice(material, potionType, potionStock(stock, material, potionType))))
                .min(Comparator
                        .comparingInt(PotionChoice::stockAmount)
                        .thenComparing(choice -> choice.material().name())
                        .thenComparing(choice -> choice.potionType().name()))
                .orElse(new PotionChoice(Material.POTION, task.potions().iterator().next(), 0));
    }

    private static int potionStock(List<PotionStockEntry> stock, Material material, PotionType potionType) {
        return stock.stream()
                .filter(entry -> entry.material() == material && entry.potionType() == potionType)
                .mapToInt(PotionStockEntry::amount)
                .sum();
    }

    private static TaskDefinition narrowMaterialTask(TaskDefinition task, Material material) {
        return new TaskDefinition(
                task.id(),
                task.type(),
                task.description() + " (" + displayName(material.name()) + " needed)",
                task.minLevel(),
                task.goal(),
                task.xp(),
                Set.of(material),
                task.entities(),
                task.biomes(),
                task.enchantments(),
                task.potions()
        );
    }

    private static TaskDefinition narrowPotionTask(TaskDefinition task, PotionChoice choice) {
        boolean narrowed = task.materials().size() > 1 || task.potions().size() > 1;
        return new TaskDefinition(
                task.id(),
                task.type(),
                narrowed ? task.description() + " (" + potionDisplayName(choice) + " needed)" : task.description(),
                task.minLevel(),
                task.goal(),
                task.xp(),
                Set.of(choice.material()),
                task.entities(),
                task.biomes(),
                task.enchantments(),
                Set.of(choice.potionType())
        );
    }

    private static String potionDisplayName(PotionChoice choice) {
        String potionName = displayName(choice.potionType().name());
        return switch (choice.material()) {
            case SPLASH_POTION -> "splash " + potionName + " potion";
            case LINGERING_POTION -> "lingering " + potionName + " potion";
            default -> potionName + " potion";
        };
    }

    private static String displayName(String enumName) {
        return enumName.toLowerCase().replace('_', ' ');
    }

    private static boolean isPotionMaterial(Material material) {
        return material == Material.POTION
                || material == Material.SPLASH_POTION
                || material == Material.LINGERING_POTION;
    }

    private record DeliveryCandidate(TaskDefinition task, int stockAmount, int minLevel) {
    }

    private record PotionChoice(Material material, PotionType potionType, int stockAmount) {
    }

    private record AssignmentMix(int deliveryCount, int nonDeliveryCount) {
    }
}
