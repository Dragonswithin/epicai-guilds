package ai.epic.guilds.service;

import ai.epic.guilds.domain.ItemAmount;
import ai.epic.guilds.domain.JoinRequirement;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;

/**
 * Builds and applies an exact, all-or-nothing inventory payment plan.
 *
 * <p>The planner treats each join requirement as accepting any mixture of its
 * configured materials. A deterministic flow allocation prevents overlapping
 * requirements from counting the same stack twice while still finding a valid
 * allocation when a greedy first pass would fail.</p>
 */
public final class InventoryPaymentPlanner {
    private InventoryPaymentPlanner() {
    }

    /**
     * Plans payment against an immutable copy of {@code snapshot}.
     *
     * @return an exact plan, or an empty optional when all requirements cannot
     *         be satisfied together
     */
    public static Optional<PaymentPlan> plan(
            ItemStack[] snapshot,
            List<JoinRequirement> requirements
    ) {
        Objects.requireNonNull(snapshot, "snapshot");
        Objects.requireNonNull(requirements, "requirements");

        ItemStack[] expectedContents = copyContents(snapshot);
        List<JoinRequirement> orderedRequirements = List.copyOf(requirements);
        orderedRequirements.forEach(requirement -> Objects.requireNonNull(requirement, "requirement"));

        if (orderedRequirements.isEmpty()) {
            return Optional.of(new PaymentPlan(expectedContents, List.of(), List.of()));
        }

        List<PayableSlot> payableSlots = payableSlots(expectedContents, orderedRequirements);
        int source = 0;
        int slotNodeStart = 1;
        int requirementNodeStart = slotNodeStart + payableSlots.size();
        int sink = requirementNodeStart + orderedRequirements.size();
        FlowNetwork network = new FlowNetwork(sink + 1);
        List<FlowEdge> slotCapacityEdges = new ArrayList<>(payableSlots.size());

        for (int slotIndex = 0; slotIndex < payableSlots.size(); slotIndex++) {
            PayableSlot slot = payableSlots.get(slotIndex);
            int slotNode = slotNodeStart + slotIndex;
            slotCapacityEdges.add(network.addEdge(source, slotNode, slot.amount()));
            for (int requirementIndex = 0; requirementIndex < orderedRequirements.size(); requirementIndex++) {
                JoinRequirement requirement = orderedRequirements.get(requirementIndex);
                if (requirement.accepts(slot.material())) {
                    network.addEdge(slotNode, requirementNodeStart + requirementIndex, Long.MAX_VALUE);
                }
            }
        }

        long requiredTotal = 0L;
        for (int requirementIndex = 0; requirementIndex < orderedRequirements.size(); requirementIndex++) {
            JoinRequirement requirement = orderedRequirements.get(requirementIndex);
            requiredTotal = Math.addExact(requiredTotal, requirement.amount());
            network.addEdge(requirementNodeStart + requirementIndex, sink, requirement.amount());
        }

        if (network.maximumFlow(source, sink) != requiredTotal) {
            return Optional.empty();
        }

        List<SlotRemoval> slotRemovals = new ArrayList<>();
        Map<Material, Integer> removedTotals = new TreeMap<>(Comparator.comparing(Enum::name));
        for (int slotIndex = 0; slotIndex < payableSlots.size(); slotIndex++) {
            PayableSlot slot = payableSlots.get(slotIndex);
            long removed = slotCapacityEdges.get(slotIndex).flow();
            if (removed <= 0L) {
                continue;
            }
            int removedAmount = Math.toIntExact(removed);
            slotRemovals.add(new SlotRemoval(slot.index(), slot.material(), removedAmount));
            removedTotals.merge(slot.material(), removedAmount, Math::addExact);
        }

        List<ItemAmount> removedItems = removedTotals.entrySet().stream()
                .map(entry -> new ItemAmount(entry.getKey(), entry.getValue()))
                .toList();
        return Optional.of(new PaymentPlan(expectedContents, slotRemovals, removedItems));
    }

    /**
     * Rebuilds a payment plan for exact material totals recorded in a durable
     * receipt. Unlike the join-requirement form, each material is isolated so
     * recovery cannot substitute one accepted material for another.
     */
    public static Optional<PaymentPlan> planExact(
            ItemStack[] snapshot,
            List<ItemAmount> exactItems
    ) {
        Objects.requireNonNull(exactItems, "exactItems");
        List<JoinRequirement> requirements = exactItems.stream()
                .map(item -> {
                    Objects.requireNonNull(item, "exact item");
                    return new JoinRequirement(
                            item.material().name(),
                            Set.of(item.material()),
                            item.amount()
                    );
                })
                .toList();
        return plan(snapshot, requirements);
    }

    private static List<PayableSlot> payableSlots(
            ItemStack[] contents,
            List<JoinRequirement> requirements
    ) {
        List<PayableSlot> slots = new ArrayList<>();
        for (int index = 0; index < contents.length; index++) {
            ItemStack stack = contents[index];
            if (isEmpty(stack)
                    || requirements.stream().noneMatch(requirement -> requirement.accepts(stack.getType()))) {
                continue;
            }
            slots.add(new PayableSlot(index, stack.getType(), stack.getAmount()));
        }
        return slots;
    }

    private static ItemStack[] copyContents(ItemStack[] contents) {
        ItemStack[] copy = new ItemStack[contents.length];
        for (int index = 0; index < contents.length; index++) {
            ItemStack stack = contents[index];
            copy[index] = isEmpty(stack) ? null : stack.clone();
        }
        return copy;
    }

    private static boolean sameContents(ItemStack[] expected, ItemStack[] actual) {
        if (actual == null || expected.length != actual.length) {
            return false;
        }
        for (int index = 0; index < expected.length; index++) {
            ItemStack expectedStack = expected[index];
            ItemStack actualStack = actual[index];
            if (isEmpty(expectedStack) && isEmpty(actualStack)) {
                continue;
            }
            if (isEmpty(expectedStack) || isEmpty(actualStack) || !expectedStack.equals(actualStack)) {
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

    /** One exact debit from a storage-inventory slot. */
    public record SlotRemoval(int slot, Material material, int amount) {
        public SlotRemoval {
            if (slot < 0) {
                throw new IllegalArgumentException("slot cannot be negative");
            }
            Objects.requireNonNull(material, "material");
            if (amount <= 0) {
                throw new IllegalArgumentException("amount must be positive");
            }
        }
    }

    /** A deterministic payment allocation tied to one exact inventory snapshot. */
    public static final class PaymentPlan {
        private final ItemStack[] expectedContents;
        private final List<SlotRemoval> slotRemovals;
        private final List<ItemAmount> removedItems;

        private PaymentPlan(
                ItemStack[] expectedContents,
                List<SlotRemoval> slotRemovals,
                List<ItemAmount> removedItems
        ) {
            this.expectedContents = copyContents(expectedContents);
            this.slotRemovals = List.copyOf(slotRemovals);
            this.removedItems = List.copyOf(removedItems);
        }

        public List<SlotRemoval> slotRemovals() {
            return slotRemovals;
        }

        public List<ItemAmount> removedItems() {
            return removedItems;
        }

        /**
         * Applies this plan to a matching live snapshot without mutating the
         * supplied array or any of its stacks.
         */
        public ApplicationResult apply(ItemStack[] liveContents) {
            if (!sameContents(expectedContents, liveContents)) {
                return ApplicationResult.inventoryDrift();
            }

            ItemStack[] updatedContents = copyContents(liveContents);
            for (SlotRemoval removal : slotRemovals) {
                ItemStack stack = updatedContents[removal.slot()];
                int remaining = stack.getAmount() - removal.amount();
                if (remaining == 0) {
                    updatedContents[removal.slot()] = null;
                } else {
                    stack.setAmount(remaining);
                }
            }
            return ApplicationResult.applied(updatedContents);
        }
    }

    public enum ApplicationStatus {
        APPLIED,
        INVENTORY_DRIFT
    }

    /** The drift-safe result of applying a payment plan to a live snapshot. */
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
         * Returns a defensive copy of the post-payment contents.
         *
         * @throws IllegalStateException when the live inventory drifted
         */
        public ItemStack[] updatedContents() {
            if (!applied()) {
                throw new IllegalStateException("payment was not applied because inventory drifted");
            }
            return copyContents(updatedContents);
        }
    }

    private record PayableSlot(int index, Material material, int amount) {
    }

    private static final class FlowNetwork {
        private final List<List<FlowEdge>> edges;
        private int[] levels;
        private int[] nextEdges;

        private FlowNetwork(int nodeCount) {
            edges = new ArrayList<>(nodeCount);
            for (int node = 0; node < nodeCount; node++) {
                edges.add(new ArrayList<>());
            }
        }

        private FlowEdge addEdge(int from, int to, long capacity) {
            FlowEdge forward = new FlowEdge(to, capacity);
            FlowEdge reverse = new FlowEdge(from, 0L);
            forward.reverse = reverse;
            reverse.reverse = forward;
            edges.get(from).add(forward);
            edges.get(to).add(reverse);
            return forward;
        }

        private long maximumFlow(int source, int sink) {
            long total = 0L;
            while (buildLevels(source, sink)) {
                nextEdges = new int[edges.size()];
                long pushed;
                while ((pushed = push(source, sink, Long.MAX_VALUE)) > 0L) {
                    total = Math.addExact(total, pushed);
                }
            }
            return total;
        }

        private boolean buildLevels(int source, int sink) {
            levels = new int[edges.size()];
            Arrays.fill(levels, -1);
            levels[source] = 0;
            ArrayDeque<Integer> queue = new ArrayDeque<>();
            queue.add(source);
            while (!queue.isEmpty()) {
                int from = queue.removeFirst();
                for (FlowEdge edge : edges.get(from)) {
                    if (edge.capacity <= 0L || levels[edge.to] >= 0) {
                        continue;
                    }
                    levels[edge.to] = levels[from] + 1;
                    queue.addLast(edge.to);
                }
            }
            return levels[sink] >= 0;
        }

        private long push(int from, int sink, long available) {
            if (from == sink) {
                return available;
            }
            List<FlowEdge> outgoing = edges.get(from);
            while (nextEdges[from] < outgoing.size()) {
                FlowEdge edge = outgoing.get(nextEdges[from]);
                if (edge.capacity > 0L && levels[edge.to] == levels[from] + 1) {
                    long pushed = push(edge.to, sink, Math.min(available, edge.capacity));
                    if (pushed > 0L) {
                        edge.capacity -= pushed;
                        edge.reverse.capacity += pushed;
                        return pushed;
                    }
                }
                nextEdges[from]++;
            }
            return 0L;
        }
    }

    private static final class FlowEdge {
        private final int to;
        private final long initialCapacity;
        private long capacity;
        private FlowEdge reverse;

        private FlowEdge(int to, long capacity) {
            this.to = to;
            this.initialCapacity = capacity;
            this.capacity = capacity;
        }

        private long flow() {
            return initialCapacity - capacity;
        }
    }
}
