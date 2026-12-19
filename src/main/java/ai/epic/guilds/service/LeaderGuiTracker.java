package ai.epic.guilds.service;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

final class LeaderGuiTracker {
    private final Map<String, Map<UUID, Integer>> guildGuiViewers = new HashMap<>();

    boolean trackOpen(Player player, String guildId) {
        return player != null && trackOpen(player.getUniqueId(), guildId);
    }

    boolean trackOpen(UUID playerUuid, String guildId) {
        if (playerUuid == null || guildId == null || guildId.isBlank()) {
            return false;
        }
        Map<UUID, Integer> viewers = guildGuiViewers
                .computeIfAbsent(guildId.toLowerCase(java.util.Locale.ROOT), ignored -> new HashMap<>());
        boolean firstViewer = viewers.isEmpty();
        viewers.merge(playerUuid, 1, Integer::sum);
        return firstViewer;
    }

    boolean trackClosed(Player player, String guildId) {
        return player != null && trackClosed(player.getUniqueId(), guildId);
    }

    boolean trackClosed(UUID playerUuid, String guildId) {
        if (playerUuid == null || guildId == null || guildId.isBlank()) {
            return false;
        }
        String normalizedGuildId = guildId.toLowerCase(java.util.Locale.ROOT);
        Map<UUID, Integer> viewers = guildGuiViewers.get(normalizedGuildId);
        if (viewers == null) {
            return false;
        }
        int count = viewers.getOrDefault(playerUuid, 0) - 1;
        if (count > 0) {
            viewers.put(playerUuid, count);
        } else {
            viewers.remove(playerUuid);
        }
        if (viewers.isEmpty()) {
            guildGuiViewers.remove(normalizedGuildId);
            return true;
        }
        return false;
    }

    Set<String> clearViewer(Player player) {
        return player == null ? Set.of() : clearViewer(player.getUniqueId());
    }

    Set<String> clearViewer(UUID playerUuid) {
        if (playerUuid == null) {
            return Set.of();
        }
        Set<String> resumedGuilds = new HashSet<>();
        guildGuiViewers.forEach((guildId, viewers) -> {
            viewers.remove(playerUuid);
            if (viewers.isEmpty()) {
                resumedGuilds.add(guildId);
            }
        });
        resumedGuilds.forEach(guildGuiViewers::remove);
        return Set.copyOf(resumedGuilds);
    }

    void clearAll() {
        guildGuiViewers.clear();
    }

    boolean hasActiveViewers(String guildId) {
        if (guildId == null || guildId.isBlank()) {
            return false;
        }
        String normalizedGuildId = guildId.toLowerCase(java.util.Locale.ROOT);
        Map<UUID, Integer> viewers = guildGuiViewers.get(normalizedGuildId);
        if (viewers == null || viewers.isEmpty()) {
            return false;
        }
        viewers.entrySet().removeIf(entry -> Bukkit.getPlayer(entry.getKey()) == null || entry.getValue() <= 0);
        if (viewers.isEmpty()) {
            guildGuiViewers.remove(normalizedGuildId);
            return false;
        }
        return true;
    }
}
