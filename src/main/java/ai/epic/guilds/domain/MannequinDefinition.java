package ai.epic.guilds.domain;

import java.util.Map;
import net.kyori.adventure.key.Key;
import org.bukkit.profile.PlayerTextures;

public record MannequinDefinition(
        String name,
        String description,
        String profileName,
        Key skinTexture,
        PlayerTextures.SkinModel skinModel,
        LeaderCustomSkin customSkin,
        Map<String, LeaderEquipmentDefinition> equipment
) {
    public MannequinDefinition {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("leader name cannot be blank");
        }
        if (description == null) {
            description = "";
        }
        if (profileName == null) {
            profileName = "";
        }
        if (skinModel == null) {
            skinModel = PlayerTextures.SkinModel.CLASSIC;
        }
        equipment = Map.copyOf(equipment);
    }
}
