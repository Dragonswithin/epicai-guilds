package ai.epic.guilds.chat;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.InputStream;
import org.bukkit.plugin.PluginDescriptionFile;
import org.junit.jupiter.api.Test;

/**
 * Verifies the packaged Bukkit descriptor schedules Guilds after an installed EssentialsChat
 * renderer and allows Guilds to start on servers using Paper's default renderer.
 */
final class GuildChatLoadOrderTest {
    @Test
    void essentialsChatIsAnOptionalPredecessor() throws Exception {
        try (InputStream descriptor = getClass().getResourceAsStream("/plugin.yml")) {
            assertThat(descriptor).isNotNull();
            PluginDescriptionFile plugin = new PluginDescriptionFile(descriptor);

            assertThat(plugin.getSoftDepend()).contains("EssentialsChat");
            assertThat(plugin.getDepend()).doesNotContain("EssentialsChat");
            assertThat(plugin.getLoadBefore()).doesNotContain("EssentialsChat");
        }
    }
}
