package ai.epic.guilds.service;

import java.util.HashMap;
import java.util.Map;

public final class GuildShopHolder extends BaseInventoryHolder {
    public enum Action {
        PREVIOUS_PAGE,
        NEXT_PAGE
    }

    private final String guildId;
    private final int page;
    private final Map<Integer, String> stockKeys = new HashMap<>();
    private final Map<Integer, Action> actions = new HashMap<>();

    public GuildShopHolder(String guildId) {
        this(guildId, 0);
    }

    public GuildShopHolder(String guildId, int page) {
        this.guildId = guildId;
        this.page = Math.max(0, page);
    }

    public String guildId() {
        return guildId;
    }

    public int page() {
        return page;
    }

    public void setStockKey(int slot, String stockKey) {
        stockKeys.put(slot, stockKey);
    }

    public String stockKey(int slot) {
        return stockKeys.get(slot);
    }

    public void setAction(int slot, Action action) {
        actions.put(slot, action);
    }

    public Action action(int slot) {
        return actions.get(slot);
    }
}
