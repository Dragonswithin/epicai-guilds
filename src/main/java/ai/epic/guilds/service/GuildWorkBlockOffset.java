package ai.epic.guilds.service;

public record GuildWorkBlockOffset(int x, int y, int z) {
    public GuildWorkBlockOffset rotate(int rotation) {
        return switch (Math.floorMod(rotation, 360)) {
            case 90 -> new GuildWorkBlockOffset(-z, y, x);
            case 180 -> new GuildWorkBlockOffset(-x, y, -z);
            case 270 -> new GuildWorkBlockOffset(z, y, -x);
            default -> this;
        };
    }
}
