package ai.epic.guilds.domain;

import java.util.Comparator;
import java.util.Map;

public final class Leveling {
    private Leveling() {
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
