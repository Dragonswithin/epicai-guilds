package ai.epic.guilds.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Test;

class InventoryExchangePlannerTest {
    @Test
    void fullInventoryCanUseTheSlotFreedByPayment() {
        ItemStack[] snapshot = contents(
                stack(Material.DIAMOND, 5),
                stack(Material.STONE, 64)
        );

        InventoryExchangePlanner.ExchangePlan plan = InventoryExchangePlanner.plan(
                snapshot,
                Material.DIAMOND,
                5,
                List.of(stack(Material.GOLD_INGOT, 1))
        ).orElseThrow();
        ItemStack[] updated = plan.apply(snapshot).updatedContents();

        assertThat(plan.slotDebits()).containsExactly(new InventoryExchangePlanner.SlotDebit(0, 5));
        assertThat(updated).containsExactly(
                stack(Material.GOLD_INGOT, 1),
                stack(Material.STONE, 64)
        );
        assertThat(snapshot[0].getAmount()).isEqualTo(5);
    }

    @Test
    void debitsAscendingSlotsThenMergesOnlyMetadataSimilarRewards() {
        ItemStack[] snapshot = contents(
                stack(Material.DIAMOND, 2, "first", 64),
                stack(Material.DIAMOND, 4, "second", 64),
                stack(Material.POTION, 10, "speed", 16),
                null
        );

        InventoryExchangePlanner.ExchangePlan plan = InventoryExchangePlanner.plan(
                snapshot,
                Material.DIAMOND,
                3,
                List.of(stack(Material.POTION, 8, "speed", 16))
        ).orElseThrow();

        assertThat(plan.slotDebits()).containsExactly(
                new InventoryExchangePlanner.SlotDebit(0, 2),
                new InventoryExchangePlanner.SlotDebit(1, 1)
        );
        assertThat(plan.apply(snapshot).updatedContents()).containsExactly(
                stack(Material.POTION, 2, "speed", 16),
                stack(Material.DIAMOND, 3, "second", 64),
                stack(Material.POTION, 16, "speed", 16),
                null
        );
    }

    @Test
    void skipsMatchingCurrencyStacksRejectedByTheEligibilityPredicate() {
        ItemStack[] snapshot = contents(
                stack(Material.DIAMOND, 4, "protected-kit-item", 64),
                stack(Material.DIAMOND, 3, "ordinary", 64),
                null
        );

        InventoryExchangePlanner.ExchangePlan plan = InventoryExchangePlanner.plan(
                snapshot,
                Material.DIAMOND,
                3,
                List.of(stack(Material.GOLD_INGOT, 1)),
                stack -> !((AtomicPlannerTestStack) stack).variant().equals("protected-kit-item")
        ).orElseThrow();

        assertThat(plan.slotDebits()).containsExactly(new InventoryExchangePlanner.SlotDebit(1, 3));
        assertThat(plan.apply(snapshot).updatedContents()).containsExactly(
                stack(Material.DIAMOND, 4, "protected-kit-item", 64),
                stack(Material.GOLD_INGOT, 1),
                null
        );
        assertThat(snapshot[0].getAmount()).isEqualTo(4);
        assertThat(snapshot[1].getAmount()).isEqualTo(3);
    }

    @Test
    void insufficientFundsOrPostPaymentSpaceProducesNoPlan() {
        assertThat(InventoryExchangePlanner.plan(
                contents(stack(Material.DIAMOND, 1)),
                Material.DIAMOND,
                2,
                List.of(stack(Material.GOLD_INGOT, 1))
        )).isEmpty();

        ItemStack[] fullAfterPartialPayment = contents(
                stack(Material.DIAMOND, 64),
                stack(Material.STONE, 64)
        );
        assertThat(InventoryExchangePlanner.plan(
                fullAfterPartialPayment,
                Material.DIAMOND,
                1,
                List.of(stack(Material.GOLD_INGOT, 1))
        )).isEmpty();
        assertThat(fullAfterPartialPayment[0].getAmount()).isEqualTo(64);
    }

    @Test
    void rejectsFullSnapshotDriftWithoutApplyingPaymentOrReward() {
        ItemStack[] snapshot = contents(
                stack(Material.DIAMOND, 5),
                null,
                stack(Material.STONE, 1)
        );
        InventoryExchangePlanner.ExchangePlan plan = InventoryExchangePlanner.plan(
                snapshot,
                Material.DIAMOND,
                5,
                List.of(stack(Material.GOLD_INGOT, 1))
        ).orElseThrow();
        ItemStack[] live = cloneContents(snapshot);
        live[2].setAmount(2);
        ItemStack[] before = cloneContents(live);

        InventoryExchangePlanner.ApplicationResult result = plan.apply(live);

        assertThat(result.status()).isEqualTo(InventoryExchangePlanner.ApplicationStatus.INVENTORY_DRIFT);
        assertThat(live).containsExactly(before);
        assertThatThrownBy(result::updatedContents).isInstanceOf(IllegalStateException.class);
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
