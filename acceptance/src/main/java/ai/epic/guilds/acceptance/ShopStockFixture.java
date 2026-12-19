package ai.epic.guilds.acceptance;

import ai.epic.guilds.api.EpicAiGuildsApi;
import ai.epic.guilds.api.GuildApiCallback;
import ai.epic.guilds.api.GuildShopStockSnapshot;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Stocks a Guild Shop for the four Shop restart cases through the public trusted API, so the
 * fixture is an ordinary durable mutation with its own operation result and survives each restart.
 * A fresh integration database has no stock, and the matrix never edits SQLite to make any.
 *
 * <p>Runs on the server thread and answers later, through the API callback; {@link #last} reports
 * the newest outcome for {@code guildsaccept status}. Removal is an explicit operator request for
 * an exactly observed fixture delta, never an inferred refund or a clear of shared shop stock.
 */
final class ShopStockFixture {
    private final EpicAiGuildsApi api;
    private Map<String, Object> last;

    ShopStockFixture(EpicAiGuildsApi api) {
        this.api = api;
    }

    /** The newest outcome, or null before the first request. */
    Map<String, Object> last() {
        return last;
    }

    /**
     * Adds stock.
     *
     * @param guildId the guild
     * @param itemSpec a {@link StockItem} name
     * @param amount how many to add, at least one
     * @throws IllegalArgumentException with a reason fit to show the operator
     */
    void add(String guildId, String itemSpec, int amount) {
        change(guildId, itemSpec, amount, false);
    }

    void remove(String guildId, String itemSpec, int amount) {
        change(guildId, itemSpec, amount, true);
    }

    private void change(String guildId, String itemSpec, int amount, boolean remove) {
        if (last != null && Boolean.TRUE.equals(last.get("pending"))) {
            throw new IllegalStateException("a stock fixture request is still pending; inspect status, do not repeat it");
        }
        if (api.guild(guildId).isEmpty()) {
            throw new IllegalArgumentException("unknown guild: " + guildId);
        }
        if (amount <= 0) {
            throw new IllegalArgumentException("amount must be positive");
        }
        StockItem item = StockItem.parse(itemSpec);
        UUID operationId = UUID.randomUUID();
        last = Map.of("operationId", operationId.toString(), "guildId", guildId, "item", itemSpec,
                "amount", amount, "action", remove ? "REMOVE" : "ADD", "pending", true);
        GuildApiCallback<GuildShopStockSnapshot> callback = response -> {
            Map<String, Object> outcome = new LinkedHashMap<>();
            outcome.put("operationId", operationId.toString());
            outcome.put("guildId", guildId);
            outcome.put("item", itemSpec);
            outcome.put("amount", amount);
            outcome.put("action", remove ? "REMOVE" : "ADD");
            outcome.put("pending", false);
            outcome.put("ok", response.success());
            outcome.put("code", response.result().code());
            last = outcome;
        };
        if (remove) {
            api.removeGuildShopStock(operationId, guildId, item.materials(amount), item.potions(amount),
                    "guilds-acceptance", callback);
        } else {
            api.addGuildShopStock(operationId, guildId, item.materials(amount), item.potions(amount),
                    "guilds-acceptance", callback);
        }
    }
}
