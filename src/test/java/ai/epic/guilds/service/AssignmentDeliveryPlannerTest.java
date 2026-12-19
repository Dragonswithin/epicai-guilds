package ai.epic.guilds.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ai.epic.guilds.domain.ActiveAssignment;
import ai.epic.guilds.domain.AssignmentItemAmount;
import ai.epic.guilds.domain.TaskType;
import ai.epic.guilds.service.AssignmentDeliveryPlanner.ApplicationStatus;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.bukkit.Material;
import org.bukkit.entity.EntityType;
import org.bukkit.inventory.ItemStack;
import org.bukkit.potion.PotionType;
import org.junit.jupiter.api.Test;

class AssignmentDeliveryPlannerTest {
    private static final Instant NOW = Instant.parse("2026-07-13T23:00:00Z");

    @Test
    void plansMultipleAssignmentsAgainstOneSnapshotWithoutDoubleCounting() {
        ItemStack[] snapshot = contents(
                stack(Material.STONE, 3),
                stack(Material.COBBLESTONE, 4)
        );
        ActiveAssignment broad = assignment(
                1L, 0, 4, Set.of(Material.STONE, Material.COBBLESTONE), Set.of());
        ActiveAssignment constrained = assignment(
                2L, 0, 3, Set.of(Material.STONE), Set.of());

        AssignmentDeliveryPlanner.DeliveryPlan plan = AssignmentDeliveryPlanner.plan(
                snapshot, List.of(broad, constrained), NOW, AssignmentDeliveryPlannerTest::potionType);

        assertThat(plan.progressChanges())
                .extracting(AssignmentDeliveryPlanner.ProgressChange::assignmentId)
                .containsExactly(1L, 2L);
        assertThat(plan.debit()).containsExactly(
                new AssignmentItemAmount(Material.COBBLESTONE, null, 4),
                new AssignmentItemAmount(Material.STONE, null, 3)
        );
        assertThat(plan.projectedAssignments()).allMatch(ActiveAssignment::complete);

        ItemStack[] updated = plan.apply(snapshot).updatedContents();
        assertThat(updated[0]).isNull();
        assertThat(updated[1]).isNull();
        assertThat(snapshot[0].getAmount()).isEqualTo(3);
        assertThat(snapshot[1].getAmount()).isEqualTo(4);
    }

    @Test
    void reversedAssignmentOrderStillFindsTheGloballyCompleteAllocation() {
        ItemStack[] snapshot = contents(
                stack(Material.STONE, 3),
                stack(Material.COBBLESTONE, 4)
        );
        ActiveAssignment constrained = assignment(
                1L, 0, 3, Set.of(Material.STONE), Set.of());
        ActiveAssignment broad = assignment(
                2L, 0, 4, Set.of(Material.STONE, Material.COBBLESTONE), Set.of());

        AssignmentDeliveryPlanner.DeliveryPlan plan = AssignmentDeliveryPlanner.plan(
                snapshot, List.of(constrained, broad), NOW, AssignmentDeliveryPlannerTest::potionType);

        assertThat(plan.progressChanges())
                .extracting(AssignmentDeliveryPlanner.ProgressChange::assignmentId)
                .containsExactly(1L, 2L);
        assertThat(plan.projectedAssignments()).allMatch(ActiveAssignment::complete);
        assertThat(plan.debit()).containsExactly(
                new AssignmentItemAmount(Material.COBBLESTONE, null, 4),
                new AssignmentItemAmount(Material.STONE, null, 3)
        );
    }

    @Test
    void keepsPotionVariantsExactForProgressStockAndRecovery() {
        ItemStack[] snapshot = contents(
                potion(Material.POTION, PotionType.SWIFTNESS, 2),
                potion(Material.POTION, PotionType.HEALING, 3)
        );
        ActiveAssignment healing = assignment(
                1L, 0, 2, Set.of(Material.POTION), Set.of(PotionType.HEALING));

        AssignmentDeliveryPlanner.DeliveryPlan delivery = AssignmentDeliveryPlanner.plan(
                snapshot, List.of(healing), NOW, AssignmentDeliveryPlannerTest::potionType);

        assertThat(delivery.debit()).containsExactly(
                new AssignmentItemAmount(Material.POTION, PotionType.HEALING, 2));
        ItemStack[] delivered = delivery.apply(snapshot).updatedContents();
        assertThat(delivered[0].getAmount()).isEqualTo(2);
        assertThat(delivered[1].getAmount()).isEqualTo(1);

        AssignmentDeliveryPlanner.ExactDebitPlan recovery = AssignmentDeliveryPlanner.planExact(
                snapshot,
                List.of(new AssignmentItemAmount(Material.POTION, PotionType.HEALING, 3)),
                AssignmentDeliveryPlannerTest::potionType
        ).orElseThrow();
        assertThat(recovery.apply(snapshot).updatedContents()[1]).isNull();
        assertThat(AssignmentDeliveryPlanner.planExact(
                contents(potion(Material.POTION, PotionType.SWIFTNESS, 3)),
                List.of(new AssignmentItemAmount(Material.POTION, PotionType.HEALING, 3)),
                AssignmentDeliveryPlannerTest::potionType
        )).isEmpty();
    }

    @Test
    void partialDeliveryAdvancesProgressWithoutPretendingAssignmentCompleted() {
        ActiveAssignment assignment = assignment(
                7L, 2, 10, Set.of(Material.WHEAT), Set.of());
        ItemStack[] snapshot = contents(stack(Material.WHEAT, 3));

        AssignmentDeliveryPlanner.DeliveryPlan plan = AssignmentDeliveryPlanner.plan(
                snapshot, List.of(assignment), NOW, AssignmentDeliveryPlannerTest::potionType);

        assertThat(plan.progressChanges()).containsExactly(
                new AssignmentDeliveryPlanner.ProgressChange(
                        7L,
                        2,
                        5,
                        List.of(new AssignmentItemAmount(Material.WHEAT, null, 3))
                )
        );
        assertThat(plan.projectedAssignments().getFirst().progress()).isEqualTo(5);
        assertThat(plan.projectedAssignments().getFirst().complete()).isFalse();
    }

    @Test
    void fullSnapshotDriftRefusesApplicationWithoutMutatingLiveInventory() {
        ItemStack[] snapshot = contents(
                stack(Material.STONE, 4),
                stack(Material.DIAMOND, 1)
        );
        AssignmentDeliveryPlanner.DeliveryPlan plan = AssignmentDeliveryPlanner.plan(
                snapshot,
                List.of(assignment(1L, 0, 3, Set.of(Material.STONE), Set.of())),
                NOW,
                AssignmentDeliveryPlannerTest::potionType
        );
        ItemStack[] live = cloneContents(snapshot);
        live[1].setAmount(2);
        ItemStack[] before = cloneContents(live);

        AssignmentDeliveryPlanner.ApplicationResult result = plan.apply(live);

        assertThat(result.status()).isEqualTo(ApplicationStatus.INVENTORY_DRIFT);
        assertThat(result.applied()).isFalse();
        assertThatThrownBy(result::updatedContents)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("inventory drifted");
        assertContentsEqual(live, before);
    }

    @Test
    void exactRecoveryRequiresEveryRecordedVariantAndAmount() {
        ItemStack[] snapshot = contents(
                stack(Material.STONE, 2),
                stack(Material.STONE, 3),
                stack(Material.COBBLESTONE, 5)
        );

        AssignmentDeliveryPlanner.ExactDebitPlan exact = AssignmentDeliveryPlanner.planExact(
                snapshot,
                List.of(
                        new AssignmentItemAmount(Material.STONE, null, 1),
                        new AssignmentItemAmount(Material.COBBLESTONE, null, 4),
                        new AssignmentItemAmount(Material.STONE, null, 4)
                ),
                AssignmentDeliveryPlannerTest::potionType
        ).orElseThrow();

        assertThat(exact.debit()).containsExactly(
                new AssignmentItemAmount(Material.COBBLESTONE, null, 4),
                new AssignmentItemAmount(Material.STONE, null, 5)
        );
        assertThat(AssignmentDeliveryPlanner.planExact(
                snapshot,
                List.of(new AssignmentItemAmount(Material.STONE, null, 6)),
                AssignmentDeliveryPlannerTest::potionType
        )).isEmpty();
    }

    @Test
    void eligibilityPolicyIsAppliedToInitialAndRecoveryDebits() {
        ItemStack blocked = stack(Material.STONE, 4);
        ItemStack allowed = stack(Material.STONE, 2);
        ItemStack[] snapshot = contents(blocked, allowed);

        AssignmentDeliveryPlanner.DeliveryPlan initial = AssignmentDeliveryPlanner.plan(
                snapshot,
                List.of(assignment(1L, 0, 4, Set.of(Material.STONE), Set.of())),
                NOW,
                AssignmentDeliveryPlannerTest::potionType,
                stack -> stack.getAmount() != 4
        );

        assertThat(initial.debit()).containsExactly(
                new AssignmentItemAmount(Material.STONE, null, 2));
        assertThat(initial.projectedAssignments().getFirst().progress()).isEqualTo(2);
        assertThat(AssignmentDeliveryPlanner.planExact(
                snapshot,
                List.of(new AssignmentItemAmount(Material.STONE, null, 3)),
                AssignmentDeliveryPlannerTest::potionType,
                stack -> stack.getAmount() != 4
        )).isEmpty();
    }

    private static ActiveAssignment assignment(
            long id,
            int progress,
            int goal,
            Set<Material> materials,
            Set<PotionType> potions
    ) {
        return new ActiveAssignment(
                id,
                "delivery-" + id,
                TaskType.DELIVER_ITEM,
                "Deliver items",
                goal,
                progress,
                50,
                materials,
                Set.<EntityType>of(),
                Set.of(),
                Set.of(),
                potions,
                NOW.minusSeconds(60),
                NOW.plusSeconds(600),
                false
        );
    }

    private static ItemStack stack(Material material, int amount) {
        return new TestItemStack(material, null, amount);
    }

    private static ItemStack potion(Material material, PotionType potionType, int amount) {
        return new TestItemStack(material, potionType, amount);
    }

    private static PotionType potionType(ItemStack stack) {
        return stack instanceof TestItemStack test ? test.potionType : null;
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

    private static void assertContentsEqual(ItemStack[] actual, ItemStack[] expected) {
        assertThat(actual).hasSameSizeAs(expected);
        for (int slot = 0; slot < actual.length; slot++) {
            assertThat(actual[slot]).isEqualTo(expected[slot]);
        }
    }

    private static final class TestItemStack extends ItemStack {
        private final Material material;
        private final PotionType potionType;
        private int amount;

        private TestItemStack(Material material, PotionType potionType, int amount) {
            this.material = Objects.requireNonNull(material, "material");
            this.potionType = potionType;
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
            return new TestItemStack(material, potionType, amount);
        }

        @Override
        public boolean equals(Object other) {
            return this == other || other instanceof TestItemStack stack
                    && material == stack.material
                    && potionType == stack.potionType
                    && amount == stack.amount;
        }

        @Override
        public int hashCode() {
            return Objects.hash(material, potionType, amount);
        }
    }
}
