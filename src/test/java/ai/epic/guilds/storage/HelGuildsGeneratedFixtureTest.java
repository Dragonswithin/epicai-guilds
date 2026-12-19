/*
 * Runs the real local fixture generator and real SQLite importer together, without a server.
 * Proves every imported legacy column/key survives, startup metadata is preserved, old guild
 * ids migrate, a second import refuses, and the source bytes remain unchanged. The generated
 * source exists only below build/ and is deleted after the repository and all connections close.
 */
package ai.epic.guilds.storage;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.sqlite.SQLiteConfig;

class HelGuildsGeneratedFixtureTest {
    @TempDir
    Path targetFolder;

    @Test
    void generatedRehearsalDataImportsExactlyAndSurvivesReopening() throws Exception {
        Path fixture = Path.of("build", "tmp", "guilds-import-fixture-" + UUID.randomUUID()).toAbsolutePath();
        GuildRepository repository = new GuildRepository();
        Process generator = null;
        try {
            generator = new ProcessBuilder("python3", "-B", "scripts/guilds_import_fixture.py",
                    "--output-dir", fixture.toString(), "--world-name", "flat", "--world-key", "epicai:flat",
                    "--anchor", "2424.5", "65", "2184.5", "--at", "2026-11-17T00:00:00Z")
                    .redirectErrorStream(true).start();
            assertThat(generator.waitFor(10, TimeUnit.SECONDS)).as("local fixture generator completed").isTrue();
            String output = new String(generator.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertThat(generator.exitValue()).as(output).isZero();

            Path source = fixture.resolve("HELGuilds/helguilds.db");
            byte[] original = Files.readAllBytes(source);
            Instant now = Instant.parse("2026-11-17T00:00:00Z");
            UUID previousWorld = UUID.fromString("00000000-0000-0000-0000-0000000000bc");
            repository.open(targetFolder.toFile());
            repository.clearWorldBoundData("epicai:flat", Set.of(previousWorld), now);

            HelGuildsImportReport preview = repository.inspectHelGuildsImport(source);
            assertThat(preview.blockers()).isEmpty();
            assertThat(preview.totalSourceRows()).isEqualTo(14);
            HelGuildsImportReport result = repository.importHelGuilds(source, now);
            assertThat(result.applied()).isTrue();
            assertThat(result.legacyLeaderEntities()).hasSize(1);
            try (Connection legacy = readOnly(source);
                 Connection target = readOnly(targetFolder.resolve("guilds.db"))) {
                for (var table : HelGuildsDatabaseImport.TABLES.entrySet()) {
                    List<String> columns = table.getValue().stream().filter(column -> !column.equals("entity_uuid")).toList();
                    String selected = String.join(",", columns);
                    String query = "SELECT " + selected + " FROM " + table.getKey() + " ORDER BY " + selected;
                    assertThat(rows(target, query, columns.size())).as(table.getKey())
                            .isEqualTo(rows(legacy, query, columns.size()));
                }
            }
            assertThat(repository.leaders()).singleElement().satisfies(leader -> assertThat(leader.id()).isEqualTo(7001));
            assertThat(Files.readAllBytes(source)).containsExactly(original);
            assertThat(repository.importHelGuilds(source, now).applied()).isFalse();
            repository.close();

            repository.open(targetFolder.toFile());
            assertThat(repository.helGuildsImportRecorded()).isTrue();
            assertThat(repository.handledWorldReplacements()).containsEntry("epicai:flat", Set.of(previousWorld));
            repository.renameGuildId("fisher", "angler");
            repository.renameGuildId("lumberjack", "forester");
            assertThat(repository.findPlayer(offlineId("GuildOldFish")).guildId()).isEqualTo("angler");
            assertThat(repository.findPlayer(offlineId("GuildOldWood")).guildId()).isEqualTo("forester");
        } finally {
            if (generator != null && generator.isAlive()) {
                generator.destroyForcibly().waitFor();
            }
            repository.close();
            if (Files.exists(fixture)) {
                try (var files = Files.walk(fixture)) {
                    for (Path path : files.sorted(Comparator.reverseOrder()).toList()) {
                        Files.delete(path);
                    }
                }
            }
        }
    }

    private static Connection readOnly(Path database) throws Exception {
        SQLiteConfig config = new SQLiteConfig();
        config.setReadOnly(true);
        return config.createConnection("jdbc:sqlite:" + database.toAbsolutePath());
    }

    private static List<List<Object>> rows(Connection connection, String sql, int columns) throws Exception {
        List<List<Object>> rows = new ArrayList<>();
        try (Statement statement = connection.createStatement(); ResultSet result = statement.executeQuery(sql)) {
            while (result.next()) {
                List<Object> row = new ArrayList<>();
                for (int column = 1; column <= columns; column++) {
                    row.add(result.getObject(column));
                }
                rows.add(row);
            }
        }
        return rows;
    }

    private static UUID offlineId(String name) {
        return UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8));
    }
}
