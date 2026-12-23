package ai.epic.guilds.domain;

import java.util.Comparator;
import java.util.Map;

/**
 * Guild Level arithmetic over one guild's level thresholds, which map each Guild Level to the Guild
 * XP it starts at. Pure: the thresholds come from {@link GuildDefinition#levelThresholds()} and the
 * XP from {@link PlayerGuildState}.
 */
public final class Leveling {
    private Leveling() {
    }

    /**
     * Where a member stands between two Guild Levels: what the guild status, the menus and the AI
     * tools show.
     *
     * @param xpIntoLevel Guild XP earned since the current Guild Level began
     * @param levelSpanXp Guild XP between the stored Guild Level and the next one, 0 at the last
     * @param xpToNextLevel Guild XP still missing for the next Guild Level, 0 at the last
     */
    public record Progress(int xpIntoLevel, int levelSpanXp, int xpToNextLevel) {
        /** Whether no higher Guild Level is left to reach. */
        public boolean maxLevelReached() {
            return xpToNextLevel == 0;
        }
    }

    /**
     * Reads a member's progress.
     *
     * @param thresholds the guild's level thresholds
     * @param xp the member's Guild XP
     * @param level the member's stored Guild Level
     * @return the progress towards the next Guild Level
     */
    public static Progress progress(Map<Integer, Integer> thresholds, int xp, int level) {
        int currentThreshold = thresholds.getOrDefault(level, 0);
        int nextThreshold = thresholds.getOrDefault(level + 1, currentThreshold);
        return new Progress(
                xpIntoCurrentLevel(thresholds, xp),
                Math.max(0, nextThreshold - currentThreshold),
                xpForNextLevel(thresholds, xp)
        );
    }

    public static int levelForXp(Map<Integer, Integer> thresholds, int xp) {
        int normalizedXp = Math.max(0, xp);
        return thresholds.entrySet().stream()
                .filter(entry -> normalizedXp >= entry.getValue())
                .map(Map.Entry::getKey)
                .max(Comparator.naturalOrder())
                .orElse(1);
    }

    public static int xpIntoCurrentLevel(Map<Integer, Integer> thresholds, int xp) {
        int level = levelForXp(thresholds, xp);
        return Math.max(0, xp - thresholds.getOrDefault(level, 0));
    }

    public static int xpForNextLevel(Map<Integer, Integer> thresholds, int xp) {
        int level = levelForXp(thresholds, xp);
        return thresholds.entrySet().stream()
                .filter(entry -> entry.getKey() > level)
                .map(Map.Entry::getValue)
                .min(Comparator.naturalOrder())
                .map(nextThreshold -> Math.max(0, nextThreshold - xp))
                .orElse(0);
    }
}
