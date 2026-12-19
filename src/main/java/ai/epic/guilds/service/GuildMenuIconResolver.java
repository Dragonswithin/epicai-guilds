package ai.epic.guilds.service;

import java.util.Locale;
import org.bukkit.Material;

final class GuildMenuIconResolver {
    private GuildMenuIconResolver() {
    }

    static Material boostIcon(String key) {
        return switch (normalize(key)) {
            case "absorption" -> Material.GOLDEN_APPLE;
            case "breath_of_the_nautilus", "water_breathing" -> Material.NAUTILUS_SHELL;
            case "dolphins_grace" -> Material.TROPICAL_FISH;
            case "fire_resistance" -> Material.MAGMA_CREAM;
            case "haste" -> Material.GOLDEN_PICKAXE;
            case "jump_boost" -> Material.RABBIT_FOOT;
            case "luck" -> Material.FISHING_ROD;
            case "night_vision" -> Material.SPYGLASS;
            case "regeneration" -> Material.GLISTERING_MELON_SLICE;
            case "resistance" -> Material.SHIELD;
            case "saturation" -> Material.GOLDEN_CARROT;
            case "slow_falling" -> Material.FEATHER;
            case "speed" -> Material.SUGAR;
            case "strength" -> Material.IRON_SWORD;
            default -> Material.POTION;
        };
    }

    static Material passivePerkIcon(String key) {
        return switch (normalize(key)) {
            case "adventuring_stamina" -> Material.COMPASS;
            case "alchemical_tolerance" -> Material.MILK_BUCKET;
            case "animal_bond" -> Material.BONE;
            case "blast_padding" -> Material.TNT;
            case "building_stamina" -> Material.SCAFFOLDING;
            case "cave_hardened" -> Material.LEATHER_HELMET;
            case "crop_renewal" -> Material.WHEAT_SEEDS;
            case "culinary_magic" -> Material.ENCHANTED_GOLDEN_APPLE;
            case "enchanting_xp_refund" -> Material.EXPERIENCE_BOTTLE;
            case "engineering_stamina" -> Material.REDSTONE;
            case "farming_stamina" -> Material.IRON_HOE;
            case "harvest_bounty" -> Material.WHEAT;
            case "logging_stamina" -> Material.IRON_AXE;
            case "mining_stamina" -> Material.IRON_PICKAXE;
            case "mount_endurance" -> Material.SADDLE;
            case "no_crop_trample" -> Material.WHEAT_SEEDS;
            case "ocean_veteran" -> Material.TURTLE_HELMET;
            case "potion_mastery" -> Material.BREWING_STAND;
            case "precision_disassembly" -> Material.REPEATER;
            case "reduce_fall_damage" -> Material.FEATHER;
            case "relic_mining" -> Material.BEDROCK;
            case "scaffold_safety" -> Material.SCAFFOLDING;
            case "scholarly_ward" -> Material.ENCHANTED_BOOK;
            case "survivor_instinct" -> Material.TOTEM_OF_UNDYING;
            case "swimming_stamina" -> Material.TURTLE_HELMET;
            case "timber_harvest" -> Material.DIAMOND_AXE;
            case "well_fed" -> Material.COOKED_BEEF;
            case "woodland_camouflage" -> Material.OAK_LEAVES;
            case "woodland_footing" -> Material.LEATHER_BOOTS;
            default -> Material.NETHER_STAR;
        };
    }

    static Material stateIcon(boolean active) {
        return active ? Material.AIR : Material.BARRIER;
    }

    private static String normalize(String key) {
        return key == null ? "" : key.toLowerCase(Locale.ROOT).replace('-', '_');
    }
}
