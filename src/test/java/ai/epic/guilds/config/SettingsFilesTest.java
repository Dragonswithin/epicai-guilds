package ai.epic.guilds.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Covers what {@link SettingsFiles} finds different between two readings of the settings files, which
 * files it refuses, and that {@link MessageService} keeps its messages when it refuses new ones.
 */
class SettingsFilesTest {
    @TempDir
    Path folder;

    @Test
    void namesEveryValueThatDiffersByFileAndPath() throws Exception {
        write("config.yml", "settings:\n  count: 4\n  materials: [COAL, IRON]\n  gone: true\nguilds:\n  miner:\n    name: Mining\n");
        write("messages.yml", "hello: Hi\nsame: yes\n");
        SettingsFiles old = SettingsFiles.read(folder);
        write("config.yml", "guilds:\n  miner:\n    name: Mining\n    trades: [{item: COAL, amount: 2}]\n"
                + "settings:\n  materials: [IRON, COAL]\n  count: 5\n");
        write("messages.yml", "same: yes\nhello: Hello\n");
        SettingsFiles next = SettingsFiles.read(folder);

        List<SettingChange> changes = old.changesTo(next);

        assertThat(changes).containsExactly(
                new SettingChange("config.yml", "guilds.miner.trades", null, List.of(Map.of("item", "COAL", "amount", 2))),
                new SettingChange("config.yml", "settings.count", 4, 5),
                new SettingChange("config.yml", "settings.gone", true, null),
                new SettingChange("config.yml", "settings.materials", List.of("COAL", "IRON"), List.of("IRON", "COAL")),
                new SettingChange("messages.yml", "hello", "Hi", "Hello"));
        assertThat(old.valuesAt(changes.subList(1, 5))).isEqualTo(Map.of(
                "config.yml", Map.of("settings.count", 4, "settings.gone", true, "settings.materials", List.of("COAL", "IRON")),
                "messages.yml", Map.of("hello", "Hi")));
        assertThat(next.valuesAt(changes).get("config.yml")).asInstanceOf(
                org.assertj.core.api.InstanceOfAssertFactories.MAP).containsEntry("settings.gone", null);
        assertThat(next.changesTo(SettingsFiles.read(folder))).isEmpty();
    }

    @Test
    void leavesOutWhatOnlyAServerStartReads() throws Exception {
        write("config.yml", "config-version: 34\nai-tools:\n  access: \"off\"\n");
        write("messages.yml", "messages-version: 5\n");
        SettingsFiles old = SettingsFiles.read(folder);
        write("config.yml", "config-version: 99\nai-tools:\n  access: \"full\"\nsettings: {}\n");
        write("messages.yml", "messages-version: 99\n");

        assertThat(old.changesTo(SettingsFiles.read(folder))).isEmpty();
    }

    @Test
    void refusesAFileThatIsNoYamlAndTakesAMissingOneAsEmpty() throws Exception {
        SettingsFiles missing = SettingsFiles.read(folder);
        assertThat(missing.config().getKeys(false)).isEmpty();
        assertThat(missing.config().getInt("settings.assignment-count")).as("the bundled file is behind it").isEqualTo(4);

        for (String file : Arrays.asList("config.yml", "messages.yml")) {
            write(file, "broken: [\n");
            assertThatThrownBy(() -> SettingsFiles.read(folder)).isInstanceOf(ConfigLoadException.class)
                    .hasMessageStartingWith(file + " is not valid YAML: ").hasMessageContaining("line 2");
            Files.delete(folder.resolve(file));
        }
        Files.createDirectory(folder.resolve("config.yml"));
        assertThatThrownBy(() -> SettingsFiles.read(folder)).isInstanceOf(ConfigLoadException.class)
                .hasMessageStartingWith("config.yml could not be read: ");
    }

    @Test
    void messagesStayAsTheyWereWhenTheNewPrefixIsNoMiniMessage() throws Exception {
        MessageService messages = new MessageService();
        write("messages.yml", "prefix: '<gold>G</gold> '\nhello: Hi\n");
        messages.load(SettingsFiles.read(folder).messages());
        write("messages.yml", "prefix: '\u00a76G '\nhello: Hello\n");

        assertThatThrownBy(() -> messages.load(SettingsFiles.read(folder).messages())).isInstanceOf(ConfigLoadException.class)
                .hasMessageStartingWith("messages.yml has a prefix that is not valid MiniMessage: ");

        assertThat(PlainTextComponentSerializer.plainText().serialize(messages.render("hello", Map.of()))).isEqualTo("G Hi");
    }

    private void write(String file, String text) throws Exception {
        Files.writeString(folder.resolve(file), text);
    }
}
