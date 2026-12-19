package ai.epic.guilds.storage;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ai.epic.guilds.domain.PlayerGuildState;
import java.io.File;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GuildRepositoryLevelRecalculationTest {
    private static final Instant NOW = Instant.parse("2026-07-13T22:00:00Z");
    private static final Map<String, Map<Integer, Integer>> THRESHOLDS = Map.of(
            "miner", Map.of(1, 0, 2, 100, 3, 500)
    );

    @TempDir
    File tempDir;

    private GuildRepository repository;
    private UUID first;
    private UUID second;

    @BeforeEach
    void openRepository() {
        repository = new GuildRepository();
        repository.open(tempDir);
        first = member("First", 150, 1);
        second = member("Second", 600, 1);
    }

    @AfterEach
    void closeRepository() {
        repository.close();
    }

    @Test
    void recalculationCommitsEveryChangedPlayerAndReturnsExactRows() {
        List<PlayerGuildState> changed = repository.recalculateGuildLevels(
                THRESHOLDS, NOW.plusSeconds(1));

        assertThat(changed)
                .extracting(PlayerGuildState::playerUuid)
                .containsExactlyInAnyOrder(first, second);
        assertThat(repository.findPlayer(first).level()).isEqualTo(2);
        assertThat(repository.findPlayer(second).level()).isEqualTo(3);
        assertThat(changed)
                .allSatisfy(state -> assertThat(state.updatedAt()).isEqualTo(NOW.plusSeconds(1)));
    }

    @Test
    void injectedFailureRollsBackEveryPlayerLevel() {
        repository.setTrustedMutationFaultInjector(checkpoint -> {
            if (checkpoint
                    == GuildRepository.TrustedMutationCheckpoint.LEVEL_RECALCULATION_AFTER_PLAYER_WRITE) {
                throw new SQLException("injected recalculation rollback");
            }
        });

        assertThatThrownBy(() -> repository.recalculateGuildLevels(
                THRESHOLDS, NOW.plusSeconds(1)))
                .isInstanceOf(StorageException.class);

        assertThat(repository.findPlayer(first).level()).isEqualTo(1);
        assertThat(repository.findPlayer(second).level()).isEqualTo(1);
    }

    private UUID member(String name, int xp, int level) {
        UUID playerUuid = UUID.randomUUID();
        repository.joinGuild(playerUuid, name, "miner", NOW.minusSeconds(10));
        repository.setProgress(playerUuid, xp, level, NOW);
        return playerUuid;
    }
}
