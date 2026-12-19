package ai.epic.guilds.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;

/**
 * Plans an exact, all-or-nothing inventory grant against one full storage
 * snapshot.
 *
 * <p>Each reward is placed in caller order. Similar partial stacks are filled
 * in ascending slot order before new stacks are placed into ascending empty
 * slots. The resulting plan can only be applied to the exact snapshot from
 * which it was built.</p>
 */
public final class InventoryGrantPlanner {
    private InventoryGrantPlanner() {
    }

    /**
     * Builds a deterministic grant plan without mutating {@code snapshot} or
     * any supplied reward stack.
     *
     * @return an exact plan, or an empty optional when the rewards do not fit
     */
    public static Optional<GrantPlan> plan(ItemStack[] snapshot, List<ItemStack> rewards) {
        Objects.requireNonNull(snapshot, "snapshot");
        Objects.requireNonNull(rewards, "rewards");

        ItemStack[] expectedContents = copyContents(snapshot);
        ItemStack[] updatedContents = copyContents(snapshot);
        List<ItemStack> exactRewards = copyRewards(rewards);

        for (ItemStack reward : exactRewards) {
            int remaining = reward.getAmount();

            for (int slot = 0; slot < updatedContents.length && remaining > 0; slot++) {
                ItemStack existing = updatedContents[slot];
                if (isEmpty(existing) || !existing.isSimilar(reward)) {
                    continue;
                }
                int maximum = Math.min(existing.getMaxStackSize(), reward.getMaxStackSize());
                int capacity = maximum - existing.getAmount();
                if (capacity <= 0) {
                    continue;
                }
                int placed = Math.min(capacity, remaining);
                existing.setAmount(Math.addExact(existing.getAmount(), placed));
                remaining -= placed;
            }

            for (int slot = 0; slot < updatedContents.length && remaining > 0; slot++) {
                if (!isEmpty(updatedContents[slot])) {
                    continue;
                }
                int placed = Math.min(reward.getMaxStackSize(), remaining);
                ItemStack placedStack = reward.clone();
                placedStack.setAmount(placed);
                updatedContents[slot] = placedStack;
                remaining -= placed;
            }

            if (remaining > 0) {
                return Optional.empty();
            }
        }

        return Optional.of(new GrantPlan(expectedContents, updatedContents, exactRewards));
    }

    private static List<ItemStack> copyRewards(List<ItemStack> rewards) {
        List<ItemStack> copy = new ArrayList<>(rewards.size());
        for (ItemStack reward : rewards) {
            Objects.requireNonNull(reward, "reward");
            if (isEmpty(reward)) {
                throw new IllegalArgumentException("rewards cannot contain empty item stacks");
            }
            if (reward.getMaxStackSize() <= 0) {
                throw new IllegalArgumentException("reward max stack size must be positive");
            }
            copy.add(reward.clone());
        }
        return List.copyOf(copy);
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

    /** A deterministic grant tied to one exact full inventory snapshot. */
    public static final class GrantPlan {
        private final ItemStack[] expectedContents;
        private final ItemStack[] updatedContents;
        private final List<ItemStack> rewards;

        private GrantPlan(
                ItemStack[] expectedContents,
                ItemStack[] updatedContents,
                List<ItemStack> rewards
        ) {
            this.expectedContents = copyContents(expectedContents);
            this.updatedContents = copyContents(updatedContents);
            this.rewards = copyStackList(rewards);
        }

        /** Returns defensive copies of the exact unsplit reward stacks. */
        public List<ItemStack> rewards() {
            return copyStackList(rewards);
        }

        /** Returns a defensive copy of the planned post-grant contents. */
        public ItemStack[] plannedContents() {
            return copyContents(updatedContents);
        }

        /**
         * Applies the precomputed plan to a matching live snapshot without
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

    /** The drift-safe result of applying a grant plan. */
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
         * Returns a defensive copy of the post-grant contents.
         *
         * @throws IllegalStateException when the live inventory drifted
         */
        public ItemStack[] updatedContents() {
            if (!applied()) {
                throw new IllegalStateException("grant was not applied because inventory drifted");
            }
            return copyContents(updatedContents);
        }
    }
}
