package ai.epic.guilds.service;

import static org.assertj.core.api.Assertions.assertThat;

import ai.epic.core.api.inventory.EquipmentSlot;
import ai.epic.core.api.inventory.ItemCosmetics;
import ai.epic.core.api.inventory.ItemStackSnapshot;
import ai.epic.core.api.inventory.Loadout;
import ai.epic.core.api.mannequin.MannequinSkinModel;
import ai.epic.guilds.config.GuildConfigLoader;
import ai.epic.guilds.domain.GuildDefinition;
import ai.epic.guilds.economy.TestEconomy;
import java.io.File;
import java.util.Locale;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.logging.Logger;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.configuration.file.YamlConfiguration;
import ai.epic.guilds.domain.LeaderCustomSkin;
import ai.epic.guilds.domain.MannequinDefinition;
import java.util.Map;
import net.kyori.adventure.key.Key;
import org.bukkit.profile.PlayerTextures;
import org.junit.jupiter.api.Test;

/**
 * Exercises the entire shipped guildmaster roster through the production presentation and loadout
 * mapping. The offline stack limit replaces Paper's native registry read; legacy visual expectations
 * come from the configured guild and item data used by HELGuilds.
 */
class LeaderPresentationMapperTest {
    @Test
    void mapsEveryShippedGuildmasterNameSkinAndDecoratedEquipmentSlot() {
        var config = YamlConfiguration.loadConfiguration(new File("src/main/resources/config.yml"));
        var guilds = new GuildConfigLoader().load(config, TestEconomy.seed()).guilds();
        var mapper = new LeaderPresentationMapper(Logger.getAnonymousLogger(), material -> 64);
        int items = 0, glint = 0, dyed = 0, trimmed = 0;
        assertThat(guilds).hasSize(11);
        for (GuildDefinition guild : guilds.values()) {
            var leader = guild.leader();
            var presentation = mapper.presentation(guild);
            assertThat(leader.description()).isNotBlank();
            assertThat(presentation.displayName()).isEqualTo(plain(leader.name()));
            assertThat(presentation.formattedName()).contains(leader.name());
            assertThat(presentation.primaryVisible()).isTrue();
            assertThat(presentation.secondaryText()).isEmpty();
            var skin = presentation.skinPatch().orElseThrow();
            assertThat(skin.body()).contains(leader.skinTexture().asString());
            assertThat(skin.model()).contains(leader.skinModel() == PlayerTextures.SkinModel.SLIM
                    ? MannequinSkinModel.SLIM : MannequinSkinModel.WIDE);

            Loadout loadout = mapper.loadout(guild);
            assertThat(loadout.minimumInventory()).isEmpty();
            assertThat(loadout.equipment()).hasSize(leader.equipment().size());
            for (var entry : leader.equipment().entrySet()) {
                var expected = entry.getValue();
                EquipmentSlot slot = EquipmentSlot.valueOf(entry.getKey().toUpperCase(Locale.ROOT));
                ItemStackSnapshot item = loadout.equipment().get(slot);
                assertThat(item.key().value()).isEqualTo(expected.material().getKey().asString());
                assertThat(item.amount()).isOne();
                assertThat(item.enchantments()).isEmpty();
                assertThat(item.customName()).contains(plain(expected.name()));
                ItemCosmetics visual = item.cosmetics();
                assertThat(visual.formattedName()).contains(expected.name());
                assertThat(visual.glintOverride()).isEqualTo(expected.glint() ? Optional.of(true) : Optional.empty());
                assertThat(visual.leatherRgb()).isEqualTo(expected.color() == null
                        ? OptionalInt.empty() : OptionalInt.of(expected.color().asRGB()));
                assertThat(visual.trim()).isEqualTo(Optional.ofNullable(expected.trim())
                        .map(trim -> new ItemCosmetics.Trim("minecraft:" + trim.materialKey().toLowerCase(Locale.ROOT),
                                "minecraft:" + trim.patternKey().toLowerCase(Locale.ROOT))));
                items++;
                if (visual.glintOverride().isPresent()) glint++;
                if (visual.leatherRgb().isPresent()) dyed++;
                if (visual.trim().isPresent()) trimmed++;
            }
        }
        assertThat(items).isEqualTo(62);
        assertThat(glint).isEqualTo(31);
        assertThat(dyed).isEqualTo(20);
        assertThat(trimmed).isEqualTo(19);
    }

    private static String plain(String name) {
        return PlainTextComponentSerializer.plainText().serialize(MiniMessage.miniMessage().deserialize(name));
    }

    @Test
    void customTextureTakesPriorityAndKeepsItsSignature() {
        LeaderPresentationMapper.SkinSource source = LeaderPresentationMapper.skinSource(definition(
                "MinerGM", Key.key("minecraft:entity/player/wide/steve"), new LeaderCustomSkin("dGV4dHVyZQ==", "c2ln")));

        assertThat(source.skin()).hasValueSatisfying(skin -> {
            assertThat(skin.textureValue()).isEqualTo("dGV4dHVyZQ==");
            assertThat(skin.signature()).contains("c2ln");
        });
        assertThat(source.player()).isEmpty();
        assertThat(source.patch()).isEmpty();
    }

    @Test
    void textureAssetBecomesABodyPatchWithoutLookingUpTheProfileName() {
        LeaderPresentationMapper.SkinSource source = LeaderPresentationMapper.skinSource(new MannequinDefinition(
                "<green>Farming Guildmaster</green>", "", "FarmerGM",
                Key.key("minecraft:entity/player/slim/alex"), PlayerTextures.SkinModel.SLIM, null, Map.of()));

        assertThat(source.patch()).hasValueSatisfying(patch -> {
            assertThat(patch.body()).contains("minecraft:entity/player/slim/alex");
            assertThat(patch.model()).contains(MannequinSkinModel.SLIM);
        });
        assertThat(source.skin()).isEmpty();
        assertThat(source.player()).isEmpty();
    }

    @Test
    void profileNameAloneNamesAPlayerSkinAndAnInvalidNameNamesNone() {
        assertThat(LeaderPresentationMapper.skinSource(definition("MinerGM", null, null)).player())
                .hasValueSatisfying(player -> assertThat(player.name()).contains("MinerGM"));
        assertThat(LeaderPresentationMapper.skinSource(definition("Miner Guild Master", null, null)).player())
                .isEmpty();
    }

    private MannequinDefinition definition(String profileName, Key texture, LeaderCustomSkin customSkin) {
        return new MannequinDefinition(
                "<gold>Mining Guildmaster</gold>", "", profileName, texture, PlayerTextures.SkinModel.CLASSIC,
                customSkin, Map.of());
    }
}
