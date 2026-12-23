package ai.epic.guilds.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.stream.Stream;
import org.bukkit.Material;
import org.bukkit.potion.PotionType;
import org.junit.jupiter.api.Test;

/**
 * Covers {@link AssignmentSelector}: which Assignments a draw prefers, how deliveries are fitted to
 * the Guild Shop's stock, and when there is nothing to draw.
 */
class AssignmentSelectorTest {
    @Test
    void prefersCurrentLevelTasksWhenEnoughExist() {
        List<TaskDefinition> selected = AssignmentSelector.select(List.of(
                task("l1_a", 1),
                task("l1_b", 1),
                task("l3_a", 3),
                task("l3_b", 3),
                task("l3_c", 3)
        ), 3, 3, new Random(1));

        assertThat(selected).hasSize(3);
        assertThat(selected).allMatch(task -> task.minLevel() == 3);
    }

    @Test
    void fallsBackToLowerLevelTasksWhenCurrentLevelPoolIsTooSmall() {
        List<TaskDefinition> selected = AssignmentSelector.select(List.of(
                task("l1_a", 1),
                task("l2_a", 2),
                task("l3_a", 3),
                task("l3_b", 3)
        ), 3, 3, new Random(1));

        assertThat(selected).hasSize(3);
        assertThat(selected.stream().filter(task -> task.minLevel() == 3)).hasSize(2);
        assertThat(selected).allMatch(task -> task.minLevel() <= 3);
    }

    @Test
    void excludesTasksAbovePlayerLevel() {
        List<TaskDefinition> selected = AssignmentSelector.select(List.of(
                task("l1_a", 1),
                task("l2_a", 2),
                task("l5_a", 5)
        ), 3, 2, new Random(1));

        assertThat(selected).extracting(TaskDefinition::id).doesNotContain("l5_a");
        assertThat(selected).allMatch(task -> task.minLevel() <= 2);
    }

    @Test
    void stockAwareSelectionMixesDeliveryAndNonDeliveryTasksEvenly() {
        List<TaskDefinition> selected = AssignmentSelector.selectStockAware(List.of(
                deliveryTask("coal", 1, Set.of(Material.COAL)),
                deliveryTask("iron", 1, Set.of(Material.IRON_INGOT)),
                deliveryTask("copper", 1, Set.of(Material.COPPER_INGOT)),
                task("break_stone", 1)
        ), 2, 1, new Random(1), Map.of(
                Material.COAL, 128,
                Material.IRON_INGOT, 0,
                Material.COPPER_INGOT, 12
        ), List.of());

        assertThat(selected).extracting(TaskDefinition::id)
                .containsExactly("iron", "break_stone");
    }

    @Test
    void stockAwareSelectionPrefersLowestStockDeliveryTasksWithinDeliveryShare() {
        List<TaskDefinition> selected = AssignmentSelector.selectStockAware(List.of(
                deliveryTask("coal", 1, Set.of(Material.COAL)),
                deliveryTask("iron", 1, Set.of(Material.IRON_INGOT)),
                deliveryTask("copper", 1, Set.of(Material.COPPER_INGOT)),
                task("break_stone", 1),
                task("break_deepslate", 1)
        ), 4, 1, new Random(1), Map.of(
                Material.COAL, 128,
                Material.IRON_INGOT, 0,
                Material.COPPER_INGOT, 12
        ), List.of());

        assertThat(selected).hasSize(4);
        assertThat(selected.subList(0, 2)).extracting(TaskDefinition::id)
                .containsExactly("iron", "copper");
    }

    @Test
    void stockAwareSelectionNarrowsGroupedMaterialDeliveryToLeastStockedMaterial() {
        List<TaskDefinition> selected = AssignmentSelector.selectStockAware(List.of(
                deliveryTask("boats", 1, Set.of(Material.OAK_BOAT, Material.SPRUCE_BOAT, Material.BIRCH_BOAT))
        ), 1, 1, new Random(1), Map.of(
                Material.OAK_BOAT, 64,
                Material.SPRUCE_BOAT, 0,
                Material.BIRCH_BOAT, 12
        ), List.of());

        assertThat(selected).hasSize(1);
        assertThat(selected.getFirst().materials()).containsExactlyInAnyOrder(Material.SPRUCE_BOAT);
        assertThat(selected.getFirst().description()).contains("spruce boat needed");
    }

    @Test
    void stockAwareSelectionNarrowsGroupedPotionDeliveryToLeastStockedPotion() {
        List<TaskDefinition> selected = AssignmentSelector.selectStockAware(List.of(
                potionDeliveryTask(
                        "trial_potions",
                        5,
                        Set.of(Material.POTION, Material.SPLASH_POTION),
                        Set.of(PotionType.SWIFTNESS, PotionType.POISON))
        ), 1, 5, new Random(1), Map.of(), List.of(
                new PotionStockEntry(Material.POTION, PotionType.SWIFTNESS, 10),
                new PotionStockEntry(Material.POTION, PotionType.POISON, 4),
                new PotionStockEntry(Material.SPLASH_POTION, PotionType.SWIFTNESS, 3)
        ));

        assertThat(selected).hasSize(1);
        assertThat(selected.getFirst().materials()).containsExactlyInAnyOrder(Material.SPLASH_POTION);
        assertThat(selected.getFirst().potions()).containsExactlyInAnyOrder(PotionType.POISON);
        assertThat(selected.getFirst().description()).contains("splash poison potion needed");
    }

    @Test
    void stockAwareSelectionFallsBackToEligibleNonDeliveryTasksOnly() {
        List<TaskDefinition> selected = AssignmentSelector.selectStockAware(List.of(
                task("l1_a", 1),
                task("l5_a", 5)
        ), 2, 1, new Random(1), Map.of(), List.of());

        assertThat(selected).extracting(TaskDefinition::id)
                .containsExactly("l1_a");
    }

    @Test
    void aDrawIsEmptyOnlyWhenNothingIsOpenHoweverFullTheShopIs() {
        List<TaskDefinition> deliveries = List.of(
                deliveryTask("coal", 2, Set.of(Material.COAL)),
                deliveryTask("boats", 2, Set.of(Material.OAK_BOAT, Material.SPRUCE_BOAT)),
                potionDeliveryTask("potions", 2, Set.of(Material.POTION), Set.of(PotionType.SWIFTNESS)));
        List<TaskDefinition> work = List.of(task("break_stone", 2), task("break_deepslate", 2));
        List<TaskDefinition> both = Stream.concat(deliveries.stream(), work.stream()).toList();
        Map<Material, Integer> full = Map.of(Material.COAL, Integer.MAX_VALUE,
                Material.OAK_BOAT, Integer.MAX_VALUE, Material.SPRUCE_BOAT, Integer.MAX_VALUE);
        List<PotionStockEntry> fullOfPotions =
                List.of(new PotionStockEntry(Material.POTION, PotionType.SWIFTNESS, Integer.MAX_VALUE));

        for (List<TaskDefinition> pool : List.of(deliveries, work, both, deliveries.subList(0, 1), work.subList(0, 1))) {
            assertThat(AssignmentSelector.openAt(pool, 1)).isEmpty();
            assertThat(AssignmentSelector.openAt(pool, 2)).isEqualTo(pool);
            for (int count = 1; count <= 6; count++) {
                for (long seed = 0; seed < 20; seed++) {
                    assertThat(AssignmentSelector.selectStockAware(pool, count, 1, new Random(seed), Map.of(), List.of()))
                            .as("nothing is open").isEmpty();
                    assertThat(AssignmentSelector.selectStockAware(pool, count, 2, new Random(seed), full, fullOfPotions))
                            .as("%d of %s, seed %d", count, pool, seed).hasSize(Math.min(count, pool.size()));
                }
            }
        }
    }

    private TaskDefinition task(String id, int minLevel) {
        return new TaskDefinition(
                id,
                TaskType.BREAK_BLOCK,
                id,
                minLevel,
                1,
                10,
                Set.of(Material.STONE),
                Set.of(),
                Set.of(),
                Set.of(),
                Set.of()
        );
    }

    private TaskDefinition deliveryTask(String id, int minLevel, Set<Material> materials) {
        return new TaskDefinition(
                id,
                TaskType.DELIVER_ITEM,
                "Deliver " + id,
                minLevel,
                1,
                10,
                materials,
                Set.of(),
                Set.of(),
                Set.of(),
                Set.of()
        );
    }

    private TaskDefinition potionDeliveryTask(
            String id,
            int minLevel,
            Set<Material> materials,
            Set<PotionType> potions
    ) {
        return new TaskDefinition(
                id,
                TaskType.DELIVER_ITEM,
                "Deliver " + id,
                minLevel,
                1,
                10,
                materials,
                Set.of(),
                Set.of(),
                Set.of(),
                potions
        );
    }
}
