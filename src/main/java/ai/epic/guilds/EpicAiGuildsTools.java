package ai.epic.guilds;

import ai.epic.guilds.tools.ToolAccess;
import ai.epic.guilds.tools.ToolCatalog;
import ai.epic.guilds.tools.ToolSocket;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.Executor;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Opens the plugin's AI tools for {@link EpicAiGuildsLifecycle}: the {@link ToolCatalog} on a
 * {@link ToolSocket} in the data folder, as far as {@code ai-tools.access} allows it.
 *
 * <p>The tools are optional, and off until the server's owner switches them on. When their socket
 * cannot be opened, the reason is logged as a warning and the plugin runs on without them. The
 * server thread opens them at the end of enable and closes them first in disable; closing never waits.
 */
final class EpicAiGuildsTools {
    private EpicAiGuildsTools() {
    }

    /**
     * Opens the tools, or does nothing when they are switched off.
     *
     * @param folder the plugin's data folder, where the socket file goes
     * @param access what {@code ai-tools.access} allows
     * @param catalog builds what to serve; asked only when the tools are on
     * @param serverThread runs a task on the server thread, or throws when the plugin is disabled
     * @param logger the plugin's logger, which also records every change that an assistant makes
     * @return closes the tools and removes the socket file; does nothing when nothing was opened
     */
    static Runnable open(Path folder, ToolAccess access, Supplier<ToolCatalog> catalog, Executor serverThread, Logger logger) {
        if (access == ToolAccess.OFF) {
            logger.info("AI tools are off (ai-tools.access in config.yml).");
            return () -> { };
        }
        try {
            ToolSocket socket = ToolSocket.open(folder, catalog.get(), access, serverThread, logger);
            logger.info("AI tools are listening on " + ToolSocket.FILE_NAME + " with "
                    + access.name().toLowerCase(Locale.ROOT) + " access.");
            return socket::close;
        } catch (IOException ex) {
            logger.log(Level.WARNING, "EpicAI Guilds runs without AI tools: their socket could not be opened.", ex);
            return () -> { };
        }
    }
}
