package ai.epic.guilds.service;

import java.util.HashMap;
import java.util.Map;

public final class GuildMenuHolder extends BaseInventoryHolder {
    private final String guildId;
    private final Map<Integer, Action> actions = new HashMap<>();

    public GuildMenuHolder(String guildId) {
        this.guildId = guildId;
    }

    public String guildId() {
        return guildId;
    }

    public void setAction(int slot, Action action) {
        actions.put(slot, action);
    }

    public Action action(int slot) {
        return actions.get(slot);
    }

    public enum Action {
        APPLY,
        SWITCH,
        SHOP,
        WORKS,
        TURN_IN,
        STATUS,
        TASKS,
        PROGRESSION,
        LEAVE,
        CONFIRM_LEAVE,
        CANCEL_LEAVE,
        CLOSE
    }
}
