package ai.epic.guilds.listener;

import ai.epic.guilds.service.GuildService;
import ai.epic.guilds.service.GuildMenuHolder;
import ai.epic.guilds.service.GuildProgressionHolder;
import ai.epic.guilds.service.GuildShopHolder;
import ai.epic.guilds.service.GuildWorksHolder;
import ai.epic.guilds.service.LeaderService;
import ai.epic.guilds.service.PlayerGuildMenuHolder;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

public final class GuildShopListener implements Listener {
    private final GuildService guildService;
    private final LeaderService leaderService;
    private final AtomicClickDispatcher atomicClickDispatcher;

    public GuildShopListener(GuildService guildService, LeaderService leaderService) {
        this(guildService, leaderService, new GuildServiceAtomicClickDispatcher(guildService));
    }

    GuildShopListener(
            GuildService guildService,
            LeaderService leaderService,
            AtomicClickDispatcher atomicClickDispatcher
    ) {
        this.guildService = guildService;
        this.leaderService = leaderService;
        this.atomicClickDispatcher = atomicClickDispatcher;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onInventoryOpen(InventoryOpenEvent event) {
        if (!(event.getPlayer() instanceof Player player)) {
            return;
        }
        String guildId = trackedGuildId(event.getInventory().getHolder());
        if (guildId != null) {
            leaderService.trackGuildGuiOpen(player, guildId);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onInventoryClose(InventoryCloseEvent event) {
        if (!(event.getPlayer() instanceof Player player)) {
            return;
        }
        String guildId = trackedGuildId(event.getInventory().getHolder());
        if (guildId != null) {
            leaderService.trackGuildGuiClosed(player, guildId);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerQuit(PlayerQuitEvent event) {
        leaderService.clearGuildGuiViewer(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onInventoryClick(InventoryClickEvent event) {
        Inventory inventory = event.getView().getTopInventory();
        if (inventory.getHolder() instanceof GuildMenuHolder holder) {
            event.setCancelled(true);
            if (event.getClickedInventory() != inventory || !(event.getWhoClicked() instanceof Player player)) {
                return;
            }
            GuildMenuHolder.Action action = holder.action(event.getSlot());
            if (action != null) {
                if (action == GuildMenuHolder.Action.APPLY
                        || action == GuildMenuHolder.Action.SWITCH
                        || action == GuildMenuHolder.Action.TURN_IN) {
                    atomicClickDispatcher.handleGuildMenuAction(player, holder.guildId(), action);
                } else {
                    guildService.handleGuildMenuAction(player, holder.guildId(), action);
                }
            }
            return;
        }
        if (inventory.getHolder() instanceof GuildProgressionHolder) {
            event.setCancelled(true);
            return;
        }
        if (inventory.getHolder() instanceof GuildWorksHolder holder) {
            event.setCancelled(true);
            if (event.getClickedInventory() != inventory || !(event.getWhoClicked() instanceof Player player)) {
                return;
            }
            GuildWorksHolder.Action action = holder.action(event.getSlot());
            if (action == GuildWorksHolder.Action.PREVIOUS_PAGE) {
                guildService.openGuildWorks(player, holder.guildId(), holder.page() - 1);
                return;
            }
            if (action == GuildWorksHolder.Action.NEXT_PAGE) {
                guildService.openGuildWorks(player, holder.guildId(), holder.page() + 1);
                return;
            }
            if (action == GuildWorksHolder.Action.BACK) {
                guildService.handleLeaderInteraction(player, holder.guildId());
                return;
            }
            String workId = holder.workId(event.getSlot());
            if (workId != null) {
                guildService.handleGuildWorkClick(player, holder.guildId(), workId, holder.page());
            }
            return;
        }
        if (inventory.getHolder() instanceof PlayerGuildMenuHolder holder) {
            event.setCancelled(true);
            if (event.getClickedInventory() != inventory || !(event.getWhoClicked() instanceof Player player)) {
                return;
            }
            PlayerGuildMenuHolder.Action action = holder.action(event.getSlot());
            if (action == PlayerGuildMenuHolder.Action.SCOREBOARD_TOGGLE) {
                guildService.toggleTaskScoreboardPreferenceFromMenu(player);
                return;
            }
            if (action == PlayerGuildMenuHolder.Action.GUILD_PREFIX_TOGGLE) {
                guildService.toggleGuildPrefixPreferenceFromMenu(player);
                return;
            }
            if (action == PlayerGuildMenuHolder.Action.STATUS_CHAT) {
                player.closeInventory();
                guildService.showStatus(player);
                return;
            }
            if (action == PlayerGuildMenuHolder.Action.TASKS_CHAT) {
                player.closeInventory();
                guildService.showTasks(player);
                return;
            }
            if (action == PlayerGuildMenuHolder.Action.LEAVE) {
                guildService.openPlayerLeaveGuildConfirmation(player, holder.guildId());
                return;
            }
            if (action == PlayerGuildMenuHolder.Action.CONFIRM_LEAVE) {
                guildService.leaveGuild(player);
                return;
            }
            if (action == PlayerGuildMenuHolder.Action.CANCEL_LEAVE) {
                guildService.openPlayerGuildMenu(player);
                return;
            }
            String kitId = holder.kitId(event.getSlot());
            if (kitId != null) {
                atomicClickDispatcher.claimKitFromMenu(player, holder.guildId(), kitId);
                return;
            }
            String boostKey = holder.boostKey(event.getSlot());
            if (boostKey != null) {
                atomicClickDispatcher.activateBoostFromMenu(player, holder.guildId(), boostKey);
                return;
            }
            String passivePerkKey = holder.passivePerkKey(event.getSlot());
            if (passivePerkKey != null) {
                guildService.togglePassivePerkPreferenceFromMenu(player, holder.guildId(), passivePerkKey);
            }
            return;
        }
        if (!(inventory.getHolder() instanceof GuildShopHolder holder)) {
            return;
        }
        event.setCancelled(true);
        if (event.getClickedInventory() != inventory) {
            return;
        }
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        GuildShopHolder.Action action = holder.action(event.getSlot());
        if (action == GuildShopHolder.Action.PREVIOUS_PAGE) {
            guildService.openShopPage(player, holder.guildId(), holder.page() - 1);
            return;
        }
        if (action == GuildShopHolder.Action.NEXT_PAGE) {
            guildService.openShopPage(player, holder.guildId(), holder.page() + 1);
            return;
        }
        String stockKey = holder.stockKey(event.getSlot());
        ItemStack current = event.getCurrentItem();
        if (stockKey == null || current == null || current.getType() == Material.AIR) {
            return;
        }
        atomicClickDispatcher.buyShopItem(player, holder.guildId(), stockKey, holder.page());
    }

    private String trackedGuildId(InventoryHolder holder) {
        if (holder instanceof GuildMenuHolder guildMenu) {
            return guildMenu.guildId();
        }
        if (holder instanceof GuildProgressionHolder progression) {
            return progression.guildId();
        }
        if (holder instanceof GuildShopHolder shop) {
            return shop.guildId();
        }
        if (holder instanceof GuildWorksHolder works) {
            return works.guildId();
        }
        if (holder instanceof PlayerGuildMenuHolder playerMenu) {
            return playerMenu.guildId();
        }
        return null;
    }

    interface AtomicClickDispatcher {
        void handleGuildMenuAction(Player player, String guildId, GuildMenuHolder.Action action);

        void claimKitFromMenu(Player player, String guildId, String kitId);

        void activateBoostFromMenu(Player player, String guildId, String boostKey);

        void buyShopItem(Player player, String guildId, String stockKey, int page);
    }

    private record GuildServiceAtomicClickDispatcher(GuildService guildService)
            implements AtomicClickDispatcher {
        @Override
        public void handleGuildMenuAction(Player player, String guildId, GuildMenuHolder.Action action) {
            guildService.handleGuildMenuAction(player, guildId, action);
        }

        @Override
        public void claimKitFromMenu(Player player, String guildId, String kitId) {
            guildService.claimKitFromMenu(player, guildId, kitId);
        }

        @Override
        public void activateBoostFromMenu(Player player, String guildId, String boostKey) {
            guildService.activateBoostFromMenu(player, guildId, boostKey);
        }

        @Override
        public void buyShopItem(Player player, String guildId, String stockKey, int page) {
            guildService.buyShopItem(player, guildId, stockKey, page);
        }
    }
}
