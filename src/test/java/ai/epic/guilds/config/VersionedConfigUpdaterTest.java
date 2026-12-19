package ai.epic.guilds.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class VersionedConfigUpdaterTest {
    @TempDir
    File tempDir;

    @Test
    void createsMissingVersionedConfigFromBundledDefault() throws Exception {
        VersionedConfigUpdater updater = updater();
        File target = new File(tempDir, "config.yml");

        VersionedConfigUpdater.UpdateResult result = updater.update(
                target,
                "config.yml",
                resource("""
                        config-version: 2
                        settings:
                          value: true
                        """),
                "config-version"
        );

        assertThat(result.created()).isTrue();
        assertThat(result.bundledVersion()).isEqualTo(2);
        assertThat(Files.readString(target.toPath())).contains("config-version: 2");
    }

    @Test
    void replacesOldVersionAndKeepsBackup() throws Exception {
        VersionedConfigUpdater updater = updater();
        File target = new File(tempDir, "config.yml");
        Files.writeString(target.toPath(), """
                config-version: 1
                settings:
                  old-value: true
                """);

        VersionedConfigUpdater.UpdateResult result = updater.update(
                target,
                "config.yml",
                resource("""
                        config-version: 2
                        settings:
                          new-value: true
                        """),
                "config-version"
        );

        assertThat(result.changed()).isTrue();
        assertThat(result.previousVersion()).isEqualTo(1);
        assertThat(result.backupFile()).exists();
        assertThat(Files.readString(target.toPath())).contains("new-value: true").doesNotContain("old-value");
        assertThat(Files.readString(result.backupFile().toPath())).contains("old-value: true");
    }

    @Test
    void leavesCurrentVersionUntouched() throws Exception {
        VersionedConfigUpdater updater = updater();
        File target = new File(tempDir, "config.yml");
        Files.writeString(target.toPath(), """
                config-version: 2
                settings:
                  custom-value: true
                """);

        VersionedConfigUpdater.UpdateResult result = updater.update(
                target,
                "config.yml",
                resource("""
                        config-version: 2
                        settings:
                          bundled-value: true
                        """),
                "config-version"
        );

        assertThat(result.changed()).isFalse();
        assertThat(Files.readString(target.toPath())).contains("custom-value: true").doesNotContain("bundled-value");
    }

    private VersionedConfigUpdater updater() {
        return new VersionedConfigUpdater(Clock.fixed(Instant.parse("2026-05-07T12:00:00Z"), ZoneOffset.UTC));
    }

    private ByteArrayInputStream resource(String value) {
        return new ByteArrayInputStream(value.getBytes(StandardCharsets.UTF_8));
    }
}
