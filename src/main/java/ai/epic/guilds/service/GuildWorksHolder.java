package ai.epic.guilds.service;

import java.util.HashMap;
import java.util.Map;

public final class GuildWorksHolder extends BaseInventoryHolder {
    public enum Action {
        PREVIOUS_PAGE,
        NEXT_PAGE,
        BACK
    }

    private final String guildId;
    private final int page;
    private final Map<Integer, String> workIds = new HashMap<>();
    private final Map<Integer, Action> actions = new HashMap<>();

    public GuildWorksHolder(String guildId, int page) {
        this.guildId = guildId;
        this.page = Math.max(0, page);
    }

    public String guildId() {
        return guildId;
    }

    public int page() {
        return page;
    }

    public void setWorkId(int slot, String workId) {
        workIds.put(slot, workId);
    }

    public String workId(int slot) {
        return workIds.get(slot);
    }

    public void setAction(int slot, Action action) {
        actions.put(slot, action);
    }

    public Action action(int slot) {
        return actions.get(slot);
    }
}
