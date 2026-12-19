package ai.epic.guilds.service;

import static org.assertj.core.api.Assertions.assertThat;

import ai.epic.guilds.config.MessageService;
import ai.epic.guilds.domain.GuildCatalog;
import ai.epic.guilds.domain.GuildDefinition;
import ai.epic.guilds.domain.ItemAmount;
import ai.epic.guilds.domain.MannequinDefinition;
import ai.epic.guilds.domain.PotionStockEntry;
import ai.epic.guilds.storage.GuildRepository;
import java.io.File;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.bukkit.Material;
import org.bukkit.potion.PotionType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Covers {@code GuildService}'s trusted shop stock read: the shop currency is never reported as
 * material stock.
 */
class GuildServiceTrustedApiTest {
    @TempDir
    File tempDir;

    @Test
    void trustedShopStockExcludesCurrencyFromMaterialStock() {
        GuildRepository repository = new GuildRepository();
        repository.open(tempDir);
        try {
            GuildService service = new GuildService(
                    repository,
                    new MessageService(),
                    Clock.fixed(Instant.parse("2026-06-13T12:00:00Z"), ZoneOffset.UTC)
            );
            service.setCatalog(catalog());
            service.setEconomy(ai.epic.guilds.economy.TestEconomy.seedEconomy());

            final GuildService.TrustedResult<?>[] result = new GuildService.TrustedResult<?>[1];
            service.trustedAddShopStock(
                    "miner",
                    List.of(new ItemAmount(Material.DIAMOND, 5), new ItemAmount(Material.STONE, 64)),
                    List.of(new PotionStockEntry(Material.POTION, PotionType.SWIFTNESS, 2)),
                    response -> result[0] = response
            );

            assertThat(result[0].success()).isTrue();
            assertThat(repository.guildStock("miner")).containsExactly(Map.entry(Material.STONE, 64));
            assertThat(repository.guildPotionStock("miner"))
                    .containsExactly(new PotionStockEntry(Material.POTION, PotionType.SWIFTNESS, 2));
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
                4,
                Duration.ofHours(24),
                4.5,
                Duration.ofSeconds(30),
                true,
                true,
                Duration.ofSeconds(5),
                List.of(2, 4, 6, 8),
                5,
                0.5D,
                Material.DIAMOND
        );
    }
}
