package ai.epic.guilds.economy;

import ai.epic.core.api.ApiResult;
import ai.epic.core.api.PluginKey;
import ai.epic.core.api.economy.EconomyService;
import ai.epic.core.api.economy.EconomySnapshot;
import ai.epic.core.api.economy.SaleReport;
import ai.epic.core.api.economy.ValueLine;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;
import org.bukkit.Material;
import org.bukkit.potion.PotionType;

/**
 * Guilds' one door to EpicAI-Core's economy service ({@code EpicAiCoreApi.economy()}, API 2.120):
 * it takes the snapshots shop prices and generated work are made from, and tells Core of each
 * settled shop sale so that it counts as a player's trade when Core's price movement is on.
 *
 * <p>It fails closed. When Core gives no snapshot, or the snapshot lacks the shop currency's value
 * or a {@code guilds.*} factor, {@link #shopPricing} is empty and the shop sells nothing; the
 * guilds themselves run on. Each distinct failure is logged once, and logged again only after a
 * success in between, so a lasting fault does not flood the log.
 *
 * <p>{@link #shopPricing} may be called on any thread (Core's snapshot read never blocks).
 * {@link #reportSale} must run on the server thread, as Core requires; a refused or failed report
 * is logged once by its code and never stops the sale, which has already been committed.
 */
public final class GuildEconomy {
    private final EconomyService economy;
    private final PluginKey reporter;
    private final Logger logger;
    private final Set<String> loggedFailures = ConcurrentHashMap.newKeySet();

    /**
     * @param economy Core's economy service
     * @param reporter the plugin key sales are reported under, {@code epicai-guilds}
     * @param logger where a failure is logged, once
     */
    public GuildEconomy(EconomyService economy, PluginKey reporter, Logger logger) {
        this.economy = Objects.requireNonNull(economy, "economy");
        this.reporter = Objects.requireNonNull(reporter, "reporter");
        this.logger = Objects.requireNonNull(logger, "logger");
    }

    /**
     * Prices for one decision in one currency, from Core's current snapshot.
     *
     * @param currency the shop currency
     * @return the pricing, or empty when Core cannot price a shop now (logged once)
     */
    public Optional<ShopPricing> shopPricing(Material currency) {
        EconomySnapshot snapshot = snapshot().orElse(null);
        if (snapshot == null) {
            return Optional.empty();
        }
        String reason = ShopPricing.unavailableReason(snapshot, currency);
        if (reason != null) {
            fail(reason, "EpicAI-Core's economy cannot price guild shops (" + reason
                    + "); guild shops sell nothing until it can.");
            return Optional.empty();
        }
        loggedFailures.clear();
        return ShopPricing.from(snapshot, currency);
    }

    /**
     * Core's current snapshot, for a decision that needs the whole economy (the configuration load).
     *
     * @return the snapshot, or empty when Core gives none (logged once)
     */
    public Optional<EconomySnapshot> snapshot() {
        ApiResult<EconomySnapshot> result = economy.snapshot();
        if (!result.succeeded() || result.value().isEmpty()) {
            fail("snapshot:" + result.code(), "EpicAI-Core's economy gave no snapshot (" + result.code()
                    + ": " + result.message() + "); guild shops sell nothing until it does.");
            return Optional.empty();
        }
        return result.value();
    }

    /**
     * Tells Core of one committed shop sale. Server thread only.
     *
     * @param operationId the purchase receipt's operation id, which Core counts once
     * @param player the buyer
     * @param currency what the buyer paid in
     * @param price how many currency items were paid
     * @param material the item bought
     * @param potion the potion type of a potion purchase, or null; its effect counts as received too
     * @param quantity how many items were bought
     * @param at when the purchase committed
     */
    public void reportSale(
            UUID operationId,
            UUID player,
            Material currency,
            int price,
            Material material,
            PotionType potion,
            int quantity,
            Instant at
    ) {
        SaleReport report;
        try {
            List<ValueLine> received = new ArrayList<>();
            received.add(new ValueLine(ShopPricing.itemKey(material), quantity));
            if (potion != null) {
                received.add(new ValueLine(ShopPricing.potionEffectKey(potion), quantity));
            }
            report = new SaleReport(
                    operationId,
                    reporter,
                    player,
                    List.of(new ValueLine(ShopPricing.itemKey(currency), price)),
                    received,
                    at
            );
        } catch (RuntimeException ex) {
            fail("report_invalid", "Could not describe a guild shop sale to EpicAI-Core's economy: "
                    + ex.getMessage());
            return;
        }
        ApiResult<Boolean> result = economy.reportSale(report);
        if (!result.succeeded()) {
            fail("report:" + result.code(), "EpicAI-Core's economy did not count a guild shop sale ("
                    + result.code() + ": " + result.message() + ").");
        }
    }

    private void fail(String key, String message) {
        if (loggedFailures.add(key)) {
            logger.warning(message);
        }
    }
}
