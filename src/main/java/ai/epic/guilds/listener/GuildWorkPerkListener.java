package ai.epic.guilds.listener;

import ai.epic.guilds.domain.GuildWorkPerk;
import ai.epic.guilds.domain.GuildWorkPerkType;
import ai.epic.guilds.service.GuildService;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.bukkit.Material;
import org.bukkit.entity.Ageable;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.entity.EntityBreedEvent;
import org.bukkit.event.inventory.FurnaceExtractEvent;
import org.bukkit.inventory.ItemStack;

public final class GuildWorkPerkListener implements Listener {
    private final GuildService guildService;
    private final Random random = new Random();

    public GuildWorkPerkListener(GuildService guildService) {
        this.guildService = guildService;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onFurnaceExtract(FurnaceExtractEvent event) {
        Player player = event.getPlayer();
        List<GuildWorkPerk> smeltingPerks = guildService.activeGuildWorkPerks(
                player,
                event.getBlock().getLocation(),
                GuildWorkPerkType.SMELTING_BONUS
        );
        for (GuildWorkPerk perk : smeltingPerks) {
            if (roll(perk) && event.getItemType() != Material.AIR) {
                Map<Integer, ItemStack> leftovers = player.getInventory().addItem(new ItemStack(event.getItemType(), perk.amount()));
                leftovers.values().forEach(item -> player.getWorld().dropItemNaturally(player.getLocation(), item));
            }
        }

        int xpBonus = rolledAmount(guildService.activeGuildWorkPerks(
                player,
                event.getBlock().getLocation(),
                GuildWorkPerkType.VANILLA_XP_BONUS
        ));
        if (xpBonus > 0) {
            event.setExpToDrop(event.getExpToDrop() + xpBonus);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent event) {
        int xpBonus = rolledAmount(guildService.activeGuildWorkPerks(
                event.getPlayer(),
                event.getBlock().getLocation(),
                GuildWorkPerkType.VANILLA_XP_BONUS
        ));
        if (xpBonus > 0) {
            event.setExpToDrop(event.getExpToDrop() + xpBonus);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreed(EntityBreedEvent event) {
        if (!(event.getBreeder() instanceof Player player)) {
            return;
        }
        Entity child = event.getEntity();
        if (!(child instanceof Ageable ageable)) {
            return;
        }
        int growthBonus = rolledAmount(guildService.activeGuildWorkPerks(
                player,
                child.getLocation(),
                GuildWorkPerkType.ANIMAL_GROWTH
        ));
        if (growthBonus > 0 && !ageable.isAdult()) {
            ageable.setAge(Math.min(-1, ageable.getAge() + (growthBonus * 20)));
        }
    }

    private int rolledAmount(List<GuildWorkPerk> perks) {
        int amount = 0;
        for (GuildWorkPerk perk : perks) {
            if (roll(perk)) {
                amount += perk.amount();
            }
        }
        return amount;
    }

    private boolean roll(GuildWorkPerk perk) {
        return random.nextDouble(100D) < perk.chancePercent();
    }
}
