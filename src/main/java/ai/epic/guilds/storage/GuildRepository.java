package ai.epic.guilds.storage;

import ai.epic.guilds.domain.ActiveAssignment;
import ai.epic.guilds.domain.AssignmentBonusCalculator;
import ai.epic.guilds.domain.AssignmentItemAmount;
import ai.epic.guilds.domain.AssignmentStreak;
import ai.epic.guilds.domain.GuildShopClearResult;
import ai.epic.guilds.domain.GuildShopListings;
import ai.epic.guilds.domain.GuildWorkPlacement;
import ai.epic.guilds.domain.ItemAmount;
import ai.epic.guilds.domain.LeaderRecord;
import ai.epic.guilds.domain.LeaderReplacement;
import ai.epic.guilds.domain.Leveling;
import ai.epic.guilds.domain.PlayerGuildState;
import ai.epic.guilds.domain.PlayerRecovery;
import ai.epic.guilds.domain.PotionStockEntry;
import ai.epic.guilds.domain.TaskDefinition;
import ai.epic.guilds.domain.TaskType;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.EntityType;
import org.bukkit.potion.PotionType;

/**
 * SQLite persistence for EpicAI Guilds in {@code guilds.db} under the plugin data folder.
 *
 * <p>{@link #open} creates or upgrades the schema in place and serves it through a one-connection
 * HikariCP pool, so calls on different threads wait for each other; most calls arrive on
 * {@link AsyncGuildRepository}'s single storage thread. It owns player guild state, Assignments,
 * streaks, cooldowns, boosts, perk preferences, leader records, guild stock and work, and the
 * operation and receipt tables behind the atomic mutation contracts in
 * {@code ai.epic.guilds.spi.MutationBoundary}. The one-time HELGuilds import is delegated to
 * {@link HelGuildsDatabaseImport}. Failures surface as {@link StorageException}.
 */
public final class GuildRepository implements AutoCloseable {
    private static final String LEGACY_INVALID_ASSIGNMENT_ROW_FINGERPRINT = "0".repeat(64);
    /** The SQL condition for an unsettled Guild Shop purchase, whose stock is reserved. */
    private static final String ACTIVE_SHOP_RECEIPT = "kind IN ('SHOP_MATERIAL_PURCHASE', 'SHOP_POTION_PURCHASE') "
            + "AND state IN ('PREPARED', 'APPLYING', 'APPLIED', 'RECOVERING') AND committed_at IS NULL";
    static final int PLAYER_STATE_OPERATION_RETENTION = 64;
    static final int ASSIGNMENT_PROGRESS_OPERATION_RETENTION = 256;
    static final int KIT_PACKAGE_UNPACK_TERMINAL_RETENTION = 8;

    private HikariDataSource dataSource;
    private MembershipMutationFaultInjector membershipMutationFaultInjector = checkpoint -> {
    };
    private PaidMembershipReceiptFaultInjector paidMembershipReceiptFaultInjector = checkpoint -> {
    };
    private AssignmentTurnInFaultInjector assignmentTurnInFaultInjector = checkpoint -> {
    };
    private AtomicBenefitFaultInjector atomicBenefitFaultInjector = checkpoint -> {
    };
    private KitPackageUnpackReceiptFaultInjector kitPackageUnpackReceiptFaultInjector = checkpoint -> {
    };
    private TrustedMutationFaultInjector trustedMutationFaultInjector = checkpoint -> {
    };

    enum MembershipMutationCheckpoint {
        AFTER_OPERATION_CLAIM,
        AFTER_PLAYER_WRITE,
        AFTER_ASSIGNMENT_CLEAR,
        AFTER_STREAK_CLEAR,
        AFTER_STOCK_CREDIT,
        AFTER_SWITCH_AUDIT,
        AFTER_ASSIGNMENT_ISSUE,
        BEFORE_COMMIT,
        AFTER_COMMIT
    }

    @FunctionalInterface
    interface MembershipMutationFaultInjector {
        void inject(MembershipMutationCheckpoint checkpoint) throws SQLException;
    }

    void setMembershipMutationFaultInjector(MembershipMutationFaultInjector faultInjector) {
        membershipMutationFaultInjector = faultInjector == null ? checkpoint -> {
        } : faultInjector;
    }

    enum PaidMembershipReceiptCheckpoint {
        AFTER_PREPARE_HEADER,
        AFTER_PREPARE_PAYLOAD,
        BEFORE_PREPARE_COMMIT,
        AFTER_PREPARE_COMMIT,
        AFTER_APPLYING_STATE_WRITE,
        BEFORE_APPLYING_COMMIT,
        AFTER_APPLYING_COMMIT,
        AFTER_DEBIT_STATE_WRITE,
        BEFORE_DEBIT_COMMIT,
        AFTER_DEBIT_COMMIT,
        AFTER_RECOVERING_STATE_WRITE,
        BEFORE_RECOVERING_COMMIT,
        AFTER_RECOVERING_COMMIT,
        AFTER_RECOVERY_DEBIT_STATE_WRITE,
        BEFORE_RECOVERY_DEBIT_COMMIT,
        AFTER_RECOVERY_DEBIT_COMMIT,
        AFTER_RECOVERY_ABORT_STATE_WRITE,
        BEFORE_RECOVERY_ABORT_COMMIT,
        AFTER_RECOVERY_ABORT_COMMIT,
        AFTER_MEMBERSHIP_MUTATION,
        AFTER_COMMITTED_STATE_WRITE,
        BEFORE_FINALIZE_COMMIT,
        AFTER_FINALIZE_COMMIT,
        AFTER_SETTLED_STATE_WRITE,
        BEFORE_SETTLE_COMMIT,
        AFTER_SETTLE_COMMIT,
        AFTER_CANCEL_STATE_WRITE,
        BEFORE_CANCEL_COMMIT,
        AFTER_CANCEL_COMMIT
    }

    @FunctionalInterface
    interface PaidMembershipReceiptFaultInjector {
        void inject(PaidMembershipReceiptCheckpoint checkpoint) throws SQLException;
    }

    void setPaidMembershipReceiptFaultInjector(PaidMembershipReceiptFaultInjector faultInjector) {
        paidMembershipReceiptFaultInjector = faultInjector == null ? checkpoint -> {
        } : faultInjector;
    }

    enum AssignmentTurnInCheckpoint {
        AFTER_OPERATION_CLAIM,
        AFTER_PREPARE_HEADER,
        AFTER_PREPARE_EXPECTATIONS,
        AFTER_PREPARE_DELIVERIES,
        AFTER_PREPARE_RULES,
        BEFORE_PREPARE_COMMIT,
        AFTER_PREPARE_COMMIT,
        AFTER_APPLYING_STATE_WRITE,
        BEFORE_APPLYING_COMMIT,
        AFTER_APPLYING_COMMIT,
        AFTER_DEBIT_STATE_WRITE,
        BEFORE_DEBIT_COMMIT,
        AFTER_DEBIT_COMMIT,
        AFTER_RECOVERING_STATE_WRITE,
        BEFORE_RECOVERING_COMMIT,
        AFTER_RECOVERING_COMMIT,
        AFTER_RECOVERY_DEBIT_STATE_WRITE,
        BEFORE_RECOVERY_DEBIT_COMMIT,
        AFTER_RECOVERY_DEBIT_COMMIT,
        AFTER_RECOVERY_ABORT_STATE_WRITE,
        BEFORE_RECOVERY_ABORT_COMMIT,
        AFTER_RECOVERY_ABORT_COMMIT,
        AFTER_DELIVERY_PROGRESS,
        AFTER_MATERIAL_STOCK_CREDIT,
        AFTER_POTION_STOCK_CREDIT,
        AFTER_PLAYER_PROGRESS_WRITE,
        AFTER_ASSIGNMENTS_TURNED_IN,
        AFTER_STREAK_WRITE,
        AFTER_OPERATION_RESULT_WRITE,
        AFTER_COMMITTED_STATE_WRITE,
        BEFORE_FINALIZE_COMMIT,
        AFTER_FINALIZE_COMMIT,
        AFTER_SETTLED_STATE_WRITE,
        BEFORE_SETTLE_COMMIT,
        AFTER_SETTLE_COMMIT,
        AFTER_CANCEL_STATE_WRITE,
        BEFORE_CANCEL_COMMIT,
        AFTER_CANCEL_COMMIT,
        BEFORE_DIRECT_COMMIT,
        AFTER_DIRECT_COMMIT
    }

    @FunctionalInterface
    interface AssignmentTurnInFaultInjector {
        void inject(AssignmentTurnInCheckpoint checkpoint) throws SQLException;
    }

    void setAssignmentTurnInFaultInjector(AssignmentTurnInFaultInjector faultInjector) {
        assignmentTurnInFaultInjector = faultInjector == null ? checkpoint -> {
        } : faultInjector;
    }

    enum AtomicBenefitCheckpoint {
        AFTER_PREPARE_HEADER,
        AFTER_SHOP_STOCK_RESERVATION,
        BEFORE_PREPARE_COMMIT,
        AFTER_PREPARE_COMMIT,
        AFTER_APPLYING_STATE_WRITE,
        BEFORE_APPLYING_COMMIT,
        AFTER_APPLYING_COMMIT,
        AFTER_APPLIED_STATE_WRITE,
        BEFORE_APPLIED_COMMIT,
        AFTER_APPLIED_COMMIT,
        AFTER_PLAYER_DATA_AMBIGUOUS_WRITE,
        BEFORE_PLAYER_DATA_AMBIGUOUS_COMMIT,
        AFTER_PLAYER_DATA_AMBIGUOUS_COMMIT,
        AFTER_PLAYER_DATA_CONFIRMED_WRITE,
        BEFORE_PLAYER_DATA_CONFIRMED_COMMIT,
        AFTER_PLAYER_DATA_CONFIRMED_COMMIT,
        AFTER_BENEFIT_RESULT_WRITE,
        AFTER_COMMITTED_STATE_WRITE,
        BEFORE_BENEFIT_COMMIT,
        AFTER_BENEFIT_COMMIT,
        AFTER_RECOVERING_STATE_WRITE,
        BEFORE_RECOVERING_COMMIT,
        AFTER_RECOVERING_COMMIT,
        AFTER_RECOVERY_RESUME_STATE_WRITE,
        BEFORE_RECOVERY_RESUME_COMMIT,
        AFTER_RECOVERY_RESUME_COMMIT,
        AFTER_CANCEL_STOCK_RESTORE,
        AFTER_CANCEL_STATE_WRITE,
        BEFORE_CANCEL_COMMIT,
        AFTER_CANCEL_COMMIT,
        AFTER_SETTLED_STATE_WRITE,
        BEFORE_SETTLE_COMMIT,
        AFTER_SETTLE_COMMIT,
        AFTER_STOCK_BATCH_MATERIALS,
        AFTER_STOCK_BATCH_POTIONS,
        BEFORE_STOCK_BATCH_COMMIT,
        AFTER_STOCK_BATCH_COMMIT
    }

    @FunctionalInterface
    interface AtomicBenefitFaultInjector {
        void inject(AtomicBenefitCheckpoint checkpoint) throws SQLException;
    }

    void setAtomicBenefitFaultInjector(AtomicBenefitFaultInjector faultInjector) {
        atomicBenefitFaultInjector = faultInjector == null ? checkpoint -> {
        } : faultInjector;
    }

    enum KitPackageUnpackReceiptCheckpoint {
        AFTER_PREPARE_WRITE,
        BEFORE_PREPARE_COMMIT,
        AFTER_PREPARE_COMMIT,
        AFTER_APPLIED_WRITE,
        BEFORE_APPLIED_COMMIT,
        AFTER_APPLIED_COMMIT,
        AFTER_SETTLED_WRITE,
        BEFORE_SETTLE_COMMIT,
        AFTER_SETTLE_COMMIT,
        AFTER_CANCELLED_WRITE,
        BEFORE_CANCEL_COMMIT,
        AFTER_CANCEL_COMMIT
    }

    @FunctionalInterface
    interface KitPackageUnpackReceiptFaultInjector {
        void inject(KitPackageUnpackReceiptCheckpoint checkpoint) throws SQLException;
    }

    void setKitPackageUnpackReceiptFaultInjector(
            KitPackageUnpackReceiptFaultInjector faultInjector
    ) {
        kitPackageUnpackReceiptFaultInjector = faultInjector == null ? checkpoint -> {
        } : faultInjector;
    }

    enum TrustedMutationCheckpoint {
        PLAYER_STATE_AFTER_OPERATION_CLAIM,
        PLAYER_STATE_AFTER_PLAYER_WRITE,
        PLAYER_STATE_AFTER_ASSIGNMENT_DELETE,
        PLAYER_STATE_AFTER_ASSIGNMENT_INSERT,
        PLAYER_STATE_AFTER_KIT_COOLDOWN_CLEAR,
        PLAYER_STATE_AFTER_STREAK_CLEAR,
        PLAYER_STATE_AFTER_RESULT_WRITE,
        PLAYER_STATE_BEFORE_COMMIT,
        PLAYER_STATE_AFTER_COMMIT,
        ASSIGNMENT_PROGRESS_AFTER_OPERATION_CLAIM,
        ASSIGNMENT_PROGRESS_AFTER_ROW_WRITE,
        ASSIGNMENT_PROGRESS_AFTER_RESULT_WRITE,
        ASSIGNMENT_PROGRESS_BEFORE_COMMIT,
        ASSIGNMENT_PROGRESS_AFTER_COMMIT,
        SHOP_STOCK_AFTER_OPERATION_CLAIM,
        SHOP_STOCK_AFTER_MATERIALS,
        SHOP_STOCK_AFTER_POTIONS,
        SHOP_STOCK_AFTER_RESULT_HEADER,
        SHOP_STOCK_AFTER_RESULT_MATERIALS,
        SHOP_STOCK_AFTER_RESULT_POTIONS,
        SHOP_STOCK_AFTER_RESULT_WRITE,
        SHOP_STOCK_BEFORE_COMMIT,
        SHOP_STOCK_AFTER_COMMIT,
        LEVEL_RECALCULATION_AFTER_PLAYER_WRITE,
        LEVEL_RECALCULATION_BEFORE_COMMIT,
        LEVEL_RECALCULATION_AFTER_COMMIT
    }

    @FunctionalInterface
    interface TrustedMutationFaultInjector {
        void inject(TrustedMutationCheckpoint checkpoint) throws SQLException;
    }

    void setTrustedMutationFaultInjector(TrustedMutationFaultInjector faultInjector) {
        trustedMutationFaultInjector = faultInjector == null ? checkpoint -> {
        } : faultInjector;
    }

    public enum ShopStockBatchAction {
        ADD,
        REMOVE,
        SET,
        CLEAR_GUILD,
        CLEAR_ALL
    }

    public record ShopStockBatchResult(
            ShopStockBatchAction action,
            String guildId,
            Map<Material, Integer> materials,
            List<PotionStockEntry> potions,
            GuildShopClearResult cleared
    ) {
        public ShopStockBatchResult {
            Objects.requireNonNull(action, "action");
            materials = Map.copyOf(materials == null ? Map.of() : materials);
            potions = List.copyOf(potions == null ? List.of() : potions);
            cleared = cleared == null ? new GuildShopClearResult(0, 0) : cleared;
        }
    }

    public void open(File dataFolder) {
        if (!dataFolder.exists() && !dataFolder.mkdirs()) {
            throw new StorageException("Could not create plugin data folder", null);
        }

        try {
            Class.forName("org.sqlite.JDBC");
        } catch (ClassNotFoundException ex) {
            throw new StorageException("SQLite driver is missing", ex);
        }

        HikariConfig config = new HikariConfig();
        config.setJdbcUrl("jdbc:sqlite:" + new File(dataFolder, "guilds.db").getAbsolutePath());
        config.setPoolName("EpicAI-Guilds-SQLite");
        config.setMaximumPoolSize(1);
        config.setConnectionTestQuery("SELECT 1");
        config.addDataSourceProperty("journal_mode", "WAL");
        dataSource = new HikariDataSource(config);
        initialize();
    }

    private void initialize() {
        try (Connection connection = connection(); Statement statement = connection.createStatement()) {
            statement.executeUpdate("CREATE TABLE IF NOT EXISTS schema_version (version INTEGER PRIMARY KEY)");
            statement.executeUpdate("INSERT OR IGNORE INTO schema_version(version) VALUES (1)");
            statement.executeUpdate("""
                    CREATE TABLE IF NOT EXISTS players (
                        player_uuid TEXT PRIMARY KEY,
                        player_name TEXT NOT NULL,
                        guild_id TEXT,
                        guild_xp INTEGER NOT NULL DEFAULT 0,
                        level INTEGER NOT NULL DEFAULT 1,
                        joined_at TEXT,
                        updated_at TEXT NOT NULL,
                        last_switch_at TEXT
                    )
                    """);
            addColumnIfMissing(statement, "players", "task_scoreboard_enabled", "INTEGER");
            addColumnIfMissing(statement, "players", "guild_prefix_enabled", "INTEGER");
            addColumnIfMissing(statement, "players", "passive_perks_enabled", "INTEGER");
            statement.executeUpdate("""
                    CREATE TABLE IF NOT EXISTS assignments (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        player_uuid TEXT NOT NULL,
                        guild_id TEXT NOT NULL,
                        task_id TEXT NOT NULL,
                        task_type TEXT NOT NULL,
                        description TEXT NOT NULL,
                        goal INTEGER NOT NULL,
                        progress INTEGER NOT NULL DEFAULT 0,
                        xp INTEGER NOT NULL,
                        materials TEXT NOT NULL,
                        entities TEXT NOT NULL,
                        biomes TEXT NOT NULL DEFAULT '',
                        enchantments TEXT NOT NULL DEFAULT '',
                        potions TEXT NOT NULL DEFAULT '',
                        issued_at TEXT NOT NULL,
                        expires_at TEXT NOT NULL,
                        turned_in INTEGER NOT NULL DEFAULT 0
                    )
                    """);
            addColumnIfMissing(statement, "assignments", "biomes", "TEXT NOT NULL DEFAULT ''");
            addColumnIfMissing(statement, "assignments", "enchantments", "TEXT NOT NULL DEFAULT ''");
            addColumnIfMissing(statement, "assignments", "potions", "TEXT NOT NULL DEFAULT ''");
            statement.executeUpdate("CREATE INDEX IF NOT EXISTS idx_assignments_player ON assignments(player_uuid)");
            statement.executeUpdate("""
                    CREATE TABLE IF NOT EXISTS assignment_streaks (
                        player_uuid TEXT NOT NULL,
                        guild_id TEXT NOT NULL,
                        streak_days INTEGER NOT NULL DEFAULT 0,
                        last_completion_date TEXT,
                        updated_at TEXT NOT NULL,
                        PRIMARY KEY (player_uuid, guild_id)
                    )
                    """);
            statement.executeUpdate("""
                    CREATE TABLE IF NOT EXISTS kit_cooldowns (
                        player_uuid TEXT NOT NULL,
                        guild_id TEXT NOT NULL,
                        kit_id TEXT NOT NULL,
                        last_claimed_at TEXT NOT NULL,
                        PRIMARY KEY (player_uuid, guild_id, kit_id)
                    )
                    """);
            statement.executeUpdate("""
                    CREATE TABLE IF NOT EXISTS boost_uses (
                        player_uuid TEXT NOT NULL,
                        guild_id TEXT NOT NULL,
                        boost_key TEXT NOT NULL,
                        use_date TEXT NOT NULL,
                        uses INTEGER NOT NULL DEFAULT 0,
                        updated_at TEXT NOT NULL,
                        PRIMARY KEY (player_uuid, guild_id, boost_key, use_date)
                    )
                    """);
            statement.executeUpdate("""
                    CREATE TABLE IF NOT EXISTS passive_perk_preferences (
                        player_uuid TEXT NOT NULL,
                        guild_id TEXT NOT NULL,
                        perk_key TEXT NOT NULL,
                        enabled INTEGER NOT NULL,
                        updated_at TEXT NOT NULL,
                        PRIMARY KEY (player_uuid, guild_id, perk_key)
                    )
                    """);
            statement.executeUpdate("""
                    CREATE TABLE IF NOT EXISTS leaders (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        guild_id TEXT NOT NULL,
                        world_name TEXT NOT NULL,
                        world_key TEXT NOT NULL,
                        x REAL NOT NULL,
                        y REAL NOT NULL,
                        z REAL NOT NULL,
                        yaw REAL NOT NULL,
                        pitch REAL NOT NULL,
                        epic_ai_agent_id TEXT,
                        entity_uuid TEXT,
                        created_at TEXT NOT NULL
                    )
                    """);
            addColumnIfMissing(statement, "leaders", "epic_ai_agent_id", "TEXT");
            deduplicateLeaderRows(statement);
            statement.executeUpdate("CREATE UNIQUE INDEX IF NOT EXISTS idx_leaders_guild_id ON leaders(guild_id)");
            statement.executeUpdate("""
                    CREATE TABLE IF NOT EXISTS switch_audit (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        player_uuid TEXT NOT NULL,
                        from_guild TEXT,
                        to_guild TEXT NOT NULL,
                        switched_at TEXT NOT NULL
                    )
                    """);
            statement.executeUpdate("""
                    CREATE TABLE IF NOT EXISTS membership_operations (
                        operation_id TEXT PRIMARY KEY,
                        player_uuid TEXT NOT NULL,
                        request_fingerprint TEXT NOT NULL,
                        action TEXT NOT NULL,
                        outcome TEXT NOT NULL,
                        result_player_name TEXT,
                        result_guild_id TEXT,
                        result_guild_xp INTEGER,
                        result_level INTEGER,
                        result_joined_at TEXT,
                        result_updated_at TEXT,
                        result_last_switch_at TEXT,
                        created_at TEXT NOT NULL
                    )
                    """);
            statement.executeUpdate("CREATE INDEX IF NOT EXISTS idx_membership_operations_player ON membership_operations(player_uuid)");
            addColumnIfMissing(statement, "membership_operations", "caller_intent_fingerprint", "TEXT");
            addColumnIfMissing(statement, "membership_operations", "caller_retained", "INTEGER NOT NULL DEFAULT 0");
            addColumnIfMissing(statement, "membership_operations", "result_assignments_recorded", "INTEGER NOT NULL DEFAULT 0");
            addColumnIfMissing(statement, "membership_operations", "result_auxiliary_recorded", "INTEGER NOT NULL DEFAULT 0");
            addColumnIfMissing(statement, "membership_operations", "result_streak_present", "INTEGER NOT NULL DEFAULT 0");
            addColumnIfMissing(statement, "membership_operations", "result_streak_guild_id", "TEXT");
            addColumnIfMissing(statement, "membership_operations", "result_streak_value", "INTEGER");
            addColumnIfMissing(statement, "membership_operations", "result_streak_last_completion_date", "TEXT");
            addColumnIfMissing(statement, "membership_operations", "result_streak_updated_at", "TEXT");
            statement.executeUpdate("""
                    CREATE TABLE IF NOT EXISTS membership_operation_assignments (
                        operation_id TEXT NOT NULL,
                        assignment_index INTEGER NOT NULL,
                        assignment_id INTEGER NOT NULL,
                        task_id TEXT NOT NULL,
                        task_type TEXT NOT NULL,
                        description TEXT NOT NULL,
                        goal INTEGER NOT NULL,
                        progress INTEGER NOT NULL,
                        xp INTEGER NOT NULL,
                        materials TEXT NOT NULL,
                        entities TEXT NOT NULL,
                        biomes TEXT NOT NULL,
                        enchantments TEXT NOT NULL,
                        potions TEXT NOT NULL,
                        issued_at TEXT NOT NULL,
                        expires_at TEXT NOT NULL,
                        turned_in INTEGER NOT NULL,
                        PRIMARY KEY (operation_id, assignment_index)
                    )
                    """);
            statement.executeUpdate("""
                    CREATE TABLE IF NOT EXISTS membership_operation_kit_cooldowns (
                        operation_id TEXT NOT NULL,
                        kit_id TEXT NOT NULL,
                        last_claimed_at TEXT NOT NULL,
                        PRIMARY KEY (operation_id, kit_id)
                    )
                    """);
            statement.executeUpdate("""
                    CREATE TABLE IF NOT EXISTS paid_membership_receipts (
                        operation_id TEXT PRIMARY KEY,
                        request_fingerprint TEXT NOT NULL,
                        state TEXT NOT NULL CHECK (state IN ('PREPARED', 'APPLYING', 'DEBITED', 'COMMITTED', 'RECOVERING', 'SETTLED', 'CANCELLED')),
                        action TEXT NOT NULL CHECK (action IN ('JOIN', 'SWITCH')),
                        player_uuid TEXT NOT NULL,
                        player_name TEXT NOT NULL,
                        expected_guild_id TEXT,
                        target_guild_id TEXT NOT NULL,
                        assignment_issued_at TEXT NOT NULL,
                        assignment_expires_at TEXT NOT NULL,
                        occurred_at TEXT NOT NULL,
                        prepared_at TEXT NOT NULL,
                        applying_at TEXT,
                        debited_at TEXT,
                        committed_at TEXT,
                        recovering_at TEXT,
                        settled_at TEXT,
                        cancelled_at TEXT
                    )
                    """);
            statement.executeUpdate("CREATE INDEX IF NOT EXISTS idx_paid_membership_receipts_player ON paid_membership_receipts(player_uuid)");
            statement.executeUpdate("DROP INDEX IF EXISTS idx_paid_membership_receipts_pending_player");
            statement.executeUpdate("DROP INDEX IF EXISTS idx_paid_membership_receipts_unsettled_player");
            statement.executeUpdate("""
                    CREATE UNIQUE INDEX IF NOT EXISTS idx_paid_membership_receipts_unsettled_player
                    ON paid_membership_receipts(player_uuid)
                    WHERE state IN ('PREPARED', 'APPLYING', 'DEBITED', 'COMMITTED', 'RECOVERING')
                    """);
            statement.executeUpdate("""
                    CREATE TABLE IF NOT EXISTS paid_membership_receipt_debits (
                        operation_id TEXT NOT NULL,
                        item_index INTEGER NOT NULL,
                        material TEXT NOT NULL,
                        amount INTEGER NOT NULL CHECK (amount > 0),
                        PRIMARY KEY (operation_id, item_index)
                    )
                    """);
            statement.executeUpdate("""
                    CREATE TABLE IF NOT EXISTS paid_membership_receipt_stock (
                        operation_id TEXT NOT NULL,
                        item_index INTEGER NOT NULL,
                        material TEXT NOT NULL,
                        amount INTEGER NOT NULL CHECK (amount > 0),
                        PRIMARY KEY (operation_id, item_index)
                    )
                    """);
            statement.executeUpdate("""
                    CREATE TABLE IF NOT EXISTS paid_membership_receipt_assignments (
                        operation_id TEXT NOT NULL,
                        assignment_index INTEGER NOT NULL,
                        task_id TEXT NOT NULL,
                        task_type TEXT NOT NULL,
                        description TEXT NOT NULL,
                        min_level INTEGER NOT NULL,
                        goal INTEGER NOT NULL,
                        xp INTEGER NOT NULL,
                        materials TEXT NOT NULL,
                        entities TEXT NOT NULL,
                        biomes TEXT NOT NULL,
                        enchantments TEXT NOT NULL,
                        potions TEXT NOT NULL,
                        PRIMARY KEY (operation_id, assignment_index)
                    )
                    """);
            statement.executeUpdate("""
                    CREATE TABLE IF NOT EXISTS assignment_turn_in_operations (
                        operation_id TEXT PRIMARY KEY,
                        player_uuid TEXT NOT NULL,
                        request_fingerprint TEXT NOT NULL,
                        outcome TEXT NOT NULL CHECK (outcome IN ('PENDING', 'APPLIED', 'NOTHING_TO_DO', 'PRECONDITION_FAILED')),
                        result_previous_xp INTEGER,
                        result_previous_level INTEGER,
                        result_task_xp INTEGER,
                        result_completion_bonus INTEGER,
                        result_streak_bonus INTEGER,
                        result_total_xp INTEGER,
                        result_streak_days INTEGER,
                        created_at TEXT NOT NULL
                    )
                    """);
            statement.executeUpdate("CREATE INDEX IF NOT EXISTS idx_assignment_turn_in_operations_player ON assignment_turn_in_operations(player_uuid)");
            addColumnIfMissing(statement, "assignment_turn_in_operations", "result_player_name", "TEXT");
            addColumnIfMissing(statement, "assignment_turn_in_operations", "result_guild_id", "TEXT");
            addColumnIfMissing(statement, "assignment_turn_in_operations", "result_guild_xp", "INTEGER");
            addColumnIfMissing(statement, "assignment_turn_in_operations", "result_level", "INTEGER");
            addColumnIfMissing(statement, "assignment_turn_in_operations", "result_joined_at", "TEXT");
            addColumnIfMissing(statement, "assignment_turn_in_operations", "result_updated_at", "TEXT");
            addColumnIfMissing(statement, "assignment_turn_in_operations", "result_last_switch_at", "TEXT");
            addColumnIfMissing(statement, "assignment_turn_in_operations", "result_streak_present", "INTEGER NOT NULL DEFAULT 0");
            addColumnIfMissing(statement, "assignment_turn_in_operations", "result_streak_guild_id", "TEXT");
            addColumnIfMissing(statement, "assignment_turn_in_operations", "result_streak_value", "INTEGER");
            addColumnIfMissing(statement, "assignment_turn_in_operations", "result_streak_last_completion_date", "TEXT");
            addColumnIfMissing(statement, "assignment_turn_in_operations", "result_streak_updated_at", "TEXT");
            addColumnIfMissing(statement, "assignment_turn_in_operations", "result_snapshot_recorded", "INTEGER NOT NULL DEFAULT 0");
            statement.executeUpdate("""
                    CREATE TABLE IF NOT EXISTS assignment_turn_in_operation_turnins (
                        operation_id TEXT NOT NULL,
                        assignment_index INTEGER NOT NULL,
                        assignment_id INTEGER NOT NULL,
                        PRIMARY KEY (operation_id, assignment_index)
                    )
                    """);
            statement.executeUpdate("""
                    CREATE TABLE IF NOT EXISTS assignment_turn_in_operation_assignments (
                        operation_id TEXT NOT NULL,
                        assignment_index INTEGER NOT NULL,
                        assignment_id INTEGER NOT NULL,
                        task_id TEXT NOT NULL,
                        task_type TEXT NOT NULL,
                        description TEXT NOT NULL,
                        goal INTEGER NOT NULL,
                        progress INTEGER NOT NULL,
                        xp INTEGER NOT NULL,
                        materials TEXT NOT NULL,
                        entities TEXT NOT NULL,
                        biomes TEXT NOT NULL,
                        enchantments TEXT NOT NULL,
                        potions TEXT NOT NULL,
                        issued_at TEXT NOT NULL,
                        expires_at TEXT NOT NULL,
                        turned_in INTEGER NOT NULL,
                        PRIMARY KEY (operation_id, assignment_index)
                    )
                    """);
            statement.executeUpdate("""
                    CREATE TABLE IF NOT EXISTS player_state_operations (
                        operation_id TEXT PRIMARY KEY,
                        player_uuid TEXT NOT NULL,
                        request_fingerprint TEXT NOT NULL,
                        action TEXT NOT NULL CHECK (action IN (
                            'SET_PROGRESS', 'RESET_PROGRESS',
                            'REPLACE_ASSIGNMENTS', 'CLEAR_ASSIGNMENTS'
                        )),
                        outcome TEXT NOT NULL CHECK (outcome IN (
                            'PENDING', 'APPLIED', 'PRECONDITION_FAILED'
                        )),
                        result_player_name TEXT,
                        result_guild_id TEXT,
                        result_guild_xp INTEGER,
                        result_level INTEGER,
                        result_joined_at TEXT,
                        result_updated_at TEXT,
                        result_last_switch_at TEXT,
                        created_at TEXT NOT NULL
                    )
                    """);
            statement.executeUpdate("""
                    CREATE INDEX IF NOT EXISTS idx_player_state_operations_player
                    ON player_state_operations(player_uuid)
                    """);
            addColumnIfMissing(statement, "player_state_operations", "caller_intent_fingerprint", "TEXT");
            addColumnIfMissing(statement, "player_state_operations", "caller_retained", "INTEGER NOT NULL DEFAULT 0");
            statement.executeUpdate("""
                    CREATE TABLE IF NOT EXISTS player_state_operation_assignments (
                        operation_id TEXT NOT NULL,
                        assignment_index INTEGER NOT NULL,
                        assignment_id INTEGER NOT NULL,
                        task_id TEXT NOT NULL,
                        task_type TEXT NOT NULL,
                        description TEXT NOT NULL,
                        goal INTEGER NOT NULL,
                        progress INTEGER NOT NULL,
                        xp INTEGER NOT NULL,
                        materials TEXT NOT NULL,
                        entities TEXT NOT NULL,
                        biomes TEXT NOT NULL,
                        enchantments TEXT NOT NULL,
                        potions TEXT NOT NULL,
                        issued_at TEXT NOT NULL,
                        expires_at TEXT NOT NULL,
                        turned_in INTEGER NOT NULL,
                        PRIMARY KEY (operation_id, assignment_index)
                    )
                    """);
            statement.executeUpdate("""
                    CREATE TABLE IF NOT EXISTS assignment_progress_operations (
                        operation_id TEXT PRIMARY KEY,
                        player_uuid TEXT NOT NULL,
                        request_fingerprint TEXT NOT NULL,
                        outcome TEXT NOT NULL CHECK (outcome IN (
                            'PENDING', 'APPLIED', 'PRECONDITION_FAILED'
                        )),
                        created_at TEXT NOT NULL
                    )
                    """);
            statement.executeUpdate("""
                    CREATE INDEX IF NOT EXISTS idx_assignment_progress_operations_player
                    ON assignment_progress_operations(player_uuid)
                    """);
            addColumnIfMissing(statement, "assignment_progress_operations", "caller_intent_fingerprint", "TEXT");
            addColumnIfMissing(statement, "assignment_progress_operations", "caller_retained", "INTEGER NOT NULL DEFAULT 0");
            statement.executeUpdate("""
                    CREATE TABLE IF NOT EXISTS assignment_progress_operation_assignments (
                        operation_id TEXT NOT NULL,
                        assignment_index INTEGER NOT NULL,
                        assignment_id INTEGER NOT NULL,
                        task_id TEXT NOT NULL,
                        task_type TEXT NOT NULL,
                        description TEXT NOT NULL,
                        goal INTEGER NOT NULL,
                        progress INTEGER NOT NULL,
                        xp INTEGER NOT NULL,
                        materials TEXT NOT NULL,
                        entities TEXT NOT NULL,
                        biomes TEXT NOT NULL,
                        enchantments TEXT NOT NULL,
                        potions TEXT NOT NULL,
                        issued_at TEXT NOT NULL,
                        expires_at TEXT NOT NULL,
                        turned_in INTEGER NOT NULL,
                        PRIMARY KEY (operation_id, assignment_index)
                    )
                    """);
            statement.executeUpdate("""
                    CREATE TABLE IF NOT EXISTS trusted_shop_stock_operations (
                        operation_id TEXT PRIMARY KEY,
                        caller_fingerprint TEXT NOT NULL,
                        request_fingerprint TEXT NOT NULL,
                        action TEXT NOT NULL CHECK (action IN (
                            'ADD', 'REMOVE', 'SET', 'CLEAR_GUILD', 'CLEAR_ALL'
                        )),
                        guild_id TEXT,
                        outcome TEXT NOT NULL CHECK (outcome IN ('PENDING', 'APPLIED')),
                        result_cleared_material_rows INTEGER,
                        result_cleared_potion_rows INTEGER,
                        created_at TEXT NOT NULL
                    )
                    """);
            statement.executeUpdate("""
                    CREATE TABLE IF NOT EXISTS trusted_shop_stock_operation_materials (
                        operation_id TEXT NOT NULL,
                        item_index INTEGER NOT NULL,
                        material TEXT NOT NULL,
                        amount INTEGER NOT NULL CHECK (amount > 0),
                        PRIMARY KEY (operation_id, item_index)
                    )
                    """);
            statement.executeUpdate("""
                    CREATE TABLE IF NOT EXISTS trusted_shop_stock_operation_potions (
                        operation_id TEXT NOT NULL,
                        item_index INTEGER NOT NULL,
                        material TEXT NOT NULL,
                        potion_type TEXT NOT NULL,
                        amount INTEGER NOT NULL CHECK (amount > 0),
                        PRIMARY KEY (operation_id, item_index)
                    )
                    """);
            statement.executeUpdate("""
                    CREATE TABLE IF NOT EXISTS assignment_turn_in_receipts (
                        operation_id TEXT PRIMARY KEY,
                        request_fingerprint TEXT NOT NULL,
                        state TEXT NOT NULL CHECK (state IN ('PREPARED', 'APPLYING', 'DEBITED', 'COMMITTED', 'RECOVERING', 'SETTLED', 'CANCELLED')),
                        player_uuid TEXT NOT NULL,
                        expected_guild_id TEXT NOT NULL,
                        eligibility_at TEXT NOT NULL,
                        completion_date TEXT NOT NULL,
                        assignment_count INTEGER NOT NULL,
                        streak_max_days INTEGER NOT NULL,
                        streak_bonus_percent REAL NOT NULL,
                        occurred_at TEXT NOT NULL,
                        prepared_at TEXT NOT NULL,
                        applying_at TEXT,
                        debited_at TEXT,
                        committed_at TEXT,
                        recovering_at TEXT,
                        settled_at TEXT,
                        cancelled_at TEXT
                    )
                    """);
            statement.executeUpdate("CREATE INDEX IF NOT EXISTS idx_assignment_turn_in_receipts_player ON assignment_turn_in_receipts(player_uuid)");
            statement.executeUpdate("DROP INDEX IF EXISTS idx_assignment_turn_in_receipts_unsettled_player");
            statement.executeUpdate("""
                    CREATE UNIQUE INDEX IF NOT EXISTS idx_assignment_turn_in_receipts_unsettled_player
                    ON assignment_turn_in_receipts(player_uuid)
                    WHERE state IN ('PREPARED', 'APPLYING', 'DEBITED', 'RECOVERING')
                    """);
            statement.executeUpdate("""
                    CREATE TABLE IF NOT EXISTS assignment_turn_in_receipt_expectations (
                        operation_id TEXT NOT NULL,
                        assignment_index INTEGER NOT NULL,
                        assignment_id INTEGER NOT NULL,
                        expected_progress INTEGER NOT NULL,
                        expected_turned_in INTEGER NOT NULL,
                        row_fingerprint TEXT NOT NULL,
                        PRIMARY KEY (operation_id, assignment_index)
                    )
                    """);
            addColumnIfMissing(
                    statement,
                    "assignment_turn_in_receipt_expectations",
                    "row_fingerprint",
                    "TEXT NOT NULL DEFAULT '" + LEGACY_INVALID_ASSIGNMENT_ROW_FINGERPRINT + "'"
            );
            statement.executeUpdate("""
                    CREATE TABLE IF NOT EXISTS assignment_turn_in_receipt_deliveries (
                        operation_id TEXT NOT NULL,
                        delivery_index INTEGER NOT NULL,
                        assignment_id INTEGER NOT NULL,
                        expected_progress INTEGER NOT NULL,
                        new_progress INTEGER NOT NULL,
                        PRIMARY KEY (operation_id, delivery_index)
                    )
                    """);
            statement.executeUpdate("""
                    CREATE TABLE IF NOT EXISTS assignment_turn_in_receipt_delivery_items (
                        operation_id TEXT NOT NULL,
                        delivery_index INTEGER NOT NULL,
                        item_index INTEGER NOT NULL,
                        material TEXT NOT NULL,
                        potion_type TEXT,
                        amount INTEGER NOT NULL CHECK (amount > 0),
                        PRIMARY KEY (operation_id, delivery_index, item_index)
                    )
                    """);
            statement.executeUpdate("""
                    CREATE TABLE IF NOT EXISTS assignment_turn_in_receipt_stock (
                        operation_id TEXT NOT NULL,
                        item_index INTEGER NOT NULL,
                        material TEXT NOT NULL,
                        potion_type TEXT,
                        amount INTEGER NOT NULL CHECK (amount > 0),
                        PRIMARY KEY (operation_id, item_index)
                    )
                    """);
            statement.executeUpdate("""
                    CREATE TABLE IF NOT EXISTS assignment_turn_in_receipt_completion_bonuses (
                        operation_id TEXT NOT NULL,
                        bonus_index INTEGER NOT NULL,
                        xp INTEGER NOT NULL CHECK (xp >= 0),
                        PRIMARY KEY (operation_id, bonus_index)
                    )
                    """);
            statement.executeUpdate("""
                    CREATE TABLE IF NOT EXISTS assignment_turn_in_receipt_level_thresholds (
                        operation_id TEXT NOT NULL,
                        level INTEGER NOT NULL CHECK (level > 0),
                        xp INTEGER NOT NULL CHECK (xp >= 0),
                        PRIMARY KEY (operation_id, level)
                    )
                    """);
            statement.executeUpdate("""
                    CREATE TABLE IF NOT EXISTS atomic_benefit_receipts (
                        operation_id TEXT PRIMARY KEY,
                        player_sequence INTEGER NOT NULL CHECK (player_sequence > 0),
                        kind TEXT NOT NULL CHECK (kind IN (
                            'KIT_CLAIM', 'BOOST_USE',
                            'SHOP_MATERIAL_PURCHASE', 'SHOP_POTION_PURCHASE'
                        )),
                        state TEXT NOT NULL CHECK (state IN (
                            'PREPARED', 'APPLYING', 'APPLIED', 'COMMITTED',
                            'RECOVERING', 'SETTLED', 'CANCELLED'
                        )),
                        player_uuid TEXT NOT NULL,
                        guild_id TEXT NOT NULL,
                        subject TEXT NOT NULL,
                        variant TEXT,
                        request_fingerprint TEXT NOT NULL,
                        payload BLOB NOT NULL,
                        required_level INTEGER NOT NULL DEFAULT 0 CHECK (required_level >= 0),
                        kit_cooldown_seconds INTEGER NOT NULL DEFAULT 0 CHECK (kit_cooldown_seconds >= 0),
                        boost_date TEXT,
                        boost_max_uses INTEGER NOT NULL DEFAULT 0 CHECK (boost_max_uses >= 0),
                        shop_quantity INTEGER NOT NULL DEFAULT 0 CHECK (shop_quantity >= 0),
                        shop_price INTEGER NOT NULL DEFAULT 0 CHECK (shop_price >= 0),
                        shop_currency TEXT,
                        result_count INTEGER CHECK (result_count >= 0),
                        player_data_ambiguous INTEGER NOT NULL DEFAULT 0
                            CHECK (player_data_ambiguous IN (0, 1)),
                        prepared_at TEXT NOT NULL,
                        applying_at TEXT,
                        applied_at TEXT,
                        committed_at TEXT,
                        recovering_at TEXT,
                        settled_at TEXT,
                        cancelled_at TEXT,
                        UNIQUE (player_uuid, player_sequence)
                    )
                    """);
            addColumnIfMissing(
                    statement,
                    "atomic_benefit_receipts",
                    "player_data_ambiguous",
                    "INTEGER NOT NULL DEFAULT 0 CHECK (player_data_ambiguous IN (0, 1))"
            );
            statement.executeUpdate("""
                    CREATE INDEX IF NOT EXISTS idx_atomic_benefit_receipts_player
                    ON atomic_benefit_receipts(player_uuid, player_sequence)
                    """);
            statement.executeUpdate("""
                    CREATE INDEX IF NOT EXISTS idx_atomic_benefit_receipts_shop_guild
                    ON atomic_benefit_receipts(guild_id, state)
                    WHERE kind IN ('SHOP_MATERIAL_PURCHASE', 'SHOP_POTION_PURCHASE')
                    """);
            statement.executeUpdate("DROP INDEX IF EXISTS idx_atomic_benefit_receipts_active_player");
            statement.executeUpdate("""
                    CREATE UNIQUE INDEX IF NOT EXISTS idx_atomic_benefit_receipts_active_player
                    ON atomic_benefit_receipts(player_uuid)
                    WHERE state IN ('PREPARED', 'APPLYING', 'APPLIED', 'RECOVERING')
                       OR (state = 'COMMITTED' AND player_data_ambiguous = 1)
                    """);
            statement.executeUpdate("""
                    CREATE TABLE IF NOT EXISTS kit_package_unpack_receipts (
                        operation_id TEXT PRIMARY KEY,
                        player_uuid TEXT NOT NULL,
                        state TEXT NOT NULL CHECK (state IN (
                            'PREPARED', 'APPLIED', 'SETTLED', 'CANCELLED'
                        )),
                        request_fingerprint TEXT NOT NULL,
                        original_snapshot BLOB NOT NULL CHECK (length(original_snapshot) > 0),
                        planned_snapshot BLOB NOT NULL CHECK (length(planned_snapshot) > 0),
                        prepared_at TEXT NOT NULL,
                        applied_at TEXT,
                        settled_at TEXT,
                        cancelled_at TEXT
                    )
                    """);
            statement.executeUpdate("""
                    CREATE INDEX IF NOT EXISTS idx_kit_package_unpack_receipts_player
                    ON kit_package_unpack_receipts(player_uuid, prepared_at)
                    """);
            statement.executeUpdate("""
                    CREATE UNIQUE INDEX IF NOT EXISTS idx_kit_package_unpack_receipts_active_player
                    ON kit_package_unpack_receipts(player_uuid)
                    WHERE state IN ('PREPARED', 'APPLIED')
                    """);
            statement.executeUpdate("""
                    CREATE TABLE IF NOT EXISTS guild_stock (
                        guild_id TEXT NOT NULL,
                        material TEXT NOT NULL,
                        amount INTEGER NOT NULL DEFAULT 0,
                        updated_at TEXT NOT NULL,
                        PRIMARY KEY (guild_id, material)
                    )
                    """);
            statement.executeUpdate("""
                    CREATE TABLE IF NOT EXISTS guild_potion_stock (
                        guild_id TEXT NOT NULL,
                        material TEXT NOT NULL,
                        potion_type TEXT NOT NULL,
                        amount INTEGER NOT NULL DEFAULT 0,
                        updated_at TEXT NOT NULL,
                        PRIMARY KEY (guild_id, material, potion_type)
                    )
                    """);
            statement.executeUpdate("""
                    CREATE TABLE IF NOT EXISTS guild_work_donations (
                        guild_id TEXT NOT NULL,
                        work_id TEXT NOT NULL,
                        material TEXT NOT NULL,
                        amount INTEGER NOT NULL DEFAULT 0,
                        updated_at TEXT NOT NULL,
                        PRIMARY KEY (guild_id, work_id, material)
                    )
                    """);
            statement.executeUpdate("""
                    CREATE TABLE IF NOT EXISTS guild_work_placements (
                        guild_id TEXT NOT NULL,
                        work_id TEXT NOT NULL,
                        world_name TEXT NOT NULL,
                        world_key TEXT NOT NULL,
                        x INTEGER NOT NULL,
                        y INTEGER NOT NULL,
                        z INTEGER NOT NULL,
                        rotation INTEGER NOT NULL DEFAULT 0,
                        placed_by TEXT,
                        placed_at TEXT NOT NULL,
                        PRIMARY KEY (guild_id, work_id)
                    )
                    """);
            // 1dbe2cf's world_replacements_handled (a generation per world key) is carried over into
            // handled_world_replacements by migrateHandledWorldReplacements, which needs Core's
            // replacement list, and dropped there.
            statement.executeUpdate("""
                    CREATE TABLE IF NOT EXISTS handled_world_replacements (
                        world_key TEXT NOT NULL,
                        previous_world_id TEXT NOT NULL,
                        handled_at TEXT NOT NULL,
                        PRIMARY KEY (world_key, previous_world_id)
                    )
                    """);
        } catch (SQLException ex) {
            throw new StorageException("Could not initialize SQLite schema", ex);
        }
    }

    private void deduplicateLeaderRows(Statement statement) throws SQLException {
        statement.executeUpdate("""
                DELETE FROM leaders
                WHERE id NOT IN (
                    SELECT latest_id
                    FROM (
                        SELECT MAX(id) AS latest_id
                        FROM leaders
                        GROUP BY guild_id
                    )
                )
                """);
    }

    public PlayerGuildState getOrCreatePlayer(UUID playerUuid, String playerName, Instant now) {
        try (Connection connection = connection()) {
            PlayerGuildState existing = findPlayer(connection, playerUuid);
            if (existing != null) {
                updateName(connection, playerUuid, playerName, now);
                return new PlayerGuildState(
                        existing.playerUuid(),
                        playerName,
                        existing.guildId(),
                        existing.xp(),
                        existing.level(),
                        existing.joinedAt(),
                        now,
                        existing.lastSwitchAt()
                );
            }

            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO players(player_uuid, player_name, guild_id, guild_xp, level, joined_at, updated_at, last_switch_at)
                    VALUES (?, ?, NULL, 0, 1, NULL, ?, NULL)
                    """)) {
                statement.setString(1, playerUuid.toString());
                statement.setString(2, playerName);
                statement.setString(3, now.toString());
                statement.executeUpdate();
            }
            return new PlayerGuildState(playerUuid, playerName, null, 0, 1, null, now, null);
        } catch (SQLException ex) {
            throw new StorageException("Could not load player state", ex);
        }
    }

    public PlayerGuildState findPlayer(UUID playerUuid) {
        try (Connection connection = connection()) {
            return findPlayer(connection, playerUuid);
        } catch (SQLException ex) {
            throw new StorageException("Could not find player state", ex);
        }
    }

    /**
     * Every stored player with this name, ignoring case. A name can belong to several rows: Guilds
     * stores the one a player last joined with, and a freed name can be taken by somebody else.
     */
    public List<PlayerGuildState> findPlayersNamed(String playerName) {
        try (Connection connection = connection();
             PreparedStatement statement = connection.prepareStatement("""
                     SELECT player_uuid, player_name, guild_id, guild_xp, level,
                            joined_at, updated_at, last_switch_at
                     FROM players WHERE player_name = ? COLLATE NOCASE ORDER BY player_uuid
                     """)) {
            statement.setString(1, playerName);
            try (ResultSet resultSet = statement.executeQuery()) {
                List<PlayerGuildState> players = new ArrayList<>();
                while (resultSet.next()) {
                    players.add(playerState(resultSet));
                }
                return players;
            }
        } catch (SQLException ex) {
            throw new StorageException("Could not find players by name", ex);
        }
    }

    /**
     * Reports whether the HELGuilds database at {@code source} can be imported, without writing.
     * See {@link HelGuildsDatabaseImport} for what is checked.
     */
    public HelGuildsImportReport inspectHelGuildsImport(Path source) {
        try (Connection connection = connection()) {
            return HelGuildsDatabaseImport.inspect(source, connection);
        } catch (SQLException ex) {
            throw new StorageException("Could not inspect the HELGuilds database", ex);
        }
    }

    /**
     * Imports the HELGuilds database at {@code source} in one transaction, or returns the blockers
     * and writes nothing. See {@link HelGuildsDatabaseImport}.
     */
    public HelGuildsImportReport importHelGuilds(Path source, Instant importedAt) {
        try (Connection connection = connection()) {
            return HelGuildsDatabaseImport.apply(source, connection, importedAt);
        } catch (SQLException ex) {
            throw new StorageException("Could not import the HELGuilds database", ex);
        }
    }

    /**
     * The EpicAI-Core world replacements Guilds has handled, as the previous world ids of each world
     * key, recorded by {@link #clearWorldBoundData}. A key with none has had none handled.
     *
     * @return the handled previous world ids by namespaced world key
     */
    public Map<String, Set<UUID>> handledWorldReplacements() {
        Map<String, Set<UUID>> handled = new LinkedHashMap<>();
        try (Connection connection = connection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT world_key, previous_world_id FROM handled_world_replacements ORDER BY world_key");
             ResultSet rows = statement.executeQuery()) {
            while (rows.next()) {
                handled.computeIfAbsent(rows.getString("world_key"), ignored -> new LinkedHashSet<>())
                        .add(UUID.fromString(rows.getString("previous_world_id")));
            }
            return handled;
        } catch (SQLException ex) {
            throw new StorageException("Could not load handled world replacements", ex);
        }
    }

    /**
     * The handled generations of 1dbe2cf's marker table, which a start of this version carries over
     * by {@link #migrateHandledWorldReplacements}.
     *
     * @return the handled generation by world key, or empty when that table is gone
     */
    public Optional<Map<String, Long>> legacyHandledWorldGenerations() {
        try (Connection connection = connection()) {
            if (!tableExists(connection, "world_replacements_handled")) {
                return Optional.empty();
            }
            Map<String, Long> generations = new LinkedHashMap<>();
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT world_key, generation FROM world_replacements_handled");
                 ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    generations.put(rows.getString("world_key"), rows.getLong("generation"));
                }
            }
            return Optional.of(generations);
        } catch (SQLException ex) {
            throw new StorageException("Could not load the old world replacement marker", ex);
        }
    }

    /**
     * Carries 1dbe2cf's generation marker over as handled previous world ids and drops its table,
     * in one transaction, so that a replacement already handled is not handled again.
     *
     * @param handled the previous world ids to mark handled, by world key
     * @param migratedAt when
     */
    public void migrateHandledWorldReplacements(Map<String, Set<UUID>> handled, Instant migratedAt) {
        try (Connection connection = connection()) {
            connection.setAutoCommit(false);
            boolean committed = false;
            try {
                for (Map.Entry<String, Set<UUID>> entry : handled.entrySet()) {
                    for (UUID previousWorldId : entry.getValue()) {
                        markWorldReplacementHandled(connection, entry.getKey(), previousWorldId, migratedAt);
                    }
                }
                try (Statement statement = connection.createStatement()) {
                    statement.executeUpdate("DROP TABLE IF EXISTS world_replacements_handled");
                }
                connection.commit();
                committed = true;
            } catch (SQLException | RuntimeException ex) {
                rollbackUnlessCommitted(connection, committed, ex);
                throw ex;
            } finally {
                connection.setAutoCommit(true);
            }
        } catch (SQLException ex) {
            throw new StorageException("Could not carry over the old world replacement marker", ex);
        }
    }

    private boolean tableExists(Connection connection, String table) throws SQLException {
        try (ResultSet tables = connection.getMetaData().getTables(null, null, table, null)) {
            return tables.next();
        }
    }

    /**
     * Clears what Guilds holds bound to one world and marks its replacements handled, in one
     * transaction: the guild leader rows (their Core actors went with the old world, removed by
     * Core) and the Guild Works placements with coordinates in it. Nothing else in guilds.db is
     * bound to a world.
     *
     * @param worldKey the namespaced world key whose world was replaced
     * @param previousWorldIds the previous world ids of the replacements being handled
     * @param clearedAt when
     * @return how many rows of each kind were cleared
     */
    public WorldBoundClear clearWorldBoundData(String worldKey, Set<UUID> previousWorldIds, Instant clearedAt) {
        try (Connection connection = connection()) {
            connection.setAutoCommit(false);
            boolean committed = false;
            try {
                int leaders = deleteByWorldKey(connection, "leaders", worldKey);
                int placements = deleteByWorldKey(connection, "guild_work_placements", worldKey);
                for (UUID previousWorldId : previousWorldIds) {
                    markWorldReplacementHandled(connection, worldKey, previousWorldId, clearedAt);
                }
                connection.commit();
                committed = true;
                return new WorldBoundClear(worldKey, leaders, placements);
            } catch (SQLException | RuntimeException ex) {
                rollbackUnlessCommitted(connection, committed, ex);
                throw ex;
            } finally {
                connection.setAutoCommit(true);
            }
        } catch (SQLException ex) {
            throw new StorageException("Could not clear world-bound guild data", ex);
        }
    }

    private int deleteByWorldKey(Connection connection, String table, String worldKey) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "DELETE FROM " + table + " WHERE world_key = ?")) {
            statement.setString(1, worldKey);
            return statement.executeUpdate();
        }
    }

    private void markWorldReplacementHandled(Connection connection, String worldKey, UUID previousWorldId, Instant at)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT OR IGNORE INTO handled_world_replacements(world_key, previous_world_id, handled_at)
                VALUES (?, ?, ?)
                """)) {
            statement.setString(1, Objects.requireNonNull(worldKey, "worldKey"));
            statement.setString(2, Objects.requireNonNull(previousWorldId, "previousWorldId").toString());
            statement.setString(3, Objects.requireNonNull(at, "at").toString());
            statement.executeUpdate();
        }
    }

    /** True once a HELGuilds import is recorded; legacy item markers are re-keyed from then on. */
    public boolean helGuildsImportRecorded() {
        try (Connection connection = connection()) {
            return HelGuildsDatabaseImport.recorded(connection);
        } catch (SQLException ex) {
            throw new StorageException("Could not read the HELGuilds import record", ex);
        }
    }

    public void renameGuildId(String fromGuildId, String toGuildId) {
        if (fromGuildId.equalsIgnoreCase(toGuildId)) {
            return;
        }
        try (Connection connection = connection()) {
            connection.setAutoCommit(false);
            try {
                updateGuildId(connection, "players", "guild_id", fromGuildId, toGuildId);
                updateGuildId(connection, "assignments", "guild_id", fromGuildId, toGuildId);
                updateLeaderGuildId(connection, fromGuildId, toGuildId);
                updateGuildId(connection, "guild_stock", "guild_id", fromGuildId, toGuildId);
                updateGuildId(connection, "guild_potion_stock", "guild_id", fromGuildId, toGuildId);
                updateGuildId(connection, "guild_work_donations", "guild_id", fromGuildId, toGuildId);
                updateGuildId(connection, "guild_work_placements", "guild_id", fromGuildId, toGuildId);
                updateGuildId(connection, "assignment_streaks", "guild_id", fromGuildId, toGuildId);
                updateGuildId(connection, "passive_perk_preferences", "guild_id", fromGuildId, toGuildId);
                updateGuildId(connection, "switch_audit", "from_guild", fromGuildId, toGuildId);
                updateGuildId(connection, "switch_audit", "to_guild", fromGuildId, toGuildId);
                try (PreparedStatement statement = connection.prepareStatement("""
                        UPDATE OR IGNORE kit_cooldowns SET guild_id = ? WHERE guild_id = ?
                        """)) {
                    statement.setString(1, toGuildId);
                    statement.setString(2, fromGuildId);
                    statement.executeUpdate();
                }
                try (PreparedStatement statement = connection.prepareStatement("DELETE FROM kit_cooldowns WHERE guild_id = ?")) {
                    statement.setString(1, fromGuildId);
                    statement.executeUpdate();
                }
                try (PreparedStatement statement = connection.prepareStatement("""
                        UPDATE OR IGNORE boost_uses SET guild_id = ? WHERE guild_id = ?
                        """)) {
                    statement.setString(1, toGuildId);
                    statement.setString(2, fromGuildId);
                    statement.executeUpdate();
                }
                try (PreparedStatement statement = connection.prepareStatement("DELETE FROM boost_uses WHERE guild_id = ?")) {
                    statement.setString(1, fromGuildId);
                    statement.executeUpdate();
                }
                connection.commit();
            } catch (SQLException ex) {
                connection.rollback();
                throw ex;
            } finally {
                connection.setAutoCommit(true);
            }
        } catch (SQLException ex) {
            throw new StorageException("Could not rename guild id " + fromGuildId + " to " + toGuildId, ex);
        }
    }

    public List<PlayerGuildState> playersWithGuild() {
        try (Connection connection = connection()) {
            return playersWithGuild(connection);
        } catch (SQLException ex) {
            throw new StorageException("Could not load guild players", ex);
        }
    }

    private List<PlayerGuildState> playersWithGuild(Connection connection) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT player_uuid, player_name, guild_id, guild_xp, level,
                       joined_at, updated_at, last_switch_at
                FROM players
                WHERE guild_id IS NOT NULL AND guild_id <> ''
                """);
             ResultSet resultSet = statement.executeQuery()) {
            List<PlayerGuildState> players = new ArrayList<>();
            while (resultSet.next()) {
                players.add(playerState(resultSet));
            }
            return players;
        }
    }

    /**
     * Recalculates every stored guild level against one catalog snapshot in a
     * single transaction and returns the exact committed player rows.
     */
    public List<PlayerGuildState> recalculateGuildLevels(
            Map<String, Map<Integer, Integer>> levelThresholds,
            Instant recalculatedAt
    ) {
        Objects.requireNonNull(levelThresholds, "levelThresholds");
        Objects.requireNonNull(recalculatedAt, "recalculatedAt");
        Map<String, Map<Integer, Integer>> thresholds = new LinkedHashMap<>();
        levelThresholds.forEach((guildId, values) -> thresholds.put(
                Objects.requireNonNull(guildId, "guildId"),
                Map.copyOf(Objects.requireNonNull(values, "thresholds"))
        ));
        try (Connection connection = connection()) {
            connection.setAutoCommit(false);
            boolean committed = false;
            try {
                List<PlayerGuildState> changed = new ArrayList<>();
                for (PlayerGuildState state : playersWithGuild(connection)) {
                    Map<Integer, Integer> guildThresholds = thresholds.get(state.guildId());
                    if (guildThresholds == null) {
                        continue;
                    }
                    int recalculatedLevel = Leveling.levelForXp(guildThresholds, state.xp());
                    if (recalculatedLevel == state.level()) {
                        continue;
                    }
                    requireNoActiveAssignmentTurnInReceipt(connection, state.playerUuid());
                    try (PreparedStatement statement = connection.prepareStatement("""
                            UPDATE players
                            SET level = ?, updated_at = ?
                            WHERE player_uuid = ?
                              AND guild_id = ?
                              AND guild_xp = ?
                              AND level = ?
                            """)) {
                        statement.setInt(1, recalculatedLevel);
                        statement.setString(2, recalculatedAt.toString());
                        statement.setString(3, state.playerUuid().toString());
                        statement.setString(4, state.guildId());
                        statement.setInt(5, state.xp());
                        statement.setInt(6, state.level());
                        if (statement.executeUpdate() != 1) {
                            throw new SQLException(
                                    "Guild level row changed during catalog recalculation");
                        }
                    }
                    changed.add(new PlayerGuildState(
                            state.playerUuid(),
                            state.playerName(),
                            state.guildId(),
                            state.xp(),
                            recalculatedLevel,
                            state.joinedAt(),
                            recalculatedAt,
                            state.lastSwitchAt()
                    ));
                    injectTrustedMutationFault(
                            TrustedMutationCheckpoint.LEVEL_RECALCULATION_AFTER_PLAYER_WRITE);
                }
                injectTrustedMutationFault(
                        TrustedMutationCheckpoint.LEVEL_RECALCULATION_BEFORE_COMMIT);
                connection.commit();
                committed = true;
                injectTrustedMutationFault(
                        TrustedMutationCheckpoint.LEVEL_RECALCULATION_AFTER_COMMIT);
                return List.copyOf(changed);
            } catch (SQLException | RuntimeException ex) {
                rollbackUnlessCommitted(connection, committed, ex);
                throw ex;
            } finally {
                connection.setAutoCommit(true);
            }
        } catch (SQLException ex) {
            throw new StorageException("Could not recalculate stored guild levels", ex);
        }
    }

    public void joinGuild(UUID playerUuid, String playerName, String guildId, Instant now) {
        try (Connection connection = connection()) {
            requireNoUnsettledPaidMembershipReceipt(connection, playerUuid);
            upsertPlayer(connection, playerUuid, playerName, guildId, 0, 1, now, now, null);
            deleteAssignmentStreaks(connection, playerUuid);
        } catch (SQLException ex) {
            throw new StorageException("Could not join guild", ex);
        }
    }

    public void switchGuildReset(UUID playerUuid, String playerName, String fromGuild, String toGuild, Instant now) {
        try (Connection connection = connection()) {
            connection.setAutoCommit(false);
            try {
                requireNoUnsettledPaidMembershipReceipt(connection, playerUuid);
                upsertPlayer(connection, playerUuid, playerName, toGuild, 0, 1, now, now, now);
                deleteAssignments(connection, playerUuid);
                deleteAssignmentStreaks(connection, playerUuid);
                try (PreparedStatement statement = connection.prepareStatement("""
                        INSERT INTO switch_audit(player_uuid, from_guild, to_guild, switched_at)
                        VALUES (?, ?, ?, ?)
                        """)) {
                    statement.setString(1, playerUuid.toString());
                    if (fromGuild == null) {
                        statement.setNull(2, Types.VARCHAR);
                    } else {
                        statement.setString(2, fromGuild);
                    }
                    statement.setString(3, toGuild);
                    statement.setString(4, now.toString());
                    statement.executeUpdate();
                }
                connection.commit();
            } catch (SQLException ex) {
                connection.rollback();
                throw ex;
            } finally {
                connection.setAutoCommit(true);
            }
        } catch (SQLException ex) {
            throw new StorageException("Could not switch guild", ex);
        }
    }

    public void leaveGuild(UUID playerUuid, String playerName, Instant now) {
        try (Connection connection = connection()) {
            connection.setAutoCommit(false);
            try {
                requireNoUnsettledPaidMembershipReceipt(connection, playerUuid);
                try (PreparedStatement statement = connection.prepareStatement("""
                        UPDATE players
                        SET player_name = ?, guild_id = NULL, guild_xp = 0, level = 1, joined_at = NULL, updated_at = ?
                        WHERE player_uuid = ?
                        """)) {
                    statement.setString(1, playerName);
                    statement.setString(2, now.toString());
                    statement.setString(3, playerUuid.toString());
                    statement.executeUpdate();
                }
                deleteAssignments(connection, playerUuid);
                deleteAssignmentStreaks(connection, playerUuid);
                connection.commit();
            } catch (SQLException ex) {
                connection.rollback();
                throw ex;
            } finally {
                connection.setAutoCommit(true);
            }
        } catch (SQLException ex) {
            throw new StorageException("Could not leave guild", ex);
        }
    }

    /**
     * Applies an idempotent, preconditioned membership change as one SQLite transaction.
     * An unsettled paid-membership receipt reserves that player's membership state;
     * only {@link #finalizePaidMembershipReceipt(UUID)} may mutate through that reservation.
     * A reserved request returns {@code PRECONDITION_FAILED} without claiming its operation ID,
     * so it may be retried after the receipt is settled.
     */
    public MembershipMutationResult mutateMembership(MembershipMutation mutation) {
        return mutateMembershipOperation(mutation, null);
    }

    /**
     * Applies a caller-owned membership mutation whose operation record is
     * retained indefinitely for durable public-API replay.
     */
    public MembershipMutationResult mutateMembershipForCaller(
            MembershipMutation mutation,
            String callerIntentFingerprint
    ) {
        return mutateMembershipOperation(
                mutation,
                requireCallerIntentFingerprint(callerIntentFingerprint)
        );
    }

    /**
     * Looks up a caller-owned membership result without rebuilding its
     * current-state preconditions or randomly selected Assignments.
     */
    public CallerOperationLookup<MembershipMutationResult> lookupMembershipCallerOperation(
            UUID operationId,
            String callerIntentFingerprint
    ) {
        Objects.requireNonNull(operationId, "operationId");
        String fingerprint = requireCallerIntentFingerprint(callerIntentFingerprint);
        try (Connection connection = connection()) {
            StoredMembershipOperation existing = membershipOperation(connection, operationId);
            if (existing != null) {
                if (!callerOperationMatches(existing.callerRetained(),
                        existing.callerIntentFingerprint(), fingerprint)) {
                    return CallerOperationLookup.conflict();
                }
                return CallerOperationLookup.replayed(replayedMembershipResult(
                        operationId, existing));
            }
            return operationIdClaimedOutsideMembership(connection, operationId)
                    ? CallerOperationLookup.conflict()
                    : CallerOperationLookup.notFound();
        } catch (SQLException ex) {
            throw new StorageException("Could not look up caller membership operation", ex);
        }
    }

    /**
     * Durably records a caller-owned membership request which is already
     * satisfied by the authoritative current guild. This consumes the caller
     * operation ID without rewriting membership, Assignments, or streaks.
     */
    public MembershipMutationResult recordMembershipCallerNoop(
            UUID operationId,
            String callerIntentFingerprint,
            UUID playerUuid,
            String expectedGuildId,
            Instant occurredAt
    ) {
        Objects.requireNonNull(operationId, "operationId");
        Objects.requireNonNull(playerUuid, "playerUuid");
        Objects.requireNonNull(occurredAt, "occurredAt");
        String fingerprint = requireCallerIntentFingerprint(callerIntentFingerprint);
        if (expectedGuildId == null || expectedGuildId.isBlank()) {
            throw new IllegalArgumentException("expectedGuildId cannot be blank");
        }
        String normalizedGuildId = expectedGuildId.trim().toLowerCase(Locale.ROOT);
        try (Connection connection = connection()) {
            connection.setAutoCommit(false);
            boolean committed = false;
            try {
                StoredMembershipOperation existing = membershipOperation(connection, operationId);
                if (existing != null) {
                    MembershipMutationResult result = callerOperationMatches(
                            existing.callerRetained(),
                            existing.callerIntentFingerprint(),
                            fingerprint
                    )
                            ? replayedMembershipResult(operationId, existing)
                            : currentMembershipResult(
                                    connection,
                                    playerUuid,
                                    MembershipMutationResult.Outcome.OPERATION_ID_CONFLICT
                            );
                    connection.commit();
                    committed = true;
                    return result;
                }
                if (operationIdClaimedOutsideMembership(connection, operationId)) {
                    connection.commit();
                    committed = true;
                    return currentMembershipResult(
                            connection,
                            playerUuid,
                            MembershipMutationResult.Outcome.OPERATION_ID_CONFLICT
                    );
                }
                PlayerGuildState current = findPlayer(connection, playerUuid);
                List<ActiveAssignment> currentAssignments = assignments(connection, playerUuid);
                MembershipMutationResult.Outcome outcome = current != null
                        && current.hasGuild()
                        && current.guildId().equalsIgnoreCase(normalizedGuildId)
                        ? MembershipMutationResult.Outcome.APPLIED
                        : MembershipMutationResult.Outcome.PRECONDITION_FAILED;
                MembershipMutationResult result = membershipMutationResult(
                        connection, outcome, current, currentAssignments);
                claimMembershipCallerNoop(
                        connection,
                        operationId,
                        playerUuid,
                        fingerprint,
                        occurredAt
                );
                injectMembershipMutationFault(MembershipMutationCheckpoint.AFTER_OPERATION_CLAIM);
                finishMembershipOperation(connection, operationId, result);
                injectMembershipMutationFault(MembershipMutationCheckpoint.BEFORE_COMMIT);
                connection.commit();
                committed = true;
                injectMembershipMutationFault(MembershipMutationCheckpoint.AFTER_COMMIT);
                return result;
            } catch (SQLException | RuntimeException ex) {
                rollbackUnlessCommitted(connection, committed, ex);
                throw ex;
            } finally {
                connection.setAutoCommit(true);
            }
        } catch (SQLException ex) {
            throw new StorageException("Could not record caller membership no-op", ex);
        }
    }

    private MembershipMutationResult mutateMembershipOperation(
            MembershipMutation mutation,
            String callerIntentFingerprint
    ) {
        if (mutation == null) {
            throw new IllegalArgumentException("mutation cannot be null");
        }
        try (Connection connection = connection()) {
            connection.setAutoCommit(false);
            boolean committed = false;
            try {
                MembershipMutationResult result;
                if (paidMembershipReceipt(connection, mutation.operationId()) != null
                        || assignmentTurnInReceipt(connection, mutation.operationId()) != null
                        || assignmentTurnInOperation(connection, mutation.operationId()) != null
                        || atomicBenefitReceipt(connection, mutation.operationId()) != null
                        || kitPackageUnpackReceipt(connection, mutation.operationId()) != null
                        || operationExists(connection, "player_state_operations", mutation.operationId())
                        || operationExists(connection, "assignment_progress_operations", mutation.operationId())
                        || operationExists(connection, "trusted_shop_stock_operations", mutation.operationId())) {
                    result = currentMembershipResult(
                            connection,
                            mutation.playerUuid(),
                            MembershipMutationResult.Outcome.OPERATION_ID_CONFLICT
                    );
                } else if (unsettledPaidMembershipReceipt(connection, mutation.playerUuid()) != null
                        || unsettledAssignmentTurnInReceipt(connection, mutation.playerUuid()) != null
                        || unsettledAtomicBenefitReceipt(connection, mutation.playerUuid()) != null
                        || activeKitPackageUnpackReceipt(connection, mutation.playerUuid()) != null) {
                    result = currentMembershipResult(
                            connection,
                            mutation.playerUuid(),
                            MembershipMutationResult.Outcome.PRECONDITION_FAILED
                    );
                } else {
                    result = mutateMembership(connection, mutation, callerIntentFingerprint);
                }
                injectMembershipMutationFault(MembershipMutationCheckpoint.BEFORE_COMMIT);
                connection.commit();
                committed = true;
                injectMembershipMutationFault(MembershipMutationCheckpoint.AFTER_COMMIT);
                return result;
            } catch (SQLException | RuntimeException ex) {
                if (!committed) {
                    try {
                        connection.rollback();
                    } catch (SQLException rollbackFailure) {
                        ex.addSuppressed(rollbackFailure);
                    }
                }
                throw ex;
            } finally {
                connection.setAutoCommit(true);
            }
        } catch (SQLException ex) {
            throw new StorageException("Could not mutate guild membership", ex);
        }
    }

    /**
     * Durably reserves a valid join or switch before any inventory is removed.
     */
    public PaidMembershipReceiptPrepareResult preparePaidMembershipReceipt(
            MembershipMutation mutation,
            List<ItemAmount> debit,
            Instant preparedAt
    ) {
        if (mutation == null) {
            throw new IllegalArgumentException("mutation cannot be null");
        }
        Objects.requireNonNull(preparedAt, "preparedAt");
        List<ItemAmount> exactDebit = validatePaidMembershipDebit(mutation, debit);
        String fingerprint = paidMembershipReceiptFingerprint(mutation, exactDebit);
        try (Connection connection = connection()) {
            connection.setAutoCommit(false);
            boolean committed = false;
            try {
                PaidMembershipReceipt existing = paidMembershipReceipt(connection, mutation.operationId());
                PaidMembershipReceiptPrepareResult result;
                if (existing != null) {
                    String existingFingerprint = paidMembershipReceiptFingerprint(connection, mutation.operationId());
                    result = new PaidMembershipReceiptPrepareResult(
                            existingFingerprint.equals(fingerprint)
                                    ? PaidMembershipReceiptPrepareResult.Outcome.REPLAYED
                                    : PaidMembershipReceiptPrepareResult.Outcome.OPERATION_ID_CONFLICT,
                            existing
                    );
                } else if (membershipOperation(connection, mutation.operationId()) != null
                        || assignmentTurnInReceipt(connection, mutation.operationId()) != null
                        || assignmentTurnInOperation(connection, mutation.operationId()) != null
                        || atomicBenefitReceipt(connection, mutation.operationId()) != null
                        || kitPackageUnpackReceipt(connection, mutation.operationId()) != null
                        || operationExists(connection, "player_state_operations", mutation.operationId())
                        || operationExists(connection, "assignment_progress_operations", mutation.operationId())
                        || operationExists(connection, "trusted_shop_stock_operations", mutation.operationId())) {
                    result = new PaidMembershipReceiptPrepareResult(
                            PaidMembershipReceiptPrepareResult.Outcome.OPERATION_ID_CONFLICT,
                            null
                    );
                } else {
                    PaidMembershipReceipt unsettled = unsettledPaidMembershipReceipt(connection, mutation.playerUuid());
                    if (unsettled != null
                            || hasUnsettledAssignmentTurnInReceipt(
                                    connection, mutation.playerUuid())
                            || hasUnsettledAtomicBenefitReceipt(
                                    connection, mutation.playerUuid())
                            || activeKitPackageUnpackReceipt(
                                    connection, mutation.playerUuid()) != null) {
                        result = new PaidMembershipReceiptPrepareResult(
                                PaidMembershipReceiptPrepareResult.Outcome.PLAYER_HAS_UNSETTLED,
                                unsettled
                        );
                    } else if (!membershipPreconditionMatches(mutation, findPlayer(connection, mutation.playerUuid()))) {
                        result = new PaidMembershipReceiptPrepareResult(
                                PaidMembershipReceiptPrepareResult.Outcome.PRECONDITION_FAILED,
                                null
                        );
                    } else {
                        insertPaidMembershipReceiptHeader(connection, mutation, fingerprint, preparedAt);
                        injectPaidMembershipReceiptFault(PaidMembershipReceiptCheckpoint.AFTER_PREPARE_HEADER);
                        insertPaidMembershipReceiptItems(connection, "paid_membership_receipt_debits",
                                mutation.operationId(), exactDebit);
                        insertPaidMembershipReceiptItems(connection, "paid_membership_receipt_stock",
                                mutation.operationId(), mutation.stockCredit());
                        insertPaidMembershipReceiptAssignments(connection, mutation);
                        injectPaidMembershipReceiptFault(PaidMembershipReceiptCheckpoint.AFTER_PREPARE_PAYLOAD);
                        result = new PaidMembershipReceiptPrepareResult(
                                PaidMembershipReceiptPrepareResult.Outcome.PREPARED,
                                new PaidMembershipReceipt(
                                        mutation.operationId(),
                                        PaidMembershipReceipt.State.PREPARED,
                                        mutation,
                                        exactDebit,
                                        preparedAt,
                                        null,
                                        null,
                                        null,
                                        null,
                                        null,
                                        null
                                )
                        );
                    }
                }
                injectPaidMembershipReceiptFault(PaidMembershipReceiptCheckpoint.BEFORE_PREPARE_COMMIT);
                connection.commit();
                committed = true;
                injectPaidMembershipReceiptFault(PaidMembershipReceiptCheckpoint.AFTER_PREPARE_COMMIT);
                return result;
            } catch (SQLException | RuntimeException ex) {
                rollbackUnlessCommitted(connection, committed, ex);
                throw ex;
            } finally {
                connection.setAutoCommit(true);
            }
        } catch (SQLException ex) {
            throw new StorageException("Could not prepare paid membership receipt", ex);
        }
    }

    /** Marks the durable start of the inventory boundary before Bukkit state is touched. */
    public PaidMembershipReceipt markPaidMembershipReceiptApplying(
            UUID operationId,
            Instant applyingAt
    ) {
        Objects.requireNonNull(operationId, "operationId");
        Objects.requireNonNull(applyingAt, "applyingAt");
        try (Connection connection = connection()) {
            connection.setAutoCommit(false);
            boolean committed = false;
            try {
                PaidMembershipReceipt receipt = requirePaidMembershipReceipt(connection, operationId);
                if (receipt.state() == PaidMembershipReceipt.State.CANCELLED) {
                    throw new IllegalStateException("cancelled paid membership receipt cannot start applying");
                }
                if (receipt.state() == PaidMembershipReceipt.State.PREPARED) {
                    updatePaidMembershipReceiptState(
                            connection,
                            operationId,
                            PaidMembershipReceipt.State.PREPARED,
                            PaidMembershipReceipt.State.APPLYING,
                            "applying_at",
                            applyingAt
                    );
                    injectPaidMembershipReceiptFault(PaidMembershipReceiptCheckpoint.AFTER_APPLYING_STATE_WRITE);
                    receipt = paidMembershipReceipt(connection, operationId);
                }
                injectPaidMembershipReceiptFault(PaidMembershipReceiptCheckpoint.BEFORE_APPLYING_COMMIT);
                connection.commit();
                committed = true;
                injectPaidMembershipReceiptFault(PaidMembershipReceiptCheckpoint.AFTER_APPLYING_COMMIT);
                return receipt;
            } catch (SQLException | RuntimeException ex) {
                rollbackUnlessCommitted(connection, committed, ex);
                throw ex;
            } finally {
                connection.setAutoCommit(true);
            }
        } catch (SQLException ex) {
            throw new StorageException("Could not mark paid membership receipt applying", ex);
        }
    }

    public PaidMembershipReceipt markPaidMembershipReceiptDebited(UUID operationId, Instant debitedAt) {
        Objects.requireNonNull(operationId, "operationId");
        Objects.requireNonNull(debitedAt, "debitedAt");
        try (Connection connection = connection()) {
            connection.setAutoCommit(false);
            boolean committed = false;
            try {
                PaidMembershipReceipt receipt = requirePaidMembershipReceipt(connection, operationId);
                if (receipt.state() == PaidMembershipReceipt.State.CANCELLED) {
                    throw new IllegalStateException("cancelled paid membership receipt cannot be marked debited");
                }
                if (receipt.state() == PaidMembershipReceipt.State.PREPARED) {
                    throw new IllegalStateException(
                            "paid membership receipt must start applying before it can be debited");
                }
                if (receipt.state() == PaidMembershipReceipt.State.APPLYING) {
                    updatePaidMembershipReceiptState(
                            connection,
                            operationId,
                            PaidMembershipReceipt.State.APPLYING,
                            PaidMembershipReceipt.State.DEBITED,
                            "debited_at",
                            debitedAt
                    );
                    injectPaidMembershipReceiptFault(PaidMembershipReceiptCheckpoint.AFTER_DEBIT_STATE_WRITE);
                    receipt = paidMembershipReceipt(connection, operationId);
                }
                injectPaidMembershipReceiptFault(PaidMembershipReceiptCheckpoint.BEFORE_DEBIT_COMMIT);
                connection.commit();
                committed = true;
                injectPaidMembershipReceiptFault(PaidMembershipReceiptCheckpoint.AFTER_DEBIT_COMMIT);
                return receipt;
            } catch (SQLException | RuntimeException ex) {
                rollbackUnlessCommitted(connection, committed, ex);
                throw ex;
            } finally {
                connection.setAutoCommit(true);
            }
        } catch (SQLException ex) {
            throw new StorageException("Could not mark paid membership receipt debited", ex);
        }
    }

    /**
     * Durably enters the restart re-debit boundary before Bukkit inventory is
     * touched. The existing committed timestamp preserves whether successful
     * recovery must return to DEBITED or COMMITTED.
     */
    public PaidMembershipReceipt markPaidMembershipReceiptRecovering(
            UUID operationId,
            Instant recoveringAt
    ) {
        Objects.requireNonNull(operationId, "operationId");
        Objects.requireNonNull(recoveringAt, "recoveringAt");
        try (Connection connection = connection()) {
            connection.setAutoCommit(false);
            boolean committed = false;
            try {
                PaidMembershipReceipt receipt = requirePaidMembershipReceipt(connection, operationId);
                if (receipt.state() == PaidMembershipReceipt.State.DEBITED
                        || receipt.state() == PaidMembershipReceipt.State.COMMITTED) {
                    PaidMembershipReceipt.State expectedState = receipt.state();
                    updatePaidMembershipReceiptState(
                            connection,
                            operationId,
                            expectedState,
                            PaidMembershipReceipt.State.RECOVERING,
                            "recovering_at",
                            recoveringAt
                    );
                    injectPaidMembershipReceiptFault(
                            PaidMembershipReceiptCheckpoint.AFTER_RECOVERING_STATE_WRITE);
                    receipt = paidMembershipReceipt(connection, operationId);
                } else if (receipt.state() != PaidMembershipReceipt.State.RECOVERING) {
                    throw new IllegalStateException(
                            "only a debited or committed paid membership receipt can start recovery");
                }
                injectPaidMembershipReceiptFault(PaidMembershipReceiptCheckpoint.BEFORE_RECOVERING_COMMIT);
                connection.commit();
                committed = true;
                injectPaidMembershipReceiptFault(PaidMembershipReceiptCheckpoint.AFTER_RECOVERING_COMMIT);
                return receipt;
            } catch (SQLException | RuntimeException ex) {
                rollbackUnlessCommitted(connection, committed, ex);
                throw ex;
            } finally {
                connection.setAutoCommit(true);
            }
        } catch (SQLException ex) {
            throw new StorageException("Could not mark paid membership receipt recovering", ex);
        }
    }

    /**
     * Confirms an exact restart re-debit and returns to the receipt state held
     * before recovery. This is replay-safe after a lost commit acknowledgement.
     */
    public PaidMembershipReceipt completePaidMembershipRecoveryDebit(
            UUID operationId,
            Instant debitedAt
    ) {
        Objects.requireNonNull(operationId, "operationId");
        Objects.requireNonNull(debitedAt, "debitedAt");
        try (Connection connection = connection()) {
            connection.setAutoCommit(false);
            boolean committed = false;
            try {
                PaidMembershipReceipt receipt = requirePaidMembershipReceipt(connection, operationId);
                if (receipt.state() == PaidMembershipReceipt.State.RECOVERING) {
                    PaidMembershipReceipt.State resumedState = recoveryResumeState(receipt);
                    updatePaidMembershipRecoveryState(
                            connection, operationId, resumedState, debitedAt);
                    injectPaidMembershipReceiptFault(
                            PaidMembershipReceiptCheckpoint.AFTER_RECOVERY_DEBIT_STATE_WRITE);
                    receipt = paidMembershipReceipt(connection, operationId);
                } else if (receipt.state() != PaidMembershipReceipt.State.DEBITED
                        && receipt.state() != PaidMembershipReceipt.State.COMMITTED) {
                    throw new IllegalStateException(
                            "paid membership receipt is not inside a recoverable debit boundary");
                }
                injectPaidMembershipReceiptFault(PaidMembershipReceiptCheckpoint.BEFORE_RECOVERY_DEBIT_COMMIT);
                connection.commit();
                committed = true;
                injectPaidMembershipReceiptFault(PaidMembershipReceiptCheckpoint.AFTER_RECOVERY_DEBIT_COMMIT);
                return receipt;
            } catch (SQLException | RuntimeException ex) {
                rollbackUnlessCommitted(connection, committed, ex);
                throw ex;
            } finally {
                connection.setAutoCommit(true);
            }
        } catch (SQLException ex) {
            throw new StorageException("Could not complete paid membership recovery debit", ex);
        }
    }

    /** Restores the pre-recovery state only when no inventory mutation occurred. */
    public PaidMembershipReceipt abortPaidMembershipRecoveryDebit(UUID operationId) {
        Objects.requireNonNull(operationId, "operationId");
        try (Connection connection = connection()) {
            connection.setAutoCommit(false);
            boolean committed = false;
            try {
                PaidMembershipReceipt receipt = requirePaidMembershipReceipt(connection, operationId);
                if (receipt.state() == PaidMembershipReceipt.State.RECOVERING) {
                    PaidMembershipReceipt.State resumedState = recoveryResumeState(receipt);
                    updatePaidMembershipRecoveryState(connection, operationId, resumedState, null);
                    injectPaidMembershipReceiptFault(
                            PaidMembershipReceiptCheckpoint.AFTER_RECOVERY_ABORT_STATE_WRITE);
                    receipt = paidMembershipReceipt(connection, operationId);
                } else if (receipt.state() != PaidMembershipReceipt.State.DEBITED
                        && receipt.state() != PaidMembershipReceipt.State.COMMITTED) {
                    throw new IllegalStateException(
                            "paid membership receipt is not inside a recoverable debit boundary");
                }
                injectPaidMembershipReceiptFault(PaidMembershipReceiptCheckpoint.BEFORE_RECOVERY_ABORT_COMMIT);
                connection.commit();
                committed = true;
                injectPaidMembershipReceiptFault(PaidMembershipReceiptCheckpoint.AFTER_RECOVERY_ABORT_COMMIT);
                return receipt;
            } catch (SQLException | RuntimeException ex) {
                rollbackUnlessCommitted(connection, committed, ex);
                throw ex;
            } finally {
                connection.setAutoCommit(true);
            }
        } catch (SQLException ex) {
            throw new StorageException("Could not abort paid membership recovery debit", ex);
        }
    }

    /**
     * Commits the stored membership payload and receipt COMMITTED state in one transaction.
     * COMMITTED remains unsettled until player-data recovery explicitly settles it.
     */
    public PaidMembershipReceiptFinalizationResult finalizePaidMembershipReceipt(UUID operationId) {
        return finalizePaidMembershipReceipt(operationId, Instant.now());
    }

    public PaidMembershipReceiptFinalizationResult finalizePaidMembershipReceipt(
            UUID operationId,
            Instant committedAt
    ) {
        Objects.requireNonNull(operationId, "operationId");
        Objects.requireNonNull(committedAt, "committedAt");
        try (Connection connection = connection()) {
            connection.setAutoCommit(false);
            boolean committed = false;
            try {
                PaidMembershipReceipt receipt = requirePaidMembershipReceipt(connection, operationId);
                PaidMembershipReceiptFinalizationResult result;
                if (receipt.state() == PaidMembershipReceipt.State.PREPARED
                        || receipt.state() == PaidMembershipReceipt.State.APPLYING
                        || receipt.state() == PaidMembershipReceipt.State.RECOVERING) {
                    result = new PaidMembershipReceiptFinalizationResult(
                            PaidMembershipReceiptFinalizationResult.Outcome.NOT_DEBITED,
                            receipt,
                            null
                    );
                } else if (receipt.state() == PaidMembershipReceipt.State.CANCELLED) {
                    result = new PaidMembershipReceiptFinalizationResult(
                            PaidMembershipReceiptFinalizationResult.Outcome.CANCELLED,
                            receipt,
                            null
                    );
                } else {
                    MembershipMutationResult membershipResult = mutateMembership(
                            connection, receipt.mutation(), null);
                    injectPaidMembershipReceiptFault(PaidMembershipReceiptCheckpoint.AFTER_MEMBERSHIP_MUTATION);
                    if (membershipResult.committed()) {
                        if (receipt.state() == PaidMembershipReceipt.State.DEBITED) {
                            updatePaidMembershipReceiptState(
                                    connection,
                                    operationId,
                                    PaidMembershipReceipt.State.DEBITED,
                                    PaidMembershipReceipt.State.COMMITTED,
                                    "committed_at",
                                    committedAt
                            );
                            injectPaidMembershipReceiptFault(PaidMembershipReceiptCheckpoint.AFTER_COMMITTED_STATE_WRITE);
                            receipt = paidMembershipReceipt(connection, operationId);
                        }
                        result = new PaidMembershipReceiptFinalizationResult(
                                membershipResult.outcome() == MembershipMutationResult.Outcome.APPLIED
                                        ? PaidMembershipReceiptFinalizationResult.Outcome.COMMITTED
                                        : PaidMembershipReceiptFinalizationResult.Outcome.REPLAYED,
                                receipt,
                                membershipResult
                        );
                    } else {
                        result = new PaidMembershipReceiptFinalizationResult(
                                PaidMembershipReceiptFinalizationResult.Outcome.MEMBERSHIP_REJECTED,
                                receipt,
                                membershipResult
                        );
                    }
                }
                injectPaidMembershipReceiptFault(PaidMembershipReceiptCheckpoint.BEFORE_FINALIZE_COMMIT);
                connection.commit();
                committed = true;
                injectPaidMembershipReceiptFault(PaidMembershipReceiptCheckpoint.AFTER_FINALIZE_COMMIT);
                return result;
            } catch (SQLException | RuntimeException ex) {
                rollbackUnlessCommitted(connection, committed, ex);
                throw ex;
            } finally {
                connection.setAutoCommit(true);
            }
        } catch (SQLException ex) {
            throw new StorageException("Could not finalize paid membership receipt", ex);
        }
    }

    public PaidMembershipReceipt cancelPaidMembershipReceipt(UUID operationId, Instant cancelledAt) {
        Objects.requireNonNull(operationId, "operationId");
        Objects.requireNonNull(cancelledAt, "cancelledAt");
        try (Connection connection = connection()) {
            connection.setAutoCommit(false);
            boolean committed = false;
            try {
                PaidMembershipReceipt receipt = requirePaidMembershipReceipt(connection, operationId);
                if (receipt.state() != PaidMembershipReceipt.State.PREPARED
                        && receipt.state() != PaidMembershipReceipt.State.APPLYING
                        && receipt.state() != PaidMembershipReceipt.State.CANCELLED) {
                    throw new IllegalStateException(
                            "only a pre-debit paid membership receipt can be cancelled");
                }
                if (receipt.state() == PaidMembershipReceipt.State.PREPARED
                        || receipt.state() == PaidMembershipReceipt.State.APPLYING) {
                    PaidMembershipReceipt.State expectedState = receipt.state();
                    updatePaidMembershipReceiptState(
                            connection,
                            operationId,
                            expectedState,
                            PaidMembershipReceipt.State.CANCELLED,
                            "cancelled_at",
                            cancelledAt
                    );
                    injectPaidMembershipReceiptFault(PaidMembershipReceiptCheckpoint.AFTER_CANCEL_STATE_WRITE);
                    receipt = paidMembershipReceipt(connection, operationId);
                }
                injectPaidMembershipReceiptFault(PaidMembershipReceiptCheckpoint.BEFORE_CANCEL_COMMIT);
                connection.commit();
                committed = true;
                injectPaidMembershipReceiptFault(PaidMembershipReceiptCheckpoint.AFTER_CANCEL_COMMIT);
                return receipt;
            } catch (SQLException | RuntimeException ex) {
                rollbackUnlessCommitted(connection, committed, ex);
                throw ex;
            } finally {
                connection.setAutoCommit(true);
            }
        } catch (SQLException ex) {
            throw new StorageException("Could not cancel paid membership receipt", ex);
        }
    }

    /**
     * Marks a committed receipt settled only after a freshly loaded player marker proves
     * that the cross-database hand-off survived player-data persistence.
     */
    public PaidMembershipReceipt settlePaidMembershipReceipt(UUID operationId, Instant settledAt) {
        Objects.requireNonNull(operationId, "operationId");
        Objects.requireNonNull(settledAt, "settledAt");
        try (Connection connection = connection()) {
            connection.setAutoCommit(false);
            boolean committed = false;
            try {
                PaidMembershipReceipt receipt = requirePaidMembershipReceipt(connection, operationId);
                if (receipt.state() != PaidMembershipReceipt.State.COMMITTED
                        && receipt.state() != PaidMembershipReceipt.State.SETTLED) {
                    throw new IllegalStateException(
                            "only a committed paid membership receipt can be settled");
                }
                if (receipt.state() == PaidMembershipReceipt.State.COMMITTED) {
                    updatePaidMembershipReceiptState(
                            connection,
                            operationId,
                            PaidMembershipReceipt.State.COMMITTED,
                            PaidMembershipReceipt.State.SETTLED,
                            "settled_at",
                            settledAt
                    );
                    injectPaidMembershipReceiptFault(PaidMembershipReceiptCheckpoint.AFTER_SETTLED_STATE_WRITE);
                    receipt = paidMembershipReceipt(connection, operationId);
                }
                injectPaidMembershipReceiptFault(PaidMembershipReceiptCheckpoint.BEFORE_SETTLE_COMMIT);
                connection.commit();
                committed = true;
                injectPaidMembershipReceiptFault(PaidMembershipReceiptCheckpoint.AFTER_SETTLE_COMMIT);
                return receipt;
            } catch (SQLException | RuntimeException ex) {
                rollbackUnlessCommitted(connection, committed, ex);
                throw ex;
            } finally {
                connection.setAutoCommit(true);
            }
        } catch (SQLException ex) {
            throw new StorageException("Could not settle paid membership receipt", ex);
        }
    }

    public PaidMembershipReceipt paidMembershipReceipt(UUID operationId) {
        Objects.requireNonNull(operationId, "operationId");
        try (Connection connection = connection()) {
            return paidMembershipReceipt(connection, operationId);
        } catch (SQLException ex) {
            throw new StorageException("Could not load paid membership receipt", ex);
        }
    }

    public PaidMembershipReceipt unsettledPaidMembershipReceipt(UUID playerUuid) {
        Objects.requireNonNull(playerUuid, "playerUuid");
        try (Connection connection = connection()) {
            return unsettledPaidMembershipReceipt(connection, playerUuid);
        } catch (SQLException ex) {
            throw new StorageException("Could not load unsettled paid membership receipt", ex);
        }
    }

    /**
     * Atomically applies an assignment turn-in that does not cross the Bukkit
     * inventory boundary. Delivery mutations must use the durable receipt flow.
     */
    public AssignmentTurnInResult mutateAssignmentTurnIn(AssignmentTurnInMutation mutation) {
        Objects.requireNonNull(mutation, "mutation");
        if (mutation.hasInventoryDebit()) {
            throw new IllegalArgumentException("delivery turn-ins must be finalized through a durable receipt");
        }
        try (Connection connection = connection()) {
            connection.setAutoCommit(false);
            boolean committed = false;
            try {
                AssignmentTurnInResult result;
                if (assignmentTurnInReceipt(connection, mutation.operationId()) != null
                        || paidMembershipReceipt(connection, mutation.operationId()) != null
                        || membershipOperation(connection, mutation.operationId()) != null
                        || atomicBenefitReceipt(connection, mutation.operationId()) != null
                        || kitPackageUnpackReceipt(connection, mutation.operationId()) != null
                        || operationExists(connection, "player_state_operations", mutation.operationId())
                        || operationExists(connection, "assignment_progress_operations", mutation.operationId())
                        || operationExists(connection, "trusted_shop_stock_operations", mutation.operationId())) {
                    result = currentAssignmentTurnInResult(
                            connection, mutation.playerUuid(), AssignmentTurnInResult.Outcome.OPERATION_ID_CONFLICT);
                } else if (assignmentTurnInOperation(connection, mutation.operationId()) != null) {
                    result = mutateAssignmentTurnIn(connection, mutation);
                } else if (activePaidMembershipReceipt(connection, mutation.playerUuid()) != null
                        || unsettledAssignmentTurnInReceipt(connection, mutation.playerUuid()) != null
                        || activeAtomicBenefitReceipt(connection, mutation.playerUuid()) != null
                        || activeKitPackageUnpackReceipt(connection, mutation.playerUuid()) != null) {
                    result = currentAssignmentTurnInResult(
                            connection, mutation.playerUuid(), AssignmentTurnInResult.Outcome.PRECONDITION_FAILED);
                } else {
                    result = mutateAssignmentTurnIn(connection, mutation);
                }
                injectAssignmentTurnInFault(AssignmentTurnInCheckpoint.BEFORE_DIRECT_COMMIT);
                connection.commit();
                committed = true;
                injectAssignmentTurnInFault(AssignmentTurnInCheckpoint.AFTER_DIRECT_COMMIT);
                return result;
            } catch (SQLException | RuntimeException ex) {
                rollbackUnlessCommitted(connection, committed, ex);
                throw ex;
            } finally {
                connection.setAutoCommit(true);
            }
        } catch (SQLException ex) {
            throw new StorageException("Could not turn in guild assignments", ex);
        }
    }

    /** Durably reserves an exact delivery plan before inventory is touched. */
    public AssignmentTurnInReceiptPrepareResult prepareAssignmentTurnInReceipt(
            AssignmentTurnInMutation mutation,
            Instant preparedAt
    ) {
        Objects.requireNonNull(mutation, "mutation");
        Objects.requireNonNull(preparedAt, "preparedAt");
        if (!mutation.hasInventoryDebit()) {
            throw new IllegalArgumentException("assignment receipt requires an exact delivery debit");
        }
        String fingerprint = assignmentTurnInFingerprint(mutation);
        try (Connection connection = connection()) {
            connection.setAutoCommit(false);
            boolean committed = false;
            try {
                AssignmentTurnInReceipt existing = assignmentTurnInReceipt(connection, mutation.operationId());
                AssignmentTurnInReceiptPrepareResult result;
                if (existing != null) {
                    String existingFingerprint = assignmentTurnInFingerprint(connection, mutation.operationId());
                    result = new AssignmentTurnInReceiptPrepareResult(
                            existingFingerprint.equals(fingerprint)
                                    ? AssignmentTurnInReceiptPrepareResult.Outcome.REPLAYED
                                    : AssignmentTurnInReceiptPrepareResult.Outcome.OPERATION_ID_CONFLICT,
                            existing
                    );
                } else if (assignmentTurnInOperation(connection, mutation.operationId()) != null
                        || membershipOperation(connection, mutation.operationId()) != null
                        || paidMembershipReceipt(connection, mutation.operationId()) != null
                        || atomicBenefitReceipt(connection, mutation.operationId()) != null
                        || kitPackageUnpackReceipt(connection, mutation.operationId()) != null
                        || operationExists(connection, "player_state_operations", mutation.operationId())
                        || operationExists(connection, "assignment_progress_operations", mutation.operationId())
                        || operationExists(connection, "trusted_shop_stock_operations", mutation.operationId())) {
                    result = new AssignmentTurnInReceiptPrepareResult(
                            AssignmentTurnInReceiptPrepareResult.Outcome.OPERATION_ID_CONFLICT, null);
                } else {
                    AssignmentTurnInReceipt unsettled =
                            unsettledAssignmentTurnInReceipt(connection, mutation.playerUuid());
                    if (unsettled != null
                            || unsettledPaidMembershipReceipt(
                                    connection, mutation.playerUuid()) != null
                            || hasUnsettledAtomicBenefitReceipt(
                                    connection, mutation.playerUuid())
                            || activeKitPackageUnpackReceipt(
                                    connection, mutation.playerUuid()) != null) {
                        result = new AssignmentTurnInReceiptPrepareResult(
                                AssignmentTurnInReceiptPrepareResult.Outcome.PLAYER_HAS_UNSETTLED,
                                unsettled
                        );
                    } else if (!assignmentTurnInPreconditionMatches(connection, mutation)) {
                        result = new AssignmentTurnInReceiptPrepareResult(
                                AssignmentTurnInReceiptPrepareResult.Outcome.PRECONDITION_FAILED, null);
                    } else {
                        insertAssignmentTurnInReceipt(connection, mutation, fingerprint, preparedAt);
                        injectAssignmentTurnInFault(AssignmentTurnInCheckpoint.AFTER_PREPARE_HEADER);
                        insertAssignmentTurnInExpectations(connection, mutation);
                        injectAssignmentTurnInFault(AssignmentTurnInCheckpoint.AFTER_PREPARE_EXPECTATIONS);
                        insertAssignmentTurnInDeliveries(connection, mutation);
                        injectAssignmentTurnInFault(AssignmentTurnInCheckpoint.AFTER_PREPARE_DELIVERIES);
                        insertAssignmentTurnInRules(connection, mutation);
                        injectAssignmentTurnInFault(AssignmentTurnInCheckpoint.AFTER_PREPARE_RULES);
                        result = new AssignmentTurnInReceiptPrepareResult(
                                AssignmentTurnInReceiptPrepareResult.Outcome.PREPARED,
                                new AssignmentTurnInReceipt(
                                        mutation.operationId(),
                                        AssignmentTurnInReceipt.State.PREPARED,
                                        mutation,
                                        mutation.exactDebit(),
                                        preparedAt,
                                        null,
                                        null,
                                        null,
                                        null,
                                        null,
                                        null
                                )
                        );
                    }
                }
                injectAssignmentTurnInFault(AssignmentTurnInCheckpoint.BEFORE_PREPARE_COMMIT);
                connection.commit();
                committed = true;
                injectAssignmentTurnInFault(AssignmentTurnInCheckpoint.AFTER_PREPARE_COMMIT);
                return result;
            } catch (SQLException | RuntimeException ex) {
                rollbackUnlessCommitted(connection, committed, ex);
                throw ex;
            } finally {
                connection.setAutoCommit(true);
            }
        } catch (SQLException ex) {
            throw new StorageException("Could not prepare assignment turn-in receipt", ex);
        }
    }

    public AssignmentTurnInReceipt markAssignmentTurnInReceiptApplying(UUID operationId, Instant applyingAt) {
        return transitionAssignmentTurnInReceipt(
                operationId,
                applyingAt,
                AssignmentTurnInReceipt.State.PREPARED,
                AssignmentTurnInReceipt.State.APPLYING,
                "applying_at",
                AssignmentTurnInCheckpoint.AFTER_APPLYING_STATE_WRITE,
                AssignmentTurnInCheckpoint.BEFORE_APPLYING_COMMIT,
                AssignmentTurnInCheckpoint.AFTER_APPLYING_COMMIT,
                "mark assignment turn-in receipt applying"
        );
    }

    public AssignmentTurnInReceipt markAssignmentTurnInReceiptDebited(UUID operationId, Instant debitedAt) {
        Objects.requireNonNull(operationId, "operationId");
        Objects.requireNonNull(debitedAt, "debitedAt");
        AssignmentTurnInReceipt current = assignmentTurnInReceipt(operationId);
        if (current == null) {
            throw new IllegalArgumentException("assignment turn-in receipt does not exist: " + operationId);
        }
        if (current.state() == AssignmentTurnInReceipt.State.PREPARED) {
            throw new IllegalStateException("assignment turn-in receipt must start applying before it can be debited");
        }
        if (current.state() != AssignmentTurnInReceipt.State.APPLYING) {
            if (current.state() == AssignmentTurnInReceipt.State.CANCELLED) {
                throw new IllegalStateException("cancelled assignment turn-in receipt cannot be marked debited");
            }
            return current;
        }
        return transitionAssignmentTurnInReceipt(
                operationId,
                debitedAt,
                AssignmentTurnInReceipt.State.APPLYING,
                AssignmentTurnInReceipt.State.DEBITED,
                "debited_at",
                AssignmentTurnInCheckpoint.AFTER_DEBIT_STATE_WRITE,
                AssignmentTurnInCheckpoint.BEFORE_DEBIT_COMMIT,
                AssignmentTurnInCheckpoint.AFTER_DEBIT_COMMIT,
                "mark assignment turn-in receipt debited"
        );
    }

    public AssignmentTurnInReceipt markAssignmentTurnInReceiptRecovering(
            UUID operationId,
            Instant recoveringAt
    ) {
        Objects.requireNonNull(operationId, "operationId");
        Objects.requireNonNull(recoveringAt, "recoveringAt");
        try (Connection connection = connection()) {
            connection.setAutoCommit(false);
            boolean committed = false;
            try {
                AssignmentTurnInReceipt receipt = requireAssignmentTurnInReceipt(connection, operationId);
                if (receipt.state() == AssignmentTurnInReceipt.State.DEBITED
                        || receipt.state() == AssignmentTurnInReceipt.State.COMMITTED) {
                    updateAssignmentTurnInReceiptState(
                            connection, operationId, receipt.state(), AssignmentTurnInReceipt.State.RECOVERING,
                            "recovering_at", recoveringAt);
                    injectAssignmentTurnInFault(AssignmentTurnInCheckpoint.AFTER_RECOVERING_STATE_WRITE);
                    receipt = assignmentTurnInReceipt(connection, operationId);
                } else if (receipt.state() != AssignmentTurnInReceipt.State.RECOVERING) {
                    throw new IllegalStateException("only a debited or committed assignment receipt can start recovery");
                }
                injectAssignmentTurnInFault(AssignmentTurnInCheckpoint.BEFORE_RECOVERING_COMMIT);
                connection.commit();
                committed = true;
                injectAssignmentTurnInFault(AssignmentTurnInCheckpoint.AFTER_RECOVERING_COMMIT);
                return receipt;
            } catch (SQLException | RuntimeException ex) {
                rollbackUnlessCommitted(connection, committed, ex);
                throw ex;
            } finally {
                connection.setAutoCommit(true);
            }
        } catch (SQLException ex) {
            throw new StorageException("Could not mark assignment turn-in receipt recovering", ex);
        }
    }

    public AssignmentTurnInReceipt completeAssignmentTurnInRecoveryDebit(
            UUID operationId,
            Instant debitedAt
    ) {
        return finishAssignmentTurnInRecovery(operationId, debitedAt, false);
    }

    public AssignmentTurnInReceipt abortAssignmentTurnInRecoveryDebit(UUID operationId) {
        return finishAssignmentTurnInRecovery(operationId, null, true);
    }

    public AssignmentTurnInReceiptFinalizationResult finalizeAssignmentTurnInReceipt(UUID operationId) {
        return finalizeAssignmentTurnInReceipt(operationId, Instant.now());
    }

    public AssignmentTurnInReceiptFinalizationResult finalizeAssignmentTurnInReceipt(
            UUID operationId,
            Instant committedAt
    ) {
        Objects.requireNonNull(operationId, "operationId");
        Objects.requireNonNull(committedAt, "committedAt");
        try (Connection connection = connection()) {
            connection.setAutoCommit(false);
            boolean committed = false;
            try {
                AssignmentTurnInReceipt receipt = requireAssignmentTurnInReceipt(connection, operationId);
                AssignmentTurnInReceiptFinalizationResult result;
                if (receipt.state() == AssignmentTurnInReceipt.State.PREPARED
                        || receipt.state() == AssignmentTurnInReceipt.State.APPLYING
                        || receipt.state() == AssignmentTurnInReceipt.State.RECOVERING) {
                    result = new AssignmentTurnInReceiptFinalizationResult(
                            AssignmentTurnInReceiptFinalizationResult.Outcome.NOT_DEBITED, receipt, null);
                } else if (receipt.state() == AssignmentTurnInReceipt.State.CANCELLED) {
                    result = new AssignmentTurnInReceiptFinalizationResult(
                            AssignmentTurnInReceiptFinalizationResult.Outcome.CANCELLED, receipt, null);
                } else {
                    AssignmentTurnInResult turnInResult = mutateAssignmentTurnIn(connection, receipt.mutation());
                    if (turnInResult.committed()) {
                        if (receipt.state() == AssignmentTurnInReceipt.State.DEBITED) {
                            updateAssignmentTurnInReceiptState(
                                    connection, operationId,
                                    AssignmentTurnInReceipt.State.DEBITED,
                                    AssignmentTurnInReceipt.State.COMMITTED,
                                    "committed_at", committedAt);
                            injectAssignmentTurnInFault(AssignmentTurnInCheckpoint.AFTER_COMMITTED_STATE_WRITE);
                            receipt = assignmentTurnInReceipt(connection, operationId);
                        }
                        result = new AssignmentTurnInReceiptFinalizationResult(
                                turnInResult.outcome() == AssignmentTurnInResult.Outcome.APPLIED
                                        ? AssignmentTurnInReceiptFinalizationResult.Outcome.COMMITTED
                                        : AssignmentTurnInReceiptFinalizationResult.Outcome.REPLAYED,
                                receipt,
                                turnInResult
                        );
                    } else {
                        result = new AssignmentTurnInReceiptFinalizationResult(
                                AssignmentTurnInReceiptFinalizationResult.Outcome.TURN_IN_REJECTED,
                                receipt,
                                turnInResult
                        );
                    }
                }
                injectAssignmentTurnInFault(AssignmentTurnInCheckpoint.BEFORE_FINALIZE_COMMIT);
                connection.commit();
                committed = true;
                injectAssignmentTurnInFault(AssignmentTurnInCheckpoint.AFTER_FINALIZE_COMMIT);
                return result;
            } catch (SQLException | RuntimeException ex) {
                rollbackUnlessCommitted(connection, committed, ex);
                throw ex;
            } finally {
                connection.setAutoCommit(true);
            }
        } catch (SQLException ex) {
            throw new StorageException("Could not finalize assignment turn-in receipt", ex);
        }
    }

    public AssignmentTurnInReceipt cancelAssignmentTurnInReceipt(UUID operationId, Instant cancelledAt) {
        Objects.requireNonNull(operationId, "operationId");
        Objects.requireNonNull(cancelledAt, "cancelledAt");
        AssignmentTurnInReceipt current = assignmentTurnInReceipt(operationId);
        if (current == null) {
            throw new IllegalArgumentException("assignment turn-in receipt does not exist: " + operationId);
        }
        if (current.state() == AssignmentTurnInReceipt.State.CANCELLED) {
            return current;
        }
        if (current.state() != AssignmentTurnInReceipt.State.PREPARED
                && current.state() != AssignmentTurnInReceipt.State.APPLYING) {
            throw new IllegalStateException("only a pre-debit assignment turn-in receipt can be cancelled");
        }
        return transitionAssignmentTurnInReceipt(
                operationId,
                cancelledAt,
                current.state(),
                AssignmentTurnInReceipt.State.CANCELLED,
                "cancelled_at",
                AssignmentTurnInCheckpoint.AFTER_CANCEL_STATE_WRITE,
                AssignmentTurnInCheckpoint.BEFORE_CANCEL_COMMIT,
                AssignmentTurnInCheckpoint.AFTER_CANCEL_COMMIT,
                "cancel assignment turn-in receipt"
        );
    }

    public AssignmentTurnInReceipt settleAssignmentTurnInReceipt(UUID operationId, Instant settledAt) {
        Objects.requireNonNull(operationId, "operationId");
        Objects.requireNonNull(settledAt, "settledAt");
        AssignmentTurnInReceipt current = assignmentTurnInReceipt(operationId);
        if (current == null) {
            throw new IllegalArgumentException("assignment turn-in receipt does not exist: " + operationId);
        }
        if (current.state() == AssignmentTurnInReceipt.State.SETTLED) {
            return current;
        }
        if (current.state() != AssignmentTurnInReceipt.State.COMMITTED) {
            throw new IllegalStateException("only a committed assignment turn-in receipt can be settled");
        }
        return transitionAssignmentTurnInReceipt(
                operationId,
                settledAt,
                AssignmentTurnInReceipt.State.COMMITTED,
                AssignmentTurnInReceipt.State.SETTLED,
                "settled_at",
                AssignmentTurnInCheckpoint.AFTER_SETTLED_STATE_WRITE,
                AssignmentTurnInCheckpoint.BEFORE_SETTLE_COMMIT,
                AssignmentTurnInCheckpoint.AFTER_SETTLE_COMMIT,
                "settle assignment turn-in receipt"
        );
    }

    public AssignmentTurnInReceipt assignmentTurnInReceipt(UUID operationId) {
        Objects.requireNonNull(operationId, "operationId");
        try (Connection connection = connection()) {
            return assignmentTurnInReceipt(connection, operationId);
        } catch (SQLException ex) {
            throw new StorageException("Could not load assignment turn-in receipt", ex);
        }
    }

    public AssignmentTurnInReceipt unsettledAssignmentTurnInReceipt(UUID playerUuid) {
        return activeAssignmentTurnInReceipt(playerUuid);
    }

    /**
     * Which open receipt reserves this player, so that {@link #mutatePlayerState} refuses every new
     * change of the player's progress or Assignment set. Reads only.
     *
     * @return the first in the order the mutations check them, or empty when nothing is reserved
     */
    public Optional<PlayerRecovery> reservingRecovery(UUID playerUuid) {
        Objects.requireNonNull(playerUuid, "playerUuid");
        try (Connection connection = connection()) {
            return reservingRecovery(connection, playerUuid);
        } catch (SQLException ex) {
            throw new StorageException("Could not read the player's open receipts", ex);
        }
    }

    /** Returns the single receipt that still reserves assignment mutation state. */
    public AssignmentTurnInReceipt activeAssignmentTurnInReceipt(UUID playerUuid) {
        Objects.requireNonNull(playerUuid, "playerUuid");
        try (Connection connection = connection()) {
            return unsettledAssignmentTurnInReceipt(connection, playerUuid);
        } catch (SQLException ex) {
            throw new StorageException("Could not load active assignment turn-in receipt", ex);
        }
    }

    /**
     * Returns every receipt whose player-data hand-off has not settled. Multiple
     * COMMITTED receipts may coexist so partial deliveries remain repeatable in
     * one connection.
     */
    public List<AssignmentTurnInReceipt> unsettledAssignmentTurnInReceipts(UUID playerUuid) {
        Objects.requireNonNull(playerUuid, "playerUuid");
        try (Connection connection = connection()) {
            return unsettledAssignmentTurnInReceipts(connection, playerUuid);
        } catch (SQLException ex) {
            throw new StorageException("Could not load unsettled assignment turn-in receipts", ex);
        }
    }

    public AtomicBenefitReceiptPrepareResult prepareKitClaimReceipt(
            UUID operationId,
            UUID playerUuid,
            String guildId,
            String kitId,
            int requiredLevel,
            long cooldownSeconds,
            byte[] exactPayload,
            Instant preparedAt
    ) {
        return prepareAtomicBenefitReceipt(new AtomicBenefitRequest(
                operationId,
                AtomicBenefitReceipt.Kind.KIT_CLAIM,
                playerUuid,
                requireText(guildId, "guildId"),
                requireText(kitId, "kitId"),
                null,
                exactPayload,
                requiredLevel,
                cooldownSeconds,
                null,
                0,
                0,
                0,
                null,
                preparedAt
        ));
    }

    public AtomicBenefitReceiptPrepareResult prepareBoostUseReceipt(
            UUID operationId,
            UUID playerUuid,
            String guildId,
            String boostKey,
            int requiredLevel,
            LocalDate useDate,
            int maxUses,
            byte[] exactPayload,
            Instant preparedAt
    ) {
        return prepareAtomicBenefitReceipt(new AtomicBenefitRequest(
                operationId,
                AtomicBenefitReceipt.Kind.BOOST_USE,
                playerUuid,
                requireText(guildId, "guildId"),
                requireText(boostKey, "boostKey"),
                null,
                exactPayload,
                requiredLevel,
                0L,
                Objects.requireNonNull(useDate, "useDate"),
                maxUses,
                0,
                0,
                null,
                preparedAt
        ));
    }

    public AtomicBenefitReceiptPrepareResult prepareShopMaterialPurchaseReceipt(
            UUID operationId,
            UUID playerUuid,
            String guildId,
            Material material,
            int expectedStock,
            int quantity,
            Material currency,
            int price,
            byte[] exactPayload,
            Instant preparedAt
    ) {
        Objects.requireNonNull(material, "material");
        Objects.requireNonNull(currency, "currency");
        if (isAirMaterial(material) || isAirMaterial(currency)) {
            throw new IllegalArgumentException("Shop material and currency must not be air");
        }
        if (expectedStock < 0) {
            throw new IllegalArgumentException("expectedStock must not be negative");
        }
        return prepareAtomicBenefitReceipt(new AtomicBenefitRequest(
                operationId,
                AtomicBenefitReceipt.Kind.SHOP_MATERIAL_PURCHASE,
                playerUuid,
                requireText(guildId, "guildId"),
                material.name(),
                null,
                exactPayload,
                0,
                0L,
                null,
                0,
                quantity,
                price,
                currency.name(),
                preparedAt
        ), expectedStock);
    }

    public AtomicBenefitReceiptPrepareResult prepareShopPotionPurchaseReceipt(
            UUID operationId,
            UUID playerUuid,
            String guildId,
            Material material,
            PotionType potionType,
            int expectedStock,
            int quantity,
            Material currency,
            int price,
            byte[] exactPayload,
            Instant preparedAt
    ) {
        Objects.requireNonNull(material, "material");
        Objects.requireNonNull(potionType, "potionType");
        Objects.requireNonNull(currency, "currency");
        if (isAirMaterial(material) || isAirMaterial(currency)) {
            throw new IllegalArgumentException("Shop potion material and currency must not be air");
        }
        if (expectedStock < 0) {
            throw new IllegalArgumentException("expectedStock must not be negative");
        }
        return prepareAtomicBenefitReceipt(new AtomicBenefitRequest(
                operationId,
                AtomicBenefitReceipt.Kind.SHOP_POTION_PURCHASE,
                playerUuid,
                requireText(guildId, "guildId"),
                material.name(),
                potionType.name(),
                exactPayload,
                0,
                0L,
                null,
                0,
                quantity,
                price,
                currency.name(),
                preparedAt
        ), expectedStock);
    }

    public AtomicBenefitReceipt markAtomicBenefitReceiptApplying(UUID operationId, Instant applyingAt) {
        return transitionAtomicBenefitReceipt(
                operationId,
                AtomicBenefitReceipt.State.PREPARED,
                AtomicBenefitReceipt.State.APPLYING,
                "applying_at",
                applyingAt,
                AtomicBenefitCheckpoint.AFTER_APPLYING_STATE_WRITE,
                AtomicBenefitCheckpoint.BEFORE_APPLYING_COMMIT,
                AtomicBenefitCheckpoint.AFTER_APPLYING_COMMIT
        );
    }

    public AtomicBenefitReceipt markAtomicBenefitReceiptApplied(UUID operationId, Instant appliedAt) {
        return transitionAtomicBenefitReceipt(
                operationId,
                AtomicBenefitReceipt.State.APPLYING,
                AtomicBenefitReceipt.State.APPLIED,
                "applied_at",
                appliedAt,
                AtomicBenefitCheckpoint.AFTER_APPLIED_STATE_WRITE,
                AtomicBenefitCheckpoint.BEFORE_APPLIED_COMMIT,
                AtomicBenefitCheckpoint.AFTER_APPLIED_COMMIT
        );
    }

    /**
     * Durably records that the player-side marker/effect/inventory has changed
     * but {@code Player#saveData()} has not yet been confirmed. Recovery must
     * quarantine this receipt instead of guessing whether the save reached
     * disk.
     */
    public AtomicBenefitReceipt markAtomicBenefitPlayerDataAmbiguous(UUID operationId) {
        return updateAtomicBenefitPlayerDataAmbiguity(
                operationId,
                true,
                AtomicBenefitCheckpoint.AFTER_PLAYER_DATA_AMBIGUOUS_WRITE,
                AtomicBenefitCheckpoint.BEFORE_PLAYER_DATA_AMBIGUOUS_COMMIT,
                AtomicBenefitCheckpoint.AFTER_PLAYER_DATA_AMBIGUOUS_COMMIT
        );
    }

    /** Clears the ambiguity flag only after {@code Player#saveData()} succeeds. */
    public AtomicBenefitReceipt confirmAtomicBenefitPlayerDataPersisted(UUID operationId) {
        return updateAtomicBenefitPlayerDataAmbiguity(
                operationId,
                false,
                AtomicBenefitCheckpoint.AFTER_PLAYER_DATA_CONFIRMED_WRITE,
                AtomicBenefitCheckpoint.BEFORE_PLAYER_DATA_CONFIRMED_COMMIT,
                AtomicBenefitCheckpoint.AFTER_PLAYER_DATA_CONFIRMED_COMMIT
        );
    }

    public AtomicBenefitReceipt markAtomicBenefitReceiptRecovering(UUID operationId, Instant recoveringAt) {
        Objects.requireNonNull(operationId, "operationId");
        Objects.requireNonNull(recoveringAt, "recoveringAt");
        try (Connection connection = connection()) {
            connection.setAutoCommit(false);
            boolean committed = false;
            try {
                AtomicBenefitReceipt receipt = requireAtomicBenefitReceipt(connection, operationId);
                if (receipt.state() == AtomicBenefitReceipt.State.APPLIED
                        || receipt.state() == AtomicBenefitReceipt.State.COMMITTED) {
                    updateAtomicBenefitReceiptState(
                            connection,
                            operationId,
                            receipt.state(),
                            AtomicBenefitReceipt.State.RECOVERING,
                            "recovering_at",
                            recoveringAt
                    );
                    injectAtomicBenefitFault(AtomicBenefitCheckpoint.AFTER_RECOVERING_STATE_WRITE);
                    receipt = atomicBenefitReceipt(connection, operationId);
                } else if (receipt.state() != AtomicBenefitReceipt.State.RECOVERING) {
                    throw new IllegalStateException("Only an applied or committed benefit can start recovery");
                }
                injectAtomicBenefitFault(AtomicBenefitCheckpoint.BEFORE_RECOVERING_COMMIT);
                connection.commit();
                committed = true;
                injectAtomicBenefitFault(AtomicBenefitCheckpoint.AFTER_RECOVERING_COMMIT);
                return receipt;
            } catch (SQLException | RuntimeException ex) {
                rollbackUnlessCommitted(connection, committed, ex);
                throw ex;
            } finally {
                connection.setAutoCommit(true);
            }
        } catch (SQLException ex) {
            throw new StorageException("Could not mark atomic benefit receipt recovering", ex);
        }
    }

    public AtomicBenefitReceipt completeAtomicBenefitRecovery(UUID operationId, Instant appliedAt) {
        return resumeAtomicBenefitRecovery(operationId, appliedAt, false);
    }

    public AtomicBenefitReceipt abortAtomicBenefitRecovery(UUID operationId) {
        return resumeAtomicBenefitRecovery(operationId, null, true);
    }

    public AtomicBenefitReceiptCommitResult commitAtomicBenefitReceipt(UUID operationId, Instant committedAt) {
        Objects.requireNonNull(operationId, "operationId");
        Objects.requireNonNull(committedAt, "committedAt");
        try (Connection connection = connection()) {
            connection.setAutoCommit(false);
            boolean committed = false;
            try {
                AtomicBenefitReceipt receipt = requireAtomicBenefitReceipt(connection, operationId);
                AtomicBenefitReceiptCommitResult result;
                if (receipt.playerDataAmbiguous()) {
                    result = new AtomicBenefitReceiptCommitResult(
                            AtomicBenefitReceiptCommitResult.Outcome.PRECONDITION_FAILED,
                            receipt
                    );
                } else if (receipt.state() == AtomicBenefitReceipt.State.COMMITTED
                        || receipt.state() == AtomicBenefitReceipt.State.SETTLED
                        || receipt.committedAt() != null) {
                    result = new AtomicBenefitReceiptCommitResult(
                            AtomicBenefitReceiptCommitResult.Outcome.REPLAYED,
                            receipt
                    );
                } else if (receipt.state() == AtomicBenefitReceipt.State.CANCELLED) {
                    result = new AtomicBenefitReceiptCommitResult(
                            AtomicBenefitReceiptCommitResult.Outcome.CANCELLED,
                            receipt
                    );
                } else if (receipt.state() != AtomicBenefitReceipt.State.APPLIED) {
                    result = new AtomicBenefitReceiptCommitResult(
                            AtomicBenefitReceiptCommitResult.Outcome.NOT_APPLIED,
                            receipt
                    );
                } else if (!atomicBenefitCommitPreconditionMatches(connection, receipt, committedAt)) {
                    result = new AtomicBenefitReceiptCommitResult(
                            AtomicBenefitReceiptCommitResult.Outcome.PRECONDITION_FAILED,
                            receipt
                    );
                } else {
                    int resultCount = applyAtomicBenefitCommit(connection, receipt, committedAt);
                    injectAtomicBenefitFault(AtomicBenefitCheckpoint.AFTER_BENEFIT_RESULT_WRITE);
                    updateAtomicBenefitCommitted(connection, operationId, resultCount, committedAt);
                    injectAtomicBenefitFault(AtomicBenefitCheckpoint.AFTER_COMMITTED_STATE_WRITE);
                    result = new AtomicBenefitReceiptCommitResult(
                            AtomicBenefitReceiptCommitResult.Outcome.COMMITTED,
                            atomicBenefitReceipt(connection, operationId)
                    );
                }
                injectAtomicBenefitFault(AtomicBenefitCheckpoint.BEFORE_BENEFIT_COMMIT);
                connection.commit();
                committed = true;
                injectAtomicBenefitFault(AtomicBenefitCheckpoint.AFTER_BENEFIT_COMMIT);
                return result;
            } catch (SQLException | RuntimeException ex) {
                rollbackUnlessCommitted(connection, committed, ex);
                throw ex;
            } finally {
                connection.setAutoCommit(true);
            }
        } catch (SQLException ex) {
            throw new StorageException("Could not commit atomic benefit receipt", ex);
        }
    }

    public AtomicBenefitReceipt cancelAtomicBenefitReceipt(UUID operationId, Instant cancelledAt) {
        Objects.requireNonNull(operationId, "operationId");
        Objects.requireNonNull(cancelledAt, "cancelledAt");
        try (Connection connection = connection()) {
            connection.setAutoCommit(false);
            boolean committed = false;
            try {
                AtomicBenefitReceipt receipt = requireAtomicBenefitReceipt(connection, operationId);
                if (receipt.state() == AtomicBenefitReceipt.State.CANCELLED) {
                    connection.commit();
                    return receipt;
                }
                if (receipt.state() != AtomicBenefitReceipt.State.PREPARED
                        && receipt.state() != AtomicBenefitReceipt.State.APPLYING) {
                    throw new IllegalStateException("Only an unapplied benefit receipt can be cancelled");
                }
                if (receipt.shopOperation()) {
                    restoreAtomicBenefitShopStock(connection, receipt, cancelledAt);
                    injectAtomicBenefitFault(AtomicBenefitCheckpoint.AFTER_CANCEL_STOCK_RESTORE);
                }
                updateAtomicBenefitReceiptState(
                        connection,
                        operationId,
                        receipt.state(),
                        AtomicBenefitReceipt.State.CANCELLED,
                        "cancelled_at",
                        cancelledAt
                );
                injectAtomicBenefitFault(AtomicBenefitCheckpoint.AFTER_CANCEL_STATE_WRITE);
                injectAtomicBenefitFault(AtomicBenefitCheckpoint.BEFORE_CANCEL_COMMIT);
                connection.commit();
                committed = true;
                injectAtomicBenefitFault(AtomicBenefitCheckpoint.AFTER_CANCEL_COMMIT);
                return atomicBenefitReceipt(connection, operationId);
            } catch (SQLException | RuntimeException ex) {
                rollbackUnlessCommitted(connection, committed, ex);
                throw ex;
            } finally {
                connection.setAutoCommit(true);
            }
        } catch (SQLException ex) {
            throw new StorageException("Could not cancel atomic benefit receipt", ex);
        }
    }

    public AtomicBenefitReceipt settleAtomicBenefitReceipt(UUID operationId, Instant settledAt) {
        return transitionAtomicBenefitReceipt(
                operationId,
                AtomicBenefitReceipt.State.COMMITTED,
                AtomicBenefitReceipt.State.SETTLED,
                "settled_at",
                settledAt,
                AtomicBenefitCheckpoint.AFTER_SETTLED_STATE_WRITE,
                AtomicBenefitCheckpoint.BEFORE_SETTLE_COMMIT,
                AtomicBenefitCheckpoint.AFTER_SETTLE_COMMIT
        );
    }

    public AtomicBenefitReceipt atomicBenefitReceipt(UUID operationId) {
        Objects.requireNonNull(operationId, "operationId");
        try (Connection connection = connection()) {
            return atomicBenefitReceipt(connection, operationId);
        } catch (SQLException ex) {
            throw new StorageException("Could not load atomic benefit receipt", ex);
        }
    }

    public AtomicBenefitReceipt activeAtomicBenefitReceipt(UUID playerUuid) {
        Objects.requireNonNull(playerUuid, "playerUuid");
        try (Connection connection = connection()) {
            return activeAtomicBenefitReceipt(connection, playerUuid);
        } catch (SQLException ex) {
            throw new StorageException("Could not load active atomic benefit receipt", ex);
        }
    }

    public List<AtomicBenefitReceipt> unsettledAtomicBenefitReceipts(UUID playerUuid) {
        Objects.requireNonNull(playerUuid, "playerUuid");
        try (Connection connection = connection()) {
            return unsettledAtomicBenefitReceipts(connection, playerUuid);
        } catch (SQLException ex) {
            throw new StorageException("Could not load unsettled atomic benefit receipts", ex);
        }
    }

    public long atomicBenefitReceiptWatermark(UUID playerUuid) {
        Objects.requireNonNull(playerUuid, "playerUuid");
        try (Connection connection = connection();
             PreparedStatement statement = connection.prepareStatement("""
                     SELECT COALESCE(MAX(player_sequence), 0) AS watermark
                     FROM atomic_benefit_receipts
                     WHERE player_uuid = ?
                     """)) {
            statement.setString(1, playerUuid.toString());
            try (ResultSet resultSet = statement.executeQuery()) {
                return resultSet.next() ? resultSet.getLong("watermark") : 0L;
            }
        } catch (SQLException ex) {
            throw new StorageException("Could not load atomic benefit receipt watermark", ex);
        }
    }

    /** Durably reserves both sides of one exact Kit-package inventory transition. */
    public KitPackageUnpackReceiptPrepareResult prepareKitPackageUnpackReceipt(
            UUID operationId,
            UUID playerUuid,
            byte[] originalSnapshot,
            byte[] plannedSnapshot,
            Instant preparedAt
    ) {
        Objects.requireNonNull(operationId, "operationId");
        Objects.requireNonNull(playerUuid, "playerUuid");
        Objects.requireNonNull(originalSnapshot, "originalSnapshot");
        Objects.requireNonNull(plannedSnapshot, "plannedSnapshot");
        Objects.requireNonNull(preparedAt, "preparedAt");
        if (originalSnapshot.length == 0 || plannedSnapshot.length == 0) {
            throw new IllegalArgumentException("Kit-package inventory snapshots must not be empty");
        }
        String requestFingerprint = kitPackageUnpackReceiptFingerprint(
                operationId, playerUuid, originalSnapshot, plannedSnapshot);
        try (Connection connection = connection()) {
            connection.setAutoCommit(false);
            boolean committed = false;
            try {
                KitPackageUnpackReceipt existing = kitPackageUnpackReceipt(
                        connection, operationId);
                KitPackageUnpackReceiptPrepareResult result;
                if (existing != null) {
                    result = new KitPackageUnpackReceiptPrepareResult(
                            existing.requestFingerprint().equals(requestFingerprint)
                                    ? KitPackageUnpackReceiptPrepareResult.Outcome.REPLAYED
                                    : KitPackageUnpackReceiptPrepareResult.Outcome.OPERATION_ID_CONFLICT,
                            existing
                    );
                } else if (kitPackageUnpackOperationIdCollides(connection, operationId)) {
                    result = new KitPackageUnpackReceiptPrepareResult(
                            KitPackageUnpackReceiptPrepareResult.Outcome.OPERATION_ID_CONFLICT,
                            null
                    );
                } else {
                    KitPackageUnpackReceipt active = activeKitPackageUnpackReceipt(
                            connection, playerUuid);
                    if (active != null || playerHasActiveMutationReceipt(connection, playerUuid)) {
                        result = new KitPackageUnpackReceiptPrepareResult(
                                KitPackageUnpackReceiptPrepareResult.Outcome.PLAYER_HAS_ACTIVE,
                                active
                        );
                    } else {
                        insertKitPackageUnpackReceipt(
                                connection,
                                operationId,
                                playerUuid,
                                requestFingerprint,
                                originalSnapshot,
                                plannedSnapshot,
                                preparedAt
                        );
                        injectKitPackageUnpackReceiptFault(
                                KitPackageUnpackReceiptCheckpoint.AFTER_PREPARE_WRITE);
                        result = new KitPackageUnpackReceiptPrepareResult(
                                KitPackageUnpackReceiptPrepareResult.Outcome.PREPARED,
                                requireKitPackageUnpackReceipt(connection, operationId)
                        );
                    }
                }
                injectKitPackageUnpackReceiptFault(
                        KitPackageUnpackReceiptCheckpoint.BEFORE_PREPARE_COMMIT);
                connection.commit();
                committed = true;
                injectKitPackageUnpackReceiptFault(
                        KitPackageUnpackReceiptCheckpoint.AFTER_PREPARE_COMMIT);
                return result;
            } catch (SQLException | RuntimeException ex) {
                rollbackUnlessCommitted(connection, committed, ex);
                throw ex;
            } finally {
                connection.setAutoCommit(true);
            }
        } catch (SQLException ex) {
            throw new StorageException("Could not prepare Kit-package unpack receipt", ex);
        }
    }

    /** Records that the exact planned inventory reached the player boundary. */
    public KitPackageUnpackReceipt markKitPackageUnpackReceiptApplied(
            UUID operationId,
            Instant appliedAt
    ) {
        return transitionKitPackageUnpackReceipt(
                operationId,
                KitPackageUnpackReceipt.State.PREPARED,
                KitPackageUnpackReceipt.State.APPLIED,
                "applied_at",
                appliedAt,
                KitPackageUnpackReceiptCheckpoint.AFTER_APPLIED_WRITE,
                KitPackageUnpackReceiptCheckpoint.BEFORE_APPLIED_COMMIT,
                KitPackageUnpackReceiptCheckpoint.AFTER_APPLIED_COMMIT,
                "apply Kit-package unpack receipt"
        );
    }

    /** Releases an APPLIED receipt only after a later fresh-join reconciliation. */
    public KitPackageUnpackReceipt settleKitPackageUnpackReceipt(
            UUID operationId,
            Instant settledAt
    ) {
        return transitionKitPackageUnpackReceipt(
                operationId,
                KitPackageUnpackReceipt.State.APPLIED,
                KitPackageUnpackReceipt.State.SETTLED,
                "settled_at",
                settledAt,
                KitPackageUnpackReceiptCheckpoint.AFTER_SETTLED_WRITE,
                KitPackageUnpackReceiptCheckpoint.BEFORE_SETTLE_COMMIT,
                KitPackageUnpackReceiptCheckpoint.AFTER_SETTLE_COMMIT,
                "settle Kit-package unpack receipt"
        );
    }

    /** Abandons an unapplied receipt while the exact original inventory still owns the boundary. */
    public KitPackageUnpackReceipt cancelKitPackageUnpackReceipt(
            UUID operationId,
            Instant cancelledAt
    ) {
        return transitionKitPackageUnpackReceipt(
                operationId,
                KitPackageUnpackReceipt.State.PREPARED,
                KitPackageUnpackReceipt.State.CANCELLED,
                "cancelled_at",
                cancelledAt,
                KitPackageUnpackReceiptCheckpoint.AFTER_CANCELLED_WRITE,
                KitPackageUnpackReceiptCheckpoint.BEFORE_CANCEL_COMMIT,
                KitPackageUnpackReceiptCheckpoint.AFTER_CANCEL_COMMIT,
                "cancel Kit-package unpack receipt"
        );
    }

    public KitPackageUnpackReceipt kitPackageUnpackReceipt(UUID operationId) {
        Objects.requireNonNull(operationId, "operationId");
        try (Connection connection = connection()) {
            return kitPackageUnpackReceipt(connection, operationId);
        } catch (SQLException ex) {
            throw new StorageException("Could not load Kit-package unpack receipt", ex);
        }
    }

    public KitPackageUnpackReceipt activeKitPackageUnpackReceipt(UUID playerUuid) {
        Objects.requireNonNull(playerUuid, "playerUuid");
        try (Connection connection = connection()) {
            return activeKitPackageUnpackReceipt(connection, playerUuid);
        } catch (SQLException ex) {
            throw new StorageException("Could not load active Kit-package unpack receipt", ex);
        }
    }

    /** Applies one trusted progression or complete Assignment-set change atomically. */
    public PlayerStateMutationResult mutatePlayerState(PlayerStateMutation mutation) {
        return mutatePlayerStateOperation(mutation, null);
    }

    /** Applies and permanently retains one caller-owned trusted player-state mutation. */
    public PlayerStateMutationResult mutatePlayerStateForCaller(
            PlayerStateMutation mutation,
            String callerIntentFingerprint
    ) {
        return mutatePlayerStateOperation(
                mutation,
                requireCallerIntentFingerprint(callerIntentFingerprint)
        );
    }

    /** Looks up a caller-owned player-state result before mutable preconditions are rebuilt. */
    public CallerOperationLookup<PlayerStateMutationResult> lookupPlayerStateCallerOperation(
            UUID operationId,
            String callerIntentFingerprint
    ) {
        Objects.requireNonNull(operationId, "operationId");
        String fingerprint = requireCallerIntentFingerprint(callerIntentFingerprint);
        try (Connection connection = connection()) {
            StoredPlayerStateOperation existing = playerStateOperation(connection, operationId);
            if (existing != null) {
                if (!callerOperationMatches(existing.callerRetained(),
                        existing.callerIntentFingerprint(), fingerprint)) {
                    return CallerOperationLookup.conflict();
                }
                return CallerOperationLookup.replayed(replayedPlayerStateResult(existing));
            }
            return operationIdClaimedOutsidePlayerState(connection, operationId)
                    ? CallerOperationLookup.conflict()
                    : CallerOperationLookup.notFound();
        } catch (SQLException ex) {
            throw new StorageException("Could not look up caller player-state operation", ex);
        }
    }

    private PlayerStateMutationResult mutatePlayerStateOperation(
            PlayerStateMutation mutation,
            String callerIntentFingerprint
    ) {
        Objects.requireNonNull(mutation, "mutation");
        String fingerprint = playerStateMutationFingerprint(mutation);
        try (Connection connection = connection()) {
            connection.setAutoCommit(false);
            boolean committed = false;
            try {
                StoredPlayerStateOperation existing = playerStateOperation(
                        connection, mutation.operationId());
                PlayerStateMutationResult result;
                if (existing != null) {
                    if (!operationReplayMatches(
                            existing.requestFingerprint(),
                            existing.callerRetained(),
                            existing.callerIntentFingerprint(),
                            fingerprint,
                            callerIntentFingerprint
                    )) {
                        result = currentPlayerStateMutationResult(
                                connection,
                                mutation.playerUuid(),
                                PlayerStateMutationResult.Outcome.OPERATION_ID_CONFLICT
                        );
                    } else {
                        result = replayedPlayerStateResult(existing);
                    }
                } else if (operationIdClaimedOutsidePlayerState(connection, mutation.operationId())) {
                    result = currentPlayerStateMutationResult(
                            connection,
                            mutation.playerUuid(),
                            PlayerStateMutationResult.Outcome.OPERATION_ID_CONFLICT
                    );
                } else if (playerHasActiveMutationReceipt(connection, mutation.playerUuid())) {
                    result = currentPlayerStateMutationResult(
                            connection,
                            mutation.playerUuid(),
                            PlayerStateMutationResult.Outcome.PRECONDITION_FAILED
                    );
                } else {
                    claimPlayerStateOperation(
                            connection, mutation, fingerprint, callerIntentFingerprint);
                    injectTrustedMutationFault(TrustedMutationCheckpoint.PLAYER_STATE_AFTER_OPERATION_CLAIM);
                    PlayerGuildState current = findPlayer(connection, mutation.playerUuid());
                    if (!playerStateMutationPreconditionMatches(mutation, current)) {
                        List<ActiveAssignment> currentAssignments = assignments(
                                connection, mutation.playerUuid());
                        finishPlayerStateOperation(
                                connection,
                                mutation.operationId(),
                                PlayerStateMutationResult.Outcome.PRECONDITION_FAILED,
                                current,
                                currentAssignments
                        );
                        injectTrustedMutationFault(TrustedMutationCheckpoint.PLAYER_STATE_AFTER_RESULT_WRITE);
                        result = new PlayerStateMutationResult(
                                PlayerStateMutationResult.Outcome.PRECONDITION_FAILED,
                                current,
                                currentAssignments
                        );
                    } else {
                        applyPlayerStateMutation(connection, mutation);
                        PlayerGuildState committedState = findPlayer(connection, mutation.playerUuid());
                        List<ActiveAssignment> committedAssignments = assignments(
                                connection, mutation.playerUuid());
                        finishPlayerStateOperation(
                                connection,
                                mutation.operationId(),
                                PlayerStateMutationResult.Outcome.APPLIED,
                                committedState,
                                committedAssignments
                        );
                        injectTrustedMutationFault(TrustedMutationCheckpoint.PLAYER_STATE_AFTER_RESULT_WRITE);
                        result = new PlayerStateMutationResult(
                                PlayerStateMutationResult.Outcome.APPLIED,
                                committedState,
                                committedAssignments
                        );
                    }
                    if (callerIntentFingerprint == null) {
                        pruneTrustedOperationHistory(
                                connection,
                                "player_state_operations",
                                "player_state_operation_assignments",
                                mutation.playerUuid(),
                                mutation.operationId(),
                                PLAYER_STATE_OPERATION_RETENTION
                        );
                    }
                }
                injectTrustedMutationFault(TrustedMutationCheckpoint.PLAYER_STATE_BEFORE_COMMIT);
                connection.commit();
                committed = true;
                injectTrustedMutationFault(TrustedMutationCheckpoint.PLAYER_STATE_AFTER_COMMIT);
                return result;
            } catch (SQLException | RuntimeException ex) {
                rollbackUnlessCommitted(connection, committed, ex);
                throw ex;
            } finally {
                connection.setAutoCommit(true);
            }
        } catch (SQLException ex) {
            throw new StorageException("Could not mutate player state atomically", ex);
        }
    }

    /** Applies an exact, fingerprint-guarded Assignment progress batch atomically. */
    public AssignmentProgressMutationResult mutateAssignmentProgress(AssignmentProgressMutation mutation) {
        return mutateAssignmentProgressOperation(mutation, null);
    }

    /** Applies and permanently retains one caller-owned Assignment progress mutation. */
    public AssignmentProgressMutationResult mutateAssignmentProgressForCaller(
            AssignmentProgressMutation mutation,
            String callerIntentFingerprint
    ) {
        return mutateAssignmentProgressOperation(
                mutation,
                requireCallerIntentFingerprint(callerIntentFingerprint)
        );
    }

    /** Looks up a caller-owned Assignment-progress result before row snapshots are rebuilt. */
    public CallerOperationLookup<AssignmentProgressMutationResult>
            lookupAssignmentProgressCallerOperation(
                    UUID operationId,
                    String callerIntentFingerprint
            ) {
        Objects.requireNonNull(operationId, "operationId");
        String fingerprint = requireCallerIntentFingerprint(callerIntentFingerprint);
        try (Connection connection = connection()) {
            StoredAssignmentProgressOperation existing = assignmentProgressOperation(
                    connection, operationId);
            if (existing != null) {
                if (!callerOperationMatches(existing.callerRetained(),
                        existing.callerIntentFingerprint(), fingerprint)) {
                    return CallerOperationLookup.conflict();
                }
                return CallerOperationLookup.replayed(replayedAssignmentProgressResult(existing));
            }
            return operationIdClaimedOutsideAssignmentProgress(connection, operationId)
                    ? CallerOperationLookup.conflict()
                    : CallerOperationLookup.notFound();
        } catch (SQLException ex) {
            throw new StorageException("Could not look up caller Assignment progress operation", ex);
        }
    }

    /**
     * Durably records a caller-owned Assignment-progress request which has no
     * matching row to advance. The complete Assignment snapshot is guarded
     * and retained so a retry returns the original no-op result even after the
     * player's Assignments change.
     */
    public AssignmentProgressMutationResult recordAssignmentProgressCallerNoop(
            UUID operationId,
            String callerIntentFingerprint,
            UUID playerUuid,
            String expectedGuildId,
            Instant occurredAt,
            List<ActiveAssignment> expectedAssignments
    ) {
        Objects.requireNonNull(operationId, "operationId");
        Objects.requireNonNull(playerUuid, "playerUuid");
        Objects.requireNonNull(occurredAt, "occurredAt");
        String fingerprint = requireCallerIntentFingerprint(callerIntentFingerprint);
        if (expectedGuildId == null || expectedGuildId.isBlank()) {
            throw new IllegalArgumentException("expectedGuildId cannot be blank");
        }
        String normalizedGuildId = expectedGuildId.trim().toLowerCase(Locale.ROOT);
        List<ActiveAssignment> expectedSnapshot = normalizedAssignmentSnapshot(
                expectedAssignments);
        try (Connection connection = connection()) {
            connection.setAutoCommit(false);
            boolean committed = false;
            try {
                StoredAssignmentProgressOperation existing = assignmentProgressOperation(
                        connection, operationId);
                AssignmentProgressMutationResult result;
                if (existing != null) {
                    result = callerOperationMatches(
                            existing.callerRetained(),
                            existing.callerIntentFingerprint(),
                            fingerprint
                    )
                            ? replayedAssignmentProgressResult(existing)
                            : new AssignmentProgressMutationResult(
                                    AssignmentProgressMutationResult.Outcome.OPERATION_ID_CONFLICT,
                                    assignments(connection, playerUuid)
                            );
                } else if (operationIdClaimedOutsideAssignmentProgress(connection, operationId)) {
                    result = new AssignmentProgressMutationResult(
                            AssignmentProgressMutationResult.Outcome.OPERATION_ID_CONFLICT,
                            assignments(connection, playerUuid)
                    );
                } else if (playerHasAssignmentProgressBlockingReceipt(
                        connection, playerUuid)) {
                    result = new AssignmentProgressMutationResult(
                            AssignmentProgressMutationResult.Outcome.PRECONDITION_FAILED,
                            assignments(connection, playerUuid)
                    );
                } else {
                    PlayerGuildState currentPlayer = findPlayer(connection, playerUuid);
                    List<ActiveAssignment> currentAssignments = assignments(
                            connection, playerUuid);
                    AssignmentProgressMutationResult.Outcome outcome =
                            currentPlayer != null
                                    && currentPlayer.hasGuild()
                                    && currentPlayer.guildId().equalsIgnoreCase(normalizedGuildId)
                                    && currentAssignments.equals(expectedSnapshot)
                            ? AssignmentProgressMutationResult.Outcome.APPLIED
                            : AssignmentProgressMutationResult.Outcome.PRECONDITION_FAILED;
                    claimAssignmentProgressCallerNoop(
                            connection,
                            operationId,
                            playerUuid,
                            fingerprint,
                            occurredAt
                    );
                    injectTrustedMutationFault(
                            TrustedMutationCheckpoint.ASSIGNMENT_PROGRESS_AFTER_OPERATION_CLAIM);
                    finishAssignmentProgressOperation(
                            connection, operationId, outcome, currentAssignments);
                    injectTrustedMutationFault(
                            TrustedMutationCheckpoint.ASSIGNMENT_PROGRESS_AFTER_RESULT_WRITE);
                    result = new AssignmentProgressMutationResult(outcome, currentAssignments);
                }
                injectTrustedMutationFault(
                        TrustedMutationCheckpoint.ASSIGNMENT_PROGRESS_BEFORE_COMMIT);
                connection.commit();
                committed = true;
                injectTrustedMutationFault(
                        TrustedMutationCheckpoint.ASSIGNMENT_PROGRESS_AFTER_COMMIT);
                return result;
            } catch (SQLException | RuntimeException ex) {
                rollbackUnlessCommitted(connection, committed, ex);
                throw ex;
            } finally {
                connection.setAutoCommit(true);
            }
        } catch (SQLException ex) {
            throw new StorageException("Could not record caller Assignment-progress no-op", ex);
        }
    }

    private AssignmentProgressMutationResult mutateAssignmentProgressOperation(
            AssignmentProgressMutation mutation,
            String callerIntentFingerprint
    ) {
        Objects.requireNonNull(mutation, "mutation");
        String fingerprint = assignmentProgressMutationFingerprint(mutation);
        try (Connection connection = connection()) {
            connection.setAutoCommit(false);
            boolean committed = false;
            try {
                StoredAssignmentProgressOperation existing = assignmentProgressOperation(
                        connection, mutation.operationId());
                AssignmentProgressMutationResult result;
                if (existing != null) {
                    if (!operationReplayMatches(
                            existing.requestFingerprint(),
                            existing.callerRetained(),
                            existing.callerIntentFingerprint(),
                            fingerprint,
                            callerIntentFingerprint
                    )) {
                        result = new AssignmentProgressMutationResult(
                                AssignmentProgressMutationResult.Outcome.OPERATION_ID_CONFLICT,
                                assignments(connection, mutation.playerUuid())
                        );
                    } else {
                        result = replayedAssignmentProgressResult(existing);
                    }
                } else if (operationIdClaimedOutsideAssignmentProgress(
                        connection, mutation.operationId())) {
                    result = new AssignmentProgressMutationResult(
                            AssignmentProgressMutationResult.Outcome.OPERATION_ID_CONFLICT,
                            assignments(connection, mutation.playerUuid())
                    );
                } else if (playerHasAssignmentProgressBlockingReceipt(
                        connection, mutation.playerUuid())) {
                    result = new AssignmentProgressMutationResult(
                            AssignmentProgressMutationResult.Outcome.PRECONDITION_FAILED,
                            assignments(connection, mutation.playerUuid())
                    );
                } else {
                    claimAssignmentProgressOperation(
                            connection, mutation, fingerprint, callerIntentFingerprint);
                    injectTrustedMutationFault(
                            TrustedMutationCheckpoint.ASSIGNMENT_PROGRESS_AFTER_OPERATION_CLAIM);
                    if (!assignmentProgressMutationPreconditionMatches(connection, mutation)) {
                        List<ActiveAssignment> currentAssignments = assignments(
                                connection, mutation.playerUuid());
                        finishAssignmentProgressOperation(
                                connection,
                                mutation.operationId(),
                                AssignmentProgressMutationResult.Outcome.PRECONDITION_FAILED,
                                currentAssignments
                        );
                        injectTrustedMutationFault(
                                TrustedMutationCheckpoint.ASSIGNMENT_PROGRESS_AFTER_RESULT_WRITE);
                        result = new AssignmentProgressMutationResult(
                                AssignmentProgressMutationResult.Outcome.PRECONDITION_FAILED,
                                currentAssignments
                        );
                    } else {
                        applyAssignmentProgressMutation(connection, mutation);
                        List<ActiveAssignment> committedAssignments = assignments(
                                connection, mutation.playerUuid());
                        finishAssignmentProgressOperation(
                                connection,
                                mutation.operationId(),
                                AssignmentProgressMutationResult.Outcome.APPLIED,
                                committedAssignments
                        );
                        injectTrustedMutationFault(
                                TrustedMutationCheckpoint.ASSIGNMENT_PROGRESS_AFTER_RESULT_WRITE);
                        result = new AssignmentProgressMutationResult(
                                AssignmentProgressMutationResult.Outcome.APPLIED,
                                committedAssignments
                        );
                    }
                    if (callerIntentFingerprint == null) {
                        pruneTrustedOperationHistory(
                                connection,
                                "assignment_progress_operations",
                                "assignment_progress_operation_assignments",
                                mutation.playerUuid(),
                                mutation.operationId(),
                                ASSIGNMENT_PROGRESS_OPERATION_RETENTION
                        );
                    }
                }
                injectTrustedMutationFault(TrustedMutationCheckpoint.ASSIGNMENT_PROGRESS_BEFORE_COMMIT);
                connection.commit();
                committed = true;
                injectTrustedMutationFault(TrustedMutationCheckpoint.ASSIGNMENT_PROGRESS_AFTER_COMMIT);
                return result;
            } catch (SQLException | RuntimeException ex) {
                rollbackUnlessCommitted(connection, committed, ex);
                throw ex;
            } finally {
                connection.setAutoCommit(true);
            }
        } catch (SQLException ex) {
            throw new StorageException("Could not mutate Assignment progress atomically", ex);
        }
    }

    public void setProgress(UUID playerUuid, int xp, int level, Instant now) {
        try (Connection connection = connection();
             PreparedStatement statement = connection.prepareStatement("""
                     UPDATE players SET guild_xp = ?, level = ?, updated_at = ? WHERE player_uuid = ?
                     """)) {
            requireNoActiveAssignmentTurnInReceipt(connection, playerUuid);
            statement.setInt(1, Math.max(0, xp));
            statement.setInt(2, Math.max(1, level));
            statement.setString(3, now.toString());
            statement.setString(4, playerUuid.toString());
            statement.executeUpdate();
        } catch (SQLException ex) {
            throw new StorageException("Could not update guild progress", ex);
        }
    }

    public Boolean taskScoreboardPreference(UUID playerUuid) {
        try (Connection connection = connection();
             PreparedStatement statement = connection.prepareStatement("""
                     SELECT task_scoreboard_enabled FROM players WHERE player_uuid = ?
                     """)) {
            statement.setString(1, playerUuid.toString());
            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) {
                    return null;
                }
                int value = resultSet.getInt("task_scoreboard_enabled");
                return resultSet.wasNull() ? null : value != 0;
            }
        } catch (SQLException ex) {
            throw new StorageException("Could not load task scoreboard preference", ex);
        }
    }

    public void setTaskScoreboardPreference(UUID playerUuid, boolean enabled, Instant now) {
        try (Connection connection = connection();
             PreparedStatement statement = connection.prepareStatement("""
                     UPDATE players SET task_scoreboard_enabled = ?, updated_at = ? WHERE player_uuid = ?
                     """)) {
            statement.setInt(1, enabled ? 1 : 0);
            statement.setString(2, now.toString());
            statement.setString(3, playerUuid.toString());
            statement.executeUpdate();
        } catch (SQLException ex) {
            throw new StorageException("Could not update task scoreboard preference", ex);
        }
    }

    public Boolean guildPrefixPreference(UUID playerUuid) {
        try (Connection connection = connection();
             PreparedStatement statement = connection.prepareStatement("""
                     SELECT guild_prefix_enabled FROM players WHERE player_uuid = ?
                     """)) {
            statement.setString(1, playerUuid.toString());
            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) {
                    return null;
                }
                int value = resultSet.getInt("guild_prefix_enabled");
                return resultSet.wasNull() ? null : value != 0;
            }
        } catch (SQLException ex) {
            throw new StorageException("Could not load guild prefix preference", ex);
        }
    }

    public void setGuildPrefixPreference(UUID playerUuid, boolean enabled, Instant now) {
        try (Connection connection = connection();
             PreparedStatement statement = connection.prepareStatement("""
                     UPDATE players SET guild_prefix_enabled = ?, updated_at = ? WHERE player_uuid = ?
                     """)) {
            statement.setInt(1, enabled ? 1 : 0);
            statement.setString(2, now.toString());
            statement.setString(3, playerUuid.toString());
            statement.executeUpdate();
        } catch (SQLException ex) {
            throw new StorageException("Could not update guild prefix preference", ex);
        }
    }

    public Boolean passivePerksPreference(UUID playerUuid) {
        try (Connection connection = connection();
             PreparedStatement statement = connection.prepareStatement("""
                     SELECT passive_perks_enabled FROM players WHERE player_uuid = ?
                     """)) {
            statement.setString(1, playerUuid.toString());
            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) {
                    return null;
                }
                int value = resultSet.getInt("passive_perks_enabled");
                return resultSet.wasNull() ? null : value != 0;
            }
        } catch (SQLException ex) {
            throw new StorageException("Could not load passive perks preference", ex);
        }
    }

    public void setPassivePerksPreference(UUID playerUuid, boolean enabled, Instant now) {
        try (Connection connection = connection();
             PreparedStatement statement = connection.prepareStatement("""
                     UPDATE players SET passive_perks_enabled = ?, updated_at = ? WHERE player_uuid = ?
                     """)) {
            statement.setInt(1, enabled ? 1 : 0);
            statement.setString(2, now.toString());
            statement.setString(3, playerUuid.toString());
            statement.executeUpdate();
        } catch (SQLException ex) {
            throw new StorageException("Could not update passive perks preference", ex);
        }
    }

    public Map<String, Boolean> passivePerkPreferences(UUID playerUuid) {
        try (Connection connection = connection();
             PreparedStatement statement = connection.prepareStatement("""
                     SELECT guild_id, perk_key, enabled
                     FROM passive_perk_preferences
                     WHERE player_uuid = ?
                     """)) {
            statement.setString(1, playerUuid.toString());
            try (ResultSet resultSet = statement.executeQuery()) {
                Map<String, Boolean> preferences = new LinkedHashMap<>();
                while (resultSet.next()) {
                    preferences.put(
                            passivePerkPreferenceKey(resultSet.getString("guild_id"), resultSet.getString("perk_key")),
                            resultSet.getInt("enabled") != 0
                    );
                }
                return preferences;
            }
        } catch (SQLException ex) {
            throw new StorageException("Could not load passive perk preferences", ex);
        }
    }

    public Boolean passivePerkPreference(UUID playerUuid, String guildId, String perkKey) {
        try (Connection connection = connection();
             PreparedStatement statement = connection.prepareStatement("""
                     SELECT enabled
                     FROM passive_perk_preferences
                     WHERE player_uuid = ? AND guild_id = ? AND perk_key = ?
                     """)) {
            statement.setString(1, playerUuid.toString());
            statement.setString(2, normalizePreferenceKey(guildId));
            statement.setString(3, normalizePreferenceKey(perkKey));
            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) {
                    return null;
                }
                return resultSet.getInt("enabled") != 0;
            }
        } catch (SQLException ex) {
            throw new StorageException("Could not load passive perk preference", ex);
        }
    }

    public void setPassivePerkPreference(UUID playerUuid, String guildId, String perkKey, boolean enabled, Instant now) {
        try (Connection connection = connection();
             PreparedStatement statement = connection.prepareStatement("""
                     INSERT INTO passive_perk_preferences(player_uuid, guild_id, perk_key, enabled, updated_at)
                     VALUES (?, ?, ?, ?, ?)
                     ON CONFLICT(player_uuid, guild_id, perk_key)
                     DO UPDATE SET enabled = excluded.enabled, updated_at = excluded.updated_at
                     """)) {
            statement.setString(1, playerUuid.toString());
            statement.setString(2, normalizePreferenceKey(guildId));
            statement.setString(3, normalizePreferenceKey(perkKey));
            statement.setInt(4, enabled ? 1 : 0);
            statement.setString(5, now.toString());
            statement.executeUpdate();
        } catch (SQLException ex) {
            throw new StorageException("Could not update passive perk preference", ex);
        }
    }

    public List<ActiveAssignment> assignments(UUID playerUuid) {
        try (Connection connection = connection()) {
            return assignments(connection, playerUuid);
        } catch (SQLException ex) {
            throw new StorageException("Could not load assignments", ex);
        }
    }

    public List<ActiveAssignment> replaceAssignments(UUID playerUuid, String guildId, List<TaskDefinition> tasks, Instant issuedAt, Instant expiresAt) {
        try (Connection connection = connection()) {
            connection.setAutoCommit(false);
            try {
                requireNoActiveAssignmentTurnInReceipt(connection, playerUuid);
                deleteAssignments(connection, playerUuid);
                List<ActiveAssignment> assignments = insertAssignments(
                        connection, playerUuid, guildId, tasks, issuedAt, expiresAt);
                connection.commit();
                return List.copyOf(assignments);
            } catch (SQLException ex) {
                connection.rollback();
                throw ex;
            } finally {
                connection.setAutoCommit(true);
            }
        } catch (SQLException ex) {
            throw new StorageException("Could not replace assignments", ex);
        }
    }

    public void clearAssignments(UUID playerUuid) {
        try (Connection connection = connection()) {
            requireNoActiveAssignmentTurnInReceipt(connection, playerUuid);
            deleteAssignments(connection, playerUuid);
        } catch (SQLException ex) {
            throw new StorageException("Could not clear assignments", ex);
        }
    }

    public void updateAssignmentProgress(long assignmentId, int progress) {
        try (Connection connection = connection();
             PreparedStatement statement = connection.prepareStatement("""
                     UPDATE assignments SET progress = ? WHERE id = ? AND turned_in = 0
                     """)) {
            UUID playerUuid = assignmentPlayerUuid(connection, assignmentId);
            if (playerUuid != null) {
                requireNoActiveAssignmentTurnInReceipt(connection, playerUuid);
            }
            statement.setInt(1, progress);
            statement.setLong(2, assignmentId);
            statement.executeUpdate();
        } catch (SQLException ex) {
            throw new StorageException("Could not update assignment progress", ex);
        }
    }

    public void markAssignmentsTurnedIn(List<Long> assignmentIds) {
        if (assignmentIds.isEmpty()) {
            return;
        }
        try (Connection connection = connection();
             PreparedStatement statement = connection.prepareStatement("UPDATE assignments SET turned_in = 1 WHERE id = ?")) {
            requireNoActiveAssignmentTurnInReceipt(connection, assignmentIds);
            for (Long assignmentId : assignmentIds) {
                statement.setLong(1, assignmentId);
                statement.addBatch();
            }
            statement.executeBatch();
        } catch (SQLException ex) {
            throw new StorageException("Could not mark assignments turned in", ex);
        }
    }

    public AssignmentStreak assignmentStreak(UUID playerUuid, String guildId, Instant now) {
        try (Connection connection = connection();
             PreparedStatement statement = connection.prepareStatement("""
                     SELECT streak_days, last_completion_date, updated_at
                     FROM assignment_streaks
                     WHERE player_uuid = ? AND guild_id = ?
                     """)) {
            statement.setString(1, playerUuid.toString());
            statement.setString(2, guildId);
            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) {
                    return AssignmentStreak.empty(playerUuid, guildId, now);
                }
                String lastCompletionDate = resultSet.getString("last_completion_date");
                return new AssignmentStreak(
                        playerUuid,
                        guildId,
                        resultSet.getInt("streak_days"),
                        lastCompletionDate == null || lastCompletionDate.isBlank() ? null : LocalDate.parse(lastCompletionDate),
                        Instant.parse(resultSet.getString("updated_at"))
                );
            }
        } catch (SQLException ex) {
            throw new StorageException("Could not load assignment streak", ex);
        }
    }

    public void saveAssignmentStreak(AssignmentStreak streak) {
        try (Connection connection = connection();
             PreparedStatement statement = connection.prepareStatement("""
                     INSERT INTO assignment_streaks(player_uuid, guild_id, streak_days, last_completion_date, updated_at)
                     VALUES (?, ?, ?, ?, ?)
                     ON CONFLICT(player_uuid, guild_id) DO UPDATE SET
                         streak_days = excluded.streak_days,
                         last_completion_date = excluded.last_completion_date,
                         updated_at = excluded.updated_at
                     """)) {
            requireNoActiveAssignmentTurnInReceipt(connection, streak.playerUuid());
            statement.setString(1, streak.playerUuid().toString());
            statement.setString(2, streak.guildId());
            statement.setInt(3, streak.streakDays());
            if (streak.lastCompletionDate() == null) {
                statement.setNull(4, Types.VARCHAR);
            } else {
                statement.setString(4, streak.lastCompletionDate().toString());
            }
            statement.setString(5, streak.updatedAt().toString());
            statement.executeUpdate();
        } catch (SQLException ex) {
            throw new StorageException("Could not save assignment streak", ex);
        }
    }

    public void clearAssignmentStreaks(UUID playerUuid) {
        try (Connection connection = connection()) {
            requireNoActiveAssignmentTurnInReceipt(connection, playerUuid);
            deleteAssignmentStreaks(connection, playerUuid);
        } catch (SQLException ex) {
            throw new StorageException("Could not clear assignment streaks", ex);
        }
    }

    public Instant kitLastClaimed(UUID playerUuid, String guildId, String kitId) {
        try (Connection connection = connection();
             PreparedStatement statement = connection.prepareStatement("""
                     SELECT last_claimed_at FROM kit_cooldowns WHERE player_uuid = ? AND guild_id = ? AND kit_id = ?
                     """)) {
            statement.setString(1, playerUuid.toString());
            statement.setString(2, guildId);
            statement.setString(3, kitId);
            try (ResultSet resultSet = statement.executeQuery()) {
                if (resultSet.next()) {
                    return Instant.parse(resultSet.getString("last_claimed_at"));
                }
                return null;
            }
        } catch (SQLException ex) {
            throw new StorageException("Could not load kit cooldown", ex);
        }
    }

    public Map<String, Instant> kitCooldowns(UUID playerUuid, String guildId) {
        try (Connection connection = connection()) {
            return kitCooldowns(connection, playerUuid, guildId);
        } catch (SQLException ex) {
            throw new StorageException("Could not load kit cooldowns", ex);
        }
    }

    private Map<String, Instant> kitCooldowns(
            Connection connection,
            UUID playerUuid,
            String guildId
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT kit_id, last_claimed_at FROM kit_cooldowns WHERE player_uuid = ? AND guild_id = ?
                """)) {
            statement.setString(1, playerUuid.toString());
            statement.setString(2, guildId);
            try (ResultSet resultSet = statement.executeQuery()) {
                Map<String, Instant> cooldowns = new LinkedHashMap<>();
                while (resultSet.next()) {
                    cooldowns.put(resultSet.getString("kit_id"), Instant.parse(resultSet.getString("last_claimed_at")));
                }
                return Map.copyOf(cooldowns);
            }
        }
    }

    public void recordKitClaim(UUID playerUuid, String guildId, String kitId, Instant now) {
        try (Connection connection = connection();
             PreparedStatement statement = connection.prepareStatement("""
                     INSERT INTO kit_cooldowns(player_uuid, guild_id, kit_id, last_claimed_at)
                     VALUES (?, ?, ?, ?)
                     ON CONFLICT(player_uuid, guild_id, kit_id) DO UPDATE SET last_claimed_at = excluded.last_claimed_at
                     """)) {
            requireNoActiveAssignmentTurnInReceipt(connection, playerUuid);
            statement.setString(1, playerUuid.toString());
            statement.setString(2, guildId);
            statement.setString(3, kitId);
            statement.setString(4, now.toString());
            statement.executeUpdate();
        } catch (SQLException ex) {
            throw new StorageException("Could not record kit claim", ex);
        }
    }

    public void clearKitCooldowns(UUID playerUuid, String guildId) {
        try (Connection connection = connection();
             PreparedStatement statement = connection.prepareStatement("""
                     DELETE FROM kit_cooldowns WHERE player_uuid = ? AND guild_id = ?
                     """)) {
            requireNoActiveAssignmentTurnInReceipt(connection, playerUuid);
            statement.setString(1, playerUuid.toString());
            statement.setString(2, guildId);
            statement.executeUpdate();
        } catch (SQLException ex) {
            throw new StorageException("Could not clear kit cooldowns", ex);
        }
    }

    public Map<String, Integer> boostUses(UUID playerUuid, String guildId, LocalDate useDate) {
        try (Connection connection = connection();
             PreparedStatement statement = connection.prepareStatement("""
                     SELECT boost_key, uses FROM boost_uses WHERE player_uuid = ? AND guild_id = ? AND use_date = ?
                     """)) {
            statement.setString(1, playerUuid.toString());
            statement.setString(2, guildId);
            statement.setString(3, useDate.toString());
            try (ResultSet resultSet = statement.executeQuery()) {
                Map<String, Integer> uses = new LinkedHashMap<>();
                while (resultSet.next()) {
                    uses.put(resultSet.getString("boost_key"), resultSet.getInt("uses"));
                }
                return uses;
            }
        } catch (SQLException ex) {
            throw new StorageException("Could not load boost uses", ex);
        }
    }

    public int recordBoostUse(UUID playerUuid, String guildId, String boostKey, LocalDate useDate, int maxUses, Instant now) {
        try (Connection connection = connection()) {
            connection.setAutoCommit(false);
            try {
                requireNoActiveAssignmentTurnInReceipt(connection, playerUuid);
                int currentUses = 0;
                try (PreparedStatement statement = connection.prepareStatement("""
                        SELECT uses FROM boost_uses WHERE player_uuid = ? AND guild_id = ? AND boost_key = ? AND use_date = ?
                        """)) {
                    statement.setString(1, playerUuid.toString());
                    statement.setString(2, guildId);
                    statement.setString(3, boostKey);
                    statement.setString(4, useDate.toString());
                    try (ResultSet resultSet = statement.executeQuery()) {
                        if (resultSet.next()) {
                            currentUses = resultSet.getInt("uses");
                        }
                    }
                }
                if (currentUses >= maxUses) {
                    connection.commit();
                    return -1;
                }
                int nextUses = currentUses + 1;
                try (PreparedStatement statement = connection.prepareStatement("""
                        INSERT INTO boost_uses(player_uuid, guild_id, boost_key, use_date, uses, updated_at)
                        VALUES (?, ?, ?, ?, ?, ?)
                        ON CONFLICT(player_uuid, guild_id, boost_key, use_date) DO UPDATE SET
                            uses = excluded.uses,
                            updated_at = excluded.updated_at
                        """)) {
                    statement.setString(1, playerUuid.toString());
                    statement.setString(2, guildId);
                    statement.setString(3, boostKey);
                    statement.setString(4, useDate.toString());
                    statement.setInt(5, nextUses);
                    statement.setString(6, now.toString());
                    statement.executeUpdate();
                }
                connection.commit();
                return nextUses;
            } catch (SQLException ex) {
                connection.rollback();
                throw ex;
            } finally {
                connection.setAutoCommit(true);
            }
        } catch (SQLException ex) {
            throw new StorageException("Could not record boost use", ex);
        }
    }

    /**
     * Counts what the Guild Shops have in stock and looks for a purchase that keeps them from being
     * cleared, by the same rule as {@link #mutateGuildShopStock} does. A row that was bought empty is
     * no listing, as in {@link #guildStock}.
     */
    public GuildShopListings shopListings() {
        try (Connection connection = connection();
             Statement statement = connection.createStatement()) {
            Map<String, Integer> byGuild = new LinkedHashMap<>();
            try (ResultSet resultSet = statement.executeQuery("""
                    SELECT guild_id, COUNT(*) AS listings
                    FROM (
                        SELECT guild_id FROM guild_stock WHERE amount > 0
                        UNION ALL
                        SELECT guild_id FROM guild_potion_stock WHERE amount > 0
                    )
                    GROUP BY guild_id
                    """)) {
                while (resultSet.next()) {
                    byGuild.put(resultSet.getString("guild_id"), resultSet.getInt("listings"));
                }
            }
            try (ResultSet resultSet = statement.executeQuery(
                    "SELECT COALESCE(player_name, receipt.player_uuid) AS buyer FROM atomic_benefit_receipts AS receipt "
                            + "LEFT JOIN players ON players.player_uuid = receipt.player_uuid "
                            + "WHERE " + ACTIVE_SHOP_RECEIPT + " ORDER BY receipt.operation_id LIMIT 1")) {
                return new GuildShopListings(byGuild, resultSet.next() ? resultSet.getString("buyer") : null);
            }
        } catch (SQLException ex) {
            throw new StorageException("Could not count the Guild Shops' listings", ex);
        }
    }

    public Map<Material, Integer> guildStock(String guildId) {
        try (Connection connection = connection();
             PreparedStatement statement = connection.prepareStatement("""
                     SELECT material, amount FROM guild_stock WHERE guild_id = ? AND amount > 0 ORDER BY material ASC
                     """)) {
            statement.setString(1, guildId);
            try (ResultSet resultSet = statement.executeQuery()) {
                Map<Material, Integer> stock = new LinkedHashMap<>();
                while (resultSet.next()) {
                    Material material = Material.matchMaterial(resultSet.getString("material"));
                    if (material != null) {
                        stock.put(material, resultSet.getInt("amount"));
                    }
                }
                return stock;
            }
        } catch (SQLException ex) {
            throw new StorageException("Could not load guild stock", ex);
        }
    }

    public void addGuildStock(String guildId, List<ItemAmount> items, Instant now) {
        if (items.isEmpty()) {
            return;
        }
        try (Connection connection = connection()) {
            addGuildStock(connection, guildId, items, now);
        } catch (SQLException ex) {
            throw new StorageException("Could not add guild stock", ex);
        }
    }

    public List<PotionStockEntry> guildPotionStock(String guildId) {
        try (Connection connection = connection();
             PreparedStatement statement = connection.prepareStatement("""
                     SELECT material, potion_type, amount
                     FROM guild_potion_stock
                     WHERE guild_id = ? AND amount > 0
                     ORDER BY material ASC, potion_type ASC
                     """)) {
            statement.setString(1, guildId);
            try (ResultSet resultSet = statement.executeQuery()) {
                List<PotionStockEntry> stock = new ArrayList<>();
                while (resultSet.next()) {
                    Material material = Material.matchMaterial(resultSet.getString("material"));
                    if (material == null) {
                        continue;
                    }
                    try {
                        PotionType potionType = PotionType.valueOf(resultSet.getString("potion_type"));
                        stock.add(new PotionStockEntry(material, potionType, resultSet.getInt("amount")));
                    } catch (IllegalArgumentException ignored) {
                        // Ignore stale potion stock rows rather than blocking the shop.
                    }
                }
                return stock;
            }
        } catch (SQLException ex) {
            throw new StorageException("Could not load guild potion stock", ex);
        }
    }

    public void addGuildPotionStock(String guildId, List<PotionStockEntry> items, Instant now) {
        if (items.isEmpty()) {
            return;
        }
        try (Connection connection = connection();
             PreparedStatement statement = connection.prepareStatement("""
                     INSERT INTO guild_potion_stock(guild_id, material, potion_type, amount, updated_at)
                     VALUES (?, ?, ?, ?, ?)
                     ON CONFLICT(guild_id, material, potion_type) DO UPDATE SET
                         -- Task progress has already been credited; discard excess stock at the Java int boundary.
                         amount = MIN(2147483647, amount + excluded.amount),
                         updated_at = excluded.updated_at
                     """)) {
            for (PotionStockEntry item : items) {
                statement.setString(1, guildId);
                statement.setString(2, item.material().name());
                statement.setString(3, item.potionType().name());
                statement.setInt(4, item.amount());
                statement.setString(5, now.toString());
                statement.addBatch();
            }
            statement.executeBatch();
        } catch (SQLException ex) {
            throw new StorageException("Could not add guild potion stock", ex);
        }
    }

    /**
     * Applies one trusted stock command as a single all-or-nothing SQLite transaction.
     * REMOVE never partially succeeds, and destructive replacement/clear commands refuse
     * to invalidate stock already reserved by an active Shop receipt.
     */
    public TrustedShopStockMutationResult trustedShopStockOperation(
            UUID operationId,
            String callerFingerprint
    ) {
        Objects.requireNonNull(operationId, "operationId");
        if (callerFingerprint == null || callerFingerprint.isBlank()) {
            throw new IllegalArgumentException("callerFingerprint cannot be blank");
        }
        try (Connection connection = connection()) {
            StoredTrustedShopStockOperation existing = trustedShopStockOperation(
                    connection, operationId);
            if (existing != null) {
                return new TrustedShopStockMutationResult(
                        existing.callerFingerprint().equals(callerFingerprint)
                                ? TrustedShopStockMutationResult.Outcome.REPLAYED
                                : TrustedShopStockMutationResult.Outcome.OPERATION_ID_CONFLICT,
                        existing.stock()
                );
            }
            return new TrustedShopStockMutationResult(
                    operationIdClaimedOutsideTrustedShopStock(connection, operationId)
                            ? TrustedShopStockMutationResult.Outcome.OPERATION_ID_CONFLICT
                            : TrustedShopStockMutationResult.Outcome.NOT_FOUND,
                    null
            );
        } catch (SQLException ex) {
            throw new StorageException("Could not load trusted Guild Shop stock operation", ex);
        }
    }

    public TrustedShopStockMutationResult mutateGuildShopStock(TrustedShopStockMutation mutation) {
        Objects.requireNonNull(mutation, "mutation");
        List<ItemAmount> materials = canonicalStockMaterials(mutation.materials());
        List<PotionStockEntry> potions = canonicalStockPotions(mutation.potions());
        String fingerprint = trustedShopStockMutationFingerprint(mutation, materials, potions);

        try (Connection connection = connection()) {
            connection.setAutoCommit(false);
            boolean committed = false;
            try {
                StoredTrustedShopStockOperation existing = trustedShopStockOperation(
                        connection, mutation.operationId());
                TrustedShopStockMutationResult result;
                if (existing != null) {
                    boolean matches = existing.callerFingerprint().equals(mutation.callerFingerprint())
                            && existing.requestFingerprint().equals(fingerprint);
                    result = new TrustedShopStockMutationResult(
                            matches
                                    ? TrustedShopStockMutationResult.Outcome.REPLAYED
                                    : TrustedShopStockMutationResult.Outcome.OPERATION_ID_CONFLICT,
                            existing.stock()
                    );
                } else if (operationIdClaimedOutsideTrustedShopStock(
                        connection, mutation.operationId())) {
                    result = new TrustedShopStockMutationResult(
                            TrustedShopStockMutationResult.Outcome.OPERATION_ID_CONFLICT,
                            null
                    );
                } else {
                    claimTrustedShopStockOperation(connection, mutation, fingerprint);
                    injectTrustedMutationFault(
                            TrustedMutationCheckpoint.SHOP_STOCK_AFTER_OPERATION_CLAIM);
                    ShopStockBatchResult stock = applyTrustedShopStockMutation(
                            connection,
                            mutation.action(),
                            mutation.guildId(),
                            materials,
                            potions,
                            mutation.changedAt()
                    );
                    finishTrustedShopStockOperation(connection, mutation.operationId(), stock);
                    injectTrustedMutationFault(
                            TrustedMutationCheckpoint.SHOP_STOCK_AFTER_RESULT_WRITE);
                    result = new TrustedShopStockMutationResult(
                            TrustedShopStockMutationResult.Outcome.APPLIED,
                            stock
                    );
                }
                injectTrustedMutationFault(TrustedMutationCheckpoint.SHOP_STOCK_BEFORE_COMMIT);
                injectAtomicBenefitFault(AtomicBenefitCheckpoint.BEFORE_STOCK_BATCH_COMMIT);
                connection.commit();
                committed = true;
                injectTrustedMutationFault(TrustedMutationCheckpoint.SHOP_STOCK_AFTER_COMMIT);
                injectAtomicBenefitFault(AtomicBenefitCheckpoint.AFTER_STOCK_BATCH_COMMIT);
                return result;
            } catch (SQLException | RuntimeException ex) {
                rollbackUnlessCommitted(connection, committed, ex);
                throw ex;
            } finally {
                connection.setAutoCommit(true);
            }
        } catch (SQLException ex) {
            throw new StorageException("Could not mutate Guild Shop stock atomically", ex);
        }
    }

    /**
     * Compatibility entry point for internal callers which do not yet provide a durable
     * operation identity. It keeps the original atomic behavior without retaining a
     * caller-operation record which could never be replayed.
     */
    public ShopStockBatchResult mutateGuildShopStock(
            ShopStockBatchAction action,
            String guildId,
            List<ItemAmount> materialEntries,
            List<PotionStockEntry> potionEntries,
            Instant changedAt
    ) {
        Objects.requireNonNull(action, "action");
        Objects.requireNonNull(materialEntries, "materialEntries");
        Objects.requireNonNull(potionEntries, "potionEntries");
        Objects.requireNonNull(changedAt, "changedAt");
        String targetGuild = action == ShopStockBatchAction.CLEAR_ALL
                ? null
                : requireText(guildId, "guildId");
        List<ItemAmount> materials = canonicalStockMaterials(materialEntries);
        List<PotionStockEntry> potions = canonicalStockPotions(potionEntries);
        if ((action == ShopStockBatchAction.CLEAR_GUILD || action == ShopStockBatchAction.CLEAR_ALL)
                && (!materials.isEmpty() || !potions.isEmpty())) {
            throw new IllegalArgumentException("clear stock commands cannot carry stock entries");
        }

        try (Connection connection = connection()) {
            connection.setAutoCommit(false);
            boolean committed = false;
            try {
                ShopStockBatchResult result = applyTrustedShopStockMutation(
                        connection, action, targetGuild, materials, potions, changedAt);
                injectAtomicBenefitFault(AtomicBenefitCheckpoint.BEFORE_STOCK_BATCH_COMMIT);
                connection.commit();
                committed = true;
                injectAtomicBenefitFault(AtomicBenefitCheckpoint.AFTER_STOCK_BATCH_COMMIT);
                return result;
            } catch (SQLException | RuntimeException ex) {
                rollbackUnlessCommitted(connection, committed, ex);
                throw ex;
            } finally {
                connection.setAutoCommit(true);
            }
        } catch (SQLException ex) {
            throw new StorageException("Could not mutate Guild Shop stock atomically", ex);
        }
    }

    private ShopStockBatchResult applyTrustedShopStockMutation(
            Connection connection,
            ShopStockBatchAction action,
            String targetGuild,
            List<ItemAmount> materials,
            List<PotionStockEntry> potions,
            Instant changedAt
    ) throws SQLException {
        GuildShopClearResult cleared = new GuildShopClearResult(0, 0);
        switch (action) {
            case ADD -> {
                addGuildStock(connection, targetGuild, materials, changedAt);
                injectTrustedStockMaterialFaults();
                addGuildPotionStock(connection, targetGuild, potions, changedAt);
                injectTrustedStockPotionFaults();
            }
            case REMOVE -> {
                requireAtomicStockAvailable(connection, targetGuild, materials, potions);
                removeAtomicStockMaterials(connection, targetGuild, materials, changedAt);
                injectTrustedStockMaterialFaults();
                removeAtomicStockPotions(connection, targetGuild, potions, changedAt);
                injectTrustedStockPotionFaults();
            }
            case SET -> {
                requireNoActiveAtomicShopReceipt(connection, targetGuild);
                cleared = clearGuildShopStock(connection, targetGuild);
                addGuildStock(connection, targetGuild, materials, changedAt);
                injectTrustedStockMaterialFaults();
                addGuildPotionStock(connection, targetGuild, potions, changedAt);
                injectTrustedStockPotionFaults();
            }
            case CLEAR_GUILD -> {
                requireNoActiveAtomicShopReceipt(connection, targetGuild);
                cleared = clearGuildShopStock(connection, targetGuild);
                injectTrustedStockMaterialFaults();
                injectTrustedStockPotionFaults();
            }
            case CLEAR_ALL -> {
                requireNoActiveAtomicShopReceipt(connection, null);
                int materialRows;
                try (PreparedStatement statement = connection.prepareStatement("DELETE FROM guild_stock")) {
                    materialRows = statement.executeUpdate();
                }
                injectTrustedStockMaterialFaults();
                int potionRows;
                try (PreparedStatement statement = connection.prepareStatement("DELETE FROM guild_potion_stock")) {
                    potionRows = statement.executeUpdate();
                }
                cleared = new GuildShopClearResult(materialRows, potionRows);
                injectTrustedStockPotionFaults();
            }
        }
        Map<Material, Integer> resultMaterials = targetGuild == null
                ? Map.of()
                : guildStock(connection, targetGuild);
        List<PotionStockEntry> resultPotions = targetGuild == null
                ? List.of()
                : guildPotionStock(connection, targetGuild);
        return new ShopStockBatchResult(
                action,
                targetGuild,
                resultMaterials,
                resultPotions,
                cleared
        );
    }

    private void injectTrustedStockMaterialFaults() throws SQLException {
        injectTrustedMutationFault(TrustedMutationCheckpoint.SHOP_STOCK_AFTER_MATERIALS);
        injectAtomicBenefitFault(AtomicBenefitCheckpoint.AFTER_STOCK_BATCH_MATERIALS);
    }

    private void injectTrustedStockPotionFaults() throws SQLException {
        injectTrustedMutationFault(TrustedMutationCheckpoint.SHOP_STOCK_AFTER_POTIONS);
        injectAtomicBenefitFault(AtomicBenefitCheckpoint.AFTER_STOCK_BATCH_POTIONS);
    }

    public void setGuildShopStock(String guildId, List<ItemAmount> materials, List<PotionStockEntry> potions, Instant now) {
        try (Connection connection = connection()) {
            connection.setAutoCommit(false);
            try {
                requireNoActiveAtomicShopReceipt(connection, guildId);
                clearGuildShopStock(connection, guildId);
                try (PreparedStatement materialStatement = connection.prepareStatement("""
                        INSERT INTO guild_stock(guild_id, material, amount, updated_at)
                        VALUES (?, ?, ?, ?)
                        """)) {
                    for (ItemAmount item : materials) {
                        if (item.amount() <= 0) {
                            continue;
                        }
                        materialStatement.setString(1, guildId);
                        materialStatement.setString(2, item.material().name());
                        materialStatement.setInt(3, item.amount());
                        materialStatement.setString(4, now.toString());
                        materialStatement.addBatch();
                    }
                    materialStatement.executeBatch();
                }
                try (PreparedStatement potionStatement = connection.prepareStatement("""
                        INSERT INTO guild_potion_stock(guild_id, material, potion_type, amount, updated_at)
                        VALUES (?, ?, ?, ?, ?)
                        """)) {
                    for (PotionStockEntry item : potions) {
                        if (item.amount() <= 0) {
                            continue;
                        }
                        potionStatement.setString(1, guildId);
                        potionStatement.setString(2, item.material().name());
                        potionStatement.setString(3, item.potionType().name());
                        potionStatement.setInt(4, item.amount());
                        potionStatement.setString(5, now.toString());
                        potionStatement.addBatch();
                    }
                    potionStatement.executeBatch();
                }
                connection.commit();
            } catch (SQLException ex) {
                connection.rollback();
                throw ex;
            } finally {
                connection.setAutoCommit(true);
            }
        } catch (SQLException ex) {
            throw new StorageException("Could not set guild shop stock", ex);
        }
    }

    public GuildShopClearResult clearGuildShopStock(String guildId) {
        try (Connection connection = connection()) {
            connection.setAutoCommit(false);
            try {
                requireNoActiveAtomicShopReceipt(connection, guildId);
                GuildShopClearResult result = clearGuildShopStock(connection, guildId);
                connection.commit();
                return result;
            } catch (SQLException ex) {
                connection.rollback();
                throw ex;
            } finally {
                connection.setAutoCommit(true);
            }
        } catch (SQLException ex) {
            throw new StorageException("Could not clear guild shop stock for " + guildId, ex);
        }
    }

    public GuildShopClearResult clearAllGuildShopStock() {
        try (Connection connection = connection()) {
            connection.setAutoCommit(false);
            try {
                requireNoActiveAtomicShopReceipt(connection, null);
                int materialRows;
                try (PreparedStatement statement = connection.prepareStatement("DELETE FROM guild_stock")) {
                    materialRows = statement.executeUpdate();
                }
                int potionRows;
                try (PreparedStatement statement = connection.prepareStatement("DELETE FROM guild_potion_stock")) {
                    potionRows = statement.executeUpdate();
                }
                connection.commit();
                return new GuildShopClearResult(materialRows, potionRows);
            } catch (SQLException ex) {
                connection.rollback();
                throw ex;
            } finally {
                connection.setAutoCommit(true);
            }
        } catch (SQLException ex) {
            throw new StorageException("Could not clear guild shop stock", ex);
        }
    }

    public int removeGuildStock(String guildId, Material material, int requestedAmount, Instant now) {
        try (Connection connection = connection()) {
            connection.setAutoCommit(false);
            try {
                int available;
                try (PreparedStatement select = connection.prepareStatement("""
                        SELECT amount FROM guild_stock WHERE guild_id = ? AND material = ?
                        """)) {
                    select.setString(1, guildId);
                    select.setString(2, material.name());
                    try (ResultSet resultSet = select.executeQuery()) {
                        if (!resultSet.next()) {
                            connection.commit();
                            return 0;
                        }
                        available = resultSet.getInt("amount");
                    }
                }
                int purchased = Math.min(Math.max(0, requestedAmount), available);
                if (purchased <= 0) {
                    connection.commit();
                    return 0;
                }
                int remaining = available - purchased;
                if (remaining > 0) {
                    try (PreparedStatement update = connection.prepareStatement("""
                            UPDATE guild_stock SET amount = ?, updated_at = ? WHERE guild_id = ? AND material = ?
                            """)) {
                        update.setInt(1, remaining);
                        update.setString(2, now.toString());
                        update.setString(3, guildId);
                        update.setString(4, material.name());
                        update.executeUpdate();
                    }
                } else {
                    try (PreparedStatement delete = connection.prepareStatement("""
                            DELETE FROM guild_stock WHERE guild_id = ? AND material = ?
                            """)) {
                        delete.setString(1, guildId);
                        delete.setString(2, material.name());
                        delete.executeUpdate();
                    }
                }
                connection.commit();
                return purchased;
            } catch (SQLException ex) {
                connection.rollback();
                throw ex;
            } finally {
                connection.setAutoCommit(true);
            }
        } catch (SQLException ex) {
            throw new StorageException("Could not remove guild stock", ex);
        }
    }

    public int removeGuildPotionStock(String guildId, Material material, PotionType potionType, int requestedAmount, Instant now) {
        try (Connection connection = connection()) {
            connection.setAutoCommit(false);
            try {
                int available;
                try (PreparedStatement select = connection.prepareStatement("""
                        SELECT amount FROM guild_potion_stock
                        WHERE guild_id = ? AND material = ? AND potion_type = ?
                        """)) {
                    select.setString(1, guildId);
                    select.setString(2, material.name());
                    select.setString(3, potionType.name());
                    try (ResultSet resultSet = select.executeQuery()) {
                        if (!resultSet.next()) {
                            connection.commit();
                            return 0;
                        }
                        available = resultSet.getInt("amount");
                    }
                }
                int purchased = Math.min(Math.max(0, requestedAmount), available);
                if (purchased <= 0) {
                    connection.commit();
                    return 0;
                }
                int remaining = available - purchased;
                if (remaining <= 0) {
                    try (PreparedStatement delete = connection.prepareStatement("""
                            DELETE FROM guild_potion_stock
                            WHERE guild_id = ? AND material = ? AND potion_type = ?
                            """)) {
                        delete.setString(1, guildId);
                        delete.setString(2, material.name());
                        delete.setString(3, potionType.name());
                        delete.executeUpdate();
                    }
                } else {
                    try (PreparedStatement update = connection.prepareStatement("""
                            UPDATE guild_potion_stock SET amount = ?, updated_at = ?
                            WHERE guild_id = ? AND material = ? AND potion_type = ?
                            """)) {
                        update.setInt(1, remaining);
                        update.setString(2, now.toString());
                        update.setString(3, guildId);
                        update.setString(4, material.name());
                        update.setString(5, potionType.name());
                        update.executeUpdate();
                    }
                }
                connection.commit();
                return purchased;
            } catch (SQLException ex) {
                connection.rollback();
                throw ex;
            } finally {
                connection.setAutoCommit(true);
            }
        } catch (SQLException ex) {
            throw new StorageException("Could not remove guild potion stock", ex);
        }
    }

    public Map<String, Map<Material, Integer>> guildWorkDonations(String guildId) {
        try (Connection connection = connection();
             PreparedStatement statement = connection.prepareStatement("""
                     SELECT work_id, material, amount
                     FROM guild_work_donations
                     WHERE guild_id = ? AND amount > 0
                     ORDER BY work_id ASC, material ASC
                     """)) {
            statement.setString(1, guildId);
            try (ResultSet resultSet = statement.executeQuery()) {
                Map<String, Map<Material, Integer>> donations = new LinkedHashMap<>();
                while (resultSet.next()) {
                    Material material = Material.matchMaterial(resultSet.getString("material"));
                    if (material == null) {
                        continue;
                    }
                    donations.computeIfAbsent(resultSet.getString("work_id"), ignored -> new LinkedHashMap<>())
                            .put(material, resultSet.getInt("amount"));
                }
                return donations;
            }
        } catch (SQLException ex) {
            throw new StorageException("Could not load Guild Works donations", ex);
        }
    }

    public Map<Material, Integer> guildWorkDonations(String guildId, String workId) {
        try (Connection connection = connection();
             PreparedStatement statement = connection.prepareStatement("""
                     SELECT material, amount
                     FROM guild_work_donations
                     WHERE guild_id = ? AND work_id = ? AND amount > 0
                     ORDER BY material ASC
                     """)) {
            statement.setString(1, guildId);
            statement.setString(2, workId);
            try (ResultSet resultSet = statement.executeQuery()) {
                Map<Material, Integer> donations = new LinkedHashMap<>();
                while (resultSet.next()) {
                    Material material = Material.matchMaterial(resultSet.getString("material"));
                    if (material != null) {
                        donations.put(material, resultSet.getInt("amount"));
                    }
                }
                return donations;
            }
        } catch (SQLException ex) {
            throw new StorageException("Could not load Guild Works donation", ex);
        }
    }

    public void addGuildWorkDonations(String guildId, String workId, List<ItemAmount> items, Instant now) {
        if (items.isEmpty()) {
            return;
        }
        try (Connection connection = connection();
             PreparedStatement statement = connection.prepareStatement("""
                     INSERT INTO guild_work_donations(guild_id, work_id, material, amount, updated_at)
                     VALUES (?, ?, ?, ?, ?)
                     ON CONFLICT(guild_id, work_id, material) DO UPDATE SET
                         amount = MIN(2147483647, amount + excluded.amount),
                         updated_at = excluded.updated_at
                     """)) {
            for (ItemAmount item : items) {
                statement.setString(1, guildId);
                statement.setString(2, workId);
                statement.setString(3, item.material().name());
                statement.setInt(4, item.amount());
                statement.setString(5, now.toString());
                statement.addBatch();
            }
            statement.executeBatch();
        } catch (SQLException ex) {
            throw new StorageException("Could not add Guild Works donations", ex);
        }
    }

    public List<GuildWorkPlacement> guildWorkPlacements(String guildId) {
        try (Connection connection = connection();
             PreparedStatement statement = connection.prepareStatement("""
                     SELECT guild_id, work_id, world_name, world_key, x, y, z, rotation, placed_by, placed_at
                     FROM guild_work_placements
                     WHERE guild_id = ?
                     ORDER BY work_id ASC
                     """)) {
            statement.setString(1, guildId);
            try (ResultSet resultSet = statement.executeQuery()) {
                List<GuildWorkPlacement> placements = new ArrayList<>();
                while (resultSet.next()) {
                    placements.add(guildWorkPlacement(resultSet));
                }
                return placements;
            }
        } catch (SQLException ex) {
            throw new StorageException("Could not load Guild Works placements", ex);
        }
    }

    public List<GuildWorkPlacement> allGuildWorkPlacements() {
        try (Connection connection = connection();
             PreparedStatement statement = connection.prepareStatement("""
                     SELECT guild_id, work_id, world_name, world_key, x, y, z, rotation, placed_by, placed_at
                     FROM guild_work_placements
                     ORDER BY guild_id ASC, work_id ASC
                     """);
             ResultSet resultSet = statement.executeQuery()) {
            List<GuildWorkPlacement> placements = new ArrayList<>();
            while (resultSet.next()) {
                placements.add(guildWorkPlacement(resultSet));
            }
            return placements;
        } catch (SQLException ex) {
            throw new StorageException("Could not load Guild Works placements", ex);
        }
    }

    public GuildWorkPlacement guildWorkPlacement(String guildId, String workId) {
        try (Connection connection = connection();
             PreparedStatement statement = connection.prepareStatement("""
                     SELECT guild_id, work_id, world_name, world_key, x, y, z, rotation, placed_by, placed_at
                     FROM guild_work_placements
                     WHERE guild_id = ? AND work_id = ?
                     """)) {
            statement.setString(1, guildId);
            statement.setString(2, workId);
            try (ResultSet resultSet = statement.executeQuery()) {
                return resultSet.next() ? guildWorkPlacement(resultSet) : null;
            }
        } catch (SQLException ex) {
            throw new StorageException("Could not load Guild Works placement", ex);
        }
    }

    public boolean placeGuildWork(
            String guildId,
            String workId,
            String worldName,
            String worldKey,
            int x,
            int y,
            int z,
            int rotation,
            UUID placedBy,
            Instant placedAt
    ) {
        try (Connection connection = connection();
             PreparedStatement statement = connection.prepareStatement("""
                     INSERT OR IGNORE INTO guild_work_placements(
                         guild_id, work_id, world_name, world_key, x, y, z, rotation, placed_by, placed_at
                     )
                     VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                     """)) {
            statement.setString(1, guildId);
            statement.setString(2, workId);
            statement.setString(3, worldName);
            statement.setString(4, worldKey);
            statement.setInt(5, x);
            statement.setInt(6, y);
            statement.setInt(7, z);
            statement.setInt(8, Math.floorMod(rotation, 360));
            if (placedBy == null) {
                statement.setNull(9, Types.VARCHAR);
            } else {
                statement.setString(9, placedBy.toString());
            }
            statement.setString(10, placedAt.toString());
            return statement.executeUpdate() == 1;
        } catch (SQLException ex) {
            throw new StorageException("Could not place Guild Work", ex);
        }
    }

    public void deleteGuildWorkPlacement(String guildId, String workId) {
        try (Connection connection = connection();
             PreparedStatement statement = connection.prepareStatement("""
                     DELETE FROM guild_work_placements WHERE guild_id = ? AND work_id = ?
                     """)) {
            statement.setString(1, guildId);
            statement.setString(2, workId);
            statement.executeUpdate();
        } catch (SQLException ex) {
            throw new StorageException("Could not delete Guild Works placement", ex);
        }
    }

    private GuildShopClearResult clearGuildShopStock(Connection connection, String guildId) throws SQLException {
        int materialRows;
        try (PreparedStatement statement = connection.prepareStatement("DELETE FROM guild_stock WHERE guild_id = ?")) {
            statement.setString(1, guildId);
            materialRows = statement.executeUpdate();
        }
        int potionRows;
        try (PreparedStatement statement = connection.prepareStatement("DELETE FROM guild_potion_stock WHERE guild_id = ?")) {
            statement.setString(1, guildId);
            potionRows = statement.executeUpdate();
        }
        return new GuildShopClearResult(materialRows, potionRows);
    }

    public long insertLeader(String guildId, Location location, Instant now) {
        NamespacedKey worldKey = location.getWorld().getKey();
        return insertLeader(
                guildId,
                location.getWorld().getName(),
                worldKey.asString(),
                location.x(),
                location.y(),
                location.z(),
                location.getYaw(),
                location.getPitch(),
                now
        );
    }

    public long insertLeader(
            String guildId,
            String worldName,
            String worldKey,
            double x,
            double y,
            double z,
            float yaw,
            float pitch,
            Instant now
    ) {
        try (Connection connection = connection()) {
            return insertLeader(connection, guildId, worldName, worldKey, x, y, z, yaw, pitch, now);
        } catch (SQLException ex) {
            throw new StorageException("Could not insert leader", ex);
        }
    }

    public LeaderReplacement replaceLeader(
            String guildId,
            String worldName,
            String worldKey,
            double x,
            double y,
            double z,
            float yaw,
            float pitch,
            Instant now
    ) {
        try (Connection connection = connection()) {
            connection.setAutoCommit(false);
            try {
                List<LeaderRecord> previousLeaders = leadersByGuild(connection, guildId);
                try (PreparedStatement statement = connection.prepareStatement("DELETE FROM leaders WHERE guild_id = ?")) {
                    statement.setString(1, guildId);
                    statement.executeUpdate();
                }
                long id = insertLeader(connection, guildId, worldName, worldKey, x, y, z, yaw, pitch, now);
                LeaderRecord leader = new LeaderRecord(id, guildId, worldName, worldKey, x, y, z, yaw, pitch, null, null, now);
                connection.commit();
                return new LeaderReplacement(previousLeaders, leader);
            } catch (SQLException ex) {
                connection.rollback();
                throw ex;
            } finally {
                connection.setAutoCommit(true);
            }
        } catch (SQLException ex) {
            throw new StorageException("Could not replace leader", ex);
        }
    }

    public void rollbackLeaderReplacement(long replacementId, List<LeaderRecord> previousLeaders) {
        try (Connection connection = connection()) {
            connection.setAutoCommit(false);
            try {
                try (PreparedStatement statement = connection.prepareStatement("DELETE FROM leaders WHERE id = ?")) {
                    statement.setLong(1, replacementId);
                    statement.executeUpdate();
                }
                for (LeaderRecord previous : previousLeaders) {
                    insertLeader(connection, previous);
                }
                connection.commit();
            } catch (SQLException ex) {
                connection.rollback();
                throw ex;
            } finally {
                connection.setAutoCommit(true);
            }
        } catch (SQLException ex) {
            throw new StorageException("Could not roll back guild leader replacement", ex);
        }
    }

    public void updateLeaderEntity(long id, UUID entityUuid) {
        try (Connection connection = connection();
             PreparedStatement statement = connection.prepareStatement("UPDATE leaders SET entity_uuid = ? WHERE id = ?")) {
            statement.setString(1, entityUuid.toString());
            statement.setLong(2, id);
            statement.executeUpdate();
        } catch (SQLException ex) {
            throw new StorageException("Could not update leader entity uuid", ex);
        }
    }

    public void updateLeaderRuntimeBinding(long id, UUID epicAiAgentId, UUID entityUuid) {
        try (Connection connection = connection();
             PreparedStatement statement = connection.prepareStatement(
                     "UPDATE leaders SET epic_ai_agent_id = ?, entity_uuid = ? WHERE id = ?")) {
            statement.setString(1, epicAiAgentId == null ? null : epicAiAgentId.toString());
            statement.setString(2, entityUuid == null ? null : entityUuid.toString());
            statement.setLong(3, id);
            statement.executeUpdate();
        } catch (SQLException ex) {
            throw new StorageException("Could not update leader EpicAI runtime binding", ex);
        }
    }

    public List<LeaderRecord> leaders() {
        try (Connection connection = connection();
             PreparedStatement statement = connection.prepareStatement("""
                     SELECT id, guild_id, world_name, world_key, x, y, z, yaw, pitch, epic_ai_agent_id, entity_uuid, created_at
                     FROM leaders ORDER BY id ASC
                     """);
             ResultSet resultSet = statement.executeQuery()) {
            List<LeaderRecord> leaders = new ArrayList<>();
            while (resultSet.next()) {
                leaders.add(leader(resultSet));
            }
            return leaders;
        } catch (SQLException ex) {
            throw new StorageException("Could not load leaders", ex);
        }
    }

    public LeaderRecord leader(long id) {
        try (Connection connection = connection();
             PreparedStatement statement = connection.prepareStatement("""
                     SELECT id, guild_id, world_name, world_key, x, y, z, yaw, pitch, epic_ai_agent_id, entity_uuid, created_at
                     FROM leaders WHERE id = ?
                     """)) {
            statement.setLong(1, id);
            try (ResultSet resultSet = statement.executeQuery()) {
                if (resultSet.next()) {
                    return leader(resultSet);
                }
                return null;
            }
        } catch (SQLException ex) {
            throw new StorageException("Could not load leader", ex);
        }
    }

    public void deleteLeader(long id) {
        try (Connection connection = connection();
             PreparedStatement statement = connection.prepareStatement("DELETE FROM leaders WHERE id = ?")) {
            statement.setLong(1, id);
            statement.executeUpdate();
        } catch (SQLException ex) {
            throw new StorageException("Could not delete leader", ex);
        }
    }

    public List<LeaderRecord> leadersByGuild(String guildId) {
        try (Connection connection = connection()) {
            return leadersByGuild(connection, guildId);
        } catch (SQLException ex) {
            throw new StorageException("Could not load leaders for guild", ex);
        }
    }

    private List<ItemAmount> validatePaidMembershipDebit(
            MembershipMutation mutation,
            List<ItemAmount> debit
    ) {
        if (mutation.action() == MembershipMutation.Action.LEAVE) {
            throw new IllegalArgumentException("paid membership receipts only support join and switch");
        }
        List<ItemAmount> exactDebit = debit == null ? List.of() : List.copyOf(debit);
        Map<Material, Integer> debitTotals = canonicalItemAmountTotals(exactDebit, "debit");
        Map<Material, Integer> stockTotals = canonicalItemAmountTotals(mutation.stockCredit(), "stock credit");
        stockTotals.forEach((material, amount) -> {
            if (amount > debitTotals.getOrDefault(material, 0)) {
                throw new IllegalArgumentException(
                        "stock credit cannot exceed the paid debit for " + material.name());
            }
        });
        return exactDebit;
    }

    private Map<Material, Integer> canonicalItemAmountTotals(List<ItemAmount> items, String label) {
        Map<Material, Integer> totals = new java.util.TreeMap<>(java.util.Comparator.comparing(Enum::name));
        for (ItemAmount item : items) {
            Objects.requireNonNull(item, label + " item");
            totals.merge(item.material(), item.amount(), Math::addExact);
        }
        return totals;
    }

    private void insertPaidMembershipReceiptHeader(
            Connection connection,
            MembershipMutation mutation,
            String fingerprint,
            Instant preparedAt
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO paid_membership_receipts(
                    operation_id, request_fingerprint, state, action, player_uuid, player_name,
                    expected_guild_id, target_guild_id, assignment_issued_at, assignment_expires_at,
                    occurred_at, prepared_at
                ) VALUES (?, ?, 'PREPARED', ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
            statement.setString(1, mutation.operationId().toString());
            statement.setString(2, fingerprint);
            statement.setString(3, mutation.action().name());
            statement.setString(4, mutation.playerUuid().toString());
            statement.setString(5, mutation.playerName());
            if (mutation.expectedGuildId() == null) {
                statement.setNull(6, Types.VARCHAR);
            } else {
                statement.setString(6, mutation.expectedGuildId());
            }
            statement.setString(7, mutation.targetGuildId());
            statement.setString(8, mutation.assignmentIssuedAt().toString());
            statement.setString(9, mutation.assignmentExpiresAt().toString());
            statement.setString(10, mutation.occurredAt().toString());
            statement.setString(11, preparedAt.toString());
            statement.executeUpdate();
        }
    }

    private void insertPaidMembershipReceiptItems(
            Connection connection,
            String table,
            UUID operationId,
            List<ItemAmount> items
    ) throws SQLException {
        if (!table.equals("paid_membership_receipt_debits")
                && !table.equals("paid_membership_receipt_stock")) {
            throw new IllegalArgumentException("unsupported receipt item table");
        }
        try (PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO " + table + "(operation_id, item_index, material, amount) VALUES (?, ?, ?, ?)")) {
            for (int index = 0; index < items.size(); index++) {
                ItemAmount item = items.get(index);
                statement.setString(1, operationId.toString());
                statement.setInt(2, index);
                statement.setString(3, item.material().name());
                statement.setInt(4, item.amount());
                statement.addBatch();
            }
            statement.executeBatch();
        }
    }

    private void insertPaidMembershipReceiptAssignments(
            Connection connection,
            MembershipMutation mutation
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO paid_membership_receipt_assignments(
                    operation_id, assignment_index, task_id, task_type, description, min_level,
                    goal, xp, materials, entities, biomes, enchantments, potions
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
            for (int index = 0; index < mutation.assignments().size(); index++) {
                TaskDefinition task = mutation.assignments().get(index);
                statement.setString(1, mutation.operationId().toString());
                statement.setInt(2, index);
                statement.setString(3, task.id());
                statement.setString(4, task.type().name());
                statement.setString(5, task.description());
                statement.setInt(6, task.minLevel());
                statement.setInt(7, task.goal());
                statement.setInt(8, task.xp());
                statement.setString(9, joinMaterials(task.materials()));
                statement.setString(10, joinEntities(task.entities()));
                statement.setString(11, joinBiomes(task.biomes()));
                statement.setString(12, joinEnchantments(task.enchantments()));
                statement.setString(13, joinPotions(task.potions()));
                statement.addBatch();
            }
            statement.executeBatch();
        }
    }

    private PaidMembershipReceipt paidMembershipReceipt(
            Connection connection,
            UUID operationId
    ) throws SQLException {
        StoredPaidMembershipReceipt header;
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT state, action, player_uuid, player_name, expected_guild_id, target_guild_id,
                       assignment_issued_at, assignment_expires_at, occurred_at, prepared_at,
                       applying_at, debited_at, committed_at, recovering_at, settled_at, cancelled_at
                FROM paid_membership_receipts
                WHERE operation_id = ?
                """)) {
            statement.setString(1, operationId.toString());
            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) {
                    return null;
                }
                try {
                    header = new StoredPaidMembershipReceipt(
                            PaidMembershipReceipt.State.valueOf(resultSet.getString("state")),
                            MembershipMutation.Action.valueOf(resultSet.getString("action")),
                            UUID.fromString(resultSet.getString("player_uuid")),
                            resultSet.getString("player_name"),
                            resultSet.getString("expected_guild_id"),
                            resultSet.getString("target_guild_id"),
                            Instant.parse(resultSet.getString("assignment_issued_at")),
                            Instant.parse(resultSet.getString("assignment_expires_at")),
                            Instant.parse(resultSet.getString("occurred_at")),
                            Instant.parse(resultSet.getString("prepared_at")),
                            instantOrNull(resultSet.getString("applying_at")),
                            instantOrNull(resultSet.getString("debited_at")),
                            instantOrNull(resultSet.getString("committed_at")),
                            instantOrNull(resultSet.getString("recovering_at")),
                            instantOrNull(resultSet.getString("settled_at")),
                            instantOrNull(resultSet.getString("cancelled_at"))
                    );
                } catch (IllegalArgumentException ex) {
                    throw new SQLException("Invalid paid membership receipt header", ex);
                }
            }
        }

        List<ItemAmount> debit = paidMembershipReceiptItems(
                connection, "paid_membership_receipt_debits", operationId);
        List<ItemAmount> stock = paidMembershipReceiptItems(
                connection, "paid_membership_receipt_stock", operationId);
        List<TaskDefinition> receiptAssignments = paidMembershipReceiptAssignments(connection, operationId);
        try {
            MembershipMutation mutation = new MembershipMutation(
                    operationId,
                    header.action(),
                    header.playerUuid(),
                    header.playerName(),
                    header.expectedGuildId(),
                    header.targetGuildId(),
                    stock,
                    receiptAssignments,
                    header.assignmentIssuedAt(),
                    header.assignmentExpiresAt(),
                    header.occurredAt()
            );
            return new PaidMembershipReceipt(
                    operationId,
                    header.state(),
                    mutation,
                    debit,
                    header.preparedAt(),
                    header.applyingAt(),
                    header.debitedAt(),
                    header.committedAt(),
                    header.recoveringAt(),
                    header.settledAt(),
                    header.cancelledAt()
            );
        } catch (IllegalArgumentException ex) {
            throw new SQLException("Invalid paid membership receipt payload", ex);
        }
    }

    private PaidMembershipReceipt unsettledPaidMembershipReceipt(
            Connection connection,
            UUID playerUuid
    ) throws SQLException {
        UUID operationId;
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT operation_id
                FROM paid_membership_receipts
                WHERE player_uuid = ? AND state IN ('PREPARED', 'APPLYING', 'DEBITED', 'COMMITTED', 'RECOVERING')
                ORDER BY prepared_at, operation_id
                LIMIT 1
                """)) {
            statement.setString(1, playerUuid.toString());
            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) {
                    return null;
                }
                operationId = UUID.fromString(resultSet.getString("operation_id"));
            }
        }
        return paidMembershipReceipt(connection, operationId);
    }

    private PaidMembershipReceipt activePaidMembershipReceipt(
            Connection connection,
            UUID playerUuid
    ) throws SQLException {
        UUID operationId;
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT operation_id
                FROM paid_membership_receipts
                WHERE player_uuid = ? AND state IN ('PREPARED', 'APPLYING', 'DEBITED', 'RECOVERING')
                ORDER BY prepared_at, operation_id
                LIMIT 1
                """)) {
            statement.setString(1, playerUuid.toString());
            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) {
                    return null;
                }
                operationId = UUID.fromString(resultSet.getString("operation_id"));
            }
        }
        return paidMembershipReceipt(connection, operationId);
    }

    private void requireNoUnsettledPaidMembershipReceipt(
            Connection connection,
            UUID playerUuid
    ) throws SQLException {
        if (unsettledPaidMembershipReceipt(connection, playerUuid) != null) {
            throw new SQLException("Unsettled paid membership receipt reserves player " + playerUuid);
        }
        if (unsettledAssignmentTurnInReceipt(connection, playerUuid) != null) {
            throw new SQLException("Active assignment turn-in receipt reserves player " + playerUuid);
        }
        requireNoActiveAtomicBenefitReceipt(connection, playerUuid);
        requireNoActiveKitPackageUnpackReceipt(connection, playerUuid);
    }

    private PaidMembershipReceipt requirePaidMembershipReceipt(
            Connection connection,
            UUID operationId
    ) throws SQLException {
        PaidMembershipReceipt receipt = paidMembershipReceipt(connection, operationId);
        if (receipt == null) {
            throw new IllegalArgumentException("paid membership receipt does not exist: " + operationId);
        }
        return receipt;
    }

    private String paidMembershipReceiptFingerprint(
            Connection connection,
            UUID operationId
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT request_fingerprint FROM paid_membership_receipts WHERE operation_id = ?
                """)) {
            statement.setString(1, operationId.toString());
            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) {
                    throw new SQLException("Paid membership receipt disappeared while loading its fingerprint");
                }
                return resultSet.getString("request_fingerprint");
            }
        }
    }

    private List<ItemAmount> paidMembershipReceiptItems(
            Connection connection,
            String table,
            UUID operationId
    ) throws SQLException {
        if (!table.equals("paid_membership_receipt_debits")
                && !table.equals("paid_membership_receipt_stock")) {
            throw new IllegalArgumentException("unsupported receipt item table");
        }
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT material, amount FROM " + table + " WHERE operation_id = ? ORDER BY item_index")) {
            statement.setString(1, operationId.toString());
            try (ResultSet resultSet = statement.executeQuery()) {
                List<ItemAmount> items = new ArrayList<>();
                while (resultSet.next()) {
                    Material material = Material.matchMaterial(resultSet.getString("material"));
                    if (material == null) {
                        throw new SQLException("Invalid material in paid membership receipt");
                    }
                    try {
                        items.add(new ItemAmount(material, resultSet.getInt("amount")));
                    } catch (IllegalArgumentException ex) {
                        throw new SQLException("Invalid amount in paid membership receipt", ex);
                    }
                }
                return List.copyOf(items);
            }
        }
    }

    private List<TaskDefinition> paidMembershipReceiptAssignments(
            Connection connection,
            UUID operationId
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT task_id, task_type, description, min_level, goal, xp, materials, entities,
                       biomes, enchantments, potions
                FROM paid_membership_receipt_assignments
                WHERE operation_id = ?
                ORDER BY assignment_index
                """)) {
            statement.setString(1, operationId.toString());
            try (ResultSet resultSet = statement.executeQuery()) {
                List<TaskDefinition> tasks = new ArrayList<>();
                while (resultSet.next()) {
                    try {
                        tasks.add(new TaskDefinition(
                                resultSet.getString("task_id"),
                                TaskType.valueOf(resultSet.getString("task_type")),
                                resultSet.getString("description"),
                                resultSet.getInt("min_level"),
                                resultSet.getInt("goal"),
                                resultSet.getInt("xp"),
                                materials(resultSet.getString("materials")),
                                entities(resultSet.getString("entities")),
                                paidMembershipReceiptStringSet(resultSet.getString("biomes")),
                                paidMembershipReceiptStringSet(resultSet.getString("enchantments")),
                                potions(resultSet.getString("potions"))
                        ));
                    } catch (IllegalArgumentException ex) {
                        throw new SQLException("Invalid assignment in paid membership receipt", ex);
                    }
                }
                return List.copyOf(tasks);
            }
        }
    }

    private Set<String> paidMembershipReceiptStringSet(String serialized) {
        if (serialized == null || serialized.isBlank()) {
            return Set.of();
        }
        return Set.of(serialized.split(","));
    }

    private PaidMembershipReceipt.State recoveryResumeState(PaidMembershipReceipt receipt) {
        if (receipt.state() != PaidMembershipReceipt.State.RECOVERING) {
            throw new IllegalArgumentException("receipt is not recovering");
        }
        return receipt.committedAt() == null
                ? PaidMembershipReceipt.State.DEBITED
                : PaidMembershipReceipt.State.COMMITTED;
    }

    private void updatePaidMembershipRecoveryState(
            Connection connection,
            UUID operationId,
            PaidMembershipReceipt.State resumedState,
            Instant confirmedDebitAt
    ) throws SQLException {
        if (resumedState != PaidMembershipReceipt.State.DEBITED
                && resumedState != PaidMembershipReceipt.State.COMMITTED) {
            throw new IllegalArgumentException("recovery must resume debited or committed state");
        }
        String sql = confirmedDebitAt == null
                ? "UPDATE paid_membership_receipts SET state = ?, recovering_at = NULL "
                        + "WHERE operation_id = ? AND state = 'RECOVERING'"
                : "UPDATE paid_membership_receipts SET state = ?, debited_at = ?, recovering_at = NULL "
                        + "WHERE operation_id = ? AND state = 'RECOVERING'";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, resumedState.name());
            int operationParameter;
            if (confirmedDebitAt == null) {
                operationParameter = 2;
            } else {
                statement.setString(2, confirmedDebitAt.toString());
                operationParameter = 3;
            }
            statement.setString(operationParameter, operationId.toString());
            if (statement.executeUpdate() != 1) {
                throw new SQLException("Paid membership recovery state changed during transition");
            }
        }
    }

    private void updatePaidMembershipReceiptState(
            Connection connection,
            UUID operationId,
            PaidMembershipReceipt.State expectedState,
            PaidMembershipReceipt.State nextState,
            String timestampColumn,
            Instant timestamp
    ) throws SQLException {
        if (!timestampColumn.equals("applying_at")
                && !timestampColumn.equals("debited_at")
                && !timestampColumn.equals("committed_at")
                && !timestampColumn.equals("recovering_at")
                && !timestampColumn.equals("settled_at")
                && !timestampColumn.equals("cancelled_at")) {
            throw new IllegalArgumentException("unsupported receipt timestamp column");
        }
        try (PreparedStatement statement = connection.prepareStatement(
                "UPDATE paid_membership_receipts SET state = ?, " + timestampColumn
                        + " = ? WHERE operation_id = ? AND state = ?")) {
            statement.setString(1, nextState.name());
            statement.setString(2, timestamp.toString());
            statement.setString(3, operationId.toString());
            statement.setString(4, expectedState.name());
            if (statement.executeUpdate() != 1) {
                throw new SQLException("Paid membership receipt state changed during transition");
            }
        }
    }

    private AssignmentTurnInResult mutateAssignmentTurnIn(
            Connection connection,
            AssignmentTurnInMutation mutation
    ) throws SQLException {
        String fingerprint = assignmentTurnInFingerprint(mutation);
        StoredAssignmentTurnInOperation existing =
                assignmentTurnInOperation(connection, mutation.operationId());
        if (existing != null) {
            if (!existing.requestFingerprint().equals(fingerprint)) {
                return currentAssignmentTurnInResult(
                        connection, mutation.playerUuid(), AssignmentTurnInResult.Outcome.OPERATION_ID_CONFLICT);
            }
            return replayAssignmentTurnInResult(connection, mutation.playerUuid(), existing);
        }

        claimAssignmentTurnInOperation(connection, mutation, fingerprint);
        injectAssignmentTurnInFault(AssignmentTurnInCheckpoint.AFTER_OPERATION_CLAIM);

        if (!assignmentTurnInPreconditionMatches(connection, mutation)) {
            AssignmentTurnInResult result = currentAssignmentTurnInResult(
                    connection,
                    mutation.playerUuid(),
                    AssignmentTurnInResult.Outcome.PRECONDITION_FAILED
            );
            finishAssignmentTurnInOperation(
                    connection,
                    mutation.operationId(),
                    AssignmentTurnInResult.Outcome.PRECONDITION_FAILED,
                    List.of(),
                    0, 0, 0, 0, 0, 0, 0,
                    result.playerState(),
                    result.assignments(),
                    result.streak()
            );
            return result;
        }

        PlayerGuildState previousState = findPlayer(connection, mutation.playerUuid());
        List<ActiveAssignment> beforeAssignments = assignments(connection, mutation.playerUuid());
        Map<Long, ActiveAssignment> assignmentById = beforeAssignments.stream()
                .collect(Collectors.toMap(ActiveAssignment::id, assignment -> assignment));

        for (AssignmentTurnInMutation.DeliveryProgress delivery : mutation.deliveryProgress()) {
            try (PreparedStatement statement = connection.prepareStatement("""
                    UPDATE assignments
                    SET progress = ?
                    WHERE id = ? AND player_uuid = ? AND guild_id = ?
                      AND progress = ? AND turned_in = 0
                    """)) {
                statement.setInt(1, delivery.newProgress());
                statement.setLong(2, delivery.assignmentId());
                statement.setString(3, mutation.playerUuid().toString());
                statement.setString(4, mutation.expectedGuildId());
                statement.setInt(5, delivery.expectedProgress());
                if (statement.executeUpdate() != 1) {
                    throw new SQLException("Assignment delivery precondition changed during turn-in");
                }
            }
        }
        injectAssignmentTurnInFault(AssignmentTurnInCheckpoint.AFTER_DELIVERY_PROGRESS);

        List<ItemAmount> materialStock = mutation.stockCredit().stream()
                .filter(item -> item.potionType() == null)
                .filter(item -> !AssignmentItemAmount.isPotionMaterial(item.material()))
                .map(item -> new ItemAmount(item.material(), item.amount()))
                .toList();
        if (!materialStock.isEmpty()) {
            addGuildStock(connection, mutation.expectedGuildId(), materialStock, mutation.occurredAt());
        }
        injectAssignmentTurnInFault(AssignmentTurnInCheckpoint.AFTER_MATERIAL_STOCK_CREDIT);

        List<PotionStockEntry> potionStock = mutation.stockCredit().stream()
                .filter(item -> item.potionType() != null)
                .map(item -> new PotionStockEntry(item.material(), item.potionType(), item.amount()))
                .toList();
        if (!potionStock.isEmpty()) {
            addGuildPotionStock(connection, mutation.expectedGuildId(), potionStock, mutation.occurredAt());
        }
        injectAssignmentTurnInFault(AssignmentTurnInCheckpoint.AFTER_POTION_STOCK_CREDIT);

        List<ActiveAssignment> progressedAssignments = assignments(connection, mutation.playerUuid());
        List<ActiveAssignment> completed = progressedAssignments.stream()
                .filter(assignment -> !assignment.turnedIn())
                .filter(ActiveAssignment::complete)
                .filter(assignment -> !assignment.expired(mutation.eligibilityAt()))
                .toList();

        if (completed.isEmpty() && mutation.deliveryProgress().isEmpty()) {
            AssignmentTurnInResult result = currentAssignmentTurnInResult(
                    connection,
                    mutation.playerUuid(),
                    AssignmentTurnInResult.Outcome.NOTHING_TO_DO
            );
            finishAssignmentTurnInOperation(
                    connection,
                    mutation.operationId(),
                    AssignmentTurnInResult.Outcome.NOTHING_TO_DO,
                    List.of(),
                    previousState.xp(), previousState.level(), 0, 0, 0, 0, 0,
                    result.playerState(),
                    result.assignments(),
                    result.streak()
            );
            return result;
        }

        int taskXp = 0;
        for (ActiveAssignment assignment : completed) {
            taskXp = Math.addExact(taskXp, assignment.xp());
        }
        int alreadyTurnedIn = (int) progressedAssignments.stream().filter(ActiveAssignment::turnedIn).count();
        int completionBonus = AssignmentBonusCalculator.completionBonus(
                mutation.completionBonusXp(), alreadyTurnedIn, completed.size());
        Set<Long> completedIds = completed.stream()
                .map(ActiveAssignment::id)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        boolean fullSetCompleted = progressedAssignments.size() >= mutation.assignmentCount()
                && progressedAssignments.stream().noneMatch(
                        assignment -> assignment.expired(mutation.eligibilityAt()))
                && progressedAssignments.stream().allMatch(
                        assignment -> assignment.turnedIn() || completedIds.contains(assignment.id()));

        AssignmentStreak currentStreak = assignmentStreak(
                connection, mutation.playerUuid(), mutation.expectedGuildId(), mutation.occurredAt());
        AssignmentStreak resultingStreak = currentStreak;
        int streakDays = 0;
        int streakBonus = 0;
        if (fullSetCompleted) {
            resultingStreak = currentStreak.advance(
                    mutation.completionDate(), mutation.streakMaxDays(), mutation.occurredAt());
            streakDays = resultingStreak.streakDays();
            streakBonus = AssignmentBonusCalculator.streakBonus(
                    taskXp,
                    completionBonus,
                    streakDays,
                    mutation.streakBonusPercentPerDay()
            );
        }
        int totalXp = Math.addExact(Math.addExact(taskXp, completionBonus), streakBonus);
        int newXp = Math.addExact(previousState.xp(), totalXp);
        int newLevel = Leveling.levelForXp(mutation.levelThresholds(), newXp);

        try (PreparedStatement statement = connection.prepareStatement("""
                UPDATE players
                SET guild_xp = ?, level = ?, updated_at = ?
                WHERE player_uuid = ? AND guild_id = ? AND guild_xp = ? AND level = ?
                """)) {
            statement.setInt(1, newXp);
            statement.setInt(2, newLevel);
            statement.setString(3, mutation.occurredAt().toString());
            statement.setString(4, mutation.playerUuid().toString());
            statement.setString(5, mutation.expectedGuildId());
            statement.setInt(6, previousState.xp());
            statement.setInt(7, previousState.level());
            if (statement.executeUpdate() != 1) {
                throw new SQLException("Player progression changed during assignment turn-in");
            }
        }
        injectAssignmentTurnInFault(AssignmentTurnInCheckpoint.AFTER_PLAYER_PROGRESS_WRITE);

        for (Long assignmentId : completedIds) {
            ActiveAssignment expected = assignmentById.get(assignmentId);
            if (expected == null) {
                expected = progressedAssignments.stream()
                        .filter(assignment -> assignment.id() == assignmentId)
                        .findFirst()
                        .orElseThrow();
            }
            try (PreparedStatement statement = connection.prepareStatement("""
                    UPDATE assignments
                    SET turned_in = 1
                    WHERE id = ? AND player_uuid = ? AND guild_id = ?
                      AND turned_in = 0 AND progress >= goal AND expires_at > ?
                    """)) {
                statement.setLong(1, assignmentId);
                statement.setString(2, mutation.playerUuid().toString());
                statement.setString(3, mutation.expectedGuildId());
                statement.setString(4, mutation.eligibilityAt().toString());
                if (statement.executeUpdate() != 1) {
                    throw new SQLException("Completed assignment changed during turn-in");
                }
            }
        }
        injectAssignmentTurnInFault(AssignmentTurnInCheckpoint.AFTER_ASSIGNMENTS_TURNED_IN);

        if (fullSetCompleted) {
            saveAssignmentStreak(connection, resultingStreak);
        }
        injectAssignmentTurnInFault(AssignmentTurnInCheckpoint.AFTER_STREAK_WRITE);

        List<Long> turnedInIds = List.copyOf(completedIds);
        PlayerGuildState committedState = findPlayer(connection, mutation.playerUuid());
        List<ActiveAssignment> committedAssignments = assignments(
                connection, mutation.playerUuid());
        AssignmentStreak committedStreak = fullSetCompleted ? resultingStreak : currentStreak;
        finishAssignmentTurnInOperation(
                connection,
                mutation.operationId(),
                AssignmentTurnInResult.Outcome.APPLIED,
                turnedInIds,
                previousState.xp(),
                previousState.level(),
                taskXp,
                completionBonus,
                streakBonus,
                totalXp,
                streakDays,
                committedState,
                committedAssignments,
                committedStreak
        );
        injectAssignmentTurnInFault(AssignmentTurnInCheckpoint.AFTER_OPERATION_RESULT_WRITE);
        return new AssignmentTurnInResult(
                AssignmentTurnInResult.Outcome.APPLIED,
                committedState,
                committedAssignments,
                committedStreak,
                turnedInIds,
                previousState.xp(),
                previousState.level(),
                taskXp,
                completionBonus,
                streakBonus,
                totalXp,
                streakDays
        );
    }

    private boolean assignmentTurnInPreconditionMatches(
            Connection connection,
            AssignmentTurnInMutation mutation
    ) throws SQLException {
        PlayerGuildState player = findPlayer(connection, mutation.playerUuid());
        if (player == null || !player.hasGuild()
                || !player.guildId().equalsIgnoreCase(mutation.expectedGuildId())) {
            return false;
        }
        List<ActiveAssignment> current = assignments(connection, mutation.playerUuid());
        if (current.size() != mutation.expectedAssignments().size()) {
            return false;
        }
        Map<Long, ActiveAssignment> currentById = current.stream()
                .collect(Collectors.toMap(ActiveAssignment::id, assignment -> assignment));
        for (AssignmentTurnInMutation.AssignmentExpectation expectation : mutation.expectedAssignments()) {
            ActiveAssignment assignment = currentById.get(expectation.assignmentId());
            if (!expectation.matches(assignment)) {
                return false;
            }
        }
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT COUNT(*) AS assignment_count
                FROM assignments
                WHERE player_uuid = ? AND guild_id = ?
                """)) {
            statement.setString(1, mutation.playerUuid().toString());
            statement.setString(2, mutation.expectedGuildId());
            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next() || resultSet.getInt("assignment_count") != current.size()) {
                    return false;
                }
            }
        }
        for (AssignmentTurnInMutation.DeliveryProgress delivery : mutation.deliveryProgress()) {
            ActiveAssignment assignment = currentById.get(delivery.assignmentId());
            if (assignment == null
                    || assignment.type() != TaskType.DELIVER_ITEM
                    || assignment.turnedIn()
                    || assignment.expired(mutation.eligibilityAt())
                    || assignment.progress() != delivery.expectedProgress()
                    || delivery.newProgress() > assignment.goal()) {
                return false;
            }
            for (AssignmentItemAmount item : delivery.debit()) {
                if (!assignment.matches(item.material())
                        || !assignment.potions().isEmpty() && !assignment.matchesPotion(item.potionType())) {
                    return false;
                }
            }
        }
        return true;
    }

    private AssignmentTurnInResult replayAssignmentTurnInResult(
            Connection connection,
            UUID playerUuid,
            StoredAssignmentTurnInOperation operation
    ) throws SQLException {
        AssignmentTurnInResult.Outcome storedOutcome;
        try {
            storedOutcome = AssignmentTurnInResult.Outcome.valueOf(operation.outcome());
        } catch (IllegalArgumentException ex) {
            throw new SQLException("Invalid stored assignment turn-in outcome", ex);
        }
        if (operation.snapshotRecorded()) {
            AssignmentTurnInResult.Outcome replayOutcome = storedOutcome
                    == AssignmentTurnInResult.Outcome.APPLIED
                    ? AssignmentTurnInResult.Outcome.REPLAYED
                    : storedOutcome;
            return new AssignmentTurnInResult(
                    replayOutcome,
                    operation.playerState(),
                    operation.assignments(),
                    operation.streak(),
                    operation.turnedInAssignmentIds(),
                    operation.previousXp(),
                    operation.previousLevel(),
                    operation.taskXp(),
                    operation.completionBonus(),
                    operation.streakBonus(),
                    operation.totalXp(),
                    operation.streakDays()
            );
        }
        if (storedOutcome != AssignmentTurnInResult.Outcome.APPLIED) {
            return currentAssignmentTurnInResult(connection, playerUuid, storedOutcome);
        }
        PlayerGuildState state = findPlayer(connection, playerUuid);
        AssignmentStreak streak = state == null || !state.hasGuild()
                ? null
                : assignmentStreak(connection, playerUuid, state.guildId(), Instant.now());
        return new AssignmentTurnInResult(
                AssignmentTurnInResult.Outcome.REPLAYED,
                state,
                assignments(connection, playerUuid),
                streak,
                operation.turnedInAssignmentIds(),
                operation.previousXp(),
                operation.previousLevel(),
                operation.taskXp(),
                operation.completionBonus(),
                operation.streakBonus(),
                operation.totalXp(),
                operation.streakDays()
        );
    }

    private AssignmentTurnInResult currentAssignmentTurnInResult(
            Connection connection,
            UUID playerUuid,
            AssignmentTurnInResult.Outcome outcome
    ) throws SQLException {
        PlayerGuildState state = findPlayer(connection, playerUuid);
        AssignmentStreak streak = state == null || !state.hasGuild()
                ? null
                : assignmentStreak(connection, playerUuid, state.guildId(), Instant.now());
        return new AssignmentTurnInResult(
                outcome,
                state,
                assignments(connection, playerUuid),
                streak,
                List.of(),
                0, 0, 0, 0, 0, 0, 0
        );
    }

    private void claimAssignmentTurnInOperation(
            Connection connection,
            AssignmentTurnInMutation mutation,
            String fingerprint
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO assignment_turn_in_operations(
                    operation_id, player_uuid, request_fingerprint, outcome, created_at
                ) VALUES (?, ?, ?, 'PENDING', ?)
                """)) {
            statement.setString(1, mutation.operationId().toString());
            statement.setString(2, mutation.playerUuid().toString());
            statement.setString(3, fingerprint);
            statement.setString(4, mutation.occurredAt().toString());
            statement.executeUpdate();
        }
    }

    private void finishAssignmentTurnInOperation(
            Connection connection,
            UUID operationId,
            AssignmentTurnInResult.Outcome outcome,
            List<Long> turnedInAssignmentIds,
            int previousXp,
            int previousLevel,
            int taskXp,
            int completionBonus,
            int streakBonus,
            int totalXp,
            int streakDays,
            PlayerGuildState playerState,
            List<ActiveAssignment> assignments,
            AssignmentStreak streak
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                UPDATE assignment_turn_in_operations
                SET outcome = ?, result_previous_xp = ?, result_previous_level = ?,
                    result_task_xp = ?, result_completion_bonus = ?, result_streak_bonus = ?,
                    result_total_xp = ?, result_streak_days = ?
                WHERE operation_id = ? AND outcome = 'PENDING'
                """)) {
            statement.setString(1, outcome.name());
            statement.setInt(2, previousXp);
            statement.setInt(3, previousLevel);
            statement.setInt(4, taskXp);
            statement.setInt(5, completionBonus);
            statement.setInt(6, streakBonus);
            statement.setInt(7, totalXp);
            statement.setInt(8, streakDays);
            statement.setString(9, operationId.toString());
            if (statement.executeUpdate() != 1) {
                throw new SQLException("Assignment turn-in operation claim disappeared before completion");
            }
        }
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO assignment_turn_in_operation_turnins(
                    operation_id, assignment_index, assignment_id
                ) VALUES (?, ?, ?)
                """)) {
            for (int index = 0; index < turnedInAssignmentIds.size(); index++) {
                statement.setString(1, operationId.toString());
                statement.setInt(2, index);
                statement.setLong(3, turnedInAssignmentIds.get(index));
                statement.addBatch();
            }
            statement.executeBatch();
        }
        snapshotAssignmentTurnInOperation(
                connection, operationId, playerState, assignments, streak);
    }

    private void snapshotAssignmentTurnInOperation(
            Connection connection,
            UUID operationId,
            PlayerGuildState playerState,
            List<ActiveAssignment> assignments,
            AssignmentStreak streak
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                UPDATE assignment_turn_in_operations
                SET result_player_name = ?, result_guild_id = ?, result_guild_xp = ?,
                    result_level = ?, result_joined_at = ?, result_updated_at = ?,
                    result_last_switch_at = ?, result_streak_present = ?,
                    result_streak_guild_id = ?, result_streak_value = ?,
                    result_streak_last_completion_date = ?, result_streak_updated_at = ?,
                    result_snapshot_recorded = 1
                WHERE operation_id = ?
                """)) {
            if (playerState == null) {
                statement.setNull(1, Types.VARCHAR);
                statement.setNull(2, Types.VARCHAR);
                statement.setNull(3, Types.INTEGER);
                statement.setNull(4, Types.INTEGER);
                statement.setNull(5, Types.VARCHAR);
                statement.setNull(6, Types.VARCHAR);
                statement.setNull(7, Types.VARCHAR);
            } else {
                statement.setString(1, playerState.playerName());
                if (playerState.guildId() == null) {
                    statement.setNull(2, Types.VARCHAR);
                } else {
                    statement.setString(2, playerState.guildId());
                }
                statement.setInt(3, playerState.xp());
                statement.setInt(4, playerState.level());
                if (playerState.joinedAt() == null) {
                    statement.setNull(5, Types.VARCHAR);
                } else {
                    statement.setString(5, playerState.joinedAt().toString());
                }
                statement.setString(6, playerState.updatedAt().toString());
                if (playerState.lastSwitchAt() == null) {
                    statement.setNull(7, Types.VARCHAR);
                } else {
                    statement.setString(7, playerState.lastSwitchAt().toString());
                }
            }
            statement.setInt(8, streak == null ? 0 : 1);
            if (streak == null) {
                statement.setNull(9, Types.VARCHAR);
                statement.setNull(10, Types.INTEGER);
                statement.setNull(11, Types.VARCHAR);
                statement.setNull(12, Types.VARCHAR);
            } else {
                statement.setString(9, streak.guildId());
                statement.setInt(10, streak.streakDays());
                if (streak.lastCompletionDate() == null) {
                    statement.setNull(11, Types.VARCHAR);
                } else {
                    statement.setString(11, streak.lastCompletionDate().toString());
                }
                statement.setString(12, streak.updatedAt().toString());
            }
            statement.setString(13, operationId.toString());
            if (statement.executeUpdate() != 1) {
                throw new SQLException("Assignment turn-in operation disappeared before snapshot");
            }
        }
        insertOperationAssignmentSnapshots(
                connection,
                "assignment_turn_in_operation_assignments",
                operationId,
                assignments
        );
    }

    private StoredAssignmentTurnInOperation assignmentTurnInOperation(
            Connection connection,
            UUID operationId
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT player_uuid, request_fingerprint, outcome,
                       result_previous_xp, result_previous_level,
                       result_task_xp, result_completion_bonus, result_streak_bonus,
                       result_total_xp, result_streak_days,
                       result_player_name, result_guild_id, result_guild_xp, result_level,
                       result_joined_at, result_updated_at, result_last_switch_at,
                       result_streak_present, result_streak_guild_id, result_streak_value,
                       result_streak_last_completion_date, result_streak_updated_at,
                       result_snapshot_recorded
                FROM assignment_turn_in_operations
                WHERE operation_id = ?
                """)) {
            statement.setString(1, operationId.toString());
            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) {
                    return null;
                }
                List<Long> turnedInIds = new ArrayList<>();
                try (PreparedStatement turnins = connection.prepareStatement("""
                        SELECT assignment_id
                        FROM assignment_turn_in_operation_turnins
                        WHERE operation_id = ?
                        ORDER BY assignment_index
                        """)) {
                    turnins.setString(1, operationId.toString());
                    try (ResultSet ids = turnins.executeQuery()) {
                        while (ids.next()) {
                            turnedInIds.add(ids.getLong("assignment_id"));
                        }
                    }
                }
                UUID playerUuid = UUID.fromString(resultSet.getString("player_uuid"));
                boolean snapshotRecorded = resultSet.getInt("result_snapshot_recorded") == 1;
                String resultPlayerName = resultSet.getString("result_player_name");
                PlayerGuildState resultState = !snapshotRecorded || resultPlayerName == null
                        ? null
                        : new PlayerGuildState(
                                playerUuid,
                                resultPlayerName,
                                resultSet.getString("result_guild_id"),
                                resultSet.getInt("result_guild_xp"),
                                resultSet.getInt("result_level"),
                                instantOrNull(resultSet.getString("result_joined_at")),
                                Instant.parse(resultSet.getString("result_updated_at")),
                                instantOrNull(resultSet.getString("result_last_switch_at"))
                        );
                AssignmentStreak resultStreak = snapshotRecorded
                        && resultSet.getInt("result_streak_present") == 1
                        ? new AssignmentStreak(
                                playerUuid,
                                resultSet.getString("result_streak_guild_id"),
                                resultSet.getInt("result_streak_value"),
                                localDateOrNull(resultSet.getString(
                                        "result_streak_last_completion_date")),
                                Instant.parse(resultSet.getString("result_streak_updated_at"))
                        )
                        : null;
                return new StoredAssignmentTurnInOperation(
                        resultSet.getString("request_fingerprint"),
                        resultSet.getString("outcome"),
                        List.copyOf(turnedInIds),
                        resultSet.getInt("result_previous_xp"),
                        resultSet.getInt("result_previous_level"),
                        resultSet.getInt("result_task_xp"),
                        resultSet.getInt("result_completion_bonus"),
                        resultSet.getInt("result_streak_bonus"),
                        resultSet.getInt("result_total_xp"),
                        resultSet.getInt("result_streak_days"),
                        snapshotRecorded,
                        resultState,
                        snapshotRecorded
                                ? operationAssignmentSnapshots(
                                        connection,
                                        "assignment_turn_in_operation_assignments",
                                        operationId
                                )
                                : List.of(),
                        resultStreak
                );
            }
        }
    }

    private MembershipMutationResult mutateMembership(
            Connection connection,
            MembershipMutation mutation,
            String callerIntentFingerprint
    ) throws SQLException {
        String fingerprint = membershipMutationFingerprint(mutation);
        StoredMembershipOperation existing = membershipOperation(connection, mutation.operationId());
        if (existing != null) {
            if (!operationReplayMatches(
                    existing.requestFingerprint(),
                    existing.callerRetained(),
                    existing.callerIntentFingerprint(),
                    fingerprint,
                    callerIntentFingerprint
            )) {
                return currentMembershipResult(
                        connection,
                        mutation.playerUuid(),
                        MembershipMutationResult.Outcome.OPERATION_ID_CONFLICT
                );
            }
            return replayedMembershipResult(mutation.operationId(), existing);
        }

        claimMembershipOperation(
                connection, mutation, fingerprint, callerIntentFingerprint);
        injectMembershipMutationFault(MembershipMutationCheckpoint.AFTER_OPERATION_CLAIM);

        PlayerGuildState current = findPlayer(connection, mutation.playerUuid());
        if (!membershipPreconditionMatches(mutation, current)) {
            List<ActiveAssignment> currentAssignments = assignments(connection, mutation.playerUuid());
            MembershipMutationResult result = membershipMutationResult(
                    connection,
                    MembershipMutationResult.Outcome.PRECONDITION_FAILED,
                    current,
                    currentAssignments
            );
            finishMembershipOperation(connection, mutation.operationId(), result);
            return result;
        }

        applyMembershipPlayerWrite(connection, mutation);
        injectMembershipMutationFault(MembershipMutationCheckpoint.AFTER_PLAYER_WRITE);

        deleteAssignments(connection, mutation.playerUuid());
        injectMembershipMutationFault(MembershipMutationCheckpoint.AFTER_ASSIGNMENT_CLEAR);

        deleteAssignmentStreaks(connection, mutation.playerUuid());
        injectMembershipMutationFault(MembershipMutationCheckpoint.AFTER_STREAK_CLEAR);

        if (!mutation.stockCredit().isEmpty()) {
            addGuildStock(connection, mutation.targetGuildId(), mutation.stockCredit(), mutation.occurredAt());
        }
        injectMembershipMutationFault(MembershipMutationCheckpoint.AFTER_STOCK_CREDIT);

        if (mutation.action() == MembershipMutation.Action.SWITCH) {
            insertSwitchAudit(connection, mutation);
        }
        injectMembershipMutationFault(MembershipMutationCheckpoint.AFTER_SWITCH_AUDIT);

        List<ActiveAssignment> committedAssignments = mutation.action() == MembershipMutation.Action.LEAVE
                ? List.of()
                : insertAssignments(
                        connection,
                        mutation.playerUuid(),
                        mutation.targetGuildId(),
                        mutation.assignments(),
                        mutation.assignmentIssuedAt(),
                        mutation.assignmentExpiresAt()
                );
        injectMembershipMutationFault(MembershipMutationCheckpoint.AFTER_ASSIGNMENT_ISSUE);

        PlayerGuildState committedState = findPlayer(connection, mutation.playerUuid());
        MembershipMutationResult result = membershipMutationResult(
                connection,
                MembershipMutationResult.Outcome.APPLIED,
                committedState,
                committedAssignments
        );
        finishMembershipOperation(connection, mutation.operationId(), result);
        return result;
    }

    private MembershipMutationResult currentMembershipResult(
            Connection connection,
            UUID playerUuid,
            MembershipMutationResult.Outcome outcome
    ) throws SQLException {
        return membershipMutationResult(
                connection,
                outcome,
                findPlayer(connection, playerUuid),
                assignments(connection, playerUuid)
        );
    }

    private MembershipMutationResult membershipMutationResult(
            Connection connection,
            MembershipMutationResult.Outcome outcome,
            PlayerGuildState state,
            List<ActiveAssignment> assignments
    ) throws SQLException {
        if (state == null) {
            return new MembershipMutationResult(
                    outcome, null, assignments, Map.of(), null);
        }
        Map<String, Instant> cooldowns = state.hasGuild()
                ? kitCooldowns(connection, state.playerUuid(), state.guildId())
                : Map.of();
        AssignmentStreak streak = state.hasGuild()
                ? assignmentStreak(
                        connection,
                        state.playerUuid(),
                        state.guildId(),
                        state.updatedAt()
                )
                : AssignmentStreak.empty(state.playerUuid(), "", state.updatedAt());
        return new MembershipMutationResult(
                outcome, state, assignments, cooldowns, streak);
    }

    private StoredMembershipOperation membershipOperation(Connection connection, UUID operationId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT player_uuid, request_fingerprint, outcome, result_player_name, result_guild_id,
                       result_guild_xp, result_level, result_joined_at, result_updated_at,
                       result_last_switch_at, caller_intent_fingerprint, caller_retained,
                       result_assignments_recorded, result_auxiliary_recorded,
                       result_streak_present, result_streak_guild_id, result_streak_value,
                       result_streak_last_completion_date, result_streak_updated_at
                FROM membership_operations
                WHERE operation_id = ?
                """)) {
            statement.setString(1, operationId.toString());
            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) {
                    return null;
                }
                MembershipMutationResult.Outcome outcome;
                try {
                    outcome = MembershipMutationResult.Outcome.valueOf(resultSet.getString("outcome"));
                } catch (IllegalArgumentException ex) {
                    throw new SQLException("Invalid stored membership operation outcome", ex);
                }
                String playerName = resultSet.getString("result_player_name");
                PlayerGuildState state = playerName == null ? null : new PlayerGuildState(
                        UUID.fromString(resultSet.getString("player_uuid")),
                        playerName,
                        resultSet.getString("result_guild_id"),
                        resultSet.getInt("result_guild_xp"),
                        resultSet.getInt("result_level"),
                        instantOrNull(resultSet.getString("result_joined_at")),
                        Instant.parse(resultSet.getString("result_updated_at")),
                        instantOrNull(resultSet.getString("result_last_switch_at"))
                );
                UUID playerUuid = UUID.fromString(resultSet.getString("player_uuid"));
                boolean auxiliaryRecorded = resultSet.getInt("result_auxiliary_recorded") == 1;
                AssignmentStreak assignmentStreak = auxiliaryRecorded
                        && resultSet.getInt("result_streak_present") == 1
                        ? new AssignmentStreak(
                                playerUuid,
                                resultSet.getString("result_streak_guild_id"),
                                resultSet.getInt("result_streak_value"),
                                localDateOrNull(resultSet.getString(
                                        "result_streak_last_completion_date")),
                                Instant.parse(resultSet.getString("result_streak_updated_at"))
                        )
                        : null;
                return new StoredMembershipOperation(
                        playerUuid,
                        resultSet.getString("request_fingerprint"),
                        resultSet.getString("caller_intent_fingerprint"),
                        resultSet.getInt("caller_retained") == 1,
                        outcome,
                        state,
                        resultSet.getInt("result_assignments_recorded") == 1,
                        operationAssignmentSnapshots(
                                connection,
                                "membership_operation_assignments",
                                operationId
                        ),
                        auxiliaryRecorded,
                        auxiliaryRecorded
                                ? membershipOperationKitCooldowns(connection, operationId)
                                : Map.of(),
                        assignmentStreak
                );
            }
        }
    }

    private void claimMembershipOperation(
            Connection connection,
            MembershipMutation mutation,
            String fingerprint,
            String callerIntentFingerprint
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO membership_operations(
                    operation_id, player_uuid, request_fingerprint, caller_intent_fingerprint,
                    caller_retained, action, outcome, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, 'PENDING', ?)
                """)) {
            statement.setString(1, mutation.operationId().toString());
            statement.setString(2, mutation.playerUuid().toString());
            statement.setString(3, fingerprint);
            if (callerIntentFingerprint == null) {
                statement.setNull(4, Types.VARCHAR);
            } else {
                statement.setString(4, callerIntentFingerprint);
            }
            statement.setInt(5, callerIntentFingerprint == null ? 0 : 1);
            statement.setString(6, mutation.action().name());
            statement.setString(7, mutation.occurredAt().toString());
            statement.executeUpdate();
        }
    }

    private void claimMembershipCallerNoop(
            Connection connection,
            UUID operationId,
            UUID playerUuid,
            String callerIntentFingerprint,
            Instant occurredAt
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO membership_operations(
                    operation_id, player_uuid, request_fingerprint, caller_intent_fingerprint,
                    caller_retained, action, outcome, created_at
                ) VALUES (?, ?, ?, ?, 1, 'NOOP', 'PENDING', ?)
                """)) {
            statement.setString(1, operationId.toString());
            statement.setString(2, playerUuid.toString());
            statement.setString(3, "caller-noop:" + callerIntentFingerprint);
            statement.setString(4, callerIntentFingerprint);
            statement.setString(5, occurredAt.toString());
            statement.executeUpdate();
        }
    }

    private void finishMembershipOperation(
            Connection connection,
            UUID operationId,
            MembershipMutationResult result
    ) throws SQLException {
        PlayerGuildState state = result.playerState();
        AssignmentStreak streak = result.assignmentStreak();
        try (PreparedStatement statement = connection.prepareStatement("""
                UPDATE membership_operations
                SET outcome = ?, result_player_name = ?, result_guild_id = ?, result_guild_xp = ?,
                    result_level = ?, result_joined_at = ?, result_updated_at = ?,
                    result_last_switch_at = ?, result_assignments_recorded = 1,
                    result_auxiliary_recorded = 1, result_streak_present = ?,
                    result_streak_guild_id = ?, result_streak_value = ?,
                    result_streak_last_completion_date = ?, result_streak_updated_at = ?
                WHERE operation_id = ?
                """)) {
            statement.setString(1, result.outcome().name());
            if (state == null) {
                statement.setNull(2, Types.VARCHAR);
                statement.setNull(3, Types.VARCHAR);
                statement.setNull(4, Types.INTEGER);
                statement.setNull(5, Types.INTEGER);
                statement.setNull(6, Types.VARCHAR);
                statement.setNull(7, Types.VARCHAR);
                statement.setNull(8, Types.VARCHAR);
            } else {
                statement.setString(2, state.playerName());
                if (state.guildId() == null) {
                    statement.setNull(3, Types.VARCHAR);
                } else {
                    statement.setString(3, state.guildId());
                }
                statement.setInt(4, state.xp());
                statement.setInt(5, state.level());
                if (state.joinedAt() == null) {
                    statement.setNull(6, Types.VARCHAR);
                } else {
                    statement.setString(6, state.joinedAt().toString());
                }
                statement.setString(7, state.updatedAt().toString());
                if (state.lastSwitchAt() == null) {
                    statement.setNull(8, Types.VARCHAR);
                } else {
                    statement.setString(8, state.lastSwitchAt().toString());
                }
            }
            statement.setInt(9, streak == null ? 0 : 1);
            if (streak == null) {
                statement.setNull(10, Types.VARCHAR);
                statement.setNull(11, Types.INTEGER);
                statement.setNull(12, Types.VARCHAR);
                statement.setNull(13, Types.VARCHAR);
            } else {
                statement.setString(10, streak.guildId());
                statement.setInt(11, streak.streakDays());
                if (streak.lastCompletionDate() == null) {
                    statement.setNull(12, Types.VARCHAR);
                } else {
                    statement.setString(12, streak.lastCompletionDate().toString());
                }
                statement.setString(13, streak.updatedAt().toString());
            }
            statement.setString(14, operationId.toString());
            if (statement.executeUpdate() != 1) {
                throw new SQLException("Membership operation claim disappeared before completion");
            }
        }
        insertOperationAssignmentSnapshots(
                connection,
                "membership_operation_assignments",
                operationId,
                result.assignments()
        );
        insertMembershipOperationKitCooldowns(
                connection, operationId, result.kitCooldowns());
    }

    private void insertMembershipOperationKitCooldowns(
            Connection connection,
            UUID operationId,
            Map<String, Instant> cooldowns
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO membership_operation_kit_cooldowns(
                    operation_id, kit_id, last_claimed_at
                ) VALUES (?, ?, ?)
                """)) {
            for (Map.Entry<String, Instant> entry : new TreeMap<>(cooldowns).entrySet()) {
                statement.setString(1, operationId.toString());
                statement.setString(2, entry.getKey());
                statement.setString(3, entry.getValue().toString());
                statement.addBatch();
            }
            statement.executeBatch();
        }
    }

    private Map<String, Instant> membershipOperationKitCooldowns(
            Connection connection,
            UUID operationId
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT kit_id, last_claimed_at
                FROM membership_operation_kit_cooldowns
                WHERE operation_id = ?
                ORDER BY kit_id
                """)) {
            statement.setString(1, operationId.toString());
            try (ResultSet resultSet = statement.executeQuery()) {
                Map<String, Instant> cooldowns = new LinkedHashMap<>();
                while (resultSet.next()) {
                    cooldowns.put(
                            resultSet.getString("kit_id"),
                            Instant.parse(resultSet.getString("last_claimed_at"))
                    );
                }
                return Map.copyOf(cooldowns);
            }
        }
    }

    private boolean membershipPreconditionMatches(MembershipMutation mutation, PlayerGuildState current) {
        return switch (mutation.action()) {
            case JOIN -> current == null || !current.hasGuild();
            case SWITCH, LEAVE -> current != null
                    && current.hasGuild()
                    && current.guildId().equalsIgnoreCase(mutation.expectedGuildId());
        };
    }

    private void applyMembershipPlayerWrite(
            Connection connection,
            MembershipMutation mutation
    ) throws SQLException {
        switch (mutation.action()) {
            case JOIN -> upsertPlayer(
                    connection,
                    mutation.playerUuid(),
                    mutation.playerName(),
                    mutation.targetGuildId(),
                    0,
                    1,
                    mutation.occurredAt(),
                    mutation.occurredAt(),
                    null
            );
            case SWITCH -> upsertPlayer(
                    connection,
                    mutation.playerUuid(),
                    mutation.playerName(),
                    mutation.targetGuildId(),
                    0,
                    1,
                    mutation.occurredAt(),
                    mutation.occurredAt(),
                    mutation.occurredAt()
            );
            case LEAVE -> {
                try (PreparedStatement statement = connection.prepareStatement("""
                        UPDATE players
                        SET player_name = ?, guild_id = NULL, guild_xp = 0, level = 1,
                            joined_at = NULL, updated_at = ?
                        WHERE player_uuid = ?
                        """)) {
                    statement.setString(1, mutation.playerName());
                    statement.setString(2, mutation.occurredAt().toString());
                    statement.setString(3, mutation.playerUuid().toString());
                    if (statement.executeUpdate() != 1) {
                        throw new SQLException("Membership leave precondition changed during transaction");
                    }
                }
            }
        }
    }

    private void insertSwitchAudit(Connection connection, MembershipMutation mutation) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO switch_audit(player_uuid, from_guild, to_guild, switched_at)
                VALUES (?, ?, ?, ?)
                """)) {
            statement.setString(1, mutation.playerUuid().toString());
            statement.setString(2, mutation.expectedGuildId());
            statement.setString(3, mutation.targetGuildId());
            statement.setString(4, mutation.occurredAt().toString());
            statement.executeUpdate();
        }
    }

    private List<ActiveAssignment> assignments(Connection connection, UUID playerUuid) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT id, task_id, task_type, description, goal, progress, xp, materials, entities,
                       biomes, enchantments, potions, issued_at, expires_at, turned_in
                FROM assignments
                WHERE player_uuid = ?
                ORDER BY id ASC
                """)) {
            statement.setString(1, playerUuid.toString());
            try (ResultSet resultSet = statement.executeQuery()) {
                List<ActiveAssignment> assignments = new ArrayList<>();
                while (resultSet.next()) {
                    assignments.add(new ActiveAssignment(
                            resultSet.getLong("id"),
                            resultSet.getString("task_id"),
                            TaskType.valueOf(resultSet.getString("task_type")),
                            resultSet.getString("description"),
                            resultSet.getInt("goal"),
                            resultSet.getInt("progress"),
                            resultSet.getInt("xp"),
                            materials(resultSet.getString("materials")),
                            entities(resultSet.getString("entities")),
                            biomes(resultSet.getString("biomes")),
                            enchantments(resultSet.getString("enchantments")),
                            potions(resultSet.getString("potions")),
                            Instant.parse(resultSet.getString("issued_at")),
                            Instant.parse(resultSet.getString("expires_at")),
                            resultSet.getInt("turned_in") == 1
                    ));
                }
                return List.copyOf(assignments);
            }
        }
    }

    private List<ActiveAssignment> insertAssignments(
            Connection connection,
            UUID playerUuid,
            String guildId,
            List<TaskDefinition> tasks,
            Instant issuedAt,
            Instant expiresAt
    ) throws SQLException {
        List<ActiveAssignment> assignments = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO assignments(player_uuid, guild_id, task_id, task_type, description, goal, progress, xp, materials, entities, biomes, enchantments, potions, issued_at, expires_at, turned_in)
                VALUES (?, ?, ?, ?, ?, ?, 0, ?, ?, ?, ?, ?, ?, ?, ?, 0)
                """, Statement.RETURN_GENERATED_KEYS)) {
            for (TaskDefinition task : tasks) {
                statement.setString(1, playerUuid.toString());
                statement.setString(2, guildId);
                statement.setString(3, task.id());
                statement.setString(4, task.type().name());
                statement.setString(5, task.description());
                statement.setInt(6, task.goal());
                statement.setInt(7, task.xp());
                statement.setString(8, joinMaterials(task.materials()));
                statement.setString(9, joinEntities(task.entities()));
                statement.setString(10, joinBiomes(task.biomes()));
                statement.setString(11, joinEnchantments(task.enchantments()));
                statement.setString(12, joinPotions(task.potions()));
                statement.setString(13, issuedAt.toString());
                statement.setString(14, expiresAt.toString());
                statement.executeUpdate();
                try (ResultSet keys = statement.getGeneratedKeys()) {
                    if (!keys.next()) {
                        throw new SQLException("SQLite did not return an assignment id");
                    }
                    assignments.add(new ActiveAssignment(
                            keys.getLong(1),
                            task.id(),
                            task.type(),
                            task.description(),
                            task.goal(),
                            0,
                            task.xp(),
                            task.materials(),
                            task.entities(),
                            task.biomes(),
                            task.enchantments(),
                            task.potions(),
                            issuedAt,
                            expiresAt,
                            false
                    ));
                }
            }
        }
        return List.copyOf(assignments);
    }

    private AssignmentStreak assignmentStreak(
            Connection connection,
            UUID playerUuid,
            String guildId,
            Instant now
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT streak_days, last_completion_date, updated_at
                FROM assignment_streaks
                WHERE player_uuid = ? AND guild_id = ?
                """)) {
            statement.setString(1, playerUuid.toString());
            statement.setString(2, guildId);
            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) {
                    return AssignmentStreak.empty(playerUuid, guildId, now);
                }
                String completionDate = resultSet.getString("last_completion_date");
                return new AssignmentStreak(
                        playerUuid,
                        guildId,
                        resultSet.getInt("streak_days"),
                        completionDate == null || completionDate.isBlank()
                                ? null
                                : LocalDate.parse(completionDate),
                        Instant.parse(resultSet.getString("updated_at"))
                );
            }
        }
    }

    private void saveAssignmentStreak(Connection connection, AssignmentStreak streak) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO assignment_streaks(player_uuid, guild_id, streak_days, last_completion_date, updated_at)
                VALUES (?, ?, ?, ?, ?)
                ON CONFLICT(player_uuid, guild_id) DO UPDATE SET
                    streak_days = excluded.streak_days,
                    last_completion_date = excluded.last_completion_date,
                    updated_at = excluded.updated_at
                """)) {
            statement.setString(1, streak.playerUuid().toString());
            statement.setString(2, streak.guildId());
            statement.setInt(3, streak.streakDays());
            if (streak.lastCompletionDate() == null) {
                statement.setNull(4, Types.VARCHAR);
            } else {
                statement.setString(4, streak.lastCompletionDate().toString());
            }
            statement.setString(5, streak.updatedAt().toString());
            statement.executeUpdate();
        }
    }

    private StoredTrustedShopStockOperation trustedShopStockOperation(
            Connection connection,
            UUID operationId
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT caller_fingerprint, request_fingerprint, action, guild_id, outcome,
                       result_cleared_material_rows, result_cleared_potion_rows
                FROM trusted_shop_stock_operations
                WHERE operation_id = ?
                """)) {
            statement.setString(1, operationId.toString());
            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) {
                    return null;
                }
                if (!"APPLIED".equals(resultSet.getString("outcome"))) {
                    throw new SQLException("Trusted Shop stock operation is incomplete");
                }
                ShopStockBatchAction action;
                try {
                    action = ShopStockBatchAction.valueOf(resultSet.getString("action"));
                } catch (IllegalArgumentException ex) {
                    throw new SQLException("Invalid trusted Shop stock operation action", ex);
                }
                int materialRows = resultSet.getInt("result_cleared_material_rows");
                if (resultSet.wasNull()) {
                    throw new SQLException("Trusted Shop stock material clear snapshot is missing");
                }
                int potionRows = resultSet.getInt("result_cleared_potion_rows");
                if (resultSet.wasNull()) {
                    throw new SQLException("Trusted Shop stock potion clear snapshot is missing");
                }
                ShopStockBatchResult stock = new ShopStockBatchResult(
                        action,
                        resultSet.getString("guild_id"),
                        trustedShopStockMaterialSnapshot(connection, operationId),
                        trustedShopStockPotionSnapshot(connection, operationId),
                        new GuildShopClearResult(materialRows, potionRows)
                );
                return new StoredTrustedShopStockOperation(
                        resultSet.getString("caller_fingerprint"),
                        resultSet.getString("request_fingerprint"),
                        stock
                );
            }
        }
    }

    private Map<Material, Integer> trustedShopStockMaterialSnapshot(
            Connection connection,
            UUID operationId
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT material, amount
                FROM trusted_shop_stock_operation_materials
                WHERE operation_id = ?
                ORDER BY item_index
                """)) {
            statement.setString(1, operationId.toString());
            try (ResultSet resultSet = statement.executeQuery()) {
                Map<Material, Integer> materials = new LinkedHashMap<>();
                while (resultSet.next()) {
                    Material material = Material.matchMaterial(resultSet.getString("material"));
                    if (material == null || isAirMaterial(material)
                            || materials.put(material, resultSet.getInt("amount")) != null) {
                        throw new SQLException("Invalid trusted Shop material result snapshot");
                    }
                }
                return Map.copyOf(materials);
            }
        }
    }

    private List<PotionStockEntry> trustedShopStockPotionSnapshot(
            Connection connection,
            UUID operationId
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT material, potion_type, amount
                FROM trusted_shop_stock_operation_potions
                WHERE operation_id = ?
                ORDER BY item_index
                """)) {
            statement.setString(1, operationId.toString());
            try (ResultSet resultSet = statement.executeQuery()) {
                List<PotionStockEntry> potions = new ArrayList<>();
                while (resultSet.next()) {
                    Material material = Material.matchMaterial(resultSet.getString("material"));
                    PotionType potionType;
                    try {
                        potionType = PotionType.valueOf(resultSet.getString("potion_type"));
                    } catch (IllegalArgumentException ex) {
                        throw new SQLException("Invalid trusted Shop potion result snapshot", ex);
                    }
                    if (material == null || isAirMaterial(material)) {
                        throw new SQLException("Invalid trusted Shop potion material result snapshot");
                    }
                    potions.add(new PotionStockEntry(
                            material,
                            potionType,
                            resultSet.getInt("amount")
                    ));
                }
                return List.copyOf(potions);
            }
        }
    }

    private void claimTrustedShopStockOperation(
            Connection connection,
            TrustedShopStockMutation mutation,
            String requestFingerprint
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO trusted_shop_stock_operations(
                    operation_id, caller_fingerprint, request_fingerprint, action,
                    guild_id, outcome, created_at
                ) VALUES (?, ?, ?, ?, ?, 'PENDING', ?)
                """)) {
            statement.setString(1, mutation.operationId().toString());
            statement.setString(2, mutation.callerFingerprint());
            statement.setString(3, requestFingerprint);
            statement.setString(4, mutation.action().name());
            if (mutation.guildId() == null) {
                statement.setNull(5, Types.VARCHAR);
            } else {
                statement.setString(5, mutation.guildId());
            }
            statement.setString(6, mutation.changedAt().toString());
            statement.executeUpdate();
        }
    }

    private void finishTrustedShopStockOperation(
            Connection connection,
            UUID operationId,
            ShopStockBatchResult result
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                UPDATE trusted_shop_stock_operations
                SET outcome = 'APPLIED', result_cleared_material_rows = ?,
                    result_cleared_potion_rows = ?
                WHERE operation_id = ? AND outcome = 'PENDING'
                """)) {
            statement.setInt(1, result.cleared().materialRows());
            statement.setInt(2, result.cleared().potionRows());
            statement.setString(3, operationId.toString());
            if (statement.executeUpdate() != 1) {
                throw new SQLException("Trusted Shop stock operation state changed before completion");
            }
        }
        injectTrustedMutationFault(TrustedMutationCheckpoint.SHOP_STOCK_AFTER_RESULT_HEADER);
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO trusted_shop_stock_operation_materials(
                    operation_id, item_index, material, amount
                ) VALUES (?, ?, ?, ?)
                """)) {
            int index = 0;
            for (Map.Entry<Material, Integer> entry : result.materials().entrySet().stream()
                    .sorted(Map.Entry.comparingByKey())
                    .toList()) {
                statement.setString(1, operationId.toString());
                statement.setInt(2, index++);
                statement.setString(3, entry.getKey().name());
                statement.setInt(4, entry.getValue());
                statement.addBatch();
            }
            statement.executeBatch();
        }
        injectTrustedMutationFault(TrustedMutationCheckpoint.SHOP_STOCK_AFTER_RESULT_MATERIALS);
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO trusted_shop_stock_operation_potions(
                    operation_id, item_index, material, potion_type, amount
                ) VALUES (?, ?, ?, ?, ?)
                """)) {
            int index = 0;
            for (PotionStockEntry entry : result.potions()) {
                statement.setString(1, operationId.toString());
                statement.setInt(2, index++);
                statement.setString(3, entry.material().name());
                statement.setString(4, entry.potionType().name());
                statement.setInt(5, entry.amount());
                statement.addBatch();
            }
            statement.executeBatch();
        }
        injectTrustedMutationFault(TrustedMutationCheckpoint.SHOP_STOCK_AFTER_RESULT_POTIONS);
    }

    private List<ItemAmount> canonicalStockMaterials(List<ItemAmount> items) {
        return canonicalItemAmountTotals(items, "material stock").entrySet().stream()
                .map(entry -> new ItemAmount(entry.getKey(), entry.getValue()))
                .toList();
    }

    private List<PotionStockEntry> canonicalStockPotions(List<PotionStockEntry> items) {
        Map<StockPotionKey, Integer> totals = new TreeMap<>(
                java.util.Comparator.comparing((StockPotionKey key) -> key.material().name())
                        .thenComparing(key -> key.potionType().name())
        );
        for (PotionStockEntry item : items) {
            Objects.requireNonNull(item, "potion stock item");
            totals.merge(new StockPotionKey(item.material(), item.potionType()), item.amount(), Math::addExact);
        }
        return totals.entrySet().stream()
                .map(entry -> new PotionStockEntry(
                        entry.getKey().material(),
                        entry.getKey().potionType(),
                        entry.getValue()
                ))
                .toList();
    }

    private Map<Material, Integer> guildStock(Connection connection, String guildId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT material, amount
                FROM guild_stock
                WHERE guild_id = ? AND amount > 0
                ORDER BY material
                """)) {
            statement.setString(1, guildId);
            try (ResultSet resultSet = statement.executeQuery()) {
                Map<Material, Integer> stock = new LinkedHashMap<>();
                while (resultSet.next()) {
                    Material material = Material.matchMaterial(resultSet.getString("material"));
                    if (material != null) {
                        stock.put(material, resultSet.getInt("amount"));
                    }
                }
                return stock;
            }
        }
    }

    private List<PotionStockEntry> guildPotionStock(Connection connection, String guildId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT material, potion_type, amount
                FROM guild_potion_stock
                WHERE guild_id = ? AND amount > 0
                ORDER BY material, potion_type
                """)) {
            statement.setString(1, guildId);
            try (ResultSet resultSet = statement.executeQuery()) {
                List<PotionStockEntry> stock = new ArrayList<>();
                while (resultSet.next()) {
                    Material material = Material.matchMaterial(resultSet.getString("material"));
                    if (material == null) {
                        continue;
                    }
                    try {
                        stock.add(new PotionStockEntry(
                                material,
                                PotionType.valueOf(resultSet.getString("potion_type")),
                                resultSet.getInt("amount")
                        ));
                    } catch (IllegalArgumentException ignored) {
                        // Preserve the existing public read behavior for stale rows.
                    }
                }
                return List.copyOf(stock);
            }
        }
    }

    private void requireAtomicStockAvailable(
            Connection connection,
            String guildId,
            List<ItemAmount> materials,
            List<PotionStockEntry> potions
    ) throws SQLException {
        for (ItemAmount item : materials) {
            if (atomicBenefitMaterialStock(connection, guildId, item.material()) < item.amount()) {
                throw new IllegalStateException("Insufficient " + item.material().name() + " Guild Shop stock");
            }
        }
        for (PotionStockEntry item : potions) {
            if (atomicBenefitPotionStock(
                    connection,
                    guildId,
                    item.material(),
                    item.potionType()
            ) < item.amount()) {
                throw new IllegalStateException(
                        "Insufficient " + item.material().name() + "/" + item.potionType().name()
                                + " Guild Shop stock");
            }
        }
    }

    private void removeAtomicStockMaterials(
            Connection connection,
            String guildId,
            List<ItemAmount> materials,
            Instant changedAt
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                UPDATE guild_stock
                SET amount = amount - ?, updated_at = ?
                WHERE guild_id = ? AND material = ? AND amount >= ?
                """)) {
            for (ItemAmount item : materials) {
                statement.setInt(1, item.amount());
                statement.setString(2, changedAt.toString());
                statement.setString(3, guildId);
                statement.setString(4, item.material().name());
                statement.setInt(5, item.amount());
                if (statement.executeUpdate() != 1) {
                    throw new SQLException("Guild Shop material stock changed during atomic removal");
                }
            }
        }
        try (PreparedStatement statement = connection.prepareStatement(
                "DELETE FROM guild_stock WHERE guild_id = ? AND amount = 0")) {
            statement.setString(1, guildId);
            statement.executeUpdate();
        }
    }

    private void removeAtomicStockPotions(
            Connection connection,
            String guildId,
            List<PotionStockEntry> potions,
            Instant changedAt
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                UPDATE guild_potion_stock
                SET amount = amount - ?, updated_at = ?
                WHERE guild_id = ? AND material = ? AND potion_type = ? AND amount >= ?
                """)) {
            for (PotionStockEntry item : potions) {
                statement.setInt(1, item.amount());
                statement.setString(2, changedAt.toString());
                statement.setString(3, guildId);
                statement.setString(4, item.material().name());
                statement.setString(5, item.potionType().name());
                statement.setInt(6, item.amount());
                if (statement.executeUpdate() != 1) {
                    throw new SQLException("Guild Shop potion stock changed during atomic removal");
                }
            }
        }
        try (PreparedStatement statement = connection.prepareStatement(
                "DELETE FROM guild_potion_stock WHERE guild_id = ? AND amount = 0")) {
            statement.setString(1, guildId);
            statement.executeUpdate();
        }
    }

    private void requireNoActiveAtomicShopReceipt(Connection connection, String guildId) throws SQLException {
        String sql = "SELECT operation_id FROM atomic_benefit_receipts WHERE "
                + (guildId == null ? "" : "guild_id = ? AND ") + ACTIVE_SHOP_RECEIPT + " LIMIT 1";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            if (guildId != null) {
                statement.setString(1, guildId);
            }
            try (ResultSet resultSet = statement.executeQuery()) {
                if (resultSet.next()) {
                    throw new IllegalStateException(
                            "Active Shop receipt " + resultSet.getString("operation_id")
                                    + " reserves stock" + (guildId == null ? "" : " for " + guildId));
                }
            }
        }
    }

    private void addGuildStock(
            Connection connection,
            String guildId,
            List<ItemAmount> items,
            Instant now
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO guild_stock(guild_id, material, amount, updated_at)
                VALUES (?, ?, ?, ?)
                ON CONFLICT(guild_id, material) DO UPDATE SET
                    -- Task progress has already been credited; discard excess stock at the Java int boundary.
                    amount = MIN(2147483647, amount + excluded.amount),
                    updated_at = excluded.updated_at
                """)) {
            for (ItemAmount item : items) {
                statement.setString(1, guildId);
                statement.setString(2, item.material().name());
                statement.setInt(3, item.amount());
                statement.setString(4, now.toString());
                statement.addBatch();
            }
            statement.executeBatch();
        }
    }

    private void addGuildPotionStock(
            Connection connection,
            String guildId,
            List<PotionStockEntry> items,
            Instant now
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO guild_potion_stock(guild_id, material, potion_type, amount, updated_at)
                VALUES (?, ?, ?, ?, ?)
                ON CONFLICT(guild_id, material, potion_type) DO UPDATE SET
                    amount = MIN(2147483647, amount + excluded.amount),
                    updated_at = excluded.updated_at
                """)) {
            for (PotionStockEntry item : items) {
                statement.setString(1, guildId);
                statement.setString(2, item.material().name());
                statement.setString(3, item.potionType().name());
                statement.setInt(4, item.amount());
                statement.setString(5, now.toString());
                statement.addBatch();
            }
            statement.executeBatch();
        }
    }

    private void insertAssignmentTurnInReceipt(
            Connection connection,
            AssignmentTurnInMutation mutation,
            String fingerprint,
            Instant preparedAt
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO assignment_turn_in_receipts(
                    operation_id, request_fingerprint, state, player_uuid, expected_guild_id,
                    eligibility_at, completion_date, assignment_count, streak_max_days,
                    streak_bonus_percent, occurred_at, prepared_at
                ) VALUES (?, ?, 'PREPARED', ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
            statement.setString(1, mutation.operationId().toString());
            statement.setString(2, fingerprint);
            statement.setString(3, mutation.playerUuid().toString());
            statement.setString(4, mutation.expectedGuildId());
            statement.setString(5, mutation.eligibilityAt().toString());
            statement.setString(6, mutation.completionDate().toString());
            statement.setInt(7, mutation.assignmentCount());
            statement.setInt(8, mutation.streakMaxDays());
            statement.setDouble(9, mutation.streakBonusPercentPerDay());
            statement.setString(10, mutation.occurredAt().toString());
            statement.setString(11, preparedAt.toString());
            statement.executeUpdate();
        }
    }

    private void insertAssignmentTurnInExpectations(
            Connection connection,
            AssignmentTurnInMutation mutation
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO assignment_turn_in_receipt_expectations(
                        operation_id, assignment_index, assignment_id, expected_progress,
                        expected_turned_in, row_fingerprint
                    ) VALUES (?, ?, ?, ?, ?, ?)
                    """)) {
            for (int index = 0; index < mutation.expectedAssignments().size(); index++) {
                AssignmentTurnInMutation.AssignmentExpectation expectation =
                        mutation.expectedAssignments().get(index);
                statement.setString(1, mutation.operationId().toString());
                statement.setInt(2, index);
                statement.setLong(3, expectation.assignmentId());
                statement.setInt(4, expectation.progress());
                statement.setInt(5, expectation.turnedIn() ? 1 : 0);
                statement.setString(6, expectation.rowFingerprint());
                statement.addBatch();
            }
            statement.executeBatch();
        }
    }

    private void insertAssignmentTurnInDeliveries(
            Connection connection,
            AssignmentTurnInMutation mutation
    ) throws SQLException {
        try (PreparedStatement delivery = connection.prepareStatement("""
                INSERT INTO assignment_turn_in_receipt_deliveries(
                    operation_id, delivery_index, assignment_id, expected_progress, new_progress
                ) VALUES (?, ?, ?, ?, ?)
                """);
             PreparedStatement item = connection.prepareStatement("""
                INSERT INTO assignment_turn_in_receipt_delivery_items(
                    operation_id, delivery_index, item_index, material, potion_type, amount
                ) VALUES (?, ?, ?, ?, ?, ?)
                """)) {
            for (int deliveryIndex = 0; deliveryIndex < mutation.deliveryProgress().size(); deliveryIndex++) {
                AssignmentTurnInMutation.DeliveryProgress progress =
                        mutation.deliveryProgress().get(deliveryIndex);
                delivery.setString(1, mutation.operationId().toString());
                delivery.setInt(2, deliveryIndex);
                delivery.setLong(3, progress.assignmentId());
                delivery.setInt(4, progress.expectedProgress());
                delivery.setInt(5, progress.newProgress());
                delivery.addBatch();
                for (int itemIndex = 0; itemIndex < progress.debit().size(); itemIndex++) {
                    AssignmentItemAmount debit = progress.debit().get(itemIndex);
                    item.setString(1, mutation.operationId().toString());
                    item.setInt(2, deliveryIndex);
                    item.setInt(3, itemIndex);
                    item.setString(4, debit.material().name());
                    if (debit.potionType() == null) {
                        item.setNull(5, Types.VARCHAR);
                    } else {
                        item.setString(5, debit.potionType().name());
                    }
                    item.setInt(6, debit.amount());
                    item.addBatch();
                }
            }
            delivery.executeBatch();
            item.executeBatch();
        }
    }

    private void insertAssignmentTurnInRules(
            Connection connection,
            AssignmentTurnInMutation mutation
    ) throws SQLException {
        try (PreparedStatement bonus = connection.prepareStatement("""
                INSERT INTO assignment_turn_in_receipt_completion_bonuses(
                    operation_id, bonus_index, xp
                ) VALUES (?, ?, ?)
                """)) {
            for (int index = 0; index < mutation.completionBonusXp().size(); index++) {
                bonus.setString(1, mutation.operationId().toString());
                bonus.setInt(2, index);
                bonus.setInt(3, mutation.completionBonusXp().get(index));
                bonus.addBatch();
            }
            bonus.executeBatch();
        }
        try (PreparedStatement threshold = connection.prepareStatement("""
                INSERT INTO assignment_turn_in_receipt_level_thresholds(
                    operation_id, level, xp
                ) VALUES (?, ?, ?)
                """)) {
            List<Map.Entry<Integer, Integer>> entries = mutation.levelThresholds().entrySet().stream()
                    .sorted(Map.Entry.comparingByKey())
                    .toList();
            for (Map.Entry<Integer, Integer> entry : entries) {
                threshold.setString(1, mutation.operationId().toString());
                threshold.setInt(2, entry.getKey());
                threshold.setInt(3, entry.getValue());
                threshold.addBatch();
            }
            threshold.executeBatch();
        }
        try (PreparedStatement stock = connection.prepareStatement("""
                INSERT INTO assignment_turn_in_receipt_stock(
                    operation_id, item_index, material, potion_type, amount
                ) VALUES (?, ?, ?, ?, ?)
                """)) {
            for (int index = 0; index < mutation.stockCredit().size(); index++) {
                AssignmentItemAmount item = mutation.stockCredit().get(index);
                stock.setString(1, mutation.operationId().toString());
                stock.setInt(2, index);
                stock.setString(3, item.material().name());
                if (item.potionType() == null) {
                    stock.setNull(4, Types.VARCHAR);
                } else {
                    stock.setString(4, item.potionType().name());
                }
                stock.setInt(5, item.amount());
                stock.addBatch();
            }
            stock.executeBatch();
        }
    }

    private AssignmentTurnInReceipt assignmentTurnInReceipt(
            Connection connection,
            UUID operationId
    ) throws SQLException {
        StoredAssignmentTurnInReceipt header;
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT request_fingerprint, state, player_uuid, expected_guild_id,
                       eligibility_at, completion_date,
                       assignment_count, streak_max_days, streak_bonus_percent, occurred_at,
                       prepared_at, applying_at, debited_at, committed_at, recovering_at,
                       settled_at, cancelled_at
                FROM assignment_turn_in_receipts
                WHERE operation_id = ?
                """)) {
            statement.setString(1, operationId.toString());
            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) {
                    return null;
                }
                try {
                    header = new StoredAssignmentTurnInReceipt(
                            resultSet.getString("request_fingerprint"),
                            AssignmentTurnInReceipt.State.valueOf(resultSet.getString("state")),
                            UUID.fromString(resultSet.getString("player_uuid")),
                            resultSet.getString("expected_guild_id"),
                            Instant.parse(resultSet.getString("eligibility_at")),
                            LocalDate.parse(resultSet.getString("completion_date")),
                            resultSet.getInt("assignment_count"),
                            resultSet.getInt("streak_max_days"),
                            resultSet.getDouble("streak_bonus_percent"),
                            Instant.parse(resultSet.getString("occurred_at")),
                            Instant.parse(resultSet.getString("prepared_at")),
                            instantOrNull(resultSet.getString("applying_at")),
                            instantOrNull(resultSet.getString("debited_at")),
                            instantOrNull(resultSet.getString("committed_at")),
                            instantOrNull(resultSet.getString("recovering_at")),
                            instantOrNull(resultSet.getString("settled_at")),
                            instantOrNull(resultSet.getString("cancelled_at"))
                    );
                } catch (IllegalArgumentException ex) {
                    throw new SQLException("Invalid assignment turn-in receipt header", ex);
                }
            }
        }

        List<AssignmentTurnInMutation.AssignmentExpectation> expectations = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT assignment_id, expected_progress, expected_turned_in, row_fingerprint
                FROM assignment_turn_in_receipt_expectations
                WHERE operation_id = ?
                ORDER BY assignment_index
                """)) {
            statement.setString(1, operationId.toString());
            try (ResultSet resultSet = statement.executeQuery()) {
                while (resultSet.next()) {
                    expectations.add(new AssignmentTurnInMutation.AssignmentExpectation(
                            resultSet.getLong("assignment_id"),
                            resultSet.getInt("expected_progress"),
                            resultSet.getInt("expected_turned_in") != 0,
                            resultSet.getString("row_fingerprint")
                    ));
                }
            }
        }

        List<AssignmentTurnInMutation.DeliveryProgress> deliveries = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT delivery_index, assignment_id, expected_progress, new_progress
                FROM assignment_turn_in_receipt_deliveries
                WHERE operation_id = ?
                ORDER BY delivery_index
                """)) {
            statement.setString(1, operationId.toString());
            try (ResultSet resultSet = statement.executeQuery()) {
                while (resultSet.next()) {
                    int deliveryIndex = resultSet.getInt("delivery_index");
                    deliveries.add(new AssignmentTurnInMutation.DeliveryProgress(
                            resultSet.getLong("assignment_id"),
                            resultSet.getInt("expected_progress"),
                            resultSet.getInt("new_progress"),
                            assignmentTurnInItems(
                                    connection,
                                    "assignment_turn_in_receipt_delivery_items",
                                    operationId,
                                    deliveryIndex
                            )
                    ));
                }
            }
        }

        List<Integer> bonuses = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT xp
                FROM assignment_turn_in_receipt_completion_bonuses
                WHERE operation_id = ?
                ORDER BY bonus_index
                """)) {
            statement.setString(1, operationId.toString());
            try (ResultSet resultSet = statement.executeQuery()) {
                while (resultSet.next()) {
                    bonuses.add(resultSet.getInt("xp"));
                }
            }
        }

        Map<Integer, Integer> thresholds = new TreeMap<>();
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT level, xp
                FROM assignment_turn_in_receipt_level_thresholds
                WHERE operation_id = ?
                ORDER BY level
                """)) {
            statement.setString(1, operationId.toString());
            try (ResultSet resultSet = statement.executeQuery()) {
                while (resultSet.next()) {
                    thresholds.put(resultSet.getInt("level"), resultSet.getInt("xp"));
                }
            }
        }
        List<AssignmentItemAmount> stock = assignmentTurnInItems(
                connection, "assignment_turn_in_receipt_stock", operationId, null);

        try {
            AssignmentTurnInMutation mutation = new AssignmentTurnInMutation(
                    operationId,
                    header.playerUuid(),
                    header.expectedGuildId(),
                    header.eligibilityAt(),
                    header.completionDate(),
                    expectations,
                    deliveries,
                    stock,
                    header.assignmentCount(),
                    bonuses,
                    header.streakMaxDays(),
                    header.streakBonusPercent(),
                    thresholds,
                    header.occurredAt()
            );
            if (!Objects.equals(
                    header.requestFingerprint(),
                    assignmentTurnInFingerprint(mutation)
            )) {
                throw new SQLException("Assignment turn-in receipt payload fingerprint does not match its header");
            }
            return new AssignmentTurnInReceipt(
                    operationId,
                    header.state(),
                    mutation,
                    mutation.exactDebit(),
                    header.preparedAt(),
                    header.applyingAt(),
                    header.debitedAt(),
                    header.committedAt(),
                    header.recoveringAt(),
                    header.settledAt(),
                    header.cancelledAt()
            );
        } catch (IllegalArgumentException ex) {
            throw new SQLException("Invalid assignment turn-in receipt payload", ex);
        }
    }

    private List<AssignmentItemAmount> assignmentTurnInItems(
            Connection connection,
            String table,
            UUID operationId,
            Integer deliveryIndex
    ) throws SQLException {
        if (!table.equals("assignment_turn_in_receipt_delivery_items")
                && !table.equals("assignment_turn_in_receipt_stock")) {
            throw new IllegalArgumentException("unsupported assignment turn-in item table");
        }
        String sql = deliveryIndex == null
                ? "SELECT material, potion_type, amount FROM " + table
                    + " WHERE operation_id = ? ORDER BY item_index"
                : "SELECT material, potion_type, amount FROM " + table
                    + " WHERE operation_id = ? AND delivery_index = ? ORDER BY item_index";
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, operationId.toString());
            if (deliveryIndex != null) {
                statement.setInt(2, deliveryIndex);
            }
            try (ResultSet resultSet = statement.executeQuery()) {
                List<AssignmentItemAmount> items = new ArrayList<>();
                while (resultSet.next()) {
                    String potionType = resultSet.getString("potion_type");
                    try {
                        items.add(new AssignmentItemAmount(
                                Material.valueOf(resultSet.getString("material")),
                                potionType == null ? null : PotionType.valueOf(potionType),
                                resultSet.getInt("amount")
                        ));
                    } catch (IllegalArgumentException ex) {
                        throw new SQLException("Invalid assignment turn-in item payload", ex);
                    }
                }
                return List.copyOf(items);
            }
        }
    }

    private List<AssignmentTurnInReceipt> unsettledAssignmentTurnInReceipts(
            Connection connection,
            UUID playerUuid
    ) throws SQLException {
        List<UUID> operationIds = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT operation_id
                FROM assignment_turn_in_receipts
                WHERE player_uuid = ?
                  AND state IN ('PREPARED', 'APPLYING', 'DEBITED', 'COMMITTED', 'RECOVERING')
                ORDER BY CASE WHEN state = 'COMMITTED' THEN 1 ELSE 0 END,
                         prepared_at, operation_id
                """)) {
            statement.setString(1, playerUuid.toString());
            try (ResultSet resultSet = statement.executeQuery()) {
                while (resultSet.next()) {
                    operationIds.add(UUID.fromString(resultSet.getString("operation_id")));
                }
            }
        }
        List<AssignmentTurnInReceipt> receipts = new ArrayList<>(operationIds.size());
        for (UUID operationId : operationIds) {
            receipts.add(assignmentTurnInReceipt(connection, operationId));
        }
        return List.copyOf(receipts);
    }

    private AssignmentTurnInReceipt unsettledAssignmentTurnInReceipt(
            Connection connection,
            UUID playerUuid
    ) throws SQLException {
        UUID operationId;
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT operation_id
                FROM assignment_turn_in_receipts
                WHERE player_uuid = ?
                  AND state IN ('PREPARED', 'APPLYING', 'DEBITED', 'RECOVERING')
                ORDER BY prepared_at, operation_id
                LIMIT 1
                """)) {
            statement.setString(1, playerUuid.toString());
            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) {
                    return null;
                }
                operationId = UUID.fromString(resultSet.getString("operation_id"));
            }
        }
        return assignmentTurnInReceipt(connection, operationId);
    }

    private AssignmentTurnInReceipt requireAssignmentTurnInReceipt(
            Connection connection,
            UUID operationId
    ) throws SQLException {
        AssignmentTurnInReceipt receipt = assignmentTurnInReceipt(connection, operationId);
        if (receipt == null) {
            throw new IllegalArgumentException("assignment turn-in receipt does not exist: " + operationId);
        }
        return receipt;
    }

    private void requireNoActiveAssignmentTurnInReceipt(
            Connection connection,
            UUID playerUuid
    ) throws SQLException {
        if (unsettledAssignmentTurnInReceipt(connection, playerUuid) != null) {
            throw new SQLException("Active assignment turn-in receipt reserves player " + playerUuid);
        }
        if (activePaidMembershipReceipt(connection, playerUuid) != null) {
            throw new SQLException("Active paid membership receipt reserves player " + playerUuid);
        }
        requireNoActiveAtomicBenefitReceipt(connection, playerUuid);
        requireNoActiveKitPackageUnpackReceipt(connection, playerUuid);
    }

    private void requireNoActiveAssignmentTurnInReceipt(
            Connection connection,
            List<Long> assignmentIds
    ) throws SQLException {
        Set<UUID> playerUuids = new LinkedHashSet<>();
        for (Long assignmentId : assignmentIds) {
            UUID playerUuid = assignmentPlayerUuid(connection, assignmentId);
            if (playerUuid != null) {
                playerUuids.add(playerUuid);
            }
        }
        for (UUID playerUuid : playerUuids) {
            requireNoActiveAssignmentTurnInReceipt(connection, playerUuid);
        }
    }

    private UUID assignmentPlayerUuid(Connection connection, long assignmentId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT player_uuid FROM assignments WHERE id = ?")) {
            statement.setLong(1, assignmentId);
            try (ResultSet resultSet = statement.executeQuery()) {
                return resultSet.next()
                        ? UUID.fromString(resultSet.getString("player_uuid"))
                        : null;
            }
        }
    }

    private String assignmentTurnInFingerprint(Connection connection, UUID operationId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT request_fingerprint
                FROM assignment_turn_in_receipts
                WHERE operation_id = ?
                """)) {
            statement.setString(1, operationId.toString());
            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) {
                    throw new SQLException("Assignment turn-in receipt fingerprint is missing");
                }
                return resultSet.getString("request_fingerprint");
            }
        }
    }

    private AssignmentTurnInReceipt transitionAssignmentTurnInReceipt(
            UUID operationId,
            Instant transitionAt,
            AssignmentTurnInReceipt.State expectedState,
            AssignmentTurnInReceipt.State nextState,
            String timestampColumn,
            AssignmentTurnInCheckpoint afterWrite,
            AssignmentTurnInCheckpoint beforeCommit,
            AssignmentTurnInCheckpoint afterCommit,
            String operation
    ) {
        Objects.requireNonNull(operationId, "operationId");
        Objects.requireNonNull(transitionAt, "transitionAt");
        try (Connection connection = connection()) {
            connection.setAutoCommit(false);
            boolean committed = false;
            try {
                AssignmentTurnInReceipt receipt = requireAssignmentTurnInReceipt(connection, operationId);
                if (receipt.state() == AssignmentTurnInReceipt.State.CANCELLED
                        && nextState != AssignmentTurnInReceipt.State.CANCELLED) {
                    throw new IllegalStateException("cancelled assignment turn-in receipt cannot advance");
                }
                if ((nextState == AssignmentTurnInReceipt.State.CANCELLED
                        || nextState == AssignmentTurnInReceipt.State.SETTLED)
                        && receipt.state() != expectedState
                        && receipt.state() != nextState) {
                    throw new IllegalStateException(
                            "assignment turn-in receipt changed before its terminal transition");
                }
                if (receipt.state() == expectedState) {
                    updateAssignmentTurnInReceiptState(
                            connection, operationId, expectedState, nextState, timestampColumn, transitionAt);
                    injectAssignmentTurnInFault(afterWrite);
                    receipt = assignmentTurnInReceipt(connection, operationId);
                }
                injectAssignmentTurnInFault(beforeCommit);
                connection.commit();
                committed = true;
                injectAssignmentTurnInFault(afterCommit);
                return receipt;
            } catch (SQLException | RuntimeException ex) {
                rollbackUnlessCommitted(connection, committed, ex);
                throw ex;
            } finally {
                connection.setAutoCommit(true);
            }
        } catch (SQLException ex) {
            throw new StorageException("Could not " + operation, ex);
        }
    }

    private void updateAssignmentTurnInReceiptState(
            Connection connection,
            UUID operationId,
            AssignmentTurnInReceipt.State expectedState,
            AssignmentTurnInReceipt.State nextState,
            String timestampColumn,
            Instant timestamp
    ) throws SQLException {
        Set<String> timestampColumns = Set.of(
                "applying_at", "debited_at", "committed_at", "settled_at", "cancelled_at", "recovering_at");
        if (!timestampColumns.contains(timestampColumn)) {
            throw new IllegalArgumentException("unsupported assignment receipt timestamp column");
        }
        try (PreparedStatement statement = connection.prepareStatement(
                "UPDATE assignment_turn_in_receipts SET state = ?, " + timestampColumn
                        + " = ? WHERE operation_id = ? AND state = ?")) {
            statement.setString(1, nextState.name());
            statement.setString(2, timestamp.toString());
            statement.setString(3, operationId.toString());
            statement.setString(4, expectedState.name());
            if (statement.executeUpdate() != 1) {
                throw new SQLException("Assignment turn-in receipt state changed during transition");
            }
        }
    }

    private AssignmentTurnInReceipt finishAssignmentTurnInRecovery(
            UUID operationId,
            Instant debitedAt,
            boolean abort
    ) {
        Objects.requireNonNull(operationId, "operationId");
        try (Connection connection = connection()) {
            connection.setAutoCommit(false);
            boolean committed = false;
            try {
                AssignmentTurnInReceipt receipt = requireAssignmentTurnInReceipt(connection, operationId);
                if (receipt.state() == AssignmentTurnInReceipt.State.RECOVERING) {
                    AssignmentTurnInReceipt.State resumeState = receipt.committedAt() == null
                            ? AssignmentTurnInReceipt.State.DEBITED
                            : AssignmentTurnInReceipt.State.COMMITTED;
                    String sql = abort
                            ? "UPDATE assignment_turn_in_receipts SET state = ?, recovering_at = NULL "
                                + "WHERE operation_id = ? AND state = 'RECOVERING'"
                            : "UPDATE assignment_turn_in_receipts SET state = ?, debited_at = ?, recovering_at = NULL "
                                + "WHERE operation_id = ? AND state = 'RECOVERING'";
                    try (PreparedStatement statement = connection.prepareStatement(sql)) {
                        statement.setString(1, resumeState.name());
                        int operationParameter;
                        if (abort) {
                            operationParameter = 2;
                        } else {
                            Objects.requireNonNull(debitedAt, "debitedAt");
                            statement.setString(2, debitedAt.toString());
                            operationParameter = 3;
                        }
                        statement.setString(operationParameter, operationId.toString());
                        if (statement.executeUpdate() != 1) {
                            throw new SQLException("Assignment recovery state changed during transition");
                        }
                    }
                    injectAssignmentTurnInFault(abort
                            ? AssignmentTurnInCheckpoint.AFTER_RECOVERY_ABORT_STATE_WRITE
                            : AssignmentTurnInCheckpoint.AFTER_RECOVERY_DEBIT_STATE_WRITE);
                    receipt = assignmentTurnInReceipt(connection, operationId);
                } else if (receipt.state() != AssignmentTurnInReceipt.State.DEBITED
                        && receipt.state() != AssignmentTurnInReceipt.State.COMMITTED) {
                    throw new IllegalStateException("assignment receipt is not inside a recovery boundary");
                }
                injectAssignmentTurnInFault(abort
                        ? AssignmentTurnInCheckpoint.BEFORE_RECOVERY_ABORT_COMMIT
                        : AssignmentTurnInCheckpoint.BEFORE_RECOVERY_DEBIT_COMMIT);
                connection.commit();
                committed = true;
                injectAssignmentTurnInFault(abort
                        ? AssignmentTurnInCheckpoint.AFTER_RECOVERY_ABORT_COMMIT
                        : AssignmentTurnInCheckpoint.AFTER_RECOVERY_DEBIT_COMMIT);
                return receipt;
            } catch (SQLException | RuntimeException ex) {
                rollbackUnlessCommitted(connection, committed, ex);
                throw ex;
            } finally {
                connection.setAutoCommit(true);
            }
        } catch (SQLException ex) {
            throw new StorageException(abort
                    ? "Could not abort assignment turn-in recovery debit"
                    : "Could not complete assignment turn-in recovery debit", ex);
        }
    }

    private String assignmentTurnInFingerprint(AssignmentTurnInMutation mutation) {
        StringBuilder canonical = new StringBuilder();
        appendFingerprintSegment(canonical, "assignment-turn-in-v1");
        appendFingerprintSegment(canonical, mutation.playerUuid().toString());
        appendFingerprintSegment(canonical, mutation.expectedGuildId());
        appendFingerprintSegment(canonical, mutation.eligibilityAt().toString());
        appendFingerprintSegment(canonical, mutation.completionDate().toString());
        appendFingerprintSegment(canonical, mutation.occurredAt().toString());
        appendFingerprintSegment(canonical, Integer.toString(mutation.assignmentCount()));
        appendFingerprintSegment(canonical, Integer.toString(mutation.streakMaxDays()));
        appendFingerprintSegment(canonical, Double.toHexString(mutation.streakBonusPercentPerDay()));
        appendFingerprintSegment(canonical, "expectations");
        appendFingerprintSegment(canonical, Integer.toString(mutation.expectedAssignments().size()));
        for (AssignmentTurnInMutation.AssignmentExpectation expectation : mutation.expectedAssignments()) {
            appendFingerprintSegment(canonical, Long.toString(expectation.assignmentId()));
            appendFingerprintSegment(canonical, Integer.toString(expectation.progress()));
            appendFingerprintSegment(canonical, Boolean.toString(expectation.turnedIn()));
            appendFingerprintSegment(canonical, expectation.rowFingerprint());
        }
        appendFingerprintSegment(canonical, "deliveries");
        appendFingerprintSegment(canonical, Integer.toString(mutation.deliveryProgress().size()));
        for (AssignmentTurnInMutation.DeliveryProgress delivery : mutation.deliveryProgress()) {
            appendFingerprintSegment(canonical, Long.toString(delivery.assignmentId()));
            appendFingerprintSegment(canonical, Integer.toString(delivery.expectedProgress()));
            appendFingerprintSegment(canonical, Integer.toString(delivery.newProgress()));
            appendAssignmentTurnInItems(canonical, delivery.debit());
        }
        appendFingerprintSegment(canonical, "stock");
        appendAssignmentTurnInItems(canonical, mutation.stockCredit());
        appendFingerprintSegment(canonical, "bonuses");
        appendFingerprintSegment(canonical, Integer.toString(mutation.completionBonusXp().size()));
        mutation.completionBonusXp().forEach(value -> appendFingerprintSegment(canonical, Integer.toString(value)));
        appendFingerprintSegment(canonical, "thresholds");
        mutation.levelThresholds().entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .forEach(entry -> {
                    appendFingerprintSegment(canonical, Integer.toString(entry.getKey()));
                    appendFingerprintSegment(canonical, Integer.toString(entry.getValue()));
                });
        return fingerprint(canonical);
    }

    private void appendAssignmentTurnInItems(
            StringBuilder canonical,
            List<AssignmentItemAmount> items
    ) {
        appendFingerprintSegment(canonical, Integer.toString(items.size()));
        for (AssignmentItemAmount item : items) {
            appendFingerprintSegment(canonical, item.material().name());
            appendFingerprintSegment(canonical, item.potionType() == null ? null : item.potionType().name());
            appendFingerprintSegment(canonical, Integer.toString(item.amount()));
        }
    }

    private String playerStateMutationFingerprint(PlayerStateMutation mutation) {
        StringBuilder canonical = new StringBuilder();
        appendFingerprintSegment(canonical, "player-state-v1");
        appendFingerprintSegment(canonical, mutation.operationId().toString());
        appendFingerprintSegment(canonical, mutation.action().name());
        appendFingerprintSegment(canonical, mutation.playerUuid().toString());
        appendFingerprintSegment(canonical, mutation.playerName());
        appendFingerprintSegment(canonical, mutation.expectedGuildId());
        appendFingerprintSegment(canonical, Integer.toString(mutation.expectedXp()));
        appendFingerprintSegment(canonical, Integer.toString(mutation.expectedLevel()));
        appendFingerprintSegment(canonical, Integer.toString(mutation.targetXp()));
        appendFingerprintSegment(canonical, Integer.toString(mutation.targetLevel()));
        appendFingerprintSegment(canonical,
                mutation.assignmentIssuedAt() == null ? null : mutation.assignmentIssuedAt().toString());
        appendFingerprintSegment(canonical,
                mutation.assignmentExpiresAt() == null ? null : mutation.assignmentExpiresAt().toString());
        appendFingerprintSegment(canonical, mutation.occurredAt().toString());
        List<String> tasks = mutation.assignments().stream()
                .map(this::canonicalTask)
                .sorted()
                .toList();
        appendFingerprintSegment(canonical, Integer.toString(tasks.size()));
        tasks.forEach(task -> appendFingerprintSegment(canonical, task));
        return fingerprint(canonical);
    }

    private String assignmentProgressMutationFingerprint(AssignmentProgressMutation mutation) {
        StringBuilder canonical = new StringBuilder();
        appendFingerprintSegment(canonical, "assignment-progress-v1");
        appendFingerprintSegment(canonical, mutation.operationId().toString());
        appendFingerprintSegment(canonical, mutation.playerUuid().toString());
        appendFingerprintSegment(canonical, mutation.expectedGuildId());
        appendFingerprintSegment(canonical, mutation.occurredAt().toString());
        appendFingerprintSegment(canonical, Integer.toString(mutation.updates().size()));
        for (AssignmentProgressMutation.Update update : mutation.updates()) {
            appendFingerprintSegment(canonical, Long.toString(update.assignmentId()));
            appendFingerprintSegment(canonical, Integer.toString(update.expectedProgress()));
            appendFingerprintSegment(canonical, Integer.toString(update.newProgress()));
            appendFingerprintSegment(canonical, update.rowFingerprint());
        }
        return fingerprint(canonical);
    }

    private List<ActiveAssignment> normalizedAssignmentSnapshot(
            List<ActiveAssignment> assignments
    ) {
        Objects.requireNonNull(assignments, "expectedAssignments");
        return assignments.stream()
                .map(assignment -> Objects.requireNonNull(
                        assignment, "expected Assignment snapshot"))
                .sorted((left, right) -> Long.compare(left.id(), right.id()))
                .toList();
    }

    private String trustedShopStockMutationFingerprint(
            TrustedShopStockMutation mutation,
            List<ItemAmount> materials,
            List<PotionStockEntry> potions
    ) {
        StringBuilder canonical = new StringBuilder();
        appendFingerprintSegment(canonical, "trusted-shop-stock-v1");
        appendFingerprintSegment(canonical, mutation.operationId().toString());
        appendFingerprintSegment(canonical, mutation.callerFingerprint());
        appendFingerprintSegment(canonical, mutation.action().name());
        appendFingerprintSegment(canonical, mutation.guildId());
        appendFingerprintSegment(canonical, "materials");
        appendFingerprintSegment(canonical, Integer.toString(materials.size()));
        for (ItemAmount item : materials) {
            appendFingerprintSegment(canonical, item.material().name());
            appendFingerprintSegment(canonical, Integer.toString(item.amount()));
        }
        appendFingerprintSegment(canonical, "potions");
        appendFingerprintSegment(canonical, Integer.toString(potions.size()));
        for (PotionStockEntry potion : potions) {
            appendFingerprintSegment(canonical, potion.material().name());
            appendFingerprintSegment(canonical, potion.potionType().name());
            appendFingerprintSegment(canonical, Integer.toString(potion.amount()));
        }
        return fingerprint(canonical);
    }

    private String requireCallerIntentFingerprint(String callerIntentFingerprint) {
        Objects.requireNonNull(callerIntentFingerprint, "callerIntentFingerprint");
        if (callerIntentFingerprint.isBlank()) {
            throw new IllegalArgumentException("callerIntentFingerprint cannot be blank");
        }
        return callerIntentFingerprint;
    }

    private boolean callerOperationMatches(
            boolean storedCallerRetained,
            String storedCallerIntentFingerprint,
            String suppliedCallerIntentFingerprint
    ) {
        return storedCallerRetained
                && Objects.equals(storedCallerIntentFingerprint, suppliedCallerIntentFingerprint);
    }

    private boolean operationReplayMatches(
            String storedRequestFingerprint,
            boolean storedCallerRetained,
            String storedCallerIntentFingerprint,
            String suppliedRequestFingerprint,
            String suppliedCallerIntentFingerprint
    ) {
        if (suppliedCallerIntentFingerprint != null) {
            return callerOperationMatches(
                    storedCallerRetained,
                    storedCallerIntentFingerprint,
                    suppliedCallerIntentFingerprint
            );
        }
        return !storedCallerRetained
                && Objects.equals(storedRequestFingerprint, suppliedRequestFingerprint);
    }

    private MembershipMutationResult replayedMembershipResult(
            UUID operationId,
            StoredMembershipOperation existing
    ) throws SQLException {
        if (!existing.assignmentsRecorded() || !existing.auxiliaryRecorded()) {
            throw new SQLException(
                    "Membership operation lacks a complete historical result snapshot: "
                            + operationId);
        }
        if (existing.playerState() != null && existing.assignmentStreak() == null) {
            throw new SQLException(
                    "Membership operation lacks its historical streak snapshot: "
                            + operationId);
        }
        return new MembershipMutationResult(
                existing.outcome() == MembershipMutationResult.Outcome.APPLIED
                        ? MembershipMutationResult.Outcome.REPLAYED
                        : existing.outcome(),
                existing.playerState(),
                existing.assignments(),
                existing.kitCooldowns(),
                existing.assignmentStreak()
        );
    }

    private PlayerStateMutationResult replayedPlayerStateResult(
            StoredPlayerStateOperation existing
    ) {
        return new PlayerStateMutationResult(
                existing.outcome() == PlayerStateMutationResult.Outcome.APPLIED
                        ? PlayerStateMutationResult.Outcome.REPLAYED
                        : existing.outcome(),
                existing.playerState(),
                existing.assignments()
        );
    }

    private AssignmentProgressMutationResult replayedAssignmentProgressResult(
            StoredAssignmentProgressOperation existing
    ) {
        return new AssignmentProgressMutationResult(
                existing.outcome() == AssignmentProgressMutationResult.Outcome.APPLIED
                        ? AssignmentProgressMutationResult.Outcome.REPLAYED
                        : existing.outcome(),
                existing.assignments()
        );
    }

    private boolean operationIdClaimedOutsideMembership(
            Connection connection,
            UUID operationId
    ) throws SQLException {
        return operationExists(connection, "paid_membership_receipts", operationId)
                || operationExists(connection, "assignment_turn_in_operations", operationId)
                || operationExists(connection, "assignment_turn_in_receipts", operationId)
                || operationExists(connection, "atomic_benefit_receipts", operationId)
                || operationExists(connection, "kit_package_unpack_receipts", operationId)
                || operationExists(connection, "player_state_operations", operationId)
                || operationExists(connection, "assignment_progress_operations", operationId)
                || operationExists(connection, "trusted_shop_stock_operations", operationId);
    }

    private boolean operationIdClaimedOutsidePlayerState(
            Connection connection,
            UUID operationId
    ) throws SQLException {
        return operationExists(connection, "membership_operations", operationId)
                || operationExists(connection, "paid_membership_receipts", operationId)
                || operationExists(connection, "assignment_turn_in_operations", operationId)
                || operationExists(connection, "assignment_turn_in_receipts", operationId)
                || operationExists(connection, "atomic_benefit_receipts", operationId)
                || operationExists(connection, "kit_package_unpack_receipts", operationId)
                || operationExists(connection, "assignment_progress_operations", operationId)
                || operationExists(connection, "trusted_shop_stock_operations", operationId);
    }

    private boolean operationIdClaimedOutsideAssignmentProgress(
            Connection connection,
            UUID operationId
    ) throws SQLException {
        return operationExists(connection, "membership_operations", operationId)
                || operationExists(connection, "paid_membership_receipts", operationId)
                || operationExists(connection, "assignment_turn_in_operations", operationId)
                || operationExists(connection, "assignment_turn_in_receipts", operationId)
                || operationExists(connection, "atomic_benefit_receipts", operationId)
                || operationExists(connection, "kit_package_unpack_receipts", operationId)
                || operationExists(connection, "player_state_operations", operationId)
                || operationExists(connection, "trusted_shop_stock_operations", operationId);
    }

    private boolean operationIdClaimedOutsideTrustedShopStock(
            Connection connection,
            UUID operationId
    ) throws SQLException {
        return operationExists(connection, "membership_operations", operationId)
                || operationExists(connection, "paid_membership_receipts", operationId)
                || operationExists(connection, "assignment_turn_in_operations", operationId)
                || operationExists(connection, "assignment_turn_in_receipts", operationId)
                || operationExists(connection, "atomic_benefit_receipts", operationId)
                || operationExists(connection, "kit_package_unpack_receipts", operationId)
                || operationExists(connection, "player_state_operations", operationId)
                || operationExists(connection, "assignment_progress_operations", operationId);
    }

    private boolean operationExists(Connection connection, String table, UUID operationId) throws SQLException {
        Set<String> operationTables = Set.of(
                "membership_operations",
                "paid_membership_receipts",
                "assignment_turn_in_operations",
                "assignment_turn_in_receipts",
                "atomic_benefit_receipts",
                "kit_package_unpack_receipts",
                "player_state_operations",
                "assignment_progress_operations",
                "trusted_shop_stock_operations"
        );
        if (!operationTables.contains(table)) {
            throw new IllegalArgumentException("unsupported operation table");
        }
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT 1 FROM " + table + " WHERE operation_id = ?")) {
            statement.setString(1, operationId.toString());
            try (ResultSet resultSet = statement.executeQuery()) {
                return resultSet.next();
            }
        }
    }

    private void pruneTrustedOperationHistory(
            Connection connection,
            String operationTable,
            String snapshotTable,
            UUID playerUuid,
            UUID currentOperationId,
            int retention
    ) throws SQLException {
        Map<String, String> supportedTables = Map.of(
                "player_state_operations", "player_state_operation_assignments",
                "assignment_progress_operations", "assignment_progress_operation_assignments"
        );
        if (!Objects.equals(supportedTables.get(operationTable), snapshotTable)) {
            throw new IllegalArgumentException("unsupported trusted operation history table");
        }
        if (retention < 1) {
            throw new IllegalArgumentException("retention must be positive");
        }
        String staleOperations = """
                SELECT operation_id
                FROM %s
                WHERE player_uuid = ? AND operation_id <> ? AND caller_retained = 0
                ORDER BY created_at DESC, operation_id DESC
                LIMIT -1 OFFSET ?
                """.formatted(operationTable);
        try (PreparedStatement statement = connection.prepareStatement(
                "DELETE FROM " + snapshotTable
                        + " WHERE operation_id IN (" + staleOperations + ")")) {
            statement.setString(1, playerUuid.toString());
            statement.setString(2, currentOperationId.toString());
            statement.setInt(3, retention - 1);
            statement.executeUpdate();
        }
        try (PreparedStatement statement = connection.prepareStatement(
                "DELETE FROM " + operationTable
                        + " WHERE operation_id IN (" + staleOperations + ")")) {
            statement.setString(1, playerUuid.toString());
            statement.setString(2, currentOperationId.toString());
            statement.setInt(3, retention - 1);
            statement.executeUpdate();
        }
    }

    private boolean playerHasActiveMutationReceipt(Connection connection, UUID playerUuid) throws SQLException {
        return reservingRecovery(connection, playerUuid).isPresent();
    }

    private Optional<PlayerRecovery> reservingRecovery(Connection connection, UUID playerUuid) throws SQLException {
        if (activePaidMembershipReceipt(connection, playerUuid) != null) {
            return Optional.of(PlayerRecovery.PAID_MEMBERSHIP);
        }
        if (unsettledAssignmentTurnInReceipt(connection, playerUuid) != null) {
            return Optional.of(PlayerRecovery.ASSIGNMENT_DELIVERY);
        }
        if (activeAtomicBenefitReceipt(connection, playerUuid) != null) {
            return Optional.of(PlayerRecovery.KIT_BOOST_OR_SHOP);
        }
        return activeKitPackageUnpackReceipt(connection, playerUuid) != null
                ? Optional.of(PlayerRecovery.KIT_PACKAGE)
                : Optional.empty();
    }

    /**
     * Assignment progress changes only SQLite-owned Assignment rows. Once a
     * Kit-package receipt is APPLIED, its exact inventory hand-off has already
     * completed and merely awaits fresh-join durability proof, so independent
     * progress may commit while every other player mutation remains reserved.
     */
    private boolean playerHasAssignmentProgressBlockingReceipt(
            Connection connection,
            UUID playerUuid
    ) throws SQLException {
        if (activePaidMembershipReceipt(connection, playerUuid) != null
                || unsettledAssignmentTurnInReceipt(connection, playerUuid) != null
                || activeAtomicBenefitReceipt(connection, playerUuid) != null) {
            return true;
        }
        KitPackageUnpackReceipt packageReceipt =
                activeKitPackageUnpackReceipt(connection, playerUuid);
        return packageReceipt != null
                && packageReceipt.state() != KitPackageUnpackReceipt.State.APPLIED;
    }

    private boolean hasUnsettledAssignmentTurnInReceipt(
            Connection connection,
            UUID playerUuid
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT 1
                FROM assignment_turn_in_receipts
                WHERE player_uuid = ? AND state NOT IN ('SETTLED', 'CANCELLED')
                LIMIT 1
                """)) {
            statement.setString(1, playerUuid.toString());
            try (ResultSet resultSet = statement.executeQuery()) {
                return resultSet.next();
            }
        }
    }

    private boolean hasUnsettledAtomicBenefitReceipt(
            Connection connection,
            UUID playerUuid
    ) throws SQLException {
        return unsettledAtomicBenefitReceipt(connection, playerUuid) != null;
    }

    private boolean playerStateMutationPreconditionMatches(
            PlayerStateMutation mutation,
            PlayerGuildState current
    ) {
        return current != null
                && current.playerUuid().equals(mutation.playerUuid())
                && Objects.equals(current.guildId(), mutation.expectedGuildId())
                && current.xp() == mutation.expectedXp()
                && current.level() == mutation.expectedLevel();
    }

    private void applyPlayerStateMutation(
            Connection connection,
            PlayerStateMutation mutation
    ) throws SQLException {
        switch (mutation.action()) {
            case SET_PROGRESS -> {
                applyPlayerProgressWrite(connection, mutation);
                injectTrustedMutationFault(TrustedMutationCheckpoint.PLAYER_STATE_AFTER_PLAYER_WRITE);
            }
            case RESET_PROGRESS -> {
                applyPlayerProgressWrite(connection, mutation);
                injectTrustedMutationFault(TrustedMutationCheckpoint.PLAYER_STATE_AFTER_PLAYER_WRITE);
                deleteAssignments(connection, mutation.playerUuid());
                injectTrustedMutationFault(TrustedMutationCheckpoint.PLAYER_STATE_AFTER_ASSIGNMENT_DELETE);
                try (PreparedStatement statement = connection.prepareStatement("""
                        DELETE FROM kit_cooldowns
                        WHERE player_uuid = ? AND guild_id = ?
                        """)) {
                    statement.setString(1, mutation.playerUuid().toString());
                    statement.setString(2, mutation.expectedGuildId());
                    statement.executeUpdate();
                }
                injectTrustedMutationFault(TrustedMutationCheckpoint.PLAYER_STATE_AFTER_KIT_COOLDOWN_CLEAR);
                deleteAssignmentStreaks(connection, mutation.playerUuid());
                injectTrustedMutationFault(TrustedMutationCheckpoint.PLAYER_STATE_AFTER_STREAK_CLEAR);
            }
            case REPLACE_ASSIGNMENTS, CLEAR_ASSIGNMENTS -> {
                deleteAssignments(connection, mutation.playerUuid());
                injectTrustedMutationFault(TrustedMutationCheckpoint.PLAYER_STATE_AFTER_ASSIGNMENT_DELETE);
                if (mutation.action() == PlayerStateMutation.Action.REPLACE_ASSIGNMENTS) {
                    insertAssignments(
                            connection,
                            mutation.playerUuid(),
                            mutation.expectedGuildId(),
                            mutation.assignments(),
                            mutation.assignmentIssuedAt(),
                            mutation.assignmentExpiresAt()
                    );
                }
                injectTrustedMutationFault(TrustedMutationCheckpoint.PLAYER_STATE_AFTER_ASSIGNMENT_INSERT);
            }
        }
    }

    private void applyPlayerProgressWrite(
            Connection connection,
            PlayerStateMutation mutation
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                UPDATE players
                SET player_name = ?, guild_xp = ?, level = ?, updated_at = ?
                WHERE player_uuid = ? AND guild_id = ? AND guild_xp = ? AND level = ?
                """)) {
            statement.setString(1, mutation.playerName());
            statement.setInt(2, mutation.targetXp());
            statement.setInt(3, mutation.targetLevel());
            statement.setString(4, mutation.occurredAt().toString());
            statement.setString(5, mutation.playerUuid().toString());
            statement.setString(6, mutation.expectedGuildId());
            statement.setInt(7, mutation.expectedXp());
            statement.setInt(8, mutation.expectedLevel());
            if (statement.executeUpdate() != 1) {
                throw new SQLException("Player progression precondition changed during mutation");
            }
        }
    }

    private boolean assignmentProgressMutationPreconditionMatches(
            Connection connection,
            AssignmentProgressMutation mutation
    ) throws SQLException {
        PlayerGuildState player = findPlayer(connection, mutation.playerUuid());
        if (player == null || !Objects.equals(player.guildId(), mutation.expectedGuildId())) {
            return false;
        }
        Map<Long, ActiveAssignment> current = assignments(connection, mutation.playerUuid()).stream()
                .collect(Collectors.toMap(ActiveAssignment::id, assignment -> assignment));
        for (AssignmentProgressMutation.Update update : mutation.updates()) {
            ActiveAssignment assignment = current.get(update.assignmentId());
            if (assignment == null
                    || !assignmentOwnedBy(
                            connection,
                            assignment.id(),
                            mutation.playerUuid(),
                            mutation.expectedGuildId()
                    )
                    || assignment.progress() != update.expectedProgress()
                    || assignment.turnedIn()
                    || assignment.expired(mutation.occurredAt())
                    || update.newProgress() > assignment.goal()
                    || !new AssignmentTurnInMutation.AssignmentExpectation(assignment)
                            .rowFingerprint().equals(update.rowFingerprint())) {
                return false;
            }
        }
        return true;
    }

    private boolean assignmentOwnedBy(
            Connection connection,
            long assignmentId,
            UUID playerUuid,
            String guildId
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT 1
                FROM assignments
                WHERE id = ? AND player_uuid = ? AND guild_id = ?
                """)) {
            statement.setLong(1, assignmentId);
            statement.setString(2, playerUuid.toString());
            statement.setString(3, guildId);
            try (ResultSet resultSet = statement.executeQuery()) {
                return resultSet.next();
            }
        }
    }

    private void applyAssignmentProgressMutation(
            Connection connection,
            AssignmentProgressMutation mutation
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                UPDATE assignments
                SET progress = ?
                WHERE id = ? AND player_uuid = ? AND guild_id = ?
                  AND progress = ? AND turned_in = 0
                """)) {
            for (AssignmentProgressMutation.Update update : mutation.updates()) {
                statement.setInt(1, update.newProgress());
                statement.setLong(2, update.assignmentId());
                statement.setString(3, mutation.playerUuid().toString());
                statement.setString(4, mutation.expectedGuildId());
                statement.setInt(5, update.expectedProgress());
                if (statement.executeUpdate() != 1) {
                    throw new SQLException("Assignment progress precondition changed during mutation");
                }
                injectTrustedMutationFault(
                        TrustedMutationCheckpoint.ASSIGNMENT_PROGRESS_AFTER_ROW_WRITE);
            }
        }
    }

    private void claimPlayerStateOperation(
            Connection connection,
            PlayerStateMutation mutation,
            String fingerprint,
            String callerIntentFingerprint
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO player_state_operations(
                    operation_id, player_uuid, request_fingerprint, caller_intent_fingerprint,
                    caller_retained, action, outcome, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, 'PENDING', ?)
                """)) {
            statement.setString(1, mutation.operationId().toString());
            statement.setString(2, mutation.playerUuid().toString());
            statement.setString(3, fingerprint);
            if (callerIntentFingerprint == null) {
                statement.setNull(4, Types.VARCHAR);
            } else {
                statement.setString(4, callerIntentFingerprint);
            }
            statement.setInt(5, callerIntentFingerprint == null ? 0 : 1);
            statement.setString(6, mutation.action().name());
            statement.setString(7, mutation.occurredAt().toString());
            statement.executeUpdate();
        }
    }

    private void finishPlayerStateOperation(
            Connection connection,
            UUID operationId,
            PlayerStateMutationResult.Outcome outcome,
            PlayerGuildState playerState,
            List<ActiveAssignment> assignments
    ) throws SQLException {
        if (outcome != PlayerStateMutationResult.Outcome.APPLIED
                && outcome != PlayerStateMutationResult.Outcome.PRECONDITION_FAILED) {
            throw new IllegalArgumentException("unsupported stored player-state outcome");
        }
        try (PreparedStatement statement = connection.prepareStatement("""
                UPDATE player_state_operations
                SET outcome = ?, result_player_name = ?, result_guild_id = ?,
                    result_guild_xp = ?, result_level = ?, result_joined_at = ?,
                    result_updated_at = ?, result_last_switch_at = ?
                WHERE operation_id = ? AND outcome = 'PENDING'
                """)) {
            statement.setString(1, outcome.name());
            bindPlayerStateResult(statement, 2, playerState);
            statement.setString(9, operationId.toString());
            if (statement.executeUpdate() != 1) {
                throw new SQLException("Player-state operation claim disappeared before completion");
            }
        }
        insertOperationAssignmentSnapshots(
                connection,
                "player_state_operation_assignments",
                operationId,
                assignments
        );
    }

    private void bindPlayerStateResult(
            PreparedStatement statement,
            int firstParameter,
            PlayerGuildState playerState
    ) throws SQLException {
        if (playerState == null) {
            for (int parameter = firstParameter; parameter < firstParameter + 7; parameter++) {
                statement.setNull(parameter, parameter == firstParameter + 2
                        || parameter == firstParameter + 3 ? Types.INTEGER : Types.VARCHAR);
            }
            return;
        }
        statement.setString(firstParameter, playerState.playerName());
        if (playerState.guildId() == null) {
            statement.setNull(firstParameter + 1, Types.VARCHAR);
        } else {
            statement.setString(firstParameter + 1, playerState.guildId());
        }
        statement.setInt(firstParameter + 2, playerState.xp());
        statement.setInt(firstParameter + 3, playerState.level());
        if (playerState.joinedAt() == null) {
            statement.setNull(firstParameter + 4, Types.VARCHAR);
        } else {
            statement.setString(firstParameter + 4, playerState.joinedAt().toString());
        }
        statement.setString(firstParameter + 5, playerState.updatedAt().toString());
        if (playerState.lastSwitchAt() == null) {
            statement.setNull(firstParameter + 6, Types.VARCHAR);
        } else {
            statement.setString(firstParameter + 6, playerState.lastSwitchAt().toString());
        }
    }

    private StoredPlayerStateOperation playerStateOperation(
            Connection connection,
            UUID operationId
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT player_uuid, request_fingerprint, outcome, result_player_name,
                       result_guild_id, result_guild_xp, result_level, result_joined_at,
                       result_updated_at, result_last_switch_at, caller_intent_fingerprint,
                       caller_retained
                FROM player_state_operations
                WHERE operation_id = ?
                """)) {
            statement.setString(1, operationId.toString());
            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) {
                    return null;
                }
                PlayerStateMutationResult.Outcome outcome;
                try {
                    outcome = PlayerStateMutationResult.Outcome.valueOf(resultSet.getString("outcome"));
                } catch (IllegalArgumentException ex) {
                    throw new SQLException("Invalid stored player-state outcome", ex);
                }
                String playerName = resultSet.getString("result_player_name");
                PlayerGuildState playerState = playerName == null ? null : new PlayerGuildState(
                        UUID.fromString(resultSet.getString("player_uuid")),
                        playerName,
                        resultSet.getString("result_guild_id"),
                        resultSet.getInt("result_guild_xp"),
                        resultSet.getInt("result_level"),
                        instantOrNull(resultSet.getString("result_joined_at")),
                        Instant.parse(resultSet.getString("result_updated_at")),
                        instantOrNull(resultSet.getString("result_last_switch_at"))
                );
                return new StoredPlayerStateOperation(
                        resultSet.getString("request_fingerprint"),
                        resultSet.getString("caller_intent_fingerprint"),
                        resultSet.getInt("caller_retained") == 1,
                        outcome,
                        playerState,
                        operationAssignmentSnapshots(
                                connection,
                                "player_state_operation_assignments",
                                operationId
                        )
                );
            }
        }
    }

    private PlayerStateMutationResult currentPlayerStateMutationResult(
            Connection connection,
            UUID playerUuid,
            PlayerStateMutationResult.Outcome outcome
    ) throws SQLException {
        return new PlayerStateMutationResult(
                outcome,
                findPlayer(connection, playerUuid),
                assignments(connection, playerUuid)
        );
    }

    private void claimAssignmentProgressOperation(
            Connection connection,
            AssignmentProgressMutation mutation,
            String fingerprint,
            String callerIntentFingerprint
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO assignment_progress_operations(
                    operation_id, player_uuid, request_fingerprint, caller_intent_fingerprint,
                    caller_retained, outcome, created_at
                ) VALUES (?, ?, ?, ?, ?, 'PENDING', ?)
                """)) {
            statement.setString(1, mutation.operationId().toString());
            statement.setString(2, mutation.playerUuid().toString());
            statement.setString(3, fingerprint);
            if (callerIntentFingerprint == null) {
                statement.setNull(4, Types.VARCHAR);
            } else {
                statement.setString(4, callerIntentFingerprint);
            }
            statement.setInt(5, callerIntentFingerprint == null ? 0 : 1);
            statement.setString(6, mutation.occurredAt().toString());
            statement.executeUpdate();
        }
    }

    private void claimAssignmentProgressCallerNoop(
            Connection connection,
            UUID operationId,
            UUID playerUuid,
            String callerIntentFingerprint,
            Instant occurredAt
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO assignment_progress_operations(
                    operation_id, player_uuid, request_fingerprint, caller_intent_fingerprint,
                    caller_retained, outcome, created_at
                ) VALUES (?, ?, ?, ?, 1, 'PENDING', ?)
                """)) {
            statement.setString(1, operationId.toString());
            statement.setString(2, playerUuid.toString());
            statement.setString(3, "caller-noop:" + callerIntentFingerprint);
            statement.setString(4, callerIntentFingerprint);
            statement.setString(5, occurredAt.toString());
            statement.executeUpdate();
        }
    }

    private void finishAssignmentProgressOperation(
            Connection connection,
            UUID operationId,
            AssignmentProgressMutationResult.Outcome outcome,
            List<ActiveAssignment> assignments
    ) throws SQLException {
        if (outcome != AssignmentProgressMutationResult.Outcome.APPLIED
                && outcome != AssignmentProgressMutationResult.Outcome.PRECONDITION_FAILED) {
            throw new IllegalArgumentException("unsupported stored Assignment progress outcome");
        }
        try (PreparedStatement statement = connection.prepareStatement("""
                UPDATE assignment_progress_operations
                SET outcome = ?
                WHERE operation_id = ? AND outcome = 'PENDING'
                """)) {
            statement.setString(1, outcome.name());
            statement.setString(2, operationId.toString());
            if (statement.executeUpdate() != 1) {
                throw new SQLException("Assignment progress operation claim disappeared before completion");
            }
        }
        insertOperationAssignmentSnapshots(
                connection,
                "assignment_progress_operation_assignments",
                operationId,
                assignments
        );
    }

    private StoredAssignmentProgressOperation assignmentProgressOperation(
            Connection connection,
            UUID operationId
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT request_fingerprint, caller_intent_fingerprint, caller_retained, outcome
                FROM assignment_progress_operations
                WHERE operation_id = ?
                """)) {
            statement.setString(1, operationId.toString());
            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) {
                    return null;
                }
                AssignmentProgressMutationResult.Outcome outcome;
                try {
                    outcome = AssignmentProgressMutationResult.Outcome.valueOf(
                            resultSet.getString("outcome"));
                } catch (IllegalArgumentException ex) {
                    throw new SQLException("Invalid stored Assignment progress outcome", ex);
                }
                return new StoredAssignmentProgressOperation(
                        resultSet.getString("request_fingerprint"),
                        resultSet.getString("caller_intent_fingerprint"),
                        resultSet.getInt("caller_retained") == 1,
                        outcome,
                        operationAssignmentSnapshots(
                                connection,
                                "assignment_progress_operation_assignments",
                                operationId
                        )
                );
            }
        }
    }

    private void insertOperationAssignmentSnapshots(
            Connection connection,
            String table,
            UUID operationId,
            List<ActiveAssignment> assignments
    ) throws SQLException {
        requireOperationAssignmentTable(table);
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO %s(
                    operation_id, assignment_index, assignment_id, task_id, task_type,
                    description, goal, progress, xp, materials, entities, biomes,
                    enchantments, potions, issued_at, expires_at, turned_in
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """.formatted(table))) {
            for (int index = 0; index < assignments.size(); index++) {
                ActiveAssignment assignment = assignments.get(index);
                statement.setString(1, operationId.toString());
                statement.setInt(2, index);
                statement.setLong(3, assignment.id());
                statement.setString(4, assignment.taskId());
                statement.setString(5, assignment.type().name());
                statement.setString(6, assignment.description());
                statement.setInt(7, assignment.goal());
                statement.setInt(8, assignment.progress());
                statement.setInt(9, assignment.xp());
                statement.setString(10, joinMaterials(assignment.materials()));
                statement.setString(11, joinEntities(assignment.entities()));
                statement.setString(12, joinBiomes(assignment.biomes()));
                statement.setString(13, joinEnchantments(assignment.enchantments()));
                statement.setString(14, joinPotions(assignment.potions()));
                statement.setString(15, assignment.issuedAt().toString());
                statement.setString(16, assignment.expiresAt().toString());
                statement.setInt(17, assignment.turnedIn() ? 1 : 0);
                statement.addBatch();
            }
            statement.executeBatch();
        }
    }

    private List<ActiveAssignment> operationAssignmentSnapshots(
            Connection connection,
            String table,
            UUID operationId
    ) throws SQLException {
        requireOperationAssignmentTable(table);
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT assignment_id AS id, task_id, task_type, description, goal, progress,
                       xp, materials, entities, biomes, enchantments, potions, issued_at,
                       expires_at, turned_in
                FROM %s
                WHERE operation_id = ?
                ORDER BY assignment_index
                """.formatted(table))) {
            statement.setString(1, operationId.toString());
            try (ResultSet resultSet = statement.executeQuery()) {
                List<ActiveAssignment> assignments = new ArrayList<>();
                while (resultSet.next()) {
                    assignments.add(activeAssignment(resultSet));
                }
                return List.copyOf(assignments);
            }
        }
    }

    private void requireOperationAssignmentTable(String table) {
        if (!table.equals("membership_operation_assignments")
                && !table.equals("assignment_turn_in_operation_assignments")
                && !table.equals("player_state_operation_assignments")
                && !table.equals("assignment_progress_operation_assignments")) {
            throw new IllegalArgumentException("unsupported operation Assignment snapshot table");
        }
    }

    private ActiveAssignment activeAssignment(ResultSet resultSet) throws SQLException {
        try {
            return new ActiveAssignment(
                    resultSet.getLong("id"),
                    resultSet.getString("task_id"),
                    TaskType.valueOf(resultSet.getString("task_type")),
                    resultSet.getString("description"),
                    resultSet.getInt("goal"),
                    resultSet.getInt("progress"),
                    resultSet.getInt("xp"),
                    materials(resultSet.getString("materials")),
                    entities(resultSet.getString("entities")),
                    biomes(resultSet.getString("biomes")),
                    enchantments(resultSet.getString("enchantments")),
                    potions(resultSet.getString("potions")),
                    Instant.parse(resultSet.getString("issued_at")),
                    Instant.parse(resultSet.getString("expires_at")),
                    resultSet.getInt("turned_in") == 1
            );
        } catch (IllegalArgumentException ex) {
            throw new SQLException("Invalid stored Assignment snapshot", ex);
        }
    }

    private AtomicBenefitReceiptPrepareResult prepareAtomicBenefitReceipt(AtomicBenefitRequest request) {
        return prepareAtomicBenefitReceipt(request, null);
    }

    private AtomicBenefitReceiptPrepareResult prepareAtomicBenefitReceipt(
            AtomicBenefitRequest request,
            Integer expectedShopStock
    ) {
        validateAtomicBenefitRequest(request);
        String fingerprint = atomicBenefitFingerprint(request);
        try (Connection connection = connection()) {
            connection.setAutoCommit(false);
            boolean committed = false;
            try {
                AtomicBenefitReceipt existing = atomicBenefitReceipt(connection, request.operationId());
                AtomicBenefitReceiptPrepareResult result;
                if (existing != null) {
                    result = new AtomicBenefitReceiptPrepareResult(
                            existing.requestFingerprint().equals(fingerprint)
                                    ? AtomicBenefitReceiptPrepareResult.Outcome.REPLAYED
                                    : AtomicBenefitReceiptPrepareResult.Outcome.OPERATION_ID_CONFLICT,
                            existing
                    );
                } else if (atomicBenefitOperationIdCollides(connection, request.operationId())) {
                    result = new AtomicBenefitReceiptPrepareResult(
                            AtomicBenefitReceiptPrepareResult.Outcome.OPERATION_ID_CONFLICT,
                            null
                    );
                } else {
                    AtomicBenefitReceipt active = activeAtomicBenefitReceipt(
                            connection, request.playerUuid());
                    if (active != null
                            || unsettledPaidMembershipReceipt(
                                    connection, request.playerUuid()) != null
                            || hasUnsettledAssignmentTurnInReceipt(
                                    connection, request.playerUuid())
                            || activeKitPackageUnpackReceipt(
                                    connection, request.playerUuid()) != null) {
                        result = new AtomicBenefitReceiptPrepareResult(
                                AtomicBenefitReceiptPrepareResult.Outcome.PLAYER_HAS_ACTIVE,
                                active
                        );
                    } else if (!atomicBenefitPreparePreconditionMatches(
                            connection, request, expectedShopStock)) {
                        result = new AtomicBenefitReceiptPrepareResult(
                                request.kind() == AtomicBenefitReceipt.Kind.SHOP_MATERIAL_PURCHASE
                                                || request.kind() == AtomicBenefitReceipt.Kind.SHOP_POTION_PURCHASE
                                        ? AtomicBenefitReceiptPrepareResult.Outcome.OUT_OF_STOCK
                                        : AtomicBenefitReceiptPrepareResult.Outcome.PRECONDITION_FAILED,
                                null
                        );
                    } else {
                        long playerSequence = nextAtomicBenefitSequence(connection, request.playerUuid());
                        insertAtomicBenefitReceipt(connection, request, playerSequence, fingerprint);
                        injectAtomicBenefitFault(AtomicBenefitCheckpoint.AFTER_PREPARE_HEADER);
                        if (request.kind() == AtomicBenefitReceipt.Kind.SHOP_MATERIAL_PURCHASE
                                || request.kind() == AtomicBenefitReceipt.Kind.SHOP_POTION_PURCHASE) {
                            reserveAtomicBenefitShopStock(connection, request);
                            injectAtomicBenefitFault(AtomicBenefitCheckpoint.AFTER_SHOP_STOCK_RESERVATION);
                        }
                        result = new AtomicBenefitReceiptPrepareResult(
                                AtomicBenefitReceiptPrepareResult.Outcome.PREPARED,
                                requireAtomicBenefitReceipt(connection, request.operationId())
                        );
                    }
                }
                injectAtomicBenefitFault(AtomicBenefitCheckpoint.BEFORE_PREPARE_COMMIT);
                connection.commit();
                committed = true;
                injectAtomicBenefitFault(AtomicBenefitCheckpoint.AFTER_PREPARE_COMMIT);
                return result;
            } catch (SQLException | RuntimeException ex) {
                rollbackUnlessCommitted(connection, committed, ex);
                throw ex;
            } finally {
                connection.setAutoCommit(true);
            }
        } catch (SQLException ex) {
            throw new StorageException("Could not prepare atomic benefit receipt", ex);
        }
    }

    private void validateAtomicBenefitRequest(AtomicBenefitRequest request) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(request.operationId(), "operationId");
        Objects.requireNonNull(request.kind(), "kind");
        Objects.requireNonNull(request.playerUuid(), "playerUuid");
        requireText(request.guildId(), "guildId");
        requireText(request.subject(), "subject");
        if (request.variant() != null) {
            requireText(request.variant(), "variant");
        }
        Objects.requireNonNull(request.payload(), "payload");
        Objects.requireNonNull(request.preparedAt(), "preparedAt");
        if (request.payload().length == 0) {
            throw new IllegalArgumentException("payload must not be empty");
        }
        if (request.requiredLevel() < 0 || request.kitCooldownSeconds() < 0L
                || request.boostMaxUses() < 0 || request.shopQuantity() < 0
                || request.shopPrice() < 0) {
            throw new IllegalArgumentException("atomic benefit numeric preconditions must not be negative");
        }
        switch (request.kind()) {
            case KIT_CLAIM -> {
                if (request.boostDate() != null || request.boostMaxUses() != 0
                        || request.shopQuantity() != 0 || request.shopPrice() != 0
                        || request.shopCurrency() != null || request.variant() != null) {
                    throw new IllegalArgumentException("invalid Kit receipt fields");
                }
            }
            case BOOST_USE -> {
                if (request.boostDate() == null || request.boostMaxUses() <= 0
                        || request.kitCooldownSeconds() != 0L || request.shopQuantity() != 0
                        || request.shopPrice() != 0 || request.shopCurrency() != null
                        || request.variant() != null) {
                    throw new IllegalArgumentException("invalid Boost receipt fields");
                }
            }
            case SHOP_MATERIAL_PURCHASE -> {
                validateAtomicBenefitShopRequest(request);
                if (request.variant() != null) {
                    throw new IllegalArgumentException("material Shop receipts cannot carry a variant");
                }
            }
            case SHOP_POTION_PURCHASE -> {
                validateAtomicBenefitShopRequest(request);
                requireText(request.variant(), "variant");
            }
        }
    }

    private void validateAtomicBenefitShopRequest(AtomicBenefitRequest request) {
        if (request.requiredLevel() != 0 || request.kitCooldownSeconds() != 0L
                || request.boostDate() != null || request.boostMaxUses() != 0
                || request.shopQuantity() <= 0 || request.shopPrice() <= 0
                || request.shopCurrency() == null) {
            throw new IllegalArgumentException("invalid Shop receipt fields");
        }
        requireText(request.shopCurrency(), "shopCurrency");
    }

    private void insertKitPackageUnpackReceipt(
            Connection connection,
            UUID operationId,
            UUID playerUuid,
            String requestFingerprint,
            byte[] originalSnapshot,
            byte[] plannedSnapshot,
            Instant preparedAt
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO kit_package_unpack_receipts(
                    operation_id, player_uuid, state, request_fingerprint,
                    original_snapshot, planned_snapshot, prepared_at
                ) VALUES (?, ?, 'PREPARED', ?, ?, ?, ?)
                """)) {
            statement.setString(1, operationId.toString());
            statement.setString(2, playerUuid.toString());
            statement.setString(3, requestFingerprint);
            statement.setBytes(4, originalSnapshot);
            statement.setBytes(5, plannedSnapshot);
            statement.setString(6, preparedAt.toString());
            if (statement.executeUpdate() != 1) {
                throw new SQLException("Could not insert Kit-package unpack receipt");
            }
        }
    }

    private KitPackageUnpackReceipt kitPackageUnpackReceipt(
            Connection connection,
            UUID operationId
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT operation_id, player_uuid, state, request_fingerprint,
                       original_snapshot, planned_snapshot, prepared_at,
                       applied_at, settled_at, cancelled_at
                FROM kit_package_unpack_receipts
                WHERE operation_id = ?
                """)) {
            statement.setString(1, operationId.toString());
            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) {
                    return null;
                }
                try {
                    KitPackageUnpackReceipt receipt = new KitPackageUnpackReceipt(
                            UUID.fromString(resultSet.getString("operation_id")),
                            UUID.fromString(resultSet.getString("player_uuid")),
                            KitPackageUnpackReceipt.State.valueOf(resultSet.getString("state")),
                            resultSet.getString("request_fingerprint"),
                            resultSet.getBytes("original_snapshot"),
                            resultSet.getBytes("planned_snapshot"),
                            Instant.parse(resultSet.getString("prepared_at")),
                            instantOrNull(resultSet.getString("applied_at")),
                            instantOrNull(resultSet.getString("settled_at")),
                            instantOrNull(resultSet.getString("cancelled_at"))
                    );
                    String expectedFingerprint = kitPackageUnpackReceiptFingerprint(
                            receipt.operationId(),
                            receipt.playerId(),
                            receipt.originalSnapshot(),
                            receipt.plannedSnapshot()
                    );
                    if (!receipt.requestFingerprint().equals(expectedFingerprint)) {
                        throw new SQLException(
                                "Kit-package unpack receipt fingerprint does not match its snapshots");
                    }
                    return receipt;
                } catch (IllegalArgumentException | NullPointerException ex) {
                    throw new SQLException("Invalid Kit-package unpack receipt", ex);
                }
            }
        }
    }

    private KitPackageUnpackReceipt requireKitPackageUnpackReceipt(
            Connection connection,
            UUID operationId
    ) throws SQLException {
        KitPackageUnpackReceipt receipt = kitPackageUnpackReceipt(connection, operationId);
        if (receipt == null) {
            throw new IllegalArgumentException(
                    "Kit-package unpack receipt does not exist: " + operationId);
        }
        return receipt;
    }

    private KitPackageUnpackReceipt activeKitPackageUnpackReceipt(
            Connection connection,
            UUID playerUuid
    ) throws SQLException {
        UUID operationId;
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT operation_id
                FROM kit_package_unpack_receipts
                WHERE player_uuid = ? AND state IN ('PREPARED', 'APPLIED')
                ORDER BY prepared_at, operation_id
                LIMIT 1
                """)) {
            statement.setString(1, playerUuid.toString());
            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) {
                    return null;
                }
                operationId = UUID.fromString(resultSet.getString("operation_id"));
            }
        }
        return kitPackageUnpackReceipt(connection, operationId);
    }

    private KitPackageUnpackReceipt transitionKitPackageUnpackReceipt(
            UUID operationId,
            KitPackageUnpackReceipt.State expectedState,
            KitPackageUnpackReceipt.State nextState,
            String timestampColumn,
            Instant transitionAt,
            KitPackageUnpackReceiptCheckpoint afterWrite,
            KitPackageUnpackReceiptCheckpoint beforeCommit,
            KitPackageUnpackReceiptCheckpoint afterCommit,
            String operationDescription
    ) {
        Objects.requireNonNull(operationId, "operationId");
        Objects.requireNonNull(transitionAt, "transitionAt");
        try (Connection connection = connection()) {
            connection.setAutoCommit(false);
            boolean committed = false;
            try {
                KitPackageUnpackReceipt receipt = requireKitPackageUnpackReceipt(
                        connection, operationId);
                if (receipt.state() == expectedState) {
                    updateKitPackageUnpackReceiptState(
                            connection,
                            operationId,
                            expectedState,
                            nextState,
                            timestampColumn,
                            transitionAt
                    );
                    receipt = requireKitPackageUnpackReceipt(connection, operationId);
                    if (receipt.terminal()) {
                        pruneKitPackageUnpackTerminalReceipts(
                                connection, receipt.playerId(), receipt.operationId());
                    }
                    injectKitPackageUnpackReceiptFault(afterWrite);
                } else if (!kitPackageUnpackTransitionAlreadyReached(receipt.state(), nextState)) {
                    throw new IllegalStateException(
                            "Kit-package unpack receipt cannot transition from "
                                    + receipt.state() + " to " + nextState);
                } else if (receipt.terminal()) {
                    pruneKitPackageUnpackTerminalReceipts(
                            connection, receipt.playerId(), receipt.operationId());
                }
                injectKitPackageUnpackReceiptFault(beforeCommit);
                connection.commit();
                committed = true;
                injectKitPackageUnpackReceiptFault(afterCommit);
                return receipt;
            } catch (SQLException | RuntimeException ex) {
                rollbackUnlessCommitted(connection, committed, ex);
                throw ex;
            } finally {
                connection.setAutoCommit(true);
            }
        } catch (SQLException ex) {
            throw new StorageException("Could not " + operationDescription, ex);
        }
    }

    private void pruneKitPackageUnpackTerminalReceipts(
            Connection connection,
            UUID playerUuid,
            UUID currentOperationId
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                DELETE FROM kit_package_unpack_receipts
                WHERE operation_id IN (
                    SELECT operation_id
                    FROM kit_package_unpack_receipts
                    WHERE player_uuid = ?
                      AND operation_id <> ?
                      AND state IN ('SETTLED', 'CANCELLED')
                    ORDER BY COALESCE(settled_at, cancelled_at, prepared_at) DESC,
                             prepared_at DESC,
                             operation_id DESC
                    LIMIT -1 OFFSET ?
                )
                """)) {
            statement.setString(1, playerUuid.toString());
            statement.setString(2, currentOperationId.toString());
            statement.setInt(3, KIT_PACKAGE_UNPACK_TERMINAL_RETENTION - 1);
            statement.executeUpdate();
        }
    }

    private void updateKitPackageUnpackReceiptState(
            Connection connection,
            UUID operationId,
            KitPackageUnpackReceipt.State expectedState,
            KitPackageUnpackReceipt.State nextState,
            String timestampColumn,
            Instant transitionAt
    ) throws SQLException {
        if (!Set.of("applied_at", "settled_at", "cancelled_at").contains(timestampColumn)) {
            throw new IllegalArgumentException("unsupported Kit-package receipt timestamp column");
        }
        try (PreparedStatement statement = connection.prepareStatement(
                "UPDATE kit_package_unpack_receipts SET state = ?, " + timestampColumn
                        + " = ? WHERE operation_id = ? AND state = ?")) {
            statement.setString(1, nextState.name());
            statement.setString(2, transitionAt.toString());
            statement.setString(3, operationId.toString());
            statement.setString(4, expectedState.name());
            if (statement.executeUpdate() != 1) {
                throw new SQLException("Kit-package unpack receipt state changed during transition");
            }
        }
    }

    private boolean kitPackageUnpackTransitionAlreadyReached(
            KitPackageUnpackReceipt.State current,
            KitPackageUnpackReceipt.State target
    ) {
        return switch (target) {
            case APPLIED -> current == KitPackageUnpackReceipt.State.APPLIED
                    || current == KitPackageUnpackReceipt.State.SETTLED;
            case SETTLED -> current == KitPackageUnpackReceipt.State.SETTLED;
            case CANCELLED -> current == KitPackageUnpackReceipt.State.CANCELLED;
            default -> current == target;
        };
    }

    private String kitPackageUnpackReceiptFingerprint(
            UUID operationId,
            UUID playerUuid,
            byte[] originalSnapshot,
            byte[] plannedSnapshot
    ) {
        StringBuilder canonical = new StringBuilder();
        appendFingerprintSegment(canonical, "kit-package-unpack-v1");
        appendFingerprintSegment(canonical, operationId.toString());
        appendFingerprintSegment(canonical, playerUuid.toString());
        appendFingerprintSegment(canonical, HexFormat.of().formatHex(originalSnapshot));
        appendFingerprintSegment(canonical, HexFormat.of().formatHex(plannedSnapshot));
        return fingerprint(canonical);
    }

    private boolean kitPackageUnpackOperationIdCollides(
            Connection connection,
            UUID operationId
    ) throws SQLException {
        return membershipOperation(connection, operationId) != null
                || paidMembershipReceipt(connection, operationId) != null
                || assignmentTurnInReceipt(connection, operationId) != null
                || assignmentTurnInOperation(connection, operationId) != null
                || atomicBenefitReceipt(connection, operationId) != null
                || operationExists(connection, "player_state_operations", operationId)
                || operationExists(connection, "assignment_progress_operations", operationId)
                || operationExists(connection, "trusted_shop_stock_operations", operationId);
    }

    private boolean atomicBenefitOperationIdCollides(Connection connection, UUID operationId) throws SQLException {
        return membershipOperation(connection, operationId) != null
                || paidMembershipReceipt(connection, operationId) != null
                || assignmentTurnInReceipt(connection, operationId) != null
                || assignmentTurnInOperation(connection, operationId) != null
                || kitPackageUnpackReceipt(connection, operationId) != null
                || operationExists(connection, "player_state_operations", operationId)
                || operationExists(connection, "assignment_progress_operations", operationId)
                || operationExists(connection, "trusted_shop_stock_operations", operationId);
    }

    private boolean atomicBenefitPreparePreconditionMatches(
            Connection connection,
            AtomicBenefitRequest request,
            Integer expectedShopStock
    ) throws SQLException {
        return switch (request.kind()) {
            case KIT_CLAIM -> atomicBenefitPlayerPreconditionMatches(connection, request)
                    && atomicBenefitKitCooldownReady(
                            connection,
                            request.playerUuid(),
                            request.guildId(),
                            request.subject(),
                            request.kitCooldownSeconds(),
                            request.preparedAt()
                    );
            case BOOST_USE -> atomicBenefitPlayerPreconditionMatches(connection, request)
                    && atomicBenefitBoostUses(
                            connection,
                            request.playerUuid(),
                            request.guildId(),
                            request.subject(),
                            request.boostDate()
                    ) < request.boostMaxUses();
            case SHOP_MATERIAL_PURCHASE -> {
                if (expectedShopStock == null) {
                    throw new IllegalArgumentException(
                            "Shop purchase preparation requires an exact stock quote");
                }
                int currentStock = atomicBenefitMaterialStock(
                        connection,
                        request.guildId(),
                        Material.valueOf(request.subject())
                );
                yield currentStock == expectedShopStock
                        && currentStock >= request.shopQuantity();
            }
            case SHOP_POTION_PURCHASE -> {
                if (expectedShopStock == null) {
                    throw new IllegalArgumentException(
                            "Shop purchase preparation requires an exact stock quote");
                }
                int currentStock = atomicBenefitPotionStock(
                        connection,
                        request.guildId(),
                        Material.valueOf(request.subject()),
                        PotionType.valueOf(request.variant())
                );
                yield currentStock == expectedShopStock
                        && currentStock >= request.shopQuantity();
            }
        };
    }

    private boolean atomicBenefitPlayerPreconditionMatches(
            Connection connection,
            AtomicBenefitRequest request
    ) throws SQLException {
        PlayerGuildState player = findPlayer(connection, request.playerUuid());
        return player != null
                && Objects.equals(player.guildId(), request.guildId())
                && player.level() >= request.requiredLevel();
    }

    private boolean atomicBenefitKitCooldownReady(
            Connection connection,
            UUID playerUuid,
            String guildId,
            String kitId,
            long cooldownSeconds,
            Instant at
    ) throws SQLException {
        Instant lastClaimed = atomicBenefitKitLastClaimed(connection, playerUuid, guildId, kitId);
        return lastClaimed == null || !at.isBefore(lastClaimed.plusSeconds(cooldownSeconds));
    }

    private Instant atomicBenefitKitLastClaimed(
            Connection connection,
            UUID playerUuid,
            String guildId,
            String kitId
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT last_claimed_at
                FROM kit_cooldowns
                WHERE player_uuid = ? AND guild_id = ? AND kit_id = ?
                """)) {
            statement.setString(1, playerUuid.toString());
            statement.setString(2, guildId);
            statement.setString(3, kitId);
            try (ResultSet resultSet = statement.executeQuery()) {
                return resultSet.next() ? Instant.parse(resultSet.getString("last_claimed_at")) : null;
            }
        }
    }

    private int atomicBenefitBoostUses(
            Connection connection,
            UUID playerUuid,
            String guildId,
            String boostKey,
            LocalDate useDate
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT uses
                FROM boost_uses
                WHERE player_uuid = ? AND guild_id = ? AND boost_key = ? AND use_date = ?
                """)) {
            statement.setString(1, playerUuid.toString());
            statement.setString(2, guildId);
            statement.setString(3, boostKey);
            statement.setString(4, useDate.toString());
            try (ResultSet resultSet = statement.executeQuery()) {
                return resultSet.next() ? resultSet.getInt("uses") : 0;
            }
        }
    }

    private int atomicBenefitMaterialStock(
            Connection connection,
            String guildId,
            Material material
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT amount FROM guild_stock WHERE guild_id = ? AND material = ?")) {
            statement.setString(1, guildId);
            statement.setString(2, material.name());
            try (ResultSet resultSet = statement.executeQuery()) {
                return resultSet.next() ? resultSet.getInt("amount") : 0;
            }
        }
    }

    private int atomicBenefitPotionStock(
            Connection connection,
            String guildId,
            Material material,
            PotionType potionType
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT amount
                FROM guild_potion_stock
                WHERE guild_id = ? AND material = ? AND potion_type = ?
                """)) {
            statement.setString(1, guildId);
            statement.setString(2, material.name());
            statement.setString(3, potionType.name());
            try (ResultSet resultSet = statement.executeQuery()) {
                return resultSet.next() ? resultSet.getInt("amount") : 0;
            }
        }
    }

    private long nextAtomicBenefitSequence(Connection connection, UUID playerUuid) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT COALESCE(MAX(player_sequence), 0) + 1 AS next_sequence
                FROM atomic_benefit_receipts
                WHERE player_uuid = ?
                """)) {
            statement.setString(1, playerUuid.toString());
            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) {
                    throw new SQLException("Could not allocate atomic benefit player sequence");
                }
                return resultSet.getLong("next_sequence");
            }
        }
    }

    private void insertAtomicBenefitReceipt(
            Connection connection,
            AtomicBenefitRequest request,
            long playerSequence,
            String fingerprint
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO atomic_benefit_receipts(
                    operation_id, player_sequence, kind, state, player_uuid, guild_id, subject,
                    variant, request_fingerprint, payload, required_level, kit_cooldown_seconds,
                    boost_date, boost_max_uses, shop_quantity, shop_price, shop_currency, prepared_at
                ) VALUES (?, ?, ?, 'PREPARED', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
            statement.setString(1, request.operationId().toString());
            statement.setLong(2, playerSequence);
            statement.setString(3, request.kind().name());
            statement.setString(4, request.playerUuid().toString());
            statement.setString(5, request.guildId());
            statement.setString(6, request.subject());
            if (request.variant() == null) {
                statement.setNull(7, Types.VARCHAR);
            } else {
                statement.setString(7, request.variant());
            }
            statement.setString(8, fingerprint);
            statement.setBytes(9, request.payload());
            statement.setInt(10, request.requiredLevel());
            statement.setLong(11, request.kitCooldownSeconds());
            if (request.boostDate() == null) {
                statement.setNull(12, Types.VARCHAR);
            } else {
                statement.setString(12, request.boostDate().toString());
            }
            statement.setInt(13, request.boostMaxUses());
            statement.setInt(14, request.shopQuantity());
            statement.setInt(15, request.shopPrice());
            if (request.shopCurrency() == null) {
                statement.setNull(16, Types.VARCHAR);
            } else {
                statement.setString(16, request.shopCurrency());
            }
            statement.setString(17, request.preparedAt().toString());
            statement.executeUpdate();
        }
    }

    private void reserveAtomicBenefitShopStock(
            Connection connection,
            AtomicBenefitRequest request
    ) throws SQLException {
        String sql;
        if (request.kind() == AtomicBenefitReceipt.Kind.SHOP_MATERIAL_PURCHASE) {
            sql = "UPDATE guild_stock SET amount = amount - ?, updated_at = ? "
                    + "WHERE guild_id = ? AND material = ? AND amount >= ?";
        } else if (request.kind() == AtomicBenefitReceipt.Kind.SHOP_POTION_PURCHASE) {
            sql = "UPDATE guild_potion_stock SET amount = amount - ?, updated_at = ? "
                    + "WHERE guild_id = ? AND material = ? AND potion_type = ? AND amount >= ?";
        } else {
            throw new IllegalArgumentException("Only Shop receipts reserve stock");
        }
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setInt(1, request.shopQuantity());
            statement.setString(2, request.preparedAt().toString());
            statement.setString(3, request.guildId());
            statement.setString(4, request.subject());
            int quantityParameter;
            if (request.kind() == AtomicBenefitReceipt.Kind.SHOP_POTION_PURCHASE) {
                statement.setString(5, request.variant());
                quantityParameter = 6;
            } else {
                quantityParameter = 5;
            }
            statement.setInt(quantityParameter, request.shopQuantity());
            if (statement.executeUpdate() != 1) {
                throw new SQLException("Shop stock changed while reserving an atomic purchase");
            }
        }
    }

    private String atomicBenefitFingerprint(AtomicBenefitRequest request) {
        StringBuilder canonical = new StringBuilder();
        appendFingerprintSegment(canonical, "atomic-benefit-v1");
        appendFingerprintSegment(canonical, request.operationId().toString());
        appendFingerprintSegment(canonical, request.kind().name());
        appendFingerprintSegment(canonical, request.playerUuid().toString());
        appendFingerprintSegment(canonical, request.guildId());
        appendFingerprintSegment(canonical, request.subject());
        appendFingerprintSegment(canonical, request.variant());
        appendFingerprintSegment(canonical, Integer.toString(request.requiredLevel()));
        appendFingerprintSegment(canonical, Long.toString(request.kitCooldownSeconds()));
        appendFingerprintSegment(canonical,
                request.boostDate() == null ? null : request.boostDate().toString());
        appendFingerprintSegment(canonical, Integer.toString(request.boostMaxUses()));
        appendFingerprintSegment(canonical, Integer.toString(request.shopQuantity()));
        appendFingerprintSegment(canonical, Integer.toString(request.shopPrice()));
        appendFingerprintSegment(canonical, request.shopCurrency());
        appendFingerprintSegment(canonical, HexFormat.of().formatHex(request.payload()));
        return fingerprint(canonical);
    }

    private AtomicBenefitReceipt atomicBenefitReceipt(Connection connection, UUID operationId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT operation_id, player_sequence, kind, state, player_uuid, guild_id, subject,
                       variant, request_fingerprint, payload, required_level, kit_cooldown_seconds,
                       boost_date, boost_max_uses, shop_quantity, shop_price, shop_currency,
                       result_count, player_data_ambiguous, prepared_at, applying_at, applied_at, committed_at,
                       recovering_at, settled_at, cancelled_at
                FROM atomic_benefit_receipts
                WHERE operation_id = ?
                """)) {
            statement.setString(1, operationId.toString());
            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) {
                    return null;
                }
                try {
                    byte[] payload = resultSet.getBytes("payload");
                    String boostDateValue = resultSet.getString("boost_date");
                    int resultCountValue = resultSet.getInt("result_count");
                    Integer resultCount = resultSet.wasNull() ? null : resultCountValue;
                    AtomicBenefitReceipt receipt = new AtomicBenefitReceipt(
                            UUID.fromString(resultSet.getString("operation_id")),
                            resultSet.getLong("player_sequence"),
                            AtomicBenefitReceipt.Kind.valueOf(resultSet.getString("kind")),
                            AtomicBenefitReceipt.State.valueOf(resultSet.getString("state")),
                            UUID.fromString(resultSet.getString("player_uuid")),
                            resultSet.getString("guild_id"),
                            resultSet.getString("subject"),
                            resultSet.getString("variant"),
                            resultSet.getString("request_fingerprint"),
                            payload,
                            resultSet.getInt("required_level"),
                            resultSet.getLong("kit_cooldown_seconds"),
                            boostDateValue == null ? null : LocalDate.parse(boostDateValue),
                            resultSet.getInt("boost_max_uses"),
                            resultSet.getInt("shop_quantity"),
                            resultSet.getInt("shop_price"),
                            resultSet.getString("shop_currency"),
                            resultCount,
                            resultSet.getInt("player_data_ambiguous") != 0,
                            Instant.parse(resultSet.getString("prepared_at")),
                            instantOrNull(resultSet.getString("applying_at")),
                            instantOrNull(resultSet.getString("applied_at")),
                            instantOrNull(resultSet.getString("committed_at")),
                            instantOrNull(resultSet.getString("recovering_at")),
                            instantOrNull(resultSet.getString("settled_at")),
                            instantOrNull(resultSet.getString("cancelled_at"))
                    );
                    AtomicBenefitRequest storedRequest = new AtomicBenefitRequest(
                            receipt.operationId(),
                            receipt.kind(),
                            receipt.playerId(),
                            receipt.guildId(),
                            receipt.subject(),
                            receipt.variant(),
                            receipt.payload(),
                            receipt.requiredLevel(),
                            receipt.kitCooldownSeconds(),
                            receipt.boostDate(),
                            receipt.boostMaxUses(),
                            receipt.shopQuantity(),
                            receipt.shopPrice(),
                            receipt.shopCurrency(),
                            receipt.preparedAt()
                    );
                    if (!receipt.requestFingerprint().equals(atomicBenefitFingerprint(storedRequest))) {
                        throw new SQLException("Atomic benefit receipt fingerprint does not match its payload");
                    }
                    return receipt;
                } catch (IllegalArgumentException | NullPointerException ex) {
                    throw new SQLException("Invalid atomic benefit receipt", ex);
                }
            }
        }
    }

    private AtomicBenefitReceipt requireAtomicBenefitReceipt(
            Connection connection,
            UUID operationId
    ) throws SQLException {
        AtomicBenefitReceipt receipt = atomicBenefitReceipt(connection, operationId);
        if (receipt == null) {
            throw new IllegalArgumentException("atomic benefit receipt does not exist: " + operationId);
        }
        return receipt;
    }

    private AtomicBenefitReceipt activeAtomicBenefitReceipt(
            Connection connection,
            UUID playerUuid
    ) throws SQLException {
        UUID operationId;
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT operation_id
                FROM atomic_benefit_receipts
                WHERE player_uuid = ?
                  AND (state IN ('PREPARED', 'APPLYING', 'APPLIED', 'RECOVERING')
                       OR (state = 'COMMITTED' AND player_data_ambiguous = 1))
                ORDER BY player_sequence
                LIMIT 1
                """)) {
            statement.setString(1, playerUuid.toString());
            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) {
                    return null;
                }
                operationId = UUID.fromString(resultSet.getString("operation_id"));
            }
        }
        return atomicBenefitReceipt(connection, operationId);
    }

    private AtomicBenefitReceipt unsettledAtomicBenefitReceipt(
            Connection connection,
            UUID playerUuid
    ) throws SQLException {
        UUID operationId;
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT operation_id
                FROM atomic_benefit_receipts
                WHERE player_uuid = ? AND state NOT IN ('SETTLED', 'CANCELLED')
                ORDER BY player_sequence
                LIMIT 1
                """)) {
            statement.setString(1, playerUuid.toString());
            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) {
                    return null;
                }
                operationId = UUID.fromString(resultSet.getString("operation_id"));
            }
        }
        return atomicBenefitReceipt(connection, operationId);
    }

    private List<AtomicBenefitReceipt> unsettledAtomicBenefitReceipts(
            Connection connection,
            UUID playerUuid
    ) throws SQLException {
        List<UUID> operationIds = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT operation_id
                FROM atomic_benefit_receipts
                WHERE player_uuid = ? AND state NOT IN ('SETTLED', 'CANCELLED')
                ORDER BY player_sequence
                """)) {
            statement.setString(1, playerUuid.toString());
            try (ResultSet resultSet = statement.executeQuery()) {
                while (resultSet.next()) {
                    operationIds.add(UUID.fromString(resultSet.getString("operation_id")));
                }
            }
        }
        List<AtomicBenefitReceipt> receipts = new ArrayList<>(operationIds.size());
        for (UUID operationId : operationIds) {
            AtomicBenefitReceipt receipt = atomicBenefitReceipt(connection, operationId);
            if (receipt == null) {
                throw new SQLException("Atomic benefit receipt disappeared while loading player history");
            }
            receipts.add(receipt);
        }
        return List.copyOf(receipts);
    }

    private AtomicBenefitReceipt transitionAtomicBenefitReceipt(
            UUID operationId,
            AtomicBenefitReceipt.State expectedState,
            AtomicBenefitReceipt.State nextState,
            String timestampColumn,
            Instant transitionAt,
            AtomicBenefitCheckpoint afterWrite,
            AtomicBenefitCheckpoint beforeCommit,
            AtomicBenefitCheckpoint afterCommit
    ) {
        Objects.requireNonNull(operationId, "operationId");
        Objects.requireNonNull(transitionAt, "transitionAt");
        try (Connection connection = connection()) {
            connection.setAutoCommit(false);
            boolean committed = false;
            try {
                AtomicBenefitReceipt receipt = requireAtomicBenefitReceipt(connection, operationId);
                if (nextState == AtomicBenefitReceipt.State.SETTLED
                        && receipt.playerDataAmbiguous()) {
                    throw new IllegalStateException(
                            "ambiguous player data cannot be settled");
                }
                if (receipt.state() == expectedState) {
                    updateAtomicBenefitReceiptState(
                            connection,
                            operationId,
                            expectedState,
                            nextState,
                            timestampColumn,
                            transitionAt
                    );
                    injectAtomicBenefitFault(afterWrite);
                    receipt = requireAtomicBenefitReceipt(connection, operationId);
                } else if (!atomicBenefitTransitionAlreadyReached(receipt.state(), nextState)) {
                    throw new IllegalStateException(
                            "atomic benefit receipt cannot transition from " + receipt.state() + " to " + nextState);
                }
                injectAtomicBenefitFault(beforeCommit);
                connection.commit();
                committed = true;
                injectAtomicBenefitFault(afterCommit);
                return receipt;
            } catch (SQLException | RuntimeException ex) {
                rollbackUnlessCommitted(connection, committed, ex);
                throw ex;
            } finally {
                connection.setAutoCommit(true);
            }
        } catch (SQLException ex) {
            throw new StorageException("Could not transition atomic benefit receipt", ex);
        }
    }

    private AtomicBenefitReceipt updateAtomicBenefitPlayerDataAmbiguity(
            UUID operationId,
            boolean ambiguous,
            AtomicBenefitCheckpoint afterWrite,
            AtomicBenefitCheckpoint beforeCommit,
            AtomicBenefitCheckpoint afterCommit
    ) {
        Objects.requireNonNull(operationId, "operationId");
        try (Connection connection = connection()) {
            connection.setAutoCommit(false);
            boolean committed = false;
            try {
                AtomicBenefitReceipt receipt = requireAtomicBenefitReceipt(connection, operationId);
                if (receipt.state() != AtomicBenefitReceipt.State.APPLIED
                        && receipt.state() != AtomicBenefitReceipt.State.COMMITTED) {
                    throw new IllegalStateException(
                            "Only applied or committed benefits can cross the player-data save boundary");
                }
                if (receipt.playerDataAmbiguous() != ambiguous) {
                    try (PreparedStatement statement = connection.prepareStatement("""
                            UPDATE atomic_benefit_receipts
                            SET player_data_ambiguous = ?
                            WHERE operation_id = ? AND player_data_ambiguous = ?
                            """)) {
                        statement.setInt(1, ambiguous ? 1 : 0);
                        statement.setString(2, operationId.toString());
                        statement.setInt(3, ambiguous ? 0 : 1);
                        if (statement.executeUpdate() != 1) {
                            throw new SQLException(
                                    "Atomic benefit player-data ambiguity changed during transition");
                        }
                    }
                    injectAtomicBenefitFault(afterWrite);
                    receipt = requireAtomicBenefitReceipt(connection, operationId);
                }
                injectAtomicBenefitFault(beforeCommit);
                connection.commit();
                committed = true;
                injectAtomicBenefitFault(afterCommit);
                return receipt;
            } catch (SQLException | RuntimeException ex) {
                rollbackUnlessCommitted(connection, committed, ex);
                throw ex;
            } finally {
                connection.setAutoCommit(true);
            }
        } catch (SQLException ex) {
            throw new StorageException(
                    ambiguous
                            ? "Could not mark atomic benefit player data ambiguous"
                            : "Could not confirm atomic benefit player data persisted",
                    ex
            );
        }
    }

    private boolean atomicBenefitTransitionAlreadyReached(
            AtomicBenefitReceipt.State current,
            AtomicBenefitReceipt.State target
    ) {
        return switch (target) {
            case APPLYING -> current == AtomicBenefitReceipt.State.APPLYING
                    || current == AtomicBenefitReceipt.State.APPLIED
                    || current == AtomicBenefitReceipt.State.COMMITTED
                    || current == AtomicBenefitReceipt.State.RECOVERING
                    || current == AtomicBenefitReceipt.State.SETTLED;
            case APPLIED -> current == AtomicBenefitReceipt.State.APPLIED
                    || current == AtomicBenefitReceipt.State.COMMITTED
                    || current == AtomicBenefitReceipt.State.RECOVERING
                    || current == AtomicBenefitReceipt.State.SETTLED;
            case SETTLED -> current == AtomicBenefitReceipt.State.SETTLED;
            default -> current == target;
        };
    }

    private void updateAtomicBenefitReceiptState(
            Connection connection,
            UUID operationId,
            AtomicBenefitReceipt.State expectedState,
            AtomicBenefitReceipt.State nextState,
            String timestampColumn,
            Instant timestamp
    ) throws SQLException {
        Set<String> timestampColumns = Set.of(
                "applying_at", "applied_at", "committed_at", "recovering_at", "settled_at", "cancelled_at");
        if (!timestampColumns.contains(timestampColumn)) {
            throw new IllegalArgumentException("unsupported atomic benefit timestamp column");
        }
        try (PreparedStatement statement = connection.prepareStatement(
                "UPDATE atomic_benefit_receipts SET state = ?, " + timestampColumn
                        + " = ? WHERE operation_id = ? AND state = ?")) {
            statement.setString(1, nextState.name());
            statement.setString(2, timestamp.toString());
            statement.setString(3, operationId.toString());
            statement.setString(4, expectedState.name());
            if (statement.executeUpdate() != 1) {
                throw new SQLException("Atomic benefit receipt state changed during transition");
            }
        }
    }

    private AtomicBenefitReceipt resumeAtomicBenefitRecovery(
            UUID operationId,
            Instant appliedAt,
            boolean abort
    ) {
        Objects.requireNonNull(operationId, "operationId");
        if (!abort) {
            Objects.requireNonNull(appliedAt, "appliedAt");
        }
        try (Connection connection = connection()) {
            connection.setAutoCommit(false);
            boolean committed = false;
            try {
                AtomicBenefitReceipt receipt = requireAtomicBenefitReceipt(connection, operationId);
                if (receipt.state() == AtomicBenefitReceipt.State.RECOVERING) {
                    AtomicBenefitReceipt.State resumedState = receipt.committedAt() == null
                            ? AtomicBenefitReceipt.State.APPLIED
                            : AtomicBenefitReceipt.State.COMMITTED;
                    boolean refreshAppliedAt = !abort
                            && resumedState == AtomicBenefitReceipt.State.APPLIED;
                    String sql = refreshAppliedAt
                            ? "UPDATE atomic_benefit_receipts "
                                    + "SET state = ?, applied_at = ?, recovering_at = NULL "
                                    + "WHERE operation_id = ? AND state = 'RECOVERING'"
                            : "UPDATE atomic_benefit_receipts "
                                    + "SET state = ?, recovering_at = NULL "
                                    + "WHERE operation_id = ? AND state = 'RECOVERING'";
                    try (PreparedStatement statement = connection.prepareStatement(sql)) {
                        statement.setString(1, resumedState.name());
                        int operationParameter;
                        if (refreshAppliedAt) {
                            statement.setString(2, appliedAt.toString());
                            operationParameter = 3;
                        } else {
                            operationParameter = 2;
                        }
                        statement.setString(operationParameter, operationId.toString());
                        if (statement.executeUpdate() != 1) {
                            throw new SQLException("Atomic benefit recovery state changed during transition");
                        }
                    }
                    injectAtomicBenefitFault(AtomicBenefitCheckpoint.AFTER_RECOVERY_RESUME_STATE_WRITE);
                    receipt = requireAtomicBenefitReceipt(connection, operationId);
                } else if (receipt.state() != AtomicBenefitReceipt.State.APPLIED
                        && receipt.state() != AtomicBenefitReceipt.State.COMMITTED
                        && receipt.state() != AtomicBenefitReceipt.State.SETTLED) {
                    throw new IllegalStateException("atomic benefit receipt is not inside a recovery boundary");
                }
                injectAtomicBenefitFault(AtomicBenefitCheckpoint.BEFORE_RECOVERY_RESUME_COMMIT);
                connection.commit();
                committed = true;
                injectAtomicBenefitFault(AtomicBenefitCheckpoint.AFTER_RECOVERY_RESUME_COMMIT);
                return receipt;
            } catch (SQLException | RuntimeException ex) {
                rollbackUnlessCommitted(connection, committed, ex);
                throw ex;
            } finally {
                connection.setAutoCommit(true);
            }
        } catch (SQLException ex) {
            throw new StorageException(abort
                    ? "Could not abort atomic benefit recovery"
                    : "Could not complete atomic benefit recovery", ex);
        }
    }

    private boolean atomicBenefitCommitPreconditionMatches(
            Connection connection,
            AtomicBenefitReceipt receipt,
            Instant committedAt
    ) throws SQLException {
        return switch (receipt.kind()) {
            case KIT_CLAIM -> atomicBenefitPlayerPreconditionMatches(connection, receipt)
                    && atomicBenefitKitCooldownReady(
                            connection,
                            receipt.playerId(),
                            receipt.guildId(),
                            receipt.subject(),
                            receipt.kitCooldownSeconds(),
                            committedAt
                    );
            case BOOST_USE -> atomicBenefitPlayerPreconditionMatches(connection, receipt)
                    && atomicBenefitBoostUses(
                            connection,
                            receipt.playerId(),
                            receipt.guildId(),
                            receipt.subject(),
                            receipt.boostDate()
                    ) < receipt.boostMaxUses();
            case SHOP_MATERIAL_PURCHASE, SHOP_POTION_PURCHASE -> true;
        };
    }

    private boolean atomicBenefitPlayerPreconditionMatches(
            Connection connection,
            AtomicBenefitReceipt receipt
    ) throws SQLException {
        PlayerGuildState player = findPlayer(connection, receipt.playerId());
        return player != null
                && Objects.equals(player.guildId(), receipt.guildId())
                && player.level() >= receipt.requiredLevel();
    }

    private int applyAtomicBenefitCommit(
            Connection connection,
            AtomicBenefitReceipt receipt,
            Instant committedAt
    ) throws SQLException {
        return switch (receipt.kind()) {
            case KIT_CLAIM -> {
                try (PreparedStatement statement = connection.prepareStatement("""
                        INSERT INTO kit_cooldowns(player_uuid, guild_id, kit_id, last_claimed_at)
                        VALUES (?, ?, ?, ?)
                        ON CONFLICT(player_uuid, guild_id, kit_id) DO UPDATE SET
                            last_claimed_at = excluded.last_claimed_at
                        """)) {
                    statement.setString(1, receipt.playerId().toString());
                    statement.setString(2, receipt.guildId());
                    statement.setString(3, receipt.subject());
                    statement.setString(4, committedAt.toString());
                    statement.executeUpdate();
                }
                yield 1;
            }
            case BOOST_USE -> {
                int nextUses = atomicBenefitBoostUses(
                        connection,
                        receipt.playerId(),
                        receipt.guildId(),
                        receipt.subject(),
                        receipt.boostDate()
                ) + 1;
                if (nextUses > receipt.boostMaxUses()) {
                    throw new SQLException("Boost use limit changed while committing atomic benefit");
                }
                try (PreparedStatement statement = connection.prepareStatement("""
                        INSERT INTO boost_uses(
                            player_uuid, guild_id, boost_key, use_date, uses, updated_at
                        ) VALUES (?, ?, ?, ?, ?, ?)
                        ON CONFLICT(player_uuid, guild_id, boost_key, use_date) DO UPDATE SET
                            uses = excluded.uses,
                            updated_at = excluded.updated_at
                        """)) {
                    statement.setString(1, receipt.playerId().toString());
                    statement.setString(2, receipt.guildId());
                    statement.setString(3, receipt.subject());
                    statement.setString(4, receipt.boostDate().toString());
                    statement.setInt(5, nextUses);
                    statement.setString(6, committedAt.toString());
                    statement.executeUpdate();
                }
                yield nextUses;
            }
            case SHOP_MATERIAL_PURCHASE, SHOP_POTION_PURCHASE -> receipt.shopQuantity();
        };
    }

    private void updateAtomicBenefitCommitted(
            Connection connection,
            UUID operationId,
            int resultCount,
            Instant committedAt
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                UPDATE atomic_benefit_receipts
                SET state = 'COMMITTED', result_count = ?, committed_at = ?
                WHERE operation_id = ? AND state = 'APPLIED'
                """)) {
            statement.setInt(1, resultCount);
            statement.setString(2, committedAt.toString());
            statement.setString(3, operationId.toString());
            if (statement.executeUpdate() != 1) {
                throw new SQLException("Atomic benefit receipt changed while committing");
            }
        }
    }

    private void restoreAtomicBenefitShopStock(
            Connection connection,
            AtomicBenefitReceipt receipt,
            Instant restoredAt
    ) throws SQLException {
        if (receipt.kind() == AtomicBenefitReceipt.Kind.SHOP_MATERIAL_PURCHASE) {
            Material material = Material.matchMaterial(receipt.subject());
            if (material == null || isAirMaterial(material)) {
                throw new SQLException("Invalid material in atomic Shop receipt");
            }
            addGuildStock(
                    connection,
                    receipt.guildId(),
                    List.of(new ItemAmount(material, receipt.shopQuantity())),
                    restoredAt
            );
            return;
        }
        if (receipt.kind() == AtomicBenefitReceipt.Kind.SHOP_POTION_PURCHASE) {
            Material material = Material.matchMaterial(receipt.subject());
            if (material == null || isAirMaterial(material)) {
                throw new SQLException("Invalid potion material in atomic Shop receipt");
            }
            PotionType potionType;
            try {
                potionType = PotionType.valueOf(receipt.variant());
            } catch (IllegalArgumentException | NullPointerException ex) {
                throw new SQLException("Invalid potion type in atomic Shop receipt", ex);
            }
            addGuildPotionStock(
                    connection,
                    receipt.guildId(),
                    List.of(new PotionStockEntry(material, potionType, receipt.shopQuantity())),
                    restoredAt
            );
            return;
        }
        throw new IllegalArgumentException("Only Shop receipts restore stock");
    }

    private void requireNoActiveAtomicBenefitReceipt(
            Connection connection,
            UUID playerUuid
    ) throws SQLException {
        AtomicBenefitReceipt receipt = activeAtomicBenefitReceipt(connection, playerUuid);
        if (receipt != null) {
            throw new SQLException(
                    "Active atomic benefit receipt " + receipt.operationId() + " reserves player " + playerUuid);
        }
    }

    private void requireNoActiveKitPackageUnpackReceipt(
            Connection connection,
            UUID playerUuid
    ) throws SQLException {
        KitPackageUnpackReceipt receipt = activeKitPackageUnpackReceipt(connection, playerUuid);
        if (receipt != null) {
            throw new SQLException(
                    "Active Kit-package unpack receipt " + receipt.operationId()
                            + " reserves player " + playerUuid);
        }
    }

    private void injectAtomicBenefitFault(AtomicBenefitCheckpoint checkpoint) throws SQLException {
        atomicBenefitFaultInjector.inject(checkpoint);
    }

    private void injectKitPackageUnpackReceiptFault(
            KitPackageUnpackReceiptCheckpoint checkpoint
    ) throws SQLException {
        kitPackageUnpackReceiptFaultInjector.inject(checkpoint);
    }

    private void injectTrustedMutationFault(TrustedMutationCheckpoint checkpoint) throws SQLException {
        trustedMutationFaultInjector.inject(checkpoint);
    }

    private void injectMembershipMutationFault(MembershipMutationCheckpoint checkpoint) throws SQLException {
        membershipMutationFaultInjector.inject(checkpoint);
    }

    private void injectPaidMembershipReceiptFault(PaidMembershipReceiptCheckpoint checkpoint) throws SQLException {
        paidMembershipReceiptFaultInjector.inject(checkpoint);
    }

    private void injectAssignmentTurnInFault(AssignmentTurnInCheckpoint checkpoint) throws SQLException {
        assignmentTurnInFaultInjector.inject(checkpoint);
    }

    private void rollbackUnlessCommitted(Connection connection, boolean committed, Exception failure) {
        if (committed) {
            return;
        }
        try {
            connection.rollback();
        } catch (SQLException rollbackFailure) {
            failure.addSuppressed(rollbackFailure);
        }
    }

    private String paidMembershipReceiptFingerprint(
            MembershipMutation mutation,
            List<ItemAmount> debit
    ) {
        StringBuilder canonical = new StringBuilder();
        appendFingerprintSegment(canonical, "paid-membership-receipt-v1");
        appendFingerprintSegment(canonical, mutation.operationId().toString());
        appendFingerprintSegment(canonical, mutation.action().name());
        appendFingerprintSegment(canonical, mutation.playerUuid().toString());
        appendFingerprintSegment(canonical, mutation.playerName());
        appendFingerprintSegment(canonical, mutation.expectedGuildId());
        appendFingerprintSegment(canonical, mutation.targetGuildId());
        appendFingerprintSegment(canonical, mutation.assignmentIssuedAt().toString());
        appendFingerprintSegment(canonical, mutation.assignmentExpiresAt().toString());
        appendFingerprintSegment(canonical, mutation.occurredAt().toString());
        appendFingerprintItemTotals(canonical, "debit", canonicalItemAmountTotals(debit, "debit"));
        appendFingerprintItemTotals(
                canonical,
                "stock",
                canonicalItemAmountTotals(mutation.stockCredit(), "stock credit")
        );
        appendFingerprintSegment(canonical, "tasks");
        appendFingerprintSegment(canonical, Integer.toString(mutation.assignments().size()));
        for (TaskDefinition task : mutation.assignments()) {
            appendFingerprintSegment(canonical, canonicalTask(task));
        }
        return fingerprint(canonical);
    }

    private void appendFingerprintItemTotals(
            StringBuilder canonical,
            String label,
            Map<Material, Integer> totals
    ) {
        appendFingerprintSegment(canonical, label);
        appendFingerprintSegment(canonical, Integer.toString(totals.size()));
        totals.forEach((material, amount) -> {
            appendFingerprintSegment(canonical, material.name());
            appendFingerprintSegment(canonical, Integer.toString(amount));
        });
    }

    private String membershipMutationFingerprint(MembershipMutation mutation) {
        StringBuilder canonical = new StringBuilder();
        appendFingerprintSegment(canonical, "membership-v1");
        appendFingerprintSegment(canonical, mutation.action().name());
        appendFingerprintSegment(canonical, mutation.playerUuid().toString());
        appendFingerprintSegment(canonical, mutation.expectedGuildId());
        appendFingerprintSegment(canonical, mutation.targetGuildId());
        appendFingerprintSegment(canonical, "stock");
        appendFingerprintSegment(canonical, Integer.toString(mutation.stockCredit().size()));
        for (ItemAmount item : mutation.stockCredit()) {
            appendFingerprintSegment(canonical, item.material().name());
            appendFingerprintSegment(canonical, Integer.toString(item.amount()));
        }
        List<String> canonicalTasks = mutation.assignments().stream()
                .map(this::canonicalTask)
                .sorted()
                .toList();
        appendFingerprintSegment(canonical, "tasks");
        appendFingerprintSegment(canonical, Integer.toString(canonicalTasks.size()));
        for (String task : canonicalTasks) {
            appendFingerprintSegment(canonical, task);
        }
        return fingerprint(canonical);
    }

    private String fingerprint(StringBuilder canonical) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(canonical.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is unavailable", ex);
        }
    }

    private String canonicalTask(TaskDefinition task) {
        StringBuilder canonical = new StringBuilder();
        appendFingerprintSegment(canonical, task.id());
        appendFingerprintSegment(canonical, task.type().name());
        appendFingerprintSegment(canonical, task.description());
        appendFingerprintSegment(canonical, Integer.toString(task.minLevel()));
        appendFingerprintSegment(canonical, Integer.toString(task.goal()));
        appendFingerprintSegment(canonical, Integer.toString(task.xp()));
        appendFingerprintCollection(canonical, "materials", task.materials().stream().map(Enum::name).sorted().toList());
        appendFingerprintCollection(canonical, "entities", task.entities().stream().map(Enum::name).sorted().toList());
        appendFingerprintCollection(canonical, "biomes", task.biomes().stream().sorted().toList());
        appendFingerprintCollection(canonical, "enchantments", task.enchantments().stream().sorted().toList());
        appendFingerprintCollection(canonical, "potions", task.potions().stream().map(Enum::name).sorted().toList());
        return canonical.toString();
    }

    private void appendFingerprintCollection(StringBuilder target, String label, List<String> values) {
        appendFingerprintSegment(target, label);
        appendFingerprintSegment(target, Integer.toString(values.size()));
        values.forEach(value -> appendFingerprintSegment(target, value));
    }

    private void appendFingerprintSegment(StringBuilder target, String value) {
        String safeValue = value == null ? "" : value;
        target.append(safeValue.length()).append(':').append(safeValue).append(';');
    }

    private record StoredAssignmentTurnInOperation(
            String requestFingerprint,
            String outcome,
            List<Long> turnedInAssignmentIds,
            int previousXp,
            int previousLevel,
            int taskXp,
            int completionBonus,
            int streakBonus,
            int totalXp,
            int streakDays,
            boolean snapshotRecorded,
            PlayerGuildState playerState,
            List<ActiveAssignment> assignments,
            AssignmentStreak streak
    ) {
        private StoredAssignmentTurnInOperation {
            assignments = assignments == null ? List.of() : List.copyOf(assignments);
        }
    }

    private record StoredAssignmentTurnInReceipt(
            String requestFingerprint,
            AssignmentTurnInReceipt.State state,
            UUID playerUuid,
            String expectedGuildId,
            Instant eligibilityAt,
            LocalDate completionDate,
            int assignmentCount,
            int streakMaxDays,
            double streakBonusPercent,
            Instant occurredAt,
            Instant preparedAt,
            Instant applyingAt,
            Instant debitedAt,
            Instant committedAt,
            Instant recoveringAt,
            Instant settledAt,
            Instant cancelledAt
    ) {
    }

    private record StoredMembershipOperation(
            UUID playerUuid,
            String requestFingerprint,
            String callerIntentFingerprint,
            boolean callerRetained,
            MembershipMutationResult.Outcome outcome,
            PlayerGuildState playerState,
            boolean assignmentsRecorded,
            List<ActiveAssignment> assignments,
            boolean auxiliaryRecorded,
            Map<String, Instant> kitCooldowns,
            AssignmentStreak assignmentStreak
    ) {
    }

    private record StoredPaidMembershipReceipt(
            PaidMembershipReceipt.State state,
            MembershipMutation.Action action,
            UUID playerUuid,
            String playerName,
            String expectedGuildId,
            String targetGuildId,
            Instant assignmentIssuedAt,
            Instant assignmentExpiresAt,
            Instant occurredAt,
            Instant preparedAt,
            Instant applyingAt,
            Instant debitedAt,
            Instant committedAt,
            Instant recoveringAt,
            Instant settledAt,
            Instant cancelledAt
    ) {
    }

    private record AtomicBenefitRequest(
            UUID operationId,
            AtomicBenefitReceipt.Kind kind,
            UUID playerUuid,
            String guildId,
            String subject,
            String variant,
            byte[] payload,
            int requiredLevel,
            long kitCooldownSeconds,
            LocalDate boostDate,
            int boostMaxUses,
            int shopQuantity,
            int shopPrice,
            String shopCurrency,
            Instant preparedAt
    ) {
        private AtomicBenefitRequest {
            payload = payload == null ? null : payload.clone();
        }

        @Override
        public byte[] payload() {
            return payload == null ? null : payload.clone();
        }
    }

    private record StockPotionKey(Material material, PotionType potionType) {
    }

    private record StoredTrustedShopStockOperation(
            String callerFingerprint,
            String requestFingerprint,
            ShopStockBatchResult stock
    ) {
    }

    private record StoredPlayerStateOperation(
            String requestFingerprint,
            String callerIntentFingerprint,
            boolean callerRetained,
            PlayerStateMutationResult.Outcome outcome,
            PlayerGuildState playerState,
            List<ActiveAssignment> assignments
    ) {
    }

    private record StoredAssignmentProgressOperation(
            String requestFingerprint,
            String callerIntentFingerprint,
            boolean callerRetained,
            AssignmentProgressMutationResult.Outcome outcome,
            List<ActiveAssignment> assignments
    ) {
    }

    private PlayerGuildState findPlayer(Connection connection, UUID playerUuid) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT player_uuid, player_name, guild_id, guild_xp, level, joined_at, updated_at, last_switch_at
                FROM players WHERE player_uuid = ?
                """)) {
            statement.setString(1, playerUuid.toString());
            try (ResultSet resultSet = statement.executeQuery()) {
                if (!resultSet.next()) {
                    return null;
                }
                return playerState(resultSet);
            }
        }
    }

    private PlayerGuildState playerState(ResultSet resultSet) throws SQLException {
        return new PlayerGuildState(
                UUID.fromString(resultSet.getString("player_uuid")),
                resultSet.getString("player_name"),
                resultSet.getString("guild_id"),
                resultSet.getInt("guild_xp"),
                resultSet.getInt("level"),
                instantOrNull(resultSet.getString("joined_at")),
                Instant.parse(resultSet.getString("updated_at")),
                instantOrNull(resultSet.getString("last_switch_at"))
        );
    }

    private void upsertPlayer(
            Connection connection,
            UUID playerUuid,
            String playerName,
            String guildId,
            int xp,
            int level,
            Instant joinedAt,
            Instant updatedAt,
            Instant lastSwitchAt
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO players(player_uuid, player_name, guild_id, guild_xp, level, joined_at, updated_at, last_switch_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(player_uuid) DO UPDATE SET
                    player_name = excluded.player_name,
                    guild_id = excluded.guild_id,
                    guild_xp = excluded.guild_xp,
                    level = excluded.level,
                    joined_at = excluded.joined_at,
                    updated_at = excluded.updated_at,
                    last_switch_at = excluded.last_switch_at
                """)) {
            statement.setString(1, playerUuid.toString());
            statement.setString(2, playerName);
            statement.setString(3, guildId);
            statement.setInt(4, xp);
            statement.setInt(5, level);
            statement.setString(6, joinedAt == null ? null : joinedAt.toString());
            statement.setString(7, updatedAt.toString());
            statement.setString(8, lastSwitchAt == null ? null : lastSwitchAt.toString());
            statement.executeUpdate();
        }
    }

    private void updateName(Connection connection, UUID playerUuid, String playerName, Instant now) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                UPDATE players SET player_name = ?, updated_at = ? WHERE player_uuid = ?
                """)) {
            statement.setString(1, playerName);
            statement.setString(2, now.toString());
            statement.setString(3, playerUuid.toString());
            statement.executeUpdate();
        }
    }

    private void updateGuildId(Connection connection, String table, String column, String fromGuildId, String toGuildId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("UPDATE " + table + " SET " + column + " = ? WHERE " + column + " = ?")) {
            statement.setString(1, toGuildId);
            statement.setString(2, fromGuildId);
            statement.executeUpdate();
        }
    }

    private void updateLeaderGuildId(Connection connection, String fromGuildId, String toGuildId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("UPDATE OR IGNORE leaders SET guild_id = ? WHERE guild_id = ?")) {
            statement.setString(1, toGuildId);
            statement.setString(2, fromGuildId);
            statement.executeUpdate();
        }
        try (PreparedStatement statement = connection.prepareStatement("DELETE FROM leaders WHERE guild_id = ?")) {
            statement.setString(1, fromGuildId);
            statement.executeUpdate();
        }
    }

    private void deleteAssignments(Connection connection, UUID playerUuid) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("DELETE FROM assignments WHERE player_uuid = ?")) {
            statement.setString(1, playerUuid.toString());
            statement.executeUpdate();
        }
    }

    private void deleteAssignmentStreaks(Connection connection, UUID playerUuid) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("DELETE FROM assignment_streaks WHERE player_uuid = ?")) {
            statement.setString(1, playerUuid.toString());
            statement.executeUpdate();
        }
    }

    private LeaderRecord leader(ResultSet resultSet) throws SQLException {
        String epicAiAgentId = resultSet.getString("epic_ai_agent_id");
        String entityUuid = resultSet.getString("entity_uuid");
        return new LeaderRecord(
                resultSet.getLong("id"),
                resultSet.getString("guild_id"),
                resultSet.getString("world_name"),
                resultSet.getString("world_key"),
                resultSet.getDouble("x"),
                resultSet.getDouble("y"),
                resultSet.getDouble("z"),
                resultSet.getFloat("yaw"),
                resultSet.getFloat("pitch"),
                epicAiAgentId == null || epicAiAgentId.isBlank() ? null : UUID.fromString(epicAiAgentId),
                entityUuid == null || entityUuid.isBlank() ? null : UUID.fromString(entityUuid),
                Instant.parse(resultSet.getString("created_at"))
        );
    }

    private GuildWorkPlacement guildWorkPlacement(ResultSet resultSet) throws SQLException {
        String placedBy = resultSet.getString("placed_by");
        return new GuildWorkPlacement(
                resultSet.getString("guild_id"),
                resultSet.getString("work_id"),
                resultSet.getString("world_name"),
                resultSet.getString("world_key"),
                resultSet.getInt("x"),
                resultSet.getInt("y"),
                resultSet.getInt("z"),
                resultSet.getInt("rotation"),
                placedBy == null || placedBy.isBlank() ? null : UUID.fromString(placedBy),
                Instant.parse(resultSet.getString("placed_at"))
        );
    }

    private long insertLeader(
            Connection connection,
            String guildId,
            String worldName,
            String worldKey,
            double x,
            double y,
            double z,
            float yaw,
            float pitch,
            Instant now
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO leaders(guild_id, world_name, world_key, x, y, z, yaw, pitch, epic_ai_agent_id, entity_uuid, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, NULL, NULL, ?)
                """, Statement.RETURN_GENERATED_KEYS)) {
            statement.setString(1, guildId);
            statement.setString(2, worldName);
            statement.setString(3, worldKey);
            statement.setDouble(4, x);
            statement.setDouble(5, y);
            statement.setDouble(6, z);
            statement.setFloat(7, yaw);
            statement.setFloat(8, pitch);
            statement.setString(9, now.toString());
            statement.executeUpdate();
            try (ResultSet keys = statement.getGeneratedKeys()) {
                if (keys.next()) {
                    return keys.getLong(1);
                }
            }
            throw new StorageException("SQLite did not return a leader id", null);
        }
    }

    private void insertLeader(Connection connection, LeaderRecord leader) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO leaders(id, guild_id, world_name, world_key, x, y, z, yaw, pitch, epic_ai_agent_id, entity_uuid, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
            statement.setLong(1, leader.id());
            statement.setString(2, leader.guildId());
            statement.setString(3, leader.worldName());
            statement.setString(4, leader.worldKey());
            statement.setDouble(5, leader.x());
            statement.setDouble(6, leader.y());
            statement.setDouble(7, leader.z());
            statement.setFloat(8, leader.yaw());
            statement.setFloat(9, leader.pitch());
            statement.setString(10, leader.epicAiAgentId() == null ? null : leader.epicAiAgentId().toString());
            statement.setString(11, leader.entityUuid() == null ? null : leader.entityUuid().toString());
            statement.setString(12, leader.createdAt().toString());
            statement.executeUpdate();
        }
    }

    private List<LeaderRecord> leadersByGuild(Connection connection, String guildId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT id, guild_id, world_name, world_key, x, y, z, yaw, pitch, epic_ai_agent_id, entity_uuid, created_at
                FROM leaders WHERE guild_id = ? ORDER BY id ASC
                """)) {
            statement.setString(1, guildId);
            try (ResultSet resultSet = statement.executeQuery()) {
                List<LeaderRecord> leaders = new ArrayList<>();
                while (resultSet.next()) {
                    leaders.add(leader(resultSet));
                }
                return leaders;
            }
        }
    }

    private Set<Material> materials(String serialized) {
        Set<Material> materials = new LinkedHashSet<>();
        if (serialized == null || serialized.isBlank()) {
            return materials;
        }
        for (String name : serialized.split(",")) {
            Material material = Material.matchMaterial(name);
            if (material != null) {
                materials.add(material);
            }
        }
        return materials;
    }

    private Set<EntityType> entities(String serialized) {
        Set<EntityType> entities = new LinkedHashSet<>();
        if (serialized == null || serialized.isBlank()) {
            return entities;
        }
        for (String name : serialized.split(",")) {
            try {
                entities.add(EntityType.valueOf(name));
            } catch (IllegalArgumentException ignored) {
                // Ignore stale config values from old task rows rather than blocking startup.
            }
        }
        return entities;
    }

    private Set<String> biomes(String serialized) {
        Set<String> biomes = new LinkedHashSet<>();
        if (serialized == null || serialized.isBlank()) {
            return biomes;
        }
        for (String name : serialized.split(",")) {
            String biomeName = name.contains(":") ? name.substring(name.indexOf(':') + 1) : name;
            biomes.add(biomeName.toUpperCase().replace('-', '_'));
        }
        return biomes;
    }

    private Set<String> enchantments(String serialized) {
        Set<String> enchantments = new LinkedHashSet<>();
        if (serialized == null || serialized.isBlank()) {
            return enchantments;
        }
        for (String name : serialized.split(",")) {
            String enchantment = enchantment(name);
            if (!enchantment.isBlank()) {
                enchantments.add(enchantment);
            }
        }
        return enchantments;
    }

    private String enchantment(String name) {
        String enchantment = name.contains(":") ? name.substring(name.indexOf(':') + 1) : name;
        return enchantment.toUpperCase().replace('-', '_');
    }

    private Set<PotionType> potions(String serialized) {
        Set<PotionType> potions = new LinkedHashSet<>();
        if (serialized == null || serialized.isBlank()) {
            return potions;
        }
        for (String name : serialized.split(",")) {
            String potion = name.contains(":") ? name.substring(name.indexOf(':') + 1) : name;
            try {
                potions.add(PotionType.valueOf(potion.toUpperCase().replace('-', '_')));
            } catch (IllegalArgumentException ignored) {
                // Ignore stale config values from old task rows rather than blocking startup.
            }
        }
        return potions;
    }

    private String joinMaterials(Set<Material> materials) {
        return materials.stream().map(Enum::name).collect(Collectors.joining(","));
    }

    private String joinEntities(Set<EntityType> entities) {
        return entities.stream().map(Enum::name).collect(Collectors.joining(","));
    }

    private String joinBiomes(Set<String> biomes) {
        return biomes.stream().collect(Collectors.joining(","));
    }

    private String joinEnchantments(Set<String> enchantments) {
        return enchantments.stream().collect(Collectors.joining(","));
    }

    private String joinPotions(Set<PotionType> potions) {
        return potions.stream().map(Enum::name).collect(Collectors.joining(","));
    }

    private void addColumnIfMissing(Statement statement, String table, String column, String definition) throws SQLException {
        try (ResultSet resultSet = statement.getConnection().getMetaData().getColumns(null, null, table, column)) {
            if (!resultSet.next()) {
                statement.executeUpdate("ALTER TABLE " + table + " ADD COLUMN " + column + " " + definition);
            }
        }
    }

    private static String passivePerkPreferenceKey(String guildId, String perkKey) {
        return normalizePreferenceKey(guildId) + ":" + normalizePreferenceKey(perkKey);
    }

    private static String normalizePreferenceKey(String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT).replace('-', '_');
    }

    private static String requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value;
    }

    private static boolean isAirMaterial(Material material) {
        return material == Material.AIR || material == Material.CAVE_AIR || material == Material.VOID_AIR;
    }

    private Instant instantOrNull(String value) {
        return value == null || value.isBlank() ? null : Instant.parse(value);
    }

    private LocalDate localDateOrNull(String value) {
        return value == null || value.isBlank() ? null : LocalDate.parse(value);
    }

    private Connection connection() throws SQLException {
        return dataSource.getConnection();
    }

    @Override
    public void close() {
        if (dataSource != null) {
            dataSource.close();
        }
    }
}
