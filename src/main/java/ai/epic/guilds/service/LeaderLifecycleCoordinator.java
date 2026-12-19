package ai.epic.guilds.service;

/**
 * Clears the leader runtime's in-memory state when the plugin stops or reloads its runtime.
 *
 * <p>Roaming walks still in flight are cancelled through EpicAI-Core; guild-menu viewers, spawn
 * guards and actor bindings are forgotten. Core keeps every actor, and the next leader restore
 * rebuilds this state from storage and Core. Server thread only.
 */
final class LeaderLifecycleCoordinator {
    private final LeaderRoamingController roamingController;
    private final LeaderGuiTracker guiTracker;
    private final LeaderSpawnTracker spawnTracker;
    private final LeaderRuntimeBindings runtimeBindings;

    LeaderLifecycleCoordinator(
            LeaderRoamingController roamingController,
            LeaderGuiTracker guiTracker,
            LeaderSpawnTracker spawnTracker,
            LeaderRuntimeBindings runtimeBindings
    ) {
        this.roamingController = roamingController;
        this.guiTracker = guiTracker;
        this.spawnTracker = spawnTracker;
        this.runtimeBindings = runtimeBindings;
    }

    void clear() {
        roamingController.clear();
        guiTracker.clearAll();
        spawnTracker.clear();
        runtimeBindings.clear();
    }
}
