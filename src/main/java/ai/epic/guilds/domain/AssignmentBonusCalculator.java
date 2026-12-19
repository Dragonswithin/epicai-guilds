package ai.epic.guilds.domain;

import java.util.List;

public final class AssignmentBonusCalculator {
    private AssignmentBonusCalculator() {
    }

    public static int completionBonus(List<Integer> bonuses, int alreadyTurnedIn, int completedNow) {
        if (bonuses.isEmpty() || completedNow <= 0) {
            return 0;
        }
        int bonus = 0;
        for (int index = alreadyTurnedIn; index < alreadyTurnedIn + completedNow; index++) {
            bonus = Math.addExact(
                    bonus,
                    index < bonuses.size() ? bonuses.get(index) : bonuses.getLast()
            );
        }
        return bonus;
    }

    public static int streakBonus(int baseXp, int completionBonus, int streakDays, double percentPerDay) {
        if (streakDays <= 0 || percentPerDay <= 0D) {
            return 0;
        }
        double multiplier = streakDays * percentPerDay / 100D;
        long rounded = Math.round(Math.addExact(baseXp, completionBonus) * multiplier);
        return Math.toIntExact(rounded);
    }
}
