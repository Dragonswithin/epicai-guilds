package ai.epic.guilds.service;

import ai.epic.guilds.spi.MutationBoundary;
import ai.epic.guilds.spi.MutationBoundaryHold;
import java.lang.reflect.Proxy;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.ServicesManager;

/**
 * Test provider for {@link MutationBoundaryHold}: armed for one boundary, player and kind, spent
 * by its first match. {@link #servicesManager} presents it through a proxy Bukkit
 * {@code ServicesManager}, so a test's fake server reaches it the way a live one would.
 */
final class OneShotMutationBoundaryHold implements MutationBoundaryHold {
    private MutationBoundary armedBoundary;
    private UUID armedPlayer;
    private String armedKind;

    synchronized void arm(MutationBoundary boundary, UUID playerUuid, String kind) {
        armedBoundary = Objects.requireNonNull(boundary, "boundary");
        armedPlayer = Objects.requireNonNull(playerUuid, "playerUuid");
        armedKind = kind;
    }

    synchronized boolean armed() {
        return armedBoundary != null;
    }

    @Override
    public synchronized boolean holdAt(
            MutationBoundary boundary,
            UUID playerUuid,
            UUID operationId,
            String benefitKind
    ) {
        if (boundary != armedBoundary
                || !Objects.equals(playerUuid, armedPlayer)
                || !Objects.equals(benefitKind, armedKind)) {
            return false;
        }
        armedBoundary = null;
        armedPlayer = null;
        armedKind = null;
        return true;
    }

    /** A manager whose only registration is this hold; {@code owner} is read on each lookup. */
    ServicesManager servicesManager(Supplier<? extends Plugin> owner) {
        return (ServicesManager) Proxy.newProxyInstance(
                ServicesManager.class.getClassLoader(),
                new Class<?>[] {ServicesManager.class},
                (proxy, method, arguments) -> {
                    if (method.getName().equals("getRegistration")
                            && arguments[0] == MutationBoundaryHold.class) {
                        return new RegisteredServiceProvider<>(
                                MutationBoundaryHold.class,
                                this,
                                ServicePriority.Normal,
                                owner.get()
                        );
                    }
                    return null;
                }
        );
    }
}
