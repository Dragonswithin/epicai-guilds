package ai.epic.guilds.listener;

import ai.epic.guilds.service.LegacyItemMarkerRekeyer;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.ItemStack;

/**
 * Hands items to {@link LegacyItemMarkerRekeyer} where HELGuilds items turn up after an import:
 * a joining player's inventory and ender chest, the top inventory of any container a player
 * opens, and an item a player picks up.
 *
 * <p>Handlers run at {@link EventPriority#LOWEST} so the kit, shop and chef food handlers that
 * read item markers at later priorities see the converted keys. Each handler returns at once
 * while the re-keyer is inactive (no recorded import).
 */
public final class LegacyItemMarkerListener implements Listener {
    private final LegacyItemMarkerRekeyer rekeyer;

    public LegacyItemMarkerListener(LegacyItemMarkerRekeyer rekeyer) {
        this.rekeyer = rekeyer;
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onJoin(PlayerJoinEvent event) {
        if (!rekeyer.active()) {
            return;
        }
        Player player = event.getPlayer();
        rekeyer.rekey(player.getInventory());
        rekeyer.rekey(player.getEnderChest());
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onInventoryOpen(InventoryOpenEvent event) {
        if (rekeyer.active()) {
            rekeyer.rekey(event.getView().getTopInventory());
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onPickup(EntityPickupItemEvent event) {
        if (!rekeyer.active() || !(event.getEntity() instanceof Player)) {
            return;
        }
        Item entity = event.getItem();
        ItemStack stack = entity.getItemStack();
        if (rekeyer.rekey(stack)) {
            entity.setItemStack(stack);
        }
    }
}
