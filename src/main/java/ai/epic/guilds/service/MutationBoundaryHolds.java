package ai.epic.guilds.service;

import ai.epic.guilds.spi.MutationBoundary;
import ai.epic.guilds.spi.MutationBoundaryHold;
import ai.epic.guilds.storage.AtomicBenefitReceipt;
import java.util.UUID;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Asks the registered {@link MutationBoundaryHold}, if any, whether to suspend one mutation at a
 * durable receipt boundary. {@code GuildService} calls this at each boundary and returns at once
 * on {@code true}, leaving the receipt and the player mutation gate as they stand.
 *
 * <p>No provider is the normal case: the lookup finds nothing and the mutation runs on. A failed
 * lookup or a throwing provider also runs the mutation on, so this seam can only suspend a flow
 * when a provider deliberately asks. Each suspension is logged at warning level, naming the
 * provider's plugin, so a held gate is explainable from the server log alone.
 */
final class MutationBoundaryHolds {
    private MutationBoundaryHolds() {
    }

    static boolean held(
            JavaPlugin plugin,
            MutationBoundary boundary,
            Player player,
            UUID operationId,
            AtomicBenefitReceipt.Kind kind
    ) {
        if (plugin == null || player == null) {
            return false;
        }
        RegisteredServiceProvider<MutationBoundaryHold> registration;
        try {
            registration = Bukkit.getServicesManager().getRegistration(MutationBoundaryHold.class);
        } catch (RuntimeException ex) {
            return false;
        }
        if (registration == null) {
            return false;
        }
        boolean held;
        try {
            held = registration.getProvider().holdAt(
                    boundary,
                    player.getUniqueId(),
                    operationId,
                    kind == null ? null : kind.name()
            );
        } catch (RuntimeException ex) {
            plugin.getLogger().log(Level.SEVERE,
                    "Mutation boundary hold failed at " + boundary + "; continuing normally", ex);
            return false;
        }
        if (held) {
            plugin.getLogger().warning("Mutation held at " + boundary
                    + " by " + registration.getPlugin().getName()
                    + ": player=" + player.getUniqueId()
                    + " operationId=" + operationId
                    + (kind == null ? "" : " kind=" + kind)
                    + ". Its gate stays held until a restart and a fresh join.");
        }
        return held;
    }
}
