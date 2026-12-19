package ai.epic.guilds.service;

import static org.assertj.core.api.Assertions.assertThat;

import ai.epic.guilds.config.MessageService;
import ai.epic.guilds.domain.GuildDefinition;
import ai.epic.guilds.domain.MannequinDefinition;
import ai.epic.guilds.storage.GuildRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.bukkit.Material;
import org.bukkit.profile.PlayerTextures;
import org.junit.jupiter.api.Test;

/**
 * Covers the progression lore of the guild menu for visitors (a preview, nothing marked unlocked)
 * and members (their stored progress).
 */
class GuildServiceProgressionPreviewTest {
    private final GuildService service = new GuildService(
            new GuildRepository(),
            new MessageService(),
            Clock.fixed(Instant.parse("2026-07-07T12:00:00Z"), ZoneOffset.UTC)
    );

    @Test
    void visitorProgressionLoreExplainsPreview() {
        assertThat(service.progressionStatusLore(guild(), 0, 1, false)).containsExactly(
                "Preview Rank: Miner I",
                "Guild XP: 0",
                "800 Guild XP to Guild Level II after joining.",
                "Join this guild to start earning progress."
        );
    }

    @Test
    void memberProgressionLoreUsesStoredProgress() {
        assertThat(service.progressionStatusLore(guild(), 6_000, 3, true)).containsExactly(
                "Rank: Miner III",
                "Guild XP: 6000",
                "12500 Guild XP to next Guild Level."
        );
    }

    @Test
    void visitorUnlockStatusDoesNotMarkRewardsUnlocked() {
        assertThat(service.progressionUnlockStatus(false, 0, 1))
                .isEqualTo("Preview: unlocks at Guild Level I");
        assertThat(service.progressionUnlockStatus(true, 3, 2)).isEqualTo("Unlocked");
    }

    private GuildDefinition guild() {
        return new GuildDefinition(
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
                new MannequinDefinition("Leader", "", "", null, PlayerTextures.SkinModel.CLASSIC, null, Map.of())
        );
    }
}
