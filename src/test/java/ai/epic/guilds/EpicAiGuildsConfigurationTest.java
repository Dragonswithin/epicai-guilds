package ai.epic.guilds;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ai.epic.guilds.config.ConfigLoadException;
import ai.epic.guilds.config.PreparedReload;
import ai.epic.guilds.config.SettingsFiles;
import ai.epic.guilds.domain.GuildCatalog;
import ai.epic.guilds.economy.TestEconomy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Covers how {@link EpicAiGuildsConfiguration} loads the installed files at a start and prepares a
 * reload: both refuse the same files, and nothing takes effect before the whole reload is made.
 */
class EpicAiGuildsConfigurationTest {
    @TempDir
    Path folder;

    private final List<GuildCatalog> passedOn = new ArrayList<>();
    private EpicAiGuildsConfiguration configuration;

    @BeforeEach
    void start() {
        configuration = installed();
        configuration.load(TestEconomy.seedEconomy());
    }

    @Test
    void aReloadTakesEffectOnlyWhenItIsMade() throws Exception {
        edit("config.yml", "  assignment-count: 4\n", "  assignment-count: 3\n");
        edit("messages.yml", "player-only: \"<red>Only players", "player-only: \"<red>Just players");
        SettingsFiles before = configuration.loaded();

        PreparedReload reload = configuration.prepareReload(TestEconomy.seedEconomy(), passedOn::add);

        assertThat(reload.changes()).extracting(change -> change.file() + " " + change.path())
                .containsExactly("config.yml settings.assignment-count", "messages.yml player-only");
        assertThat(configuration.loaded()).isSameAs(before);
        assertThat(said("player-only")).contains("Only players");
        assertThat(passedOn).isEmpty();

        reload.make().run();

        assertThat(configuration.loaded().changesTo(SettingsFiles.read(folder))).isEmpty();
        assertThat(said("player-only")).contains("Just players");
        assertThat(passedOn).singleElement().extracting(GuildCatalog::assignmentCount).isEqualTo(3);
    }

    @Test
    void aStartAndAReloadRefuseTheSameFilesAndTheReloadKeepsWhatThereWas() throws Exception {
        SettingsFiles before = configuration.loaded();
        for (String[] broken : new String[][] {
                {"config.yml", "\nsettings:\n", "\nsettings: [\n"},
                {"config.yml", "\n  1: 0\n", "\n  1: 5\n"},
                {"messages.yml", "\nplayer-only: \"", "\nplayer-only: [\""},
                {"messages.yml", "\nprefix: \"", "\nprefix: \"\u00a76"}}) {
            Path file = folder.resolve(broken[0]);
            String sound = Files.readString(file);
            // The other file is valid and changed, and must not take effect alone.
            Path other = folder.resolve(broken[0].equals("config.yml") ? "messages.yml" : "config.yml");
            String otherSound = Files.readString(other);
            Files.writeString(other, otherSound + "\nextra: here\n");
            edit(broken[0], broken[1], broken[2]);

            assertThatThrownBy(() -> configuration.prepareReload(TestEconomy.seedEconomy(), passedOn::add))
                    .as(broken[2]).isInstanceOf(ConfigLoadException.class);
            assertThatThrownBy(() -> installed().load(TestEconomy.seedEconomy()))
                    .as(broken[2]).isInstanceOf(ConfigLoadException.class);
            assertThat(configuration.loaded()).isSameAs(before);
            Files.writeString(file, sound);
            Files.writeString(other, otherSound);
        }
        assertThat(said("player-only")).contains("[Guilds] Only players");
        assertThat(passedOn).isEmpty();
    }

    private EpicAiGuildsConfiguration installed() {
        EpicAiGuildsConfiguration installed = new EpicAiGuildsConfiguration(folder,
                name -> getClass().getResourceAsStream("/" + name), new RecordedLog().logger(), Clock.systemUTC());
        installed.initialize();
        return installed;
    }

    private String said(String message) {
        return PlainTextComponentSerializer.plainText().serialize(configuration.messages().render(message, Map.of()));
    }

    private void edit(String file, String from, String to) throws Exception {
        String text = Files.readString(folder.resolve(file));
        assertThat(text).containsOnlyOnce(from);
        Files.writeString(folder.resolve(file), text.replace(from, to));
    }
}
