package ai.epic.guilds.acceptance;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerInteractAtEntityEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.InventoryHolder;

/**
 * Observes server-thread native use events and guildmaster menu opens for one console-selected test
 * player and body. Each start clears the prior sample. This test-only monitor never generates,
 * cancels or changes an event. Results distinguish attempted hands and ordinary/position-specific
 * uses, and count menus separately so duplicate UI delivery is visible.
 */
final class LeaderUseObservation implements Listener {
    private UUID player;
    private UUID body;
    private int menus;
    private final Map<String, Integer> uses = new HashMap<>();

    Map<String, Object> command(List<String> args) {
        if (args.size() == 2) {
            UUID nextPlayer = UUID.fromString(args.get(0));
            UUID nextBody = UUID.fromString(args.get(1));
            player = nextPlayer;
            body = nextBody;
            menus = 0;
            uses.clear();
        } else if (!args.equals(List.of("result")) || player == null) {
            throw new IllegalArgumentException("usewatch <player-uuid> <body-uuid> | result");
        }
        return Map.of("player", player.toString(), "body", body.toString(), "menus", menus, "uses", Map.copyOf(uses));
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onUse(PlayerInteractEntityEvent event) {
        if (!(event instanceof PlayerInteractAtEntityEvent)) {
            recordUse(event, "interact");
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onUseAt(PlayerInteractAtEntityEvent event) {
        recordUse(event, "interactAt");
    }

    private void recordUse(PlayerInteractEntityEvent event, String kind) {
        recordUse(event.getPlayer().getUniqueId(), event.getRightClicked().getUniqueId(), event.getHand(),
                kind, event.isCancelled());
    }

    void recordUse(UUID viewer, UUID target, EquipmentSlot hand, String kind, boolean cancelled) {
        if (viewer.equals(player) && target.equals(body)) {
            uses.merge(kind + "." + hand.name() + "." + (cancelled ? "cancelled" : "allowed"), 1, Integer::sum);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onMenu(InventoryOpenEvent event) {
        InventoryHolder holder = event.getInventory().getHolder(false);
        if (holder != null) {
            recordMenu(event.getPlayer().getUniqueId(), holder.getClass().getName());
        }
    }

    void recordMenu(UUID viewer, String holder) {
        if (viewer.equals(player) && holder.equals("ai.epic.guilds.service.GuildMenuHolder")) {
            menus++;
        }
    }
}
