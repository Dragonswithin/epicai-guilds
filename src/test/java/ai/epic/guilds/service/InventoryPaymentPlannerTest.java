package ai.epic.guilds.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ai.epic.guilds.domain.ItemAmount;
import ai.epic.guilds.domain.JoinRequirement;
import ai.epic.guilds.service.InventoryPaymentPlanner.ApplicationStatus;
import ai.epic.guilds.service.InventoryPaymentPlanner.PaymentPlan;
import ai.epic.guilds.service.InventoryPaymentPlanner.SlotRemoval;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Test;

class InventoryPaymentPlannerTest {
    @Test
    void acceptsAMixtureOfAnyOfMaterialsAndReturnsExactTotals() {
        ItemStack[] snapshot = contents(
                stack(Material.STONE, 3),
                stack(Material.COBBLESTONE, 4)
        );

        PaymentPlan plan = InventoryPaymentPlanner.plan(snapshot, List.of(
                requirement("Stone", 5, Material.STONE, Material.COBBLESTONE)
        )).orElseThrow();

        assertThat(plan.slotRemovals()).containsExactly(
                new SlotRemoval(0, Material.STONE, 3),
                new SlotRemoval(1, Material.COBBLESTONE, 2)
        );
        assertThat(plan.removedItems()).containsExactly(
                new ItemAmount(Material.COBBLESTONE, 2),
                new ItemAmount(Material.STONE, 3)
        );

        ItemStack[] updated = plan.apply(snapshot).updatedContents();
        assertThat(updated[0]).isNull();
        assertThat(updated[1].getType()).isEqualTo(Material.COBBLESTONE);
        assertThat(updated[1].getAmount()).isEqualTo(2);
        assertThat(snapshot[0].getAmount()).isEqualTo(3);
        assertThat(snapshot[1].getAmount()).isEqualTo(4);
    }

    @Test
    void overlappingRequirementsReserveConstrainedMaterialInsteadOfDoubleCounting() {
        ItemStack[] snapshot = contents(
                stack(Material.STONE, 3),
                stack(Material.COBBLESTONE, 4)
        );

        PaymentPlan plan = InventoryPaymentPlanner.plan(snapshot, List.of(
                requirement("Any stone", 4, Material.STONE, Material.COBBLESTONE),
                requirement("Natural stone", 3, Material.STONE)
        )).orElseThrow();

        assertThat(plan.slotRemovals()).containsExactly(
                new SlotRemoval(0, Material.STONE, 3),
                new SlotRemoval(1, Material.COBBLESTONE, 4)
        );
        assertThat(plan.removedItems()).containsExactly(
                new ItemAmount(Material.COBBLESTONE, 4),
                new ItemAmount(Material.STONE, 3)
        );
    }

    @Test
    void insufficientCombinedInventoryProducesNoPlanOrMutation() {
        ItemStack[] snapshot = contents(stack(Material.STONE, 4));
        ItemStack[] before = cloneContents(snapshot);

        assertThat(InventoryPaymentPlanner.plan(snapshot, List.of(
                requirement("First", 3, Material.STONE),
                requirement("Second", 2, Material.STONE, Material.COBBLESTONE)
        ))).isEmpty();

        assertContentsEqual(snapshot, before);
    }

    @Test
    void selectionIsDeterministicByRequirementAndSlotOrder() {
        ItemStack[] snapshot = contents(
                stack(Material.COBBLESTONE, 2),
                stack(Material.STONE, 2),
                stack(Material.COBBLESTONE, 2)
        );
        List<JoinRequirement> requirements = List.of(
                requirement("Any stone", 3, Material.STONE, Material.COBBLESTONE)
        );

        PaymentPlan first = InventoryPaymentPlanner.plan(snapshot, requirements).orElseThrow();
        PaymentPlan second = InventoryPaymentPlanner.plan(snapshot, requirements).orElseThrow();

        assertThat(first.slotRemovals()).containsExactly(
                new SlotRemoval(0, Material.COBBLESTONE, 2),
                new SlotRemoval(1, Material.STONE, 1)
        );
        assertThat(second.slotRemovals()).isEqualTo(first.slotRemovals());
        assertThat(second.removedItems()).isEqualTo(first.removedItems());
    }

    @Test
    void requirementOrderDeterministicallyBreaksOtherwiseValidAllocationTies() {
        ItemStack[] snapshot = contents(
                stack(Material.STONE, 2),
                stack(Material.COBBLESTONE, 2),
                stack(Material.DIRT, 2)
        );
        JoinRequirement stoneOrCobble = requirement(
                "Stone or cobble", 2, Material.STONE, Material.COBBLESTONE);
        JoinRequirement stoneOrDirt = requirement(
                "Stone or dirt", 2, Material.STONE, Material.DIRT);

        PaymentPlan masonryFirst = InventoryPaymentPlanner.plan(
                snapshot, List.of(stoneOrCobble, stoneOrDirt)).orElseThrow();
        PaymentPlan soilFirst = InventoryPaymentPlanner.plan(
                snapshot, List.of(stoneOrDirt, stoneOrCobble)).orElseThrow();

        assertThat(masonryFirst.slotRemovals()).containsExactly(
                new SlotRemoval(0, Material.STONE, 2),
                new SlotRemoval(2, Material.DIRT, 2)
        );
        assertThat(soilFirst.slotRemovals()).containsExactly(
                new SlotRemoval(0, Material.STONE, 2),
                new SlotRemoval(1, Material.COBBLESTONE, 2)
        );
    }

    @Test
    void rejectsInventoryDriftWithoutPartiallyMutatingLiveContents() {
        ItemStack[] snapshot = contents(
                stack(Material.STONE, 5),
                stack(Material.DIAMOND, 1)
        );
        PaymentPlan plan = InventoryPaymentPlanner.plan(snapshot, List.of(
                requirement("Stone", 4, Material.STONE)
        )).orElseThrow();
        ItemStack[] liveContents = cloneContents(snapshot);
        liveContents[0].setAmount(4);
        ItemStack[] beforeApply = cloneContents(liveContents);

        InventoryPaymentPlanner.ApplicationResult result = plan.apply(liveContents);

        assertThat(result.status()).isEqualTo(ApplicationStatus.INVENTORY_DRIFT);
        assertThat(result.applied()).isFalse();
        assertThatThrownBy(result::updatedContents)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("inventory drifted");
        assertContentsEqual(liveContents, beforeApply);
    }

    @Test
    void rejectsDriftInAnUnpaidSlotToKeepTheSnapshotBoundaryExact() {
        ItemStack[] snapshot = contents(
                stack(Material.STONE, 5),
                stack(Material.DIAMOND, 1)
        );
        PaymentPlan plan = InventoryPaymentPlanner.plan(snapshot, List.of(
                requirement("Stone", 4, Material.STONE)
        )).orElseThrow();
        ItemStack[] liveContents = cloneContents(snapshot);
        liveContents[1].setAmount(2);
        ItemStack[] beforeApply = cloneContents(liveContents);

        assertThat(plan.apply(liveContents).status()).isEqualTo(ApplicationStatus.INVENTORY_DRIFT);
        assertContentsEqual(liveContents, beforeApply);
    }

    @Test
    void recoveryPlanRequiresTheExactRecordedMaterialTotals() {
        ItemStack[] snapshot = contents(
                stack(Material.STONE, 3),
                stack(Material.COBBLESTONE, 5)
        );

        PaymentPlan plan = InventoryPaymentPlanner.planExact(snapshot, List.of(
                new ItemAmount(Material.STONE, 2),
                new ItemAmount(Material.COBBLESTONE, 4)
        )).orElseThrow();

        assertThat(plan.slotRemovals()).containsExactly(
                new SlotRemoval(0, Material.STONE, 2),
                new SlotRemoval(1, Material.COBBLESTONE, 4)
        );
        assertThat(plan.removedItems()).containsExactly(
                new ItemAmount(Material.COBBLESTONE, 4),
                new ItemAmount(Material.STONE, 2)
        );
        assertThat(InventoryPaymentPlanner.planExact(snapshot, List.of(
                new ItemAmount(Material.STONE, 4)
        ))).isEmpty();
    }

    private static JoinRequirement requirement(String label, int amount, Material... materials) {
        return new JoinRequirement(label, Set.of(materials), amount);
    }

    private static ItemStack stack(Material material, int amount) {
        return new TestItemStack(material, amount);
    }

    private static ItemStack[] contents(ItemStack... stacks) {
        return stacks;
    }

    private static ItemStack[] cloneContents(ItemStack[] contents) {
        ItemStack[] copy = new ItemStack[contents.length];
        for (int index = 0; index < contents.length; index++) {
            copy[index] = contents[index] == null ? null : contents[index].clone();
        }
        return copy;
    }

    private static void assertContentsEqual(ItemStack[] actual, ItemStack[] expected) {
        assertThat(actual).hasSameSizeAs(expected);
        for (int index = 0; index < actual.length; index++) {
            assertThat(actual[index]).isEqualTo(expected[index]);
        }
    }

    /**
     * Paper 26.2's concrete ItemStack factory needs a running registry. This
     * deliberately small stack keeps these planner tests server-free while
     * exercising the public ItemStack[] boundary used in production.
     */
    private static final class TestItemStack extends ItemStack {
        private final Material material;
        private int amount;

        private TestItemStack(Material material, int amount) {
            this.material = Objects.requireNonNull(material, "material");
            this.amount = amount;
        }

        @Override
        public Material getType() {
            return material;
        }

        @Override
        public int getAmount() {
            return amount;
        }

        @Override
        public void setAmount(int amount) {
            this.amount = amount;
        }

        @Override
        public ItemStack clone() {
            return new TestItemStack(material, amount);
        }

        @Override
        public boolean equals(Object other) {
            return this == other || other instanceof TestItemStack stack
                    && material == stack.material
                    && amount == stack.amount;
        }

        @Override
        public int hashCode() {
            return Objects.hash(material, amount);
        }
    }
}
