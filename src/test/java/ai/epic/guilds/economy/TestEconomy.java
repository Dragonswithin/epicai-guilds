package ai.epic.guilds.economy;

import ai.epic.core.api.ApiResult;
import ai.epic.core.api.economy.EconomyService;
import ai.epic.core.api.economy.EconomySnapshot;
import ai.epic.core.api.economy.SaleReport;
import ai.epic.core.api.economy.ValueEntry;
import ai.epic.core.api.economy.ValueKey;
import ai.epic.guilds.service.GuildsCoreContract;
import java.io.File;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.ToIntFunction;
import java.util.logging.Logger;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Builds EpicAI-Core economy snapshots for Guilds' tests from the fixture copy of Core's bundled
 * catalog ({@code src/test/resources/economy/core-economy-catalog.yml}) and Core's shipped
 * {@code economy.factors.guilds.*} defaults, with movement off: every index 1 and every money
 * scale 100 percent, each value computed as Core's {@code EconomyValues} does
 * ({@code base / stack x index x scale}). Also provides a {@link GuildEconomy} over such a snapshot
 * that records the sales reported to it.
 */
public final class TestEconomy {
    /** Core's shipped defaults of the four Guilds factors. */
    public static final Map<String, Double> GUILDS_FACTORS = Map.of(
            ShopPricing.DEFAULT_VALUE_PER_STACK, 1.0D,
            ShopPricing.STOCK_DISCOUNT_STEP_STACKS, 25.0D,
            ShopPricing.LOWEST_PRICE_STACKS_PER_CURRENCY, 10.0D,
            ShopPricing.MEMBER_DISCOUNT_PERCENT, 15.0D
    );

    private static final File CATALOG = new File("src/test/resources/economy/core-economy-catalog.yml");

    private TestEconomy() {
    }

    /**
     * Core's base values per stack, as the fixture catalog holds them.
     *
     * @return every catalog key with its base value of one full stack, in file order
     */
    public static Map<ValueKey, Double> catalogBasePerStack() {
        ConfigurationSection rows = YamlConfiguration.loadConfiguration(CATALOG)
                .getConfigurationSection("base-value-per-stack");
        if (rows == null) {
            throw new IllegalStateException("fixture catalog has no base-value-per-stack: " + CATALOG);
        }
        Map<ValueKey, Double> values = new LinkedHashMap<>();
        for (String key : rows.getKeys(false)) {
            values.put(new ValueKey(key), rows.getDouble(key));
        }
        return values;
    }

    /**
     * The seed snapshot: every item a stack of 64 but the three potion forms, which do not stack, and
     * every other key a stack of one, so a potion's shop price is right here too. Paper's real
     * stack sizes need a running server, which unit tests lack; a stack size here only divides a
     * catalog value and multiplies it again by the same power of two, so every per-stack value
     * Guilds derives is the catalog's number exactly, and the diamond, a true stack of 64, is worth
     * exactly 1.
     *
     * @return a movement-off snapshot of the fixture catalog with Core's default Guilds factors
     */
    public static EconomySnapshot seed() {
        return snapshot(key -> key.value().startsWith("minecraft:") && !key.value().endsWith("potion") ? 64 : 1,
                GUILDS_FACTORS);
    }

    /**
     * A movement-off snapshot of the fixture catalog.
     *
     * @param stackSize the stack size Core would read for each key
     * @param factors the factors it carries
     * @return the snapshot
     */
    public static EconomySnapshot snapshot(ToIntFunction<ValueKey> stackSize, Map<String, Double> factors) {
        Map<ValueKey, ValueEntry> values = new LinkedHashMap<>();
        catalogBasePerStack().forEach((key, base) -> {
            int stack = stackSize.applyAsInt(key);
            double index = 1.0D;
            double scale = 100 / 100.0D;
            values.put(key, new ValueEntry(key, stack, base, index, base / stack * index * scale));
        });
        return new EconomySnapshot(
                1L,
                Instant.EPOCH,
                false,
                List.of(new ValueKey("minecraft:diamond"), new ValueKey("minecraft:emerald")),
                values,
                factors
        );
    }

    /**
     * A {@link GuildEconomy} over one fixed snapshot.
     *
     * @param snapshot what every read returns
     * @param reports receives every sale reported
     * @return the economy
     */
    public static GuildEconomy economy(EconomySnapshot snapshot, List<SaleReport> reports) {
        return new GuildEconomy(new EconomyService() {
            @Override
            public ApiResult<EconomySnapshot> snapshot() {
                return ApiResult.success(snapshot);
            }

            @Override
            public ApiResult<Boolean> reportSale(SaleReport report) {
                reports.add(report);
                return ApiResult.success(true);
            }
        }, GuildsCoreContract.PLUGIN_KEY, Logger.getLogger("TestEconomy"));
    }

    /**
     * A {@link GuildEconomy} over the seed snapshot that discards reports.
     *
     * @return the economy
     */
    public static GuildEconomy seedEconomy() {
        return economy(seed(), new ArrayList<>());
    }
}
