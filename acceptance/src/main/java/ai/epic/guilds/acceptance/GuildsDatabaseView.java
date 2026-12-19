package ai.epic.guilds.acceptance;

import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * One open read-only view of {@code guilds.db}, owned by a single snapshot attempt.
 * {@link GuildsDatabaseReader} is the live one.
 */
interface GuildsDatabaseView extends AutoCloseable {
    /**
     * Every row a snapshot reports, from one read transaction.
     *
     * @param versionBefore {@code PRAGMA data_version} just before the transaction
     * @param versionAfter the same just after it
     * @param tables rows by table name
     */
    record Read(long versionBefore, long versionAfter, Map<String, List<Map<String, Object>>> tables) {
    }

    /** Changes only when another connection commits, so equal values prove nothing was written. */
    long dataVersion() throws SQLException;

    Read read(UUID playerUuid) throws SQLException;

    @Override
    void close();

    /** Opens a view; each snapshot attempt opens its own. */
    @FunctionalInterface
    interface Source {
        GuildsDatabaseView open() throws SQLException;
    }
}
