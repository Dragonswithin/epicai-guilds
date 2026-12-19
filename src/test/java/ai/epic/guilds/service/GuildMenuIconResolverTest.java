package ai.epic.guilds.service;

import static org.assertj.core.api.Assertions.assertThat;

import ai.epic.guilds.config.GuildConfigLoader;
import ai.epic.guilds.domain.BuffType;
import java.io.File;
import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

/**
 * Covers the menu icons chosen for Boosts, Passive Perks and visible states, and that every
 * configured Boost and Passive Perk has a specific item icon.
 */
class GuildMenuIconResolverTest {
    @Test
    void resolvesBoostIconsFromPotionEffectKeys() {
        assertThat(GuildMenuIconResolver.boostIcon("jump_boost")).isEqualTo(Material.RABBIT_FOOT);
        assertThat(GuildMenuIconResolver.boostIcon("breath-of-the-nautilus")).isEqualTo(Material.NAUTILUS_SHELL);
        assertThat(GuildMenuIconResolver.boostIcon("luck")).isEqualTo(Material.FISHING_ROD);
        assertThat(GuildMenuIconResolver.boostIcon("unknown")).isEqualTo(Material.POTION);
    }

    @Test
    void resolvesPassivePerkIconsFromEventKeys() {
        assertThat(GuildMenuIconResolver.passivePerkIcon("mining_stamina")).isEqualTo(Material.IRON_PICKAXE);
        assertThat(GuildMenuIconResolver.passivePerkIcon("cave_hardened")).isEqualTo(Material.LEATHER_HELMET);
        assertThat(GuildMenuIconResolver.passivePerkIcon("crop-renewal")).isEqualTo(Material.WHEAT_SEEDS);
        assertThat(GuildMenuIconResolver.passivePerkIcon("engineering_stamina")).isEqualTo(Material.REDSTONE);
        assertThat(GuildMenuIconResolver.passivePerkIcon("precision-disassembly")).isEqualTo(Material.REPEATER);
        assertThat(GuildMenuIconResolver.passivePerkIcon("timber-harvest")).isEqualTo(Material.DIAMOND_AXE);
        assertThat(GuildMenuIconResolver.passivePerkIcon("woodland-camouflage")).isEqualTo(Material.OAK_LEAVES);
        assertThat(GuildMenuIconResolver.passivePerkIcon("potion_mastery")).isEqualTo(Material.BREWING_STAND);
        assertThat(GuildMenuIconResolver.passivePerkIcon("unknown")).isEqualTo(Material.NETHER_STAR);
    }

    @Test
    void resolvesVisibleStateIcons() {
        assertThat(GuildMenuIconResolver.stateIcon(true)).isEqualTo(Material.AIR);
        assertThat(GuildMenuIconResolver.stateIcon(false)).isEqualTo(Material.BARRIER);
    }

    @Test
    void defaultConfiguredBuffsAndPerksHaveSpecificItemIcons() {
        var catalog = new GuildConfigLoader().load(YamlConfiguration.loadConfiguration(new File("src/main/resources/config.yml")), ai.epic.guilds.economy.TestEconomy.seed());

        catalog.allGuilds().forEach(guild -> guild.buffs().forEach(buff -> {
            Material icon = buff.type() == BuffType.POTION
                    ? GuildMenuIconResolver.boostIcon(buff.key())
                    : GuildMenuIconResolver.passivePerkIcon(buff.key());
            if (buff.type() == BuffType.POTION) {
                assertThat(icon)
                        .as(guild.id() + " " + buff.key() + " boost icon")
                        .isNotEqualTo(Material.POTION);
            } else {
                assertThat(icon)
                        .as(guild.id() + " " + buff.key() + " passive perk icon")
                        .isNotEqualTo(Material.NETHER_STAR);
            }
        }));
    }
}
