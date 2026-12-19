package ai.epic.guilds.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Test;

class InventoryPackageUnpackPlannerTest {
    @Test
    void removesExactPackageAndUsesItsFreedSlotForEmbeddedRewards() {
        ItemStack packageItem = stack(Material.CHEST, 1, "kit-package", 1);
        ItemStack[] snapshot = contents(
                stack(Material.STONE, 64),
                packageItem,
                stack(Material.DIRT, 64)
        );

        InventoryPackageUnpackPlanner.UnpackPlan plan = InventoryPackageUnpackPlanner.plan(
                snapshot,
                1,
                packageItem,
                List.of(stack(Material.DIAMOND, 1))
        ).orElseThrow();

        assertThat(plan.packageSlot()).isEqualTo(1);
        assertThat(plan.apply(snapshot).updatedContents()).containsExactly(
                stack(Material.STONE, 64),
                stack(Material.DIAMOND, 1),
                stack(Material.DIRT, 64)
        );
        assertThat(snapshot[1]).isEqualTo(packageItem);
    }

    @Test
    void rejectsWrongPackageSlotOrMetadata() {
        ItemStack packageItem = stack(Material.CHEST, 1, "kit-package", 1);
        ItemStack[] snapshot = contents(packageItem, null);

        assertThat(InventoryPackageUnpackPlanner.plan(
                snapshot,
                1,
                packageItem,
                List.of(stack(Material.DIAMOND, 1))
        )).isEmpty();
        assertThat(InventoryPackageUnpackPlanner.plan(
                snapshot,
                0,
                stack(Material.CHEST, 1, "other-package", 1),
                List.of(stack(Material.DIAMOND, 1))
        )).isEmpty();
    }

    @Test
    void rejectsInsufficientSpaceWhenRemovingOnePackageDoesNotFreeTheSlot() {
        ItemStack stackedPackages = stack(Material.CHEST, 2, "kit-package", 16);
        ItemStack[] snapshot = contents(
                stackedPackages,
                stack(Material.STONE, 64)
        );

        assertThat(InventoryPackageUnpackPlanner.plan(
                snapshot,
                0,
                stackedPackages,
                List.of(stack(Material.DIAMOND, 1))
        )).isEmpty();
        assertThat(snapshot[0].getAmount()).isEqualTo(2);
    }

    @Test
    void mergesEmbeddedRewardsBeforeUsingFreedPackageSlot() {
        ItemStack packageItem = stack(Material.CHEST, 1, "kit-package", 1);
        ItemStack[] snapshot = contents(
                stack(Material.DIAMOND, 63, "reward", 64),
                packageItem,
                stack(Material.STONE, 64)
        );

        ItemStack[] updated = InventoryPackageUnpackPlanner.plan(
                snapshot,
                1,
                packageItem,
                List.of(stack(Material.DIAMOND, 3, "reward", 64))
        ).orElseThrow().apply(snapshot).updatedContents();

        assertThat(updated).containsExactly(
                stack(Material.DIAMOND, 64, "reward", 64),
                stack(Material.DIAMOND, 2, "reward", 64),
                stack(Material.STONE, 64)
        );
    }

    @Test
    void rejectsAnyLiveSnapshotDriftWithoutRemovingThePackage() {
        ItemStack packageItem = stack(Material.CHEST, 1, "kit-package", 1);
        ItemStack[] snapshot = contents(packageItem, null, stack(Material.STONE, 1));
        InventoryPackageUnpackPlanner.UnpackPlan plan = InventoryPackageUnpackPlanner.plan(
                snapshot,
                0,
                packageItem,
                List.of(stack(Material.DIAMOND, 1))
        ).orElseThrow();
        ItemStack[] live = cloneContents(snapshot);
        live[2] = stack(Material.STONE, 1, "renamed", 64);
        ItemStack[] before = cloneContents(live);

        InventoryPackageUnpackPlanner.ApplicationResult result = plan.apply(live);

        assertThat(result.status()).isEqualTo(
                InventoryPackageUnpackPlanner.ApplicationStatus.INVENTORY_DRIFT);
        assertThat(result.applied()).isFalse();
        assertThat(live).containsExactly(before);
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
