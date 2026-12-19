package ai.epic.guilds.domain;

import java.util.Objects;
import org.bukkit.Material;
import org.bukkit.potion.PotionType;

/**
 * One exact item variant removed for assignment delivery. Non-potion items are
 * identified by material; potion items also retain their base potion type.
 */
public record AssignmentItemAmount(
        Material material,
        PotionType potionType,
        int amount
) {
    public AssignmentItemAmount {
        Objects.requireNonNull(material, "material");
        if (amount <= 0) {
            throw new IllegalArgumentException("amount must be positive");
        }
        if (potionType != null && !isPotionMaterial(material)) {
            throw new IllegalArgumentException("only potion items can have a potion type");
        }
    }

    public static boolean isPotionMaterial(Material material) {
        return material == Material.POTION
                || material == Material.SPLASH_POTION
                || material == Material.LINGERING_POTION;
    }
}
