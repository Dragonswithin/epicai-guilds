package ai.epic.guilds.service;

import ai.epic.guilds.api.GuildAssignmentProgressRequest;
import ai.epic.guilds.api.GuildPotionStockKey;
import ai.epic.guilds.api.event.GuildShopStockChangeEvent;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.bukkit.Material;

final class TrustedMutationFingerprint {
    private TrustedMutationFingerprint() {
    }

    static String membership(String action, UUID playerUuid, String targetGuildId) {
        return digest(
                "membership",
                normalized(action),
                uuid(playerUuid),
                normalized(targetGuildId)
        );
    }

    static String guildXp(
            String action,
            UUID playerUuid,
            int value
    ) {
        return digest(
                "guild-xp",
                normalized(action),
                uuid(playerUuid),
                Integer.toString(value)
        );
    }

    static String assignmentSet(String action, UUID playerUuid) {
        return digest("assignment-set", normalized(action), uuid(playerUuid));
    }

    static String assignmentProgress(
            UUID playerUuid,
            GuildAssignmentProgressRequest request
    ) {
        if (request == null) {
            return digest("assignment-progress", uuid(playerUuid), "null");
        }
        return assignmentProgress(
                playerUuid,
                request.type(),
                request.material(),
                request.entityType(),
                request.biome(),
                request.enchantments(),
                request.potionType(),
                request.amount()
        );
    }

    static String assignmentProgress(
            UUID playerUuid,
            ai.epic.guilds.domain.TaskType type,
            Material material,
            org.bukkit.entity.EntityType entityType,
            String biome,
            java.util.Set<String> enchantments,
            org.bukkit.potion.PotionType potionType,
            int amount
    ) {
        return digest(
                "assignment-progress",
                uuid(playerUuid),
                type == null ? "" : type.name(),
                material == null ? "" : material.name(),
                entityType == null ? "" : entityType.name(),
                normalized(biome),
                (enchantments == null ? java.util.Set.<String>of() : enchantments).stream()
                        .map(TrustedMutationFingerprint::normalized)
                        .sorted()
                        .collect(Collectors.joining(",")),
                potionType == null ? "" : potionType.name(),
                Integer.toString(amount)
        );
    }

    static String atomicBenefit(
            String kind,
            UUID playerUuid,
            String subject
    ) {
        return digest("atomic-benefit", normalized(kind), uuid(playerUuid), normalized(subject));
    }

    static String shopStock(
            GuildShopStockChangeEvent.Action action,
            String guildId,
            Map<Material, Integer> materials,
            Map<GuildPotionStockKey, Integer> potions
    ) {
        String materialIntent = materials.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .map(entry -> entry.getKey().name() + "=" + entry.getValue())
                .collect(Collectors.joining(","));
        String potionIntent = potions.entrySet().stream()
                .sorted((left, right) -> {
                    int materialOrder = left.getKey().material().compareTo(right.getKey().material());
                    return materialOrder != 0
                            ? materialOrder
                            : left.getKey().potionType().compareTo(right.getKey().potionType());
                })
                .map(entry -> entry.getKey().material().name()
                        + ":" + entry.getKey().potionType().name()
                        + "=" + entry.getValue())
                .collect(Collectors.joining(","));
        return digest(
                "shop-stock",
                action == null ? "" : action.name(),
                normalized(guildId),
                materialIntent,
                potionIntent
        );
    }

    private static String digest(String... values) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (String value : values) {
                byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
                digest.update((byte) (bytes.length >>> 24));
                digest.update((byte) (bytes.length >>> 16));
                digest.update((byte) (bytes.length >>> 8));
                digest.update((byte) bytes.length);
                digest.update(bytes);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is unavailable", ex);
        }
    }

    private static String normalized(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }

    private static String uuid(UUID value) {
        return value == null ? "" : value.toString();
    }
}
