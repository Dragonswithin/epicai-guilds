package ai.epic.guilds.service;

import static org.assertj.core.api.Assertions.assertThat;

import ai.epic.guilds.config.MessageService;
import ai.epic.guilds.domain.GuildCatalog;
import ai.epic.guilds.domain.GuildDefinition;
import ai.epic.guilds.domain.MannequinDefinition;
import ai.epic.guilds.storage.GuildRepository;
import java.io.File;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Covers recalculating stored Guild Levels from the current thresholds without changing a player's
 * Guild XP.
 */
class GuildServiceLevelRecalculationTest {
    @TempDir
    File tempDir;

    @Test
    void recalculatesStoredLevelsFromCurrentThresholdsWithoutChangingXp() {
        GuildRepository repository = new GuildRepository();
        repository.open(tempDir);
        try {
            UUID playerId = UUID.randomUUID();
            Instant now = Instant.parse("2026-05-04T12:00:00Z");
            repository.joinGuild(playerId, "Sam", "miner", now);
            repository.setProgress(playerId, 6_000, 1, now);

            GuildService service = new GuildService(
                    repository,
                    new MessageService(),
                    Clock.fixed(now.plusSeconds(10), ZoneOffset.UTC)
            );
            service.setCatalog(catalog());
            service.setEconomy(ai.epic.guilds.economy.TestEconomy.seedEconomy());

            assertThat(service.recalculateStoredLevels()).isEqualTo(1);
            assertThat(repository.findPlayer(playerId).xp()).isEqualTo(6_000);
            assertThat(repository.findPlayer(playerId).level()).isEqualTo(3);
        } finally {
            repository.close();
        }
    }

    private GuildCatalog catalog() {
        GuildDefinition guild = new GuildDefinition(
                "miner",
                "Mining",
                "Miner",
                Material.DIAMOND_PICKAXE,
                Map.of(1, 0, 2, 800, 3, 5_000, 4, 18_500, 5, 50_000),
                List.of(),
                List.of(),
                List.of(),
                Map.of(),
                java.util.Set.of(),
                java.util.Set.of(),
                List.of(),
                new MannequinDefinition("Leader", "", "", null, org.bukkit.profile.PlayerTextures.SkinModel.CLASSIC, null, Map.of())
        );
        return new GuildCatalog(
                Map.of("miner", guild),
                3,
                Duration.ofHours(24),
                4.5,
                Duration.ofSeconds(30),
                true,
                true,
                Duration.ofSeconds(5),
                List.of(2, 3, 5),
                5,
                0.5D,
                Material.DIAMOND
        );
    }
}
