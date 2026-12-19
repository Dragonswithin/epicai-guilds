package ai.epic.guilds.service;

import ai.epic.guilds.domain.ActiveAssignment;
import ai.epic.guilds.domain.AssignmentItemAmount;
import ai.epic.guilds.domain.AssignmentBonusCalculator;
import ai.epic.guilds.domain.AssignmentStreak;
import ai.epic.guilds.domain.GuildCatalog;
import ai.epic.guilds.domain.GuildDefinition;
import ai.epic.guilds.domain.PlayerGuildState;
import ai.epic.guilds.storage.AssignmentTurnInMutation;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/** Immutable service-side proposal that becomes authoritative only after commit. */
public record AssignmentTurnInPreparation(
        AssignmentTurnInMutation mutation,
        AssignmentDeliveryPlanner.DeliveryPlan deliveryPlan,
        List<ActiveAssignment> completedAssignments,
        AssignmentStreak resultingStreak,
        int taskXp,
        int completionBonus,
        int streakBonus,
        int totalXp
) {
    public AssignmentTurnInPreparation {
        Objects.requireNonNull(mutation, "mutation");
        Objects.requireNonNull(deliveryPlan, "deliveryPlan");
        Objects.requireNonNull(resultingStreak, "resultingStreak");
        completedAssignments = completedAssignments == null ? List.of() : List.copyOf(completedAssignments);
        if (taskXp < 0 || completionBonus < 0 || streakBonus < 0 || totalXp < 0) {
            throw new IllegalArgumentException("turn-in preview values cannot be negative");
        }
        if (Math.addExact(Math.addExact(taskXp, completionBonus), streakBonus) != totalXp) {
            throw new IllegalArgumentException("turn-in preview xp components do not equal totalXp");
        }
    }

    public static AssignmentTurnInPreparation prepare(
            UUID operationId,
            PlayerGuildState state,
            GuildDefinition guild,
            GuildCatalog catalog,
            List<ActiveAssignment> assignments,
            AssignmentStreak streak,
            AssignmentDeliveryPlanner.DeliveryPlan deliveryPlan,
            List<AssignmentItemAmount> stockCredit,
            Instant occurredAt,
            LocalDate completionDate
    ) {
        Objects.requireNonNull(operationId, "operationId");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(guild, "guild");
        Objects.requireNonNull(catalog, "catalog");
        Objects.requireNonNull(assignments, "assignments");
        Objects.requireNonNull(streak, "streak");
        Objects.requireNonNull(deliveryPlan, "deliveryPlan");
        stockCredit = stockCredit == null ? List.of() : List.copyOf(stockCredit);
        Objects.requireNonNull(occurredAt, "occurredAt");
        Objects.requireNonNull(completionDate, "completionDate");
        if (!state.hasGuild() || !state.guildId().equals(guild.id())) {
            throw new IllegalArgumentException("player state must match the proposed guild turn-in");
        }
        List<ActiveAssignment> projected = deliveryPlan.projectedAssignments();
        if (projected.size() != assignments.size()) {
            throw new IllegalArgumentException("delivery projection must preserve the complete assignment set");
        }
        for (int index = 0; index < assignments.size(); index++) {
            if (assignments.get(index).id() != projected.get(index).id()) {
                throw new IllegalArgumentException("delivery projection changed assignment identity or order");
            }
        }

        List<ActiveAssignment> completed = projected.stream()
                .filter(assignment -> !assignment.turnedIn())
                .filter(ActiveAssignment::complete)
                .filter(assignment -> !assignment.expired(occurredAt))
                .toList();
        int taskXp = completed.stream()
                .map(ActiveAssignment::xp)
                .reduce(0, Math::addExact);
        int alreadyTurnedIn = (int) projected.stream().filter(ActiveAssignment::turnedIn).count();
        int completionBonus = AssignmentBonusCalculator.completionBonus(
                catalog.assignmentCompletionBonusXp(), alreadyTurnedIn, completed.size());
        Set<Long> completedIds = completed.stream().map(ActiveAssignment::id).collect(Collectors.toSet());
        boolean fullSetCompleted = projected.size() >= catalog.assignmentCount()
                && projected.stream().noneMatch(assignment -> assignment.expired(occurredAt))
                && projected.stream().allMatch(assignment ->
                        assignment.turnedIn() || completedIds.contains(assignment.id()));
        AssignmentStreak resultingStreak = fullSetCompleted
                ? streak.advance(completionDate, catalog.assignmentStreakMaxDays(), occurredAt)
                : streak;
        int streakBonus = fullSetCompleted
                ? AssignmentBonusCalculator.streakBonus(
                        taskXp,
                        completionBonus,
                        resultingStreak.streakDays(),
                        catalog.assignmentStreakBonusPercentPerDay()
                )
                : 0;
        int totalXp = Math.addExact(Math.addExact(taskXp, completionBonus), streakBonus);

        AssignmentTurnInMutation mutation = new AssignmentTurnInMutation(
                operationId,
                state.playerUuid(),
                guild.id(),
                occurredAt,
                completionDate,
                assignments.stream()
                        .map(AssignmentTurnInMutation.AssignmentExpectation::new)
                        .toList(),
                deliveryPlan.progressChanges().stream()
                        .map(progress -> new AssignmentTurnInMutation.DeliveryProgress(
                                progress.assignmentId(),
                                progress.expectedProgress(),
                                progress.newProgress(),
                                progress.debit()
                        ))
                        .toList(),
                stockCredit,
                catalog.assignmentCount(),
                catalog.assignmentCompletionBonusXp(),
                catalog.assignmentStreakMaxDays(),
                catalog.assignmentStreakBonusPercentPerDay(),
                guild.levelThresholds(),
                occurredAt
        );
        return new AssignmentTurnInPreparation(
                mutation,
                deliveryPlan,
                completed,
                resultingStreak,
                taskXp,
                completionBonus,
                streakBonus,
                totalXp
        );
    }

    public boolean hasWork() {
        return deliveryPlan.hasDebit() || !completedAssignments.isEmpty();
    }

    public int deliveredItems() {
        return deliveryPlan.debit().stream().mapToInt(item -> item.amount()).sum();
    }
}
