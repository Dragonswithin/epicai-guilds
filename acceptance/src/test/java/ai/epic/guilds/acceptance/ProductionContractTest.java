package ai.epic.guilds.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import ai.epic.guilds.spi.MutationBoundary;
import ai.epic.guilds.storage.AtomicBenefitReceipt;
import ai.epic.guilds.storage.GuildRepository;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Catches drift between three owners that only meet on a live server: the shipped plugin, this
 * harness and the Python matrix. Gradle runs tests from {@code acceptance/}, so the repository
 * root is the parent directory.
 */
class ProductionContractTest {
    private static final Path ROOT = Path.of("").toAbsolutePath().getParent();
    /** Columns the matrix reads off rows, which no {@code *_COLUMNS} tuple there declares. */
    private static final Map<String, Set<String>> MATRIX_ROW_KEYS = Map.of(
            "paid_membership_receipts", Set.of("operation_id", "state", "target_guild_id"),
            "assignment_turn_in_receipts", Set.of("operation_id", "state", "expected_guild_id"),
            "kit_package_unpack_receipts", Set.of("operation_id", "state"),
            "atomic_benefit_receipts", Set.of(
                    "operation_id", "state", "player_sequence", "guild_id", "subject", "variant",
                    "shop_quantity", "boost_date", "player_data_ambiguous"),
            "paid_membership_receipt_debits", Set.of("operation_id", "material", "amount"),
            "paid_membership_receipt_stock", Set.of("operation_id", "material", "amount"),
            "assignment_turn_in_receipt_deliveries",
                    Set.of("operation_id", "assignment_id", "new_progress"),
            "assignment_turn_in_receipt_delivery_items", Set.of("operation_id", "material", "amount"),
            "assignment_turn_in_receipt_stock",
                    Set.of("operation_id", "material", "potion_type", "amount"),
            "guild_potion_stock", Set.of("guild_id", "material", "potion_type", "amount")
    );
    private static final Map<String, String> MATRIX_COLUMN_TUPLES = Map.of(
            "PLAYER_COLUMNS", "players",
            "ASSIGNMENT_COLUMNS", "assignments",
            "STREAK_COLUMNS", "assignment_streaks",
            "KIT_COLUMNS", "kit_cooldowns",
            "BOOST_COLUMNS", "boost_uses"
    );

    @TempDir
    Path dataFolder;

    @Test
    void armKindsAreExactlyTheProductionReceiptKinds() {
        assertThat(CheckpointArm.BENEFIT_KINDS).isEqualTo(Arrays.stream(AtomicBenefitReceipt.Kind.values())
                .map(Enum::name)
                .collect(Collectors.toSet()));
    }

    @Test
    void theMatrixNamesEveryBoundaryAndEveryKind() throws IOException {
        String matrix = Files.readString(ROOT.resolve("scripts/guilds_acceptance_matrix.py"));

        for (MutationBoundary boundary : MutationBoundary.values()) {
            assertThat(matrix).contains("\"" + boundary.name() + "\"");
        }
        for (String kind : CheckpointArm.BENEFIT_KINDS) {
            assertThat(matrix).contains("\"" + kind + "\"");
        }
    }

    @Test
    void markerKeysAreTheOnesGuildServiceWrites() throws IOException {
        String service = Files.readString(
                ROOT.resolve("src/main/java/ai/epic/guilds/service/GuildService.java"));

        assertThat(service).contains(
                "\"" + PlayerDataMarkers.PAID + "\"",
                "\"" + PlayerDataMarkers.ASSIGNMENT + "\"",
                "\"" + PlayerDataMarkers.BENEFIT + "\"",
                "\"" + PlayerDataMarkers.KIT_PACKAGE + "\"");
    }

    @Test
    void everyColumnTheMatrixReadsExistsInTheRealSchema() throws Exception {
        GuildRepository repository = new GuildRepository();
        repository.open(dataFolder.toFile());
        String matrix = Files.readString(ROOT.resolve("scripts/guilds_acceptance_matrix.py"));
        try (Connection connection =
                DriverManager.getConnection("jdbc:sqlite:" + dataFolder.resolve("guilds.db"))) {
            for (Map.Entry<String, Set<String>> table : MATRIX_ROW_KEYS.entrySet()) {
                assertThat(columns(connection, table.getKey())).containsAll(table.getValue());
            }
            for (Map.Entry<String, String> tuple : MATRIX_COLUMN_TUPLES.entrySet()) {
                Matcher declared = Pattern.compile(tuple.getKey() + " = \\(([^)]*)\\)").matcher(matrix);
                assertThat(declared.find()).isTrue();
                Set<String> named = Pattern.compile("\"(\\w+)\"").matcher(declared.group(1))
                        .results().map(match -> match.group(1)).collect(Collectors.toSet());
                assertThat(named).isNotEmpty();
                assertThat(columns(connection, tuple.getValue())).containsAll(named);
            }
        } finally {
            repository.close();
        }
    }

    private static Set<String> columns(Connection connection, String table) throws SQLException {
        Set<String> columns = new HashSet<>();
        try (ResultSet rows = connection.createStatement()
                .executeQuery("PRAGMA table_info(" + table + ")")) {
            while (rows.next()) {
                columns.add(rows.getString("name"));
            }
        }
        return columns;
    }

    @Test
    void theMarkerNamespaceIsTheShippedPluginName() throws IOException {
        String descriptor = Files.readString(ROOT.resolve("src/main/resources/plugin.yml"));

        assertThat(descriptor).containsPattern("(?m)^name: EpicAI-Guilds$");
        assertThat(PlayerDataMarkers.NAMESPACE).isEqualTo("epicai-guilds");
    }

    @Test
    void theHarnessDescriptorNamesWhatCoresAllowlistMustCarry() throws IOException {
        String descriptor = Files.readString(ROOT.resolve("acceptance/src/main/resources/plugin.yml"));

        assertThat(descriptor).containsPattern("(?m)^name: EpicAI-GuildsAcceptance$");
        assertThat(descriptor).contains("depend:\n  - EpicAI-Guilds\n");
    }
}
