package ai.epic.guilds.api.event;

import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;

public abstract class GuildApiCancellableEvent extends Event implements Cancellable {
    private final String source;
    private boolean cancelled;

    protected GuildApiCancellableEvent(String source) {
        this.source = source == null ? "" : source;
    }

    public String source() {
        return source;
    }

    @Override
    public boolean isCancelled() {
        return cancelled;
    }

    @Override
    public void setCancelled(boolean cancelled) {
        this.cancelled = cancelled;
    }
}
