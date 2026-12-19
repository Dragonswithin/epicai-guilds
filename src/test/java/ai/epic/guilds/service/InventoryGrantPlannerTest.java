package ai.epic.guilds.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Test;

class InventoryGrantPlannerTest {
    @Test
    void mergesOnlyMetadataSimilarStacksBeforeUsingAscendingEmptySlots() {
        ItemStack[] snapshot = contents(
                stack(Material.DIAMOND, 60, "kit-a", 64),
                stack(Material.DIAMOND, 2, "kit-b", 64),
                null,
                null
        );

        InventoryGrantPlanner.GrantPlan plan = InventoryGrantPlanner.plan(
                snapshot,
                List.of(stack(Material.DIAMOND, 10, "kit-a", 64))
        ).orElseThrow();
        ItemStack[] updated = plan.apply(snapshot).updatedContents();

        assertThat(updated).containsExactly(
                stack(Material.DIAMOND, 64, "kit-a", 64),
                stack(Material.DIAMOND, 2, "kit-b", 64),
                stack(Material.DIAMOND, 6, "kit-a", 64),
                null
        );
        assertThat(snapshot[0].getAmount()).isEqualTo(60);
    }

    @Test
    void splitsLargeRewardsDeterministicallyAcrossAscendingSlots() {
        ItemStack[] snapshot = new ItemStack[3];

        ItemStack[] updated = InventoryGrantPlanner.plan(
                snapshot,
                List.of(stack(Material.GOLD_INGOT, 130, "reward", 64))
        ).orElseThrow().apply(snapshot).updatedContents();

        assertThat(updated).containsExactly(
                stack(Material.GOLD_INGOT, 64, "reward", 64),
                stack(Material.GOLD_INGOT, 64, "reward", 64),
                stack(Material.GOLD_INGOT, 2, "reward", 64)
        );
    }

    @Test
    void rejectsInsufficientSpaceWithoutMutatingTheSnapshot() {
        ItemStack[] snapshot = contents(
                stack(Material.STONE, 64),
                stack(Material.DIRT, 64)
        );
        ItemStack[] before = cloneContents(snapshot);

        assertThat(InventoryGrantPlanner.plan(
                snapshot,
                List.of(stack(Material.DIAMOND, 1))
        )).isEmpty();
        assertThat(snapshot).containsExactly(before);
    }

    @Test
    void rejectsMetadataOrUnrelatedSlotDriftWithoutPartialMutation() {
        ItemStack[] snapshot = contents(
                stack(Material.DIAMOND, 60, "kit-a", 64),
                stack(Material.STONE, 1)
        );
        InventoryGrantPlanner.GrantPlan plan = InventoryGrantPlanner.plan(
                snapshot,
                List.of(stack(Material.DIAMOND, 1, "kit-a", 64))
        ).orElseThrow();
        ItemStack[] live = cloneContents(snapshot);
        live[1] = stack(Material.STONE, 1, "renamed", 64);
        ItemStack[] before = cloneContents(live);

        InventoryGrantPlanner.ApplicationResult result = plan.apply(live);

        assertThat(result.status()).isEqualTo(InventoryGrantPlanner.ApplicationStatus.INVENTORY_DRIFT);
        assertThat(result.applied()).isFalse();
        assertThat(live).containsExactly(before);
        assertThatThrownBy(result::updatedContents)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("inventory drifted");
    }

    @Test
    void planAccessorsReturnDefensiveCopies() {
        ItemStack reward = stack(Material.DIAMOND, 1);
        InventoryGrantPlanner.GrantPlan plan = InventoryGrantPlanner.plan(
                new ItemStack[1],
                List.of(reward)
        ).orElseThrow();

        reward.setAmount(20);
        plan.rewards().getFirst().setAmount(30);
        ItemStack[] planned = plan.plannedContents();
        planned[0].setAmount(40);

        assertThat(plan.rewards().getFirst().getAmount()).isEqualTo(1);
        assertThat(plan.plannedContents()[0].getAmount()).isEqualTo(1);
    }

    private static AtomicPlannerTestStack stack(Material material, int amount) {
        return new AtomicPlannerTestStack(material, amount);
    }

    private static AtomicPlannerTestStack stack(
            Material material,
            int amount,
            String variant,
            int maximum
    ) {
        return new AtomicPlannerTestStack(material, amount, variant, maximum);
    }

    private static ItemStack[] contents(ItemStack... stacks) {
        return stacks;
    }

    private static ItemStack[] cloneContents(ItemStack[] contents) {
        ItemStack[] copy = new ItemStack[contents.length];
        for (int slot = 0; slot < contents.length; slot++) {
            copy[slot] = contents[slot] == null ? null : contents[slot].clone();
        }
        return copy;
    }
}
