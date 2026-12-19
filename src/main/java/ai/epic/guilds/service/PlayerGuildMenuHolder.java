package ai.epic.guilds.service;

import java.util.HashMap;
import java.util.Map;

public final class PlayerGuildMenuHolder extends BaseInventoryHolder {
    private final String guildId;
    private final Map<Integer, Action> actions = new HashMap<>();
    private final Map<Integer, String> kitIds = new HashMap<>();
    private final Map<Integer, String> boostKeys = new HashMap<>();
    private final Map<Integer, String> passivePerkKeys = new HashMap<>();

    public PlayerGuildMenuHolder(String guildId) {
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

    public void setKitId(int slot, String kitId) {
        kitIds.put(slot, kitId);
    }

    public String kitId(int slot) {
        return kitIds.get(slot);
    }

    public void setBoostKey(int slot, String boostKey) {
        boostKeys.put(slot, boostKey);
    }

    public String boostKey(int slot) {
        return boostKeys.get(slot);
    }

    public void setPassivePerkKey(int slot, String passivePerkKey) {
        passivePerkKeys.put(slot, passivePerkKey);
    }

    public String passivePerkKey(int slot) {
        return passivePerkKeys.get(slot);
    }

    public enum Action {
        SCOREBOARD_TOGGLE,
        GUILD_PREFIX_TOGGLE,
        STATUS_CHAT,
        TASKS_CHAT,
        LEAVE,
        CONFIRM_LEAVE,
        CANCEL_LEAVE
    }
}
