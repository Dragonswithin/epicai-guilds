package ai.epic.guilds.service;

public final class GuildProgressionHolder extends BaseInventoryHolder {
    private final String guildId;

    public GuildProgressionHolder(String guildId) {
        this.guildId = guildId;
    }

    public String guildId() {
        return guildId;
    }
}
