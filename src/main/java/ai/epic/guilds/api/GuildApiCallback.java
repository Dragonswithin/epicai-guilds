package ai.epic.guilds.api;

/**
 * Receives the outcome of an asynchronous {@link EpicAiGuildsApi} call.
 *
 * <p>Thread contract: {@link #complete} normally runs on the server thread. During plugin disable
 * it can run on another thread instead, once EpicAI Guilds has stopped using the server thread: the
 * storage thread for a late completion, or the caller's own thread for a call made too late, which
 * answers code {@code shutting_down}. A callback that touches main-thread-only Bukkit state must
 * check {@link org.bukkit.Bukkit#isPrimaryThread()} first.
 *
 * <p>An operation whose storage stays stuck past shutdown may get no answer at all. Its durable
 * state is kept, so the caller recovers as for any lost callback, by retrying the same operation ID
 * (see {@link EpicAiGuildsApi}).
 */
@FunctionalInterface
public interface GuildApiCallback<T> {
    void complete(GuildApiResponse<T> response);
}
