package ai.epic.guilds.api;

import java.util.List;
import java.util.Map;
import org.bukkit.Material;

public record GuildSnapshot(
        String id,
        String name,
        String memberTitle,
        Material displayMaterial,
        int maxLevel,
        Map<Integer, Integer> levelThresholds,
        List<String> kitIds,
        List<String> boostKeys,
        List<String> passivePerkKeys
) {
    public GuildSnapshot {
        levelThresholds = Map.copyOf(levelThresholds);
        kitIds = List.copyOf(kitIds);
        boostKeys = List.copyOf(boostKeys);
        passivePerkKeys = List.copyOf(passivePerkKeys);
    }
}
