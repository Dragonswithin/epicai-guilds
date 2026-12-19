package ai.epic.guilds.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.junit.jupiter.api.Test;

class LevelingTest {
    private final Map<Integer, Integer> thresholds = Map.of(
            1, 0,
            2, 1100,
            3, 6800,
            4, 25000,
            5, 97000
    );

    @Test
    void calculatesLevelFromThresholds() {
        assertThat(Leveling.levelForXp(thresholds, 0)).isEqualTo(1);
        assertThat(Leveling.levelForXp(thresholds, 1_099)).isEqualTo(1);
        assertThat(Leveling.levelForXp(thresholds, 1_100)).isEqualTo(2);
        assertThat(Leveling.levelForXp(thresholds, 25_001)).isEqualTo(4);
        assertThat(Leveling.levelForXp(thresholds, 50_000)).isEqualTo(4);
        assertThat(Leveling.levelForXp(thresholds, 97_000)).isEqualTo(5);
    }

    @Test
    void reportsXpRemainingToNextLevel() {
        assertThat(Leveling.xpForNextLevel(thresholds, 6_700)).isEqualTo(100);
        assertThat(Leveling.xpForNextLevel(thresholds, 50_000)).isEqualTo(47_000);
        assertThat(Leveling.xpForNextLevel(thresholds, 97_000)).isZero();
    }
}
