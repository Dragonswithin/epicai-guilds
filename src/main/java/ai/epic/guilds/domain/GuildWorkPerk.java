package ai.epic.guilds.domain;

public record GuildWorkPerk(
        GuildWorkPerkType type,
        double radius,
        double chancePercent,
        int amount
) {
    public GuildWorkPerk {
        if (type == null) {
            throw new IllegalArgumentException("work perk type cannot be null");
        }
        if (radius <= 0D) {
            throw new IllegalArgumentException("work perk radius must be positive");
        }
        chancePercent = Math.max(0D, Math.min(100D, chancePercent));
        if (amount <= 0) {
            throw new IllegalArgumentException("work perk amount must be positive");
        }
    }
}
