package ai.epic.guilds.tools;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.logging.Level;
import org.bukkit.entity.Player;

/**
 * What the changes of {@link GuildToolChanges} and {@link MemberToolChanges} have in common: finding
 * the connected player that the administrator's commands ask for too, and having an owner make a
 * change that it answers through a callback, often after the tick. Server thread only.
 */
final class GuildToolActions {
    static final ToolCatalog.Field CONNECTED = ToolCatalog.Field.text("player",
            "A connected player: the UUID with dashes, or the exact name in any case");

    private final GuildToolSources sources;

    GuildToolActions(GuildToolSources sources) {
        this.sources = sources;
    }

    /** The connected player that a caller named, or a refusal. */
    Player connected(String player) throws ToolFailure {
        UUID uuid = GuildTools.uuid(player);
        Player connected = uuid == null ? sources.server().getPlayerExact(player) : sources.server().getPlayer(uuid);
        if (connected == null) {
            throw refused("No connected player is " + player + ". This works only with a connected player, as the command does.");
        }
        return connected;
    }

    static ToolFailure refused(String why) {
        return new ToolFailure(ToolFailure.Code.REFUSED, why);
    }

    /**
     * Has the owner make a change, and takes the answer that it gives through a callback. A failure
     * within the tick is the caller's: a refusal when everything is as it was, and else a fault. An
     * answer that comes later finds nobody waiting and goes to the server log.
     *
     * @param work what is being done, as the start of a sentence
     * @param state reads what the change is about
     * @param change calls the owner, whose callback says whether it succeeded, and how it ended
     */
    void make(String work, Supplier<Object> state, Consumer<BiConsumer<Boolean, String>> change) throws ToolFailure {
        Object was = state.get();
        AtomicBoolean late = new AtomicBoolean();
        AtomicReference<String> reason = new AtomicReference<>();
        change.accept((success, message) -> {
            if (late.get()) {
                sources.log().log(success ? Level.INFO : Level.WARNING, work + (success ? " is done. " : " failed. ") + message);
            } else if (!success) {
                reason.set(message);
            }
        });
        late.set(true);
        if (reason.get() == null) {
            return;
        }
        if (!state.get().equals(was)) {
            throw new IllegalStateException(work + " failed. " + reason.get());
        }
        throw refused(reason.get());
    }
}
