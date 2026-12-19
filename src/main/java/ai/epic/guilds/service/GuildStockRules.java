package ai.epic.guilds.service;

import ai.epic.guilds.domain.GuildDefinition;
import ai.epic.guilds.domain.TaskType;
import java.util.LinkedHashSet;
import java.util.Set;
import org.bukkit.Material;

final class GuildStockRules {
    private GuildStockRules() {
    }

    static Set<Material> stockableMaterials(GuildDefinition guild, Material currency) {
        Set<Material> materials = new LinkedHashSet<>();
        guild.joinRequirements().stream()
                .flatMap(requirement -> requirement.materials().stream())
                .filter(material -> !isCurrencyStock(material, currency))
                .forEach(materials::add);
        guild.tasks().stream()
                .filter(task -> task.type() == TaskType.DELIVER_ITEM)
                .flatMap(task -> task.materials().stream())
                .filter(material -> !isCurrencyStock(material, currency))
                .filter(material -> !isPotionMaterial(material))
                .forEach(materials::add);
        return materials;
    }

    private static boolean isCurrencyStock(Material material, Material currency) {
        return material == currency
                || currency == Material.DIAMOND && material == Material.DIAMOND_BLOCK;
    }

    private static boolean isPotionMaterial(Material material) {
        return material == Material.POTION
                || material == Material.SPLASH_POTION
                || material == Material.LINGERING_POTION;
    }
}
