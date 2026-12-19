package ai.epic.guilds.acceptance;

import ai.epic.guilds.api.EpicAiGuildsApi;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.bukkit.entity.Player;

/**
 * Starts {@link TrustedProbe} runs for {@code guildsaccept probe}, one at a time, and keeps the
 * newest result. It holds the isolation each domain needs: a stock run needs an empty server,
 * because players buy from and credit Shop stock, and a Guild XP run needs its target to be the
 * only player online, so that nothing else moves that player's state during the run.
 *
 * <p>A run that ends with {@code restored=false} leaves state nobody can account for, and the next
 * run would take that state for its baseline and could pass on it. So {@link #unaccounted} latches
 * for the rest of the boot: no further probe starts, its evidence stays the newest result, and
 * {@link AcceptanceCommand} holds off the verbs that would build on that state. Only a restart
 * clears the latch, and an operator's inspection, not the restart, clears the state.
 *
 * <p>Every method runs on the server thread. A run that cannot start throws
 * {@link IllegalArgumentException} or {@link IllegalStateException} with a reason fit to show the
 * operator, and changes nothing. Results stay in memory, newest only.
 */
final class TrustedProbes {
    private final EpicAiGuildsApi api;
    private final SnapshotCollector.Ticks ticks;
    private final Consumer<Runnable> onMain;
    private final Supplier<List<Player>> online;
    private long sequence;
    private TrustedProbe<?> running;
    private Map<String, Object> latest;
    private String unaccounted;

    TrustedProbes(
            EpicAiGuildsApi api,
            SnapshotCollector.Ticks ticks,
            Consumer<Runnable> onMain,
            Supplier<List<Player>> online
    ) {
        this.api = api;
        this.ticks = ticks;
        this.onMain = onMain;
        this.online = online;
    }

    boolean running() {
        return running != null;
    }

    long sequence() {
        return sequence;
    }

    /** Why this boot holds state a probe could not account for, or null. */
    String unaccounted() {
        return unaccounted;
    }

    /** The run in progress, or null; what {@link TrustedProbeListener} reports to. */
    TrustedProbe<?> current() {
        return running;
    }

    /** The run in progress or the newest finished run, or a {@code NONE} status. */
    Map<String, Object> latest() {
        if (running != null) {
            return running.toJson();
        }
        if (latest != null) {
            return latest;
        }
        Map<String, Object> none = new LinkedHashMap<>();
        none.put("status", "NONE");
        none.put("sequence", sequence);
        return none;
    }

    /** Begins a stock run and returns its sequence; needs an empty server. */
    long startStock(String guildId, String itemSpec) {
        requireIdle();
        if (api.guild(guildId).isEmpty()) {
            throw new IllegalArgumentException("unknown guild: " + guildId);
        }
        StockItem item = StockItem.parse(itemSpec);
        if (!online.get().isEmpty()) {
            throw new IllegalStateException("a stock probe needs an empty server");
        }
        return start(new StockProbeDomain(api, guildId, item));
    }

    /** Begins a Guild XP run and returns its sequence; needs the target alone on the server. */
    long startGuildXp(UUID playerUuid) {
        requireIdle();
        List<Player> players = online.get();
        if (players.size() != 1 || !players.getFirst().getUniqueId().equals(playerUuid)) {
            throw new IllegalStateException("a Guild XP probe needs its target alone on the server");
        }
        return start(new GuildXpProbeDomain(api, players.getFirst()));
    }

    private void requireIdle() {
        if (running != null) {
            throw new IllegalStateException("a probe is already running");
        }
        if (unaccounted != null) {
            throw new IllegalStateException("a probe did not restore on this boot: " + unaccounted);
        }
    }

    private <S> long start(TrustedProbeDomain<S> domain) {
        sequence++;
        TrustedProbe<S> probe = new TrustedProbe<>(sequence, domain, ticks, onMain, this::finish);
        running = probe;
        probe.start();
        return sequence;
    }

    private void finish(TrustedProbe<?> probe) {
        latest = probe.toJson();
        running = null;
        if (!probe.restored()) {
            unaccounted = String.valueOf(probe.stopped());
        }
    }
}
