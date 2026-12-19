package ai.epic.guilds.service;

import ai.epic.guilds.domain.ActiveAssignment;
import ai.epic.guilds.domain.AssignmentItemAmount;
import ai.epic.guilds.domain.TaskType;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Predicate;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.bukkit.potion.PotionType;

/**
 * Plans all delivery-assignment removals against one immutable inventory
 * snapshot. A deterministic maximum-flow allocation prevents a broad task
 * from consuming items that are required by a more constrained task.
 */
public final class AssignmentDeliveryPlanner {
    private static final Comparator<ItemKey> ITEM_KEY_ORDER = Comparator
            .comparing((ItemKey key) -> key.material().name())
            .thenComparing(key -> key.potionType() == null ? "" : key.potionType().name());

    private AssignmentDeliveryPlanner() {
    }

    public static DeliveryPlan plan(
            ItemStack[] snapshot,
            List<ActiveAssignment> assignments,
            Instant now,
            Function<ItemStack, PotionType> potionType
    ) {
        return plan(snapshot, assignments, now, potionType, ignored -> true);
    }

    public static DeliveryPlan plan(
            ItemStack[] snapshot,
            List<ActiveAssignment> assignments,
            Instant now,
            Function<ItemStack, PotionType> potionType,
            Predicate<ItemStack> eligible
    ) {
        Objects.requireNonNull(snapshot, "snapshot");
        Objects.requireNonNull(assignments, "assignments");
        Objects.requireNonNull(now, "now");
        Objects.requireNonNull(potionType, "potionType");
        Objects.requireNonNull(eligible, "eligible");

        ItemStack[] expected = copyContents(snapshot);
        ItemStack[] updated = copyContents(snapshot);
        List<ActiveAssignment> projected = new ArrayList<>(List.copyOf(assignments));
        List<Integer> assignmentIndexes = new ArrayList<>();
        for (int index = 0; index < projected.size(); index++) {
            ActiveAssignment assignment = projected.get(index);
            if (!assignment.turnedIn()
                    && !assignment.expired(now)
                    && !assignment.complete()
                    && assignment.type() == TaskType.DELIVER_ITEM) {
                assignmentIndexes.add(index);
            }
        }

        List<PayableSlot> payableSlots = payableSlots(
                expected,
                projected,
                assignmentIndexes,
                potionType,
                eligible
        );
        int source = 0;
        int slotNodeStart = 1;
        int assignmentNodeStart = slotNodeStart + payableSlots.size();
        int sink = assignmentNodeStart + assignmentIndexes.size();
        FlowNetwork network = new FlowNetwork(sink + 1);
        List<FlowEdge> slotCapacityEdges = new ArrayList<>(payableSlots.size());
        List<AllocationEdge> allocationEdges = new ArrayList<>();

        for (int slotIndex = 0; slotIndex < payableSlots.size(); slotIndex++) {
            PayableSlot slot = payableSlots.get(slotIndex);
            int slotNode = slotNodeStart + slotIndex;
            slotCapacityEdges.add(network.addEdge(source, slotNode, slot.amount()));
            for (int assignmentPosition = 0;
                    assignmentPosition < assignmentIndexes.size();
                    assignmentPosition++) {
                ActiveAssignment assignment = projected.get(assignmentIndexes.get(assignmentPosition));
                if (accepts(assignment, slot)) {
                    FlowEdge edge = network.addEdge(
                            slotNode,
                            assignmentNodeStart + assignmentPosition,
                            slot.amount()
                    );
                    allocationEdges.add(new AllocationEdge(slotIndex, assignmentPosition, edge));
                }
            }
        }
        for (int assignmentPosition = 0;
                assignmentPosition < assignmentIndexes.size();
                assignmentPosition++) {
            ActiveAssignment assignment = projected.get(assignmentIndexes.get(assignmentPosition));
            network.addEdge(
                    assignmentNodeStart + assignmentPosition,
                    sink,
                    assignment.goal() - assignment.progress()
            );
        }
        network.maximumFlow(source, sink);

        List<Map<ItemKey, Integer>> assignmentDebits = new ArrayList<>(assignmentIndexes.size());
        for (int ignored : assignmentIndexes) {
            assignmentDebits.add(new LinkedHashMap<>());
        }
        for (AllocationEdge allocation : allocationEdges) {
            int amount = Math.toIntExact(allocation.edge().flow());
            if (amount <= 0) {
                continue;
            }
            PayableSlot slot = payableSlots.get(allocation.slotIndex());
            assignmentDebits.get(allocation.assignmentPosition())
                    .merge(slot.itemKey(), amount, Math::addExact);
        }

        Map<ItemKey, Integer> totalDebit = new LinkedHashMap<>();
        for (int slotIndex = 0; slotIndex < payableSlots.size(); slotIndex++) {
            int amount = Math.toIntExact(slotCapacityEdges.get(slotIndex).flow());
            if (amount <= 0) {
                continue;
            }
            PayableSlot slot = payableSlots.get(slotIndex);
            totalDebit.merge(slot.itemKey(), amount, Math::addExact);
            ItemStack stack = updated[slot.inventoryIndex()];
            if (amount == stack.getAmount()) {
                updated[slot.inventoryIndex()] = null;
            } else {
                stack.setAmount(stack.getAmount() - amount);
            }
        }

        List<ProgressChange> progressChanges = new ArrayList<>();
        for (int assignmentPosition = 0;
                assignmentPosition < assignmentIndexes.size();
                assignmentPosition++) {
            Map<ItemKey, Integer> debit = assignmentDebits.get(assignmentPosition);
            int delivered = debit.values().stream().mapToInt(Integer::intValue).sum();
            if (delivered <= 0) {
                continue;
            }
            int assignmentIndex = assignmentIndexes.get(assignmentPosition);
            ActiveAssignment assignment = projected.get(assignmentIndex);
            ActiveAssignment next = assignment.withProgress(Math.addExact(assignment.progress(), delivered));
            projected.set(assignmentIndex, next);
            progressChanges.add(new ProgressChange(
                    assignment.id(),
                    assignment.progress(),
                    next.progress(),
                    itemAmounts(debit)
            ));
        }

        return new DeliveryPlan(
                expected,
                updated,
                List.copyOf(projected),
                List.copyOf(progressChanges),
                itemAmounts(totalDebit)
        );
    }

    private static List<PayableSlot> payableSlots(
            ItemStack[] contents,
            List<ActiveAssignment> assignments,
            List<Integer> assignmentIndexes,
            Function<ItemStack, PotionType> potionType,
            Predicate<ItemStack> eligible
    ) {
        List<PayableSlot> slots = new ArrayList<>();
        for (int inventoryIndex = 0; inventoryIndex < contents.length; inventoryIndex++) {
            ItemStack stack = contents[inventoryIndex];
            if (isEmpty(stack) || !eligible.test(stack)) {
                continue;
            }
            PayableSlot slot = new PayableSlot(
                    inventoryIndex,
                    new ItemKey(stack.getType(), potionType.apply(stack)),
                    stack.getAmount()
            );
            if (assignmentIndexes.stream().map(assignments::get)
                    .anyMatch(assignment -> accepts(assignment, slot))) {
                slots.add(slot);
            }
        }
        return slots;
    }

    private static boolean accepts(ActiveAssignment assignment, PayableSlot slot) {
        return assignment.matches(slot.itemKey().material())
                && assignment.matchesPotion(slot.itemKey().potionType());
    }

    /**
     * Rebuilds an exact recorded debit for restart recovery. Every item variant
     * must be present in full; no accepted-material substitution is allowed.
     */
    public static Optional<ExactDebitPlan> planExact(
            ItemStack[] snapshot,
            List<AssignmentItemAmount> exactDebit,
            Function<ItemStack, PotionType> potionType
    ) {
        return planExact(snapshot, exactDebit, potionType, ignored -> true);
    }

    public static Optional<ExactDebitPlan> planExact(
            ItemStack[] snapshot,
            List<AssignmentItemAmount> exactDebit,
            Function<ItemStack, PotionType> potionType,
            Predicate<ItemStack> eligible
    ) {
        Objects.requireNonNull(snapshot, "snapshot");
        Objects.requireNonNull(exactDebit, "exactDebit");
        Objects.requireNonNull(potionType, "potionType");
        Objects.requireNonNull(eligible, "eligible");

        ItemStack[] expected = copyContents(snapshot);
        ItemStack[] updated = copyContents(snapshot);
        List<AssignmentItemAmount> canonicalDebit = canonicalItems(exactDebit);
        for (AssignmentItemAmount required : canonicalDebit) {
            int remaining = required.amount();
            for (int slot = 0; slot < updated.length && remaining > 0; slot++) {
                ItemStack stack = updated[slot];
                if (isEmpty(stack)
                        || !eligible.test(stack)
                        || stack.getType() != required.material()
                        || !Objects.equals(potionType.apply(stack), required.potionType())) {
                    continue;
                }
                int take = Math.min(remaining, stack.getAmount());
                remaining -= take;
                if (take == stack.getAmount()) {
                    updated[slot] = null;
                } else {
                    stack.setAmount(stack.getAmount() - take);
                }
            }
            if (remaining > 0) {
                return Optional.empty();
            }
        }
        return Optional.of(new ExactDebitPlan(expected, updated, canonicalDebit));
    }

    private static List<AssignmentItemAmount> canonicalItems(List<AssignmentItemAmount> items) {
        Map<ItemKey, Integer> totals = new java.util.TreeMap<>(ITEM_KEY_ORDER);
        for (AssignmentItemAmount item : items) {
            Objects.requireNonNull(item, "item");
            totals.merge(new ItemKey(item.material(), item.potionType()), item.amount(), Math::addExact);
        }
        return itemAmounts(totals);
    }

    private static List<AssignmentItemAmount> itemAmounts(Map<ItemKey, Integer> totals) {
        return totals.entrySet().stream()
                .sorted(Map.Entry.comparingByKey(ITEM_KEY_ORDER))
                .map(entry -> new AssignmentItemAmount(
                        entry.getKey().material(),
                        entry.getKey().potionType(),
                        entry.getValue()
                ))
                .toList();
    }

    private static ItemStack[] copyContents(ItemStack[] contents) {
        ItemStack[] copy = new ItemStack[contents.length];
        for (int slot = 0; slot < contents.length; slot++) {
            ItemStack stack = contents[slot];
            copy[slot] = isEmpty(stack) ? null : stack.clone();
        }
        return copy;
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

    public record ProgressChange(
            long assignmentId,
            int expectedProgress,
            int newProgress,
            List<AssignmentItemAmount> debit
    ) {
        public ProgressChange {
            if (assignmentId <= 0L) {
                throw new IllegalArgumentException("assignmentId must be positive");
            }
            if (expectedProgress < 0 || newProgress <= expectedProgress) {
                throw new IllegalArgumentException("progress change must advance assignment progress");
            }
            debit = canonicalItems(debit == null ? List.of() : debit);
            int delivered = debit.stream().mapToInt(AssignmentItemAmount::amount).sum();
            if (Math.addExact(expectedProgress, delivered) != newProgress) {
                throw new IllegalArgumentException("progress delta must equal exact delivery debit");
            }
        }
    }

    public static final class DeliveryPlan extends InventoryPlan {
        private final List<ActiveAssignment> projectedAssignments;
        private final List<ProgressChange> progressChanges;

        private DeliveryPlan(
                ItemStack[] expectedContents,
                ItemStack[] updatedContents,
                List<ActiveAssignment> projectedAssignments,
                List<ProgressChange> progressChanges,
                List<AssignmentItemAmount> debit
        ) {
            super(expectedContents, updatedContents, debit);
            this.projectedAssignments = List.copyOf(projectedAssignments);
            this.progressChanges = List.copyOf(progressChanges);
        }

        public List<ActiveAssignment> projectedAssignments() {
            return projectedAssignments;
        }

        public List<ProgressChange> progressChanges() {
            return progressChanges;
        }
    }

    public static final class ExactDebitPlan extends InventoryPlan {
        private ExactDebitPlan(
                ItemStack[] expectedContents,
                ItemStack[] updatedContents,
                List<AssignmentItemAmount> debit
        ) {
            super(expectedContents, updatedContents, debit);
        }
    }

    public abstract static class InventoryPlan {
        private final ItemStack[] expectedContents;
        private final ItemStack[] updatedContents;
        private final List<AssignmentItemAmount> debit;

        private InventoryPlan(
                ItemStack[] expectedContents,
                ItemStack[] updatedContents,
                List<AssignmentItemAmount> debit
        ) {
            this.expectedContents = copyContents(expectedContents);
            this.updatedContents = copyContents(updatedContents);
            this.debit = canonicalItems(debit);
        }

        public List<AssignmentItemAmount> debit() {
            return debit;
        }

        public boolean hasDebit() {
            return !debit.isEmpty();
        }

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
                throw new IllegalStateException("delivery plan was not applied because inventory drifted");
            }
            return copyContents(updatedContents);
        }
    }

    private record ItemKey(Material material, PotionType potionType) {
    }

    private record PayableSlot(int inventoryIndex, ItemKey itemKey, int amount) {
    }

    private record AllocationEdge(int slotIndex, int assignmentPosition, FlowEdge edge) {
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
        private final long initialCapacity;
        private final int to;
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
