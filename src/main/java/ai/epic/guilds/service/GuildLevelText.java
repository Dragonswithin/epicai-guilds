package ai.epic.guilds.service;

import ai.epic.guilds.domain.BuffDefinition;
import ai.epic.guilds.domain.GuildDefinition;
import ai.epic.guilds.util.TimeFormatter;
import java.util.Locale;

/**
 * The words for Guild Levels and what they unlock: ranks, Boosts and Passive Perks. The menus, chat,
 * the Assignment Sidebar and the AI tools all take them from here, so a level reads the same
 * everywhere. Pure text over the guild configuration.
 */
public final class GuildLevelText {
    private GuildLevelText() {
    }

    /** A Guild Level as players see it: Roman up to V, digits beyond. */
    public static String roman(int level) {
        return switch (level) {
            case 1 -> "I";
            case 2 -> "II";
            case 3 -> "III";
            case 4 -> "IV";
            case 5 -> "V";
            default -> String.valueOf(level);
        };
    }

    /** A member's rank, such as "Miner III". */
    public static String guildRank(GuildDefinition guild, int level) {
        return guild.memberTitle() + " " + roman(level);
    }

    /** A Boost's name, such as "Haste Boost I". */
    static String boostName(BuffDefinition boost) {
        return titleCase(boost.key()) + " Boost " + roman(boost.amplifier() + 1);
    }

    /** A Passive Perk's name, such as "Mining Stamina Passive Perk". */
    static String passivePerkName(BuffDefinition perk) {
        return titleCase(perk.key()) + " Passive Perk";
    }

    /** A Boost in one line, with how long it lasts and how often a day it can be used. */
    public static String boostSummary(BuffDefinition boost) {
        return boostName(boost) + " - Duration: " + TimeFormatter.concise(boost.duration())
                + ", Daily Uses: " + boost.usesPerDay();
    }

    /** A Passive Perk in one line, with what it does. */
    public static String passivePerkSummary(BuffDefinition perk) {
        String detail = passivePerkDetail(perk.key(), perk.value());
        return detail.isBlank() ? titleCase(perk.key()) : titleCase(perk.key()) + " - " + detail;
    }

    static String passivePerkDetail(String key, double value) {
        return switch (key.toLowerCase(Locale.ROOT)) {
            case "adventuring_stamina" -> percent(value) + " combat/sprint exhaustion reduction";
            case "alchemical_tolerance" -> percent(value) + " alchemical damage reduction";
            case "animal_bond" -> percent(value) + " tamed animal damage reduction";
            case "blast_padding" -> percent(value) + " explosion damage reduction";
            case "building_stamina" -> percent(value) + " build movement exhaustion reduction";
            case "cave_hardened" -> percent(value) + " underground hazard damage reduction";
            case "crop_renewal" -> "replants mature crops using inventory seeds";
            case "culinary_magic" -> percent(value) + " enchanted food chance";
            case "enchanting_xp_refund" -> percent(value) + " enchanting XP bottle refund";
            case "engineering_stamina" -> percent(value) + " redstone work exhaustion reduction";
            case "farming_stamina" -> percent(value) + " farming exhaustion reduction";
            case "harvest_bounty" -> percent(value) + " mature crop bonus drop chance";
            case "logging_stamina" -> percent(value) + " logging exhaustion reduction";
            case "mining_stamina" -> percent(value) + " mining exhaustion reduction";
            case "mount_endurance" -> percent(value) + " mount damage reduction";
            case "no_crop_trample" -> "prevents farmland trampling";
            case "ocean_veteran" -> percent(value) + " ocean damage reduction";
            case "potion_mastery" -> percent(value) + " extra brewed potion chance";
            case "precision_disassembly" -> "no tool durability loss on redstone components";
            case "reduce_fall_damage" -> percent(value) + " fall damage reduction";
            case "relic_mining" -> "mine approved relic blocks";
            case "scaffold_safety" -> percent(value) + " scaffolding fall damage reduction";
            case "scholarly_ward" -> percent(value) + " magic/projectile damage reduction";
            case "survivor_instinct" -> percent(value) + " low-health hostile damage reduction";
            case "swimming_stamina" -> percent(value) + " swimming exhaustion reduction";
            case "timber_harvest" -> "up to " + wholeOrDecimal(value) + " natural tree logs";
            case "well_fed" -> percent(value) + " saturation effect chance";
            case "woodland_camouflage" -> wholeOrDecimal(value) + "s invisibility in wooded biomes";
            case "woodland_footing" -> percent(value) + " woodland hazard protection";
            default -> value > 0D ? wholeOrDecimal(value) : "";
        };
    }

    /** A configuration key in lower-case words. */
    static String prettyKey(String key) {
        return key.toLowerCase(Locale.ROOT).replace('_', ' ');
    }

    static String titleCase(String key) {
        String[] words = prettyKey(key).split(" ");
        StringBuilder builder = new StringBuilder();
        for (String word : words) {
            if (word.isBlank()) {
                continue;
            }
            if (!builder.isEmpty()) {
                builder.append(' ');
            }
            builder.append(Character.toUpperCase(word.charAt(0)));
            if (word.length() > 1) {
                builder.append(word.substring(1));
            }
        }
        return builder.toString();
    }

    private static String percent(double value) {
        return wholeOrDecimal(value * 100D) + "%";
    }

    static String wholeOrDecimal(double value) {
        if (Math.abs(value - Math.rint(value)) < 0.000001D) {
            return String.valueOf((long) Math.rint(value));
        }
        return String.format(Locale.ROOT, "%.1f", value);
    }
}
