package ai.epic.guilds.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;

/**
 * Plans removal of one exact Kit package and deterministic placement of all
 * exact embedded rewards as one inventory transition.
 */
public final class InventoryPackageUnpackPlanner {
    private InventoryPackageUnpackPlanner() {
    }

    /**
     * Builds an exact unpack plan. The package slot must contain an item equal
     * to {@code expectedPackage}; one item is removed from that stack before
     * reward placement is planned.
     *
     * @return an exact plan, or empty for package drift or insufficient space
     */
    public static Optional<UnpackPlan> plan(
            ItemStack[] snapshot,
            int packageSlot,
            ItemStack expectedPackage,
            List<ItemStack> embeddedRewards
    ) {
        Objects.requireNonNull(snapshot, "snapshot");
        Objects.requireNonNull(expectedPackage, "expectedPackage");
        Objects.requireNonNull(embeddedRewards, "embeddedRewards");
        if (packageSlot < 0 || packageSlot >= snapshot.length) {
            throw new IllegalArgumentException("package slot is outside the storage inventory");
        }
        if (isEmpty(expectedPackage)) {
            throw new IllegalArgumentException("expected package cannot be empty");
        }

        ItemStack[] expectedContents = copyContents(snapshot);
        ItemStack packageStack = expectedContents[packageSlot];
        if (isEmpty(packageStack) || !packageStack.equals(expectedPackage)) {
            return Optional.empty();
        }

        ItemStack[] afterPackageRemoval = copyContents(snapshot);
        ItemStack removedFrom = afterPackageRemoval[packageSlot];
        if (removedFrom.getAmount() == 1) {
            afterPackageRemoval[packageSlot] = null;
        } else {
            removedFrom.setAmount(removedFrom.getAmount() - 1);
        }

        Optional<InventoryGrantPlanner.GrantPlan> grant =
                InventoryGrantPlanner.plan(afterPackageRemoval, embeddedRewards);
        if (grant.isEmpty()) {
            return Optional.empty();
        }
        InventoryGrantPlanner.GrantPlan grantPlan = grant.orElseThrow();
        ItemStack[] updatedContents = grantPlan.apply(afterPackageRemoval).updatedContents();
        return Optional.of(new UnpackPlan(
                expectedContents,
                updatedContents,
                packageSlot,
                expectedPackage,
                grantPlan.rewards()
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

    /** A deterministic package removal and reward grant tied to one snapshot. */
    public static final class UnpackPlan {
        private final ItemStack[] expectedContents;
        private final ItemStack[] updatedContents;
        private final int packageSlot;
        private final ItemStack expectedPackage;
        private final List<ItemStack> rewards;

        private UnpackPlan(
                ItemStack[] expectedContents,
                ItemStack[] updatedContents,
                int packageSlot,
                ItemStack expectedPackage,
                List<ItemStack> rewards
        ) {
            this.expectedContents = copyContents(expectedContents);
            this.updatedContents = copyContents(updatedContents);
            this.packageSlot = packageSlot;
            this.expectedPackage = expectedPackage.clone();
            this.rewards = copyStackList(rewards);
        }

        public int packageSlot() {
            return packageSlot;
        }

        public ItemStack expectedPackage() {
            return expectedPackage.clone();
        }

        public List<ItemStack> rewards() {
            return copyStackList(rewards);
        }

        public ItemStack[] plannedContents() {
            return copyContents(updatedContents);
        }

        /** Applies the precomputed unpack only when the full snapshot matches. */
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

    /** The drift-safe result of applying an unpack plan. */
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

        public ItemStack[] updatedContents() {
            if (!applied()) {
                throw new IllegalStateException("unpack was not applied because inventory drifted");
            }
            return copyContents(updatedContents);
        }
    }
}
