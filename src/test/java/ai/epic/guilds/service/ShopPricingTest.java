package ai.epic.guilds.service;

import static org.assertj.core.api.Assertions.assertThat;

import ai.epic.core.api.economy.EconomySnapshot;
import ai.epic.core.api.economy.ValueEntry;
import ai.epic.core.api.economy.ValueKey;
import ai.epic.guilds.config.GuildConfigLoader;
import ai.epic.guilds.domain.GuildCatalog;
import ai.epic.guilds.domain.GuildDefinition;
import ai.epic.guilds.domain.PotionStockEntry;
import ai.epic.guilds.economy.ShopPricing;
import ai.epic.guilds.economy.TestEconomy;
import java.io.File;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.potion.PotionType;
import org.junit.jupiter.api.Test;

/**
 * Covers Guilds' shop pricing rule in {@link ShopPricing} and the operator's read of it in
 * {@link ShopPriceReport}, on worked cases over a snapshot of EpicAI-Core's seed catalog: the stock
 * discount, the member discount, the lowest-price cap, the rounding to whole items, a potion priced
 * as its form plus its effect, goods a guild does not list at the default value, and a money scale
 * that moves the price counted in that money.
 */
class ShopPricingTest {
    private static final GuildCatalog CATALOG = new GuildConfigLoader().load(
            YamlConfiguration.loadConfiguration(new File("src/main/resources/config.yml")), TestEconomy.seed());
    private static final GuildDefinition MINER = CATALOG.guild("miner").orElseThrow();
    private static final GuildDefinition ALCHEMIST = CATALOG.guild("alchemist").orElseThrow();

    @Test
    void stockMembershipAndTheLowestPriceShapeABlocksOffer() {
        ShopPricing pricing = ShopPricing.from(TestEconomy.seed(), Material.DIAMOND).orElseThrow();
        double cobblestone = pricing.goodsValue(MINER, Material.COBBLESTONE, null, 64);

        assertThat(cobblestone).isEqualTo(1D / 64D);
        // One stack in stock: (1/64) / 1.04, so 66 for a diamond, capped by the 64 held.
        assertThat(pricing.offer(cobblestone, 64, 64, false)).contains(new ShopPricing.Offer(64, 1));
        // Ten stacks: (1/64) / 1.4 -> 89; a member pays 85 percent -> 105.
        assertThat(pricing.offer(cobblestone, 64, 640, false)).contains(new ShopPricing.Offer(89, 1));
        assertThat(pricing.offer(cobblestone, 64, 640, true)).contains(new ShopPricing.Offer(105, 1));
        // 250 stacks fall under the lowest price: never more than 10 stacks for one diamond.
        assertThat(pricing.offer(cobblestone, 64, 16_000, false)).contains(new ShopPricing.Offer(640, 1));
        assertThat(pricing.offer(cobblestone, 64, 0, false)).isEmpty();
    }

    @Test
    void aPotionIsItsFormPlusItsEffectAndCostsWholeDiamonds() {
        ShopPricing pricing = ShopPricing.from(TestEconomy.seed(), Material.DIAMOND).orElseThrow();
        double swiftness = pricing.goodsValue(ALCHEMIST, Material.POTION, PotionType.SWIFTNESS, 1);

        assertThat(swiftness).isEqualTo(2D);
        // (1 + 1) / (1 + 3/25) = 1.79, rounded up to two diamonds for one potion.
        assertThat(pricing.offer(swiftness, 1, 3, false)).contains(new ShopPricing.Offer(1, 2));
    }

    @Test
    void goodsAGuildDoesNotListTakeTheDefaultValue() {
        ShopPricing pricing = ShopPricing.from(TestEconomy.seed(), Material.DIAMOND).orElseThrow();

        assertThat(MINER.shopTrades()).doesNotContain(Material.OAK_LOG);
        assertThat(pricing.goodsValue(MINER, Material.OAK_LOG, null, 64)).isEqualTo(1D / 64D);
        assertThat(pricing.goodsValue(MINER, Material.POTION, PotionType.SWIFTNESS, 1)).isEqualTo(2D);
    }

    @Test
    void aDiamondScaleMovesPricesCountedInDiamonds() {
        Map<ValueKey, ValueEntry> values = new LinkedHashMap<>(TestEconomy.seed().values());
        ValueKey diamond = ShopPricing.itemKey(Material.DIAMOND);
        ValueEntry entry = values.get(diamond);
        values.put(diamond, new ValueEntry(diamond, entry.stackSize(), entry.basePerStack(), 1D, 2D));
        EconomySnapshot scaled = new EconomySnapshot(
                2L, java.time.Instant.EPOCH, false, TestEconomy.seed().money(), values, TestEconomy.GUILDS_FACTORS);
        ShopPricing pricing = ShopPricing.from(scaled, Material.DIAMOND).orElseThrow();
        double swiftness = pricing.goodsValue(ALCHEMIST, Material.POTION, PotionType.SWIFTNESS, 1);

        // A diamond worth twice as much halves the price: 0.89 a potion, so one potion a diamond.
        assertThat(pricing.offer(swiftness, 1, 3, false)).contains(new ShopPricing.Offer(1, 1));
    }

    @Test
    void theOperatorReadPrintsEachOfferAndGeneratedTaskInItsLineForm() {
        ShopPricing pricing = ShopPricing.from(TestEconomy.seed(), Material.DIAMOND).orElseThrow();

        assertThat(ShopPriceReport.offers(pricing, MINER, Set.of(Material.COBBLESTONE),
                Map.of(Material.COBBLESTONE, 640, Material.DIAMOND, 5), List.of(), material -> 64))
                .containsExactly("OFFER miner material COBBLESTONE stack 64 stock 640 visitor 89 for 1"
                        + " member 105 for 1 currency DIAMOND");
        assertThat(ShopPriceReport.offers(pricing, ALCHEMIST, Set.of(), Map.of(),
                List.of(new PotionStockEntry(Material.POTION, PotionType.SWIFTNESS, 3)), material -> 1))
                .containsExactly("OFFER alchemist potion POTION/SWIFTNESS stack 1 stock 3 visitor 1 for 2"
                        + " member 1 for 2 currency DIAMOND");
        assertThat(ShopPriceReport.work(MINER))
                .contains("TASK miner stock_cobblestone level 1 goal 32 xp 40 materials COBBLESTONE potions -")
                .anyMatch(line -> line.startsWith("JOIN miner amount 320 materials "));
    }
}
