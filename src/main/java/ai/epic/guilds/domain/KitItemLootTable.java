package ai.epic.guilds.domain;

import java.util.List;
import org.bukkit.Material;

public enum KitItemLootTable {
    FISHING_TREASURE(
            "fishing treasure",
            List.of(
                    Material.NAME_TAG,
                    Material.SADDLE,
                    Material.BOW,
                    Material.FISHING_ROD,
                    Material.BOOK,
                    Material.NAUTILUS_SHELL
            )
    ),
    ENCHANTED_BOOK(
            "enchanted book",
            List.of(Material.ENCHANTED_BOOK)
    ),
    BUILDER_RELIC_BLOCK(
            "builder relic block",
            // Weighted toward premium architectural blocks; impossible survival blocks stay rare.
            List.of(
                    Material.QUARTZ_BLOCK,
                    Material.QUARTZ_BLOCK,
                    Material.QUARTZ_BLOCK,
                    Material.QUARTZ_BLOCK,
                    Material.SEA_LANTERN,
                    Material.SEA_LANTERN,
                    Material.SEA_LANTERN,
                    Material.SEA_LANTERN,
                    Material.END_STONE_BRICKS,
                    Material.END_STONE_BRICKS,
                    Material.END_STONE_BRICKS,
                    Material.END_STONE_BRICKS,
                    Material.PURPUR_BLOCK,
                    Material.PURPUR_BLOCK,
                    Material.PURPUR_BLOCK,
                    Material.PURPUR_BLOCK,
                    Material.RESIN_BRICKS,
                    Material.RESIN_BRICKS,
                    Material.RESIN_BRICKS,
                    Material.RESIN_BRICKS,
                    Material.CHISELED_TUFF_BRICKS,
                    Material.CHISELED_TUFF_BRICKS,
                    Material.CHISELED_TUFF_BRICKS,
                    Material.POLISHED_TUFF,
                    Material.POLISHED_TUFF,
                    Material.POLISHED_TUFF,
                    Material.CHISELED_DEEPSLATE,
                    Material.CHISELED_DEEPSLATE,
                    Material.CHISELED_DEEPSLATE,
                    Material.COPPER_GRATE,
                    Material.COPPER_GRATE,
                    Material.COPPER_GRATE,
                    Material.WAXED_CUT_COPPER,
                    Material.WAXED_CUT_COPPER,
                    Material.WAXED_CUT_COPPER,
                    Material.AMETHYST_BLOCK,
                    Material.AMETHYST_BLOCK,
                    Material.AMETHYST_BLOCK,
                    Material.GILDED_BLACKSTONE,
                    Material.GILDED_BLACKSTONE,
                    Material.CRYING_OBSIDIAN,
                    Material.CRYING_OBSIDIAN,
                    Material.REINFORCED_DEEPSLATE,
                    Material.END_PORTAL_FRAME
            )
    ),
    TRIAL_CHAMBER_REWARD(
            "trial chamber reward",
            // Duplicates intentionally weight common vault-style rewards above rare cosmetics.
            List.of(
                    Material.EMERALD,
                    Material.EMERALD,
                    Material.EMERALD,
                    Material.WIND_CHARGE,
                    Material.WIND_CHARGE,
                    Material.WIND_CHARGE,
                    Material.IRON_INGOT,
                    Material.IRON_INGOT,
                    Material.HONEY_BOTTLE,
                    Material.HONEY_BOTTLE,
                    Material.OMINOUS_BOTTLE,
                    Material.SHIELD,
                    Material.GOLDEN_APPLE,
                    Material.DIAMOND,
                    Material.GOLDEN_CARROT,
                    Material.BOOK,
                    Material.BOLT_ARMOR_TRIM_SMITHING_TEMPLATE,
                    Material.MUSIC_DISC_PRECIPICE,
                    Material.GUSTER_BANNER_PATTERN
            )
    ),
    OMINOUS_TRIAL_CHAMBER_REWARD(
            "ominous trial chamber reward",
            // Ominous rewards stay weighted toward consumables; the heavy core remains rare.
            List.of(
                    Material.EMERALD,
                    Material.EMERALD,
                    Material.EMERALD,
                    Material.EMERALD,
                    Material.WIND_CHARGE,
                    Material.WIND_CHARGE,
                    Material.WIND_CHARGE,
                    Material.WIND_CHARGE,
                    Material.DIAMOND,
                    Material.DIAMOND,
                    Material.OMINOUS_BOTTLE,
                    Material.EMERALD_BLOCK,
                    Material.IRON_BLOCK,
                    Material.GOLDEN_APPLE,
                    Material.BOOK,
                    Material.BOOK,
                    Material.FLOW_ARMOR_TRIM_SMITHING_TEMPLATE,
                    Material.FLOW_BANNER_PATTERN,
                    Material.ENCHANTED_GOLDEN_APPLE,
                    Material.MUSIC_DISC_CREATOR,
                    Material.HEAVY_CORE
            )
    );

    private final String displayName;
    private final List<Material> materials;

    KitItemLootTable(String displayName, List<Material> materials) {
        this.displayName = displayName;
        this.materials = List.copyOf(materials);
    }

    public String displayName() {
        return displayName;
    }

    public List<Material> materials() {
        return materials;
    }
}
