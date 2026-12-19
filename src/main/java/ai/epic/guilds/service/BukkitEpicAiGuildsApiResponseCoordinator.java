package ai.epic.guilds.service;

import ai.epic.guilds.api.GuildApiResponse;
import ai.epic.guilds.api.GuildApiResult;
import ai.epic.guilds.api.GuildAssignmentSnapshot;
import ai.epic.guilds.api.GuildLeaderSnapshot;
import ai.epic.guilds.api.GuildMemberSnapshot;
import ai.epic.guilds.api.GuildPotionStockKey;
import ai.epic.guilds.api.GuildShopStockSnapshot;
import ai.epic.guilds.api.GuildSnapshot;
import ai.epic.guilds.domain.ActiveAssignment;
import ai.epic.guilds.domain.BuffType;
import ai.epic.guilds.domain.GuildDefinition;
import ai.epic.guilds.domain.ItemAmount;
import ai.epic.guilds.domain.LeaderRecord;
import ai.epic.guilds.domain.PotionStockEntry;
import ai.epic.guilds.domain.PlayerGuildState;
import ai.epic.guilds.service.GuildService.TrustedResult;
import ai.epic.guilds.service.GuildService.TrustedShopStock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;

final class BukkitEpicAiGuildsApiResponseCoordinator {
    GuildSnapshot snapshot(GuildDefinition guild) {
        List<String> boostKeys = guild.buffs().stream()
                .filter(buff -> buff.type() == BuffType.POTION)
                .map(buff -> buff.key())
                .distinct()
                .toList();
        List<String> passivePerkKeys = guild.buffs().stream()
                .filter(buff -> buff.type() == BuffType.EVENT)
                .map(buff -> buff.key())
                .distinct()
                .toList();
        return new GuildSnapshot(
                guild.id(),
                guild.name(),
                guild.memberTitle(),
                guild.displayMaterial(),
                guild.maxLevel(),
                guild.levelThresholds(),
                guild.kits().keySet().stream().sorted().toList(),
                boostKeys,
                passivePerkKeys
        );
    }

    GuildMemberSnapshot snapshot(PlayerGuildState state) {
        return new GuildMemberSnapshot(
                state.playerUuid(),
                state.playerName(),
                state.guildId(),
                state.xp(),
                state.level(),
                state.joinedAt(),
                state.updatedAt(),
                state.lastSwitchAt()
        );
    }

    GuildAssignmentSnapshot snapshot(ActiveAssignment assignment) {
        return new GuildAssignmentSnapshot(
                assignment.id(),
                assignment.taskId(),
                assignment.type(),
                assignment.description(),
                assignment.goal(),
                assignment.progress(),
                assignment.xp(),
                assignment.materials(),
                assignment.entities(),
                assignment.biomes(),
                assignment.enchantments(),
                assignment.potions(),
                assignment.issuedAt(),
                assignment.expiresAt(),
                assignment.complete(),
                assignment.turnedIn()
        );
    }

    GuildShopStockSnapshot snapshot(String guildId, TrustedShopStock stock) {
        Map<GuildPotionStockKey, Integer> potions = new LinkedHashMap<>();
        for (PotionStockEntry entry : stock.potions()) {
            potions.put(new GuildPotionStockKey(entry.material(), entry.potionType()), entry.amount());
        }
        return new GuildShopStockSnapshot(guildId, stock.materials(), potions);
    }

    GuildLeaderSnapshot snapshot(LeaderRecord record) {
        World world = Bukkit.getWorld(record.worldName());
        Location anchor = new Location(world, record.x(), record.y(), record.z(), record.yaw(), record.pitch());
        return new GuildLeaderSnapshot(
                record.id(),
                record.guildId(),
                record.worldName(),
                record.worldKey(),
                anchor,
                GuildLeaderSnapshot.runtimeOwnerKey(record.id()),
                record.epicAiAgentId(),
                record.entityUuid(),
                record.createdAt()
        );
    }

    GuildApiResponse<GuildMemberSnapshot> mapMemberResult(TrustedResult<PlayerGuildState> result) {
        if (!result.success()) {
            return GuildApiResponse.fail(result.code(), result.message());
        }
        return GuildApiResponse.ok(result.code(), result.message(), snapshot(result.value()));
    }

    GuildApiResponse<java.util.Collection<GuildAssignmentSnapshot>> mapAssignmentsResult(TrustedResult<List<ActiveAssignment>> result) {
        if (!result.success()) {
            return GuildApiResponse.fail(result.code(), result.message());
        }
        return GuildApiResponse.ok(result.code(), result.message(), result.value().stream().map(this::snapshot).toList());
    }

    GuildApiResponse<GuildShopStockSnapshot> mapStockResult(String guildId, TrustedResult<TrustedShopStock> result) {
        if (!result.success()) {
            return GuildApiResponse.fail(result.code(), result.message());
        }
        return GuildApiResponse.ok(result.code(), result.message(), snapshot(guildId, result.value()));
    }

    GuildApiResponse<GuildApiResult> mapResult(TrustedResult<?> result) {
        GuildApiResult apiResult = result.success()
                ? GuildApiResult.ok(result.code(), result.message())
                : GuildApiResult.fail(result.code(), result.message());
        return new GuildApiResponse<>(apiResult, apiResult);
    }

    Map<Material, Integer> positiveMaterialMap(Map<Material, Integer> values) {
        Map<Material, Integer> result = new LinkedHashMap<>();
        if (values == null) {
            return result;
        }
        values.forEach((material, amount) -> {
            if (material != null && amount != null && amount > 0) {
                result.put(material, amount);
            }
        });
        return result;
    }

    Map<GuildPotionStockKey, Integer> positivePotionMap(Map<GuildPotionStockKey, Integer> values) {
        Map<GuildPotionStockKey, Integer> result = new LinkedHashMap<>();
        if (values == null) {
            return result;
        }
        values.forEach((key, amount) -> {
            if (key != null && amount != null && amount > 0) {
                result.put(key, amount);
            }
        });
        return result;
    }

    List<ItemAmount> itemAmounts(Map<Material, Integer> values) {
        List<ItemAmount> result = new ArrayList<>();
        values.forEach((material, amount) -> result.add(new ItemAmount(material, amount)));
        return result;
    }

    List<PotionStockEntry> potionEntries(Map<GuildPotionStockKey, Integer> values) {
        List<PotionStockEntry> result = new ArrayList<>();
        values.forEach((key, amount) -> result.add(new PotionStockEntry(key.material(), key.potionType(), amount)));
        return result;
    }
}
