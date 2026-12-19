package ai.epic.guilds.acceptance;

import ai.epic.guilds.api.GuildPotionStockKey;
import ai.epic.guilds.api.event.GuildShopPurchaseCommittedEvent;
import ai.epic.guilds.api.event.GuildShopStockChangeEvent;
import ai.epic.guilds.api.event.GuildShopStockChangedEvent;
import ai.epic.guilds.api.event.GuildXpChangeEvent;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;
import org.bukkit.Material;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;

/**
 * Feeds the running {@link TrustedProbe}'s {@link ProbeEventTally} with the Bukkit events that bear
 * on it. It only observes: MONITOR priority, nothing cancelled, nobody kicked. A player who joins
 * mid-run makes the run fail its isolation rule rather than be turned away.
 *
 * <p>Bukkit calls every handler on the server thread, where a probe also runs. Between runs the
 * supplier gives null and every event is ignored, so nothing here needs cleanup.
 */
final class TrustedProbeListener implements Listener {
    private final Supplier<TrustedProbe<?>> running;

    TrustedProbeListener(Supplier<TrustedProbe<?>> running) {
        this.running = running;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onStockAttempt(GuildShopStockChangeEvent event) {
        TrustedProbe<?> probe = running.get();
        if (probe != null && probe.domain().concernsStock(event.guildId())) {
            probe.tally().attempt(event.source(), stockPayload(
                    event.action(), event.guildId(), event.materials(), event.potions()));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onStockCommitted(GuildShopStockChangedEvent event) {
        TrustedProbe<?> probe = running.get();
        if (probe != null && probe.domain().concernsStock(event.guildId())) {
            probe.tally().committed(event.source(), stockPayload(
                    event.action(), event.guildId(), event.materials(), event.potions()));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onGuildXpAttempt(GuildXpChangeEvent event) {
        TrustedProbe<?> probe = running.get();
        if (probe != null && probe.domain().concernsPlayer(event.playerUuid())) {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("playerUuid", event.playerUuid().toString());
            payload.put("playerName", event.playerName());
            payload.put("online", event.player() != null);
            payload.put("guildId", event.guildId());
            payload.put("oldGuildXp", event.oldGuildXp());
            payload.put("newGuildXp", event.newGuildXp());
            payload.put("oldGuildLevel", event.oldGuildLevel());
            payload.put("newGuildLevel", event.newGuildLevel());
            probe.tally().attempt(event.source(), payload);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPurchase(GuildShopPurchaseCommittedEvent event) {
        TrustedProbe<?> probe = running.get();
        if (probe != null && probe.domain().concernsStock(event.guildId())) {
            probe.tally().foreign("a Guild Shop purchase committed");
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        TrustedProbe<?> probe = running.get();
        if (probe != null) {
            probe.tally().foreign("a player joined: " + event.getPlayer().getName());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        TrustedProbe<?> probe = running.get();
        if (probe != null && probe.domain().concernsPlayer(event.getPlayer().getUniqueId())) {
            probe.tally().foreign("the target player left");
        }
    }

    private static Map<String, Object> stockPayload(
            GuildShopStockChangeEvent.Action action,
            String guildId,
            Map<Material, Integer> materials,
            Map<GuildPotionStockKey, Integer> potions
    ) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("action", action.name());
        payload.put("state", StockProbeDomain.stockJson(guildId, materials, potions));
        return payload;
    }
}
