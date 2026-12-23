package ai.epic.guilds.service;

import ai.epic.guilds.storage.AsyncGuildRepository;
import ai.epic.guilds.storage.GuildRepository;
import ai.epic.guilds.storage.HelGuildsImportReport;
import java.nio.file.Path;
import java.time.Clock;
import java.util.function.Consumer;
import org.bukkit.Bukkit;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Runs the operator's one-time HELGuilds database import on the storage thread.
 *
 * <p>The source is {@code plugins/HELGuilds/helguilds.db}, beside this plugin's data folder. The
 * database rules live in {@code HelGuildsDatabaseImport}; this class adds the server
 * precondition that no player is online, because online players hold cached guild state the
 * import would not see. Both calls run on the storage thread through
 * {@link GuildStorageCoordinator} and answer on the server thread; a storage failure is logged
 * and reported through {@code failure}, which can run on the storage thread after shutdown. Nothing
 * imports on enable: only the admin command calls
 * this. A successful import activates {@link LegacyItemMarkerRekeyer} at once, so HELGuilds items
 * are converted as they turn up, and has the leaders read again, so that {@link LeaderRoster} knows
 * the imported ones. After an import the server must restart so legacy guild ids are
 * renamed, stored levels recalculated and imported leaders ensured in EpicAI-Core. The import
 * log includes the complete source roster so the operator can reconcile legacy bodies.
 */
public final class HelGuildsImportService {
    private final JavaPlugin plugin;
    private final GuildStorageCoordinator storage;
    private final Clock clock;
    private final LegacyItemMarkerRekeyer itemRekeyer;
    private final Runnable readLeadersAgain;

    public HelGuildsImportService(
            JavaPlugin plugin,
            GuildRepository repository,
            AsyncGuildRepository asyncRepository,
            MainThreadHandoff mainThread,
            Clock clock,
            LegacyItemMarkerRekeyer itemRekeyer,
            Runnable readLeadersAgain
    ) {
        this.plugin = plugin;
        this.storage = new GuildStorageCoordinator(plugin, repository, asyncRepository, mainThread);
        this.clock = clock;
        this.itemRekeyer = itemRekeyer;
        this.readLeadersAgain = readLeadersAgain;
    }

    public Path sourcePath() {
        return plugin.getDataFolder().toPath().toAbsolutePath().getParent()
                .resolve("HELGuilds").resolve("helguilds.db");
    }

    /** Reports what an import would copy and what blocks it; writes nothing. */
    public void inspect(Consumer<HelGuildsImportReport> success, Runnable failure) {
        Path source = sourcePath();
        String onlineBlocker = onlinePlayersBlocker();
        storage.onMain(
                storage.supplyStorage(repository -> repository.inspectHelGuildsImport(source)),
                "inspect the HELGuilds database",
                report -> success.accept(onlineBlocker == null ? report : report.withBlocker(onlineBlocker)),
                failure
        );
    }

    /** Imports the HELGuilds database once, or reports why it was refused without writing. */
    public void importOnce(Consumer<HelGuildsImportReport> success, Runnable failure) {
        Path source = sourcePath();
        String onlineBlocker = onlinePlayersBlocker();
        storage.onMain(
                storage.supplyStorage(repository -> onlineBlocker == null
                        ? repository.importHelGuilds(source, clock.instant())
                        : repository.inspectHelGuildsImport(source).withBlocker(onlineBlocker)),
                "import the HELGuilds database",
                report -> {
                    if (report.applied()) {
                        itemRekeyer.activate();
                        readLeadersAgain.run();
                        logImport(report);
                    }
                    success.accept(report);
                },
                failure
        );
    }

    private String onlinePlayersBlocker() {
        int online = Bukkit.getOnlinePlayers().size();
        return online == 0 ? null : online + " player(s) are online; run the import with nobody on the server";
    }

    private void logImport(HelGuildsImportReport report) {
        plugin.getLogger().info("Imported HELGuilds data from " + report.source() + " ("
                + report.totalSourceRows() + " rows). Reconcile the legacy leader roster before restart.");
        for (var leader : report.legacyLeaders()) {
            plugin.getLogger().info(leader.description());
        }
    }
}
