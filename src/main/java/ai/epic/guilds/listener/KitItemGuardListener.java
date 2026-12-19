package ai.epic.guilds.listener;

import ai.epic.guilds.service.GuildService;
import ai.epic.guilds.service.KitPackageHolder;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.PrepareAnvilEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.AnvilInventory;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.view.AnvilView;

public final class KitItemGuardListener implements Listener {
    private final GuildService guildService;

    public KitItemGuardListener(GuildService guildService) {
        this.guildService = guildService;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onEntityPickupItem(EntityPickupItemEvent event) {
        if (!(event.getEntity() instanceof Player player)) {
            return;
        }
        if (guildService.isKitPackagePreviewItem(event.getItem().getItemStack())) {
            event.setCancelled(true);
            event.getItem().remove();
            return;
        }
        if (guildService.isUnauthorizedKitItem(player, event.getItem().getItemStack())) {
            event.setCancelled(true);
            event.getItem().remove();
            notifyRemoved(player);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onInventoryClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        boolean removedPreview = false;
        if (guildService.isKitPackagePreviewItem(event.getCurrentItem())) {
            event.setCurrentItem(null);
            removedPreview = true;
        }
        if (guildService.isKitPackagePreviewItem(event.getCursor())) {
            event.setCursor(null);
            removedPreview = true;
        }
        if (removedPreview) {
            event.setCancelled(true);
            guildService.scheduleKitPackagePreviewCleanup(player);
            return;
        }
        if (guildService.handleKitPackageClick(event)) {
            return;
        }
        if (guildService.openKitPackageFromInventoryClick(event)) {
            return;
        }
        if (guildService.handleKitPackageBundleAction(event)) {
            return;
        }
        if (event.getView() instanceof AnvilView anvilView
                && event.getRawSlot() == 2
                && guildService.isProtectedKitItemRenameAttempt(anvilView)) {
            AnvilInventory anvil = anvilView.getTopInventory();
            event.setCancelled(true);
            anvil.setFirstItem(null);
            anvil.setResult(null);
            event.setCurrentItem(null);
            notifyRenameDestroyed(player);
            return;
        }

        boolean removed = false;
        if (removeUnauthorized(player, event.getCurrentItem())) {
            event.setCurrentItem(null);
            removed = true;
        }
        if (removeUnauthorized(player, event.getCursor())) {
            event.setCursor(null);
            removed = true;
        }
        if (removed) {
            event.setCancelled(true);
            notifyRemoved(player);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onInventoryDrag(InventoryDragEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        boolean removedPreview = guildService.isKitPackagePreviewItem(event.getOldCursor())
                || guildService.isKitPackagePreviewItem(event.getCursor())
                || event.getNewItems().values().stream().anyMatch(guildService::isKitPackagePreviewItem);
        if (removedPreview) {
            event.setCancelled(true);
            event.setCursor(null);
            guildService.scheduleKitPackagePreviewCleanup(player);
            return;
        }
        if (guildService.handleKitPackageDrag(event)) {
            return;
        }
        boolean removed = removeUnauthorized(player, event.getOldCursor())
                || removeUnauthorized(player, event.getCursor())
                || event.getNewItems().values().stream().anyMatch(item -> removeUnauthorized(player, item));
        if (removed) {
            event.setCancelled(true);
            event.setCursor(null);
            notifyRemoved(player);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPrepareAnvil(PrepareAnvilEvent event) {
        if (guildService.isProtectedKitItemRenameAttempt(event.getView())) {
            event.setResult(null);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = false)
    public void onPlayerInteract(PlayerInteractEvent event) {
        Player player = event.getPlayer();
        if (guildService.isKitPackagePreviewItem(event.getItem())) {
            denyVanillaUse(event);
            clearHand(player, event.getHand());
            guildService.scheduleKitPackagePreviewCleanup(player);
            return;
        }
        if (guildService.isKitPackage(event.getItem())) {
            denyVanillaUse(event);
            if (removeUnauthorized(player, event.getItem())) {
                clearHand(player, event.getHand());
                notifyRemoved(player);
                return;
            }
            guildService.openKitPackage(player, event.getHand(), event.getItem());
            return;
        }
        if (!removeUnauthorized(player, event.getItem())) {
            return;
        }
        event.setCancelled(true);
        clearHand(player, event.getHand());
        notifyRemoved(player);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBlockPlace(BlockPlaceEvent event) {
        if (guildService.isKitPackage(event.getItemInHand())) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onInventoryClose(InventoryCloseEvent event) {
        if (!(event.getPlayer() instanceof Player player)
                || !(event.getInventory().getHolder() instanceof KitPackageHolder holder)) {
            return;
        }
        guildService.closeKitPackage(player, holder, event.getInventory());
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPlayerDropItem(PlayerDropItemEvent event) {
        if (guildService.isKitPackagePreviewItem(event.getItemDrop().getItemStack())) {
            event.setCancelled(true);
            event.getItemDrop().remove();
            guildService.scheduleKitPackagePreviewCleanup(event.getPlayer());
            return;
        }
        if (guildService.isUnauthorizedKitItem(event.getPlayer(), event.getItemDrop().getItemStack())) {
            event.setCancelled(true);
            event.getItemDrop().remove();
            notifyRemoved(event.getPlayer());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerJoin(PlayerJoinEvent event) {
        guildService.scheduleKitPackagePreviewCleanup(event.getPlayer());
    }

    private void denyVanillaUse(PlayerInteractEvent event) {
        event.setCancelled(true);
        event.setUseItemInHand(Event.Result.DENY);
        event.setUseInteractedBlock(Event.Result.DENY);
    }

    private void clearHand(Player player, EquipmentSlot hand) {
        if (hand == EquipmentSlot.OFF_HAND) {
            player.getInventory().setItemInOffHand(null);
        } else {
            player.getInventory().setItemInMainHand(null);
        }
    }

    private boolean removeUnauthorized(Player player, ItemStack item) {
        return guildService.isUnauthorizedKitItem(player, item);
    }

    private void notifyRemoved(Player player) {
        player.sendMessage(Component.text("That guild kit item belongs to another player and was removed.", NamedTextColor.RED));
    }

    private void notifyRenameDestroyed(Player player) {
        player.sendMessage(Component.text("Guild kit items cannot be renamed. The item was destroyed.", NamedTextColor.RED));
    }
}
