package ai.epic.guilds.domain;

public record GuildShopClearResult(int materialRows, int potionRows) {
    public int totalRows() {
        return materialRows + potionRows;
    }
}
