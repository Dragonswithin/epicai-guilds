package ai.epic.guilds.service;

import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.entity.Player;

/**
 * Keeps a guild's leader attentive while players have its guild menu open.
 *
 * <p>When the first viewer opens a guild's menu the leader stops roaming, EpicAI-Core holds it in
 * place, and it turns to face that viewer; each later viewer who opens the menu is faced in turn.
 * When the last viewer closes the menu or leaves, Core releases the look and the hold and the
 * leader resumes roaming after a pause. {@link LeaderGuiTracker} counts viewers per guild; the
 * leader is found through {@link LeaderRuntimeBindings}. Core refusals are logged and do not
 * affect the menu. Server thread only.
 */
final class LeaderGuiCoordinator {
    private final LeaderGuiTracker guiTracker;
    private final LeaderRuntimeBindings runtimeBindings;
    private final LeaderRuntimePlatform runtimePlatform;
    private final LeaderRoamingController roamingController;
    private final Logger logger;

    LeaderGuiCoordinator(LeaderGuiTracker guiTracker, LeaderRuntimeBindings runtimeBindings,
            LeaderRuntimePlatform runtimePlatform, LeaderRoamingController roamingController, Logger logger) {
        this.guiTracker = guiTracker;
        this.runtimeBindings = runtimeBindings;
        this.runtimePlatform = runtimePlatform;
        this.roamingController = roamingController;
        this.logger = logger;
    }

    void trackGuildGuiOpen(Player player, String guildId) {
        if (player != null) {
            trackGuildGuiOpen(player.getUniqueId(), guildId);
        }
    }

    void trackGuildGuiOpen(UUID playerUuid, String guildId) {
        boolean firstViewer = guiTracker.trackOpen(playerUuid, guildId);
        runtimeBindings.byGuild(guildId).ifPresent(state -> {
            if (firstViewer) {
                roamingController.setHeld(state.record().id(), true);
                report(state, "hold", runtimePlatform.setHoldPosition(state.actorId(), true));
            }
            if (playerUuid != null) {
                report(state, "face a viewer of", runtimePlatform.face(state.actorId(), playerUuid));
            }
        });
    }

    void trackGuildGuiClosed(Player player, String guildId) {
        if (player != null) {
            trackGuildGuiClosed(player.getUniqueId(), guildId);
        }
    }

    void trackGuildGuiClosed(UUID playerUuid, String guildId) {
        if (guiTracker.trackClosed(playerUuid, guildId)) {
            release(guildId);
        }
    }

    void clearGuildGuiViewer(Player player) {
        if (player != null) {
            clearGuildGuiViewer(player.getUniqueId());
        }
    }

    void clearGuildGuiViewer(UUID playerUuid) {
        guiTracker.clearViewer(playerUuid).forEach(this::release);
    }

    private void release(String guildId) {
        runtimeBindings.byGuild(guildId).ifPresent(state -> {
            report(state, "stop facing for", runtimePlatform.releaseFacing(state.actorId()));
            report(state, "resume", runtimePlatform.setHoldPosition(state.actorId(), false));
            roamingController.setHeld(state.record().id(), false);
        });
    }

    private void report(LeaderRuntimeBindings.State state, String action, LeaderRuntimePlatform.Operation result) {
        if (!result.success()) {
            logger.warning("EpicAI-Core could not " + action + " guild leader #" + state.record().id()
                    + ": " + result.code() + " - " + result.message());
        }
    }
}
