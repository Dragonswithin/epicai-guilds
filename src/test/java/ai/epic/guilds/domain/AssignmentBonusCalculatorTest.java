package ai.epic.guilds.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;

class AssignmentBonusCalculatorTest {
    @Test
    void completionBonusUsesTaskOrdinalWithinCurrentAssignmentSet() {
        List<Integer> bonuses = List.of(5, 10, 15);

        assertThat(AssignmentBonusCalculator.completionBonus(bonuses, 0, 1)).isEqualTo(5);
        assertThat(AssignmentBonusCalculator.completionBonus(bonuses, 1, 1)).isEqualTo(10);
        assertThat(AssignmentBonusCalculator.completionBonus(bonuses, 0, 3)).isEqualTo(30);
    }

    @Test
    void completionBonusRepeatsLastValueWhenMoreTasksExistThanConfiguredBonuses() {
        assertThat(AssignmentBonusCalculator.completionBonus(List.of(5, 10), 1, 3)).isEqualTo(30);
    }

    @Test
    void completionBonusRejectsIntegerOverflow() {
        assertThatThrownBy(() -> AssignmentBonusCalculator.completionBonus(
                List.of(Integer.MAX_VALUE), 0, 2))
                .isInstanceOf(ArithmeticException.class);
    }

    @Test
    void streakBonusAppliesSmallPercentToTaskXpAndCompletionBonus() {
        assertThat(AssignmentBonusCalculator.streakBonus(250, 30, 5, 1D)).isEqualTo(14);
    }

    @Test
    void streakBonusRejectsBaseAndResultOverflow() {
        assertThatThrownBy(() -> AssignmentBonusCalculator.streakBonus(
                Integer.MAX_VALUE, 1, 1, 1D))
                .isInstanceOf(ArithmeticException.class);
        assertThatThrownBy(() -> AssignmentBonusCalculator.streakBonus(
                Integer.MAX_VALUE, 0, 5, 100D))
                .isInstanceOf(ArithmeticException.class);
    }
}
