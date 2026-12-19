package ai.epic.guilds.service;

import static org.assertj.core.api.Assertions.assertThat;

import ai.epic.guilds.domain.GuildDefinition;
import ai.epic.guilds.domain.LeaderRecord;
import ai.epic.guilds.domain.MannequinDefinition;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;

/**
 * Covers the guildmaster map marker text: marker ids normalise unsafe guild-id characters, and
 * details escape guild names and show block coordinates.
 */
class GuildMapMarkerFormatterTest {
    @Test
    void markerIdNormalizesUnsafeGuildIdCharacters() {
        assertThat(GuildMapMarkerFormatter.markerId("Mining Guild!"))
                .isEqualTo("guildmaster-mining_guild_");
    }

    @Test
    void markerDetailEscapesGuildNamesAndIncludesBlockCoordinates() {
        GuildDefinition guild = guild("<gold>Mining & Delving Guild");
        LeaderRecord leader = new LeaderRecord(
                7L,
                "miner",
                "world",
                "minecraft:overworld",
                12.9D,
                64.0D,
                -8.1D,
                0F,
                0F,
                null,
                null,
                Instant.EPOCH
        );

        assertThat(GuildMapMarkerFormatter.markerDetail(guild, leader))
                .contains("&lt;gold&gt;Mining &amp; Delving Guild")
                .contains("X: 12 Y: 64 Z: -9");
    }

    private GuildDefinition guild(String name) {
        return new GuildDefinition(
                "miner",
                name,
                "Miner",
                Material.DIAMOND_PICKAXE,
                Map.of(1, 0),
                List.of(),
                List.of(),
                List.of(),
                Map.of(),
                java.util.Set.of(),
                java.util.Set.of(),
                List.of(),
                new MannequinDefinition("Guildmaster", "", "", null, null, null, Map.of())
        );
    }
}
