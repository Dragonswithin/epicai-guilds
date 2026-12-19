package ai.epic.guilds.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ai.epic.guilds.domain.TaskType;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Material;
import org.bukkit.entity.EntityType;
import org.bukkit.potion.PotionType;
import org.junit.jupiter.api.Test;
import org.bukkit.Location;

class GuildApiDtoTest {
    @Test
    void guildSnapshotCopiesMutableInputs() {
        Map<Integer, Integer> thresholds = new HashMap<>();
        thresholds.put(1, 0);
        List<String> kitIds = new ArrayList<>(List.of("starter"));

        GuildSnapshot snapshot = new GuildSnapshot(
                "miner",
                "Mining",
                "Miner",
                Material.DIAMOND_PICKAXE,
                5,
                thresholds,
                kitIds,
                List.of("haste"),
                List.of("relic_mining")
        );

        thresholds.put(2, 100);
        kitIds.add("shaft");

        assertThat(snapshot.levelThresholds()).containsExactly(Map.entry(1, 0));
        assertThat(snapshot.kitIds()).containsExactly("starter");
        assertThatThrownBy(() -> snapshot.kitIds().add("blocked")).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void assignmentSnapshotCopiesMutableSets() {
        Set<Material> materials = new java.util.HashSet<>(Set.of(Material.STONE));

        GuildAssignmentSnapshot snapshot = new GuildAssignmentSnapshot(
                1L,
                "stone",
                TaskType.BREAK_BLOCK,
                "Mine stone",
                10,
                5,
                20,
                materials,
                Set.of(EntityType.ZOMBIE),
                Set.of("PLAINS"),
                Set.of("EFFICIENCY"),
                Set.of(PotionType.SWIFTNESS),
                Instant.parse("2026-06-13T00:00:00Z"),
                Instant.parse("2026-06-14T00:00:00Z"),
                false,
                false
        );

        materials.add(Material.DIRT);

        assertThat(snapshot.materials()).containsExactly(Material.STONE);
        assertThatThrownBy(() -> snapshot.materials().add(Material.DEEPSLATE)).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void memberSnapshotExposesGuildPresence() {
        GuildMemberSnapshot snapshot = new GuildMemberSnapshot(
                UUID.randomUUID(),
                "Sam",
                "miner",
                120,
                2,
                Instant.parse("2026-06-13T00:00:00Z"),
                Instant.parse("2026-06-13T01:00:00Z"),
                null
        );

        assertThat(snapshot.hasGuild()).isTrue();
        assertThat(snapshot.guild()).contains("miner");
    }

    @Test
    void leaderSnapshotExposesStableRuntimeOwnershipAndReplaceableBindings() {
        UUID agentId = UUID.randomUUID();
        UUID entityId = UUID.randomUUID();
        GuildLeaderSnapshot snapshot = new GuildLeaderSnapshot(
                42L,
                "miner",
                "world",
                "minecraft:overworld",
                new Location(null, 1D, 64D, 1D),
                GuildLeaderSnapshot.runtimeOwnerKey(42L),
                agentId,
                entityId,
                Instant.EPOCH
        );

        assertThat(snapshot.runtimeOwnerKey()).isEqualTo("epicai-guilds:guild-leader/42");
        assertThat(snapshot.epicAiAgentId()).isEqualTo(agentId);
        assertThat(snapshot.entityUuid()).isEqualTo(entityId);
    }
}
