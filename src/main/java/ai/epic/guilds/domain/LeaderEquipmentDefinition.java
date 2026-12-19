package ai.epic.guilds.domain;

import org.bukkit.Color;
import org.bukkit.Material;

public record LeaderEquipmentDefinition(
        Material material,
        String name,
        boolean glint,
        Color color,
        LeaderEquipmentTrim trim
) {
    public LeaderEquipmentDefinition {
        if (material == null) {
            throw new IllegalArgumentException("leader equipment material cannot be null");
        }
        if (name == null) {
            name = "";
        }
    }

    public static LeaderEquipmentDefinition simple(Material material) {
        return new LeaderEquipmentDefinition(material, "", false, null, null);
    }
}
