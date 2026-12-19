package ai.epic.guilds.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ai.epic.guilds.domain.ActiveAssignment;
import ai.epic.guilds.domain.AssignmentStreak;
import ai.epic.guilds.domain.GuildCatalog;
import ai.epic.guilds.domain.GuildDefinition;
import ai.epic.guilds.domain.MannequinDefinition;
import ai.epic.guilds.domain.PlayerGuildState;
import ai.epic.guilds.domain.TaskType;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Material;
import org.bukkit.entity.EntityType;
import org.bukkit.inventory.ItemStack;
import org.bukkit.profile.PlayerTextures;
import org.bukkit.potion.PotionType;
import org.junit.jupiter.api.Test;

/**
 * Covers Assignment turn-in preparation: the previewed completion and streak award equal what the
 * mutation stores, and task XP overflow is refused before any inventory boundary.
 */
class AssignmentTurnInPreparationTest {
    private static final Instant NOW = Instant.parse("2026-07-13T23:30:00Z");

    @Test
    void previewsTheSameCompletionAndStreakAwardStoredByTheMutation() {
        UUID playerId = UUID.randomUUID();
        ActiveAssignment completed = new ActiveAssignment(
                9L,
                "mine-stone",
                TaskType.BREAK_BLOCK,
                "Mine stone",
                10,
                10,
                50,
                Set.of(Material.STONE),
                Set.<EntityType>of(),
                Set.of(),
                Set.of(),
                Set.<PotionType>of(),
                NOW.minusSeconds(60),
                NOW.plusSeconds(600),
                false
        );
        GuildDefinition guild = guild();
        GuildCatalog catalog = catalog(guild);
        AssignmentDeliveryPlanner.DeliveryPlan delivery = AssignmentDeliveryPlanner.plan(
                new ItemStack[0], List.of(completed), NOW, ignored -> null);

        AssignmentTurnInPreparation preparation = AssignmentTurnInPreparation.prepare(
                UUID.randomUUID(),
                new PlayerGuildState(playerId, "Sam", "miner", 0, 1, NOW, NOW, null),
                guild,
                catalog,
                List.of(completed),
                AssignmentStreak.empty(playerId, "miner", NOW),
                delivery,
                List.of(),
                NOW,
                LocalDate.of(2026, 7, 13)
        );

        assertThat(preparation.completedAssignments()).containsExactly(completed);
        assertThat(preparation.taskXp()).isEqualTo(50);
        assertThat(preparation.completionBonus()).isEqualTo(10);
        assertThat(preparation.streakBonus()).isEqualTo(6);
        assertThat(preparation.totalXp()).isEqualTo(66);
        assertThat(preparation.resultingStreak().streakDays()).isEqualTo(1);
        assertThat(preparation.mutation().expectedAssignments()).hasSize(1);
        assertThat(preparation.mutation().hasInventoryDebit()).isFalse();
    }

    @Test
    void rejectsTaskXpOverflowBeforeAnyInventoryBoundary() {
        UUID playerId = UUID.randomUUID();
        ActiveAssignment first = completedAssignment(9L, Integer.MAX_VALUE);
        ActiveAssignment second = completedAssignment(10L, 1);
        GuildDefinition guild = guild();
        GuildCatalog catalog = catalog(guild);
        AssignmentDeliveryPlanner.DeliveryPlan delivery = AssignmentDeliveryPlanner.plan(
                new ItemStack[0], List.of(first, second), NOW, ignored -> null);

        assertThatThrownBy(() -> AssignmentTurnInPreparation.prepare(
                UUID.randomUUID(),
                new PlayerGuildState(playerId, "Sam", "miner", 0, 1, NOW, NOW, null),
                guild,
                catalog,
                List.of(first, second),
                AssignmentStreak.empty(playerId, "miner", NOW),
                delivery,
                List.of(),
                NOW,
                LocalDate.of(2026, 7, 13)
        )).isInstanceOf(ArithmeticException.class);
    }

    private static ActiveAssignment completedAssignment(long id, int xp) {
        return new ActiveAssignment(
                id,
                "mine-stone-" + id,
                TaskType.BREAK_BLOCK,
                "Mine stone",
                1,
                1,
                xp,
                Set.of(Material.STONE),
                Set.<EntityType>of(),
                Set.of(),
                Set.of(),
                Set.<PotionType>of(),
                NOW.minusSeconds(60),
                NOW.plusSeconds(600),
                false
        );
    }

    private static GuildDefinition guild() {
        return new GuildDefinition(
                "miner",
                "Mining",
                "Miner",
                Material.IRON_PICKAXE,
                Map.of(1, 0, 2, 100),
                List.of(),
                List.of(),
                List.of(),
                Map.of(),
                java.util.Set.of(),
                java.util.Set.of(),
                List.of(),
                new MannequinDefinition(
                        "Leader", "", "", null, PlayerTextures.SkinModel.CLASSIC, null, Map.of())
        );
    }

    private static GuildCatalog catalog(GuildDefinition guild) {
        return new GuildCatalog(
                Map.of(guild.id(), guild),
                1,
                Duration.ofHours(24),
                4.5D,
                Duration.ofSeconds(30),
                true,
                true,
                Duration.ofSeconds(5),
                List.of(10),
                5,
                10D,
                Material.DIAMOND
        );
    }
}
