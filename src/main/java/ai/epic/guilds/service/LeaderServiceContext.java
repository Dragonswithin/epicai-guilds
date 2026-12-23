package ai.epic.guilds.service;

import ai.epic.guilds.storage.AsyncGuildRepository;
import ai.epic.guilds.storage.GuildRepository;
import java.time.Clock;
import ai.epic.guilds.domain.GuildCatalog;
import ai.epic.guilds.domain.LeaderRecord;
import java.util.List;
import java.util.SplittableRandom;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Composes the guild-leader runtime: storage access and the {@link LeaderRoster}, the EpicAI-Core
 * port, in-memory bindings, roaming, restore, spawn, removal, guild-menu attention and map markers.
 *
 * <p>{@link #create} resolves Core through {@link CoreLeaderPlatform#require}, which fails the
 * plugin's enable when Core is absent or does not meet {@link GuildsCoreContract}; tests hand in
 * another port. The context owns no thread or timer; {@link LeaderService} starts and stops the
 * roaming timer and Core's event subscription.
 */
final class LeaderServiceContext {
    final LeaderStorageCoordinator storageCoordinator;
    final LeaderRoamingController roamingController;
    final LeaderRestoreCoordinator restoreCoordinator;
    final LeaderQueryCoordinator queryCoordinator;
    final LeaderSpawnFlowCoordinator spawnFlowCoordinator;
    final LeaderLifecycleCoordinator lifecycleCoordinator;
    final LeaderGuiCoordinator guiCoordinator;
    final LeaderDisplayCoordinator displayCoordinator;
    final LeaderMapMarkerCoordinator markerCoordinator;
    final LeaderRoster roster;
    final LeaderRuntimePlatform runtimePlatform;
    final LeaderRuntimeBindings runtimeBindings;

    private LeaderServiceContext(
            LeaderStorageCoordinator storageCoordinator,
            LeaderRoamingController roamingController,
            LeaderRestoreCoordinator restoreCoordinator,
            LeaderQueryCoordinator queryCoordinator,
            LeaderSpawnFlowCoordinator spawnFlowCoordinator,
            LeaderLifecycleCoordinator lifecycleCoordinator,
            LeaderGuiCoordinator guiCoordinator,
            LeaderDisplayCoordinator displayCoordinator,
            LeaderMapMarkerCoordinator markerCoordinator,
            LeaderRoster roster,
            LeaderRuntimePlatform runtimePlatform,
            LeaderRuntimeBindings runtimeBindings
    ) {
        this.storageCoordinator = storageCoordinator;
        this.roamingController = roamingController;
        this.restoreCoordinator = restoreCoordinator;
        this.queryCoordinator = queryCoordinator;
        this.spawnFlowCoordinator = spawnFlowCoordinator;
        this.lifecycleCoordinator = lifecycleCoordinator;
        this.guiCoordinator = guiCoordinator;
        this.displayCoordinator = displayCoordinator;
        this.markerCoordinator = markerCoordinator;
        this.roster = roster;
        this.runtimePlatform = runtimePlatform;
        this.runtimeBindings = runtimeBindings;
    }

    static LeaderServiceContext create(
            JavaPlugin plugin,
            GuildRepository repository,
            AsyncGuildRepository asyncRepository,
            MainThreadHandoff mainThread,
            Clock clock
    ) {
        LeaderPresentationMapper presentationMapper = new LeaderPresentationMapper(plugin.getLogger());
        return create(plugin, repository, asyncRepository, mainThread, clock,
                CoreLeaderPlatform.require(plugin, presentationMapper));
    }

    static LeaderServiceContext create(
            JavaPlugin plugin,
            GuildRepository repository,
            AsyncGuildRepository asyncRepository,
            MainThreadHandoff mainThread,
            Clock clock,
            LeaderRuntimePlatform runtimePlatform
    ) {
        LeaderStorageCoordinator storageCoordinator =
                new LeaderStorageCoordinator(plugin, repository, asyncRepository, mainThread);
        LeaderRuntimeBindings runtimeBindings = new LeaderRuntimeBindings();
        LeaderGuiTracker guiTracker = new LeaderGuiTracker();
        LeaderRoamingController roamingController = new LeaderRoamingController(runtimePlatform, new SplittableRandom());
        LeaderRecordResolver recordResolver = new LeaderRecordResolver(plugin.getServer());
        LeaderRoster roster = new LeaderRoster();
        LeaderRestoreCoordinator restoreCoordinator = new LeaderRestoreCoordinator(
                plugin.getLogger(),
                roamingController,
                recordResolver::anchor,
                runtimePlatform,
                runtimeBindings,
                guiTracker,
                roster
        );
        LeaderQueryCoordinator queryCoordinator = new LeaderQueryCoordinator(
                storageCoordinator,
                roster,
                roamingController,
                runtimePlatform,
                runtimeBindings
        );
        LeaderSpawnFlowCoordinator spawnFlowCoordinator = new LeaderSpawnFlowCoordinator(
                storageCoordinator,
                roster,
                roamingController,
                runtimePlatform,
                runtimeBindings,
                guiTracker,
                clock
        );
        LeaderLifecycleCoordinator lifecycleCoordinator = new LeaderLifecycleCoordinator(
                roamingController,
                guiTracker,
                roster,
                runtimeBindings
        );
        LeaderGuiCoordinator guiCoordinator = new LeaderGuiCoordinator(
                guiTracker, runtimeBindings, runtimePlatform, roamingController, plugin.getLogger());
        LeaderDisplayCoordinator displayCoordinator = new LeaderDisplayCoordinator();
        LeaderMapMarkerCoordinator markerCoordinator = new LeaderMapMarkerCoordinator();

        return new LeaderServiceContext(
                storageCoordinator,
                roamingController,
                restoreCoordinator,
                queryCoordinator,
                spawnFlowCoordinator,
                lifecycleCoordinator,
                guiCoordinator,
                displayCoordinator,
                markerCoordinator,
                roster,
                runtimePlatform,
                runtimeBindings
        );
    }

    void setCatalog(GuildCatalog catalog) {
        displayCoordinator.setCatalog(catalog);
    }

    void setMapMarkerService(GuildMapMarkerService mapMarkerService) {
        displayCoordinator.setMapMarkerService(mapMarkerService);
    }

    void refreshMapMarkers() {
        markerCoordinator.refresh(displayCoordinator, storageCoordinator);
    }

    void refreshMapMarkers(List<LeaderRecord> leaders) {
        markerCoordinator.refresh(displayCoordinator, leaders);
    }
}
