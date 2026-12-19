package ai.epic.guilds.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Predicate;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;

/**
 * Plans one exact inventory exchange: debit a material payment, then grant
 * exact reward stacks, all against one full storage snapshot.
 */
public final class InventoryExchangePlanner {
    private InventoryExchangePlanner() {
    }

    /**
     * Builds a deterministic exchange plan without exposing an intermediate
     * payment-only inventory state.
     *
     * @return an exact plan, or empty when funds or post-payment space are
     *         insufficient
     */
    public static Optional<ExchangePlan> plan(
            ItemStack[] snapshot,
            Material currency,
            int currencyAmount,
            List<ItemStack> rewards
    ) {
        return plan(snapshot, currency, currencyAmount, rewards, ignored -> true);
    }

    /**
     * Builds a deterministic exchange while debiting only matching stacks
     * accepted by {@code eligibleCurrency}. This lets callers exclude protected
     * Kit items or other custom stacks that share the currency material.
     */
    public static Optional<ExchangePlan> plan(
            ItemStack[] snapshot,
            Material currency,
            int currencyAmount,
            List<ItemStack> rewards,
            Predicate<ItemStack> eligibleCurrency
    ) {
        Objects.requireNonNull(snapshot, "snapshot");
        Objects.requireNonNull(currency, "currency");
        Objects.requireNonNull(rewards, "rewards");
        Objects.requireNonNull(eligibleCurrency, "eligibleCurrency");
        if (currencyAmount <= 0) {
            throw new IllegalArgumentException("currency amount must be positive");
        }
        if (currency == Material.AIR || currency == Material.CAVE_AIR || currency == Material.VOID_AIR) {
            throw new IllegalArgumentException("currency must be a non-air material");
        }

        ItemStack[] expectedContents = copyContents(snapshot);
        ItemStack[] afterPayment = copyContents(snapshot);
        List<SlotDebit> slotDebits = new ArrayList<>();
        int remaining = currencyAmount;

        for (int slot = 0; slot < afterPayment.length && remaining > 0; slot++) {
            ItemStack stack = afterPayment[slot];
            if (isEmpty(stack) || stack.getType() != currency || !eligibleCurrency.test(stack)) {
                continue;
            }
            int debited = Math.min(stack.getAmount(), remaining);
            slotDebits.add(new SlotDebit(slot, debited));
            remaining -= debited;
            if (debited == stack.getAmount()) {
                afterPayment[slot] = null;
            } else {
                stack.setAmount(stack.getAmount() - debited);
            }
        }
        if (remaining > 0) {
            return Optional.empty();
        }

        Optional<InventoryGrantPlanner.GrantPlan> grant = InventoryGrantPlanner.plan(afterPayment, rewards);
        if (grant.isEmpty()) {
            return Optional.empty();
        }
        ItemStack[] updatedContents = grant.orElseThrow().apply(afterPayment).updatedContents();
        return Optional.of(new ExchangePlan(
                expectedContents,
                updatedContents,
                currency,
                currencyAmount,
                slotDebits,
                grant.orElseThrow().rewards()
        ));
    }

    private static ItemStack[] copyContents(ItemStack[] contents) {
        ItemStack[] copy = new ItemStack[contents.length];
        for (int slot = 0; slot < contents.length; slot++) {
            ItemStack stack = contents[slot];
            copy[slot] = isEmpty(stack) ? null : stack.clone();
        }
        return copy;
    }

    private static List<ItemStack> copyStackList(List<ItemStack> stacks) {
        List<ItemStack> copy = new ArrayList<>(stacks.size());
        for (ItemStack stack : stacks) {
            copy.add(stack.clone());
        }
        return List.copyOf(copy);
    }

    private static boolean sameContents(ItemStack[] expected, ItemStack[] actual) {
        if (actual == null || expected.length != actual.length) {
            return false;
        }
        for (int slot = 0; slot < expected.length; slot++) {
            ItemStack expectedStack = expected[slot];
            ItemStack actualStack = actual[slot];
            if (isEmpty(expectedStack) && isEmpty(actualStack)) {
                continue;
            }
            if (isEmpty(expectedStack)
                    || isEmpty(actualStack)
                    || !expectedStack.equals(actualStack)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isEmpty(ItemStack stack) {
        if (stack == null || stack.getAmount() <= 0) {
            return true;
        }
        Material material = stack.getType();
        return material == Material.AIR || material == Material.CAVE_AIR || material == Material.VOID_AIR;
    }

    /** One deterministic currency debit from a storage slot. */
    public record SlotDebit(int slot, int amount) {
        public SlotDebit {
            if (slot < 0) {
                throw new IllegalArgumentException("slot cannot be negative");
            }
            if (amount <= 0) {
                throw new IllegalArgumentException("amount must be positive");
            }
        }
    }

    /** A deterministic exchange tied to one exact full inventory snapshot. */
    public static final class ExchangePlan {
        private final ItemStack[] expectedContents;
        private final ItemStack[] updatedContents;
        private final Material currency;
        private final int currencyAmount;
        private final List<SlotDebit> slotDebits;
        private final List<ItemStack> rewards;

        private ExchangePlan(
                ItemStack[] expectedContents,
                ItemStack[] updatedContents,
                Material currency,
                int currencyAmount,
                List<SlotDebit> slotDebits,
                List<ItemStack> rewards
        ) {
            this.expectedContents = copyContents(expectedContents);
            this.updatedContents = copyContents(updatedContents);
            this.currency = currency;
            this.currencyAmount = currencyAmount;
            this.slotDebits = List.copyOf(slotDebits);
            this.rewards = copyStackList(rewards);
        }

        public Material currency() {
            return currency;
        }

        public int currencyAmount() {
            return currencyAmount;
        }

        public List<SlotDebit> slotDebits() {
            return slotDebits;
        }

        /** Returns defensive copies of the exact unsplit reward stacks. */
        public List<ItemStack> rewards() {
            return copyStackList(rewards);
        }

        /** Returns a defensive copy of the planned post-exchange contents. */
        public ItemStack[] plannedContents() {
            return copyContents(updatedContents);
        }

        /**
         * Applies the precomputed exchange to a matching live snapshot without
         * mutating the supplied array or any of its stacks.
         */
        public ApplicationResult apply(ItemStack[] liveContents) {
            if (!sameContents(expectedContents, liveContents)) {
                return ApplicationResult.inventoryDrift();
            }
            return ApplicationResult.applied(updatedContents);
        }
    }

    public enum ApplicationStatus {
        APPLIED,
        INVENTORY_DRIFT
    }

    /** The drift-safe result of applying an exchange plan. */
    public static final class ApplicationResult {
        private final ApplicationStatus status;
        private final ItemStack[] updatedContents;

        private ApplicationResult(ApplicationStatus status, ItemStack[] updatedContents) {
            this.status = status;
            this.updatedContents = updatedContents == null ? null : copyContents(updatedContents);
        }

        private static ApplicationResult applied(ItemStack[] updatedContents) {
            return new ApplicationResult(ApplicationStatus.APPLIED, updatedContents);
        }

        private static ApplicationResult inventoryDrift() {
            return new ApplicationResult(ApplicationStatus.INVENTORY_DRIFT, null);
        }

        public ApplicationStatus status() {
            return status;
        }

        public boolean applied() {
            return status == ApplicationStatus.APPLIED;
        }

        /**
         * Returns a defensive copy of the post-exchange contents.
         *
         * @throws IllegalStateException when the live inventory drifted
         */
        public ItemStack[] updatedContents() {
            if (!applied()) {
                throw new IllegalStateException("exchange was not applied because inventory drifted");
            }
            return copyContents(updatedContents);
        }
    }
}
