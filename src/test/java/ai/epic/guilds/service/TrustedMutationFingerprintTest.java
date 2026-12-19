package ai.epic.guilds.service;

import static org.assertj.core.api.Assertions.assertThat;

import ai.epic.guilds.api.GuildAssignmentProgressRequest;
import ai.epic.guilds.api.GuildPotionStockKey;
import ai.epic.guilds.api.event.GuildShopStockChangeEvent;
import ai.epic.guilds.domain.TaskType;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Material;
import org.bukkit.entity.EntityType;
import org.bukkit.potion.PotionType;
import org.junit.jupiter.api.Test;

class TrustedMutationFingerprintTest {
    private static final UUID PLAYER = UUID.fromString(
            "0f6c2218-20d6-4cb0-b82a-8f47e31b7aa9");

    @Test
    void assignmentIntentIsOrderIndependentButAmountSensitive() {
        GuildAssignmentProgressRequest first = new GuildAssignmentProgressRequest(
                TaskType.KILL_MOB,
                null,
                EntityType.ZOMBIE,
                "minecraft:plains",
                Set.of("sharpness", "smite"),
                null,
                2
        );
        GuildAssignmentProgressRequest reordered = new GuildAssignmentProgressRequest(
                TaskType.KILL_MOB,
                null,
                EntityType.ZOMBIE,
                "MINECRAFT:PLAINS",
                Set.of("SMITE", "SHARPNESS"),
                null,
                2
        );
        GuildAssignmentProgressRequest changed = new GuildAssignmentProgressRequest(
                TaskType.KILL_MOB,
                null,
                EntityType.ZOMBIE,
                "minecraft:plains",
                Set.of("sharpness", "smite"),
                null,
                3
        );

        assertThat(TrustedMutationFingerprint.assignmentProgress(PLAYER, first))
                .isEqualTo(TrustedMutationFingerprint.assignmentProgress(PLAYER, reordered))
                .isNotEqualTo(TrustedMutationFingerprint.assignmentProgress(PLAYER, changed));
    }

    @Test
    void stockIntentCanonicalizesMapOrderAndPotionVariants() {
        Map<Material, Integer> firstMaterials = new LinkedHashMap<>();
        firstMaterials.put(Material.DIAMOND, 2);
        firstMaterials.put(Material.EMERALD, 4);
        Map<Material, Integer> reversedMaterials = new LinkedHashMap<>();
        reversedMaterials.put(Material.EMERALD, 4);
        reversedMaterials.put(Material.DIAMOND, 2);

        Map<GuildPotionStockKey, Integer> potions = Map.of(
                new GuildPotionStockKey(Material.POTION, PotionType.HEALING), 3);
        String first = TrustedMutationFingerprint.shopStock(
                GuildShopStockChangeEvent.Action.ADD,
                "Miner",
                firstMaterials,
                potions
        );
        String reordered = TrustedMutationFingerprint.shopStock(
                GuildShopStockChangeEvent.Action.ADD,
                "miner",
                reversedMaterials,
                potions
        );
        String changed = TrustedMutationFingerprint.shopStock(
                GuildShopStockChangeEvent.Action.REMOVE,
                "miner",
                reversedMaterials,
                potions
        );

        assertThat(first).isEqualTo(reordered).isNotEqualTo(changed);
        assertThat(first).hasSize(64);
    }

    @Test
    void sourceAndMutableCurrentStateAreNotPartOfCallerIntent() {
        assertThat(TrustedMutationFingerprint.guildXp("add", PLAYER, 25))
                .isEqualTo(TrustedMutationFingerprint.guildXp("ADD", PLAYER, 25))
                .isNotEqualTo(TrustedMutationFingerprint.guildXp("add", PLAYER, 26));
        assertThat(TrustedMutationFingerprint.membership("join", PLAYER, "Miner"))
                .isEqualTo(TrustedMutationFingerprint.membership("JOIN", PLAYER, "miner"))
                .isNotEqualTo(TrustedMutationFingerprint.membership("join", PLAYER, "Builder"));
        assertThat(TrustedMutationFingerprint.atomicBenefit("kit", PLAYER, "Starter"))
                .isEqualTo(TrustedMutationFingerprint.atomicBenefit("KIT", PLAYER, "starter"));
    }
}
