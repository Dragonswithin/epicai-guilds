package ai.epic.guilds.economy;

import static org.assertj.core.api.Assertions.assertThat;

import ai.epic.core.api.ApiOutcome;
import ai.epic.core.api.ApiResult;
import ai.epic.core.api.economy.EconomyService;
import ai.epic.core.api.economy.EconomySnapshot;
import ai.epic.core.api.economy.SaleReport;
import ai.epic.core.api.economy.ValueKey;
import ai.epic.core.api.economy.ValueLine;
import ai.epic.guilds.service.GuildsCoreContract;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.bukkit.Material;
import org.bukkit.potion.PotionType;
import org.junit.jupiter.api.Test;

/**
 * Covers {@link GuildEconomy}: the sale report it sends Core for a shop purchase, and that it fails
 * closed, logging each fault once, when Core gives no snapshot or the snapshot cannot price a shop.
 */
class GuildEconomyTest {
    private static final UUID OPERATION = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private static final UUID PLAYER = UUID.fromString("00000000-0000-0000-0000-0000000000b2");
    private static final Instant AT = Instant.parse("2026-11-14T12:00:00Z");

    @Test
    void reportsAMaterialSaleAsCurrencyGivenAndItemsReceived() {
        List<SaleReport> reports = new ArrayList<>();
        GuildEconomy economy = TestEconomy.economy(TestEconomy.seed(), reports);

        economy.reportSale(OPERATION, PLAYER, Material.DIAMOND, 3, Material.IRON_INGOT, null, 1, AT);

        assertThat(reports).singleElement().satisfies(report -> {
            assertThat(report.reportId()).isEqualTo(OPERATION);
            assertThat(report.reporter()).isEqualTo(GuildsCoreContract.PLUGIN_KEY);
            assertThat(report.player()).isEqualTo(PLAYER);
            assertThat(report.playerGave()).containsExactly(new ValueLine(new ValueKey("minecraft:diamond"), 3));
            assertThat(report.playerReceived()).containsExactly(new ValueLine(new ValueKey("minecraft:iron_ingot"), 1));
            assertThat(report.at()).isEqualTo(AT);
        });
    }

    @Test
    void reportsAPotionSaleWithItsEffect() {
        List<SaleReport> reports = new ArrayList<>();
        GuildEconomy economy = TestEconomy.economy(TestEconomy.seed(), reports);

        economy.reportSale(OPERATION, PLAYER, Material.DIAMOND, 1, Material.SPLASH_POTION, PotionType.LONG_SWIFTNESS, 2, AT);

        assertThat(reports).singleElement().satisfies(report -> assertThat(report.playerReceived()).containsExactly(
                new ValueLine(new ValueKey("minecraft:splash_potion"), 2),
                new ValueLine(new ValueKey("epicai:potion_effect/long_swiftness"), 2)));
    }

    @Test
    void sellsNothingWithoutASnapshotAndLogsTheFaultOnce() {
        List<String> warnings = new ArrayList<>();
        GuildEconomy economy = new GuildEconomy(service(() -> ApiResult.failure(
                ApiOutcome.UNAVAILABLE, "economy_unavailable", "no catalog yet"), null),
                GuildsCoreContract.PLUGIN_KEY, logger(warnings));

        assertThat(economy.shopPricing(Material.DIAMOND)).isEmpty();
        assertThat(economy.shopPricing(Material.DIAMOND)).isEmpty();
        assertThat(economy.snapshot()).isEmpty();

        assertThat(warnings).singleElement().asString().contains("economy_unavailable");
    }

    @Test
    void sellsNothingWhenAFactorOrTheCurrencyHasNoValue() {
        Map<String, Double> factors = new HashMap<>(TestEconomy.GUILDS_FACTORS);
        factors.remove(ShopPricing.MEMBER_DISCOUNT_PERCENT);
        EconomySnapshot withoutFactor = TestEconomy.snapshot(key -> 64, factors);
        List<String> warnings = new ArrayList<>();
        GuildEconomy economy = new GuildEconomy(service(() -> ApiResult.success(withoutFactor), null),
                GuildsCoreContract.PLUGIN_KEY, logger(warnings));

        assertThat(economy.shopPricing(Material.DIAMOND)).isEmpty();
        assertThat(economy.shopPricing(Material.BEDROCK)).isEmpty();
        assertThat(warnings).hasSize(2);
        assertThat(warnings.get(0)).contains("factor_missing:guilds.member-discount-percent");
        assertThat(warnings.get(1)).contains("currency_unvalued:minecraft:bedrock");
    }

    @Test
    void aRefusedReportIsLoggedOnceAndNeverThrown() {
        List<String> warnings = new ArrayList<>();
        AtomicReference<SaleReport> seen = new AtomicReference<>();
        GuildEconomy economy = new GuildEconomy(service(() -> ApiResult.success(TestEconomy.seed()), report -> {
            seen.set(report);
            return ApiResult.failure(ApiOutcome.UNAVAILABLE, "server_thread_required", "server thread only");
        }), GuildsCoreContract.PLUGIN_KEY, logger(warnings));

        economy.reportSale(OPERATION, PLAYER, Material.DIAMOND, 1, Material.DIRT, null, 64, AT);
        economy.reportSale(UUID.randomUUID(), PLAYER, Material.DIAMOND, 1, Material.DIRT, null, 64, AT);

        assertThat(seen.get()).isNotNull();
        assertThat(warnings).singleElement().asString().contains("server_thread_required");
    }

    @Test
    void pricesAtBaseWithTheShippedFactors() {
        Optional<ShopPricing> pricing = TestEconomy.seedEconomy().shopPricing(Material.DIAMOND);

        assertThat(pricing).isPresent();
        assertThat(pricing.get().currencyValue()).isEqualTo(1D);
        assertThat(pricing.get().stackValue(Material.IRON_INGOT)).isEqualTo(
                TestEconomy.catalogBasePerStack().get(new ValueKey("minecraft:iron_ingot")));
    }

    private static EconomyService service(
            java.util.function.Supplier<ApiResult<EconomySnapshot>> snapshot,
            java.util.function.Function<SaleReport, ApiResult<Boolean>> report
    ) {
        return new EconomyService() {
            @Override
            public ApiResult<EconomySnapshot> snapshot() {
                return snapshot.get();
            }

            @Override
            public ApiResult<Boolean> reportSale(SaleReport sale) {
                return report == null ? ApiResult.success(true) : report.apply(sale);
            }
        };
    }

    private static Logger logger(List<String> warnings) {
        Logger logger = Logger.getAnonymousLogger();
        logger.setUseParentHandlers(false);
        logger.addHandler(new Handler() {
            @Override
            public void publish(LogRecord record) {
                warnings.add(record.getMessage());
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        });
        return logger;
    }
}
