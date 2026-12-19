package ai.epic.guilds.acceptance;

import ai.epic.guilds.api.GuildPotionStockKey;
import java.util.Locale;
import java.util.Map;
import org.bukkit.Material;
import org.bukkit.potion.PotionType;

/**
 * One Guild Shop stock key as the operator names it: {@code MATERIAL} for a material offer, or
 * {@code MATERIAL:POTION_TYPE} for a potion offer. {@link ShopStockFixture} and
 * {@link StockProbeDomain} both turn it into the pair of maps the public stock API takes.
 *
 * <p>Parsing checks only that the names exist. EpicAI Guilds silently drops its Shop currency and
 * any potion named without a type from a stock request, so such an item still answers {@code ok}
 * and changes nothing; the probe's delta rule is what catches that.
 *
 * @param material the stocked material
 * @param potion the potion key, or null for a material offer
 */
record StockItem(Material material, GuildPotionStockKey potion) {
    /**
     * Reads an operator's item name.
     *
     * @throws IllegalArgumentException with a reason fit to show the operator
     */
    static StockItem parse(String spec) {
        String[] parts = spec.toUpperCase(Locale.ROOT).split(":", 2);
        Material material = Material.getMaterial(parts[0]);
        if (material == null) {
            throw new IllegalArgumentException("unknown material: " + parts[0]);
        }
        if (parts.length == 1) {
            return new StockItem(material, null);
        }
        return new StockItem(material, new GuildPotionStockKey(material, PotionType.valueOf(parts[1])));
    }

    /** The name a probe result uses for a potion offer; a material's name is its own key. */
    static String potionKey(GuildPotionStockKey potion) {
        return potion.material().name() + ":" + potion.potionType().name();
    }

    String key() {
        return potion == null ? material.name() : potionKey(potion);
    }

    Map<Material, Integer> materials(int amount) {
        return potion == null ? Map.of(material, amount) : Map.of();
    }

    Map<GuildPotionStockKey, Integer> potions(int amount) {
        return potion == null ? Map.of() : Map.of(potion, amount);
    }
}
