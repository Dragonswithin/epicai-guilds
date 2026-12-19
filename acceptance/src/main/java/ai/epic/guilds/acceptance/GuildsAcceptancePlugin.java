package ai.epic.guilds.acceptance;

import ai.epic.guilds.acceptance.CheckpointController.Trip;
import ai.epic.guilds.api.EpicAiGuildsApi;
import ai.epic.guilds.api.GuildApiFeature;
import ai.epic.guilds.spi.MutationBoundaryHold;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Clock;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * The integration test harness: a separate plugin, built by {@code acceptance/build.gradle.kts}
 * and never packaged into the EpicAI Guilds jar, that the restart matrix installs beside the
 * unchanged shipped jar through EpicAI-Core's guarded workflow.
 *
 * <p>Wiring: {@link CheckpointController} registers as the one {@link MutationBoundaryHold};
 * {@link CommittedEventLedger} listens; {@link SnapshotCollector} combines {@link BukkitPlayerProbe},
 * {@link MemberReads} and {@link GuildsDatabaseReader}; {@link TrustedProbes} runs the Scope 5
 * trusted-API probe with {@link TrustedProbeListener} watching it; {@link AcceptanceCommand} is the
 * console surface. It reaches EpicAI Guilds only through {@code ai.epic.guilds.api}, the
 * {@code ai.epic.guilds.spi} seam and a read-only database connection, and it reaches EpicAI-Core
 * not at all.
 *
 * <p>Lifecycle: all state is memory and dies with the process, which is what makes a restart the
 * end of a case: the arm is gone and the event counters and {@code bootId} are new. Disable
 * unregisters the hold, so a disabled harness cannot suspend a mutation. A missing or incompatible
 * EpicAI Guilds disables this plugin at startup rather than running half wired.
 */
public final class GuildsAcceptancePlugin extends JavaPlugin {
    private static final String GUILDS_PLUGIN = "EpicAI-Guilds";
    private static final int REQUIRED_API_MAJOR = 4;
    private static final Set<GuildApiFeature> REQUIRED_FEATURES = EnumSet.of(
            GuildApiFeature.PLAYER_STATE_READS,
            GuildApiFeature.TRUSTED_MUTATION,
            GuildApiFeature.IDEMPOTENT_TRUSTED_MUTATIONS,
            GuildApiFeature.SHOP_STOCK
    );

    private CheckpointController checkpoints;

    @Override
    public void onEnable() {
        RegisteredServiceProvider<EpicAiGuildsApi> registration =
                Bukkit.getServicesManager().getRegistration(EpicAiGuildsApi.class);
        Plugin guilds = Bukkit.getPluginManager().getPlugin(GUILDS_PLUGIN);
        if (registration == null || guilds == null) {
            refuse("EpicAI Guilds' API is unavailable");
            return;
        }
        EpicAiGuildsApi api = registration.getProvider();
        if (api.apiVersion().major() != REQUIRED_API_MAJOR
                || !api.supportedFeatures().containsAll(REQUIRED_FEATURES)) {
            refuse("EpicAI Guilds API " + api.apiVersion() + " lacks what this harness reads");
            return;
        }

        String bootId = UUID.randomUUID().toString();
        Clock clock = Clock.systemUTC();
        Path database = guilds.getDataFolder().toPath().resolve("guilds.db");
        checkpoints = new CheckpointController(clock, getLogger(), this::tellPlayer);
        CommittedEventLedger ledger = new CommittedEventLedger();
        LeaderUseObservation useObservation = new LeaderUseObservation();
        SnapshotCollector snapshots = new SnapshotCollector(
                bootId,
                clock,
                new BukkitPlayerProbe(api),
                MemberReads.of(api, this::onMain),
                () -> openDatabase(database),
                ledger::counts,
                (ticks, task) -> Bukkit.getScheduler().runTaskLater(this, task, ticks),
                getLogger()
        );
        TrustedProbes probes = new TrustedProbes(
                api,
                (ticks, task) -> Bukkit.getScheduler().runTaskLater(this, task, ticks),
                this::onMain,
                () -> List.copyOf(Bukkit.getOnlinePlayers()));
        Objects.requireNonNull(getCommand("guildsaccept"), "command descriptor").setExecutor(
                new AcceptanceCommand(
                        bootId, api.apiVersion().toString(), clock, checkpoints, snapshots,
                        new ShopStockFixture(api), probes, useObservation));
        Bukkit.getPluginManager().registerEvents(ledger, this);
        Bukkit.getPluginManager().registerEvents(useObservation, this);
        Bukkit.getPluginManager().registerEvents(new TrustedProbeListener(probes::current), this);
        Bukkit.getServicesManager().register(
                MutationBoundaryHold.class, checkpoints, this, ServicePriority.Normal);
        getLogger().info("GUILDS_ACCEPT ready: Guilds API " + api.apiVersion() + " boot " + bootId);
    }

    @Override
    public void onDisable() {
        if (checkpoints != null) {
            Bukkit.getServicesManager().unregister(MutationBoundaryHold.class, checkpoints);
        }
    }

    private static GuildsDatabaseView openDatabase(Path database) throws SQLException {
        if (!Files.isRegularFile(database)) {
            throw new SQLException("no database at " + database);
        }
        return GuildsDatabaseReader.open(database);
    }

    /** {@code holdAt} may run on a storage completion, so the player message goes through here. */
    private void tellPlayer(Trip trip) {
        onMain(() -> {
            Player player = Bukkit.getPlayer(trip.player());
            if (player != null) {
                player.sendMessage(Component.text(
                        "GUILDS_ACCEPT_TRIPPED " + trip.checkpoint()
                                + ": stop now. Disconnect; the operator restarts the test server.",
                        NamedTextColor.RED
                ));
            }
        });
    }

    private void onMain(Runnable task) {
        if (Bukkit.isPrimaryThread()) {
            task.run();
        } else {
            Bukkit.getScheduler().runTask(this, task);
        }
    }

    private void refuse(String reason) {
        getLogger().log(Level.SEVERE, "GUILDS_ACCEPT disabled: {0}", reason);
        Bukkit.getPluginManager().disablePlugin(this);
    }
}
