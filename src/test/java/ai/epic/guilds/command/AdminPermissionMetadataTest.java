package ai.epic.guilds.command;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class AdminPermissionMetadataTest {
    @Test
    void adminCommandUsesAdminPermissionByDefaultForOps() throws IOException {
        String pluginYml = resourceText("plugin.yml");

        assertThat(pluginYml).contains(
                "epicaiguilds:",
                "permission: " + AdminAccess.PERMISSION,
                AdminAccess.PERMISSION + ":",
                "default: op");
    }

    @Test
    void guildCommandIsAvailableForPlayerMenu() throws IOException {
        String pluginYml = resourceText("plugin.yml");
        String guildCommand = pluginYml.substring(pluginYml.indexOf("  guild:"), pluginYml.indexOf("  epicaiguilds:"));

        assertThat(guildCommand)
                .contains("usage: /guild")
                .contains("player guild menu")
                .doesNotContain("permission: " + AdminAccess.PERMISSION);
    }

    private String resourceText(String resourceName) throws IOException {
        try (InputStream inputStream = getClass().getClassLoader().getResourceAsStream(resourceName)) {
            assertThat(inputStream).as(resourceName + " is packaged as a test resource").isNotNull();
            return new String(inputStream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
