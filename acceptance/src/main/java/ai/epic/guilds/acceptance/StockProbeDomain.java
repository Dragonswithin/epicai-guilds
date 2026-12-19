package ai.epic.guilds.acceptance;

import ai.epic.guilds.api.EpicAiGuildsApi;
import ai.epic.guilds.api.GuildApiCallback;
import ai.epic.guilds.api.GuildPotionStockKey;
import ai.epic.guilds.api.GuildShopStockSnapshot;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.bukkit.Material;

/**
 * The stock domain of the trusted-API probe: adds one of an item to a Guild Shop, offers the same
 * operation ID for two, then removes the one. That runs {@code GuildRepository}'s trusted stock
 * mutation, which shares no table and no player gate with the player-state domain.
 *
 * <p>Stateless apart from its target; the API answers on the server thread. An item named as a
 * potion takes the potion path, which is separate storage, so a run covers it only when asked to.
 */
final class StockProbeDomain implements TrustedProbeDomain<GuildShopStockSnapshot> {
    private static final int ADDED = 1;
    private static final int CONFLICTING = 2;

    private final EpicAiGuildsApi api;
    private final String guildId;
    private final StockItem item;

    StockProbeDomain(EpicAiGuildsApi api, String guildId, StockItem item) {
        this.api = api;
        this.guildId = guildId;
        this.item = item;
    }

    /** The evidence form of a stock snapshot, shared with the events a run counts. */
    static Map<String, Object> stockJson(
            String guildId,
            Map<Material, Integer> materials,
            Map<GuildPotionStockKey, Integer> potions
    ) {
        Map<String, Integer> materialCounts = new TreeMap<>();
        materials.forEach((material, amount) -> materialCounts.put(material.name(), amount));
        Map<String, Integer> potionCounts = new TreeMap<>();
        potions.forEach((potion, amount) -> potionCounts.put(StockItem.potionKey(potion), amount));
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("guildId", guildId);
        json.put("materials", materialCounts);
        json.put("potions", potionCounts);
        return json;
    }

    @Override
    public String name() {
        return "stock";
    }

    @Override
    public String target() {
        return guildId + "/" + item.key();
    }

    @Override
    public void read(GuildApiCallback<GuildShopStockSnapshot> done) {
        api.shopStock(guildId, done);
    }

    @Override
    public String refusal(GuildShopStockSnapshot baseline) {
        return amount(baseline) > Integer.MAX_VALUE - ADDED - CONFLICTING
                ? item.key() + " stock is too close to the integer limit"
                : null;
    }

    @Override
    public boolean committed(GuildShopStockSnapshot state, GuildShopStockSnapshot baseline) {
        return state.equals(afterAdd(baseline));
    }

    @Override
    public boolean unchanged(GuildShopStockSnapshot state, GuildShopStockSnapshot baseline) {
        return state.equals(baseline);
    }

    @Override
    public void mutate(
            UUID operationId,
            GuildShopStockSnapshot baseline,
            String source,
            GuildApiCallback<GuildShopStockSnapshot> done
    ) {
        api.addGuildShopStock(operationId, guildId, item.materials(ADDED), item.potions(ADDED), source, done);
    }

    @Override
    public void conflict(
            UUID operationId,
            GuildShopStockSnapshot baseline,
            String source,
            GuildApiCallback<GuildShopStockSnapshot> done
    ) {
        api.addGuildShopStock(
                operationId, guildId, item.materials(CONFLICTING), item.potions(CONFLICTING), source, done);
    }

    @Override
    public void restore(UUID operationId, String source, GuildApiCallback<GuildShopStockSnapshot> done) {
        api.removeGuildShopStock(operationId, guildId, item.materials(ADDED), item.potions(ADDED), source, done);
    }

    @Override
    public Map<String, Object> json(GuildShopStockSnapshot state) {
        return stockJson(state.guildId(), state.materials(), state.potions());
    }

    @Override
    public boolean concernsStock(String stockGuildId) {
        return stockGuildId == null || stockGuildId.equals(guildId);
    }

    private int amount(GuildShopStockSnapshot stock) {
        return item.potion() == null
                ? stock.materials().getOrDefault(item.material(), 0)
                : stock.potions().getOrDefault(item.potion(), 0);
    }

    private GuildShopStockSnapshot afterAdd(GuildShopStockSnapshot baseline) {
        Map<Material, Integer> materials = new HashMap<>(baseline.materials());
        Map<GuildPotionStockKey, Integer> potions = new HashMap<>(baseline.potions());
        item.materials(ADDED).forEach((material, amount) -> materials.merge(material, amount, Integer::sum));
        item.potions(ADDED).forEach((potion, amount) -> potions.merge(potion, amount, Integer::sum));
        return new GuildShopStockSnapshot(baseline.guildId(), materials, potions);
    }
}
