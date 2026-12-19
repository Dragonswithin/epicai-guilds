package ai.epic.guilds.domain;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.bukkit.Material;

/**
 * The loaded guild configuration: every {@link GuildDefinition} and the plugin-wide Assignment,
 * Sidebar and shop settings. Built by {@code GuildConfigLoader} and immutable. The shop keeps only
 * its currency here; what goods are worth and the settings that scale a shop price are
 * EpicAI-Core's economy ({@code ai.epic.guilds.economy.ShopPricing}).
 */
public record GuildCatalog(
        Map<String, GuildDefinition> guilds,
        int assignmentCount,
        Duration assignmentDuration,
        double leaderInteractDistance,
        Duration buffRefresh,
        boolean taskScoreboardEnabled,
        boolean taskScoreboardDefaultEnabled,
        Duration taskScoreboardRefresh,
        List<Integer> assignmentCompletionBonusXp,
        int assignmentStreakMaxDays,
        double assignmentStreakBonusPercentPerDay,
        Material shopCurrency
) {
    public GuildCatalog {
        guilds = new LinkedHashMap<>(guilds);
        if (assignmentCount <= 0) {
            throw new IllegalArgumentException("assignment count must be positive");
        }
        if (assignmentDuration.isZero() || assignmentDuration.isNegative()) {
            throw new IllegalArgumentException("assignment duration must be positive");
        }
        if (taskScoreboardRefresh.isZero() || taskScoreboardRefresh.isNegative()) {
            throw new IllegalArgumentException("task scoreboard refresh must be positive");
        }
        assignmentCompletionBonusXp = List.copyOf(new ArrayList<>(assignmentCompletionBonusXp));
        if (assignmentCompletionBonusXp.isEmpty()) {
            throw new IllegalArgumentException("assignment completion bonus list cannot be empty");
        }
        if (assignmentCompletionBonusXp.stream().anyMatch(value -> value < 0)) {
            throw new IllegalArgumentException("assignment completion bonuses cannot be negative");
        }
        if (assignmentStreakMaxDays <= 0) {
            throw new IllegalArgumentException("assignment streak max days must be positive");
        }
        if (assignmentStreakBonusPercentPerDay < 0D) {
            throw new IllegalArgumentException("assignment streak bonus percent cannot be negative");
        }
        if (shopCurrency == null) {
            throw new IllegalArgumentException("shop currency cannot be null");
        }
    }

    public Optional<GuildDefinition> guild(String id) {
        if (id == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(guilds.get(id.toLowerCase()));
    }

    public Collection<GuildDefinition> allGuilds() {
        return guilds.values();
    }
}
