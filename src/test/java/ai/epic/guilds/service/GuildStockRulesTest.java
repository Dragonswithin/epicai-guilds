package ai.epic.guilds.service;

import static org.assertj.core.api.Assertions.assertThat;

import ai.epic.guilds.config.GuildConfigLoader;
import ai.epic.guilds.domain.GuildCatalog;
import ai.epic.guilds.domain.GuildDefinition;
import ai.epic.guilds.domain.JoinRequirement;
import ai.epic.guilds.domain.TaskDefinition;
import ai.epic.guilds.domain.TaskType;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.EntityType;
import org.bukkit.potion.PotionType;
import org.junit.jupiter.api.Test;

/**
 * Covers {@link GuildStockRules}: a guild's stockable goods cover what its shop trades, and the
 * shop currency and its block are never stockable.
 */
class GuildStockRulesTest {
    @Test
    void minerShopStockCoversConfiguredShopCatalog() {
        GuildCatalog catalog = new GuildConfigLoader().load(YamlConfiguration.loadConfiguration(
                new File("src/main/resources/config.yml")
        ), ai.epic.guilds.economy.TestEconomy.seed());
        GuildDefinition miner = catalog.guild("miner").orElseThrow();

        Set<Material> stockable = GuildStockRules.stockableMaterials(miner, catalog.shopCurrency());

        assertThat(stockable)
                .containsAll(miner.shopTrades())
                .doesNotContain(
                        Material.DIAMOND,
                        Material.DIAMOND_BLOCK
                );
    }

    @Test
    void currencyAndCurrencyBlockAreNeverStockable() {
        GuildCatalog catalog = new GuildConfigLoader().load(YamlConfiguration.loadConfiguration(
                new File("src/main/resources/config.yml")
        ), ai.epic.guilds.economy.TestEconomy.seed());
        GuildDefinition miner = catalog.guild("miner").orElseThrow();
        List<JoinRequirement> joinRequirements = new ArrayList<>(miner.joinRequirements());
        joinRequirements.add(new JoinRequirement(
                "currency stock",
                Set.of(Material.DIAMOND, Material.DIAMOND_BLOCK, Material.COBBLESTONE),
                1
        ));
        List<TaskDefinition> tasks = new ArrayList<>(miner.tasks());
        tasks.add(new TaskDefinition(
                "currency_delivery",
                TaskType.DELIVER_ITEM,
                "Deliver currency-like stock",
                1,
                1,
                1,
                Set.of(Material.DIAMOND, Material.DIAMOND_BLOCK, Material.COBBLESTONE),
                Set.<EntityType>of(),
                Set.of(),
                Set.of(),
                Set.<PotionType>of()
        ));
        GuildDefinition guild = new GuildDefinition(
                miner.id(),
                miner.name(),
                miner.memberTitle(),
                miner.displayMaterial(),
                miner.levelThresholds(),
                joinRequirements,
                tasks,
                miner.works(),
                miner.kits(),
                miner.shopTrades(),
                miner.potionTrades(),
                miner.buffs(),
                miner.leader()
        );

        Set<Material> stockable = GuildStockRules.stockableMaterials(guild, catalog.shopCurrency());

        assertThat(stockable)
                .contains(Material.COBBLESTONE)
                .doesNotContain(Material.DIAMOND, Material.DIAMOND_BLOCK);
    }
}
